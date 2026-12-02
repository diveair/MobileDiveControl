package com.mobiledivecontrol.ui.camera

import java.nio.ByteBuffer
import kotlin.math.abs

/** The historical centre-crop horizontal gradient, sampling every fourth row and column. */
internal fun focusSharpness(
    buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int,
    yuv: Boolean, previous: Double,
): Double {
    val left = width / 3
    val top = height / 3
    val columns = ((2L * width / 3 - left - 1) / 4).toInt()
    val rows = ((2L * height / 3 - top + 3) / 4).toInt()
    if (columns <= 0 || rows <= 0 || rowStride <= 0 || pixelStride <= 0) return previous
    val last = (top + 4L * (rows - 1)) * rowStride + (left + 4L * columns) * pixelStride
    if (last + (if (yuv) 0 else 2) >= buffer.limit()) return previous
    val sum = if (yuv) {
        gradientSum(left, top, columns, rows, rowStride, pixelStride) { buffer.get(it).toInt() and 255 }
    } else {
        gradientSum(left, top, columns, rows, rowStride, pixelStride) {
            val r = buffer.get(it).toInt() and 255
            val g = buffer.get(it + 1).toInt() and 255
            val b = buffer.get(it + 2).toInt() and 255
            (77 * r + 150 * g + 29 * b) ushr 8
        }
    }
    return sum.toDouble() / (columns.toLong() * rows)
}

private inline fun gradientSum(
    left: Int, top: Int, columns: Int, rows: Int, rowStride: Int, pixelStride: Int,
    luma: (Int) -> Int,
): Long {
    val step = 4 * pixelStride
    var sum = 0L
    repeat(rows) { row ->
        var offset = (top + 4 * row) * rowStride + left * pixelStride
        var previous = luma(offset)
        repeat(columns) {
            offset += step
            val current = luma(offset)
            sum += abs(current - previous)
            previous = current
        }
    }
    return sum
}
