package com.mobiledivecontrol.core

import java.time.Instant
import kotlin.test.*

class DiveProfileTest {
    @Test fun `depth warnings begin at one and a half metres either side of the selected stop`() {
        for (target in 3..6) {
            val depth = target.toDouble()
            assertEquals(StopDepthZone.OnTarget, stopDepthZone(depth - 1.499, depth))
            assertEquals(StopDepthZone.OnTarget, stopDepthZone(depth + 1.499, depth))
            assertEquals(StopDepthZone.TooShallow, stopDepthZone(depth - 1.5, depth))
            assertEquals(StopDepthZone.TooDeep, stopDepthZone(depth + 1.5, depth))
        }
        assertEquals(StopDepthZone.Unknown, stopDepthZone(null, 5.0))
        assertEquals(StopDepthZone.OnTarget, stopDepthZone(0.0, 0.0))
    }
    @Test fun `requested live surface trigger uses actual samples and the same three minute timer`() {
        var now = 1_000L
        val core = ControlCore(monotonicMs = { now }, triggerSafetyStopAtSurface = true)
        fun freshSurface() {
            core.updateSensor(SensorUpdate.WaterPressure(STANDARD_SURFACE_PRESSURE_KPA))
        }
        freshSurface()
        assertEquals(DiveStopPhase.Holding, core.state.diveProfile.active!!.phase)
        assertEquals(0, core.state.diveProfile.active!!.settings.stopDepthMeters)
        assertEquals(DiveStopAlert.Started, core.state.diveProfile.lastAlert)
        repeat(179) { now += 1000; freshSurface() }
        assertEquals(1, core.state.diveProfile.active!!.remainingSeconds)
        now += 1000; freshSurface()
        assertEquals(DiveStopPhase.Complete, core.state.diveProfile.active!!.phase)
        assertEquals(DiveStopAlert.Completed, core.state.diveProfile.lastAlert)
        repeat(60) { now += 1000; freshSurface() }
        assertNotNull(core.state.diveProfile.active) // completion remains visible on the surface
        val restored = DiveProfileCodec.decode(DiveProfileCodec.encode(core.state.diveProfile))
        assertEquals(0, restored.active!!.settings.stopDepthMeters)
        now += 3000
        assertFalse(core.tickDiveProfile().state.diveProfile.sensorAvailable)
    }

    private class Dive(settings: DiveSettings = DiveSettings()) {
        var state = DiveProfileState(settings = settings)
        var now = 0L
        fun at(depth: Double, after: Long = 1000): DiveProfileState {
            now += after
            state = DiveProfileTracker.sample(state, depth, now, 1_700_000_000_000 + now)
            return state
        }
        fun ascend() { at(2.0); at(5.0); at(12.0); at(30.0); at(8.0); at(6.0); at(5.0) }
    }

    @Test fun `descent through stop depth never starts or credits a stop`() {
        val d = Dive()
        listOf(2.0, 4.0, 5.0, 6.0, 12.0, 30.0).forEach { d.at(it) }
        assertEquals(DiveStopPhase.Armed, d.state.active!!.phase)
        assertEquals(0, d.state.active!!.stopElapsedMs)
        assertEquals(0, d.state.alertSequence)
    }

    @Test fun `ascent triggers once and completion needs all 180 fresh seconds`() {
        val d = Dive(); d.ascend()
        assertEquals(DiveStopAlert.Started, d.state.lastAlert)
        assertEquals(180, d.state.active!!.remainingSeconds)
        repeat(179) { d.at(5.0) }
        assertEquals(1, d.state.active!!.remainingSeconds)
        assertEquals(DiveStopPhase.Holding, d.state.active!!.phase)
        d.at(5.0)
        assertEquals(DiveStopPhase.Complete, d.state.active!!.phase)
        assertEquals(DiveStopAlert.Completed, d.state.lastAlert)
        val sequence = d.state.alertSequence
        repeat(30) { d.at(5.0) }
        assertEquals(sequence, d.state.alertSequence)
    }

