package com.mobiledivecontrol.ui.camera

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Change only a private, finalized MP4's timing tables; encoded pictures and color stay intact. */
internal object SlowMotionMp4Clock {
    private const val MAX_METADATA_BYTES = 32 * 1024 * 1024
    /** Far beyond any single take (4.6 h at 240 fps); bounds the timing arrays to 32 MB. */
    private const val MAX_TIMED_SAMPLES = 4_000_000L
    private const val VIDEO_HANDLER = 0x76696465 // 'vide'
    private const val SOUND_HANDLER = 0x736f756e // 'soun'
    data class TimingRun(val firstFrame: Long, val count: Long, val durationTicks: Long)
    data class SourceTiming(val timeScale: Long, val runs: List<TimingRun>)

    /** The only video track's clock, read from the sample tables; no picture payload is read. */
    class VideoTiming(
        val timeScale: Long,
        /** Presentation time of every sample, listed in decode order, in [timeScale] ticks. */
        val presentationTicks: LongArray,
        val hasAudio: Boolean,
        /** Decode-order sample intervals as stored. */
        val runs: List<TimingRun>,
    ) {
        val frames: Int get() = presentationTicks.size
        fun firstUs(): Long = ticksToUs(presentationTicks.minOrNull() ?: 0L)
        fun lastUs(): Long = ticksToUs(presentationTicks.maxOrNull() ?: 0L)
        private fun ticksToUs(ticks: Long): Long = Math.multiplyExact(ticks, 1_000_000L) / timeScale
    }

    private data class Atom(val start: Int, val end: Int, val payload: Int, val type: String)
    private fun ByteBuffer.u32(at: Int) = getInt(at).toLong() and 0xffff_ffffL
    private fun ByteBuffer.putU32(at: Int, value: Long) {
        require(value in 0..0xffff_ffffL) { "MP4 duration exceeds its field" }
        putInt(at, value.toInt())
    }

    private fun atoms(data: ByteBuffer, start: Int, end: Int): List<Atom> {
        val result = mutableListOf<Atom>()
        var at = start
        while (at < end) {
            require(end - at >= 8) { "Truncated MP4 atom" }
            val rawSize = data.u32(at)
            val header = if (rawSize == 1L) 16 else 8
            require(end - at >= header)
            val size = when (rawSize) { 0L -> (end - at).toLong(); 1L -> data.getLong(at + 8); else -> rawSize }
            require(size >= header && size <= end - at) { "Invalid MP4 atom size" }
            val type = String(ByteArray(4) { data.get(at + 4 + it) }, Charsets.US_ASCII)
            result += Atom(at, at + size.toInt(), at + header, type)
            at += size.toInt()
        }
        return result
    }

