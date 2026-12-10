package com.mobiledivecontrol.ui.camera

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SamsungSlowMotionPolicyTest {
    @Test
    fun `only the measured phone family declares its high-speed sessions`() {
        assertTrue(SamsungSlowMotionPolicy.declares("samsung", "SM-S931W", 240))
        assertTrue(SamsungSlowMotionPolicy.declares("Samsung", "sm-s931b", 120))
        assertTrue(SamsungSlowMotionPolicy.declares("samsung", "SM-S931U1", 100))
        assertFalse(SamsungSlowMotionPolicy.declares("samsung", "SM-S931W", 99))
        assertFalse(SamsungSlowMotionPolicy.declares("samsung", "SM-S931W", 60))
        assertFalse(SamsungSlowMotionPolicy.declares("samsung", "SM-S931W", null))
        assertFalse(SamsungSlowMotionPolicy.declares("samsung", "SM-S931W", Int.MIN_VALUE))
        assertFalse(SamsungSlowMotionPolicy.declares("samsung", "SM-S921W", 240))
        assertFalse(SamsungSlowMotionPolicy.declares("samsung", "SM-S936B", 240))
        assertFalse(SamsungSlowMotionPolicy.declares("Google", "SM-S931W", 240))
    }

    @Test
    fun `manual controls are offered only in sessions the phone declares`() {
        assertTrue(SamsungSlowMotionPolicy.manualControls("samsung", "SM-S931W", 240))
        assertTrue(SamsungSlowMotionPolicy.manualControls("samsung", "SM-S931W", 100))
        assertFalse(SamsungSlowMotionPolicy.manualControls("samsung", "SM-S931W", 60))
        assertFalse(SamsungSlowMotionPolicy.manualControls("samsung", "SM-S931W", null))
        assertFalse(SamsungSlowMotionPolicy.manualControls("samsung", "SM-S921W", 240))
        assertFalse(SamsungSlowMotionPolicy.manualControls("Google", "Pixel 9", 240))
    }

    @Test
    fun `a lens that cannot focus gets the slow motion shooting mode at every declared rate`() {
        assertTrue(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S931W", 240, lensFocuses = false))
        assertTrue(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S931W", 120, lensFocuses = false))
        assertTrue(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S931W", 100, lensFocuses = false))
        assertFalse(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S931W", 60, lensFocuses = false))
        assertFalse(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S931W", null, lensFocuses = false))
        assertFalse(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S921W", 240, lensFocuses = false))
    }

    @Test
    fun `a lens that focuses gets the slow motion shooting mode only where it loses frames without it`() {
        assertTrue(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S931W", 240, lensFocuses = true))
        assertTrue(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S931W", Int.MAX_VALUE, lensFocuses = true))
        assertFalse(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S931W", 239, lensFocuses = true))
        assertFalse(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S931W", 120, lensFocuses = true))
        assertFalse(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S931W", 100, lensFocuses = true))
        assertFalse(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S931W", null, lensFocuses = true))
        assertFalse(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S931W", Int.MIN_VALUE, lensFocuses = true))
        assertFalse(SamsungSlowMotionPolicy.slowMotionShootingMode("samsung", "SM-S921W", 240, lensFocuses = true))
        assertFalse(SamsungSlowMotionPolicy.slowMotionShootingMode("Google", "SM-S931W", 240, lensFocuses = true))
    }

    @Test
    fun `an autofocus run starts where the lens is while that is inside the autofocus range`() {
        assertNull(SamsungSlowMotionPolicy.autofocusStartDiopters(lens = 4.0f, lastAutofocus = 2.0f, nearLimit = 10f))
        assertNull(SamsungSlowMotionPolicy.autofocusStartDiopters(lens = 0f, lastAutofocus = null, nearLimit = 10f))
        assertNull(SamsungSlowMotionPolicy.autofocusStartDiopters(lens = 9.99f, lastAutofocus = null, nearLimit = 10f))
        assertNull(SamsungSlowMotionPolicy.autofocusStartDiopters(lens = null, lastAutofocus = 4f, nearLimit = 10f))
    }

    @Test
    fun `from the near limit or past it a run starts at the last autofocus distance`() {
        assertEquals(4.03f, SamsungSlowMotionPolicy.autofocusStartDiopters(16.97f, 4.03f, 10f))
        assertEquals(4.03f, SamsungSlowMotionPolicy.autofocusStartDiopters(10f, 4.03f, 10f))
        assertEquals(0f, SamsungSlowMotionPolicy.autofocusStartDiopters(10f, 0f, 10f))
    }

    @Test
    fun `without a usable autofocus distance a run starts in the middle of the range`() {
        for (last in listOf(null, 10f, 16.97f, -1f, Float.NaN, Float.POSITIVE_INFINITY))
            assertEquals(5f, SamsungSlowMotionPolicy.autofocusStartDiopters(16.97f, last, 10f))
        assertEquals(5f, SamsungSlowMotionPolicy.autofocusStartDiopters(Float.NaN, null, 10f))
    }

    @Test
    fun `a lens without an autofocus range never waits`() {
        for (limit in listOf(null, 0f, -1f, Float.NaN, Float.POSITIVE_INFINITY))
            assertNull(SamsungSlowMotionPolicy.autofocusStartDiopters(16.97f, 4f, limit))
    }
}
