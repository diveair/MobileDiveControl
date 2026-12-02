package com.mobiledivecontrol.ui.camera

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FocusSharpnessTest {
    @Test fun matchesTheOriginalPixelPairsForBothFormatsAndPaddedRows() {
        val random = Random(931)
        for (width in listOf(5, 12, 13, 19, 41, 97, 640)) {
            for (height in listOf(7, 18, 35, 73)) {
                for (stride in listOf(1, 2, 4, 8)) {
                    val yuv = stride <= 2
                    val pitch = width * stride + 11
                    val data = ByteBuffer.wrap(random.nextBytes(pitch * height))
                    fun luma(offset: Int): Int {
                        val r = data.get(offset).toInt() and 255
                        if (yuv) return r
                        val g = data.get(offset + 1).toInt() and 255
                        val b = data.get(offset + 2).toInt() and 255
                        return (77 * r + 150 * g + 29 * b) ushr 8
                    }
                    var sum = 0L
                    var count = 0
                    for (y in height / 3 until height * 2 / 3 step 4) {
                        for (x in width / 3 until width * 2 / 3 - 4 step 4) {
                            sum += abs(luma(y * pitch + x * stride) - luma(y * pitch + (x + 4) * stride))
                            count++
                        }
                    }
                    val expected = if (count == 0) 7.0 else sum.toDouble() / count
                    assertEquals(expected, focusSharpness(data, width, height, pitch, stride, yuv, 7.0))
                }
            }
        }
    }

    @Test fun inaccessiblePlanesReturnThePreviousReading() {
        val data = ByteBuffer.allocate(32)
        assertEquals(5.0, focusSharpness(data, 640, 480, 640, 1, true, 5.0))
        assertEquals(5.0, focusSharpness(data, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, 4, false, 5.0))
    }
}
