package com.mobiledivecontrol.ui.camera

import java.nio.ByteBuffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CinematicMeterTest {
    @Test
    fun cachedSamplesFollowTheCurrentFrameLayoutAndLimit() {
        val meter = CinematicExposureController()
        val frame = ByteBuffer.allocateDirect(18)
        frame.put(1, 255.toByte()) // First pixel is green.
        frame.put(8, 255.toByte()) // The other pixel is red at stride 8.
        frame.position(1)

        val green = meter.meter(frame, 1, 1, 16, 8)
        assertEquals(0.7152, green.meanLinearLuma, 0.000001)
        assertEquals(1.0, green.clippedFraction, 0.0)

        val twoPixels = meter.meter(frame, 2, 1, 16, 8)
        assertEquals((0.7152 + 0.2126) / 2, twoPixels.meanLinearLuma, 0.000001)
        assertEquals(1.0, twoPixels.clippedFraction, 0.0)

        frame.limit(10)
        val truncated = meter.meter(frame, 2, 1, 16, 8)
        assertEquals(0.7152 / 2, truncated.meanLinearLuma, 0.000001)
        assertEquals(0.5, truncated.clippedFraction, 0.0)

        frame.limit(18)
        val paddedRows = meter.meter(frame, 1, 2, 8, 4)
        assertEquals(twoPixels.meanLinearLuma, paddedRows.meanLinearLuma, 0.000001)
        assertEquals(1, frame.position())
    }

    @Test
    fun unaddressableSamplesCannotWrapIntoTheBuffer() {
        val frame = ByteBuffer.wrap(ByteArray(8) { 255.toByte() })
        val meter = CinematicExposureController()
        assertEquals(CinematicExposureController.Meter(0.0, 0.0),
            meter.meter(frame, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
    }
}
