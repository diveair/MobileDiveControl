package com.mobiledivecontrol.ui.camera

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * "Auto" EV for video: the app's own auto exposure.
 *
 * This controller takes exposure away from AE and drives ISO and shutter itself, from the
 * analysis stream's luminance:
 *
 * 1. **Dead band with hysteresis.** Small metering noise (less than [START_EV] from the target)
 *    never moves exposure; once moving it settles to within [STOP_EV], so there is no hunting.
 * 2. **Paced like the phone's own AE.** Each metered frame says what exposure the scene needs:
 *    the exposure that frame was taken with plus its metering error. Exposure closes on that at
 *    up to [MAX_SLEW_EV_PER_S], eases in over [TAU_S], and changes speed gradually ([SPEED_TAU_S]). Samsung Camera on the S25 measured
 *    about 3 stops a second with a 0.25 s tail (9 Dec 2026). Because the target comes from the
 *    frame's own exposure, changes still in flight through the camera do not cause overshoot.
 * 3. **Shutter-angle priority.** The exposure product E = ISO * t is split with the shutter held
 *    at a 180 degree angle (t = 1 / (2 fps)) for natural motion blur. ISO moves first, inside
 *    [Limits]. Only when ISO hits a bound does the shutter leave 180 degrees: shorter in bright
 *    water (no ND filter underwater), longer in the dark, but never beyond the frame period.
 *
 * Everything is O(1) per frame except metering, which samples a fixed 32 x 24 grid
 * (768 samples) through precomputed sRGB-to-linear and centre-weight tables.
 * Not thread-safe: called from the single analysis thread.
 */
internal class CinematicExposureController {

    data class Limits(
        val isoMin: Int,
        val isoMax: Int,
        val exposureMinNs: Long,
        val exposureMaxNs: Long,
        /** The longest shutter one frame holds; the shutter can never exceed it (no frame-rate sag). */
        val framePeriodNs: Long,
    )

    data class Output(val iso: Int, val exposureNs: Long)

    private var logExposure = Double.NaN // log2(ISO * seconds)
    private var velocity = 0.0          // stops per second
    private var moving = false
    private var lastEmittedLog = Double.NaN
    private var lastTimestampNs = 0L
    private var lastEmitNs = 0L

    val isSeeded: Boolean get() = !logExposure.isNaN()

    /** Starts from what AE was doing, so entering Auto never jumps. */
    fun seed(iso: Int, exposureNs: Long) {
        if (iso <= 0 || exposureNs <= 0L) return
        logExposure = log2(iso * (exposureNs / 1e9))
        velocity = 0.0
        moving = false
        lastEmittedLog = Double.NaN
        lastTimestampNs = 0L
    }

    fun reset() {
        logExposure = Double.NaN
        velocity = 0.0
        moving = false
        lastEmittedLog = Double.NaN
        lastTimestampNs = 0L
    }

    /**
     * Advances the controller by one metered frame. Returns a new sensor exposure only when it
     * differs from the last emitted one by at least [EMIT_THRESHOLD_EV] (so the camera request
     * rate stays low), or null.
     */
    fun onFrame(
        meter: Meter,
        timestampNs: Long,
        limits: Limits,
        fps: Int,
        /** log2(ISO * seconds) the metered frame was taken with, from its capture result; NaN if unknown. */
        frameLogExposure: Double = Double.NaN,
    ): Output? {
        if (!isSeeded || meter.meanLinearLuma <= 0.0) return null
        val dt = if (lastTimestampNs == 0L) 1.0 / 30.0
            else ((timestampNs - lastTimestampNs) / 1e9).coerceIn(1e-3, 0.1)
        lastTimestampNs = timestampNs

        // Highlight protection: when more than 2% of the frame is clipped, aim a little lower
        // (at most [MAX_CLIP_PENALTY_EV]) so speculars and the surface stay legible underwater.
        val clipExcess = (meter.clippedFraction - CLIP_ALLOWANCE).coerceAtLeast(0.0)
        val targetLuma = MID_GREY * 2.0.pow(-(clipExcess * CLIP_PENALTY_EV_PER_UNIT).coerceAtMost(MAX_CLIP_PENALTY_EV))
        val error = log2(targetLuma / meter.meanLinearLuma)
        // What this scene needs, measured from the exposure the frame really had.
        val distance = (if (frameLogExposure.isNaN()) logExposure else frameLogExposure) + error - logExposure

        if (!moving && abs(distance) > START_EV) moving = true
        if (moving && abs(distance) < STOP_EV) moving = false
        // The speed itself eases toward the wanted speed, so exposure neither lunges when it
        // starts nor stops dead: a pan across changing light reads as one continuous pull.
        // TAU_S is more than four times SPEED_TAU_S, which keeps the pair free of overshoot.
        val wanted = if (moving) (distance / TAU_S).coerceIn(-MAX_SLEW_EV_PER_S, MAX_SLEW_EV_PER_S) else 0.0
        velocity += (wanted - velocity) * (1.0 - exp(-dt / SPEED_TAU_S))
        logExposure += velocity * dt

        // Hold the state inside what the sensor can do, so it never winds up. The whole-number ISO
        // is not fed back: its rounding would move the state on frames that changed nothing.
        val longestNs = minOf(limits.exposureMaxNs, limits.framePeriodNs)
        logExposure = logExposure.coerceIn(
            log2(limits.isoMin * (limits.exposureMinNs / 1e9)),
            log2(limits.isoMax * (longestNs / 1e9)).coerceAtLeast(log2(limits.isoMin * (limits.exposureMinNs / 1e9))),
        )
        val out = split(logExposure, limits, fps)
        if (!lastEmittedLog.isNaN() &&
            (abs(logExposure - lastEmittedLog) < EMIT_THRESHOLD_EV || timestampNs - lastEmitNs < (if (abs(velocity) > FAST_SLEW_EV_PER_S) FAST_EMIT_INTERVAL_NS else MIN_EMIT_INTERVAL_NS))
        ) return null
        lastEmittedLog = logExposure
        lastEmitNs = timestampNs
        return out
    }