    fun retimeInPlace(
        file: File,
        playbackFps: Int,
        onSourceTiming: ((SourceTiming) -> Unit)? = null,
    ): Result<File> = runCatching {
        require(playbackFps > 0)
        RandomAccessFile(file, "rw").use { stream ->
            val (movieOffset, movieSize) = locateMovie(stream)
            val original = ByteArray(movieSize)
            stream.seek(movieOffset)
            stream.readFully(original)
            val updated = original.copyOf()
            val data = ByteBuffer.wrap(updated).order(ByteOrder.BIG_ENDIAN)
            fun children(atom: Atom) = atoms(data, atom.payload, atom.end)
            fun child(atom: Atom, type: String) = children(atom).single { it.type == type }
            fun version(atom: Atom): Int = (data.get(atom.payload).toInt() and 0xff).also { require(it in 0..1) }
            fun putDuration(atom: Atom, offset0: Int, offset1: Int, value: Long) {
                require(value >= 0)
                val long = version(atom) == 1
                val offset = atom.payload + if (long) offset1 else offset0
                require(offset + (if (long) 8 else 4) <= atom.end)
                if (long) data.putLong(offset, value) else data.putU32(offset, value)
            }
            val movie = atoms(data, 0, movieSize).single()
            require(children(movie).none { it.type == "mvex" })
            val track = child(movie, "trak") // Only our single-video, no-audio slow-motion files.
            val media = child(track, "mdia")
            val handler = child(media, "hdlr")
            require(handler.payload + 12 <= handler.end)
            require(data.getInt(handler.payload + 8) == 0x76696465) { "Track is not video" }
            val table = child(child(media, "minf"), "stbl")
            val timing = child(table, "stts")
            require(timing.payload + 8 <= timing.end)
            require(version(timing) == 0)
            val entries = data.u32(timing.payload + 4)
            require(entries > 0 && entries <= (timing.end - timing.payload - 8) / 8)
            val sizes = child(table, "stsz")
            require(sizes.payload + 12 <= sizes.end)
            val frameCount = data.u32(sizes.payload + 8)
            var timedFrames = 0L
            val sourceRuns = if (onSourceTiming != null) mutableListOf<TimingRun>() else null
            repeat(entries.toInt()) { i ->
                val count = data.u32(timing.payload + 8 + i * 8)
                require(count > 0)
                sourceRuns?.add(TimingRun(timedFrames, count, data.u32(timing.payload + 12 + i * 8)))
                timedFrames += count
            }
            require(frameCount > 0 && frameCount == timedFrames) { "Inconsistent MP4 sample count" }
            children(table).firstOrNull { it.type == "ctts" }?.let { composition ->
                require(composition.payload + 8 <= composition.end)
                val count = data.u32(composition.payload + 4)
                require(count <= (composition.end - composition.payload - 8) / 8)
                repeat(count.toInt()) { i ->
                    require(data.getInt(composition.payload + 12 + i * 8) == 0) { "Reordered video needs remuxing" }
                }
            }
            val mediaHeader = child(media, "mdhd")
            val movieHeader = child(movie, "mvhd")
            fun timeScale(header: Atom): Long {
                val offset = header.payload + if (version(header) == 1) 20 else 12
                require(offset + 4 <= header.end)
                return data.u32(offset)
            }
            val mediaScale = timeScale(mediaHeader)
            val movieScale = timeScale(movieHeader)
            require(movieScale > 0 && mediaScale >= playbackFps && mediaScale % playbackFps == 0L)
            val delta = mediaScale / playbackFps
            val mediaDuration = Math.multiplyExact(frameCount, delta)
            val movieDuration = Math.addExact(Math.multiplyExact(frameCount, movieScale), playbackFps - 1L) / playbackFps
            repeat(entries.toInt()) { i -> data.putU32(timing.payload + 12 + i * 8, delta) }
            putDuration(mediaHeader, 16, 24, mediaDuration)
            putDuration(movieHeader, 16, 24, movieDuration)
            putDuration(child(track, "tkhd"), 20, 28, movieDuration)
            children(track).firstOrNull { it.type == "edts" }?.let { edits ->
                val edit = child(edits, "elst")
                require(data.u32(edit.payload + 4) == 1L) { "Complex edit list needs remuxing" }
                val long = version(edit) == 1
                require(edit.payload + (if (long) 28 else 20) <= edit.end)
                val mediaTime = edit.payload + if (long) 16 else 12
                require((if (long) data.getLong(mediaTime) else data.getInt(mediaTime).toLong()) >= 0)
                require(data.getInt(edit.payload + if (long) 24 else 16) == 0x10000)
                putDuration(edit, 8, 8, movieDuration)
                if (long) data.putLong(mediaTime, 0) else data.putInt(mediaTime, 0)
            }
            // All validation precedes the write. Atom lengths, sample offsets, and mdat bytes
            // remain identical; restore the original header if the write itself fails.
            try {
                stream.seek(movieOffset)
                stream.write(updated)
                stream.fd.sync()
            } catch (error: Throwable) {
                runCatching { stream.seek(movieOffset); stream.write(original); stream.fd.sync() }
                throw error
            }
            // Observe original capture timing before the playback clock hides gaps. Diagnostics
            // must neither read picture payloads nor turn a successful retime into a failure.
            sourceRuns?.let { runCatching { onSourceTiming?.invoke(SourceTiming(mediaScale, it)) } }
        }
        file
    }

