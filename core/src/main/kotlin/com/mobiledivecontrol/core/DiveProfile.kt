package com.mobiledivecontrol.core


/** Declared open-circuit breathing mix. */
data class DiveGas(val oxygenPercent: Int = 21, val heliumPercent: Int = 0) {
    init {
        require(oxygenPercent in 10..100 && heliumPercent in 0..90)
        require(oxygenPercent + heliumPercent <= 100)
    }
    val label: String get() = when {
        heliumPercent > 0 -> "Trimix $oxygenPercent/$heliumPercent"
        oxygenPercent == 21 -> "Air"
        oxygenPercent == 100 -> "Oxygen"
        else -> "Nitrox $oxygenPercent"
    }
}

data class DiveSettings(
    val gas: DiveGas = DiveGas(),
    val stopDepthMeters: Int = 5,
    val stopDurationSeconds: Int = 180,
) {
    init {
        require(stopDepthMeters == 0 || stopDepthMeters in 3..6)
        require(stopDurationSeconds in 180..300)
    }
    /** The set stop time as the stop clock and the air budget read it on every pass, worked out once. */
    val stopDurationMs: Long = stopDurationSeconds * 1000L
    val stopDurationMinutes: Double = stopDurationSeconds / 60.0
}

enum class StopMotion { Ascending, Steady, Descending, Measuring }

fun stopMotion(rate: Double?): StopMotion = when {
    rate == null || !rate.isFinite() -> StopMotion.Measuring
    rate <= -0.6 -> StopMotion.Ascending
    rate >= 0.6 -> StopMotion.Descending
    else -> StopMotion.Steady
}

/** The same motion, with [unmeasured] as the answer while there is no speed. */
fun stopMotion(rate: Double?, unmeasured: StopMotion): StopMotion = when {
    rate == null || !rate.isFinite() -> unmeasured
    rate <= -0.6 -> StopMotion.Ascending
    rate >= 0.6 -> StopMotion.Descending
    else -> StopMotion.Steady
}

// A 0.01 kPa housing packet can round an exact boundary by half a pressure step.
private const val DEPTH_EPSILON = 0.005 / FRESHWATER_KPA_PER_METER + 1e-9
fun compareStopDepth(depth: Double, boundary: Double): Int = when {
    depth < boundary - DEPTH_EPSILON -> -1
    depth > boundary + DEPTH_EPSILON -> 1
    else -> 0
}

enum class DiveStopPhase { Watching, Armed, Holding, TooShallow, TooDeep, Complete }
enum class DiveStopAlert { Started, Completed }
enum class DiveStopPresentation { Expanded, Minimized, Dismissed }
enum class DiveContinuation { None, AwaitingConfirmation, ConfirmedByDiver }
enum class DiveLogOutcome { CompletedStop, IncompleteStop, NoStopRecorded }

data class DiveSample(val elapsedMs: Long, val depthMeters: Double, val gapBefore: Boolean = false)

/** Observed maxima for this dive; absent on logs written before exposure summaries were recorded. */
data class DiveExposureSummary(
    val maxCeilingMeters: Double,
    val maxCnsPercent: Double,
    val cnsOutsideTable: Boolean,
    val maxOtu24Hours: Double,
    val maxPpO2Ata: Double?,
)

data class DiveSession(
    val startedAtEpochMs: Long,
    val settings: DiveSettings,
    val elapsedMs: Long = 0,
    val maxDepthMeters: Double = 0.0,
    val samples: List<DiveSample> = emptyList(),
    val phase: DiveStopPhase = DiveStopPhase.Watching,
    val stopElapsedMs: Long = 0,
    val stopStarted: Boolean = false,
    val profileIncomplete: Boolean = false,
    val outcome: DiveLogOutcome? = null,
    /** Surface confirmation must be made entirely from fresh samples. */
    val surfaceElapsedMs: Long = 0,
    /** Latched when a valid computed NDL reaches zero; persists after off-gassing on ascent. */
    val limitReached: Boolean = false,
    /** Shallowest observed depth since completion, to distinguish renewed descent from drift. */
    val shallowestAfterStopMeters: Double? = null,
    /** Lowest valid NDL observed during this dive; absent on legacy or uninitialized profiles. */
    val minimumNdlSeconds: Int? = null,
    val exposure: DiveExposureSummary? = null,
    val continuation: DiveContinuation = DiveContinuation.None,
    val diverReserveConfirmations: Int = 0,
    val lastReserveConfirmationElapsedMs: Long? = null,
    /**
     * Fresh time observed shallower than the stop's band since this stop began. It lengthens the
     * stop (stopExtensionMs). Not saved: after an app restart an unfinished stop starts again at its set time.
     */
    val stopShallowMs: Long = 0,
) {
    /** Eligibility is independent of the hold target. Never suppress a known NDL obligation. */
    val stopRecommended: Boolean get() = maxDepthMeters > DiveProfileTracker.STOP_QUALIFYING_DEPTH_METERS || limitReached
    val requiredByKnownProfile: Boolean get() = maxDepthMeters >= 30.0 || limitReached
    /** The set stop time plus what time above the band has added. */
    val stopRequiredMs: Long get() = settings.stopDurationMs +
        DiveProfileTracker.stopExtensionMs(settings.stopDurationSeconds, stopShallowMs)
    val remainingSeconds: Int get() = ((stopRequiredMs - stopElapsedMs + 999) / 1000).coerceAtLeast(0).toInt()
}

