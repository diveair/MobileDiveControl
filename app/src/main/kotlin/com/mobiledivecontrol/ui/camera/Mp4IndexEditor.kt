package com.mobiledivecontrol.ui.camera

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.max

/**
 * Changes only a finalized MP4's index ('moov'): the video track's playback clock and, for a take
 * with sound, the audio track, replaced by one already processed at the new speed. Encoded
 * pictures never move, so re-timing a 4 GB take writes a few hundred kilobytes instead of 4 GB.
 *
 * Any new audio and the new index are appended; the old index then becomes 'free' space with one
 * final 4-byte write. Until that write the file plays with its recorded timing, so process death
 * at any step leaves a playable take. A failed append is truncated away. Layouts this editor does
 * not know (fragmented or open-ended files, split audio data) fail before anything is written, and
 * callers then fall back to a remux.
 */
internal object Mp4IndexEditor {
    sealed interface Clock {
        /** Every video timestamp times [factor]: the nominal or measured capture/playback ratio. */
        data class Scale(val factor: Double) : Clock

        /** Picture k in presentation order at k / [clock]; [ranks] maps decode order to presentation order. */
        class Exact(val clock: FrameClock, val ranks: IntArray) : Clock
    }

    private const val MAX_INDEX_BYTES = 64L * 1024 * 1024
    /** Far beyond any single take (4.6 h at 240 fps); bounds the timing arrays to 64 MB. */
    private const val MAX_SAMPLES = 4_000_000
    private const val MAX_TOP_LEVEL_BOXES = 1024
    private const val U32 = 0xffff_ffffL
    private const val UNITY_RATE = 0x0001_0000
    private val CONTAINERS = setOf("moov", "trak", "mdia", "minf", "stbl", "edts")
    private val EMPTY = ByteArray(0)
    private val FREE = "free".toByteArray(Charsets.US_ASCII)
    private val MDAT = "mdat".toByteArray(Charsets.US_ASCII)

    fun retime(file: File, clock: Clock, replacementAudio: File? = null): Result<File> = runCatching {
        RandomAccessFile(file, "rw").use { stream ->
            val boxes = topLevel(stream)
            require(boxes.none { it.type == "moof" }) { "Fragmented MP4" }
            val index = boxes.single { it.type == "moov" }
            val movie = readBox(stream, index)
            require(movie.childOrNull("mvex") == null) { "Fragmented MP4" }
            val movieScale = TimeHeader(movie.child("mvhd")).field
            require(movieScale > 0) { "MP4 movie has no clock" }
            val tracks = movie.children!!.filter { it.type == "trak" }
            require(tracks.size == if (replacementAudio == null) 1 else 2) { "Every track must follow the new clock" }
            retimeVideo(tracks.single { handler(it) == "vide" }, clock, movieScale)
            val tail = stream.length()
            val audio = replacementAudio?.let { replacement ->
                val factor = (clock as? Clock.Scale)?.factor ?: error("Replacement audio follows a scaled clock only")
                transplantAudio(movie, tracks.single { handler(it) == "soun" }, replacement, tail, factor, movieScale)
            }
            val movieHeader = TimeHeader(movie.child("mvhd"))
            movieHeader.duration = movie.children.filter { it.type == "trak" }.maxOf { TimeHeader(it.child("tkhd")).duration }
            movieHeader.store()
            val bytes = movie.toBytes()
            try {
                stream.seek(tail)
                audio?.let { appended ->
                    stream.write(appended.header)
                    RandomAccessFile(appended.file, "r").use { source ->
                        var copied = 0L
                        while (copied < appended.length) {
                            val moved = source.channel.transferTo(appended.from + copied, appended.length - copied, stream.channel)
                            check(moved > 0) { "Replacement audio ended early" }
                            copied += moved
                        }
                    }
                }
                stream.write(bytes)
                stream.fd.sync()
            } catch (error: Throwable) {
                runCatching { stream.setLength(tail) }
                throw error
            }
            stream.seek(index.offset + 4)
            stream.write(FREE)
            stream.fd.sync()
        }
        file
    }

