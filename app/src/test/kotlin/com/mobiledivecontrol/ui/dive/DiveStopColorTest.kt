package com.mobiledivecontrol.ui.dive

import androidx.compose.ui.graphics.Color
import com.mobiledivecontrol.core.*
import com.mobiledivecontrol.theme.DiveColors
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class DiveStopColorTest {
    private fun badge(depth: Double?, rate: Double?, phase: DiveStopPhase = DiveStopPhase.Holding,
                      returning: Boolean = false): StopBadge {
        val dive = DiveSession(0, DiveSettings(), phase = phase, stopStarted = true)
        val profile = DiveProfileState(active = dive, depthMeters = depth, sensorAvailable = depth != null,
            verticalMetersPerMinute = rate, returningFromDeep = returning)
        return stopBadge(profile, dive)
    }

    @Test fun `motion inside the normal band is quiet except on an ascent returning from deeper water`() {
        for (depth in listOf(4.5, 4.9, 5.0, 5.1, 5.5)) for (rate in listOf(null, -0.6, 0.0, 0.6)) {
            assertNull(badge(depth, rate).cue)
        }
        assertEquals(StopCue.Ascending, badge(5.1, -0.6, returning = true).cue)
        assertNull(badge(5.1, 0.0, returning = true).cue)
        assertNull(badge(5.0, -0.6, returning = true).cue)
        // Through the quiet band that ascent looks as it did at the deeper band's first step, and is one shared form.
        assertEquals(badge(5.51, -0.6, returning = true), badge(5.1, -0.6, returning = true))
        assertSame(badge(5.1, -0.6, returning = true), badge(5.4, -3.0, returning = true))
    }

    @Test fun `deeper guidance uses ten color steps and direction has its own color`() {
        assertEquals(11, (55..65).map { badge(it / 10.0, -1.0).color }.distinct().size)
        assertEquals(DiveColors.Success, badge(6.4, -0.6).triangleColor)
        assertEquals(DiveColors.Warning, badge(5.6, 0.6).triangleColor)
        assertEquals(StopCue.Ascend, badge(6.1, 0.0).cue)
        // With no motion known the deeper band gives its instruction, as for holding still, and no words about measuring.
        assertEquals(badge(6.1, 0.0), badge(6.1, null))
        assertEquals("", badge(6.1, null).status)
        assertEquals("TOO DEEP", badge(6.5, 0.0, DiveStopPhase.TooDeep).status)
    }

    @Test fun `shallow ascent stays red and recovery fades its flash independently of the row`() {
        fun shallow(d: Double, r: Double) = badge(d, r, DiveStopPhase.TooShallow)
        assertEquals(StopNotice.ShallowAscent, shallow(3.5, -0.6).notice)
        assertEquals(DiveColors.Critical, shallow(3.5, -0.6).color)
        assertEquals(DiveColors.Warning, shallow(3.5, -0.6).triangleColor)
        assertEquals(1f, shallow(3.5, 0.0).flash)
        assertTrue(shallow(3.8, 1.0).flash in 0.1f..0.9f)
        assertEquals(0f, shallow(4.25, 1.0).flash)
        assertEquals(Color.Yellow, shallow(4.25, 1.0).color)
        assertEquals(StopCue.Descending, shallow(4.9, 1.0).cue)
    }

    @Test fun `sinking while too shallow flashes green and amber and holding still stays red and amber`() {
        fun shallow(d: Double, r: Double?, target: Int = 5): StopBadge {
            val dive = DiveSession(0, DiveSettings(stopDepthMeters = target), phase = DiveStopPhase.TooShallow, stopStarted = true)
            return stopBadge(DiveProfileState(active = dive, depthMeters = d, sensorAvailable = true, verticalMetersPerMinute = r), dive)
        }
        val sinking = shallow(3.4, 0.6)
        assertEquals(StopNotice.Recovery, sinking.notice)
        assertEquals(StopCue.Descending, sinking.cue)
        assertEquals(DiveColors.Critical, sinking.color) // the row stays red
        assertEquals(DiveColors.Success, sinking.triangleColor) // the triangle's two colours
        assertEquals(DiveColors.Warning, flashColor(sinking))
        assertTrue(sinking.flash > 0f)
        // The same from the surface down to the limit, and for every stop depth.
        for (depth in listOf(0.0, 1.0, 3.0, 3.5)) assertEquals(sinking, shallow(depth, 0.6))
        for (target in 3..6) assertEquals(sinking, shallow(target - 1.5, 2.0, target))
        // Not yet sinking: the instruction keeps its red and amber warning; an ascent keeps its solid amber.
        val still = shallow(3.4, 0.0)
        assertEquals(StopCue.Descend, still.cue)
        assertEquals(DiveColors.Critical, still.triangleColor)
        assertEquals(DiveColors.Warning, flashColor(still))
        assertEquals(1f, still.flash)
        val rising = shallow(3.4, -0.6)
        assertEquals(DiveColors.Warning, rising.triangleColor)
        assertEquals(0f, rising.flash)
        // Before a motion is measured the row already gives the instruction, as for holding still.
        assertEquals(still, shallow(3.4, null))
        // Where the row itself changes with depth (the 0 m bench exercise), the amber fades into the row's colour.
        val part = shallow(3.8, 1.0)
        assertEquals(DiveColors.Success, part.triangleColor)
        assertEquals(androidx.compose.ui.graphics.lerp(part.color, DiveColors.Warning, part.flash), flashColor(part))
        assertNotEquals(DiveColors.Warning, flashColor(part))
        val faded = shallow(4.25, 1.0)
        assertEquals(0f, faded.flash)
        assertEquals(faded.color, faded.triangleColor)
        // Full strength is amber itself, as the blend gave it before.
        assertEquals(DiveColors.Warning, androidx.compose.ui.graphics.lerp(DiveColors.Critical, DiveColors.Warning, 1f))
        assertEquals(DiveColors.Critical, androidx.compose.ui.graphics.lerp(DiveColors.Critical, Color.Yellow, 0f))
    }

    @Test fun `too shallow with no motion known shows DESCEND and never MEASURING MOTION`() {
        fun shallow(d: Double, r: Double?, target: Int = 5): StopBadge {
            val dive = DiveSession(0, DiveSettings(stopDepthMeters = target), phase = DiveStopPhase.TooShallow, stopStarted = true)
            return stopBadge(DiveProfileState(active = dive, depthMeters = d, sensorAvailable = true, verticalMetersPerMinute = r), dive)
        }
        // No rate, or a rate that is not a number, with no earlier motion to go by reads as holding still,
        // at every depth this phase can show and for every stop depth.
        for (target in 3..6) for (tenths in 0..target * 10) {
            val depth = tenths / 10.0
            val still = shallow(depth, 0.0, target)
            assertEquals(StopCue.Descend, still.cue)
            assertEquals("", still.status)
            for (rate in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY))
                assertEquals(still, shallow(depth, rate, target), "$target $depth $rate")
        }
        // At or above the limit that is the red row with its red and amber DESCEND triangle.
        val waiting = shallow(3.4, null)
        assertEquals(StopNotice.Shallow, waiting.notice)
        assertEquals(DiveColors.Critical, waiting.color)
        assertEquals(DiveColors.Critical, waiting.triangleColor)
        assertEquals(DiveColors.Warning, flashColor(waiting))
        assertEquals(1f, waiting.flash)
        // A measured motion keeps its own form, and no motion brings the words back in this phase.
        assertEquals(StopCue.Descending, shallow(3.4, 0.6).cue)
        assertEquals(StopNotice.ShallowAscent, shallow(3.4, -0.6).notice)
        for (tenths in 0..60) for (rate in listOf(null, Double.NaN, -3.0, -0.6, 0.0, 0.6, 3.0))
            assertFalse("MEASURING" in shallow(tenths / 10.0, rate).status)
    }

    @Test fun `no row waits on a rate and the motion from before a break stands in until a new one exists`() {
        for (phase in listOf(DiveStopPhase.Holding, DiveStopPhase.TooShallow, DiveStopPhase.TooDeep)) for (target in listOf(3, 5, 6))
            for (tenths in 0..120) for (fromDeep in listOf(false, true)) for (fromShallow in listOf(false, true)) {
                val depth = tenths / 10.0
                val dive = DiveSession(0, DiveSettings(stopDepthMeters = target), phase = phase, stopStarted = true)
                fun at(rate: Double?, last: StopMotion = StopMotion.Measuring) = stopBadge(DiveProfileState(active = dive,
                    depthMeters = depth, sensorAvailable = true, verticalMetersPerMinute = rate, returningFromDeep = fromDeep,
                    returningFromShallow = fromShallow, lastMotion = last), dive)
                val where = "$phase $target $depth"
                for (rate in listOf(null, Double.NaN, Double.POSITIVE_INFINITY)) {
                    // What the diver was doing before the break shows exactly as it did while it was measured.
                    assertEquals(at(-0.6), at(rate, StopMotion.Ascending), where)
                    assertEquals(at(0.6), at(rate, StopMotion.Descending), where)
                    assertEquals(at(0.0), at(rate, StopMotion.Steady), where)
                    // With no motion known the row gives its instruction, as for holding still.
                    assertEquals(at(0.0), at(rate), where)
                }
                // A measured motion is never overridden by an older one.
                assertEquals(at(0.6), at(0.6, StopMotion.Ascending), where)
                assertEquals(at(-0.6), at(-0.6, StopMotion.Descending), where)
                assertEquals(at(0.0), at(0.0, StopMotion.Descending), where)
                for (rate in listOf(null, -0.6, 0.0, 0.6)) for (last in StopMotion.entries)
                    assertFalse("MEASURING" in at(rate, last).status, where)
            }
        // The paused row names itself when the diver is not moving the right way or no motion is known.
        assertEquals("TOO DEEP", badge(6.8, null, DiveStopPhase.TooDeep).status)
        assertEquals(badge(6.8, 0.0, DiveStopPhase.TooDeep), badge(6.8, null, DiveStopPhase.TooDeep))
        // The DIVE CONTINUING card names a known motion and says nothing about an unknown one.
        assertEquals(" · ↓ DESCENDING", continuationMotion(StopMotion.Descending))
        assertEquals(" · ↑ ASCENDING", continuationMotion(StopMotion.Ascending))
        assertEquals(" · STEADY", continuationMotion(StopMotion.Steady))
        assertEquals("", continuationMotion(StopMotion.Measuring))
    }

    @Test fun `above the target the countdown warms to yellow by the too-shallow limit`() {
        // The owner's numbers for the default 5 m stop: green at 5.0 m, yellow as 3.5 m arrives.
        for (rate in listOf(null, -0.6, 0.0, 0.6)) {
            for (depth in listOf(5.0, 5.2, 5.5)) assertEquals(DiveColors.Success, badge(depth, rate).color)
            assertEquals(Color.Yellow, badge(3.51, rate).color)
        }
        val shades = (36..49).reversed().map { badge(it / 10.0, 0.0).color }
        assertEquals(14, shades.distinct().size)
        // Each 0.1 m toward the surface is one step further from green and one nearer yellow.
        val redder = (listOf(DiveColors.Success) + shades + Color.Yellow).map { it.red }
        assertEquals(redder.sorted(), redder)
        assertTrue(redder.zipWithNext().all { (deeper, shallower) -> shallower > deeper })
        // The countdown itself is unchanged: same notice, no instruction text, no flash.
        for (depth in listOf(4.9, 4.2, 3.6)) badge(depth, -1.0).let {
            assertEquals(StopNotice.Countdown, it.notice)
            assertEquals("", it.status)
            assertEquals(0f, it.flash)
        }
    }

    @Test fun `from one metre above the target a measured ascent is named`() {
        for (depth in listOf(4.0, 3.9, 3.6)) {
            assertEquals(StopCue.Ascending, badge(depth, -0.6).cue)
            assertEquals(DiveColors.Warning, badge(depth, -0.6).triangleColor)
            // Holding still, sinking back or not yet measured is not an ascent.
            for (rate in listOf(null, -0.5, 0.0, 0.6)) assertNull(badge(depth, rate).cue)
        }
        for (depth in listOf(4.1, 4.5, 4.9, 5.0)) assertNull(badge(depth, -3.0).cue)
        // The cue arrives with the 0.1 m step that the depth readout shows as 4.0 m.
        assertEquals(StopCue.Ascending, badge(4.04, -1.0).cue)
        assertNull(badge(4.06, -1.0).cue)
    }

    @Test fun `the ascent warning moves with a custom target`() {
        fun custom(target: Int, depth: Double, rate: Double?): StopBadge {
            val dive = DiveSession(0, DiveSettings(stopDepthMeters = target), phase = DiveStopPhase.Holding, stopStarted = true)
            return stopBadge(DiveProfileState(active = dive, depthMeters = depth, sensorAvailable = true,
                verticalMetersPerMinute = rate), dive)
        }
        for (target in 3..6) {
            assertEquals(DiveColors.Success, custom(target, target.toDouble(), -1.0).color)
            assertEquals(Color.Yellow, custom(target, target - 1.49, -1.0).color)
            assertNull(custom(target, target - 0.9, -1.0).cue)
            assertEquals(StopCue.Ascending, custom(target, target - 1.0, -1.0).cue)
        }
    }

    @Test fun `a depth that is not a number stays a plain green countdown`() {
        for (rate in listOf(null, -1.0, 0.0, 1.0)) {
            assertEquals(DiveColors.Success, badge(Double.NaN, rate).color)
            assertNull(badge(Double.NaN, rate).cue)
        }
        // Out-of-range depths saturate at the last step of each band instead of indexing past it.
        assertEquals(Color.Yellow, badge(Double.NEGATIVE_INFINITY, 0.0).color)
        assertEquals(Color.Yellow, badge(-1e300, 0.0).color)
        assertEquals(DiveColors.Warning, badge(Double.POSITIVE_INFINITY, 0.0).color)
        assertEquals(DiveColors.Warning, badge(1e300, 0.0).color)
    }

    @Test fun `after rising above the band the countdown is back just below the limit with time added`() {
        // The owner's Depth Lab sequence: a stop under way, up to 3.4 m, a pause there, then down again.
        var profile = DiveProfileState()
        var now = 0L
        fun at(depth: Double): StopBadge {
            now += 1000
            profile = DiveProfileTracker.sample(profile, depth, now, 1_700_000_000_000 + now)
            return stopBadge(profile, profile.active!!)
        }
        listOf(2.0, 14.0, 8.0, 5.0, 5.0, 5.0).forEach { at(it) }
        assertEquals(178, profile.active!!.remainingSeconds)
        at(4.2)
        assertEquals(StopNotice.ShallowAscent, at(3.4).notice)
        assertEquals(237, profile.active!!.remainingSeconds) // 177 left, and the minute added
        repeat(5) { at(3.4) }
        assertEquals(StopNotice.Shallow, at(3.4).notice)
        val sinking = at(3.5) // still at the limit: red, and the descent is named
        assertEquals(StopNotice.Recovery, sinking.notice)
        assertEquals(StopCue.Descending, sinking.cue)
        assertEquals(DiveColors.Critical, sinking.color)
        val back = at(3.6) // counting again, and the descent stays named: green triangle, amber second colour
        assertEquals(StopNotice.Countdown, back.notice)
        assertEquals(StopCue.Descending, back.cue)
        assertEquals(DiveColors.Success, back.triangleColor)
        assertEquals(14 / 15f, back.flash)
        assertEquals(237, profile.active!!.remainingSeconds)
        val deeper = at(4.7) // where the clock used to stay frozen under TOO SHALLOW
        assertEquals(StopNotice.Countdown, deeper.notice)
        assertEquals(StopCue.Descending, deeper.cue)
        assertEquals(3 / 15f, deeper.flash)
        assertEquals(236, profile.active!!.remainingSeconds)
        at(4.7)
        assertEquals(235, profile.active!!.remainingSeconds)
        // At the target the plain green countdown is back, and a later descent inside the band is quiet.
        val home = at(5.0)
        assertNull(home.cue)
        assertEquals(DiveColors.Success, home.color)
        repeat(6) { at(4.5) }
        at(4.6)
        assertEquals(StopMotion.Descending, stopMotion(profile.verticalMetersPerMinute))
        assertNull(at(4.7).cue)
    }

    @Test fun `coming back down from the too-shallow limit the descent flashes green until the target reads again`() {
        fun back(depth: Double, rate: Double?, returning: Boolean = true, target: Int = 5): StopBadge {
            val dive = DiveSession(0, DiveSettings(stopDepthMeters = target), phase = DiveStopPhase.Holding, stopStarted = true)
            return stopBadge(DiveProfileState(active = dive, depthMeters = depth, sensorAvailable = true,
                verticalMetersPerMinute = rate, returningFromShallow = returning), dive)
        }
        // Every 0.1 m from just below the limit to just above the target.
        val depths = (36..49).map { it / 10.0 }
        val steps = depths.map { back(it, 0.6) }
        for ((depth, step) in depths.zip(steps)) {
            // The row is the countdown's own, colour included; only the triangle is added.
            assertEquals(badge(depth, 0.0).copy(cue = StopCue.Descending, triangleColor = DiveColors.Success, flash = step.flash), step)
            assertEquals(StopNotice.Countdown, step.notice)
            assertEquals(DiveColors.Success, step.triangleColor)
            // The second colour is amber blended into the row's colour by the distance still to go.
            assertEquals(androidx.compose.ui.graphics.lerp(step.color, DiveColors.Warning, step.flash), flashColor(step))
            // It keeps flashing all the way down: the two colours differ at every step.
            assertNotEquals(step.triangleColor, flashColor(step))
        }
        assertEquals((14 downTo 1).map { it / 15f }, steps.map { it.flash })
        // The second colour moves steadily from amber toward the resting green, and never reaches it.
        fun gap(c: Color) = DiveColors.Success.let { g -> kotlin.math.abs(c.red - g.red) + kotlin.math.abs(c.green - g.green) + kotlin.math.abs(c.blue - g.blue) }
        val gaps = listOf(gap(DiveColors.Warning)) + steps.map { gap(flashColor(it)) }
        assertTrue(gaps.zipWithNext().all { (shallower, deeper) -> deeper < shallower })
        assertTrue(gaps.last() > 0f)
        // The same instance for the same step, so an unchanged row is not redrawn.
        assertSame(back(4.2, 0.6), back(4.2, 3.0))
        // When the readout shows the target, and deeper, the plain countdown is back.
        for (depth in listOf(4.96, 5.0, 5.3)) assertNull(back(depth, 0.6).cue)
        // Only a measured descent, and only on the way back from the limit.
        for (depth in listOf(3.6, 4.2, 4.9)) {
            for (rate in listOf(null, 0.0, 0.5)) assertEquals(badge(depth, rate), back(depth, rate))
            assertEquals(badge(depth, 0.6), back(depth, 0.6, returning = false))
            assertNull(badge(depth, 0.6).cue)
        }
        // An ascent keeps its amber warning from 4.0 m up, and its quiet countdown below that.
        assertEquals(badge(3.9, -0.6), back(3.9, -0.6))
        assertEquals(StopCue.Ascending, back(3.9, -0.6).cue)
        assertNull(back(4.5, -0.6).cue)
        // The band moves with the selected stop depth.
        for (target in 3..6) {
            assertEquals(14 / 15f, back(target - 1.4, 2.0, target = target).flash)
            assertEquals(StopCue.Descending, back(target - 0.1, 2.0, target = target).cue)
            assertNull(back(target.toDouble(), 2.0, target = target).cue)
        }
    }

    @Test fun `the return arrows outlast a break in the readings and go when the depth shows a hold or the target`() {
        var profile = DiveProfileState()
        var now = 0L
        fun at(depth: Double, after: Long = 1000): StopBadge {
            now += after
            profile = DiveProfileTracker.sample(profile, depth, now, 1_700_000_000_000 + now)
            return stopBadge(profile, profile.active!!)
        }
        fun lose() { profile = DiveProfileTracker.unavailable(profile, now + 1) }
        // A stop under way, up to the too-shallow limit and a pause there, then sinking back: the green DESCENDING triangle.
        listOf(2.0, 14.0, 8.0, 5.0, 5.0).forEach { at(it) }
        repeat(6) { at(3.4) }
        listOf(3.6, 3.8, 4.0).forEach { at(it) }
        assertEquals(StopCue.Descending, at(4.2).cue)
        // A gap between two readings: the triangle is there at the first reading after it, before any new rate.
        val afterGap = at(4.4, 4000)
        assertNull(profile.verticalMetersPerMinute)
        assertEquals(StopCue.Descending, afterGap.cue)
        assertEquals(DiveColors.Success, afterGap.triangleColor)
        // The depth is lost outright and comes back, twice in a row with no rate between: still there.
        lose()
        assertEquals(StopNotice.DepthLost, stopBadge(profile, profile.active!!).notice)
        assertEquals(StopCue.Descending, at(4.5, 20_000).cue)
        lose()
        assertEquals(StopCue.Descending, at(4.5, 5000).cue)
        assertNull(profile.verticalMetersPerMinute)
        // A measured descent keeps it, and it goes when the depth confirms a hold: the rate window all at one depth.
        assertEquals(StopCue.Descending, at(4.6).cue)
        repeat(4) { assertEquals(StopCue.Descending, at(4.6).cue) }
        assertNull(at(4.6).cue)
        assertEquals(StopMotion.Steady, profile.likelyMotion)
        // A break after the hold shows the hold, and the descent is named again once the depth moves on.
        assertNull(at(4.6, 4000).cue)
        assertNull(at(4.7, 500).cue)
        assertEquals(StopCue.Descending, at(4.8, 500).cue)
        // The target ends it for good, break or no break.
        assertNull(at(5.0).cue)
        assertNull(at(4.8).cue)
        assertNull(at(4.9, 4000).cue)
        assertNull(at(4.95, 500).cue)

        // The same on the way up from deeper than the quiet band: the green ASCENDING triangle through 5.5 to 5.0 m.
        profile = DiveProfileState(); now = 0L
        listOf(2.0, 14.0, 8.0, 5.0, 5.0).forEach { at(it) }
        repeat(6) { at(6.2) }
        listOf(6.0, 5.8, 5.6).forEach { at(it) }
        val rising = at(5.4)
        assertEquals(StopCue.Ascending, rising.cue)
        assertEquals(DiveColors.Success, rising.triangleColor)
        assertEquals(rising, at(5.3, 4000))
        assertNull(profile.verticalMetersPerMinute)
        lose()
        assertEquals(rising, at(5.2, 10_000))
        assertEquals(rising, at(5.1))
        assertNull(at(5.0).cue)
        assertNull(at(5.2, 4000).cue)
    }

    @Test fun `decompression outranks lost depth and completion and rounds upward in displayed units`() {
        val dive = DiveSession(0, DiveSettings(), phase = DiveStopPhase.Complete, stopStarted = true)
        val state = DiveProfileState(active = dive, decompression = DecompressionState(history = DecoHistory.Tracking,
            readings = DecoReadings(0, 2.01, 0.0, false, 0.0)))
        assertEquals(StopNotice.Ceiling, stopBadge(state, dive).notice)
        assertEquals(StopNotice.Ceiling, stopBadge(DiveProfileTracker.unavailable(state), dive).notice)
        assertEquals("2.1 m", stopCeilingLabel(2.01, true))
        assertEquals("6.6 ft", stopCeilingLabel(2.01, false))
    }
}
