package com.mobiledivecontrol.ui.camera

import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.hypot
import kotlin.math.pow

/** Repackages the S25 wide sensor's Android DngCreator output without demosaicing the Bayer data. */
internal object S25ExpertRawCrop {
    private const val width = 4080
    private const val height = 3060
    private const val croppedWidth = 4000
    private const val croppedHeight = 3000
    private const val left = (width - croppedWidth) / 2
    private const val top = (height - croppedHeight) / 2
    private const val stride = width * 2
    private const val croppedStride = croppedWidth * 2

    // These are the tags emitted by DngCreator on the measured firmware. Another IFD, an
    // unfamiliar opcode or a spatially indexed black-level/digest tag needs separate handling.
    private val knownTags = setOf(254, 256, 257, 258, 259, 262, 270, 271, 272, 273, 274, 277, 278, 279, 282,
        283, 284, 296, 305, 306, 33421, 33422, 33432, 33434, 33437, 34855, 36867, 37386, 37398,
        50706, 50707, 50708, 50710, 50711, 50713, 50714, 50717, 50718, 50719, 50720, 50721, 50722,
        50723, 50724, 50728, 50730, 50778, 50779, 50829, 50964, 50965, 51009, 51022, 51041)

    /** False means the original file has another layout. Nothing is written until validation succeeds. */
    fun write(source: File, output: OutputStream): Boolean = RandomAccessFile(source, "r").use { input ->
        val length = input.length()
        // This single-IFD layout has contiguous one-row strips through EOF.
        val headerLength = length - stride.toLong() * height
        if (headerLength !in 8L..131072L) return false
        val header = ByteArray(headerLength.toInt())
        input.readFully(header)
        try {
            prepareHeader(header)
        } catch (_: IllegalArgumentException) {
            return false
        } catch (_: IndexOutOfBoundsException) {
            return false
        }
        output.write(header)
        input.seek(headerLength + top.toLong() * stride)
        val rowsPerBlock = 32
        val data = ByteArray(rowsPerBlock * stride)
        var remaining = croppedHeight
        while (remaining > 0) {
            val rows = minOf(rowsPerBlock, remaining)
            input.readFully(data, 0, rows * stride)
            for (r in 0 until rows) {
                System.arraycopy(data, r * stride + left * 2, data, r * croppedStride, croppedStride)
            }
            output.write(data, 0, rows * croppedStride)
            remaining -= rows
        }
        true
    }