    @Test fun `rising above the band adds a minute and counting resumes just below the limit`() {
        val d = Dive(); d.ascend(); d.at(4.0); d.at(6.0)
        assertEquals(2000, d.state.active!!.stopElapsedMs)
        assertEquals(178, d.state.active!!.remainingSeconds)
        d.at(3.5)
        assertEquals(DiveStopPhase.TooShallow, d.state.active!!.phase)
        assertEquals(238, d.state.active!!.remainingSeconds) // the first reading above the band adds the minute
        repeat(5) { d.at(3.5) }
        assertEquals(2000, d.state.active!!.stopElapsedMs)
        assertEquals(238, d.state.active!!.remainingSeconds)
        d.at(3.6)
        assertEquals(DiveStopPhase.Holding, d.state.active!!.phase)
        assertEquals(2000, d.state.active!!.stopElapsedMs) // an interval that began above the band earns nothing
        d.at(3.7)
        assertEquals(3000, d.state.active!!.stopElapsedMs)
        assertEquals(237, d.state.active!!.remainingSeconds)
        d.at(6.1)
        assertEquals(4000, d.state.active!!.stopElapsedMs)
        d.at(6.6)
        assertEquals(DiveStopPhase.TooDeep, d.state.active!!.phase)
        d.at(5.0)
        assertEquals(4000, d.state.active!!.stopElapsedMs)
        assertEquals(1, d.state.alertSequence)
    }

    @Test fun `time above the band is added once however often the limit is crossed`() {
        val d = Dive(); d.ascend(); d.at(5.0)
        repeat(10) { d.at(3.4); d.at(3.6) }
        assertEquals(DiveStopPhase.Holding, d.state.active!!.phase)
        assertEquals(10_000, d.state.active!!.stopShallowMs)
        assertEquals(1000, d.state.active!!.stopElapsedMs)
        assertEquals(239, d.state.active!!.remainingSeconds)
    }

    @Test fun `a minute above the band makes the stop one and a half times its length`() {
        val d = Dive(); d.ascend()
        repeat(59) { d.at(3.0) }
        assertEquals(59_000, d.state.active!!.stopShallowMs)
        assertEquals(240, d.state.active!!.remainingSeconds)
        d.at(3.0)
        assertEquals(270, d.state.active!!.remainingSeconds)
        repeat(600) { d.at(3.0) }
        assertEquals(DiveProfileTracker.STOP_SHALLOW_LIMIT_MS, d.state.active!!.stopShallowMs)
        assertEquals(270, d.state.active!!.remainingSeconds)
        assertEquals(270_000, d.state.active!!.stopRequiredMs)
        d.at(5.0)
        repeat(269) { d.at(5.0) }
        assertEquals(1, d.state.active!!.remainingSeconds)
        assertEquals(DiveStopPhase.Holding, d.state.active!!.phase)
        d.at(5.0)
        assertEquals(DiveStopPhase.Complete, d.state.active!!.phase)
        assertEquals(0, d.state.active!!.remainingSeconds)
        assertEquals(DiveStopAlert.Completed, d.state.lastAlert)
    }

