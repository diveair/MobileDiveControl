package com.mobiledivecontrol.ui.camera

import kotlin.math.abs
import kotlin.math.exp

/**
 * Autofocus that arrives like a focus puller's hand instead of the lens motor's.
 *
 * The camera keeps deciding WHERE focus belongs (its phase-detect target, in dioptres); this
 * decides HOW the lens gets there: it eases in, travels no faster than [maxSpeed], and slows
 * into the plane with no overshoot. Small disagreements inside the depth of field are ignored,
 * so a settled picture is left alone and nothing is written while the lens rests.
 */
internal class AutofocusPullFollower {
    /** The plane last commanded, dioptres. */
    var position = 0.0
        private set

    /** True while a pull is travelling. */
    var moving = false
        private set

    /** True when the camera's target lies nearer than the lens stands. */
    val towardNear: Boolean
        get() = !target.isNaN() && target > position

    private var velocity = 0.0
    private var target = Double.NaN
    private var written = Double.NaN
    private var offTargetSamples = 0

    fun reset(positionDiopters: Double) {
        position = if (positionDiopters.isFinite()) positionDiopters.coerceAtLeast(0.0) else 0.0
        velocity = 0.0
        target = Double.NaN
        written = position
        offTargetSamples = 0
        moving = false
    }

    /**
     * Advance by [dtSeconds]. [measured] is the camera's newest target in dioptres, or NaN on a
     * frame that carried none. Returns the plane to command, or null when the lens should rest.
     */
    fun step(measured: Double, dtSeconds: Double, maxSpeed: Double, nearest: Double, farthest: Double = 0.0): Double? {
        val dt = if (dtSeconds.isFinite()) dtSeconds.coerceIn(0.0, MAX_DT_S) else 0.0
        val low = farthest.coerceAtLeast(0.0)
        val high = nearest.coerceAtLeast(low)
        if (measured.isFinite()) {
            val wanted = measured.coerceIn(low, high)
            target = if (target.isNaN()) wanted else target + (wanted - target) * TARGET_BLEND
            val startBand = maxOf(START_DIOPTERS, position * START_FRACTION)
            if (!moving) {
                // Both the running value and the newest sample must disagree, on the same side:
                // one stray reading cannot start a pull.
                val off = target - position
                val raw = wanted - position
                offTargetSamples = if (abs(off) > startBand && abs(raw) > startBand && (off > 0.0) == (raw > 0.0)) offTargetSamples + 1 else 0
                if (offTargetSamples >= START_SAMPLES) {
                    moving = true
                    offTargetSamples = 0
                }
            }
        }
        if (!moving || target.isNaN()) return null
        val distance = target - position
        val cap = if (maxSpeed.isFinite() && maxSpeed > 0.0) minOf(maxSpeed, MAX_SPEED_D_PER_S) else MAX_SPEED_D_PER_S
        val wantedSpeed = (distance / APPROACH_TAU_S).coerceIn(-cap, cap)
        velocity += (wantedSpeed - velocity) * (1.0 - exp(-dt / EASE_IN_TAU_S))
        position = (position + velocity * dt).coerceIn(low, high)
        if (abs(target - position) < STOP_DIOPTERS) {
            // Arrived: land exactly once, then rest until the scene asks again.
            moving = false
            velocity = 0.0
            if (written.isNaN() || abs(position - written) >= WRITE_STEP_DIOPTERS / 2) {
                written = position
                return position
            }
            return null
        }
        if (!written.isNaN() && abs(position - written) < WRITE_STEP_DIOPTERS) return null
        written = position
        return position
    }

    companion object {
        /**
         * A disagreement smaller than this leaves the lens alone. It has to stay small: at the far
         * end 0.3 D is the difference between infinity and three metres, and the first build's
         * wider band left distant scenes soft.
         */
        const val START_DIOPTERS = 0.08

        /** Close up the target is noisier, so the band widens with the plane. */
        const val START_FRACTION = 0.015

        /** The disagreement must persist this many target samples (about 0.1 s) to start a pull. */
        const val START_SAMPLES = 3

        /** A pull ends this close to the target. */
        const val STOP_DIOPTERS = 0.01

        /** Share of each new target sample that is believed; the rest is the running value. */
        const val TARGET_BLEND = 0.35

        /** How quickly the pull takes up speed: the ease-in. */
        const val EASE_IN_TAU_S = 0.07

        /** How the pull sheds speed into the plane: the ease-out. More than four ease-ins, so it cannot overshoot. */
        const val APPROACH_TAU_S = 0.30

        /** Travel ceiling whatever the ramp setting: near limit to infinity takes about a second and a half. */
        const val MAX_SPEED_D_PER_S = 8.0

        /** Smallest lens move worth a write (about two actuator steps). */
        const val WRITE_STEP_DIOPTERS = 0.005

        private const val MAX_DT_S = 0.1
    }
}
