package com.mobiledivecontrol.ui.camera

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Portrait EV: Samsung BOKEH is used only for an EV its extension session actually applies. */
class SamsungBokehExposureTest {
    private val portraitLadder = (-40..40).map { it / 10f }

    @Test
    fun anExtensionWithoutEvSupportHonoursOnlyZero() {
        // The S25 BOKEH extension reports no exposure-compensation support.
        assertTrue(bokehHonoursEv(0f, null, 0f))
        assertTrue(bokehHonoursEv(-0f, null, 0f))
        for (ev in portraitLadder - 0f) assertFalse(bokehHonoursEv(ev, null, 0f), "ev=$ev")
        assertFalse(bokehHonoursEv(1f, -20..20, 0f))
    }

    @Test
    fun anExtensionWithEvSupportHonoursOnlyItsOwnRange() {
        val range = -20..20
        val step = 0.1f
        for (ev in portraitLadder) {
            assertTrue(bokehHonoursEv(ev, range, step) == (kotlin.math.abs(ev) <= 2.0f + 1e-6f), "ev=$ev")
        }
        assertFalse(bokehHonoursEv(Float.NaN, range, step))
        assertFalse(bokehHonoursEv(Float.POSITIVE_INFINITY, range, step))
    }
}
