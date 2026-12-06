package com.processlens.core.system

import com.processlens.core.common.Observed
import com.processlens.core.common.valueOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parsing the per-process table out of `dumpsys meminfo` (Sections 42, 46).
 *
 * The table is the only place Android publishes PSS, so a parser that drops a row
 * silently makes an app's memory look absent rather than wrong. These fixtures pin
 * the shapes real devices print, including thousands separators.
 */
class DumpsysParsersTest {

    @Test
    fun `pss table is keyed by pid and converted from kibibytes`() {
        val dump = """
            Applications Memory Usage (in Kilobytes):
            Uptime: 123456 Realtime: 123456

            Total PSS by process:
                182,090K: com.android.systemui (pid 1,849)
                 96,512K: com.example.app (pid 4321)
                 41,000K: com.example.app:remote (pid 4322)

            Total PSS by OOM adjustment:
                100,000K: Native
            """.trimIndent()

        val parsed = DumpsysParsers.parsePssByPid(dump).valueOrNull

        assertEquals(
            mapOf(
                1849 to 182_090L * 1024L,
                4321 to 96_512L * 1024L,
                4322 to 41_000L * 1024L,
            ),
            parsed,
        )
    }

    @Test
    fun `a dump without the process table fails instead of returning an empty map`() {
        val parsed = DumpsysParsers.parsePssByPid(
            "Applications Memory Usage (in Kilobytes):\nNo process breakdown here",
        )

        assertTrue(parsed is Observed.Failed)
        assertNull(parsed.valueOrNull)
    }
}