    @Test fun `the added time follows the set stop length and the selected depth`() {
        assertEquals(0, DiveProfileTracker.stopExtensionMs(180, 0))
        assertEquals(0, DiveProfileTracker.stopExtensionMs(180, -1))
        assertEquals(0, DiveProfileTracker.stopExtensionMs(300, Long.MIN_VALUE))
        assertEquals(60_000, DiveProfileTracker.stopExtensionMs(180, 1))
        assertEquals(60_000, DiveProfileTracker.stopExtensionMs(300, 59_999))
        assertEquals(90_000, DiveProfileTracker.stopExtensionMs(180, 60_000))
        assertEquals(150_000, DiveProfileTracker.stopExtensionMs(300, 60_000))
        assertEquals(150_000, DiveProfileTracker.stopExtensionMs(300, Long.MAX_VALUE))
        // More time above the band never shortens the stop, for every length the settings accept.
        for (seconds in 180..300) assertTrue(DiveProfileTracker.stopExtensionMs(seconds, 60_000) >= 60_000)
        val d = Dive(DiveSettings(stopDepthMeters = 4, stopDurationSeconds = 300)); d.ascend(); d.at(4.0)
        d.at(2.6)
        assertEquals(DiveStopPhase.Holding, d.state.active!!.phase)
        assertEquals(299, d.state.active!!.remainingSeconds)
        d.at(2.5)
        assertEquals(DiveStopPhase.TooShallow, d.state.active!!.phase)
        assertEquals(359, d.state.active!!.remainingSeconds)
        repeat(59) { d.at(2.5) }
        assertEquals(449, d.state.active!!.remainingSeconds)
        d.at(2.6)
        assertEquals(DiveStopPhase.Holding, d.state.active!!.phase)
        assertEquals(449, d.state.active!!.remainingSeconds)
        d.at(2.6)
        assertEquals(448, d.state.active!!.remainingSeconds)
    }

    @Test fun `shallow time saturates and cannot wrap for any stored value`() {
        val d = Dive(); d.ascend()
        fun after(stored: Long): Long {
            d.state = d.state.copy(active = d.state.active!!.copy(stopShallowMs = stored))
            return d.at(3.0).active!!.stopShallowMs
        }
        for (stored in listOf(Long.MAX_VALUE, Long.MAX_VALUE - 500, 60_001L, 60_000L, 59_000L, 59_500L))
            assertEquals(60_000, after(stored))
        assertEquals(59_999, after(58_999))
        assertEquals(1000, after(0))
        assertEquals(999, after(-1))
        assertEquals(1, after(-1000))
        assertEquals(1, after(Long.MIN_VALUE))
    }

    @Test fun `a reading above the band after a gap adds the minute but counts no unobserved time`() {
        val d = Dive(); d.ascend(); d.at(5.0)
        d.state = DiveProfileTracker.tick(d.state, d.now + 3000, true)
        assertFalse(d.state.sensorAvailable)
        d.at(3.0, 120_000)
        assertEquals(DiveStopPhase.TooShallow, d.state.active!!.phase)
        assertEquals(1, d.state.active!!.stopShallowMs)
        assertEquals(1000, d.state.active!!.stopElapsedMs)
        assertEquals(239, d.state.active!!.remainingSeconds)
    }

    @Test fun `a new stop after a renewed descent starts without the added time`() {
        val d = Dive(); d.ascend(); d.at(3.0); d.at(5.0)
        repeat(239) { d.at(5.0) }
        assertEquals(DiveStopPhase.Holding, d.state.active!!.phase)
        d.at(5.0)
        assertEquals(DiveStopPhase.Complete, d.state.active!!.phase)
        assertEquals(1000, d.state.active!!.stopShallowMs)
        d.at(12.0)
        assertEquals(DiveStopPhase.Armed, d.state.active!!.phase)
        assertEquals(0, d.state.active!!.stopShallowMs)
        assertEquals(0, d.state.active!!.stopElapsedMs)
        assertEquals(180, d.state.active!!.remainingSeconds)
    }

