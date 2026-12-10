package com.mobiledivecontrol.ui.camera

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SlowMotionMp4ClockTest {
    private fun ints(vararg values: Int) = ByteBuffer.allocate(values.size * 4).apply { values.forEach { putInt(it) } }.array()
    private fun atom(type: String, vararg payload: ByteArray): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { out ->
            out.writeInt(8 + payload.sumOf { it.size }); out.writeBytes(type); payload.forEach(out::write)
        }
    }.toByteArray()
    private fun header(version1: Boolean, track: Boolean = false): ByteArray {
        val size = if (version1) 40 else 28
        return ByteBuffer.allocate(size).apply {
            putInt(if (version1) 0x01000000 else 0)
            val offset = if (version1) 20 else 12
            putInt(offset, if (track) 1 else 90000)
            if (version1) putLong(if (track) 28 else 24, 9000) else putInt(if (track) 20 else 16, 9000)
        }.array()
    }
    private fun fixture(
        version1: Boolean = false,
        secondTrack: Boolean = false,
        ctts: Boolean = false,
        audioTrack: Boolean = false,
        declaredFrames: Int = 5,
        timing: IntArray = intArrayOf(2, 750, 3, 751),
    ): ByteArray {
        val samples = atom("stts", ints(0, timing.size / 2, *timing))
        val table = atom("stbl", samples, atom("stsz", ints(0, 1, declaredFrames)),
            if (ctts) atom("ctts", ints(0, 1, 5, 1)) else byteArrayOf())
        val media = atom("mdia", atom("mdhd", header(version1)), atom("hdlr", ints(0, 0, 0x76696465)), atom("minf", table))
        val track = atom("trak", atom("tkhd", header(version1, true)), media,
            atom("edts", atom("elst", ints(0, 1, 9000, 2250, 0x10000))))
        val sound = atom("trak", atom("tkhd", header(version1, true)),
            atom("mdia", atom("mdhd", header(version1)), atom("hdlr", ints(0, 0, 0x736f756e)), atom("minf", table)))
        return atom("ftyp", "isom".toByteArray()) + atom("mdat", ByteArray(128) { it.toByte() }) +
            atom("moov", atom("mvhd", header(version1)), track, if (secondTrack) track else byteArrayOf(),
                if (audioTrack) sound else byteArrayOf())
    }
    private fun <T> withFile(bytes: ByteArray, block: (java.io.File) -> T): T {
        val file = Files.createTempFile("slow-timing", ".mp4").toFile()
        try {
            file.writeBytes(bytes)
            return block(file)
        } finally { file.delete() }
    }
    private fun payload(bytes: ByteArray, type: String): Int = bytes.toString(Charsets.ISO_8859_1).indexOf(type) + 4

    @Test fun `retimes variable samples and edit list without changing video payload or atom offsets`() {
        for (longHeaders in listOf(false, true)) {
            val original = fixture(longHeaders)
            val file = Files.createTempFile("slow-clock", ".mp4").toFile()
            try {
                file.writeBytes(original)
                var sourceTiming: SlowMotionMp4Clock.SourceTiming? = null
                assertTrue(SlowMotionMp4Clock.retimeInPlace(file, 30) { sourceTiming = it }.isSuccess)
                assertEquals(90000L, sourceTiming?.timeScale)
                assertEquals(listOf(SlowMotionMp4Clock.TimingRun(0, 2, 750),
                    SlowMotionMp4Clock.TimingRun(2, 3, 751)), sourceTiming?.runs)
                val changed = file.readBytes(); val data = ByteBuffer.wrap(changed)
                assertEquals(original.size, changed.size)
                val movie = payload(original, "moov") - 8
                assertArrayEquals(original.copyOfRange(0, movie), changed.copyOfRange(0, movie))
                val stts = payload(changed, "stts")
                assertEquals(2, data.getInt(stts + 4))
                assertEquals(3000, data.getInt(stts + 12))
                assertEquals(3000, data.getInt(stts + 20))
                val mdhd = payload(changed, "mdhd")
                assertEquals(15000L, if (longHeaders) data.getLong(mdhd + 24) else data.getInt(mdhd + 16).toLong())
                val edit = payload(changed, "elst")
                assertEquals(15000, data.getInt(edit + 8))
                assertEquals(0, data.getInt(edit + 12))
            } finally { file.delete() }
        }
    }

    @Test fun `reads the video clock from the tables without changing the file`() {
        for (longHeaders in listOf(false, true)) {
            val bytes = fixture(longHeaders)
            withFile(bytes) { file ->
                val timing = SlowMotionMp4Clock.readVideoTiming(file).getOrThrow()
                assertEquals(90000L, timing.timeScale)
                assertArrayEquals(longArrayOf(0, 750, 1500, 2251, 3002), timing.presentationTicks)
                assertEquals(5, timing.frames)
                assertFalse(timing.hasAudio)
                assertEquals(0L, timing.firstUs())
                assertEquals(33_355L, timing.lastUs())
                assertEquals(listOf(SlowMotionMp4Clock.TimingRun(0, 2, 750),
                    SlowMotionMp4Clock.TimingRun(2, 3, 751)), timing.runs)
                assertArrayEquals(bytes, file.readBytes())
            }
        }
    }

    @Test fun `timing reader applies composition offsets and reports sound`() {
        withFile(fixture(ctts = true)) { file ->
            assertArrayEquals(longArrayOf(1, 751, 1501, 2252, 3003),
                SlowMotionMp4Clock.readVideoTiming(file).getOrThrow().presentationTicks)
        }
        withFile(fixture(audioTrack = true)) { file ->
            val timing = SlowMotionMp4Clock.readVideoTiming(file).getOrThrow()
            assertTrue(timing.hasAudio)
            assertEquals(5, timing.frames)
            // The in-place clock is for silent single-track takes only.
            assertTrue(SlowMotionMp4Clock.retimeInPlace(file, 30).isFailure)
        }
    }

    @Test fun `timing reader rejects layouts it cannot read exactly`() {
        for (bytes in listOf(fixture(secondTrack = true), fixture(declaredFrames = 6),
            fixture(declaredFrames = 4), fixture().copyOf(42))) {
            withFile(bytes) { file ->
                assertTrue(SlowMotionMp4Clock.readVideoTiming(file).isFailure)
                assertArrayEquals(bytes, file.readBytes())
            }
        }
    }

    @Test fun `unsupported layouts fail before changing any bytes`() {
        for (bytes in listOf(fixture(secondTrack = true), fixture(ctts = true), fixture().copyOf(42))) {
            val file = Files.createTempFile("slow-clock-invalid", ".mp4").toFile()
            try {
                file.writeBytes(bytes)
                assertTrue(SlowMotionMp4Clock.retimeInPlace(file, 30).isFailure)
                assertArrayEquals(bytes, file.readBytes())
            } finally { file.delete() }
        }
    }

    @Test fun `batch timing is restored in place, keeping every other byte and the duration`() {
        // S25 constrained 120 fps: 3 frames 1/240 s apart, then the rest of the 33.7 ms batch.
        val batched = intArrayOf(3, 375, 1, 1908, 3, 375, 1, 1909, 3, 375, 1, 1908, 2, 375)
        val bytes = fixture(audioTrack = true, timing = batched, declaredFrames = 14)
        withFile(bytes) { file ->
            assertTrue(SlowMotionMp4Clock.deinterpolateBatchesInPlace(file, 120).getOrThrow())
            val changed = file.readBytes()
            val data = ByteBuffer.wrap(changed)
            assertEquals(bytes.size, changed.size)
            val stts = payload(changed, "stts")
            assertEquals(7, data.getInt(stts + 4))
            assertArrayEquals(intArrayOf(758, 759, 758, 760, 758, 759, 375), IntArray(7) { data.getInt(stts + 12 + it * 8) })
            assertArrayEquals(intArrayOf(3, 1, 3, 1, 3, 1, 2), IntArray(7) { data.getInt(stts + 8 + it * 8) })
            // Only the deltas moved: every byte outside them, the durations included, is unchanged.
            val deltaOffsets = (0 until 7).map { stts + 12 + it * 8 }.flatMap { it until it + 4 }.toSet()
            for (index in bytes.indices) if (index !in deltaOffsets) assertEquals(bytes[index], changed[index])
        }
    }

    @Test fun `true high-speed timestamps, reordered video and broken tables are left untouched`() {
        withFile(fixture(timing = intArrayOf(14, 375), declaredFrames = 14)) { file ->
            val before = file.readBytes()
            assertFalse(SlowMotionMp4Clock.deinterpolateBatchesInPlace(file, 240).getOrThrow())
            assertArrayEquals(before, file.readBytes())
        }
        val batched = intArrayOf(3, 375, 1, 1908, 3, 375, 1, 1909, 3, 375, 1, 1908, 2, 375)
        for (bytes in listOf(fixture(timing = batched, declaredFrames = 14, ctts = true),
            fixture(timing = batched, declaredFrames = 15), fixture(timing = batched, declaredFrames = 14).copyOf(42))) {
            withFile(bytes) { file ->
                assertTrue(SlowMotionMp4Clock.deinterpolateBatchesInPlace(file, 120).isFailure)
                assertArrayEquals(bytes, file.readBytes())
            }
        }
    }
}
