package com.mobiledivecontrol.ui.dive

import java.util.Locale
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals

class DiveTimeTest {
    private fun formatted(seconds: Long) = "%d:%02d".format(Locale.US, seconds / 60, seconds % 60)

    @Test fun `every clock value reads as the format printed it`() {
        for (seconds in 0L..40_000L) assertEquals(formatted(seconds), diveTime(seconds))
        for (seconds in listOf(359_999L, 360_000L, 5_999_999L, 6_000_000L, Int.MAX_VALUE.toLong(), Long.MAX_VALUE - 1, Long.MAX_VALUE,
            -1L, -9L, -10L, -59L, -60L, -61L, -3600L, Long.MIN_VALUE + 1, Long.MIN_VALUE))
            assertEquals(formatted(seconds), diveTime(seconds))
        assertEquals("0:00", diveTime(0))
        assertEquals("0:09", diveTime(9))
        assertEquals("4:30", diveTime(270))
        assertEquals("100:00", diveTime(6000))
    }
}
