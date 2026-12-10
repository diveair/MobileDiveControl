package com.mobiledivecontrol.ui.camera

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RecordingClockPublishTest {
    @Test
    fun `first frame of a recording publishes at once`() {
        assertTrue(shouldPublishRecordingClock(publishedMs = 0L, totalMs = 17L))
    }

    @Test
    fun `nothing is published before the first frame`() {
        assertFalse(shouldPublishRecordingClock(publishedMs = 0L, totalMs = 0L))
    }

    @Test
    fun `frames inside the displayed second are dropped`() {
        assertFalse(shouldPublishRecordingClock(publishedMs = 17L, totalMs = 983L))
        assertFalse(shouldPublishRecordingClock(publishedMs = 1_000L, totalMs = 1_999L))
    }

    @Test
    fun `a second boundary publishes`() {
        assertTrue(shouldPublishRecordingClock(publishedMs = 983L, totalMs = 1_000L))
        assertTrue(shouldPublishRecordingClock(publishedMs = 1_999L, totalMs = 2_000L))
        assertTrue(shouldPublishRecordingClock(publishedMs = 21_599_999L, totalMs = 21_600_000L))
    }

    @Test
    fun `resume continues from the exact paused value`() {
        // Pause and resume write their millisecond value directly; the next segment's frames stay
        // inside that second until the boundary.
        assertFalse(shouldPublishRecordingClock(publishedMs = 12_345L, totalMs = 12_361L))
        assertTrue(shouldPublishRecordingClock(publishedMs = 12_345L, totalMs = 13_000L))
    }

    @Test
    fun `sixty frames a second become one publish a second`() {
        var published = 0L
        var publishes = 0
        for (frame in 1..600) {
            val totalMs = frame * 1_000L / 60L
            if (shouldPublishRecordingClock(published, totalMs)) {
                published = totalMs
                publishes++
            }
        }
        // The first frame plus the ten boundaries 1 s .. 10 s.
        assertEquals(11, publishes)
        assertEquals(10_000L, published)
    }
}