data class DiveProfileState(
    val settings: DiveSettings = DiveSettings(),
    val active: DiveSession? = null,
    val logs: List<DiveSession> = emptyList(),
    val depthMeters: Double? = null,
    /** Positive = sinking, negative = rising. */
    val verticalMetersPerMinute: Double? = null,
    val lastSampleMs: Long? = null,
    val sensorAvailable: Boolean = false,
    /** A BLE disconnect may arrive seconds after the last pressure packet has already expired. */
    val surfaceConfirmedBeforeLoss: Boolean = false,
    val rateWindow: List<DiveSample> = emptyList(),
    val alertSequence: Long = 0,
    val lastAlert: DiveStopAlert? = null,
    val selectedField: DiveSettingsField = DiveSettingsField.Log,
    /** 0 = current/latest, 1 = newest saved dive when a current dive exists, etc. */
    val logIndex: Int = 0,
    val stopPresentation: DiveStopPresentation = DiveStopPresentation.Expanded,
    val decompression: DecompressionState = DecompressionState(),
    val historyConfirmation: DecoHistory? = null,
    val historyPromptOffered: Boolean = false,
    val logMenuSession: DiveSession? = null,
    val logMenuDeleteSelected: Boolean = true,
    /** The exact saved session being confirmed, independent of changing list indices. */
    val pendingLogDeletion: DiveSession? = null,
    val deleteLogSelected: Boolean = false,
    val gasMenuOpen: Boolean = false,
    val gasMenuField: GasMenuField = GasMenuField.Type,
    /** Previous sample's ceiling state, so clearance alone cannot credit the preceding interval. */
    val stopDecompressionPaused: Boolean = false,
    /** True during a return from the deeper guidance band until the target is reached. */
    val returningFromDeep: Boolean = false,
    val depthLossStartedMs: Long? = null,
    /** True on the way back down from the too-shallow limit until the depth readout shows the target again. */
    val returningFromShallow: Boolean = false,
    /** The motion last measured before the readings broke off; Measuring when none has been measured yet. */
    val lastMotion: StopMotion = StopMotion.Measuring,
) {
    fun manualRemainingSeconds(nowMs: Long): Long {
        val session = active ?: return 0
        val elapsed = depthLossStartedMs?.let { (nowMs - it).coerceAtLeast(0) } ?: 0
        return ((session.stopRequiredMs - session.stopElapsedMs - elapsed + 999) / 1000).coerceAtLeast(0)
    }
    val requiredDecompressionCeilingMeters: Double? get() = decompression.readings?.ceilingMeters?.takeIf {
        decompression.history == DecoHistory.Tracking && it > 0.0
    }
    val decompressionHold: Boolean get() = requiredDecompressionCeilingMeters != null ||
        (stopDecompressionPaused && decompression.history != DecoHistory.Tracking)
    val selectedSavedLog: DiveSession? get() = logs.getOrNull(logIndex - if (active != null) 1 else 0)
    val stopActive: Boolean get() = active?.let { it.stopStarted && it.phase != DiveStopPhase.Complete } == true
    /**
     * The motion to show: the measured one or, until a new rate exists after a break in the readings,
     * the one last measured before it, the diver's most likely state. Measuring only when neither
     * exists.
     */
    val likelyMotion: StopMotion get() = stopMotion(verticalMetersPerMinute, lastMotion)
    /**
     * True while the DIVE CONTINUING prompt awaits the diver. The prompt's own latch is tested first: it is clear on
     * almost every reading, and every card and button press asks. In the TooDeep phase a started stop is an active one.
     */
    val continuationPending: Boolean get() {
        val dive = active ?: return false
        return dive.continuation == DiveContinuation.AwaitingConfirmation && dive.phase == DiveStopPhase.TooDeep && dive.stopStarted &&
            !decompressionHold && sensorAvailable && !atSurface
    }
    val atSurface: Boolean get() = sensorAvailable && depthMeters?.let { it <= DiveProfileTracker.SURFACE_END_METERS } == true
    fun stopBannerVisible(housingConnected: Boolean): Boolean {
        val dive = active ?: return false
        if (decompressionHold) return true
        if (!housingConnected && dive.phase != DiveStopPhase.Complete && (!sensorAvailable || depthMeters == null)) return false
        if (stopPresentation == DiveStopPresentation.Dismissed || (atSurface && !stopActive)) return false
        if (sensorAvailable && dive.phase == DiveStopPhase.TooDeep && dive.continuation == DiveContinuation.ConfirmedByDiver &&
            depthMeters?.let { compareStopDepth(it, dive.settings.stopDepthMeters + 1.5) >= 0 } == true) return false
        if (dive.phase == DiveStopPhase.TooDeep && !continuationPending &&
            likelyMotion == StopMotion.Ascending &&
            depthMeters?.let { compareStopDepth(it, dive.settings.stopDepthMeters + 1.5) > 0 } == true) return false
        return dive.stopStarted
    }
    fun stopExpanded(housingConnected: Boolean): Boolean = stopBannerVisible(housingConnected) && !continuationPending &&
        (decompressionHold || stopPresentation == DiveStopPresentation.Expanded)
}

