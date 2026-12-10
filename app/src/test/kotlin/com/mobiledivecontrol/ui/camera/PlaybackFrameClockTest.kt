package com.mobiledivecontrol.ui.camera

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlaybackFrameClockTest {
    @Test fun `every playback choice maps to an exact frame clock`() {
        assertEquals(FrameClock(30, 1), frameClockFor(30.0))
        assertEquals(FrameClock(24, 1), frameClockFor(24.0))
        assertEquals(FrameClock(25, 1), frameClockFor(25.0))
        assertEquals(FrameClock(240, 1), frameClockFor(240.0))
        assertEquals(FrameClock(30_000, 1_001), frameClockFor(29.97))
        assertEquals(FrameClock(24_000, 1_001), frameClockFor(23.976))
        assertEquals(30, frameClockFor(29.97).roundedFps)
        assertEquals(24, frameClockFor(23.976).roundedFps)
        assertThrows(IllegalArgumentException::class.java) { frameClockFor(0.0) }
        assertThrows(IllegalArgumentException::class.java) { frameClockFor(-30.0) }
        assertThrows(IllegalArgumentException::class.java) { frameClockFor(Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { frameClockFor(Double.POSITIVE_INFINITY) }
    }

    @Test fun `frame times are rounded once and never drift`() {
        val thirty = FrameClock(30, 1)
        assertEquals(0L, thirty.ptsUs(0))
        assertEquals(33_333L, thirty.ptsUs(1))
        assertEquals(66_667L, thirty.ptsUs(2))
        assertEquals(1_000_000L, thirty.ptsUs(30))
        assertEquals(3_600_000_000L, thirty.ptsUs(108_000))
        val ntsc = FrameClock(30_000, 1_001)
        assertEquals(33_367L, ntsc.ptsUs(1))
        assertEquals(1_001_000_000L, ntsc.ptsUs(30_000))
        assertEquals(41_708L, FrameClock(24_000, 1_001).ptsUs(1))
        assertThrows(IllegalArgumentException::class.java) { thirty.ptsUs(-1) }
        assertThrows(ArithmeticException::class.java) { ntsc.ptsUs(Long.MAX_VALUE / 1_000_000L) }
        assertThrows(IllegalArgumentException::class.java) { FrameClock(0, 1) }
    }

    @Test fun `presentation ranks follow presentation order and keep ties in decode order`() {
        assertArrayEquals(intArrayOf(0, 1, 2, 3), presentationRanks(longArrayOf(0, 10, 20, 30)))
        // I P B B: the second sample in decode order is shown last.
        assertArrayEquals(intArrayOf(0, 3, 1, 2), presentationRanks(longArrayOf(0, 30, 10, 20)))
        assertArrayEquals(intArrayOf(0, 1, 2), presentationRanks(longArrayOf(5, 5, 9)))
        assertArrayEquals(intArrayOf(), presentationRanks(longArrayOf()))
    }

    @Test fun `output clock follows capture timing and sound`() {
        assertEquals(PlaybackRetime.Untouched,
            playbackRetimeFor(30, 30.0, fixedRate = true, timingKnown = true, hasAudio = false))
        assertEquals(PlaybackRetime.Untouched,
            playbackRetimeFor(60, 60.0, fixedRate = false, timingKnown = false, hasAudio = true))
        assertEquals(PlaybackRetime.Exact,
            playbackRetimeFor(240, 30.0, fixedRate = true, timingKnown = true, hasAudio = false))
        assertEquals(PlaybackRetime.Exact,
            playbackRetimeFor(30, 29.97, fixedRate = true, timingKnown = true, hasAudio = false))
        assertEquals(PlaybackRetime.Measured,
            playbackRetimeFor(60, 30.0, fixedRate = true, timingKnown = true, hasAudio = true))
        assertEquals(PlaybackRetime.Nominal,
            playbackRetimeFor(60, 30.0, fixedRate = false, timingKnown = true, hasAudio = false))
        assertEquals(PlaybackRetime.Nominal,
            playbackRetimeFor(60, 30.0, fixedRate = true, timingKnown = false, hasAudio = true))
    }

    @Test fun `measured scale lands the average frame rate on the playback rate`() {
        // 235 frames over one second: a 240 fps take that lost five frames plays at 30 fps.
        assertEquals(234.0 / 30.0, measuredTimestampScale(235, 0L, 1_000_000L, 30.0, 8.0), 1e-9)
        assertEquals(59.94 / 30.0, measuredTimestampScale(5_995, 0L, 100_000_000L, 30.0, 2.0), 1e-9)
        // Too short to measure, or an empty or reversed span: the nominal ratio.
        assertEquals(8.0, measuredTimestampScale(1, 0L, 0L, 30.0, 8.0))
        assertEquals(8.0, measuredTimestampScale(10, 500L, 500L, 30.0, 8.0))
        assertEquals(8.0, measuredTimestampScale(10, 900L, 100L, 30.0, 8.0))
        assertEquals(2.0, measuredTimestampScale(10, 0L, 1_000_000L, 0.0, 2.0))
        // A span that disagrees implausibly with the nominal rate keeps the nominal ratio.
        assertEquals(2.0, measuredTimestampScale(61, 0L, 10_000_000L, 30.0, 2.0))
        assertEquals(2.0, measuredTimestampScale(1_000, 0L, 1_000_000L, 30.0, 2.0))
    }

    @Test fun `the start gate refuses a rate only on probe evidence`() {
        assertFalse(recordingRateRefused(emptyList(), 60, slowMotion = false))
        assertFalse(recordingRateRefused(emptyList(), null, slowMotion = true))
        assertTrue(recordingRateRefused(listOf(30, 60), null, slowMotion = false))
        assertFalse(recordingRateRefused(listOf(30, 60), 60, slowMotion = false))
        assertTrue(recordingRateRefused(listOf(30, 60), 120, slowMotion = false))
        // Slow Motion 48 and 100 fps record their probed 60 and 120 fps sources.
        assertFalse(recordingRateRefused(listOf(30, 60, 120), 48, slowMotion = true))
        assertFalse(recordingRateRefused(listOf(30, 60, 120), 100, slowMotion = true))
        assertTrue(recordingRateRefused(listOf(30, 60), 100, slowMotion = true))
        assertTrue(recordingRateRefused(listOf(30, 60), 48, slowMotion = false))
    }
}