    private fun retimeVideo(track: Box, clock: Clock, movieScale: Long) {
        val media = track.child("mdia")
        val header = TimeHeader(media.child("mdhd"))
        val table = media.child("minf").child("stbl")
        val n = sampleCount(table)
        val decode = decodeTimes(table.child("stts"), n)
        val offsets = compositionOffsets(table.childOrNull("ctts"), n)
        val oldEdits = track.childOrNull("edts")?.let { readEdits(it.child("elst")) }
        val newScale: Long
        val newDecode: LongArray
        val newOffsets: LongArray
        val newEdits: List<Edit>?
        when (clock) {
            is Clock.Exact -> {
                val ranks = clock.ranks
                require(ranks.size == n && isPermutation(ranks)) { "Presentation order does not match the samples" }
                val (scale, delta) = exactTicks(header.field, clock.clock)
                // The first presented picture starts the clip; decode order may lead it by 'shift' frames.
                var shift = 0L
                for (i in 0 until n) shift = max(shift, (i - ranks[i]).toLong())
                newScale = scale
                newDecode = LongArray(n + 1) { Math.multiplyExact(it.toLong(), delta) }
                newOffsets = LongArray(n) { Math.multiplyExact(ranks[it] - it + shift, delta) }
                val mediaTime = Math.multiplyExact(shift, delta)
                // Like the lossless remux this replaces, the clip starts with its first picture.
                newEdits = if (oldEdits == null && mediaTime == 0L) null
                    else listOf(Edit(toMovie(newDecode[n], scale, movieScale), mediaTime, UNITY_RATE))
            }
            is Clock.Scale -> {
                val factor = clock.factor
                require(factor.isFinite() && factor > 0.0) { "Invalid playback scale" }
                // Never coarser than recorded: a faster clock gets proportionally finer ticks, so
                // no two samples can round onto the same instant.
                val finer = if (factor >= 1.0) 1L else ceil(1.0 / factor).toLong()
                newScale = Math.multiplyExact(header.field, finer)
                val mediaFactor = factor * finer
                newDecode = LongArray(n + 1) { scaled(decode[it], mediaFactor) }
                newOffsets = LongArray(n) { i -> scaled(decode[i] + (offsets?.get(i) ?: 0L), mediaFactor) - newDecode[i] }
                newEdits = oldEdits?.map { edit ->
                    Edit(scaled(edit.duration, factor),
                        if (edit.mediaTime < 0L) edit.mediaTime else scaled(edit.mediaTime, mediaFactor), edit.rate)
                }
            }
        }
        require(newScale in 1L..U32) { "Playback clock out of range" }
        for (i in 0 until n) {
            require(newDecode[i + 1] - newDecode[i] in (if (i == n - 1) 0L else 1L)..U32) { "Sample interval out of range" }
        }
        table.replace("stts", runTable("stts", 0, n) { newDecode[it + 1] - newDecode[it] })
        if (newOffsets.all { it == 0L }) {
            table.remove("ctts")
        } else {
            require(newOffsets.all { it in Int.MIN_VALUE..Int.MAX_VALUE }) { "Composition offset out of range" }
            table.putAfter("stts", runTable("ctts", if (newOffsets.any { it < 0L }) 1 else 0, n) { newOffsets[it] })
        }
        header.field = newScale
        header.duration = newDecode[n]
        header.store()
        val trackHeader = TimeHeader(track.child("tkhd"))
        if (newEdits == null) {
            track.remove("edts")
            trackHeader.duration = toMovie(newDecode[n], newScale, movieScale)
        } else {
            track.putBefore("mdia", edits(newEdits))
            trackHeader.duration = newEdits.fold(0L) { total, edit -> Math.addExact(total, edit.duration) }
        }
        trackHeader.store()
    }

    private class AppendedAudio(val file: File, val from: Long, val length: Long, val header: ByteArray)