    @Test fun `a lengthened stop is saved in the unchanged format`() {
        val done = Dive(); done.ascend(); done.at(3.0); done.at(5.0); repeat(240) { done.at(5.0) }
        assertEquals(DiveStopPhase.Complete, done.state.active!!.phase)
        assertEquals(240_000, done.state.active!!.stopElapsedMs)
        val bytes = DiveProfileCodec.encode(done.state)
        assertEquals(6, java.nio.ByteBuffer.wrap(bytes).getInt(4)) // builds without this rule still read it
        val restored = DiveProfileCodec.decode(bytes)
        assertEquals(DiveStopPhase.Complete, restored.active!!.phase)
        assertEquals(180_000, restored.active!!.stopElapsedMs)
        assertEquals(0, restored.active!!.remainingSeconds)
        // Unfinished, with more credit than the set stop time: restarts at the set time, as any restored stop does.
        val open = Dive(); open.ascend(); open.at(3.0); open.at(5.0); repeat(200) { open.at(5.0) }
        assertEquals(200_000, open.state.active!!.stopElapsedMs)
        assertEquals(DiveStopPhase.Holding, open.state.active!!.phase)
        val again = DiveProfileCodec.decode(DiveProfileCodec.encode(open.state))
        assertEquals(0, again.active!!.stopElapsedMs)
        assertEquals(0, again.active!!.stopShallowMs)
        assertEquals(180, again.active!!.remainingSeconds)
    }

    @Test fun `deep return arrow history ends at the target and depth loss only advances the manual clock`() {
        val d = Dive(); d.ascend(); repeat(5) { d.at(5.0) }
        assertFalse(d.at(5.1).returningFromDeep)
        assertTrue(d.at(6.1).returningFromDeep)
        repeat(8) { d.at(6.1) }
        for (depth in listOf(5.5, 5.2, 5.1)) assertTrue(d.at(depth).returningFromDeep)
        // Neither a gap in the readings nor a lost depth ends it short of the target.
        assertTrue(d.at(5.2, 3000).returningFromDeep)
        d.state = DiveProfileTracker.unavailable(d.state, d.now + 1)
        assertTrue(d.state.returningFromDeep)
        assertTrue(d.at(5.1, 30_000).returningFromDeep)
        assertFalse(d.at(5.0004).returningFromDeep)
        assertFalse(d.at(5.3, 3000).returningFromDeep)
        val session = d.state.active!!
        d.state = DiveProfileTracker.tick(d.state, d.now + 3000, true)
        val anchor = d.state.depthLossStartedMs!!
        assertEquals(session.remainingSeconds.toLong() - 6, d.state.manualRemainingSeconds(anchor + 6000))
        assertEquals(0L, d.state.manualRemainingSeconds(anchor + 300_000))
        assertEquals(anchor, DiveProfileTracker.unavailable(d.state, anchor + 300_000).depthLossStartedMs)
        assertEquals(session.stopElapsedMs, d.at(5.0, 310_000).active!!.stopElapsedMs)
        assertNull(d.state.depthLossStartedMs)
        assertNotEquals(DiveStopPhase.Complete, d.state.active!!.phase)
    }

