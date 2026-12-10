package com.mobiledivecontrol.ui.camera

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Mp4IndexEditorTest {
    private fun ints(vararg values: Int) = ByteBuffer.allocate(values.size * 4).apply { values.forEach { putInt(it) } }.array()
    private fun box(type: String, vararg payload: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().apply { payload.forEach(::write) }.toByteArray()
        return ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(type.toByteArray(Charsets.US_ASCII)).put(body).array()
    }
    private fun movieHeader(scale: Int, duration: Int) = box("mvhd", ints(0, 0, 0, scale, duration), ByteArray(80))
    private fun trackHeader(id: Int, duration: Int) = box("tkhd", ints(0, 0, 0, id, 0, duration), ByteArray(60))
    private fun mediaHeader(scale: Int, duration: Int) = box("mdhd", ints(0, 0, 0, scale, duration, 0))
    private fun handler(type: String) = box("hdlr", ints(0, 0), type.toByteArray(Charsets.US_ASCII), ByteArray(13))
    private fun stts(count: Int, delta: Int) = box("stts", ints(0, 1, count, delta))
    private fun track(id: Int, kind: String, scale: Int, deltas: Int, delta: Int, sizes: IntArray, offset: Int, vararg extra: ByteArray) =
        box("trak", trackHeader(id, 0), box("mdia", mediaHeader(scale, deltas * delta), handler(kind), box("minf", box("stbl",
            box("stsd", ints(0, 0)), stts(deltas, delta), *extra,
            box("stsz", ints(0, 0, sizes.size, *sizes)), box("stsc", ints(0, 1, 1, sizes.size, 1)), box("stco", ints(0, 1, offset))))))

    /** ftyp + mdat(payload) + moov(tracks); [tracks] receives the payload's file offset. */
    private fun movie(payload: ByteArray, tracks: (Int) -> List<ByteArray>): ByteArray {
        val ftyp = box("ftyp", "isom".toByteArray(), ints(0))
        val start = ftyp.size + 8
        return ftyp + box("mdat", payload) + box("moov", movieHeader(1000, 0), *tracks(start).toTypedArray())
    }

    private class Parsed(val type: String, val at: Int, val body: ByteArray)
    private fun children(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): List<Parsed> {
        val list = ArrayList<Parsed>()
        var at = from
        while (at + 8 <= to) {
            val size = ByteBuffer.wrap(bytes, at, 4).int
            list += Parsed(String(bytes, at + 4, 4, Charsets.US_ASCII), at, bytes.copyOfRange(at + 8, at + size))
            at += size
        }
        return list
    }
    private fun Parsed.child(type: String) = children(body).single { it.type == type }
    private fun Parsed.childOrNull(type: String) = children(body).singleOrNull { it.type == type }
    private fun Parsed.u32(at: Int) = ByteBuffer.wrap(body).getInt(at).toLong() and 0xffff_ffffL
    private fun Parsed.track(kind: String) = children(body).filter { it.type == "trak" }
        .single { String(it.child("mdia").child("hdlr").body, 8, 4, Charsets.US_ASCII) == kind }
    private fun stbl(track: Parsed) = track.child("mdia").child("minf").child("stbl")

    private fun withFile(bytes: ByteArray, block: (File) -> Unit) {
        val file = Files.createTempFile("index-editor", ".mp4").toFile()
        try { file.writeBytes(bytes); block(file) } finally { file.delete() }
    }

    @Test
    fun `a slower clock rewrites only the index and frees the old one last`() {
        val payload = ByteArray(30) { it.toByte() }
        val original = movie(payload) { start -> listOf(track(1, "vide", 30000, 3, 1000, intArrayOf(10, 10, 10), start)) }
        withFile(original) { file ->
            Mp4IndexEditor.retime(file, Mp4IndexEditor.Clock.Scale(2.0)).getOrThrow()
            val bytes = file.readBytes()
            assertArrayEquals(original.copyOfRange(0, original.size - children(original).last().body.size - 8),
                bytes.copyOfRange(0, original.size - children(original).last().body.size - 8))
            val top = children(bytes)
            assertEquals(listOf("ftyp", "mdat", "free", "moov"), top.map { it.type })
            val moov = top.last()
            val video = moov.track("vide")
            assertEquals(30000L, video.child("mdia").child("mdhd").u32(12))
            assertEquals(6000L, video.child("mdia").child("mdhd").u32(16))
            assertEquals(listOf(1L, 3L, 2000L), listOf(1, 2, 3).map { stbl(video).child("stts").u32(it * 4) })
            assertEquals(200L, video.child("tkhd").u32(20))
            assertEquals(200L, moov.child("mvhd").u32(16))
        }
    }

    @Test
    fun `an exact fractional clock keeps presentation order and starts on the first picture`() {
        val reorder = box("ctts", ints(0, 3, 1, 1000, 1, 2000, 1, 0))
        val original = movie(ByteArray(30)) { start ->
            listOf(track(1, "vide", 30000, 3, 1000, intArrayOf(10, 10, 10), start, reorder))
        }
        withFile(original) { file ->
            Mp4IndexEditor.retime(file, Mp4IndexEditor.Clock.Exact(FrameClock(30000, 1001), intArrayOf(0, 2, 1))).getOrThrow()
            val video = children(file.readBytes()).last().track("vide")
            assertEquals(90000L, video.child("mdia").child("mdhd").u32(12))
            assertEquals(9009L, video.child("mdia").child("mdhd").u32(16))
            assertEquals(listOf(1L, 3L, 3003L), listOf(1, 2, 3).map { stbl(video).child("stts").u32(it * 4) })
            val ctts = stbl(video).child("ctts")
            assertEquals(listOf(3L, 1L, 3003L, 1L, 6006L, 1L, 0L), (1..7).map { ctts.u32(it * 4) })
            val elst = video.child("edts").child("elst")
            assertEquals(listOf(1L, 100L, 3003L), listOf(1, 2, 3).map { elst.u32(it * 4) })
            assertEquals(100L, video.child("tkhd").u32(20))
        }
    }

    @Test
    fun `a faster clock gets finer ticks instead of merging samples`() {
        val original = movie(ByteArray(30)) { start -> listOf(track(1, "vide", 30, 3, 1, intArrayOf(10, 10, 10), start)) }
        withFile(original) { file ->
            Mp4IndexEditor.retime(file, Mp4IndexEditor.Clock.Scale(0.4)).getOrThrow()
            val video = children(file.readBytes()).last().track("vide")
            assertEquals(90L, video.child("mdia").child("mdhd").u32(12))
            // 1.2 ticks per frame: rounded to 1, 1, 2, never two frames on one tick.
            assertEquals(listOf(2L, 2L, 1L, 1L, 2L), (1..5).map { stbl(video).child("stts").u32(it * 4) })
            assertNull(stbl(video).childOrNull("ctts"))
        }
    }

    @Test
    fun `a track the clock would leave behind fails before anything is written`() {
        val original = movie(ByteArray(40)) { start -> listOf(
            track(1, "vide", 30000, 3, 1000, intArrayOf(10, 10, 10), start),
            track(2, "soun", 48000, 1, 1024, intArrayOf(10), start + 30),
        ) }
        withFile(original) { file ->
            assertTrue(Mp4IndexEditor.retime(file, Mp4IndexEditor.Clock.Scale(2.0)).isFailure)
            assertArrayEquals(original, file.readBytes())
        }
    }

    @Test
    fun `replacement audio is appended and its chunks point at its own bytes`() {
        val original = movie(ByteArray(40)) { start -> listOf(
            track(1, "vide", 30000, 3, 1000, intArrayOf(10, 10, 10), start),
            track(2, "soun", 48000, 1, 1024, intArrayOf(10), start + 30),
        ) }
        val sound = "AUDIOsound".toByteArray()
        val m4a = movie(sound) { start -> listOf(track(1, "soun", 48000, 2, 1024, intArrayOf(5, 5), start)) }
        val audio = Files.createTempFile("index-editor", ".m4a").toFile().apply { writeBytes(m4a) }
        try {
            withFile(original) { file ->
                Mp4IndexEditor.retime(file, Mp4IndexEditor.Clock.Scale(2.0), audio).getOrThrow()
                val bytes = file.readBytes()
                val top = children(bytes)
                assertEquals(listOf("ftyp", "mdat", "free", "mdat", "moov"), top.map { it.type })
                val replaced = top.last().track("soun")
                assertEquals(2L, replaced.child("tkhd").u32(12))
                val offset = stbl(replaced).child("stco").u32(8).toInt()
                assertEquals(original.size + 8, offset)
                assertArrayEquals(sound, bytes.copyOfRange(offset, offset + sound.size))
                assertEquals(43L, replaced.child("tkhd").u32(20))
            }
        } finally {
            audio.delete()
        }
    }
}