    private fun prepareHeader(bytes: ByteArray) {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(b.getShort(0).toInt() == 0x4949 && b.getShort(2).toInt() == 42)
        val ifd = b.getInt(4)
        val count = b.getShort(ifd).toInt()
        require(ifd >= 8 && count in 1..knownTags.size && ifd.toLong() + 6 + 12L * count <= bytes.size)
        require(b.getInt(ifd + 2 + count * 12) == 0)
        val entries = HashMap<Int, Int>(count)
        for (i in 0 until count) {
            val entry = ifd + 2 + i * 12
            val id = b.getShort(entry).toInt() and 0xffff
            require(id in knownTags && entries.put(id, entry) == null)
        }
        fun value(tag: Int, type: Int, expected: Int): Int {
            val e = requireNotNull(entries[tag])
            require(b.getShort(e + 2).toInt() == type && b.getInt(e + 4) == expected)
            val unit = when (type) { 3 -> 2; 4 -> 4; 5 -> 8; else -> 1 }
            val length = unit.toLong() * expected
            val ptr = if (length <= 4) e + 8 else b.getInt(e + 8)
            require(ptr >= 0 && ptr.toLong() + length <= bytes.size)
            return ptr
        }
        fun short(tag: Int) = b.getShort(value(tag, 3, 1)).toInt() and 0xffff
        val w = value(256, 4, 1)
        val h = value(257, 4, 1)
        require(b.getInt(w) == width && b.getInt(h) == height)
        require(short(258) == 16 && short(259) == 1 && short(262) == 32803 && short(277) == 1)
        require(b.getInt(value(278, 4, 1)) == 1)
        for (tag in listOf(33421, 50713)) {
            val repeat = value(tag, 3, 2)
            require(b.getShort(repeat).toInt() == 2 && b.getShort(repeat + 2).toInt() == 2)
        }
        val scale = value(50718, 5, 2)
        for (p in listOf(scale, scale + 8)) require(b.getInt(p) > 0 && b.getInt(p) == b.getInt(p + 4))
        val active = value(50829, 4, 4)
        require(b.getInt(active) == 0 && b.getInt(active + 4) == 0 && b.getInt(active + 8) == height && b.getInt(active + 12) == width)
        val offsets = value(273, 4, height)
        val lengths = value(279, 4, height)
        for (r in 0 until height) {
            require(b.getInt(offsets + r * 4) == bytes.size + r * stride && b.getInt(lengths + r * 4) == stride)
        }
        val big = b.duplicate().order(ByteOrder.BIG_ENDIAN)
        for ((tag, opcode) in listOf(51009 to 9, 51022 to 1)) {
            val entry = entries[tag] ?: continue
            val length = b.getInt(entry + 4)
            require(length in 20..bytes.size)
            val start = value(tag, 7, length)
            val end = start + length
            val ops = big.getInt(start)
            require(ops in 1..4)
            var cursor = start + 4
            repeat(ops) {
                require(cursor + 16 <= end && big.getInt(cursor) == opcode)
                val size = big.getInt(cursor + 12)
                val data = cursor + 16
                require(size > 0 && data.toLong() + size <= end)
                if (opcode == 9) shiftGainMap(big, data, size) else shiftWarp(big, data, size)
                cursor = data + size
            }
            require(cursor == end)
        }
        b.putInt(w, croppedWidth).putInt(h, croppedHeight)
        b.putInt(active + 8, croppedHeight).putInt(active + 12, croppedWidth)
        val origin = value(50719, 4, 2)
        val crop = value(50720, 4, 2)
        require(b.getInt(origin) in 0..left && b.getInt(origin + 4) in 0..top &&
            b.getInt(origin).toLong() + b.getInt(crop) >= left + croppedWidth &&
            b.getInt(origin + 4).toLong() + b.getInt(crop + 4) >= top + croppedHeight)
        b.putInt(origin, 0).putInt(origin + 4, 0).putInt(crop, croppedWidth).putInt(crop + 4, croppedHeight)
        for (tag in listOf(273, 279)) b.putInt(entries.getValue(tag) + 4, croppedHeight)
        for (r in 0 until croppedHeight) {
            b.putInt(offsets + r * 4, bytes.size + r * croppedStride)
            b.putInt(lengths + r * 4, croppedStride)
        }
    }

    private fun shiftGainMap(b: ByteBuffer, p: Int, size: Int) {
        require(size >= 76 && b.getInt(p) in 0..1 && b.getInt(p + 4) in 0..1)
        require(b.getInt(p + 8) == height && b.getInt(p + 12) == width &&
            b.getInt(p + 24) == 2 && b.getInt(p + 28) == 2)
        val rows = b.getInt(p + 32)
        val cols = b.getInt(p + 36)
        require(rows in 1..1024 && cols in 1..1024 && b.getInt(p + 72) == 1 && 76L + 4L * rows * cols == size.toLong())
        b.putInt(p + 8, croppedHeight).putInt(p + 12, croppedWidth)
        // Adobe gain maps index normalized pixel centers. Even offsets preserve all four CFA phases.
        b.putDouble(p + 40, b.getDouble(p + 40) * height / croppedHeight)
        b.putDouble(p + 48, b.getDouble(p + 48) * width / croppedWidth)
        b.putDouble(p + 56, (b.getDouble(p + 56) * height - top) / croppedHeight)
        b.putDouble(p + 64, (b.getDouble(p + 64) * width - left) / croppedWidth)
    }

    private fun shiftWarp(b: ByteBuffer, p: Int, size: Int) {
        require(size == 68 && b.getInt(p) == 1)
        val x = b.getDouble(p + 52) * width
        val y = b.getDouble(p + 60) * height
        require(x in left.toDouble()..(width - left).toDouble() && y in top.toDouble()..(height - top).toDouble())
        val originalRadius = hypot(maxOf(x, width - x), maxOf(y, height - y))
        val scale = hypot(maxOf(x, width - x) - left, maxOf(y, height - y) - top) / originalRadius
        // In pixel space the radial terms multiply r², r⁴ and r⁶. Tangential terms use r.
        for (i in 1..3) b.putDouble(p + 4 + 8 * i, b.getDouble(p + 4 + 8 * i) * scale.pow(2 * i))
        for (i in 4..5) b.putDouble(p + 4 + 8 * i, b.getDouble(p + 4 + 8 * i) * scale)
        b.putDouble(p + 52, (x - left) / croppedWidth).putDouble(p + 60, (y - top) / croppedHeight)
    }
}