    @Test fun `shallow return arrow history starts at the limit and ends when the target reads again`() {
        val d = Dive(); d.ascend(); repeat(5) { d.at(5.0) }
        // Rising and sinking inside the band is not a return from too shallow.
        for (depth in listOf(4.5, 3.6, 4.2)) assertFalse(d.at(depth).returningFromShallow)
        // The limit sets it, and it lasts on the way back down.
        assertTrue(d.at(3.5).returningFromShallow)
        assertTrue(d.at(2.0).returningFromShallow)
        for (depth in listOf(3.4, 3.6, 4.2, 4.9)) assertTrue(d.at(depth).returningFromShallow)
        // It ends with the reading the depth readout shows as the target, and stays ended.
        assertFalse(d.at(4.96).returningFromShallow)
        for (depth in listOf(4.5, 4.7, 5.0, 6.0, 4.0)) assertFalse(d.at(depth).returningFromShallow)
        // Neither a gap in the readings nor a lost depth ends it: only the reading the readout shows as the target does.
        assertTrue(d.at(3.0).returningFromShallow)
        assertTrue(d.at(4.0).returningFromShallow)
        assertTrue(d.at(4.2, 3000).returningFromShallow)
        assertTrue(d.at(4.4, 60_000).returningFromShallow)
        d.state = DiveProfileTracker.unavailable(d.state, d.now + 1)
        assertTrue(d.state.returningFromShallow)
        d.state = DiveProfileTracker.tick(d.state, d.now + 5000, connected = false)
        assertTrue(d.at(4.6, 9000).returningFromShallow)
        assertFalse(d.at(4.96, 3000).returningFromShallow)
        assertFalse(d.at(4.6, 3000).returningFromShallow)
        // Readings that come back deeper than the target end it as well; the limit sets it again whatever came before.
        assertTrue(d.at(3.5, 3000).returningFromShallow)
        d.state = DiveProfileTracker.unavailable(d.state, d.now + 1)
        assertFalse(d.at(5.6, 4000).returningFromShallow)
        assertTrue(d.at(3.5, 3000).returningFromShallow)
        // Restoring a checkpoint clears it.
        assertFalse(DiveProfileTracker.restored(d.state).returningFromShallow)
        // It lasts as long as the diver stays short of the target, and ends with the stop.
        val done = Dive(); done.ascend(); done.at(3.4)
        repeat(240) { assertTrue(done.at(4.0).returningFromShallow) }
        assertEquals(DiveStopPhase.Holding, done.state.active!!.phase)
        assertFalse(done.at(4.0).returningFromShallow)
        assertEquals(DiveStopPhase.Complete, done.state.active!!.phase)
        // Surfacing with the stop unfinished ends the dive, and the latch with it.
        val up = Dive(); up.ascend(); up.at(3.0)
        assertTrue(up.at(0.4).returningFromShallow)
        repeat(181) { up.at(0.4) }
        assertNull(up.state.active)
        assertFalse(up.state.returningFromShallow)
        // Before a stop has started there is nothing to return to.
        val early = Dive(); early.at(2.0); early.at(1.0)
        assertFalse(early.state.returningFromShallow)
        assertFalse(early.at(12.0).returningFromShallow)
    }

    @Test fun `missing disconnected duplicate invalid and delayed data never earn stop time`() {
        val d = Dive(); d.ascend(); d.at(5.0)
        val progress = d.state.active!!.stopElapsedMs
        d.state = DiveProfileTracker.tick(d.state, d.now + 3000, true)
        assertFalse(d.state.sensorAvailable)
        assertNull(d.state.verticalMetersPerMinute)
        d.at(5.0, 60000)
        assertEquals(progress, d.state.active!!.stopElapsedMs)
        d.at(5.0, 3000) // exact freshness boundary is excluded
        assertEquals(progress, d.state.active!!.stopElapsedMs)
        val accepted = d.state
        d.state = DiveProfileTracker.sample(d.state, 5.0, d.now, 0)
        assertEquals(accepted, d.state)
        d.state = DiveProfileTracker.sample(d.state, 5.0, d.now - 1, 0)
        assertEquals(accepted, d.state)
        d.state = DiveProfileTracker.sample(d.state, Double.NaN, d.now + 1, 0)
        assertFalse(d.state.sensorAvailable)
        d.at(5.0)
        assertEquals(progress, d.state.active!!.stopElapsedMs)
        d.state = DiveProfileTracker.tick(d.state, d.now, false)
        d.at(5.0)
        assertEquals(progress, d.state.active!!.stopElapsedMs)
        assertTrue(d.state.active!!.profileIncomplete)
    }

    @Test fun `tick cannot finish a stop without a new reading`() {
        val d = Dive(); d.ascend()
        d.state = DiveProfileTracker.tick(d.state, d.now + 180000, true)
        assertEquals(0, d.state.active!!.stopElapsedMs)
        assertFalse(d.state.sensorAvailable)
    }

