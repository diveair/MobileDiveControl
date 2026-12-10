package com.mobiledivecontrol.ui.camera

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SlowMotionRecordingPolicyTest {
    @Test
    fun `lens selection and wheel zoom both reach the slow motion recorder`() {
        val zoom = SlowMotionZoomControl()
        assertEquals(0.6f, zoom.resolve("0.6x", 0.6f))
        zoom.set("0.6x", 2f)
        assertEquals(2f, zoom.resolve("0.6x", 0.6f))
        assertEquals(3f, zoom.resolve("3x", 3f))
        assertEquals(0.6f, zoom.resolve("0.6x", 0.6f))
    }

    @Test
    fun `slower playback does not reduce the encoded budget per captured frame`() {
        val playbackBudgets = listOf(60, 120, 240).map { fps ->
            SlowMotionRecordingPolicy.bitrate(1920, 1080, fps.toDouble(), true) * 30L / fps
        }
        assertEquals(1, playbackBudgets.distinct().size)
        assertTrue(playbackBudgets.first() >= 10_000_000)
    }

    @Test
    fun `48 and 100 fps record their 60 and 120 fps sources and export retains a full quality budget`() {
        assertEquals(60, SlowMotionRecordingPolicy.sourceFrameRate(48))
        val source = SlowMotionRecordingPolicy.bitrate(1920, 1080, 60.0, true)
        val export = SlowMotionRecordingPolicy.bitrate(1920, 1080, 30.0, true)
        assertEquals(source / 2, export)
        assertTrue(SlowMotionRecordingPolicy.bitrate(1920, 1080, 30.0, false) > export)
        assertEquals(30, SlowMotionRecordingPolicy.sourceFrameRate(30))
        assertEquals(24, SlowMotionRecordingPolicy.sourceFrameRate(24))
        assertEquals(120, SlowMotionRecordingPolicy.sourceFrameRate(100))
        assertEquals(60, SlowMotionRecordingPolicy.sourceFrameRate(60))
        assertEquals(120, SlowMotionRecordingPolicy.sourceFrameRate(120))
        assertEquals(240, SlowMotionRecordingPolicy.sourceFrameRate(240))
        // Rates outside the legacy table (S25 probes 15/26/27/53) record at their own cadence.
        assertEquals(53, SlowMotionRecordingPolicy.sourceFrameRate(53))
        assertThrows(IllegalArgumentException::class.java) { SlowMotionRecordingPolicy.sourceFrameRate(0) }
    }

    @Test
    fun `the paused readout counts the frames the 48 and 100 fps export keeps`() {
        // Mirrors ExactFrameDropEffect.queueInputFrame, whose accumulator starts at input - target.
        fun kept(frames: Int, input: Int, target: Int): Int {
            var accumulator = input - target
            var count = 0
            repeat(frames) {
                accumulator += target
                if (accumulator >= input) {
                    accumulator -= input
                    count++
                }
            }
            return count
        }
        for (fps in listOf(48, 100)) {
            val source = SlowMotionRecordingPolicy.sourceFrameRate(fps)
            for (frames in 0..1_000) {
                assertEquals(kept(frames, source, fps), SlowMotionRecordingPolicy.selectedFrameCount(frames, fps))
            }
        }
        assertEquals(500, SlowMotionRecordingPolicy.selectedFrameCount(600, 100))
        assertEquals(48, SlowMotionRecordingPolicy.selectedFrameCount(60, 48))
        // Rates that are not frame-selected keep every frame; odd input never throws or wraps.
        for (fps in listOf(24, 30, 60, 120, 240)) assertEquals(777, SlowMotionRecordingPolicy.selectedFrameCount(777, fps))
        assertEquals(0, SlowMotionRecordingPolicy.selectedFrameCount(-5, 100))
        assertEquals(12, SlowMotionRecordingPolicy.selectedFrameCount(12, 0))
        assertEquals(1_789_569_706, SlowMotionRecordingPolicy.selectedFrameCount(Int.MAX_VALUE, 100))
    }

    @Test
    fun `an explicit video bitrate keeps its budget per frame through the 48 and 100 fps export`() {
        // 60 Mbit/s at a 120 fps source is 0.5 Mbit per frame; the export plays 30 of them a second.
        assertEquals(15_000_000, SlowMotionRecordingPolicy.exportBitrate(60_000_000, 120, 30.0))
        assertEquals(30_000_000, SlowMotionRecordingPolicy.exportBitrate(60_000_000, 60, 30.0))
        // The default budget obeys the same rule, so Auto exports are unchanged.
        for (source in listOf(60, 120)) {
            assertEquals(SlowMotionRecordingPolicy.bitrate(1920, 1080, 30.0, true), SlowMotionRecordingPolicy.exportBitrate(
                SlowMotionRecordingPolicy.bitrate(1920, 1080, source.toDouble(), true), source, 30.0))
        }
        // Never zero and never wrapped.
        assertEquals(1, SlowMotionRecordingPolicy.exportBitrate(1, 240, 1.0))
        assertEquals(Int.MAX_VALUE, SlowMotionRecordingPolicy.exportBitrate(Int.MAX_VALUE, 1, 240.0))
        assertThrows(IllegalArgumentException::class.java) { SlowMotionRecordingPolicy.exportBitrate(60_000_000, 0, 30.0) }
        assertThrows(IllegalArgumentException::class.java) { SlowMotionRecordingPolicy.exportBitrate(0, 120, 30.0) }
        assertThrows(IllegalArgumentException::class.java) { SlowMotionRecordingPolicy.exportBitrate(60_000_000, 120, Double.NaN) }
    }
}
