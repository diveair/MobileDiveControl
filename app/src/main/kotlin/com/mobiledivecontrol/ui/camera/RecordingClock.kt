package com.mobiledivecontrol.ui.camera

import android.net.Uri
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf

/**
 * Live recording telemetry, written by [CameraRuntimeController]'s recorder callbacks and read
 * by the HUD badge. Plain compose state rather than core AppState on purpose: the duration
 * ticks many times a second and has no business on the control-critical reducer path.
 */
object RecordingClock {
    /** Real wall-clock time spent capturing the current logical recording. */
    val durationMs: MutableState<Long> = mutableLongStateOf(0L)
    /** Encoded playback length for Hyperlapse; identical to [durationMs] in ordinary video. */
    val playbackDurationMs: MutableState<Long> = mutableLongStateOf(0L)
    /** Selected Hyperlapse acceleration, used to derive output time between recorder callbacks. */
    val timeLapseSpeedFactor: MutableState<Int> = mutableIntStateOf(1)
    val paused: MutableState<Boolean> = mutableStateOf(false)
    /** URI exists after all finalised session segments have been assembled for preview. */
    val reviewUri: MutableState<Uri?> = mutableStateOf(null)
    /** Count from the finalized Slow Motion video track, including all resumed segments. */
    val reviewFrameCount: MutableState<Int?> = mutableStateOf(null)
    /** Preview clock for raw 48 fps selections; frame selection is deferred to Save. */
    val reviewPlaybackSpeed: MutableState<Float> = mutableStateOf(1f)
    val reviewFinalizing: MutableState<Boolean> = mutableStateOf(false)
    /**
     * Main thread only. The newest recording session; it owns this clock. A detached controller
     * that is still finishing an older session must not reset a newer session's clock.
     */
    internal var session = 0L
}

/**
 * CameraX reports a recording's `VideoRecordEvent.Status` once per encoded frame (60 Hz at
 * UHD60) while every live reader of the clock renders whole seconds, so Compose only needs a
 * new value when the displayed second changes. The first value of a segment is still published
 * at once: it is the "recorder started" signal the instrumentation waits for. Pause, resume and
 * finalize write their exact millisecond values directly and are not routed through this gate.
 */
internal fun shouldPublishRecordingClock(publishedMs: Long, totalMs: Long): Boolean =
    (publishedMs == 0L && totalMs > 0L) || totalMs / 1_000L != publishedMs / 1_000L