val AppState.stopBannerVisible: Boolean get() = diveProfile.stopBannerVisible(housing.connected)
val AppState.stopExpanded: Boolean get() = diveProfile.stopExpanded(housing.connected)

/**
 * Advisory recreational safety-stop timer. Trigger rules and implementation choices are in
 * docs/DIVE_PROFILE.md. Tissue loading and oxygen exposure are handled by DecompressionTracker.
 * Count only intervals bracketed by two fresh, ordered readings inside the configured band.
 */
object DiveProfileTracker {
    const val MAX_SAMPLES = 3_600
    const val MAX_LOGS = 1_000
    const val STOP_QUALIFYING_DEPTH_METERS = 11.0
    /** Brief surface swims belong to the same dive; do not split on a single zero reading. */
    const val SURFACE_CONFIRM_MS = 180_000L
    const val SURFACE_SHUTDOWN_CONFIRM_MS = 10_000L
    const val SURFACE_END_METERS = 0.8
    /** Time above the stop band is counted up to here; from here on the stop is 1.5 times its set length. */
    const val STOP_SHALLOW_LIMIT_MS = 60_000L

    /**
     * What time above the stop band adds to the stop: under a minute adds one minute, a minute or
     * more makes the stop 1.5 times its set length. These are the US Navy Diving Manual's figures
     * for a shallow stop left early (Rev 7, Table 9-3), applied to the time above the band; no
     * recreational table gives one. Sources and limits are in docs/DIVE_PROFILE.md.
     */
    fun stopExtensionMs(stopDurationSeconds: Int, shallowMs: Long): Long = when {
        shallowMs <= 0 -> 0
        shallowMs < STOP_SHALLOW_LIMIT_MS -> 60_000
        else -> stopDurationSeconds * 500L
    }

    /** Retire the previously requested 0 m bench checkpoint before enabling normal diving. */
    fun forLiveDiving(state: DiveProfileState): DiveProfileState {
        val surfaceRun = state.active?.takeIf { it.settings.stopDepthMeters == 0 }
        return state.copy(settings = if (state.settings.stopDepthMeters == 0) state.settings.copy(stopDepthMeters = 5) else state.settings,
            active = if (surfaceRun != null) null else state.active,
            logs = if (surfaceRun == null) state.logs else (listOf(surfaceRun.copy(
                outcome = if (surfaceRun.phase == DiveStopPhase.Complete) DiveLogOutcome.CompletedStop else DiveLogOutcome.IncompleteStop,
                surfaceElapsedMs = 0)) + state.logs).take(MAX_LOGS),
            stopPresentation = if (surfaceRun != null) DiveStopPresentation.Dismissed else state.stopPresentation)
    }

    /**
     * The motion to keep as [state] takes its next reading or loses its depth. Unbroken readings carry it along.
     * A break keeps the motion last measured, through any number of breaks, until a new rate replaces it.
     */
    private fun keptMotion(state: DiveProfileState, continuous: Boolean): StopMotion =
        if (continuous || !state.sensorAvailable) state.lastMotion else state.likelyMotion

    fun unavailable(state: DiveProfileState, nowMs: Long = pressureMonotonicMs()): DiveProfileState {
        // Only fresh surface evidence can close a dive when the housing is switched off.
        // A link loss at depth remains an incomplete, active dive.
        val surfaced = if (state.atSurface && (state.active?.surfaceElapsedMs ?: 0) >= SURFACE_SHUTDOWN_CONFIRM_MS)
            finishAtSurface(state) else state
        return surfaced.copy(
            sensorAvailable = false, depthMeters = null, verticalMetersPerMinute = null,
            lastMotion = keptMotion(state, continuous = false),
            depthLossStartedMs = if (surfaced.stopActive) state.depthLossStartedMs ?: nowMs else null,
            stopDecompressionPaused = surfaced.decompressionHold,
            surfaceConfirmedBeforeLoss = state.surfaceConfirmedBeforeLoss || (state.atSurface &&
                (state.active == null || state.active.surfaceElapsedMs >= SURFACE_SHUTDOWN_CONFIRM_MS)),
            rateWindow = emptyList(),
            decompression = DecompressionTracker.unavailable(state.decompression),
            active = surfaced.active?.copy(profileIncomplete = true, surfaceElapsedMs = 0),
        )
    }

    private fun finishAtSurface(state: DiveProfileState): DiveProfileState {
        val dive = state.active ?: return state
        // Exclude the final surface waiting period from dive duration, but retain surface
        // intervals followed by another descent as part of the same recorded profile.
        val end = (dive.elapsedMs - dive.surfaceElapsedMs).coerceAtLeast(0)
        val outcome = when {
            dive.phase == DiveStopPhase.Complete -> DiveLogOutcome.CompletedStop
            dive.stopRecommended || dive.requiredByKnownProfile -> DiveLogOutcome.IncompleteStop
            else -> DiveLogOutcome.NoStopRecorded
        }
        val log = dive.copy(elapsedMs = end, samples = dive.samples.filter { it.elapsedMs <= end },
            outcome = outcome, surfaceElapsedMs = 0)
        return state.copy(active = null, logs = (listOf(log) + state.logs).take(MAX_LOGS),
            logIndex = 0, stopPresentation = DiveStopPresentation.Dismissed, lastAlert = null, returningFromShallow = false)
    }

