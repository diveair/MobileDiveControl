package com.mobiledivecontrol.ui.camera

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HighSpeedBatchTimingTest {
    private fun entries(vararg runs: Pair<Long, Long>) =
        LongArray(runs.size) { runs[it].first } to LongArray(runs.size) { runs[it].second }

    private fun totalTicks(counts: LongArray, deltas: LongArray) = counts.indices.sumOf { counts[it] * deltas[it] }

    @Test fun `S25 120 fps batches get the sensor period and keep their starts`() {
        // Measured on the S25: (count, delta) at 90 kHz; batches 3033/3034 ticks = 4 x 8.43 ms.
        val (counts, deltas) = entries(1L to 375L, 2L to 375L, 1L to 1908L, 3L to 375L, 1L to 1908L,
            1L to 375L, 1L to 376L, 1L to 374L, 1L to 1909L, 3L to 375L, 1L to 1908L, 2L to 375L)
        val fixed = checkNotNull(deinterpolatedBatchDeltas(counts, deltas, 90_000L, 120))
        assertArrayEquals(longArrayOf(758, 758, 759, 758, 759, 758, 758, 758, 760, 758, 759, 375), fixed)
        assertEquals(totalTicks(counts, deltas), totalTicks(counts, fixed))
    }

    @Test fun `a real gap between batches is kept`() {
        val (counts, deltas) = entries(3L to 375L, 1L to 1908L, 3L to 375L, 1L to 4941L, 3L to 375L, 1L to 1908L)
        val fixed = checkNotNull(deinterpolatedBatchDeltas(counts, deltas, 90_000L, 120))
        assertArrayEquals(longArrayOf(758, 759, 758, 3792, 758, 759), fixed)
        assertEquals(totalTicks(counts, deltas), totalTicks(counts, fixed))
    }

    @Test fun `a batch that lost a frame is kept as recorded`() {
        val (counts, deltas) = entries(3L to 375L, 1L to 1908L, 2L to 375L, 1L to 2283L,
            3L to 375L, 1L to 1908L, 3L to 375L, 1L to 1908L, 3L to 375L, 1L to 1908L)
        val fixed = checkNotNull(deinterpolatedBatchDeltas(counts, deltas, 90_000L, 120))
        assertArrayEquals(longArrayOf(758, 759, 375, 2283, 758, 759, 758, 759, 758, 759), fixed)
    }

    @Test fun `true timestamps are left alone`() {
        assertNull(deinterpolatedBatchDeltas(longArrayOf(2_587), longArrayOf(375), 90_000L, 240))
        assertNull(deinterpolatedBatchDeltas(longArrayOf(1_000), longArrayOf(750), 90_000L, 120))
        assertNull(deinterpolatedBatchDeltas(longArrayOf(359), longArrayOf(3_000), 90_000L, 30))
        assertNull(deinterpolatedBatchDeltas(longArrayOf(3, 1), longArrayOf(375, 1908), 90_000L, 0))
    }

    @Test fun `mostly irregular timing is left alone`() {
        val (counts, deltas) = entries(3L to 375L, 1L to 1908L, 9L to 375L, 1L to 1908L)
        assertNull(deinterpolatedBatchDeltas(counts, deltas, 90_000L, 120))
    }

    @Test fun `huge counts and deltas do not overflow`() {
        val (counts, deltas) = entries(3L to 375L, 1L to 1908L, 0xffff_ffffL to 375L)
        assertNull(deinterpolatedBatchDeltas(counts, deltas, 90_000L, 120))
        val (counts2, deltas2) = entries(3L to 375L, 1L to 0xffff_ffffL)
        assertNull(deinterpolatedBatchDeltas(counts2, deltas2, 90_000L, 120))
    }
}