    /**
     * Restores the sensor frame period inside the capture batches of a finalized constrained
     * high-speed take (see [deinterpolatedBatchDeltas]). Only stts deltas change: sample count,
     * entry count, offsets, durations and every encoded byte stay as written. Returns true when
     * the table was rewritten, false when the take already holds true timestamps.
     */
    fun deinterpolateBatchesInPlace(file: File, sourceFps: Int): Result<Boolean> = runCatching {
        RandomAccessFile(file, "rw").use { stream ->
            val (movieOffset, movieSize) = locateMovie(stream)
            val original = ByteArray(movieSize)
            stream.seek(movieOffset)
            stream.readFully(original)
            val data = ByteBuffer.wrap(original.copyOf()).order(ByteOrder.BIG_ENDIAN)
            fun children(atom: Atom) = atoms(data, atom.payload, atom.end)
            fun child(atom: Atom, type: String) = children(atom).single { it.type == type }
            fun version(atom: Atom): Int = (data.get(atom.payload).toInt() and 0xff).also { require(it in 0..1) }
            fun handler(track: Atom): Int {
                val box = child(child(track, "mdia"), "hdlr")
                require(box.payload + 12 <= box.end)
                return data.getInt(box.payload + 8)
            }
            val movie = atoms(data, 0, movieSize).single()
            require(children(movie).none { it.type == "mvex" }) { "Fragmented MP4 needs remuxing" }
            val video = children(movie).filter { it.type == "trak" }.single { handler(it) == VIDEO_HANDLER }
            val media = child(video, "mdia")
            val mediaHeader = child(media, "mdhd")
            val scaleAt = mediaHeader.payload + if (version(mediaHeader) == 1) 20 else 12
            require(scaleAt + 4 <= mediaHeader.end)
            val timeScale = data.u32(scaleAt)
            val table = child(child(media, "minf"), "stbl")
            // Batches are found in decode order, which is presentation order only without reordering.
            children(table).firstOrNull { it.type == "ctts" }?.let { composition ->
                require(composition.payload + 8 <= composition.end)
                val count = data.u32(composition.payload + 4)
                require(count <= (composition.end - composition.payload - 8) / 8)
                for (entry in 0 until count.toInt()) {
                    require(data.getInt(composition.payload + 12 + entry * 8) == 0) { "Reordered video keeps its timing" }
                }
            }
            val timing = child(table, "stts")
            require(timing.payload + 8 <= timing.end && version(timing) == 0)
            val entries = data.u32(timing.payload + 4)
            require(entries > 0 && entries <= (timing.end - timing.payload - 8) / 8)
            val sizes = child(table, "stsz")
            require(sizes.payload + 12 <= sizes.end)
            val frameCount = data.u32(sizes.payload + 8)
            require(frameCount in 1..MAX_TIMED_SAMPLES) { "Unsupported MP4 sample count" }
            val counts = LongArray(entries.toInt()) { data.u32(timing.payload + 8 + it * 8) }
            val deltas = LongArray(entries.toInt()) { data.u32(timing.payload + 12 + it * 8) }
            require(counts.sum() == frameCount) { "Inconsistent MP4 sample count" }
            val fixed = deinterpolatedBatchDeltas(counts, deltas, timeScale, sourceFps) ?: return@use false
            for (entry in fixed.indices) data.putU32(timing.payload + 12 + entry * 8, fixed[entry])
            // Only the stts entries change: write that span alone, and put it back if the write fails.
            val span = timing.payload + 8
            val length = entries.toInt() * 8
            try {
                stream.seek(movieOffset + span)
                stream.write(data.array(), span, length)
                stream.fd.sync()
            } catch (error: Throwable) {
                runCatching { stream.seek(movieOffset + span); stream.write(original, span, length); stream.fd.sync() }
                throw error
            }
            true
        }
    }

    /** Offset and size of a finalized, nonfragmented MP4's single movie box. */
    private fun locateMovie(stream: RandomAccessFile): Pair<Long, Int> {
        var at = 0L
        var movieOffset = -1L
        var movieSize = 0
        var hasMedia = false
        while (at < stream.length()) {
            require(stream.length() - at >= 8)
            stream.seek(at)
            val rawSize = stream.readInt().toLong() and 0xffff_ffffL
            val type = ByteArray(4).also(stream::readFully).toString(Charsets.US_ASCII)
            val header = if (rawSize == 1L) 16 else 8
            val size = when (rawSize) { 0L -> stream.length() - at; 1L -> stream.readLong(); else -> rawSize }
            require(size >= header && size <= stream.length() - at)
            require(type != "moof") { "Fragmented MP4 needs remuxing" }
            if (type == "mdat") hasMedia = true
            if (type == "moov") {
                require(movieOffset < 0 && size <= MAX_METADATA_BYTES)
                movieOffset = at
                movieSize = size.toInt()
            }
            at += size
        }
        require(hasMedia && movieOffset >= 0) { "Missing MP4 movie/media" }
        return movieOffset to movieSize
    }

