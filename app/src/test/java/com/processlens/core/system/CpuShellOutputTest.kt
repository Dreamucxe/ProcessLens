package com.processlens.core.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parser tests for the elevated CPU snapshot (Sections 7, 42).
 *
 * This is the text path Shizuku and root use, and it is exactly the kind of code
 * that can turn a missing field into a plausible-looking number. Every test here
 * feeds the real marked format the shell script emits, not a hand-simplified one.
 */
class CpuShellOutputTest {

    private val complete = """
        @@stat
        cpu  100 200 300 400 500 600 700 800 0 0
        cpu0 10 20 30 40 50 60 70 80 0 0
        cpu1 11 21 31 41 51 61 71 81 0 0
        @@load
        0.52 1.24 2.06 2/1234 5678
        @@freq
        0|1800000|300000|2840000
        1||300000|2840000
        2|0|300000|2840000
        @@temp
        battery|310
        cpu-therm|48000
    """.trimIndent()

    @Test
    fun `aggregate and per-core counters are separated`() {
        val snapshot = CpuShellOutput.parse(complete)

        assertNotNull(snapshot.system)
        assertEquals("cpu", snapshot.system!!.name)
        assertEquals(100L, snapshot.system!!.user)
        assertEquals(listOf("cpu0", "cpu1"), snapshot.perCore.map { it.name })
        assertEquals(10L, snapshot.perCore[0].user)
        assertEquals(11L, snapshot.perCore[1].user)
    }

    @Test
    fun `load average is parsed from its line`() {
        val load = CpuShellOutput.parse(complete).loadAverage

        assertNotNull(load)
        assertEquals(0.52f, load!!.oneMinute, 0.001f)
        assertEquals(1.24f, load.fiveMinute, 0.001f)
        assertEquals(2.06f, load.fifteenMinute, 0.001f)
    }

    @Test
    fun `an offline core keeps its empty current frequency out of the min and max columns`() {
        val frequencies = CpuShellOutput.parse(complete).frequencies

        assertEquals(listOf(0, 1, 2), frequencies.map { it.coreIndex })
        assertEquals(1_800_000L, frequencies[0].currentKHz)
        assertEquals(300_000L, frequencies[0].minKHz)
        assertEquals(2_840_000L, frequencies[0].maxKHz)
        assertTrue(frequencies[0].isOnline)

        // cpu1 had no scaling_cur_freq: 0 current, but its bounds are still real.
        assertEquals(0L, frequencies[1].currentKHz)
        assertEquals(300_000L, frequencies[1].minKHz)
        assertEquals(2_840_000L, frequencies[1].maxKHz)
        assertTrue("a missing current frequency is offline, not a zero-Hz core", !frequencies[1].isOnline)

        // A readable zero is also parked.
        assertTrue(!frequencies[2].isOnline)
    }

    @Test
    fun `only a cpu thermal zone becomes the temperature`() {
        // battery|310 is a perfectly valid temperature and must not be shown as the
        // CPU's. cpu-therm|48000 is milli-degrees, i.e. 48.0 C.
        assertEquals(480, CpuShellOutput.parse(complete).temperatureDeciCelsius)
    }

    @Test
    fun `missing sections become absent fields rather than zeros`() {
        val snapshot = CpuShellOutput.parse(
            """
            @@stat
            cpu  100 0 100 800 0 0 0 0 0 0
            @@freq
            @@temp
            """.trimIndent(),
        )

        assertNotNull(snapshot.system)
        assertTrue(snapshot.perCore.isEmpty())
        assertNull(snapshot.loadAverage)
        assertTrue(snapshot.frequencies.isEmpty())
        assertNull(snapshot.temperatureDeciCelsius)
    }

    @Test
    fun `a malformed cpu line is dropped instead of becoming a zeroed core`() {
        val snapshot = CpuShellOutput.parse(
            """
            @@stat
            cpu  100 0 100 800 0 0 0 0 0 0
            cpu0 not enough fields
            cpu1 10 0 20 70 0 0 0 0 0 0
            """.trimIndent(),
        )

        assertEquals(listOf("cpu1"), snapshot.perCore.map { it.name })
    }

    @Test
    fun `a malformed thermal value is rejected`() {
        val snapshot = CpuShellOutput.parse(
            """
            @@temp
            cpu-therm|not-a-number
            soc-therm|-5000
            """.trimIndent(),
        )

        assertNull(snapshot.temperatureDeciCelsius)
    }

    @Test
    fun `output without markers yields an empty snapshot`() {
        val snapshot = CpuShellOutput.parse("garbage\nfrom a failed command")

        assertNull(snapshot.system)
        assertTrue(snapshot.perCore.isEmpty())
        assertNull(snapshot.loadAverage)
        assertTrue(snapshot.frequencies.isEmpty())
        assertNull(snapshot.temperatureDeciCelsius)
    }
}
