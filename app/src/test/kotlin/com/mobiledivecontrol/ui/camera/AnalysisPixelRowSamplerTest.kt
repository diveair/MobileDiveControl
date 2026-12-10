package com.mobiledivecontrol.ui.camera

import android.graphics.ImageFormat
import android.graphics.PixelFormat
import androidx.camera.core.ImageProxy
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The boxing-free row sampler must reproduce the former per-pixel reader exactly. */
class AnalysisPixelRowSamplerTest {
    private fun plane(bytes: ByteArray, rowStride: Int, pixelStride: Int) =
        object : ImageProxy.PlaneProxy {
            override val buffer: ByteBuffer get() = ByteBuffer.wrap(bytes)
            override val rowStride = rowStride
            override val pixelStride = pixelStride
        }

    private fun image(format: Int, vararg planes: ImageProxy.PlaneProxy): ImageProxy =
        Proxy.newProxyInstance(ImageProxy::class.java.classLoader, arrayOf(ImageProxy::class.java)) { _, method, _ ->
            when (method.name) {
                "getFormat" -> format
                "getPlanes" -> planes
                else -> error("Unexpected image access: ${method.name}")
            }
        } as ImageProxy

    /** Verbatim copy of the pre-change AnalysisPixelReader.argb, kept as the parity oracle. */
    private class LegacyReader(image: ImageProxy) {
        private class Plane(layout: ImageProxy.PlaneProxy) {
            val buffer = layout.buffer.duplicate()
            val rowStride = layout.rowStride
            val pixelStride = layout.pixelStride
            val limit = buffer.limit()

            fun component(x: Int, y: Int): Int {
                val offset = y * rowStride + x * pixelStride
                return if (offset in 0 until limit) buffer.get(offset).toInt() and 255 else -1
            }
        }

        private val layouts = image.planes
        private val first = layouts.getOrNull(0)?.let(::Plane)
        private val u = layouts.getOrNull(1)?.let(::Plane)
        private val v = layouts.getOrNull(2)?.let(::Plane)
        private val yuv = image.format == ImageFormat.YUV_420_888

        fun argb(x: Int, y: Int): Int? {
            val layout = first ?: return null
            if (yuv) {
                val luma = layout.component(x, y)
                val cb = u?.component(x / 2, y / 2) ?: return null
                val cr = v?.component(x / 2, y / 2) ?: return null
                return if (luma < 0 || cb < 0 || cr < 0) null else yuvToArgb(luma, cb, cr)
            }
            val buffer = layout.buffer
            val offset = y * layout.rowStride + x * layout.pixelStride
            if (layout.pixelStride < 4 || offset < 0 || offset + 3 >= buffer.limit()) return null
            return ((buffer.get(offset + 3).toInt() and 255) shl 24) or
                ((buffer.get(offset).toInt() and 255) shl 16) or
                ((buffer.get(offset + 1).toInt() and 255) shl 8) or (buffer.get(offset + 2).toInt() and 255)
        }
    }

    private fun assertParity(image: ImageProxy, width: Int, height: Int) {
        val legacy = LegacyReader(image)
        val reader = AnalysisPixelReader(image)
        // Probe one column and one row past each edge so truncated rows and padding are covered.
        val xs = IntArray(width + 2) { it - 1 }
        val out = IntArray(xs.size + 3) { 0x7eadbeef }
        for (y in -1..height) {
            val complete = reader.sampleRow(y, xs, xs.size, out, 3)
            var expectedComplete = true
            for (index in xs.indices) {
                val expected = legacy.argb(xs[index], y)
                if (expected == null) expectedComplete = false
                assertEquals(expected ?: AnalysisPixelReader.MISSING, out[3 + index], "x=${xs[index]} y=$y")
                assertEquals(expected, reader.argb(xs[index], y), "argb x=${xs[index]} y=$y")
            }
            assertEquals(expectedComplete, complete, "row $y")
            for (index in 0 until 3) assertEquals(0x7eadbeef, out[index], "offset prefix must be untouched")
        }
    }

    @Test
    fun `YUV row sampler matches the per-pixel reader on padded interleaved and truncated planes`() {
        val width = 37
        val height = 23
        val lumaStride = 40
        // Final luma row is truncated to 30 bytes; chroma is NV21-style interleaved (pixelStride 2).
        val luma = ByteArray(lumaStride * (height - 1) + 30) { (it * 53 + it / 11).toByte() }
        val chromaStride = 40
        val chromaRows = (height + 1) / 2
        val interleaved = ByteArray(chromaStride * chromaRows) { (it * 29 + 7).toByte() }
        val u = interleaved.copyOfRange(0, interleaved.size - 1)
        val v = interleaved.copyOfRange(1, interleaved.size - 3)
        assertParity(
            image(ImageFormat.YUV_420_888, plane(luma, lumaStride, 1), plane(u, chromaStride, 2), plane(v, chromaStride, 2)),
            width,
            height,
        )
        // A planar (I420-style) layout with distinct chroma strides.
        val planarU = ByteArray(21 * chromaRows) { (it * 17).toByte() }
        val planarV = ByteArray(19 * chromaRows - 2) { (it * 13 + 3).toByte() }
        assertParity(
            image(ImageFormat.YUV_420_888, plane(luma, lumaStride, 1), plane(planarU, 21, 1), plane(planarV, 19, 1)),
            width,
            height,
        )
        // Missing chroma planes leave every pixel unavailable.
        assertParity(image(ImageFormat.YUV_420_888, plane(luma, lumaStride, 1)), width, height)
    }

    @Test
    fun `RGBA row sampler matches the per-pixel reader and reports transparent black as present`() {
        val width = 29
        val height = 17
        val rowStride = width * 4 + 12
        val bytes = ByteArray(rowStride * (height - 1) + width * 4 - 6) { (it * 31 + it / 7).toByte() }
        // A genuine transparent-black pixel (the Samsung RGBA padding case) is not "missing".
        val zeroOffset = 2 * rowStride + 5 * 4
        for (channel in 0..3) bytes[zeroOffset + channel] = 0
        assertParity(image(PixelFormat.RGBA_8888, plane(bytes, rowStride, 4)), width, height)

        val reader = AnalysisPixelReader(image(PixelFormat.RGBA_8888, plane(bytes, rowStride, 4)))
        val out = IntArray(1) { -1 }
        assertTrue(reader.sampleRow(2, intArrayOf(5), 1, out))
        assertEquals(0, out[0])
        // The final row is truncated, so its last pixel is missing.
        assertFalse(reader.sampleRow(height - 1, intArrayOf(width - 1), 1, out))
        assertEquals(AnalysisPixelReader.MISSING, out[0])
        // A pixel stride below 4 is not an RGBA layout.
        assertParity(image(PixelFormat.RGBA_8888, plane(bytes, rowStride, 3)), width, height)
    }
}
