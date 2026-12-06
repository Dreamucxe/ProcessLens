package com.processlens.data.repository

import com.processlens.core.common.Observed
import com.processlens.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Per-package memory aggregation for the applications list.
 *
 * ProcessLens reads PSS once for the whole process table; the list needs the same
 * table keyed by package. The two rules worth pinning are that `pkg:remote`
 * processes add to their base package, and that an unreadable figure is skipped
 * rather than counted as zero.
 */
class AppMemoryAggregationTest {

    @Test
    fun `memory is summed across every process of a package`() {
        val processes = listOf(
            Fixtures.process("com.example", memory = Fixtures.value(64_000_000L)),
            Fixtures.process(
                "com.example:remote",
                packageName = "com.example",
                memory = Fixtures.value(16_000_000L),
            ),
            Fixtures.process("com.other", memory = Fixtures.value(8_000_000L)),
        )

        assertEquals(
            mapOf(
                "com.example" to 80_000_000L,
                "com.other" to 8_000_000L,
            ),
            aggregateMemoryByPackage(processes),
        )
    }

    @Test
    fun `a package with no readable memory is absent, not zero`() {
        val processes = listOf(
            Fixtures.process(
                "com.restricted",
                memory = Observed.platform("test: memory withheld"),
            ),
            Fixtures.process("com.readable", memory = Fixtures.value(1_024L)),
            Fixtures.process("system_server", packageName = null, memory = Fixtures.value(2_048L)),
        )

        val totals = aggregateMemoryByPackage(processes)

        assertFalse(totals.containsKey("com.restricted"))
        assertEquals(mapOf("com.readable" to 1_024L), totals)
    }

    @Test
    fun `an empty process table produces an empty map`() {
        assertEquals(emptyMap<String, Long>(), aggregateMemoryByPackage(emptyList()))
    }
}