    /**
     * Swaps [original] for the single sound track of [audioFile], whose media data will be appended
     * at [appendAt]. The new track keeps the original track id and its scaled start delay.
     */
    private fun transplantAudio(
        movie: Box,
        original: Box,
        audioFile: File,
        appendAt: Long,
        factor: Double,
        movieScale: Long,
    ): AppendedAudio = RandomAccessFile(audioFile, "r").use { source ->
        val boxes = topLevel(source)
        val data = boxes.single { it.type == "mdat" }
        val audioMovie = readBox(source, boxes.single { it.type == "moov" })
        val sourceScale = TimeHeader(audioMovie.child("mvhd")).field
        require(sourceScale > 0) { "Audio file has no clock" }
        val track = audioMovie.children!!.filter { it.type == "trak" }.single()
        require(handler(track) == "soun") { "Replacement is not audio" }
        val payloadStart = data.offset + data.header
        val payloadLength = data.size - data.header
        val wide = payloadLength > U32 - 8
        val header = ByteBuffer.allocate(if (wide) 16 else 8).apply {
            if (wide) { putInt(1); put(MDAT); putLong(Math.addExact(payloadLength, 16L)) }
            else { putInt((payloadLength + 8).toInt()); put(MDAT) }
        }.array()
        val shift = appendAt + header.size - payloadStart
        val table = track.child("mdia").child("minf").child("stbl")
        val chunks = table.childOrNull("stco")?.let { readOffsets(it, wide = false) } ?: readOffsets(table.child("co64"), wide = true)
        val moved = LongArray(chunks.size) { i ->
            require(chunks[i] >= payloadStart && chunks[i] < payloadStart + payloadLength) { "Audio chunk outside its media data" }
            Math.addExact(chunks[i], shift)
        }
        table.remove("stco")
        table.remove("co64")
        table.children!!.add(offsets(moved))
        val mediaHeader = TimeHeader(track.child("mdia").child("mdhd"))
        val ownEdits = track.childOrNull("edts")?.let { readEdits(it.child("elst")) }
            ?.map { Edit(toMovie(it.duration, sourceScale, movieScale), it.mediaTime, it.rate) }
            ?: listOf(Edit(toMovie(mediaHeader.duration, mediaHeader.field, movieScale), 0L, UNITY_RATE))
        // The recorded gap between the movie start and the first sound, at the new speed.
        val delay = scaled(leadingGap(original), factor)
        val trackEdits = (if (delay > 0L) listOf(Edit(delay, -1L, UNITY_RATE)) else emptyList()) + ownEdits
        track.putBefore("mdia", edits(trackEdits))
        val trackHeader = TimeHeader(track.child("tkhd"))
        trackHeader.field = TimeHeader(original.child("tkhd")).field
        trackHeader.duration = trackEdits.fold(0L) { total, edit -> Math.addExact(total, edit.duration) }
        trackHeader.store()
        movie.children!![movie.children.indexOf(original)] = track
        AppendedAudio(audioFile, payloadStart, payloadLength, header)
    }

    private fun leadingGap(track: Box): Long = track.childOrNull("edts")?.let { readEdits(it.child("elst")) }
        ?.takeWhile { it.mediaTime < 0L }?.fold(0L) { total, edit -> Math.addExact(total, edit.duration) } ?: 0L

    private fun exactTicks(scale: Long, clock: FrameClock): Pair<Long, Long> {
        if (clock.denominator == 1L && scale % clock.numerator == 0L) return scale to scale / clock.numerator
        val finer = max(1L, 90_000L / clock.numerator)
        return Math.multiplyExact(clock.numerator, finer) to Math.multiplyExact(clock.denominator, finer)
    }

    private fun isPermutation(ranks: IntArray): Boolean {
        val seen = BooleanArray(ranks.size)
        for (rank in ranks) {
            if (rank !in ranks.indices || seen[rank]) return false
            seen[rank] = true
        }
        return true
    }

