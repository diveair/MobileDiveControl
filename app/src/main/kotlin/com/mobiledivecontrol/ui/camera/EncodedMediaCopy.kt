package com.mobiledivecontrol.ui.camera

import android.os.Build
import android.os.FileUtils
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Allow Android to copy between file descriptors without staging encoded media on the app heap. */
internal fun File.copyEncodedMediaTo(output: OutputStream, bufferSize: Int = DEFAULT_BUFFER_SIZE): Long =
    inputStream().use { input ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && output is FileOutputStream) {
            FileUtils.copy(input, output)
        } else {
            input.copyTo(output, bufferSize)
        }
    }

private const val BOX_FTYP = 0x66747970 // 'ftyp'
private const val BOX_MDAT = 0x6D646174 // 'mdat'
private const val BOX_MOOV = 0x6D6F6F76 // 'moov'
private const val MAX_TOP_LEVEL_BOXES = 64

/**
 * False only when this take provably holds no encoded frames: missing, empty, or an MP4 whose
 * top-level boxes contain no non-empty 'mdat'. Unknown or unreadable content counts as media, so
 * an interrupted recording is never deleted on a guess. Reads at most 64 box headers; callers use
 * it only on error paths.
 */
internal fun File.holdsEncodedMedia(): Boolean = walkTopLevelBoxes(requireIndex = false)

/**
 * True only for an MP4 that finished writing: a non-empty 'mdat' plus a complete 'moov' index.
 * A 'moov' still being written (MPEG4Writer's size-0 placeholder) or cut short does not count.
 */
internal fun File.holdsIndexedMedia(): Boolean = walkTopLevelBoxes(requireIndex = true)

private fun File.walkTopLevelBoxes(requireIndex: Boolean): Boolean {
    val length = length()
    if (length <= 0L) return false
    return try {
        RandomAccessFile(this, "r").use { file ->
            val head = ByteBuffer.allocate(16) // big-endian, as MP4 box headers are
            var at = 0L
            var media = false
            var index = false
            for (box in 0 until MAX_TOP_LEVEL_BOXES) {
                val remaining = length - at
                if (remaining < 8L) return@use false
                val read = if (remaining >= 16L) 16 else 8
                file.seek(at)
                file.readFully(head.array(), 0, read)
                val size32 = head.getInt(0).toLong() and 0xFFFF_FFFFL
                val type = head.getInt(4)
                // Not an MP4 this app wrote: keep it, but never call it finished.
                if (box == 0 && type != BOX_FTYP) return@use !requireIndex
                var header = 8L
                var size = when (size32) {
                    0L -> remaining // the box runs to EOF
                    1L -> {
                        header = 16L
                        if (read == 16) head.getLong(8) else remaining
                    }
                    else -> size32
                }
                // Only a box whose declared size fits the file is complete.
                val complete = size32 != 0L && size >= header && size <= remaining
                // MPEG4Writer's in-progress '????' placeholders, negative 64-bit sizes and torn
                // headers all end at EOF. Every pass therefore advances at least 8 bytes and
                // `at` never passes `length`.
                if (size < header || size > remaining) size = remaining
                if (type == BOX_MDAT && size > header) media = true
                if (type == BOX_MOOV && complete) index = true
                if (media && (index || !requireIndex)) return@use true
                at += size
            }
            !requireIndex // more top-level boxes than any recording of ours: keep it
        }
    } catch (_: IOException) {
        !requireIndex
    }
}