    fun tick(state: DiveProfileState, nowMs: Long, connected: Boolean): DiveProfileState {
        if (!state.sensorAvailable) return if (state.stopActive && state.depthLossStartedMs == null)
            state.copy(depthLossStartedMs = nowMs) else state
        val age = state.lastSampleMs?.let { nowMs - it }
        return if (!connected || age == null || age !in 0 until PRESSURE_STALE_MS) unavailable(state, nowMs) else state
    }

    fun sample(state: DiveProfileState, depthMeters: Double, nowMs: Long, epochMs: Long,
        triggerAtSurface: Boolean = false, surfaceMotionExercise: Boolean = false): DiveProfileState {
        val minimumDepth = if (triggerAtSurface && surfaceMotionExercise) -1.5 else 0.0
        if (!depthMeters.isFinite() || depthMeters !in minimumDepth..100.0) return unavailable(state, nowMs)
        // Replayed, duplicate and out-of-order packets never earn time or move a profile backwards.
        if (state.lastSampleMs != null && nowMs <= state.lastSampleMs) return state
        val delta = state.lastSampleMs?.let { nowMs - it }
        val continuous = state.sensorAvailable && delta != null && delta < PRESSURE_STALE_MS
        val interrupted = state.active
        if (!triggerAtSurface && !continuous && interrupted != null && depthMeters <= SURFACE_END_METERS &&
            interrupted.samples.lastOrNull()?.depthMeters?.let { it <= SURFACE_END_METERS } == true &&
            epochMs - interrupted.startedAtEpochMs - interrupted.elapsedMs >= SURFACE_CONFIRM_MS) {
            // Surface observed on both sides of a power cycle. Preserve the unobserved gap as
            // incomplete; do not append hours on land to the underwater profile.
            return sample(finishAtSurface(state.copy(active = interrupted.copy(profileIncomplete = true))),
                depthMeters, nowMs, epochMs)
        }
        val dt = if (continuous) delta!! else 0L
        // The last 5 s of readings and this one, the newest 100 at most. Built in one list, as this runs for every reading.
        val previous = if (continuous) state.rateWindow else emptyList()
        val recent = ArrayList<DiveSample>(previous.size + 1)
        previous.filterTo(recent) { nowMs - it.elapsedMs <= 5_000L }
        recent += DiveSample(nowMs, depthMeters)
        val rateWindow: List<DiveSample> = if (recent.size > 100) recent.takeLast(100) else recent
        val first = rateWindow.first()
        val rate = if (nowMs - first.elapsedMs >= 1_000) {
            (depthMeters - first.depthMeters) * 60_000.0 / (nowMs - first.elapsedMs)
        } else null
        val decompressionRequired = state.decompressionHold
        var dive = state.active ?: if (depthMeters >= 1.5 || triggerAtSurface) {
            DiveSession(epochMs, if (triggerAtSurface) state.settings.copy(stopDepthMeters = 0) else state.settings,
                profileIncomplete = depthMeters > 3.0)
        } else return state.copy(depthMeters = depthMeters, sensorAvailable = true, surfaceConfirmedBeforeLoss = false,
            lastSampleMs = nowMs, verticalMetersPerMinute = rate, rateWindow = rateWindow,
            stopDecompressionPaused = decompressionRequired, depthLossStartedMs = null, lastMotion = keptMotion(state, continuous))
        // Temporary live bench trigger, explicitly requested by the user. Same samples, timer,
        // alerts, UI and persistent log; only the entry condition and target depth differ.
        if (triggerAtSurface && dive.settings.stopDepthMeters != 0) {
            dive = dive.copy(settings = dive.settings.copy(stopDepthMeters = 0), phase = DiveStopPhase.Armed,
                stopElapsedMs = 0, stopStarted = false, stopShallowMs = 0)
        }
        val elapsed = dive.elapsedMs + if (state.active != null)
            (delta ?: (epochMs - dive.startedAtEpochMs - dive.elapsedMs)).coerceAtLeast(0L) else 0L
        val maxDepth = maxOf(dive.maxDepthMeters, depthMeters)
        val limitReached = dive.limitReached || (state.decompression.history == DecoHistory.Tracking &&
            state.decompression.readings?.ndlSeconds == 0)
        val readings = state.decompression.readings.takeIf { state.decompression.history == DecoHistory.Tracking }
        val ndl = readings?.ndlSeconds
        val exposure = readings?.let { reading ->
            val previous = dive.exposure
            DiveExposureSummary(
                maxOf(previous?.maxCeilingMeters ?: reading.ceilingMeters, reading.ceilingMeters),
                maxOf(previous?.maxCnsPercent ?: reading.cnsPercent, reading.cnsPercent),
                previous?.cnsOutsideTable == true || reading.cnsOutsideTable,
                maxOf(previous?.maxOtu24Hours ?: reading.otu24Hours, reading.otu24Hours),
                listOfNotNull(previous?.maxPpO2Ata, state.decompression.ppO2Ata).maxOrNull(),
            )
        } ?: dive.exposure
        dive = dive.copy(maxDepthMeters = maxDepth, limitReached = limitReached,
            minimumNdlSeconds = ndl?.let { minOf(dive.minimumNdlSeconds ?: it, it) } ?: dive.minimumNdlSeconds,
            exposure = exposure)
        val config = dive.settings
        val target = config.stopDepthMeters.toDouble()
        val motion = stopMotion(rate)
        val deepEdge = compareStopDepth(depthMeters, target + 1.5)
        var phase = dive.phase
        var progress = dive.stopElapsedMs
        var started = dive.stopStarted
        var shallow = dive.stopShallowMs
        var shallowestAfterStop = if (phase == DiveStopPhase.Complete)
            minOf(dive.shallowestAfterStopMeters ?: state.depthMeters ?: depthMeters, depthMeters) else null
        var alert: DiveStopAlert? = null
        // A completed stop can rearm only on a renewed descent beyond the target tolerance.
        // An unfinished stop merely pauses on a deeper excursion; it never starts a second timer.
        val descending = continuous && state.depthMeters?.let { depthMeters > it + 1e-9 } == true
        if (phase == DiveStopPhase.Complete && descending &&
            depthMeters > maxOf(config.stopDepthMeters + 0.25, (shallowestAfterStop ?: depthMeters) + 0.25) + 1e-9 &&
            (triggerAtSurface || dive.stopRecommended)) {
            phase = DiveStopPhase.Armed
            progress = 0
            started = false
            shallow = 0
            shallowestAfterStop = null
        }
        if (phase == DiveStopPhase.Watching && (triggerAtSurface || dive.stopRecommended)) phase = DiveStopPhase.Armed
        val ascending = continuous && state.depthMeters?.let { it > depthMeters + 1e-9 } == true
        val surfaced = !triggerAtSurface && depthMeters <= SURFACE_END_METERS
        val ascendingIntoStop = !surfaced && (triggerAtSurface ||
            (dive.stopRecommended && ascending)) &&
            compareStopDepth(depthMeters, target) <= 0
        if (phase == DiveStopPhase.Armed && ascendingIntoStop) {
            started = true
            alert = DiveStopAlert.Started
        }
        if (started && phase != DiveStopPhase.Complete) {
            phase = when {
                triggerAtSurface && depthMeters < 0.0 -> DiveStopPhase.TooShallow
                triggerAtSurface && depthMeters > 1.0 -> DiveStopPhase.TooDeep
                triggerAtSurface -> DiveStopPhase.Holding
                compareStopDepth(depthMeters, target - 1.5) <= 0 -> DiveStopPhase.TooShallow
                deepEdge > 0 || (deepEdge == 0 && motion != StopMotion.Ascending) -> DiveStopPhase.TooDeep
                else -> DiveStopPhase.Holding
            }
            // Time above the band lengthens the stop; counting resumes with the first reading back
            // inside it. dt is below the stale limit, so neither branch can overflow or go negative.
            if (phase == DiveStopPhase.TooShallow) shallow =
                if (shallow >= STOP_SHALLOW_LIMIT_MS - dt) STOP_SHALLOW_LIMIT_MS else maxOf(shallow + dt, 1L)
            val required = config.stopDurationMs + stopExtensionMs(config.stopDurationSeconds, shallow)
            if (phase == DiveStopPhase.Holding && dive.phase == DiveStopPhase.Holding && continuous &&
                !decompressionRequired && !state.stopDecompressionPaused) {
                progress = (progress + dt).coerceAtMost(required)
            }
            if (progress >= required && !decompressionRequired) {
                phase = DiveStopPhase.Complete
                alert = DiveStopAlert.Completed
                shallowestAfterStop = depthMeters
            }
        }
        // The optional prompt has its own latch. Neither crossing nor confirmation changes timer credit.
        val continuation = when {
            !started || phase == DiveStopPhase.Complete || compareStopDepth(depthMeters, target + 0.5) <= 0 -> DiveContinuation.None
            dive.continuation != DiveContinuation.None -> dive.continuation
            !triggerAtSurface && !decompressionRequired && compareStopDepth(depthMeters, target + 2.0) >= 0 &&
                (motion == StopMotion.Steady || motion == StopMotion.Descending) -> DiveContinuation.AwaitingConfirmation
            else -> DiveContinuation.None
        }
        val surfaceMs = if (surfaced) {
            (if (continuous) dive.surfaceElapsedMs else 0L) +
                if (state.atSurface) dt else 0L
        } else 0L
        var samples = dive.samples
        // At most one regular log point each 5 s; always retain gaps, stop transitions and the final surface reading.
        if (samples.isEmpty() || elapsed - samples.last().elapsedMs >= 5_000 || !continuous || phase != dive.phase ||
            (surfaced && !state.atSurface)) {
            if (samples.size >= MAX_SAMPLES) samples = listOf(samples.first()) + samples.drop(1).chunked(2).map { pair ->
                pair.last().copy(gapBefore = pair.any { it.gapBefore })
            }
            samples = samples + DiveSample(elapsed, depthMeters, state.active != null && !continuous)
        }
        dive = dive.copy(elapsedMs = elapsed, maxDepthMeters = maxDepth, samples = samples, phase = phase,
            stopElapsedMs = progress, stopStarted = started, stopShallowMs = shallow, surfaceElapsedMs = surfaceMs,
            shallowestAfterStopMeters = shallowestAfterStop, continuation = continuation,
            profileIncomplete = dive.profileIncomplete || (state.active != null && !continuous))
        // The reading, the stop's alert and both return latches go into one copy, as this runs for every reading.
        // The shallow latch is set at the too-shallow limit and lasts until the depth readout shows the target
        // again (the step the banner's shades use). A break in the readings ends neither latch: only a depth does.
        val stopRunning = started && phase != DiveStopPhase.Complete
        val next = state.copy(depthMeters = depthMeters, sensorAvailable = true, surfaceConfirmedBeforeLoss = false,
            lastSampleMs = nowMs, verticalMetersPerMinute = rate, rateWindow = rateWindow,
            stopDecompressionPaused = decompressionRequired, depthLossStartedMs = null, active = dive,
            stopPresentation = if (alert != null || state.active == null ||
                (phase == DiveStopPhase.Armed && state.active.phase == DiveStopPhase.Complete))
                DiveStopPresentation.Expanded else state.stopPresentation,
            alertSequence = if (alert != null) state.alertSequence + 1 else state.alertSequence,
            lastAlert = alert ?: state.lastAlert,
            returningFromDeep = stopRunning && compareStopDepth(depthMeters, target) > 0 &&
                (compareStopDepth(depthMeters, target + 0.5) > 0 || state.returningFromDeep),
            returningFromShallow = stopRunning && (target - depthMeters) * 10 >= .5 &&
                (phase == DiveStopPhase.TooShallow || state.returningFromShallow),
            lastMotion = keptMotion(state, continuous))
        return if (surfaced && surfaceMs >= SURFACE_CONFIRM_MS) finishAtSurface(next) else next
    }

