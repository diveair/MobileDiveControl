package com.mobiledivecontrol.ui.dive

import kotlin.math.roundToInt
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class DiveAlertLayerTest {
    private val gap = 24

    /** Where the stacked layout put an alert: centred in what the strip left, 8 dp clear at each end. */
    private fun stackedTop(screen: Int, height: Int, stripBottom: Int): Int {
        val slot = screen - stripBottom - 2 * gap
        return stripBottom + gap + ((slot - height) / 2f).roundToInt()
    }

    @Test fun `the reminder holds the centre line whether or not the stop strip shows`() {
        // Galaxy S25 in landscape: 1080 px tall, the strip ending near 300 px, the reminder about 220 px.
        val centred = alertTop(1080, 220, gap)
        assertEquals(430, centred)
        for (stripBottom in listOf(0, 180, 294, 330, 400)) assertEquals(centred, alertTop(1080, 220, stripBottom + gap))
        // The stacked layout put it 147 px lower once the strip appeared: the jump, and the low reminder.
        assertEquals(430, stackedTop(1080, 220, 0))
        assertEquals(577, stackedTop(1080, 220, 294))
    }

    @Test fun `with no strip every alert sits where it always did`() {
        for (screen in listOf(720, 1080, 1440)) for (height in 0..screen - 2 * gap)
            assertEquals(stackedTop(screen, height, 0), alertTop(screen, height, gap))
    }

    @Test fun `an alert is never over the strip, never lower than before and never off the bottom`() {
        for (screen in listOf(720, 1080, 1440)) for (stripBottom in listOf(150, 294, 420)) {
            val clear = stripBottom + gap
            val slot = screen - clear - gap
            for (height in 0..slot) {
                val top = alertTop(screen, height, clear)
                assertTrue(top >= clear)
                assertTrue(top <= stackedTop(screen, height, stripBottom))
                assertTrue(top + height <= screen - gap)
            }
            // A card that fills the room under the strip starts exactly where it did.
            assertEquals(stackedTop(screen, slot, stripBottom), alertTop(screen, slot, clear))
        }
    }

    @Test fun `odd sizes and impossible ones stay in range`() {
        assertEquals(435, alertTop(1080, 211, gap))
        assertEquals(gap, alertTop(1080, 5000, gap))
        assertEquals(gap, alertTop(0, 0, gap))
        assertEquals(0, alertTop(0, 0, 0))
        assertEquals(Int.MAX_VALUE, alertTop(1080, 100, Int.MAX_VALUE))
    }
}