    private fun toMovie(ticks: Long, mediaScale: Long, movieScale: Long): Long =
        Math.addExact(Math.multiplyExact(ticks, movieScale), mediaScale / 2) / mediaScale

    /** Monotonic: values at least one tick apart stay at least one tick apart when [factor] >= 1. */
    private fun scaled(ticks: Long, factor: Double): Long {
        val value = ticks.toDouble() * factor
        require(value.isFinite() && value > -9.0e15 && value < 9.0e15) { "Timestamp out of range" }
        return Math.round(value)
    }

    private fun sampleCount(table: Box): Int {
        val sizes = (table.childOrNull("stsz") ?: table.child("stz2")).data
        require(sizes.size >= 12) { "Short sample size table" }
        val count = u32(ByteBuffer.wrap(sizes), 8)
        require(count in 1L..MAX_SAMPLES.toLong()) { "Unsupported MP4 sample count" }
        return count.toInt()
    }

    /** Decode time of every sample, with the media duration at index [n]. */
    private fun decodeTimes(stts: Box, n: Int): LongArray {
        val data = ByteBuffer.wrap(stts.data)
        require(stts.data.size >= 8) { "Short timing table" }
        val entries = u32(data, 4)
        require(entries in 1L..((stts.data.size - 8) / 8).toLong()) { "Inconsistent MP4 timing table" }
        val times = LongArray(n + 1)
        var sample = 0
        for (entry in 0 until entries.toInt()) {
            val count = u32(data, 8 + entry * 8)
            val delta = u32(data, 12 + entry * 8)
            require(count <= n - sample) { "Inconsistent MP4 timing table" }
            repeat(count.toInt()) {
                times[sample + 1] = Math.addExact(times[sample], delta)
                sample++
            }
        }
        require(sample == n) { "Inconsistent MP4 timing table" }
        return times
    }

    private fun compositionOffsets(ctts: Box?, n: Int): LongArray? {
        ctts ?: return null
        val data = ByteBuffer.wrap(ctts.data)
        require(ctts.data.size >= 8) { "Short composition table" }
        val entries = u32(data, 4)
        require(entries <= ((ctts.data.size - 8) / 8).toLong()) { "Inconsistent MP4 composition table" }
        val offsets = LongArray(n)
        var sample = 0
        for (entry in 0 until entries.toInt()) {
            val count = u32(data, 8 + entry * 8)
            // Signed in version 1; version 0 writers keep the same small values.
            val offset = data.getInt(12 + entry * 8).toLong()
            require(count <= n - sample) { "Inconsistent MP4 composition table" }
            repeat(count.toInt()) { offsets[sample++] = offset }
        }
        require(sample == n) { "Inconsistent MP4 composition table" }
        return offsets
    }

    /** Run-length (count, value) table, as stts and ctts store it. */
    private fun runTable(type: String, version: Int, n: Int, value: (Int) -> Long): Box {
        val counts = ArrayList<Int>()
        val values = ArrayList<Long>()
        var i = 0
        while (i < n) {
            val v = value(i)
            var j = i + 1
            while (j < n && value(j) == v) j++
            counts += j - i
            values += v
            i = j
        }
        val out = ByteBuffer.allocate(8 + counts.size * 8)
        out.putInt(version shl 24)
        out.putInt(counts.size)
        for (k in counts.indices) {
            out.putInt(counts[k])
            out.putInt(values[k].toInt())
        }
        return Box(type, out.array(), null)
    }

    private fun readOffsets(box: Box, wide: Boolean): LongArray {
        val data = ByteBuffer.wrap(box.data)
        require(box.data.size >= 8) { "Short chunk table" }
        val count = u32(data, 4)
        val entry = if (wide) 8 else 4
        require(count <= ((box.data.size - 8) / entry).toLong()) { "Inconsistent chunk table" }
        return LongArray(count.toInt()) { i -> if (wide) data.getLong(8 + i * 8) else u32(data, 8 + i * 4) }
    }