    /** Never credit unobserved time. A previously completed stop stays completed across restarts. */
    fun restored(state: DiveProfileState): DiveProfileState = state.copy(
        sensorAvailable = false, surfaceConfirmedBeforeLoss = false, depthMeters = null, verticalMetersPerMinute = null, lastSampleMs = null,
        rateWindow = emptyList(), lastAlert = null, returningFromDeep = false, returningFromShallow = false, depthLossStartedMs = null,
        lastMotion = StopMotion.Measuring,
        decompression = DecompressionTracker.restored(state.decompression),
        stopDecompressionPaused = state.stopDecompressionPaused || (state.active != null &&
            state.decompression.tissues.size == 16 &&
            Buhlmann.ceilingMeters(state.decompression.tissues, state.decompression.anchorMeters) > 0.0),
        active = state.active?.copy(profileIncomplete = true, surfaceElapsedMs = 0,
            stopElapsedMs = if (state.active.phase == DiveStopPhase.Complete) state.active.stopElapsedMs else 0),
    )
}

enum class DiveSettingsField { Log, Gas, StopDuration, StopDepth, Alerts, Back }
enum class GasMenuField { Type, Oxygen, Helium, Done }

fun gasMenuFields(gas: DiveGas): List<GasMenuField> = when {
    gas == DiveGas() -> listOf(GasMenuField.Type, GasMenuField.Done)
    gas.heliumPercent == 0 -> listOf(GasMenuField.Type, GasMenuField.Oxygen, GasMenuField.Done)
    else -> GasMenuField.entries
}

