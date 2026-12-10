package com.mobiledivecontrol.ui.camera

import android.os.PowerManager.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CameraThermalPolicyTest {
    @Test fun `forecast halves the viewfinder before severe but never suspends the camera`() {
        val policy = CameraThermalPolicy()
        assertEquals(CameraThermalLoad.Normal, policy.update(THERMAL_STATUS_NONE, Float.NaN, 0))
        assertEquals(CameraThermalLoad.Normal, policy.update(THERMAL_STATUS_LIGHT, 0.86f, 10_000))
        assertEquals(CameraThermalLoad.Normal, policy.update(THERMAL_STATUS_MODERATE, 0.96f, 20_000))
        assertEquals(CameraThermalLoad.Reduced, policy.update(THERMAL_STATUS_MODERATE, 1.01f, 30_000))
        assertEquals(CameraThermalLoad.Reduced, policy.update(THERMAL_STATUS_MODERATE, 2.5f, 40_000))
        assertEquals(CameraThermalLoad.Reduced, policy.update(THERMAL_STATUS_SEVERE, Float.NaN, 50_000))
    }

    @Test fun `critical severity suspends the camera and recovery steps down after a stable interval`() {
        for (hot in THERMAL_STATUS_CRITICAL..THERMAL_STATUS_SHUTDOWN) {
            val policy = CameraThermalPolicy()
            assertEquals(CameraThermalLoad.Normal, policy.update(THERMAL_STATUS_MODERATE, Float.NaN, 0))
            assertEquals(CameraThermalLoad.Cooling, policy.update(hot, Float.NaN, 1))
            assertEquals(CameraThermalLoad.Cooling, policy.update(THERMAL_STATUS_SEVERE, Float.NaN, 2))
            assertEquals(CameraThermalLoad.Cooling, policy.update(THERMAL_STATUS_SEVERE, Float.NaN, 30_001))
            assertEquals(CameraThermalLoad.Reduced, policy.update(THERMAL_STATUS_SEVERE, Float.NaN, 30_002))
            assertEquals(CameraThermalLoad.Reduced, policy.update(THERMAL_STATUS_MODERATE, 0.99f, 40_000))
            assertEquals(CameraThermalLoad.Normal, policy.update(THERMAL_STATUS_MODERATE, 0.99f, 70_000))
        }
    }

    @Test fun `a new spike restarts the recovery clock`() {
        val policy = CameraThermalPolicy()
        assertEquals(CameraThermalLoad.Cooling, policy.update(THERMAL_STATUS_CRITICAL, Float.NaN, 0))
        policy.update(THERMAL_STATUS_SEVERE, Float.NaN, 10_000)
        policy.update(THERMAL_STATUS_EMERGENCY, Float.NaN, 30_000)
        policy.update(THERMAL_STATUS_SEVERE, Float.NaN, 40_000)
        assertEquals(CameraThermalLoad.Cooling, policy.update(THERMAL_STATUS_SEVERE, Float.NaN, 69_999))
        assertEquals(CameraThermalLoad.Reduced, policy.update(THERMAL_STATUS_SEVERE, Float.NaN, 70_000))
    }

    @Test fun `a hot forecast alone keeps a cooling camera reduced but never cooling`() {
        val policy = CameraThermalPolicy()
        assertEquals(CameraThermalLoad.Cooling, policy.update(THERMAL_STATUS_CRITICAL, Float.NaN, 0))
        assertEquals(CameraThermalLoad.Cooling, policy.update(THERMAL_STATUS_NONE, 1.2f, 1))
        assertEquals(CameraThermalLoad.Cooling, policy.update(THERMAL_STATUS_NONE, 1.2f, 30_000))
        assertEquals(CameraThermalLoad.Reduced, policy.update(THERMAL_STATUS_NONE, 1.2f, 30_001))
        assertEquals(CameraThermalLoad.Reduced, policy.update(THERMAL_STATUS_NONE, 0.99f, 30_002))
        assertEquals(CameraThermalLoad.Reduced, policy.update(THERMAL_STATUS_NONE, 0.99f, 60_001))
        assertEquals(CameraThermalLoad.Normal, policy.update(THERMAL_STATUS_NONE, 0.99f, 60_002))
    }

    @Test fun `warm preview preserves native low rates and presents evenly at thirty from sixty or one twenty`() {
        for (fps in listOf(15, 24, 25, 30, 60, 120)) {
            var previous = 0L
            val frames = (1..fps).filter { i ->
                val timestamp = i * 1_000_000_000L / fps + if (i % 2 == 0) 500_000L else 0L
                if (skipWarmPreviewFrame(true, previous, timestamp)) false else {
                    previous = timestamp
                    true
                }
            }
            assertEquals(minOf(30, fps), frames.size)
            assertTrue(frames.zipWithNext().all { (a, b) -> b - a == maxOf(1, fps / 30) })
        }
        assertTrue(skipWarmPreviewFrame(false, 100, 100))
        assertFalse(skipWarmPreviewFrame(true, Long.MAX_VALUE, 1))
        assertFalse(skipWarmPreviewFrame(false, 100, 101))
    }
}