    @Test fun `a missed band still prompts but never awards time`() {
        val d = Dive(); d.at(2.0); d.at(30.0); d.at(2.5)
        assertEquals(DiveStopPhase.TooShallow, d.state.active!!.phase)
        assertEquals(DiveStopAlert.Started, d.state.lastAlert)
        assertEquals(0, d.state.active!!.stopElapsedMs)
    }

    @Test fun `gas does not invent deco math and custom duration and target are respected`() {
        val d = Dive(DiveSettings(DiveGas(32), stopDepthMeters = 4, stopDurationSeconds = 300))
        d.ascend()
        assertEquals(DiveStopPhase.Armed, d.state.active!!.phase)
        d.at(4.0)
        repeat(299) { d.at(4.0) }
        assertEquals(1, d.state.active!!.remainingSeconds)
        d.at(4.0)
        assertEquals(DiveStopPhase.Complete, d.state.active!!.phase)
        assertEquals("Nitrox 32", d.state.active!!.settings.gas.label)
    }

    @Test fun `known deep requirements come from recorded maximum depth`() {
        val d = Dive(); d.at(29.9)
        assertFalse(d.state.active!!.requiredByKnownProfile)
        d.at(30.0)
        assertTrue(d.state.active!!.requiredByKnownProfile)
    }

    @Test fun `a renewed deep excursion rearms even a completed stop`() {
        val d = Dive(); d.ascend(); repeat(180) { d.at(5.0) }
        d.at(12.0)
        assertEquals(DiveStopPhase.Armed, d.state.active!!.phase)
        assertEquals(0, d.state.active!!.stopElapsedMs)
        d.at(5.0)
        assertEquals(DiveStopAlert.Started, d.state.lastAlert)
        assertEquals(3, d.state.alertSequence)
    }

    @Test fun `sustained surface readings end a dive without an exact zero`() {
        val d = Dive(); d.ascend(); d.at(0.4)
        d.at(0.4, 60000)
        assertNotNull(d.state.active)
        repeat(60) { d.at(0.4) }
        assertNotNull(d.state.active)
        repeat(121) { d.at(0.4) }
        assertNull(d.state.active)
        assertEquals(DiveLogOutcome.IncompleteStop, d.state.logs.single().outcome)
        assertEquals(30.0, d.state.logs.single().maxDepthMeters)
        d.at(2.0)
        assertEquals(2.0, d.state.active!!.maxDepthMeters)
        assertEquals(180, d.state.active!!.remainingSeconds)
    }

    @Test fun `the rate window holds the last five seconds and at most a hundred readings`() {
        val d = Dive()
        var model = emptyList<DiveSample>()
        // A reading a second, a burst faster than the cap holds, slow readings that age the burst out, a stale gap.
        val steps = List(20) { 1000L } + List(260) { 20L } + listOf(2999L, 2999L, 250L, 3000L, 100L) + List(30) { 200L }
        for ((i, step) in steps.withIndex()) {
            val continuous = d.state.sensorAvailable && step < PRESSURE_STALE_MS
            val depth = 8.0 + i % 7 * 0.1
            d.at(depth, step)
            model = ((if (continuous) model else emptyList()) + DiveSample(d.now, depth))
                .filter { d.now - it.elapsedMs <= 5_000L }.takeLast(100)
            assertEquals(model, d.state.rateWindow, "reading $i")
        }
        assertEquals(26, d.state.rateWindow.size)
    }

