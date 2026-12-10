package com.mobiledivecontrol.ui.camera

import android.graphics.ImageFormat
import androidx.camera.core.ImageProxy

/** Sparse preview/white-balance sampling; full-resolution YUV conversion uses ImageProxy.toBitmap. */
internal class AnalysisPixelReader(image: ImageProxy) {
    companion object {
        /**
         * Written by [sampleRow] where a pixel lies outside its planes. Every YUV pixel carries
         * alpha 0xFF, so 0 is unambiguous there; an RGBA buffer can hold a genuine transparent
         * black 0, which is why [sampleRow] also reports completeness separately.
         */
        const val MISSING = 0

        // Packed result of [pixel]: a non-negative ARGB value in the low 32 bits, or -1.
        private const val NO_PIXEL = -1L
    }

    private class Plane(layout: ImageProxy.PlaneProxy) {
        val buffer = layout.buffer.duplicate()
        val rowStride = layout.rowStride
        val pixelStride = layout.pixelStride
        val limit = buffer.limit()

        /** [rowBase] is y * rowStride, computed once per row by the caller. */
        fun component(rowBase: Int, x: Int): Int {
            val offset = rowBase + x * pixelStride
            return if (offset in 0 until limit) buffer.get(offset).toInt() and 255 else -1
        }
    }

    private val layouts = image.planes
    private val first = layouts.getOrNull(0)?.let(::Plane)
    private val u = layouts.getOrNull(1)?.let(::Plane)
    private val v = layouts.getOrNull(2)?.let(::Plane)
    private val yuv = image.format == ImageFormat.YUV_420_888

    fun argb(x: Int, y: Int): Int? {
        val packed = pixel(x, firstRowBase(y), chromaRowBase(u, y), chromaRowBase(v, y))
        return if (packed == NO_PIXEL) null else packed.toInt()
    }

    /**
     * Samples row [y] at columns xs[0 until count] into out[outOffset until outOffset + count]
     * without boxing; each value equals [argb] at that position, or [MISSING] where [argb] is
     * null. Plane row bases are computed once for the row. Returns false if any pixel was missing.
     */
    fun sampleRow(y: Int, xs: IntArray, count: Int, out: IntArray, outOffset: Int = 0): Boolean {
        val firstRow = firstRowBase(y)
        val uRow = chromaRowBase(u, y)
        val vRow = chromaRowBase(v, y)
        var complete = true
        for (index in 0 until count) {
            val packed = pixel(xs[index], firstRow, uRow, vRow)
            if (packed == NO_PIXEL) {
                complete = false
                out[outOffset + index] = MISSING
            } else {
                out[outOffset + index] = packed.toInt()
            }
        }
        return complete
    }

    // Same Int arithmetic as the former y * rowStride + x * pixelStride, so any wrap is identical.
    private fun firstRowBase(y: Int): Int = y * (first?.rowStride ?: 0)

    private fun chromaRowBase(plane: Plane?, y: Int): Int = (y / 2) * (plane?.rowStride ?: 0)

    private fun pixel(x: Int, firstRow: Int, uRow: Int, vRow: Int): Long {
        val layout = first ?: return NO_PIXEL
        if (yuv) {
            val luma = layout.component(firstRow, x)
            val cb = u?.component(uRow, x / 2) ?: return NO_PIXEL
            val cr = v?.component(vRow, x / 2) ?: return NO_PIXEL
            return if (luma < 0 || cb < 0 || cr < 0) NO_PIXEL else yuvToArgb(luma, cb, cr).toLong() and 0xffffffffL
        }
        val buffer = layout.buffer
        val offset = firstRow + x * layout.pixelStride
        if (layout.pixelStride < 4 || offset < 0 || offset + 3 >= layout.limit) return NO_PIXEL
        val argb = ((buffer.get(offset + 3).toInt() and 255) shl 24) or
            ((buffer.get(offset).toInt() and 255) shl 16) or
            ((buffer.get(offset + 1).toInt() and 255) shl 8) or (buffer.get(offset + 2).toInt() and 255)
        return argb.toLong() and 0xffffffffL
    }
}

internal fun yuvToArgb(y: Int, u: Int, v: Int): Int {
    val luma = 298 * (y - 16).coerceAtLeast(0)
    val cb = u - 128
    val cr = v - 128
    val red = ((luma + 409 * cr + 128) shr 8).coerceIn(0, 255)
    val green = ((luma - 100 * cb - 208 * cr + 128) shr 8).coerceIn(0, 255)
    val blue = ((luma + 516 * cb + 128) shr 8).coerceIn(0, 255)
    return -0x1000000 or (red shl 16) or (green shl 8) or blue
}