    /** Luminance summary of one analysis frame. */
    data class Meter(val meanLinearLuma: Double, val clippedFraction: Double)

    // The image layout is stable for a bound analyzer. Preserve the original sample order
    // and cache byte offsets only. The buffer and its limit belong to the current frame.
    private val sampleOffsets = IntArray(GRID_W * GRID_H)
    private var sampleWidth = 0
    private var sampleHeight = 0
    private var sampleRowStride = 0
    private var samplePixelStride = 0

    fun meter(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int = 4): Meter {
        if (width <= 0 || height <= 0 || rowStride <= 0 || pixelStride <= 0) return Meter(0.0, 0.0)
        if (width != sampleWidth || height != sampleHeight ||
            rowStride != sampleRowStride || pixelStride != samplePixelStride) {
            for (gy in 0 until GRID_H) {
                val y = (2L * gy + 1L) * height / (2L * GRID_H)
                for (gx in 0 until GRID_W) {
                    val x = (2L * gx + 1L) * width / (2L * GRID_W)
                    sampleOffsets[gy * GRID_W + gx] = (y * rowStride + x * pixelStride)
                        .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }
            }
            sampleWidth = width
            sampleHeight = height
            sampleRowStride = rowStride
            samplePixelStride = pixelStride
        }
        val lastStart = buffer.limit() - 3
        var luma = 0.0
        var clipped = 0
        for (sample in sampleOffsets.indices) {
            val offset = sampleOffsets[sample]
            if (offset > lastStart) continue
            val r = buffer.get(offset).toInt() and 255
            val g = buffer.get(offset + 1).toInt() and 255
            val b = buffer.get(offset + 2).toInt() and 255
            if (r >= 250 || g >= 250 || b >= 250) clipped++
            val y709 = RED_LINEAR[r] + GREEN_LINEAR[g] + BLUE_LINEAR[b]
            luma += y709 * WEIGHTS[sample]
        }
        return Meter(luma, clipped.toDouble() / sampleOffsets.size)
    }

