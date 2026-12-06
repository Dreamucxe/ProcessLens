package com.processlens.core.system

import com.processlens.domain.model.CoreFrequency
import com.processlens.domain.model.LoadAverage

/**
 * The parsed result of [DiagnosticCommand.CpuSnapshot].
 *
 * Every field is nullable or empty rather than zeroed: a shell that could read
 * `/proc/stat` but not the thermal zones must not produce a CPU temperature of
 * 0 °C, because that is a plausible-looking number the device never reported
 * (Section 42). The observer falls back per field.
 */
internal data class CpuShellSnapshot(
    val system: CpuTimes?,
    val perCore: List<CpuTimes>,
    val loadAverage: LoadAverage?,
    val frequencies: List<CoreFrequency>,
    val temperatureDeciCelsius: Int?,
)

/**
 * Parses the marked output of [DiagnosticCommand.CpuSnapshot].
 *
 * Kept as plain Kotlin with no Android dependency so the parser — the part that
 * can silently turn a malformed shell line into a wrong percentage — is covered
 * by JVM tests instead of only by a device.
 *
 * The format is:
 *
 * ```
 * @@stat
 * cpu  100 0 100 800 ...
 * cpu0 10 0 20 170 ...
 * @@load
 * 0.52 1.24 2.06 2/1234 5678
 * @@freq
 * 0|1800000|300000|2840000
 * @@temp
 * cpu-therm|48000
 * ```
 *
 * Empty frequency columns are preserved by the `|` separator: an offline core
 * has no `scaling_cur_freq`, and splitting on whitespace would move the minimum
 * and maximum one column to the left.
 */
internal object CpuShellOutput {

    private const val STAT = "@@stat"
    private const val LOAD = "@@load"
    private const val FREQ = "@@freq"
    private const val TEMP = "@@temp"
    private val MARKERS = setOf(STAT, LOAD, FREQ, TEMP)

    fun parse(raw: String): CpuShellSnapshot {
        val sections = HashMap<String, MutableList<String>>(MARKERS.size)
        var current: MutableList<String>? = null
        for (line in raw.lineSequence()) {
            val marker = line.trim()
            if (marker in MARKERS) {
                current = sections.getOrPut(marker) { ArrayList() }
            } else {
                current?.add(line)
            }
        }

        val cpuTimes = ProcFsReader.parseCpuStatLines(
            sections[STAT].orEmpty().joinToString("\n"),
        )
        val system = cpuTimes.firstOrNull { it.name == "cpu" }
        val perCore = cpuTimes.filter { it.name != "cpu" }

        return CpuShellSnapshot(
            system = system,
            perCore = perCore,
            loadAverage = sections[LOAD].orEmpty()
                .firstOrNull { it.isNotBlank() }
                ?.let(ProcFsReader::parseLoadAverageLine),
            frequencies = parseFrequencies(sections[FREQ].orEmpty()),
            temperatureDeciCelsius = parseTemperature(sections[TEMP].orEmpty()),
        )
    }

    private fun parseFrequencies(lines: List<String>): List<CoreFrequency> = lines
        .mapNotNull { line ->
            val fields = line.trim().split('|', limit = 4)
            val index = fields.getOrNull(0)?.trim()?.toIntOrNull() ?: return@mapNotNull null
            val current = fields.getOrNull(1)?.trim()?.toLongOrNull()
            val min = fields.getOrNull(2)?.trim()?.toLongOrNull()
            val max = fields.getOrNull(3)?.trim()?.toLongOrNull()
            if (current == null && min == null && max == null) return@mapNotNull null
            CoreFrequency(
                coreIndex = index,
                currentKHz = current ?: 0L,
                minKHz = min ?: 0L,
                maxKHz = max ?: 0L,
                // A missing current frequency means the core is parked. A readable
                // zero is also treated as parked, matching the direct /sys reader.
                isOnline = current != null && current > 0L,
            )
        }
        .sortedBy { it.coreIndex }

    private fun parseTemperature(lines: List<String>): Int? {
        for (line in lines) {
            val fields = line.trim().split('|', limit = 2)
            val type = fields.getOrNull(0)?.trim().orEmpty()
            if (!ProcFsReader.isCpuThermalZone(type)) continue
            val raw = fields.getOrNull(1)?.trim()?.toLongOrNull() ?: continue
            ProcFsReader.deciCelsiusFromRaw(raw)?.let { return it }
        }
        return null
    }
}
