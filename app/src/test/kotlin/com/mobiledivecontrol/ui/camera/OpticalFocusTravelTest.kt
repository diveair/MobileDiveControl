package com.mobiledivecontrol.ui.camera

import android.hardware.camera2.CameraMetadata
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class OpticalFocusTravelTest {
    /** The 0c03f39 hold contract: the S25 answers START from PASSIVE_FOCUSED with NOT_FOCUSED_LOCKED. */
    @Test
    fun autofocusHoldsOnEitherLockedStateAndTheSettleFallbackFiresInAnyState() {
        val unlocked = listOf(null, CameraMetadata.CONTROL_AF_STATE_INACTIVE, CameraMetadata.CONTROL_AF_STATE_PASSIVE_SCAN,
            CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED, CameraMetadata.CONTROL_AF_STATE_ACTIVE_SCAN,
            CameraMetadata.CONTROL_AF_STATE_PASSIVE_UNFOCUSED)
        assertTrue(afLockConfirmedByHal(CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED))
        assertTrue(afLockConfirmedByHal(CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED))
        for (state in unlocked) assertFalse(afLockConfirmedByHal(state), "state=$state")

        assertTrue(afLockStartDue(CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED, settleTimedOut = false))
        for (state in unlocked - CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED) {
            assertFalse(afLockStartDue(state, settleTimedOut = false), "state=$state")
        }
        // A low-contrast scene can leave CAF scanning; the 900 ms fallback must still lock it.
        for (state in unlocked + CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED + CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED) {
            assertTrue(afLockStartDue(state, settleTimedOut = true), "state=$state")
        }
    }

    /** M1: AF parks the S25 rear 1x at about 0.100 D, beyond its measured 1.103 D infinity. */
    @Test
    fun leavingAfBeyondMeasuredInfinityStartsAtTheGlassAndDecaysOntoTheCurve() {
        val travel = OpticalFocusTravel(16.971f, 1.103f)
        val seed = 0.100
        val offset = travel.seedOffset(seed)
        assertEquals(-1.003, offset, 1e-6)
        val fromNum = travel.dial(seed)
        assertEquals(1.0, fromNum, 0.0)
        assertEquals(0.100f, travel.diopters(fromNum, offset), 1e-5f)
        for (toNum in listOf(1.0, 0.95, 0.5, 0.0)) {
            val dialSpan = abs(toNum - fromNum) + abs(offset) / travel.near
            val durationMs = (dialSpan * 1_500L).toLong().coerceIn(160L, 1_500L)
            val maxStep = travel.near * dialSpan * 16.0 / durationMs + 1e-4
            var previous = travel.diopters(fromNum, offset)
            var elapsed = 16L
            while (elapsed < durationMs) {
                val fraction = elapsed.toDouble() / durationMs
                val command = travel.diopters(fromNum + (toNum - fromNum) * fraction, offset * (1.0 - fraction))
                assertTrue(command >= previous, "toNum=$toNum elapsed=$elapsed")
                assertTrue(command - previous <= maxStep, "toNum=$toNum elapsed=$elapsed step=${command - previous}")
                previous = command
                elapsed += 16L
            }
            assertTrue(travel.diopters(toNum) - previous <= maxStep, "toNum=$toNum arrival")
        }
        // Inside the curve, at the far end itself, and on lenses without a far file nothing changes.
        assertEquals(0.0, travel.seedOffset(5.0), 0.0)
        assertEquals(0.0, travel.seedOffset(1.103f.toDouble()), 0.0)
        assertEquals(0.0, travel.seedOffset(Double.NaN), 0.0)
        val uncalibrated = OpticalFocusTravel(16.971f)
        assertEquals(0.0, uncalibrated.seedOffset(0.100), 0.0)
        for (step in 0..1000) {
            val dial = step / 1000.0
            assertEquals(travel.diopters(dial), travel.diopters(dial, 0.0), 0f)
            assertEquals(uncalibrated.diopters(dial), uncalibrated.diopters(dial, 0.0), 0f)
        }
    }

    @Test
    fun dialStaysMonotoneAndReversibleAcrossTheCalibrationJoin() {
        val near = 16.971f
        for (far in listOf(0f, 0.85f)) {
            val travel = OpticalFocusTravel(near, far)
            var previous = Float.POSITIVE_INFINITY
            for (step in 0..1000) {
                val dial = step / 1000.0
                val distance = travel.diopters(dial)
                assertTrue(distance in far..near && distance < previous)
                if ((1 - dial) * near >= 2 * far) {
                    assertEquals(((1 - dial) * near).toFloat(), distance, 0f)
                }
                assertEquals(dial, travel.dial(distance.toDouble()), 0.00001)
                previous = distance
            }
            assertEquals(near, travel.diopters(-1.0), 0f)
            assertEquals(far, travel.diopters(1.1), 0f)
            assertEquals(1.0, travel.dial(-1.0), 0.0)
            assertEquals(0.0, travel.dial(30.0), 0.0)
        }
    }
}
