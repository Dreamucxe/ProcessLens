package com.processlens.core.system

import com.processlens.core.common.AccessLevel

/**
 * Result of running a command through an elevated shell.
 */
data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val accessLevel: AccessLevel,
) {
    val isSuccess: Boolean get() = exitCode == 0

    /** Non-blank stdout lines, which is what every parser here actually wants. */
    fun lines(): List<String> = stdout.lineSequence().filter { it.isNotBlank() }.toList()

    companion object {
        fun failure(detail: String, level: AccessLevel) =
            ShellResult(-1, "", detail, level)
    }
}

/**
 * An elevated shell. Two implementations exist — Shizuku (ADB-level) and root —
 * and both are optional: the app is fully functional without either.
 *
 * Deliberately narrow. The UI never reaches this interface (Section 46: "The UI
 * should never directly call shell commands"), only observers do, and the
 * commands they issue are read-only diagnostics. There is no generic
 * "execute whatever the user typed" path, and nothing here can kill a process or
 * change system state (Sections 19, 28).
 */
interface ElevatedShell {
    val accessLevel: AccessLevel

    /** Cheap liveness check; must not prompt the user. */
    suspend fun isAvailable(): Boolean

    /**
     * Runs a read-only diagnostic command. [argv] is passed as a real argument
     * vector rather than a string so nothing can be word-split or injected.
     */
    suspend fun execute(argv: List<String>, timeoutMillis: Long = DEFAULT_TIMEOUT): ShellResult

    companion object {
        const val DEFAULT_TIMEOUT = 5_000L
    }
}

/**
 * The one script this app runs through a shell.
 *
 * Android denies `/proc/stat` to ordinary apps on most modern devices, and the
 * denial does not lift when Shizuku is running — Shizuku lends the app a *shell*,
 * not a new UID. So the counters have to be read by that shell. Frequency and
 * thermal nodes are similarly hidden on some OEM kernels, and they are gathered
 * in the same round-trip so a CPU refresh costs one process spawn rather than a
 * dozen.
 *
 * The script is a constant: it takes no arguments, contains no user input, and
 * only ever reads. It is still subject to the same allowlist discipline as every
 * other diagnostic — the observer can select it but cannot alter it.
 *
 * `|` separates fields because an offline core has an empty
 * `scaling_cur_freq`; whitespace splitting would shift the minimum and maximum
 * into the wrong columns.
 */
private val CPU_SNAPSHOT_SCRIPT = """
echo @@stat
cat /proc/stat 2>/dev/null
echo @@load
cat /proc/loadavg 2>/dev/null
echo @@freq
for d in /sys/devices/system/cpu/cpu[0-9]*/cpufreq; do
  [ -d "${'$'}d" ] || continue
  c=${'$'}{d%/cpufreq}
  c=${'$'}{c##*/cpu}
  cur=${'$'}(cat "${'$'}d/scaling_cur_freq" 2>/dev/null)
  min=${'$'}(cat "${'$'}d/cpuinfo_min_freq" 2>/dev/null)
  max=${'$'}(cat "${'$'}d/cpuinfo_max_freq" 2>/dev/null)
  echo "${'$'}c|${'$'}cur|${'$'}min|${'$'}max"
done
echo @@temp
for z in /sys/class/thermal/thermal_zone*; do
  [ -d "${'$'}z" ] || continue
  t=${'$'}(cat "${'$'}z/type" 2>/dev/null)
  v=${'$'}(cat "${'$'}z/temp" 2>/dev/null)
  [ -n "${'$'}v" ] && echo "${'$'}t|${'$'}v"
done
""".trimIndent()

/**
 * Guard list for elevated commands.
 *
 * Every command the app can issue is enumerated here. An observer cannot
 * construct an arbitrary command: it picks one of these and supplies only the
 * arguments the constructor allows. That makes "never automatically execute
 * destructive root commands" (Section 28) a structural property rather than a
 * code-review promise — there is no `rm`, no `kill`, no `setprop`, no `pm`
 * mutation verb reachable from anywhere in the app.
 */
sealed class DiagnosticCommand(val argv: List<String>, val description: String) {

    /** Full process table with CPU/RSS. `-A` for all, `-o` for a stable format. */
    data object ProcessTable : DiagnosticCommand(
        listOf("ps", "-A", "-o", "PID,PPID,USER,RSS,VSZ,STAT,TIME,NAME"),
        "Read the full process table",
    )

    /** `/proc/stat` via the shell, for devices where SELinux denies the app read. */
    data object SystemCpuStat : DiagnosticCommand(
        listOf("cat", "/proc/stat"),
        "Read system CPU counters",
    )

    /**
     * One read of every CPU metric a shell can reach: `/proc/stat`, load average,
     * cpufreq nodes and thermal zones. Used by [ElevatedObserver.getCpuInfo].
     */
    data object CpuSnapshot : DiagnosticCommand(
        listOf("sh", "-c", CPU_SNAPSHOT_SCRIPT),
        "Read CPU counters, load, frequencies and thermal zones",
    )

    class ProcessStat(pid: Int) : DiagnosticCommand(
        listOf("cat", "/proc/$pid/stat"),
        "Read CPU counters for PID $pid",
    )

    class ProcessStatus(pid: Int) : DiagnosticCommand(
        listOf("cat", "/proc/$pid/status"),
        "Read process status for PID $pid",
    )

    class ThreadList(pid: Int) : DiagnosticCommand(
        listOf("ls", "/proc/$pid/task"),
        "List threads of PID $pid",
    )

    class ThreadStat(pid: Int, tid: Int) : DiagnosticCommand(
        listOf("cat", "/proc/$pid/task/$tid/stat"),
        "Read thread counters for $pid/$tid",
    )

    /** WakeLock section of the power service (Section 16). Read-only. */
    data object PowerWakeLocks : DiagnosticCommand(
        listOf("dumpsys", "power"),
        "Read held wake locks",
    )

    /** Battery stats history, for per-app battery attribution (Section 17). */
    data object BatteryStats : DiagnosticCommand(
        listOf("dumpsys", "batterystats", "--charged"),
        "Read battery statistics",
    )

    /** Running services across all packages (Section 19). */
    data object RunningServices : DiagnosticCommand(
        listOf("dumpsys", "activity", "services"),
        "List running services",
    )

    /** Alarm schedule, for correlating periodic wakeups. */
    data object AlarmDump : DiagnosticCommand(
        listOf("dumpsys", "alarm"),
        "Read scheduled alarms",
    )

    /**
     * Per-process PSS as the platform itself computes it.
     *
     * `-t 120` raises dumpsys' own service timeout; a busy device can spend
     * longer than the default ten seconds walking every process, and a dump cut
     * short is indistinguishable from a device with no PSS table.
     */
    data object MemInfoDump : DiagnosticCommand(
        listOf("dumpsys", "-t", "120", "meminfo"),
        "Read per-process memory",
    )

    class PackageMemInfo(packageName: String) : DiagnosticCommand(
        listOf("dumpsys", "-t", "120", "meminfo", packageName),
        "Read memory detail for $packageName",
    )

    /** Probe used to verify a shell actually works before advertising it. */
    data object Probe : DiagnosticCommand(
        listOf("id"),
        "Verify shell access",
    )
}