    /**
     * Presentation times of a finalized MP4's only video track (any number of other tracks),
     * from its moov tables alone. Fails, without side effects, on any layout it cannot read
     * exactly; callers then keep the nominal playback clock.
     */
    fun readVideoTiming(file: File): Result<VideoTiming> = runCatching {
        RandomAccessFile(file, "r").use { stream ->
            val (movieOffset, movieSize) = locateMovie(stream)
            val bytes = ByteArray(movieSize)
            stream.seek(movieOffset)
            stream.readFully(bytes)
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            fun children(atom: Atom) = atoms(data, atom.payload, atom.end)
            fun child(atom: Atom, type: String) = children(atom).single { it.type == type }
            fun version(atom: Atom): Int = (data.get(atom.payload).toInt() and 0xff).also { require(it in 0..1) }
            fun handler(track: Atom): Int {
                val box = child(child(track, "mdia"), "hdlr")
                require(box.payload + 12 <= box.end)
                return data.getInt(box.payload + 8)
            }
            val movie = atoms(data, 0, movieSize).single()
            require(children(movie).none { it.type == "mvex" }) { "Fragmented MP4 needs remuxing" }
            val tracks = children(movie).filter { it.type == "trak" }
            val video = tracks.single { handler(it) == VIDEO_HANDLER }
            val hasAudio = tracks.any { handler(it) == SOUND_HANDLER }
            val media = child(video, "mdia")
            val mediaHeader = child(media, "mdhd")
            val scaleAt = mediaHeader.payload + if (version(mediaHeader) == 1) 20 else 12
            require(scaleAt + 4 <= mediaHeader.end)
            val timeScale = data.u32(scaleAt)
            require(timeScale > 0)
            val table = child(child(media, "minf"), "stbl")
            val timing = child(table, "stts")
            require(timing.payload + 8 <= timing.end && version(timing) == 0)
            val entries = data.u32(timing.payload + 4)
            require(entries > 0 && entries <= (timing.end - timing.payload - 8) / 8)
            val sizes = child(table, "stsz")
            require(sizes.payload + 12 <= sizes.end)
            val frameCount = data.u32(sizes.payload + 8)
            require(frameCount in 1..MAX_TIMED_SAMPLES) { "Unsupported MP4 sample count" }
            // Every declared sample must exist in both tables before anything is sized from them.
            require(data.u32(sizes.payload + 4) != 0L || frameCount <= (sizes.end - sizes.payload - 12) / 4) {
                "Inconsistent MP4 sample count"
            }
            var declared = 0L
            for (entry in 0 until entries.toInt()) {
                declared = Math.addExact(declared, data.u32(timing.payload + 8 + entry * 8))
            }
            require(declared == frameCount) { "Inconsistent MP4 sample count" }
            val presentation = LongArray(frameCount.toInt())
            val runs = ArrayList<TimingRun>()
            var sample = 0
            var decodeTicks = 0L
            for (entry in 0 until entries.toInt()) {
                val count = data.u32(timing.payload + 8 + entry * 8)
                val delta = data.u32(timing.payload + 12 + entry * 8)
                require(count > 0 && count <= frameCount - sample) { "Inconsistent MP4 sample count" }
                runs += TimingRun(sample.toLong(), count, delta)
                repeat(count.toInt()) {
                    presentation[sample++] = decodeTicks
                    decodeTicks = Math.addExact(decodeTicks, delta)
                }
            }
            require(sample.toLong() == frameCount) { "Inconsistent MP4 sample count" }
            children(table).firstOrNull { it.type == "ctts" }?.let { composition ->
                require(composition.payload + 8 <= composition.end)
                val count = data.u32(composition.payload + 4)
                require(count <= (composition.end - composition.payload - 8) / 8)
                var at = 0
                for (entry in 0 until count.toInt()) {
                    val samples = data.u32(composition.payload + 8 + entry * 8)
                    // Version 1 offsets are signed; version 0 writers use the same small values.
                    val offset = data.getInt(composition.payload + 12 + entry * 8).toLong()
                    require(samples <= frameCount - at) { "Inconsistent MP4 composition table" }
                    repeat(samples.toInt()) {
                        presentation[at] = Math.addExact(presentation[at], offset)
                        at++
                    }
                }
            }
            VideoTiming(timeScale, presentation, hasAudio, runs)
        }
    }
}