enum class StopDepthZone { Unknown, OnTarget, TooShallow, TooDeep }

fun stopDepthZone(depthMeters: Double?, targetMeters: Double): StopDepthZone = when {
    depthMeters == null || !depthMeters.isFinite() -> StopDepthZone.Unknown
    compareStopDepth(depthMeters, targetMeters - 1.5) <= 0 -> StopDepthZone.TooShallow
    compareStopDepth(depthMeters, targetMeters + 1.5) >= 0 -> StopDepthZone.TooDeep
    else -> StopDepthZone.OnTarget
}

sealed interface DiveSettingsCommand : ControlCommand {
    data class Alerts(val command: AirAlertCommand) : DiveSettingsCommand
    data object AcknowledgeStop : DiveSettingsCommand
    data object ConfirmContinuationReserve : DiveSettingsCommand
    data object ExpandStop : DiveSettingsCommand
    /** Explicit declarations, never inferred from elapsed time or a missing checkpoint. */
    data object ConfirmNoRecentDives : DiveSettingsCommand
    data object ConfirmSurfaceInterval : DiveSettingsCommand
    data object DismissHistoryConfirmation : DiveSettingsCommand
    data object RequestHistoryConfirmation : DiveSettingsCommand
    data object CancelLogDeletion : DiveSettingsCommand
    data object ConfirmLogDeletion : DiveSettingsCommand
    data class SelectLogMenuAction(val delete: Boolean) : DiveSettingsCommand
    data object CloseLogMenu : DiveSettingsCommand
    data class SelectGasField(val field: GasMenuField) : DiveSettingsCommand
    data object CloseGasMenu : DiveSettingsCommand
    data class Select(val field: DiveSettingsField) : DiveSettingsCommand
    data class Navigate(val delta: Int) : DiveSettingsCommand
    data class Adjust(val delta: Int) : DiveSettingsCommand
    data object Confirm : DiveSettingsCommand
    data object Back : DiveSettingsCommand
}

