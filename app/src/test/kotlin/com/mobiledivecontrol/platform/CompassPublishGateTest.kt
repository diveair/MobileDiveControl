package com.mobiledivecontrol.platform

import com.mobiledivecontrol.core.CameraBasis
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CompassPublishGateTest {
    private val basis = CameraBasis(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0)
    private val reading = CompassReading(120.0, CompassAccuracy.High, basis)

    @Test
    fun `first publish after start always goes through`() {
        assertTrue(compassReadingChanged(null, reading))
        assertTrue(compassReadingChanged(null, CompassReading()))
    }

    @Test
    fun `equal readings are suppressed`() {
        assertFalse(compassReadingChanged(reading, reading.copy()))
        assertFalse(compassReadingChanged(CompassReading(), CompassReading()))
    }

    @Test
    fun `any stable heading change publishes, wrap-safe`() {
        assertTrue(compassReadingChanged(reading, reading.copy(headingDegrees = 120.4)))
        assertTrue(compassReadingChanged(reading.copy(headingDegrees = 359.9), reading.copy(headingDegrees = 0.1)))
        assertFalse(compassReadingChanged(reading.copy(headingDegrees = 0.0), reading.copy(headingDegrees = 360.0)))
    }

    @Test
    fun `basis noise below epsilon is suppressed and above it publishes`() {
        val small = basis.copy(rightNorth = 0.004, forwardUp = -0.0049)
        assertFalse(compassReadingChanged(reading, reading.copy(cameraBasis = small)))
        assertTrue(compassReadingChanged(reading, reading.copy(cameraBasis = basis.copy(screenUpEast = 0.005))))
        assertTrue(compassReadingChanged(reading, reading.copy(cameraBasis = basis.copy(forwardUp = -0.01))))
        assertTrue(compassReadingChanged(reading, reading.copy(cameraBasis = basis.copy(rightEast = Double.NaN))))
    }

    @Test
    fun `heading or basis null-ness change publishes`() {
        assertTrue(compassReadingChanged(reading, reading.copy(headingDegrees = null)))
        assertTrue(compassReadingChanged(reading.copy(headingDegrees = null), reading))
        assertTrue(compassReadingChanged(reading, reading.copy(cameraBasis = null)))
        assertTrue(compassReadingChanged(reading.copy(cameraBasis = null), reading))
        assertFalse(compassReadingChanged(reading.copy(cameraBasis = null), reading.copy(cameraBasis = null)))
    }

    @Test
    fun `accuracy change publishes`() {
        assertTrue(compassReadingChanged(reading, reading.copy(accuracy = CompassAccuracy.Low)))
    }
}