    companion object {
        const val MID_GREY = 0.18
        const val START_EV = 0.08
        const val STOP_EV = 0.02
        /** The owner's figure (9 Dec 2026). Samsung Camera's own AE on the S25 peaks near 3 stops a second. */
        const val MAX_SLEW_EV_PER_S = 18.0

        /**
         * Above this speed every frame is written instead of every other one, so a fast change
         * still moves in steps of about a tenth of a stop. Measured need, 9 Dec 2026: swinging
         * between a dim near subject and daylight is seven stops, and at 3 EV/s the picture spent
         * over two seconds too dark or too bright on every swing.
         */
        const val FAST_SLEW_EV_PER_S = 3.0
        const val FAST_EMIT_INTERVAL_NS = 12_000_000L
        /** Approach time constant: a 1-stop change is within 0.1 stop after about 0.6 s. */
        const val TAU_S = 0.22
        /** How quickly the speed itself changes: no visible start or stop. */
        const val SPEED_TAU_S = 0.05
        const val EMIT_THRESHOLD_EV = 1.0 / 48.0
        /** At most ~30 sensor updates per second, and only while exposure moves: steps of 0.1 stop or less. */
        const val MIN_EMIT_INTERVAL_NS = 33_000_000L
        const val CLIP_ALLOWANCE = 0.02
        const val CLIP_PENALTY_EV_PER_UNIT = 8.0
        const val MAX_CLIP_PENALTY_EV = 1.0 / 3.0

        private val LN2 = ln(2.0)
        fun log2(x: Double): Double = ln(x) / LN2

        /**
         * The longest shutter a frame of [framePeriodNs] holds with the sensor's readout gap left
         * free. A shutter that fills the frame makes the sensor lengthen the frame instead: on the
         * S25 at FHD 60 a 16.65 ms exposure came back as a 16.82 ms frame (59.4 fps) where 13.0 ms
         * came back as 16.67 ms. The gap measured there is 0.17 ms; one part in 32 of the frame
         * leaves 0.52 ms at 60 fps and more at every slower rate.
         */
        fun longestShutterNs(framePeriodNs: Long): Long = framePeriodNs - (framePeriodNs shr 5)

        /** Splits log2(ISO*s) into ISO + shutter with 180 degree shutter priority. Pure. */
        fun split(logExposure: Double, limits: Limits, fps: Int): Output {
            val e = 2.0.pow(logExposure) // ISO * seconds
            val maxShutterS = minOf(limits.exposureMaxNs, limits.framePeriodNs) / 1e9
            val minShutterS = limits.exposureMinNs / 1e9
            val preferredS = (1.0 / (2.0 * fps.coerceAtLeast(1))).coerceIn(minShutterS, maxShutterS)
            var shutterS = preferredS
            var iso = e / shutterS
            if (iso > limits.isoMax) {
                iso = limits.isoMax.toDouble()
                shutterS = (e / iso).coerceIn(minShutterS, maxShutterS)
            } else if (iso < limits.isoMin) {
                iso = limits.isoMin.toDouble()
                shutterS = (e / iso).coerceIn(minShutterS, maxShutterS)
            }
            // ISO is a whole number: at ISO 25 one step is 4 % of brightness. The shutter takes up
            // the remainder (at most 2 % away from its angle), so brightness moves without steps.
            val wholeIso = iso.roundToInt().coerceIn(limits.isoMin, limits.isoMax)
            shutterS = (e / wholeIso).coerceIn(minShutterS, maxShutterS)
            return Output(
                iso = wholeIso,
                exposureNs = (shutterS * 1e9).toLong().coerceIn(limits.exposureMinNs, minOf(limits.exposureMaxNs, limits.framePeriodNs)),
            )
        }

        // ── Metering ────────────────────────────────────────────────────────────────────────
        private const val GRID_W = 32
        private const val GRID_H = 24
        private const val CENTRE_SIGMA = 0.21

        /** sRGB 8-bit code -> linear light, computed once. */
        private val SRGB_TO_LINEAR = FloatArray(256) { code ->
            val c = code / 255.0
            (if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)).toFloat()
        }

        private val RED_LINEAR = FloatArray(256) { 0.2126f * SRGB_TO_LINEAR[it] }
        private val GREEN_LINEAR = FloatArray(256) { 0.7152f * SRGB_TO_LINEAR[it] }
        private val BLUE_LINEAR = FloatArray(256) { 0.0722f * SRGB_TO_LINEAR[it] }

        /**
         * Gaussian centre weighting, normalised. The spread was 0.25 of the frame until 9 Dec 2026;
         * a bright surround then still pulled a centred subject dark, so it is now [CENTRE_SIGMA]:
         * the middle third of the picture carries 32 % of the reading (0.17 was tried the same day and
         * shifted brightness too much when something crossed the centre).
         */
        private val WEIGHTS: FloatArray = run {
            val w = FloatArray(GRID_W * GRID_H)
            var sum = 0.0
            for (y in 0 until GRID_H) for (x in 0 until GRID_W) {
                val dx = (x + 0.5) / GRID_W - 0.5
                val dy = (y + 0.5) / GRID_H - 0.5
                val v = exp(-(dx * dx + dy * dy) / (2 * CENTRE_SIGMA * CENTRE_SIGMA))
                w[y * GRID_W + x] = v.toFloat()
                sum += v
            }
            for (i in w.indices) w[i] = (w[i] / sum).toFloat()
            w
        }
    }
}