    private fun offsets(values: LongArray): Box {
        val wide = values.any { it > U32 }
        val out = ByteBuffer.allocate(8 + values.size * if (wide) 8 else 4)
        out.putInt(0)
        out.putInt(values.size)
        values.forEach { if (wide) out.putLong(it) else out.putInt(it.toInt()) }
        return Box(if (wide) "co64" else "stco", out.array(), null)
    }

    private data class Edit(val duration: Long, val mediaTime: Long, val rate: Int)

    private fun readEdits(elst: Box): List<Edit> {
        val data = ByteBuffer.wrap(elst.data)
        require(elst.data.size >= 8) { "Short edit list" }
        val long = when (elst.data[0].toInt()) { 0 -> false; 1 -> true; else -> error("Unknown edit list version") }
        val entry = if (long) 20 else 12
        val count = u32(data, 4)
        require(count <= ((elst.data.size - 8) / entry).toLong()) { "Inconsistent edit list" }
        return List(count.toInt()) { i ->
            val at = 8 + i * entry
            if (long) Edit(data.getLong(at), data.getLong(at + 8), data.getInt(at + 16))
            else Edit(u32(data, at), data.getInt(at + 4).toLong(), data.getInt(at + 8))
        }
    }

    private fun edits(entries: List<Edit>): Box {
        val long = entries.any { it.duration > U32 || it.mediaTime !in Int.MIN_VALUE..Int.MAX_VALUE }
        val out = ByteBuffer.allocate(8 + entries.size * if (long) 20 else 12)
        out.putInt(if (long) 0x0100_0000 else 0)
        out.putInt(entries.size)
        for (edit in entries) {
            require(edit.duration >= 0L) { "Negative edit duration" }
            if (long) { out.putLong(edit.duration); out.putLong(edit.mediaTime) }
            else { out.putInt(edit.duration.toInt()); out.putInt(edit.mediaTime.toInt()) }
            out.putInt(edit.rate)
        }
        return Box("edts", EMPTY, mutableListOf(Box("elst", out.array(), null)))
    }

    private fun handler(track: Box): String {
        val data = track.child("mdia").child("hdlr").data
        require(data.size >= 12) { "Short handler" }
        return String(data, 8, 4, Charsets.US_ASCII)
    }

    /** mvhd and mdhd (field = timescale) or tkhd (field = track id), stored in the smallest version that fits. */
    private class TimeHeader(private val box: Box) {
        private val data = ByteBuffer.wrap(box.data)
        private val long = when (box.data.firstOrNull()?.toInt()) { 0 -> false; 1 -> true; else -> error("Unknown ${box.type} version") }
        private val track = box.type == "tkhd"
        private val word = if (long) 8 else 4
        private val fieldAt = 4 + 2 * word
        private val durationAt = fieldAt + if (track) 8 else 4
        private val restAt = durationAt + word
        init { require(box.data.size >= restAt) { "Short ${box.type}" } }
        private val created = read(4)
        private val modified = read(4 + word)
        var field = u32(data, fieldAt)
        var duration = read(durationAt)

        private fun read(at: Int) = if (long) data.getLong(at) else u32(data, at)

        fun store() {
            require(field in 0L..U32 && duration >= 0L) { "${box.type} value out of range" }
            val wide = long || created > U32 || modified > U32 || duration > U32
            val size = if (wide) 8 else 4
            val out = ByteBuffer.allocate(4 + 2 * size + (if (track) 8 else 4) + size + box.data.size - restAt)
            out.putInt((if (wide) 0x0100_0000 else 0) or (data.getInt(0) and 0x00ff_ffff))
            fun put(value: Long) { if (wide) out.putLong(value) else out.putInt(value.toInt()) }
            put(created)
            put(modified)
            out.putInt(field.toInt())
            if (track) out.putInt(data.getInt(fieldAt + 4))
            put(duration)
            out.put(box.data, restAt, box.data.size - restAt)
            box.data = out.array()
        }
    }

