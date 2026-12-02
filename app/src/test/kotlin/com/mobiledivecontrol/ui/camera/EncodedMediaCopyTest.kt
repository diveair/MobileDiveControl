package com.mobiledivecontrol.ui.camera

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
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
}
