package com.mobiledivecontrol.ui.camera

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CinematicShutterLimitTest {
    @Test
    fun `the longest shutter leaves the readout gap free at every rate`() {
        val sixty = CinematicExposureController.longestShutterNs(16_666_666L)
        assertEquals(16_145_833L, sixty)
        // S25 FHD 60: the sensor needs 0.17 ms beyond the exposure.
        assertTrue(16_666_666L - sixty >= 2 * 174_000L)
        assertEquals(32_291_667L, CinematicExposureController.longestShutterNs(33_333_333L))
        assertEquals(40_364_583L, CinematicExposureController.longestShutterNs(41_666_666L))
        assertEquals(1L, CinematicExposureController.longestShutterNs(1L))
        assertEquals(0L, CinematicExposureController.longestShutterNs(0L))
    }

    @Test
    fun `a dim scene stops at the longest shutter with the gain at its ceiling`() {
        val ceiling = CinematicExposureController.longestShutterNs(16_666_666L)
        val limits = CinematicExposureController.Limits(50, 3200, 10_000L, 30_000_000_000L, ceiling)
        // One ISO 3200 second: far more than a frame can gather.
        val out = CinematicExposureController.split(CinematicExposureController.log2(3200.0), limits, 60)
        assertEquals(3200, out.iso)
        assertTrue(out.exposureNs in ceiling - 1..ceiling)
    }

    @Test
    fun `a bright scene keeps the 180 degree shutter`() {
        val limits = CinematicExposureController.Limits(50, 3200, 10_000L, 30_000_000_000L,
            CinematicExposureController.longestShutterNs(16_666_666L))
        val out = CinematicExposureController.split(CinematicExposureController.log2(100.0 / 120.0), limits, 60)
        assertTrue(out.exposureNs in 8_333_332L..8_333_334L)
        assertTrue(out.iso in 99..100)
    }
}