    private class Box(val type: String, var data: ByteArray, val children: MutableList<Box>?) {
        fun child(type: String): Box = children!!.single { it.type == type }
        fun childOrNull(type: String): Box? = children!!.singleOrNull { it.type == type }
        fun remove(type: String) { children!!.removeAll { it.type == type } }
        fun replace(type: String, box: Box) { children!![children.indexOfFirst { it.type == type }.also { require(it >= 0) }] = box }
        fun putAfter(anchor: String, box: Box) = put(box) { it.indexOfFirst { child -> child.type == anchor } + 1 }
        fun putBefore(anchor: String, box: Box) = put(box) { it.indexOfFirst { child -> child.type == anchor } }

        private fun put(box: Box, position: (List<Box>) -> Int) {
            val list = children!!
            val existing = list.indexOfFirst { it.type == box.type }
            if (existing >= 0) { list[existing] = box; return }
            val at = position(list)
            if (at in 0..list.size) list.add(at, box) else list.add(box)
        }

        fun size(): Long = 8L + (children?.sumOf { it.size() } ?: data.size.toLong())

        fun toBytes(): ByteArray {
            val size = size()
            require(size <= MAX_INDEX_BYTES) { "MP4 index too large" }
            return ByteBuffer.allocate(size.toInt()).also(this::write).array()
        }

        private fun write(out: ByteBuffer) {
            out.putInt(size().toInt())
            out.put(type.toByteArray(Charsets.US_ASCII))
            if (children == null) out.put(data) else children.forEach { it.write(out) }
        }
    }

    private class TopBox(val type: String, val offset: Long, val header: Int, val size: Long)

    private fun topLevel(stream: RandomAccessFile): List<TopBox> {
        val length = stream.length()
        val head = ByteArray(16)
        val data = ByteBuffer.wrap(head)
        val boxes = ArrayList<TopBox>()
        var at = 0L
        while (at < length) {
            require(length - at >= 8 && boxes.size < MAX_TOP_LEVEL_BOXES) { "Unreadable MP4 layout" }
            stream.seek(at)
            stream.readFully(head, 0, if (length - at >= 16) 16 else 8)
            val size32 = u32(data, 0)
            require(size32 != 0L) { "Open-ended MP4 box" }
            val header = if (size32 == 1L) 16 else 8
            require(header == 8 || length - at >= 16) { "Truncated MP4 box" }
            val size = if (size32 == 1L) data.getLong(8) else size32
            require(size >= header && size <= length - at) { "Invalid MP4 box size" }
            boxes += TopBox(String(head, 4, 4, Charsets.US_ASCII), at, header, size)
            at += size
        }
        return boxes
    }

    private fun readBox(stream: RandomAccessFile, box: TopBox): Box {
        require(box.size <= MAX_INDEX_BYTES) { "MP4 index too large" }
        val bytes = ByteArray(box.size.toInt())
        stream.seek(box.offset)
        stream.readFully(bytes)
        return parse(bytes, 0, bytes.size).single()
    }

    private fun parse(bytes: ByteArray, from: Int, to: Int): MutableList<Box> {
        val data = ByteBuffer.wrap(bytes)
        val boxes = ArrayList<Box>()
        var at = from
        while (at < to) {
            require(to - at >= 8) { "Truncated MP4 box" }
            val size32 = u32(data, at)
            val header = if (size32 == 1L) 16 else 8
            require(to - at >= header) { "Truncated MP4 box" }
            val size = when (size32) { 0L -> (to - at).toLong(); 1L -> data.getLong(at + 8); else -> size32 }
            require(size >= header && size <= to - at) { "Invalid MP4 box size" }
            val end = at + size.toInt()
            val type = String(bytes, at + 4, 4, Charsets.US_ASCII)
            boxes += if (type in CONTAINERS) Box(type, EMPTY, parse(bytes, at + header, end))
                else Box(type, bytes.copyOfRange(at + header, end), null)
            at = end
        }
        return boxes
    }

    private fun u32(data: ByteBuffer, at: Int): Long = data.getInt(at).toLong() and U32
}
