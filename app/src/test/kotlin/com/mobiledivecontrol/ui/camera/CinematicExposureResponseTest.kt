package com.mobiledivecontrol.ui.camera

import kotlin.math.abs
import kotlin.math.pow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CinematicExposureResponseTest {
    private val limits = CinematicExposureController.Limits(25, 3200, 10_000L, 30_000_000_000L,
        CinematicExposureController.longestShutterNs(16_666_666L))
    private val frameNs = 16_666_666L

    /**
     * A 60 fps camera whose requests reach the sensor [applyLag] frames later and whose metered
     * frame is [meterLag] frames older than the newest capture result, as on a phone.
     */
    private inner class Rig(startLog: Double, val applyLag: Int = 3, val meterLag: Int = 2) {
        val controller = CinematicExposureController()
        var sceneLog = -startLog + CinematicExposureController.log2(CinematicExposureController.MID_GREY)
        private val applied = ArrayDeque<Double>()
        private val pending = ArrayDeque<Double>()
        var sensorLog = startLog
        var emits = 0
        var frame = 0L
        var clipped = 0.0

        init {
            val start = CinematicExposureController.split(startLog, limits, 60)
            controller.seed(start.iso, start.exposureNs)
            sensorLog = CinematicExposureController.log2(start.iso * (start.exposureNs / 1e9))
            sceneLog = CinematicExposureController.log2(CinematicExposureController.MID_GREY) - sensorLog
            repeat(applyLag) { pending.addLast(sensorLog) }
            repeat(meterLag + 1) { applied.addLast(sensorLog) }
        }

        /** One frame; returns the luminance error of the newest frame in stops. */
        fun step(noiseEv: Double = 0.0): Double {
            frame++
            sensorLog = pending.removeFirst()
            applied.addLast(sensorLog); applied.removeFirst()
            val metered = applied.first()
            val luma = 2.0.pow(sceneLog + metered + noiseEv)
            val out = controller.onFrame(CinematicExposureController.Meter(luma, clipped), frame * frameNs, limits, 60, applied.last())
            if (out != null) emits++
            pending.addLast(out?.let { CinematicExposureController.log2(it.iso * (it.exposureNs / 1e9)) } ?: pending.lastOrNull() ?: sensorLog)
            return sceneLog + sensorLog - CinematicExposureController.log2(CinematicExposureController.MID_GREY)
        }
    }

    @Test
    fun `a scene three stops darker is corrected in about a second and a half without overshoot`() {
        val rig = Rig(startLog = -2.0)
        repeat(30) { rig.step() }
        // The first frame takes exposure over from the phone's AE; nothing follows in a steady scene.
        assertEquals(1, rig.emits)
        rig.sceneLog -= 3.0
        var settledAt = -1
        var worstOver = 0.0
        for (i in 1..240) {
            val error = rig.step()
            worstOver = maxOf(worstOver, error)
            if (settledAt < 0 && abs(error) <= 0.1) settledAt = i
        }
        assertTrue(settledAt in 1..96, "settled after $settledAt frames")
        assertTrue(worstOver <= 0.1, "overshoot $worstOver")
        assertTrue(abs(rig.step()) <= 0.05)
    }

    @Test
    fun `a scene three stops brighter is corrected as fast and never undershoots`() {
        val rig = Rig(startLog = 0.0)
        repeat(10) { rig.step() }
        rig.sceneLog += 3.0
        var settledAt = -1
        var worstUnder = 0.0
        for (i in 1..240) {
            val error = rig.step()
            worstUnder = minOf(worstUnder, error)
            if (settledAt < 0 && abs(error) <= 0.1) settledAt = i
        }
        assertTrue(settledAt in 1..96, "settled after $settledAt frames")
        assertTrue(worstUnder >= -0.1, "undershoot $worstUnder")
    }

    @Test
    fun `a one stop change is within a tenth of a stop in under 0_7 s`() {
        val rig = Rig(startLog = -2.0)
        rig.sceneLog -= 1.0
        val settledAt = (1..120).first { abs(rig.step()) <= 0.1 }
        assertTrue(settledAt <= 42, "settled after $settledAt frames")
    }

    @Test
    fun `metering noise inside the dead band sends nothing to the camera`() {
        val rig = Rig(startLog = -2.0)
        for (i in 0 until 600) rig.step(noiseEv = if (i % 2 == 0) 0.06 else -0.06)
        assertEquals(1, rig.emits) // the takeover write only
    }

    @Test
    fun `a change is sent at most thirty times a second and stops when settled`() {
        val rig = Rig(startLog = -2.0)
        rig.sceneLog -= 3.0
        repeat(120) { rig.step() }
        assertTrue(rig.emits in 20..61, "emits ${rig.emits}")
        val before = rig.emits
        repeat(300) { rig.step() }
        assertTrue(rig.emits - before <= 2)
    }

    @Test
    fun `a slow pan across changing light is followed as one continuous pull`() {
        val rig = Rig(startLog = -2.0)
        repeat(20) { rig.step() }
        var worst = 0.0
        var largestStep = 0.0
        var last = rig.sensorLog
        var twoBack = rig.sensorLog
        var stalls = 0
        for (i in 1..300) {              // 5 s of light falling at 0.6 stop a second
            rig.sceneLog -= 0.01
            val error = rig.step()
            if (i > 60) {
                worst = maxOf(worst, abs(error))
                largestStep = maxOf(largestStep, abs(rig.sensorLog - last))
                if (rig.sensorLog == twoBack) stalls++ // nothing new in two frames
            }
            twoBack = last
            last = rig.sensorLog
        }
        assertTrue(worst <= 0.25, "lag $worst")
        assertTrue(largestStep <= 0.04, "step $largestStep")
        // A change under 1/48 stop is not worth a camera write, so a slow drift updates about 20 times a second.
        assertTrue(stalls <= 100, "stalls $stalls")
    }

    @Test
    fun `clipped highlights lower the target by a third of a stop at most`() {
        val rig = Rig(startLog = -2.0)
        rig.clipped = 0.5
        var error = 0.0
        repeat(240) { error = rig.step() }
        assertTrue(error in -0.37..-0.25, "settled at $error")
    }

    @Test
    fun `without a frame exposure it still converges and an unseeded controller is silent`() {
        val controller = CinematicExposureController()
        assertNull(controller.onFrame(CinematicExposureController.Meter(0.18, 0.0), frameNs, limits, 60))
        controller.seed(100, 8_333_333L)
        var log = CinematicExposureController.log2(100 * 8_333_333e-9)
        val scene = CinematicExposureController.log2(CinematicExposureController.MID_GREY) - log - 2.0
        for (i in 1..240) {
            controller.onFrame(CinematicExposureController.Meter(2.0.pow(scene + log), 0.0), i * frameNs, limits, 60)
                ?.let { log = CinematicExposureController.log2(it.iso * (it.exposureNs / 1e9)) }
        }
        assertTrue(abs(scene + log - CinematicExposureController.log2(CinematicExposureController.MID_GREY)) <= 0.1)
    }

    @Test
    fun `a scene too dark for the sensor stops at the limits without winding up`() {
        val rig = Rig(startLog = 4.0)
        rig.sceneLog -= 12.0
        repeat(600) { rig.step() }
        val top = CinematicExposureController.log2(3200 * (limits.framePeriodNs / 1e9))
        assertTrue(abs(rig.sensorLog - top) <= 0.01)
        rig.sceneLog += 12.0
        val settledAt = (1..240).first { abs(rig.step()) <= 0.1 }
        assertTrue(settledAt <= 60, "recovered after $settledAt frames")
    }
}