fun reduceDiveSettings(state: AppState, command: DiveSettingsCommand): Reduction {
    if (command is DiveSettingsCommand.Alerts) return reduceAirAlerts(state, command.command)
    val dive = state.diveProfile
    if (command == DiveSettingsCommand.ConfirmContinuationReserve) {
        val session = dive.active ?: return Reduction(state)
        if (!state.continuationOwnsOk()) return Reduction(state)
        return Reduction(state.copy(diveProfile = dive.copy(active = session.copy(
            continuation = DiveContinuation.ConfirmedByDiver,
            diverReserveConfirmations = session.diverReserveConfirmations + 1,
            lastReserveConfirmationElapsedMs = session.elapsedMs))))
    }
    if (command == DiveSettingsCommand.AcknowledgeStop) {
        if (!state.stopExpanded || dive.decompressionHold) return Reduction(state)
        val presentation = if (dive.stopActive) DiveStopPresentation.Minimized else DiveStopPresentation.Dismissed
        return Reduction(state.copy(diveProfile = dive.copy(stopPresentation = presentation)))
    }
    val gas = dive.active?.settings?.gas ?: dive.settings.gas
    if (command == DiveSettingsCommand.RequestHistoryConfirmation) return Reduction(
        if (dive.sensorAvailable && dive.active == null && (dive.depthMeters ?: 100.0) <= 0.5 &&
            dive.decompression.history != DecoHistory.Tracking && dive.pendingLogDeletion == null &&
            dive.logMenuSession == null && !dive.gasMenuOpen)
            state.copy(diveProfile = dive.copy(historyConfirmation = dive.decompression.history, historyPromptOffered = true)) else state)
    if (command == DiveSettingsCommand.DismissHistoryConfirmation ||
        (command == DiveSettingsCommand.Back && dive.historyConfirmation != null)) {
        return Reduction(state.copy(diveProfile = dive.copy(historyConfirmation = null)))
    }
    if (command == DiveSettingsCommand.Confirm && dive.historyConfirmation != null) {
        return reduceDiveSettings(state, if (dive.historyConfirmation == DecoHistory.SurfaceIntervalUnconfirmed)
            DiveSettingsCommand.ConfirmSurfaceInterval else DiveSettingsCommand.ConfirmNoRecentDives)
    }
    if (command == DiveSettingsCommand.ConfirmNoRecentDives || command == DiveSettingsCommand.ConfirmSurfaceInterval) {
        if (!dive.sensorAvailable) return Reduction(state)
        val deco = if (command == DiveSettingsCommand.ConfirmNoRecentDives)
            DecompressionTracker.initialize(dive.decompression, gas)
        else DecompressionTracker.confirmSurfaceInterval(dive.decompression, gas)
        return Reduction(state.copy(diveProfile = dive.copy(decompression = deco, historyConfirmation = null)))
    }
    if (dive.historyConfirmation != null) return Reduction(state)
    if (command == DiveSettingsCommand.ExpandStop) return Reduction(if (dive.stopActive && !dive.continuationPending)
        state.copy(diveProfile = dive.copy(stopPresentation = DiveStopPresentation.Expanded)) else state)
    if (dive.gasMenuOpen) return reduceGasMenu(state, command)
    if (command is DiveSettingsCommand.SelectGasField || command == DiveSettingsCommand.CloseGasMenu) return Reduction(state)
    if (dive.pendingLogDeletion != null) {
        val target = dive.pendingLogDeletion
        val cancel = command == DiveSettingsCommand.CancelLogDeletion || command == DiveSettingsCommand.Back ||
            (command == DiveSettingsCommand.Confirm && !dive.deleteLogSelected)
        if (cancel) return Reduction(state.copy(diveProfile = dive.copy(pendingLogDeletion = null, deleteLogSelected = false)))
        if (command is DiveSettingsCommand.Adjust || command is DiveSettingsCommand.Navigate) {
            val delta = if (command is DiveSettingsCommand.Adjust) command.delta else (command as DiveSettingsCommand.Navigate).delta
            return Reduction(state.copy(diveProfile = dive.copy(deleteLogSelected = delta > 0)))
        }
        if (command == DiveSettingsCommand.ConfirmLogDeletion || command == DiveSettingsCommand.Confirm) {
            val index = dive.logs.indexOf(target)
            val logs = if (index < 0 || target == dive.active) dive.logs else dive.logs.filterIndexed { i, _ -> i != index }
            val offset = if (dive.active != null) 1 else 0
            return Reduction(state.copy(diveProfile = dive.copy(logs = logs, pendingLogDeletion = null, logMenuSession = null,
                deleteLogSelected = false, selectedField = DiveSettingsField.Log,
                logIndex = (index + offset).coerceIn(0, (logs.size + offset - 1).coerceAtLeast(0)))))
        }
        return Reduction(state)
    }
    if (command == DiveSettingsCommand.ConfirmLogDeletion || command == DiveSettingsCommand.CancelLogDeletion) return Reduction(state)
    if (dive.logMenuSession != null) {
        if (command == DiveSettingsCommand.CloseLogMenu || command == DiveSettingsCommand.Back ||
            (command == DiveSettingsCommand.Confirm && !dive.logMenuDeleteSelected))
            return Reduction(state.copy(diveProfile = dive.copy(logMenuSession = null)))
        if (command is DiveSettingsCommand.SelectLogMenuAction)
            return Reduction(state.copy(diveProfile = dive.copy(logMenuDeleteSelected = command.delete)))
        if (command is DiveSettingsCommand.Navigate || command is DiveSettingsCommand.Adjust)
            return Reduction(state.copy(diveProfile = dive.copy(logMenuDeleteSelected = !dive.logMenuDeleteSelected)))
        if (command == DiveSettingsCommand.Confirm)
            return Reduction(state.copy(diveProfile = dive.copy(pendingLogDeletion = dive.logMenuSession, deleteLogSelected = false)))
        return Reduction(state)
    }
    if (command is DiveSettingsCommand.SelectLogMenuAction || command == DiveSettingsCommand.CloseLogMenu) return Reduction(state)
    val fields = DiveSettingsField.entries
    if (command == DiveSettingsCommand.Back ||
        (command == DiveSettingsCommand.Confirm && dive.selectedField == DiveSettingsField.Back)) {
        return Reduction(state.copy(mode = AppMode.CameraLive))
    }
    if (command is DiveSettingsCommand.Select) return Reduction(state.copy(diveProfile = dive.copy(selectedField = command.field)))
    if (command is DiveSettingsCommand.Navigate) return Reduction(state.copy(diveProfile = dive.copy(
        selectedField = fields[Math.floorMod(dive.selectedField.ordinal + command.delta, fields.size)])))
    if (dive.selectedField == DiveSettingsField.Alerts) return Reduction(
        if (command == DiveSettingsCommand.Confirm) state.copy(airAlerts = state.airAlerts.copy(menuOpen = true, page = AirPage.Home, selectedRow = 0, backStack = emptyList())) else state)
    if (dive.selectedField == DiveSettingsField.Gas) return Reduction(
        if (command == DiveSettingsCommand.Confirm && dive.active == null)
            state.copy(diveProfile = dive.copy(gasMenuOpen = true, gasMenuField = GasMenuField.Type)) else state)
    val delta = if (command is DiveSettingsCommand.Adjust) command.delta.coerceIn(-1, 1) else 1
    if (dive.selectedField == DiveSettingsField.Log) {
        if (command == DiveSettingsCommand.Confirm) return Reduction(state.copy(diveProfile = dive.copy(
            logMenuSession = dive.selectedSavedLog, logMenuDeleteSelected = true)))
        val count = dive.logs.size + if (dive.active != null) 1 else 0
        return Reduction(state.copy(diveProfile = dive.copy(logIndex = if (count == 0) 0 else Math.floorMod(dive.logIndex + delta, count))))
    }
    // Lock the configuration captured by an active dive, even through stale pressure or reconnects.
    if (dive.active != null || dive.selectedField == DiveSettingsField.Back) return Reduction(state)
    val settings = dive.settings
    val updated = when (dive.selectedField) {
        DiveSettingsField.StopDepth -> settings.copy(stopDepthMeters = (settings.stopDepthMeters + delta).coerceIn(3, 6))
        DiveSettingsField.StopDuration -> settings.copy(stopDurationSeconds = if (settings.stopDurationSeconds == 180) 300 else 180)
        else -> settings
    }
    return Reduction(state.copy(diveProfile = dive.copy(settings = updated)))
}

