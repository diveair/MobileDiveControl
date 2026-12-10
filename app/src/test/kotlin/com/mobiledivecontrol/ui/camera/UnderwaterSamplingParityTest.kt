package com.mobiledivecontrol.ui.camera

import android.graphics.ImageFormat
import android.graphics.PixelFormat
import androidx.camera.core.ImageProxy
import com.mobiledivecontrol.core.LinearRgb
import com.mobiledivecontrol.core.UnderwaterFrameObservation
import com.mobiledivecontrol.core.WhiteBalanceChromaticity
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UnderwaterSamplingParityTest {
    private companion object {
        // Medians are quantised to one of the analyzer's 256 log-chroma bins over [-2.4, 2.4].
        const val ONE_BIN = 4.8 / 255

        // Panorama's analysis leg on the S25: 4000x3000 YUV_420_888 with rows padded to 4032 bytes.
        const val FRAME_WIDTH = 4000
        const val FRAME_HEIGHT = 3000
        const val ROW_STRIDE = 4032

        // Band edges of the underwater scene: multiples of 200 rows, which strides 8 and 50 both divide.
        const val GLARE_END = 200
        const val DEEP_START = 2800
    }

    @Test
    fun `log table difference equals ln of the linear ratio for every accepted code`() {
        for (numerator in 1..255) for (denominator in 1..255) {
            val expected = ln(
                UnderwaterFrameAnalyzer.linearizeByte(numerator) / UnderwaterFrameAnalyzer.linearizeByte(denominator),
            )
            val actual = UnderwaterFrameAnalyzer.logChromaRatio(numerator, denominator)
            assertTrue(abs(expected - actual) <= 1e-12, "codes $numerator/$denominator: $expected vs $actual")
        }
    }

    @Test
    fun `stride keeps 640x480 at 8 and bounds large frames near 4800 samples`() {
        assertEquals(8, UnderwaterFrameAnalyzer.sampleStride(640, 480))
        assertEquals(8, UnderwaterFrameAnalyzer.sampleStride(640, 360))
        assertEquals(8, UnderwaterFrameAnalyzer.sampleStride(1, 1))
        assertEquals(8, UnderwaterFrameAnalyzer.sampleStride(0, 0))
        assertEquals(50, UnderwaterFrameAnalyzer.sampleStride(4000, 3000))
        // Products beyond Int range are computed in Double, never wrapped.
        assertTrue(UnderwaterFrameAnalyzer.sampleStride(65_536, 65_536) > 8)
        for ((width, height) in listOf(1920 to 1080, 3264 to 2448, 4000 to 3000, 4032 to 3024)) {
            val stride = UnderwaterFrameAnalyzer.sampleStride(width, height)
            val samples = ((width - stride / 2 + stride - 1) / stride) * ((height - stride / 2 + stride - 1) / stride)
            assertTrue(samples in 3_500..4_800, "$width x $height stride $stride gives $samples samples")
        }
    }

    @Test
    fun `large frame with the wider stride estimates the same neutral as the 640x480 frame`() {
        val reference = analyze(640, 480)
        val large = analyze(3264, 2448)
        // This scene's neutral lies beyond the 10,000 K end of the dial, where kelvin clamps and
        // cannot discriminate, so the log-chroma medians themselves are compared.
        assertNeutralWithinOneBin(reference, large)
        assertTrue(abs(reference.neutralConfidence - large.neutralConfidence) <= 0.05)
        assertTrue(abs(reference.clippedFraction - large.clippedFraction) <= 0.02)
        assertTrue(abs(reference.starvedFraction - large.starvedFraction) <= 0.02)
        assertTrue(large.sampledPixels >= 32)
    }

    /**
     * The pre-round estimator (stride 8: 187,500 reads) and the current one (stride 50: 4,800
     * reads) on the same noisy frame shaped like Panorama's analysis leg, the only producer of
     * analysis frames above 640x480. Each median is quantised to a histogram bin, so one bin is
     * the agreement the design supports. At this scene's 7,800 K one bin is about 75 K in log R/G
     * and 120 K in log B/G (about 200 K if both move one bin in opposite directions), not the
     * 25 K first claimed.
     */
    @Test
    fun `current estimator matches the pre-round stride 8 estimator on a noisy 12 MP YUV frame`() {
        val frame = underwaterYuvFrame()
        val legacy = checkNotNull(LegacyUnderwaterFrameAnalyzer().analyze(frame, 0L)) { "legacy observation is null" }
        val current = checkNotNull(UnderwaterFrameAnalyzer().analyze(frame, 0L)) { "current observation is null" }
        // Guards that keep the comparison meaningful: an unclamped neutral, real clipping and starvation.
        val legacyKelvin = kelvin(legacy)
        assertTrue(legacyKelvin in 7_500.0..8_500.0, "scene neutral $legacyKelvin K")
        assertTrue(legacy.clippedFraction > 0.05 && legacy.starvedFraction > 0.05, "scene lost its bands")

        assertNeutralWithinOneBin(legacy, current)
        assertTrue(
            abs(legacy.neutralConfidence - current.neutralConfidence) <= 0.05,
            "confidence ${legacy.neutralConfidence} vs ${current.neutralConfidence}",
        )
        assertTrue(
            abs(legacy.clippedFraction - current.clippedFraction) <= 0.02,
            "clipped ${legacy.clippedFraction} vs ${current.clippedFraction}",
        )
        assertTrue(
            abs(legacy.starvedFraction - current.starvedFraction) <= 0.02,
            "starved ${legacy.starvedFraction} vs ${current.starvedFraction}",
        )
    }

    /**
     * PINNED DIVERGENCE, pending the owner's sign-off (review finding #9; production unchanged).
     * The accepted < 32 floor was kept while 12 MP frames moved from stride 8 to stride 50, so a
     * non-null observation now needs 32 of 4,800 samples (0.67% mid-tone coverage) instead of 32
     * of 187,500 (0.017%). A torch-lit 160x160 patch on black water covers 0.21%: 400 legacy
     * samples, a low-confidence observation, against 16 current ones, null. Only Panorama with
     * Auto Underwater white balance analyses such frames. If the owner chooses parity, this is
     * the test to flip.
     */
    @Test
    fun `pinned divergence pending owner sign-off - a small lit patch on black is null at stride 50 but observed at stride 8`() {
        val frame = litPatchOnBlackYuvFrame()
        assertNotNull(LegacyUnderwaterFrameAnalyzer().analyze(frame, 0L), "stride 8 accepts 400 patch samples")
        assertNull(UnderwaterFrameAnalyzer().analyze(frame, 0L), "stride 50 accepts 16 patch samples, under the floor of 32")
    }

    private fun kelvin(observation: UnderwaterFrameObservation): Double {
        val xyz = checkNotNull(WhiteBalanceChromaticity.linearRgbToXyz(observation.neutralLinearRgb))
        val xy = checkNotNull(WhiteBalanceChromaticity.xyzToXy(xyz))
        return checkNotNull(WhiteBalanceChromaticity.xyToKelvinAndTint(xy)).kelvin
    }

    /** Neutral log R/G and log B/G medians agree within one histogram bin. */
    private fun assertNeutralWithinOneBin(expected: UnderwaterFrameObservation, actual: UnderwaterFrameObservation) {
        // neutralLinearRgb is (exp(logRg), 1, exp(logBg)); the allowance absorbs the exp/ln round trip.
        val rgBins = abs(ln(expected.neutralLinearRgb.red) - ln(actual.neutralLinearRgb.red)) / ONE_BIN
        val bgBins = abs(ln(expected.neutralLinearRgb.blue) - ln(actual.neutralLinearRgb.blue)) / ONE_BIN
        assertTrue(rgBins <= 1.0 + 1e-6, "log R/G medians are $rgBins bins apart")
        assertTrue(bgBins <= 1.0 + 1e-6, "log B/G medians are $bgBins bins apart")
    }

    private fun analyze(width: Int, height: Int): UnderwaterFrameObservation =
        checkNotNull(UnderwaterFrameAnalyzer().analyze(scene(width, height), 0L))

    /** A resolution-independent underwater-looking scene: smooth cast plus cell-sized texture. */
    private fun scene(width: Int, height: Int): ImageProxy {
        val bytes = ByteArray(width * height * 4)
        for (y in 0 until height) {
            val v = (y + 0.5) / height
            for (x in 0 until width) {
                val u = (x + 0.5) / width
                val cell = ((u * 97).toInt() * 73_856_093) xor ((v * 71).toInt() * 19_349_663)
                val noise = ((cell ushr 8) and 63) - 32
                val red = 70 + 45 * sin(6 * u) * cos(4 * v) + noise / 2
                val green = 120 + 60 * u + noise
                val blue = 140 + 40 * v + noise
                val offset = (y * width + x) * 4
                bytes[offset] = red.toInt().coerceIn(0, 255).toByte()
                bytes[offset + 1] = green.toInt().coerceIn(0, 255).toByte()
                bytes[offset + 2] = blue.toInt().coerceIn(0, 255).toByte()
                bytes[offset + 3] = 255.toByte()
            }
        }
        val plane = object : ImageProxy.PlaneProxy {
            override val buffer: ByteBuffer get() = ByteBuffer.wrap(bytes)
            override val rowStride = width * 4
            override val pixelStride = 4
        }
        return imageProxy(PixelFormat.RGBA_8888, width, height, plane)
    }

    /**
     * A near-grey underwater cast, a little blue and short of red, lit from above (luma 165 at
     * the top down to 115), between a clipped surface-glare band and a deep-water band whose red
     * channel is starved. Neither band is ever accepted, so the neutral comes from the cast.
     */
    private fun underwaterYuvFrame(): ImageProxy = yuvFrame(
        luma = { _, y ->
            when {
                y < GLARE_END -> 245
                y >= DEEP_START -> 40
                else -> 115 + 50 * (DEEP_START - y) / (DEEP_START - GLARE_END)
            }
        },
        u = { cx, cy -> if (2 * cy >= DEEP_START) 150 else 131 + 4 * cx / (FRAME_WIDTH / 2) },
        v = { _, cy -> if (2 * cy >= DEEP_START) 100 else 123 - 4 * cy / (FRAME_HEIGHT / 2) },
    )

    /** Black water with one torch-lit 160x160 mid-tone patch at the centre (0.21% of the frame). */
    private fun litPatchOnBlackYuvFrame(): ImageProxy = yuvFrame(
        luma = { x, y -> if (inLitPatch(x, y)) 140 else 16 },
        u = { cx, cy -> if (inLitPatch(2 * cx, 2 * cy)) 132 else 128 },
        v = { cx, cy -> if (inLitPatch(2 * cx, 2 * cy)) 121 else 128 },
    )

    private fun inLitPatch(x: Int, y: Int) = x in 1_920 until 2_080 && y in 1_420 until 1_580

    /**
     * A 4000x3000 YUV_420_888 frame laid out like Panorama's analysis buffer: a luma plane with
     * 4032-byte rows and NV12 chroma, whose U and V planes are views of one interleaved buffer
     * (pixelStride 2, V one byte after U). The scene gives noise-free luma per pixel and U/V per
     * 2x2 block; a fixed-seed LCG adds -3..3 codes to every luma pixel and every chroma sample.
     * About 18 MB, built once per test.
     */
    private inline fun yuvFrame(
        luma: (x: Int, y: Int) -> Int,
        u: (cx: Int, cy: Int) -> Int,
        v: (cx: Int, cy: Int) -> Int,
    ): ImageProxy {
        val noise = Lcg(seed = 20_261_203)
        // Largest index 2999 * 4032 + 3999 = 12,095,967: far inside Int range.
        val lumaPlane = ByteArray(ROW_STRIDE * FRAME_HEIGHT)
        for (y in 0 until FRAME_HEIGHT) for (x in 0 until FRAME_WIDTH) {
            lumaPlane[y * ROW_STRIDE + x] = (luma(x, y) + noise.next()).coerceIn(0, 255).toByte()
        }
        val chromaPlane = ByteArray(ROW_STRIDE * (FRAME_HEIGHT / 2))
        for (cy in 0 until FRAME_HEIGHT / 2) for (cx in 0 until FRAME_WIDTH / 2) {
            val offset = cy * ROW_STRIDE + cx * 2
            chromaPlane[offset] = (u(cx, cy) + noise.next()).coerceIn(0, 255).toByte()
            chromaPlane[offset + 1] = (v(cx, cy) + noise.next()).coerceIn(0, 255).toByte()
        }
        return imageProxy(
            ImageFormat.YUV_420_888,
            FRAME_WIDTH,
            FRAME_HEIGHT,
            planeView(lumaPlane, offset = 0, pixelStride = 1),
            planeView(chromaPlane, offset = 0, pixelStride = 2),
            planeView(chromaPlane, offset = 1, pixelStride = 2),
        )
    }

    private fun planeView(bytes: ByteArray, offset: Int, pixelStride: Int) = object : ImageProxy.PlaneProxy {
        override val buffer: ByteBuffer get() = ByteBuffer.wrap(bytes, offset, bytes.size - offset).slice()
        override val rowStride = ROW_STRIDE
        override val pixelStride = pixelStride
    }

    /** Answers exactly the ImageProxy calls the analyzers and AnalysisPixelReader make. */
    private fun imageProxy(format: Int, width: Int, height: Int, vararg planes: ImageProxy.PlaneProxy): ImageProxy =
        Proxy.newProxyInstance(ImageProxy::class.java.classLoader, arrayOf(ImageProxy::class.java)) { _, method, _ ->
            when (method.name) {
                "getFormat" -> format
                "getPlanes" -> planes
                "getWidth" -> width
                "getHeight" -> height
                else -> error("Unexpected image access: ${method.name}")
            }
        } as ImageProxy

    /** Numerical Recipes LCG; the Int multiply wraps by design (arithmetic mod 2^32). */
    private class Lcg(private var seed: Int) {
        /** Uniform -3..3 from the high bits; the low bits of an LCG have short periods. */
        fun next(): Int {
            seed = seed * 1_664_525 + 1_013_904_223
            return (seed ushr 16) % 7 - 3
        }
    }

    /**
     * Verbatim copy of UnderwaterFrameAnalyzer as it was before thermal round 2 (stride 8 at
     * every size, AnalysisPixelReader.argb per pixel, ln(r / g) and ln(b / g)), kept as the
     * parity oracle. Only the name and this comment differ.
     */
    private class LegacyUnderwaterFrameAnalyzer {
        companion object {
            // 96 bins quantised a single step to roughly five percent in R/G or B/G. That is
            // visible as several hundred kelvin near the warm end of the scale. 256 bins still fit
            // in 12 KiB across all six histograms and make the estimator meaningfully continuous.
            private const val HISTOGRAM_BINS = 256
            private const val LOG_CHROMA_MIN = -2.4
            private const val LOG_CHROMA_MAX = 2.4
            private const val SAMPLE_STRIDE = 8

            private val SRGB_TO_LINEAR = DoubleArray(256) { value ->
                val x = value / 255.0
                if (x <= 0.04045) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4)
            }
            internal fun linearizeByte(value: Int): Double = SRGB_TO_LINEAR[value.coerceIn(0, 255)]
        }

        private val neutralRg = DoubleArray(HISTOGRAM_BINS)
        private val neutralBg = DoubleArray(HISTOGRAM_BINS)
        private val centreRg = DoubleArray(HISTOGRAM_BINS)
        private val centreBg = DoubleArray(HISTOGRAM_BINS)
        private val surroundRg = DoubleArray(HISTOGRAM_BINS)
        private val surroundBg = DoubleArray(HISTOGRAM_BINS)

        fun analyze(
            image: ImageProxy,
            timestampMillis: Long,
        ): UnderwaterFrameObservation? {
            val reader = AnalysisPixelReader(image)
            // CameraX supplies this analysis leg as 8-bit sRGB even when VideoCapture's independent
            // encoder surface is 10-bit HLG. Analyze the transfer actually present in this buffer.
            val transfer = SRGB_TO_LINEAR

            neutralRg.fill(0.0)
            neutralBg.fill(0.0)
            centreRg.fill(0.0)
            centreBg.fill(0.0)
            surroundRg.fill(0.0)
            surroundBg.fill(0.0)

            val centreX0 = image.width / 5
            val centreX1 = image.width * 4 / 5
            val centreY0 = image.height / 5
            val centreY1 = image.height * 4 / 5
            var attempted = 0
            var accepted = 0
            var clipped = 0
            var starved = 0
            var centreLumaSum = 0.0
            var centreLumaWeight = 0.0
            var surroundLumaSum = 0.0
            var surroundLumaWeight = 0.0

            var y = SAMPLE_STRIDE / 2
            while (y < image.height) {
                var x = SAMPLE_STRIDE / 2
                while (x < image.width) {
                    attempted++
                    val pixel = reader.argb(x, y)
                    if (pixel != null) {
                        val r8 = pixel ushr 16 and 0xff
                        val g8 = pixel ushr 8 and 0xff
                        val b8 = pixel and 0xff
                        val maximum = maxOf(r8, g8, b8)
                        if (maximum >= 250) clipped++
                        // Once a channel lives in the bottom four 8-bit codes its chromaticity is
                        // dominated by quantisation/read noise. Deep-water red often reaches this
                        // state; reporting high confidence there would amplify noise into magenta.
                        if (maximum >= 12 && minOf(r8, g8, b8) <= 3) starved++
                        val r = transfer[r8]
                        val g = transfer[g8]
                        val b = transfer[b8]
                        val luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
                        if (luma in 0.015..0.94 && r > 1e-6 && g > 1e-6 && b > 1e-6) {
                            accepted++
                            val logRg = ln(r / g).coerceIn(LOG_CHROMA_MIN, LOG_CHROMA_MAX)
                            val logBg = ln(b / g).coerceIn(LOG_CHROMA_MIN, LOG_CHROMA_MAX)
                            // Mid-tones carry more chromatic information; strongly coloured pixels
                            // remain represented but cannot dominate a neutral estimate.
                            val lumaWeight = sqrt(luma * (1.0 - luma)).coerceAtLeast(0.02)
                            val chromaWeight = 1.0 / (1.0 + 0.65 * (abs(logRg) + abs(logBg)))
                            val inCentre = x in centreX0 until centreX1 && y in centreY0 until centreY1
                            val spatialWeight = if (inCentre) 1.0 else 0.35
                            val weight = lumaWeight * chromaWeight * spatialWeight
                            add(neutralRg, logRg, weight)
                            add(neutralBg, logBg, weight)
                            if (inCentre) {
                                add(centreRg, logRg, lumaWeight)
                                add(centreBg, logBg, lumaWeight)
                                centreLumaSum += luma * lumaWeight
                                centreLumaWeight += lumaWeight
                            } else {
                                add(surroundRg, logRg, lumaWeight)
                                add(surroundBg, logBg, lumaWeight)
                                surroundLumaSum += luma * lumaWeight
                                surroundLumaWeight += lumaWeight
                            }
                        }
                    }
                    x += SAMPLE_STRIDE
                }
                y += SAMPLE_STRIDE
            }
            if (accepted < 32 || total(neutralRg) <= 0.0 || total(neutralBg) <= 0.0) return null

            val neutralLogRg = percentile(neutralRg, 0.50)
            val neutralLogBg = percentile(neutralBg, 0.50)
            val rgSpread = percentile(neutralRg, 0.85) - percentile(neutralRg, 0.15)
            val bgSpread = percentile(neutralBg, 0.85) - percentile(neutralBg, 0.15)
            val coverage = (accepted / attempted.coerceAtLeast(1).toDouble()).coerceIn(0.0, 1.0)
            val clipping = (clipped / attempted.coerceAtLeast(1).toDouble()).coerceIn(0.0, 1.0)
            val starvation = (starved / attempted.coerceAtLeast(1).toDouble()).coerceIn(0.0, 1.0)
            val concentration = exp(-0.70 * (rgSpread + bgSpread)).coerceIn(0.0, 1.0)
            // Clipping and channel starvation remain separate evidence fields and are applied once
            // by the estimator. Keeping neutralConfidence about coverage/concentration avoids
            // accidentally squaring either penalty.
            val confidence = (coverage * concentration).coerceIn(0.0, 1.0)
            val neutral = ratioRgb(neutralLogRg, neutralLogBg)

            val centre = if (total(centreRg) > 0.0 && total(centreBg) > 0.0) {
                ratioRgb(percentile(centreRg, 0.50), percentile(centreBg, 0.50))
            } else neutral
            val surround = if (total(surroundRg) > 0.0 && total(surroundBg) > 0.0) {
                ratioRgb(percentile(surroundRg, 0.50), percentile(surroundBg, 0.50))
            } else neutral

            return UnderwaterFrameObservation(
                neutralLinearRgb = neutral,
                neutralConfidence = confidence,
                centreLinearRgb = centre,
                surroundLinearRgb = surround,
                centreLuminance = if (centreLumaWeight > 0.0) centreLumaSum / centreLumaWeight else 0.0,
                surroundLuminance = if (surroundLumaWeight > 0.0) surroundLumaSum / surroundLumaWeight else 0.0,
                clippedFraction = clipping,
                sampledPixels = accepted,
                timestampMillis = timestampMillis,
                starvedFraction = starvation,
            )
        }

        private fun ratioRgb(logRg: Double, logBg: Double): LinearRgb =
            LinearRgb(red = exp(logRg), green = 1.0, blue = exp(logBg))

        private fun add(histogram: DoubleArray, value: Double, weight: Double) {
            val normalized = (value - LOG_CHROMA_MIN) / (LOG_CHROMA_MAX - LOG_CHROMA_MIN)
            val position = (normalized * (HISTOGRAM_BINS - 1)).coerceIn(0.0, HISTOGRAM_BINS - 1.0)
            val lower = position.toInt()
            val upper = (lower + 1).coerceAtMost(HISTOGRAM_BINS - 1)
            val fraction = position - lower
            histogram[lower] += weight * (1.0 - fraction)
            if (upper != lower) histogram[upper] += weight * fraction
        }

        private fun percentile(histogram: DoubleArray, fraction: Double): Double {
            val target = total(histogram) * fraction.coerceIn(0.0, 1.0)
            var accumulated = 0.0
            for (index in histogram.indices) {
                accumulated += histogram[index]
                if (accumulated >= target) {
                    val t = index.toDouble() / (HISTOGRAM_BINS - 1)
                    return LOG_CHROMA_MIN + t * (LOG_CHROMA_MAX - LOG_CHROMA_MIN)
                }
            }
            return LOG_CHROMA_MAX
        }

        private fun total(histogram: DoubleArray): Double = histogram.sum()
    }
}
