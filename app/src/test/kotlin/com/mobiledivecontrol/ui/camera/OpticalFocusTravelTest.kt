package com.mobiledivecontrol.ui.camera

import android.hardware.camera2.CameraMetadata
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OpticalFocusTravelTest {
    @Test
    fun autofocusCanReacquireAfterFailureWithoutInterruptingSuccessfulLocks() {
        for (timeout in listOf(false, true)) {
            assertTrue(shouldReleaseFailedAfLock(CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED, timeout))
            for (state in listOf(null, CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED, CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED)) {
                assertEquals(false, shouldReleaseFailedAfLock(state, timeout))
            }
            for (state in listOf(CameraMetadata.CONTROL_AF_STATE_ACTIVE_SCAN, CameraMetadata.CONTROL_AF_STATE_PASSIVE_SCAN,
                CameraMetadata.CONTROL_AF_STATE_PASSIVE_UNFOCUSED, CameraMetadata.CONTROL_AF_STATE_INACTIVE)) {
                assertEquals(timeout, shouldReleaseFailedAfLock(state, timeout))
            }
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