private fun reduceGasMenu(state: AppState, command: DiveSettingsCommand): Reduction {
    val dive = state.diveProfile
    val field = dive.gasMenuField
    val gas = dive.settings.gas
    if (command == DiveSettingsCommand.Back || command == DiveSettingsCommand.CloseGasMenu ||
        (command == DiveSettingsCommand.Confirm && field == GasMenuField.Done))
        return Reduction(state.copy(diveProfile = dive.copy(gasMenuOpen = false)))
    val fields = gasMenuFields(gas)
    if (command is DiveSettingsCommand.SelectGasField) return Reduction(
        if (command.field in fields) state.copy(diveProfile = dive.copy(gasMenuField = command.field)) else state)
    if (command is DiveSettingsCommand.Navigate || command == DiveSettingsCommand.Confirm) {
        val delta = if (command is DiveSettingsCommand.Navigate) command.delta else 1
        return Reduction(state.copy(diveProfile = dive.copy(gasMenuField = fields[Math.floorMod(fields.indexOf(field) + delta, fields.size)])))
    }
    if (command !is DiveSettingsCommand.Adjust || dive.active != null) return Reduction(state)
    val delta = command.delta.coerceIn(-1, 1)
    val updated = when (field) {
        GasMenuField.Type -> {
            val type = when { gas == DiveGas() -> 0; gas.heliumPercent == 0 -> 1; else -> 2 }
            listOf(DiveGas(), DiveGas(32), DiveGas(21, 35))[Math.floorMod(type + delta, 3)]
        }
        GasMenuField.Oxygen -> if (gas == DiveGas()) gas else gas.copy(
            oxygenPercent = (gas.oxygenPercent + delta).coerceIn(if (gas.heliumPercent == 0) 22 else 10, 100 - gas.heliumPercent))
        GasMenuField.Helium -> if (gas.heliumPercent == 0) gas else gas.copy(
            heliumPercent = (gas.heliumPercent + delta).coerceIn(1, 100 - gas.oxygenPercent))
        GasMenuField.Done -> gas
    }
    return Reduction(state.copy(diveProfile = dive.copy(settings = dive.settings.copy(gas = updated))))
}