    @Test fun `the motion from before a break in the readings stands in until a new rate exists`() {
        val d = Dive(); d.ascend(); repeat(5) { d.at(5.0) }
        // A measured motion is shown as measured, and over unbroken readings nothing older is kept beside it.
        d.at(5.4); d.at(5.8)
        assertEquals(StopMotion.Descending, d.state.likelyMotion)
        assertEquals(StopMotion.Measuring, d.state.lastMotion)
        // Losing the depth keeps what the diver was doing, however often the loss is reported.
        var lost = DiveProfileTracker.unavailable(d.state, d.now + 1)
        assertNull(lost.verticalMetersPerMinute)
        assertEquals(StopMotion.Descending, lost.lastMotion)
        lost = DiveProfileTracker.unavailable(DiveProfileTracker.tick(lost, d.now + 500, connected = false), d.now + 600)
        assertEquals(StopMotion.Descending, lost.lastMotion)
        assertEquals(StopMotion.Descending, lost.likelyMotion)
        // The first second of new readings has no rate: the earlier motion stands in, then the measured one takes over.
        d.state = lost
        d.at(6.0, 5000)
        assertNull(d.state.verticalMetersPerMinute)
        assertEquals(StopMotion.Descending, d.state.likelyMotion)
        d.at(6.0, 200); d.at(6.0, 200)
        assertNull(d.state.verticalMetersPerMinute)
        assertEquals(StopMotion.Descending, d.state.likelyMotion)
        d.at(6.0, 600)
        assertEquals(StopMotion.Steady, stopMotion(d.state.verticalMetersPerMinute))
        assertEquals(StopMotion.Steady, d.state.likelyMotion)
        // A gap between two readings that no loss announced keeps the motion at the reading before it.
        d.at(5.5); d.at(5.0)
        assertEquals(StopMotion.Ascending, d.state.likelyMotion)
        d.at(5.0, 3000)
        assertNull(d.state.verticalMetersPerMinute)
        assertEquals(StopMotion.Ascending, d.state.lastMotion)
        assertEquals(StopMotion.Ascending, d.state.likelyMotion)
        // A second break before any new rate keeps it too: it is still the last motion the depth measured.
        d.at(5.0, 3000)
        assertEquals(StopMotion.Ascending, d.state.lastMotion)
        assertEquals(StopMotion.Ascending, d.state.likelyMotion)
        d.at(5.0, 200)
        assertEquals(StopMotion.Ascending, DiveProfileTracker.unavailable(d.state, d.now + 1).lastMotion)
        // It goes when fresh readings measure something else: here a second at one depth confirms a hold.
        d.at(5.0, 500); d.at(5.0, 500)
        assertEquals(StopMotion.Steady, d.state.likelyMotion)
        d.at(5.0, 3000)
        assertEquals(StopMotion.Steady, d.state.lastMotion)
        assertEquals(StopMotion.Steady, d.state.likelyMotion)
        // Nothing is known at the first reading or after a restart.
        assertEquals(StopMotion.Measuring, DiveProfileState().likelyMotion)
        assertEquals(StopMotion.Measuring, Dive().at(3.0).likelyMotion)
        val known = Dive(); known.at(8.0); known.at(7.0)
        assertEquals(StopMotion.Ascending, DiveProfileTracker.unavailable(known.state, known.now + 1).lastMotion)
        val restored = DiveProfileTracker.restored(DiveProfileTracker.unavailable(known.state, known.now + 1))
        assertEquals(StopMotion.Measuring, restored.lastMotion)
        assertEquals(StopMotion.Measuring, restored.likelyMotion)
        // The stand-in rule reads a speed exactly as the measuring rule does, and answers only where that one has none.
        for (rate in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -3.0, -0.6, -0.59, 0.0, 0.59, 0.6, 3.0))
            for (kept in StopMotion.entries) assertEquals(stopMotion(rate).takeUnless { it == StopMotion.Measuring } ?: kept,
                stopMotion(rate, kept), "$rate $kept")
    }

    @Test fun `a paused stop stays hidden through a break in the readings while the diver was rising towards it`() {
        val dive = DiveSession(0, DiveSettings(), phase = DiveStopPhase.TooDeep, stopStarted = true)
        fun visible(rate: Double?, last: StopMotion) = DiveProfileState(active = dive, depthMeters = 8.0, sensorAvailable = true,
            verticalMetersPerMinute = rate, lastMotion = last).stopBannerVisible(true)
        assertFalse(visible(-3.0, StopMotion.Measuring)) // a measured ascent from deeper water hides it, as before
        assertFalse(visible(null, StopMotion.Ascending)) // and so does that ascent through the second without a rate
        assertTrue(visible(null, StopMotion.Measuring)) // with no motion known it shows
        assertTrue(visible(null, StopMotion.Steady))
        assertTrue(visible(null, StopMotion.Descending))
        assertTrue(visible(0.0, StopMotion.Ascending)) // a measured motion is never overridden by an older one
    }

    @Test fun `restart preserves a completed stop instead of triggering it again`() {
        val d = Dive(DiveSettings(DiveGas(21, 35))); d.ascend(); repeat(180) { d.at(5.0) }
        val restored = DiveProfileCodec.decode(DiveProfileCodec.encode(d.state))
        assertEquals(d.state.settings, restored.settings)
        assertEquals(d.state.active!!.samples, restored.active!!.samples)
        assertFalse(restored.sensorAvailable)
        assertNull(restored.lastSampleMs)
        assertEquals(180000, restored.active!!.stopElapsedMs)
        assertEquals(DiveStopPhase.Complete, restored.active!!.phase)
        assertTrue(restored.active!!.profileIncomplete)
        repeat(181) { d.at(0.0) }
        assertEquals(d.state.logs, DiveProfileCodec.decode(DiveProfileCodec.encode(d.state)).logs)
    }

    @Test fun `corrupt checkpoint and impossible settings are rejected`() {
        assertFails { DiveProfileCodec.decode(byteArrayOf(1, 2, 3)) }
        assertFails { DiveGas(80, 30) }
        assertFails { DiveSettings(stopDurationSeconds = 10) }
        assertFails { DiveSettings(stopDepthMeters = 1) }
    }

    @Test fun `settings work with housing input and lock during a dive even when sensor is lost`() {
        val router = InputRouter()
        val reducer = ControlReducer()
        var state = AppState(mode = AppMode.DiveSettings, housing = HousingState(inputEnabled = true),
            diveProfile = DiveProfileState(selectedField = DiveSettingsField.Gas))
        state = reducer.applyRouteDecision(state, router.route(state, HousingButtonEvent.Ok)).state
        state = reducer.applyRouteDecision(state, router.route(state, HousingButtonEvent.Right)).state
        assertEquals(DiveGas(32), state.diveProfile.settings.gas)
        state = reducer.reduce(state, DiveSettingsCommand.CloseGasMenu).state
        val d = Dive(state.diveProfile.settings); d.ascend()
        state = state.copy(diveProfile = DiveProfileTracker.unavailable(d.state))
        val before = state.diveProfile.settings
        state = reducer.applyRouteDecision(state, router.route(state, HousingButtonEvent.Right)).state
        assertEquals(before, state.diveProfile.settings)
        state = reducer.applyRouteDecision(state, router.route(state, HousingButtonEvent.BackOrSafety)).state
        assertEquals(AppMode.CameraLive, state.mode)
    }

    @Test fun `core receives identical pressure heartbeats but rejects malformed intervals and expiry`() {
        var now = 1000L
        val core = ControlCore(monotonicMs = { now })
        fun at(depth: Double) {
            now += 1000
            core.updateSensor(SensorUpdate.WaterPressure(STANDARD_SURFACE_PRESSURE_KPA + depth * FRESHWATER_KPA_PER_METER))
        }
        at(2.0); at(30.0); at(5.0); at(5.0)
        val progress = core.state.diveProfile.active!!.stopElapsedMs
        now += 200
        val bad = core.handleNotificationPayload("1625", byteArrayOf(1), Instant.EPOCH)
        assertFalse(bad.state.diveProfile.sensorAvailable)
        at(5.0)
        assertEquals(progress, core.state.diveProfile.active!!.stopElapsedMs)
        now += 3000
        assertFalse(core.tickDiveProfile().state.diveProfile.sensorAvailable)
    }
}
