package com.mobiledivecontrol.ui.camera

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class S25ExpertRawCropTest {
    @TempDir lateinit var directory: File

    // Synthetic Camera2 single-row strips. Each row and column has an identifiable value.
    private fun input(vararg opcodes: Pair<Int, ByteArray>): File {
        val rows = 3060
        val columns = 4080
        val tags = 17 + opcodes.size
        val header = ByteBuffer.allocate(8 + 2 + tags * 12 + 4 + 2 * rows * 4 + 48 + opcodes.sumOf { it.second.size })
            .order(ByteOrder.LITTLE_ENDIAN)
        val raster = header.capacity()
        header.putShort(0x4949).putShort(42).putInt(8).putShort(tags.toShort())
        var extra = 14 + tags * 12
        fun entry(tag: Int, type: Int, count: Int, inline: Int) {
            header.putShort(tag.toShort()).putShort(type.toShort()).putInt(count).putInt(inline)
        }
        fun longs(tag: Int, type: Int, count: Int, values: IntArray) {
            entry(tag, type, count, extra)
            for (v in values) {
                header.putInt(extra, v)
                extra += 4
            }
        }
        entry(256, 4, 1, columns)
        entry(257, 4, 1, rows)
        entry(258, 3, 1, 16)
        entry(259, 3, 1, 1)
        entry(262, 3, 1, 32803)
        longs(273, 4, rows, IntArray(rows) { raster + it * columns * 2 })
        entry(277, 3, 1, 1)
        entry(278, 4, 1, 1)
        longs(279, 4, rows, IntArray(rows) { columns * 2 })
        entry(33421, 3, 2, 0x00020002)
        entry(33422, 1, 4, 0x02010100)
        entry(50713, 3, 2, 0x00020002)
        longs(50718, 5, 2, intArrayOf(1, 1, 1, 1))
        longs(50719, 4, 2, intArrayOf(8, 8))
        longs(50720, 4, 2, intArrayOf(4064, 3044))
        longs(50829, 4, 4, intArrayOf(0, 0, rows, columns))
        entry(50717, 4, 1, 1023)
        for ((tag, opcode) in opcodes) {
            entry(tag, 7, opcode.size, extra)
            opcode.copyInto(header.array(), extra)
            extra += opcode.size
        }
        val file = File(directory, "sensor.dng")
        file.outputStream().buffered().use { stream ->
            stream.write(header.array())
            val row = ByteBuffer.allocate(columns * 2).order(ByteOrder.LITTLE_ENDIAN)
            repeat(rows) { y ->
                for (x in 0 until columns) row.putShort(x * 2, (x + y * 7).toShort())
                stream.write(row.array())
            }
        }
        return file
    }

    @Test fun `shading and distortion retain their geometry after the center crop`() {
        fun opcode(id: Int, size: Int, fill: ByteBuffer.() -> Unit): ByteArray =
            ByteBuffer.allocate(20 + size).order(ByteOrder.BIG_ENDIAN).apply {
                putInt(1).putInt(id).putInt(0x01030000).putInt(0).putInt(size)
                fill()
            }.array()
        val gain = opcode(9, 80) {
            for (v in intArrayOf(1, 0, 3060, 4080, 0, 1, 2, 2, 1, 1)) putInt(v)
            for (v in doubleArrayOf(0.4, 0.5, 0.2, 0.3)) putDouble(v)
            putInt(1).putFloat(1.125f)
        }
        val warp = opcode(1, 68) {
            putInt(1)
            for (v in doubleArrayOf(1.0, 0.1, 0.2, 0.3, 0.4, 0.5, 0.5, 0.5)) putDouble(v)
        }
        val source = input(51009 to gain, 51022 to warp)
        val dest = File(directory, "calibrated.dng")
        dest.outputStream().use { assertTrue(S25ExpertRawCrop.write(source, it)) }
        val headerSize = (source.length() - 4080L * 3060 * 2).toInt()
        val header = dest.inputStream().use { it.readNBytes(headerSize) }
        val little = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        fun payload(tag: Int): ByteBuffer {
            val entry = (0 until little.getShort(8).toInt()).map { 10 + 12 * it }
                .single { little.getShort(it).toInt() and 0xffff == tag }
            val start = little.getInt(entry + 8) + 20
            return ByteBuffer.wrap(header, start, header.size - start).slice().order(ByteOrder.BIG_ENDIAN)
        }
        val g = payload(51009)
        assertEquals(1, g.getInt(0))
        assertEquals(3000, g.getInt(8))
        assertEquals(4000, g.getInt(12))
        assertEquals(0.408, g.getDouble(40), 1e-14)
        assertEquals(0.510, g.getDouble(48), 1e-14)
        assertEquals(0.194, g.getDouble(56), 1e-14)
        assertEquals(0.296, g.getDouble(64), 1e-14)
        assertEquals(1.125f, g.getFloat(76))
        val w = payload(51022)
        val scale = 50.0 / 51
        for (k in 1..3) assertEquals(0.1 * k * scale.pow(2 * k), w.getDouble(4 + k * 8), 1e-14)
        assertEquals(0.4 * scale, w.getDouble(36), 1e-14)
        assertEquals(0.5 * scale, w.getDouble(44), 1e-14)
        assertEquals(0.5, w.getDouble(52))
        assertEquals(0.5, w.getDouble(60))
    }

    @Test fun `crop stores only the centered Bayer samples`() {
        val file = input()
        val crop = File(directory, "crop.dng")
        crop.outputStream().use { assertTrue(S25ExpertRawCrop.write(file, it)) }
        val headerSize = (file.length() - 4080L * 3060 * 2).toInt()
        assertEquals(headerSize + 4000L * 3000 * 2, crop.length())
        RandomAccessFile(crop, "r").use { reader ->
            for (y in listOf(0, 31, 32, 2999)) {
                for (x in listOf(0, 1, 3999)) {
                    reader.seek(headerSize + 2L * (y * 4000 + x))
                    assertEquals(x + 40 + (y + 30) * 7, reader.read() or (reader.read() shl 8))
                }
            }
        }
    }

    @Test fun `an unknown tag preserves the original and writes no partial header`() {
        val file = input()
        RandomAccessFile(file, "rw").use { it.seek(10); it.write(byteArrayOf(0xff.toByte(), 0xff.toByte())) }
        val output = ByteArrayOutputStream()
        assertFalse(S25ExpertRawCrop.write(file, output))
        assertEquals(0, output.size())
    }
}
