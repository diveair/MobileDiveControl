package com.mobiledivecontrol.ui.camera

import com.mobiledivecontrol.core.CameraCatalog
import kotlin.math.abs

/**
 * The recording start gate refuses a rate only on evidence: a non-empty probe for the selected
 * size that excludes it. With no camera information or probe yet, the start falls through to the
 * existing bind deferral, which runs the gate again once the graph is ready. Slow Motion 48 and
 * 100 fps record their 60 and 120 fps sources, so a probed source admits them.
 */
internal fun recordingRateRefused(probedRates: Collection<Int>, captureFps: Int?, slowMotion: Boolean): Boolean {
    if (probedRates.isEmpty()) return false
    if (captureFps == null) return true
    if (captureFps in probedRates) return false
    val source = CameraCatalog.slowMotionSourceFps(captureFps)
    return !(slowMotion && source != captureFps && source in probedRates)
}

/** How a finalized take reaches its playback rate. */
internal enum class PlaybackRetime {
    /** Capture and playback rates match: the take is used as recorded. */
    Untouched,

    /** Variable-rate capture (Video Auto FPS) or unreadable timing: the nominal capture/playback ratio. */
    Nominal,

    /** Fixed-rate capture with sound: video and audio share the measured capture cadence. */
    Measured,

    /** Fixed-rate silent capture: every frame on an exact constant playback clock. */
    Exact,
}

internal fun playbackRetimeFor(
    captureFps: Int,
    playbackFps: Double,
    fixedRate: Boolean,
    timingKnown: Boolean,
    hasAudio: Boolean,
): PlaybackRetime = when {
    abs(captureToPlaybackTimestampScale(captureFps, playbackFps) - 1.0) <= 0.000_001 -> PlaybackRetime.Untouched
    !fixedRate || !timingKnown -> PlaybackRetime.Nominal
    hasAudio -> PlaybackRetime.Measured
    else -> PlaybackRetime.Exact
}

/**
 * Timestamp multiplier that lands [frames] pictures spanning [firstUs]..[lastUs] (presentation
 * order) on [playbackFps] on average, so audio changed by the same ratio stays in sync. A take
 * too short to measure, or whose span disagrees implausibly with [nominal], keeps [nominal].
 */
internal fun measuredTimestampScale(frames: Int, firstUs: Long, lastUs: Long, playbackFps: Double, nominal: Double): Double {
    if (frames < 2 || lastUs <= firstUs || !playbackFps.isFinite() || playbackFps <= 0.0) return nominal
    val measuredFps = (frames - 1).toDouble() * 1_000_000.0 / (lastUs.toDouble() - firstUs.toDouble())
    val scale = measuredFps / playbackFps
    return if (scale.isFinite() && scale >= nominal * 0.5 && scale <= nominal * 2.0) scale else nominal
}

/** An exact playback clock of [numerator]/[denominator] frames per second; 29.97 is 30000/1001. */
internal data class FrameClock(val numerator: Long, val denominator: Long) {
    init {
        require(numerator > 0 && denominator > 0)
    }

    /** Nearest whole rate, for the container's frame-rate hint. */
    val roundedFps: Int
        get() = (Math.addExact(numerator, denominator / 2) / denominator).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

    /** Presentation time of the frame at presentation-order [index], to the nearest microsecond. */
    fun ptsUs(index: Long): Long {
        require(index >= 0)
        val scaled = Math.multiplyExact(Math.multiplyExact(index, 1_000_000L), denominator)
        return Math.addExact(scaled, numerator / 2) / numerator
    }
}

private const val MAX_PLAYBACK_FPS = 1_000.0

/** Playback choices are whole rates or the NTSC pair 23.976 and 29.97 (exactly 24000/1001 and 30000/1001). */
internal fun frameClockFor(playbackFps: Double): FrameClock {
    require(playbackFps.isFinite() && playbackFps > 0.0 && playbackFps <= MAX_PLAYBACK_FPS)
    val whole = Math.round(playbackFps)
    if (whole >= 1 && abs(playbackFps - whole) < 1e-6) return FrameClock(whole, 1)
    val ntsc = Math.round(playbackFps * 1.001)
    if (ntsc >= 1 && abs(playbackFps - ntsc * 1000.0 / 1001.0) < 0.001) return FrameClock(ntsc * 1000, 1001)
    return FrameClock(Math.round(playbackFps * 1000.0).coerceAtLeast(1L), 1000)
}

/** For each sample in decode order, its position in presentation order; equal times keep decode order. */
internal fun presentationRanks(presentation: LongArray): IntArray {
    val count = presentation.size
    var ordered = true
    for (index in 1 until count) {
        if (presentation[index] <= presentation[index - 1]) {
            ordered = false
            break
        }
    }
    if (ordered) return IntArray(count) { it }
    val order = (0 until count).sortedWith(compareBy({ presentation[it] }, { it }))
    val ranks = IntArray(count)
    order.forEachIndexed { rank, sample -> ranks[sample] = rank }
    return ranks
}
