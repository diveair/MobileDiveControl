package com.mobiledivecontrol.ui.camera

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnalysisBindMemoTest {
    @Test
    fun `stream combination rejection is memoized`() {
        assertTrue(isDeterministicStreamCombinationRejection(
            "No supported surface combination is found for camera device - Id : 0.  May be attempting to bind too many use cases.",
        ))
    }

    @Test
    fun `transient, HDR and physical camera failures are not memoized`() {
        assertFalse(isDeterministicStreamCombinationRejection(null))
        assertFalse(isDeterministicStreamCombinationRejection(""))
        assertFalse(isDeterministicStreamCombinationRejection("CameraUnavailableException: ERROR_CAMERA_IN_USE"))
        assertFalse(isDeterministicStreamCombinationRejection("Camera is unavailable: CAMERA_DISCONNECTED"))
        assertFalse(isDeterministicStreamCombinationRejection("Unsupported dynamic range HLG_10_BIT for camera 2"))
        assertFalse(isDeterministicStreamCombinationRejection("No available camera can be found"))
    }
}
