package com.mobiledivecontrol.ui.camera

import java.io.File
import java.nio.ByteBuffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class RecordingRecoveryTest {
    @TempDir lateinit var directory: File

    @Test fun `an unreadable workspace is retained and an empty one has nothing to publish`() {
        assertNull(recoverableTakes(File(directory, "missing")))
        assertEquals(emptyList<File>(), recoverableTakes(directory))
    }

    @Test fun `takes are published in recording order and other files are ignored`() {
        val second = take("segment-0002.mp4", indexed = true)
        val tenth = take("segment-0010.mp4", indexed = true)
        val first = take("segment-0001.mp4", indexed = true)
        val ninth = take("segment-9.mp4", indexed = true) // numeric, not text, order
        take("review.mp4", indexed = true)
        take("segment-0003.mp4.tmp", indexed = true)
        take("segment-1234567890.mp4", indexed = true) // more than 9 digits: not a take of ours
        assertEquals(listOf(first, second, ninth, tenth), recoverableTakes(directory))
    }

    @Test fun `a finished playback-speed copy replaces its original`() {
        take("segment-0001.mp4", indexed = true)
        val retimed = take("segment-0001-retimed.mp4", indexed = true)
        assertEquals(listOf(retimed), recoverableTakes(directory))
    }

    @Test fun `a playback-speed copy cut short never replaces a complete original`() {
        val original = take("segment-0001.mp4", indexed = true)
        take("segment-0001-retimed.mp4", indexed = false)
        assertEquals(listOf(original), recoverableTakes(directory))
    }

    @Test fun `an unfinished copy is published when it is the only footage of its take`() {
        File(directory, "segment-0001.mp4").writeBytes(box("ftyp", 24))
        val retimed = take("segment-0001-retimed.mp4", indexed = false)
        assertEquals(listOf(retimed), recoverableTakes(directory))
    }

    @Test fun `a playback-speed copy torn while writing its index never replaces a complete original`() {
        val original = take("segment-0001.mp4", indexed = true)
        val tornIndex = ByteBuffer.allocate(48).putInt(0).put("moov".toByteArray(Charsets.US_ASCII)).array()
        File(directory, "segment-0001-retimed.mp4").writeBytes(box("ftyp", 24) + box("mdat", 64) + tornIndex)
        assertEquals(listOf(original), recoverableTakes(directory))
    }

    @Test fun `a deleted session is recognised by its prefix or by the marker a parked delete writes`() {
        val kept = File(directory, "session-1700000000000-42").apply { mkdirs() }
        val renamed = File(directory, "${DISCARDED_SESSION_PREFIX}session-1700000000000-43").apply { mkdirs() }
        val marked = File(directory, "session-1700000000000-44").apply { mkdirs() }
        assertFalse(isDiscardedSession(marked))
        File(marked, DISCARD_MARKER_FILE).createNewFile()
        File(marked, "segment-0001.mp4").writeBytes(box("ftyp", 24) + box("mdat", 64) + box("moov", 32))
        assertFalse(isDiscardedSession(kept))
        assertTrue(isDiscardedSession(renamed))
        assertTrue(isDiscardedSession(marked))
        // The marker is never mistaken for a take.
        assertEquals(listOf(File(marked, "segment-0001.mp4")), recoverableTakes(marked))
    }

    @Test fun `a recovery copy always leaves the free space reserve`() {
        val reserve = RECOVERY_FREE_SPACE_RESERVE_BYTES
        assertEquals(2L * 1024L * 1024L * 1024L, reserve)
        assertTrue(recoveryHasRoom(reserve + 10L, 10L))
        assertFalse(recoveryHasRoom(reserve + 9L, 10L))
        assertFalse(recoveryHasRoom(0L, 0L))
        // No overflow at the extremes, and an impossible negative size never passes.
        assertTrue(recoveryHasRoom(Long.MAX_VALUE, Long.MAX_VALUE - reserve))
        assertFalse(recoveryHasRoom(Long.MAX_VALUE, Long.MAX_VALUE - reserve + 1L))
        assertFalse(recoveryHasRoom(Long.MAX_VALUE, -1L))
    }

    @Test fun `takes that provably hold no frames are skipped and interrupted takes are kept`() {
        File(directory, "segment-0001.mp4").writeBytes(ByteArray(0))
        File(directory, "segment-0002.mp4").writeBytes(box("ftyp", 24))
        val interrupted = take("segment-0003.mp4", indexed = false)
        assertEquals(listOf(interrupted), recoverableTakes(directory))
    }

    private fun take(name: String, indexed: Boolean): File = File(directory, name).apply {
        writeBytes(box("ftyp", 24) + box("mdat", 64) + if (indexed) box("moov", 32) else ByteArray(0))
    }

    private fun box(type: String, payloadBytes: Int): ByteArray =
        ByteBuffer.allocate(8 + payloadBytes).putInt(8 + payloadBytes).put(type.toByteArray(Charsets.US_ASCII)).array()
}
