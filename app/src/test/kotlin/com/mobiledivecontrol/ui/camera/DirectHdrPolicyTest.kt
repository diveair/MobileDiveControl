package com.mobiledivecontrol.ui.camera

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DirectHdrPolicyTest {
    private fun shape(allowed: Boolean = true, hlg10: Boolean = true, uncropped: Boolean = true) =
        DirectHdrPolicy.directShape(allowed, hlg10, uncropped)

    private fun fps(shape: Boolean = true, fps: Int? = 60, variableRate: Boolean = false) =
        DirectHdrPolicy.directRecordingFps(shape, fps, variableRate)

    @Test
    fun `only an uncropped 16x9 HLG graph has the direct shape`() {
        assertTrue(shape())
        assertFalse(shape(hlg10 = false))
        assertFalse(shape(uncropped = false))
    }

    @Test
    fun `a phone or build that may not use it keeps the CameraX workaround`() {
        assertFalse(shape(allowed = false))
        assertNull(fps(shape = false))
    }

    @Test
    fun `the direct route needs one fixed rate to declare`() {
        assertEquals(60, fps())
        assertEquals(30, fps(fps = 30))
        assertNull(fps(variableRate = true))
        assertNull(fps(fps = null))
        assertNull(fps(fps = 0))
        assertNull(fps(fps = -60))
    }

    private fun sdr(
        allowed: Boolean = true,
        sdr: Boolean = true,
        uncropped: Boolean = true,
        stabilized: Boolean = false,
        fps: Int? = 60,
        variableRate: Boolean = false,
    ) = DirectHdrPolicy.declaredSdrFps(allowed, sdr, uncropped, stabilized, fps, variableRate)

    @Test
    fun `only the measured SDR graph declares its rate`() {
        assertEquals(60, sdr())
        assertNull(sdr(allowed = false))
        assertNull(sdr(sdr = false))
        assertNull(sdr(uncropped = false))
        assertNull(sdr(stabilized = true))
        assertNull(sdr(variableRate = true))
        assertNull(sdr(fps = 30))
        assertNull(sdr(fps = 59))
        assertNull(sdr(fps = 120))
        assertNull(sdr(fps = null))
    }

    @Test
    fun `a heartbeat is stale when missing or older than the freshness window`() {
        assertTrue(DirectHdrPolicy.heartbeatStale(0L, 10_000L, 2_000L))
        assertTrue(DirectHdrPolicy.heartbeatStale(8_000L, 10_000L, 2_000L))
        assertFalse(DirectHdrPolicy.heartbeatStale(8_001L, 10_000L, 2_000L))
        // Written after "now" was sampled on another thread: fresh, and the subtraction cannot wrap.
        assertFalse(DirectHdrPolicy.heartbeatStale(10_005L, 10_000L, 2_000L))
    }

    @Test
    fun `a take is stalled only when neither the encoder nor the preview has a frame`() {
        assertTrue(DirectHdrPolicy.takeStalled(false, 0L, 10_000L, 2_000L))
        assertTrue(DirectHdrPolicy.takeStalled(false, 7_000L, 10_000L, 2_000L))
        assertFalse(DirectHdrPolicy.takeStalled(false, 9_000L, 10_000L, 2_000L))
        assertFalse(DirectHdrPolicy.takeStalled(true, 0L, 10_000L, 2_000L))
    }
}
