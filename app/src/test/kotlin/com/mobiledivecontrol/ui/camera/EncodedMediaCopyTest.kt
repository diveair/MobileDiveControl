package com.mobiledivecontrol.ui.camera

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class EncodedMediaCopyTest {
    @TempDir lateinit var directory: File

    @Test fun `stream destinations preserve bytes and counts across buffer boundaries`() {
        val file = File(directory, "capture")
        for (size in listOf(0, 1, DEFAULT_BUFFER_SIZE - 1, DEFAULT_BUFFER_SIZE, DEFAULT_BUFFER_SIZE + 1)) {
            val bytes = ByteArray(size) { (it % 251).toByte() }
            file.writeBytes(bytes)
            val destination = ByteArrayOutputStream()
            assertEquals(size.toLong(), file.copyEncodedMediaTo(destination))
            assertArrayEquals(bytes, destination.toByteArray())
        }
    }

    @Test fun `a failed destination reports the error and leaves the staged capture intact`() {
        val bytes = byteArrayOf(3, 1, 4)
        val file = File(directory, "capture").apply { writeBytes(bytes) }
        val failure = IOException("Destination unavailable")
        val destination = object : OutputStream() {
            override fun write(value: Int) { throw failure }
        }
        assertEquals(failure, assertThrows(IOException::class.java) { file.copyEncodedMediaTo(destination) })
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun `missing, empty, header-only and torn takes provably hold no frames`() {
        val take = File(directory, "take.mp4")
        assertFalse(take.holdsEncodedMedia())
        for (bytes in listOf(
            ByteArray(0),
            box("ftyp", 24),
            box("ftyp", 24) + byteArrayOf(0, 0, 0, 9), // a torn second header
            box("ftyp", 24) + box("free", 4_096), // the reserved index space, nothing after it
            box("ftyp", 24) + box("mdat", 0) + box("moov", 32), // an empty 'mdat'
            box("ftyp", 24) + int32(4) + ascii("free") + ByteArray(32), // a size below its header runs to EOF
        )) {
            take.writeBytes(bytes)
            assertFalse(take.holdsEncodedMedia())
            assertFalse(take.holdsIndexedMedia())
        }
    }

    @Test fun `an interrupted take holds frames but no index`() {
        val take = File(directory, "take.mp4")
        for (bytes in listOf(
            // MPEG4Writer while recording: 32-bit '????' size after the reserved index space.
            box("ftyp", 24) + box("free", 4_096) + ascii("????mdat") + ByteArray(100) { 1 },
            // 64-bit offsets: size 1 and a '????????' largesize.
            box("ftyp", 24) + int32(1) + ascii("mdat????????") + ByteArray(100) { 1 },
            // Size 0 runs to EOF; a negative largesize is clamped to EOF.
            box("ftyp", 24) + int32(0) + ascii("mdat") + ByteArray(100) { 1 },
            box("ftyp", 24) + int32(1) + ascii("mdat") + int64(-1L) + ByteArray(100) { 1 },
        )) {
            take.writeBytes(bytes)
            assertTrue(take.holdsEncodedMedia())
            assertFalse(take.holdsIndexedMedia())
        }
    }

    @Test fun `a finished take holds frames and its index wherever moov was written`() {
        val take = File(directory, "take.mp4")
        for (bytes in listOf(
            box("ftyp", 24) + box("mdat", 100) + box("moov", 32),
            box("ftyp", 24) + box("moov", 32) + box("free", 8) + box("mdat", 100),
            box("ftyp", 24) + int32(1) + ascii("mdat") + int64(116L) + ByteArray(100) { 1 } + box("moov", 32),
        )) {
            take.writeBytes(bytes)
            assertTrue(take.holdsEncodedMedia())
            assertTrue(take.holdsIndexedMedia())
        }
    }

    @Test fun `a moov still being written or cut short is no index`() {
        val take = File(directory, "take.mp4")
        for (bytes in listOf(
            // MPEG4Writer's size-0 placeholder while it writes the index at the end of the file.
            box("ftyp", 24) + box("mdat", 100) + int32(0) + ascii("moov") + ByteArray(40) { 1 },
            // A declared size the file no longer holds.
            box("ftyp", 24) + box("mdat", 100) + int32(8 + 400) + ascii("moov") + ByteArray(40) { 1 },
            // A 64-bit size cut off before its largesize field, and one that runs past EOF.
            box("ftyp", 24) + box("mdat", 100) + int32(1) + ascii("moov") + ByteArray(4) { 1 },
            box("ftyp", 24) + box("mdat", 100) + int32(1) + ascii("moov") + int64(16L + 400L) + ByteArray(32) { 1 },
        )) {
            take.writeBytes(bytes)
            assertTrue(take.holdsEncodedMedia())
            assertFalse(take.holdsIndexedMedia())
        }
        // A complete 64-bit 'moov' still counts.
        take.writeBytes(box("ftyp", 24) + box("mdat", 100) + int32(1) + ascii("moov") + int64(16L + 32L) + ByteArray(32) { 1 })
        assertTrue(take.holdsIndexedMedia())
    }

    @Test fun `unknown content and box floods are kept but never called finished`() {
        val take = File(directory, "take.mp4")
        for (bytes in listOf(
            ByteArray(64) { 7 }, // not an MP4 this app wrote
            // More top-level boxes than the 64-header bound: the walk stops and keeps the take.
            (0 until 70).fold(box("ftyp", 24)) { head, _ -> head + box("free", 0) } + box("mdat", 100),
        )) {
            take.writeBytes(bytes)
            assertTrue(take.holdsEncodedMedia())
            assertFalse(take.holdsIndexedMedia())
        }
    }

    private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)
    private fun int32(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()
    private fun int64(value: Long): ByteArray = ByteBuffer.allocate(8).putLong(value).array()
    private fun box(type: String, payloadBytes: Int) = int32(8 + payloadBytes) + ascii(type) + ByteArray(payloadBytes) { 1 }
}
