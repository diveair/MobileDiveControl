package com.mobiledivecontrol.ui.camera

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import com.mobiledivecontrol.core.RecordingSaveLocation
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Joins CameraX's reviewable pause segments without decoding or re-encoding them.
 *
 * Pausing must finalise the active MP4 before Android can preview it. Keeping those files private
 * and rewriting only their container timestamps lets the diver review/resume repeatedly while
 * Stop still publishes one continuous video to MediaStore. The recorder configuration is unchanged
 * during a session, so all segments have compatible encoded tracks.
 */
internal object RecordingSessionMuxer {
    private const val COPY_BUFFER_BYTES = 16 * 1024 * 1024
    private const val DEFAULT_VIDEO_FRAME_US = 33_333L

    fun videoFrameCount(path: String): Int? = runCatching {
        if (Build.VERSION.SDK_INT >= 28) {
            val retriever = MediaMetadataRetriever()
            val count = try {
                retriever.setDataSource(path)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull()
            } finally {
                retriever.release()
            }
            if (count != null && count > 0) return@runCatching count
        }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(path)
            val format = (0 until extractor.trackCount).map(extractor::getTrackFormat)
                .first { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            format.getInteger("frame-count").takeIf { it > 0 }
        } finally {
            extractor.release()
        }
    }.getOrNull()

    fun publish(
        context: Context,
        segmentFiles: List<File>,
        displayName: String,
        location: RecordingSaveLocation,
    ): Result<Uri> {
        // A single CameraX segment is already a finalized MP4. Remuxing it cannot add any
        // information, but it does rewrite every 100 Mb/s sample and temporarily needs space for
        // a second multi-gigabyte file. Publish the original bytes directly; reserve MediaMuxer
        // exclusively for the timestamp repair that a genuinely multi-segment session needs.
        if (segmentFiles.size == 1) {
            return publishPreparedFile(context, segmentFiles.single(), displayName, location)
        }
        return runCatching {
            require(segmentFiles.isNotEmpty()) { "A recording session has no segments" }
            segmentFiles.forEach { file ->
                require(file.isFile && file.length() > 0L) { "Missing recording segment: $file" }
            }

            val resolver = context.contentResolver
            val values = outputValues(displayName, location)
            val outputUri = checkNotNull(
                resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values),
            ) { "MediaStore did not create an output row" }

            try {
                resolver.openFileDescriptor(outputUri, "rw")?.use { descriptor ->
                    muxSegments(segmentFiles, descriptor.fileDescriptor)
                } ?: error("MediaStore did not open the output file")

                publishPendingRow(resolver, outputUri)
                outputUri
            } catch (error: Throwable) {
                runCatching { resolver.delete(outputUri, null, null) }
                throw error
            }
        }
    }

    /**
     * Publishes a session as one clip. When a multi-segment join fails, for example because a
     * take kept after an encoder error has no MP4 index, each take is published on its own as
     * '<name>_N.mp4' so no recorded footage stays private. A take is deleted only after its own
     * copy is published, so a later retry never duplicates a clip.
     */
    fun publishSession(
        context: Context,
        segmentFiles: List<File>,
        displayName: String,
        location: RecordingSaveLocation,
    ): Result<List<Pair<String, Uri>>> {
        val joined = publish(context, segmentFiles, displayName, location)
        if (joined.isSuccess || segmentFiles.size < 2) return joined.map { uri -> listOf(displayName to uri) }
        android.util.Log.w(
            "DiveCameraCtrl",
            "Recording join failed; publishing ${segmentFiles.size} takes separately",
            joined.exceptionOrNull(),
        )
        val clips = ArrayList<Pair<String, Uri>>(segmentFiles.size)
        for ((index, take) in segmentFiles.withIndex()) {
            val name = partDisplayName(displayName, index)
            val uri = publishPreparedFile(context, take, name, location).getOrElse { error ->
                return Result.failure(error)
            }
            take.delete()
            com.mobiledivecontrol.DiveLog.i("DiveCameraCtrl", "Recording take published separately as $name: $uri")
            clips += name to uri
        }
        return Result.success(clips)
    }

    fun buildReview(segmentFiles: List<File>, outputFile: File): Result<Uri> = runCatching {
        require(segmentFiles.isNotEmpty()) { "A recording session has no segments" }
        if (segmentFiles.size == 1) {
            val segment = segmentFiles.single()
            require(segment.isFile && segment.length() > 0L) {
                "Missing recording segment: $segment"
            }
            return@runCatching Uri.fromFile(segment)
        }
        outputFile.parentFile?.mkdirs()
        RandomAccessFile(outputFile, "rw").use { destination ->
            destination.setLength(0L)
            muxSegments(segmentFiles, destination.fd)
        }
        Uri.fromFile(outputFile)
    }.onFailure {
        runCatching { outputFile.delete() }
    }

    /** Copy compressed video at the new clock and interleave audio processed at the same speed. */
    fun retime(
        context: Context,
        inputFile: File,
        outputFile: File,
        timestampScale: Double,
        playbackFrameRate: Double,
    ): Result<File> = runCatching {
        require(inputFile != outputFile && inputFile.isFile)
        require(timestampScale.isFinite() && timestampScale > 0 && playbackFrameRate.isFinite() && playbackFrameRate > 0)
        val video = MediaExtractor()
        val audio = MediaExtractor()
        // Cache, not the take's folder: Android refuses audio files in the shared DCIM workspace.
        val audioFile = File(context.cacheDir, outputFile.nameWithoutExtension + "-audio.m4a")
        try {
            video.setDataSource(inputFile.absolutePath)
            fun MediaExtractor.track(type: String) = (0 until trackCount).firstOrNull {
                getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(type) == true
            }
            val videoIndex = requireNotNull(video.track("video/"))
            val originalAudio = video.track("audio/")
            val audioStart = originalAudio?.let {
                video.selectTrack(it)
                val start = video.sampleTime.coerceAtLeast(0L)
                video.unselectTrack(it)
                exportPlaybackAudio(context, inputFile, audioFile, 1.0 / timestampScale)
                audio.setDataSource(audioFile.absolutePath)
                val processedAudioTrack = requireNotNull(audio.track("audio/"))
                audio.selectTrack(processedAudioTrack)
                audio.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                check(audio.sampleTrackIndex == processedAudioTrack) { "Playback audio export contains no samples" }
                start
            }
            video.selectTrack(videoIndex)
            video.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val start = minOf(video.sampleTime, audioStart ?: Long.MAX_VALUE).coerceAtLeast(0L)
            val audioOffset = ((audioStart ?: start) - start) * timestampScale
            val firstAudioPts = if (originalAudio == null) 0L else audio.sampleTime
            val format = video.getTrackFormat(videoIndex)
            format.setInteger(MediaFormat.KEY_FRAME_RATE, playbackFrameRate.roundToInt())
            if (format.containsKey(MediaFormat.KEY_DURATION)) format.setLong(MediaFormat.KEY_DURATION,
                (format.getLong(MediaFormat.KEY_DURATION) * timestampScale).toLong())
            val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                if (format.containsKey(MediaFormat.KEY_ROTATION)) muxer.setOrientationHint(format.getInteger(MediaFormat.KEY_ROTATION))
                val videoOut = muxer.addTrack(format)
                val audioOut = originalAudio?.let { muxer.addTrack(audio.getTrackFormat(requireNotNull(audio.track("audio/")))) }
                muxer.start()
                val buffer = ByteBuffer.allocateDirect(COPY_BUFFER_BYTES)
                val info = MediaCodec.BufferInfo()
                // AAC encoder priming may start below zero. Only the track index signals end of stream.
                while (video.sampleTrackIndex >= 0 || (audioOut != null && audio.sampleTrackIndex >= 0)) {
                    val v = if (video.sampleTrackIndex >= 0) ((video.sampleTime - start) * timestampScale).toLong() else Long.MAX_VALUE
                    val a = if (audioOut != null && audio.sampleTrackIndex >= 0) (audio.sampleTime - firstAudioPts + audioOffset).toLong() else Long.MAX_VALUE
                    val source = if (v <= a) video else audio
                    buffer.clear()
                    val size = source.readSampleData(buffer, 0)
                    check(size >= 0) { "Unreadable sample during playback export" }
                    info.set(0, size, minOf(v, a).coerceAtLeast(0L), muxerSampleFlags(source.sampleFlags))
                    muxer.writeSampleData(if (v <= a) videoOut else checkNotNull(audioOut), buffer, info)
                    source.advance()
                }
                muxer.stop()
            } finally { muxer.release() }
        } finally {
            video.release()
            audio.release()
            audioFile.delete()
        }
        outputFile
    }.onFailure { outputFile.delete() }

    /**
     * Lossless constant-frame-rate copy of a silent take: the picture at presentation position k
     * lands exactly on frame k of [clock]. [ranks] maps each sample, in decode order, to that
     * position (see [presentationRanks]); decode order, sync flags and every encoded byte are kept.
     */
    fun retimeToFrameClock(inputFile: File, outputFile: File, clock: FrameClock, ranks: IntArray): Result<File> = runCatching {
        require(inputFile != outputFile && inputFile.isFile && ranks.isNotEmpty())
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(inputFile.absolutePath)
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            val format = extractor.getTrackFormat(track)
            format.setInteger(MediaFormat.KEY_FRAME_RATE, clock.roundedFps)
            // The source duration belongs to the sensor clock, not the playback clock.
            format.removeKey(MediaFormat.KEY_DURATION)
            extractor.selectTrack(track)
            val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val outputTrack = muxer.addTrack(format)
                if (format.containsKey(MediaFormat.KEY_ROTATION)) muxer.setOrientationHint(format.getInteger(MediaFormat.KEY_ROTATION))
                muxer.start()
                val buffer = ByteBuffer.allocateDirect(COPY_BUFFER_BYTES)
                val info = MediaCodec.BufferInfo()
                var frames = 0
                while (true) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    check(frames < ranks.size) { "More video samples than the MP4 tables declare" }
                    info.set(0, size, clock.ptsUs(ranks[frames].toLong()), muxerSampleFlags(extractor.sampleFlags))
                    muxer.writeSampleData(outputTrack, buffer, info)
                    frames++
                    if (!extractor.advance()) break
                }
                check(frames == ranks.size) { "Read $frames video samples; the MP4 tables declare ${ranks.size}" }
                muxer.stop()
                com.mobiledivecontrol.DiveLog.i("DiveHighSpeed", "Lossless playback clock: frames=$frames " +
                    "playbackFps=${clock.numerator}/${clock.denominator} durationUs=${clock.ptsUs(frames.toLong())}")
            } finally { muxer.release() }
        } finally { extractor.release() }
        outputFile
    }.onFailure { outputFile.delete() }

    fun publishPreparedFile(
        context: Context,
        preparedFile: File,
        displayName: String,
        location: RecordingSaveLocation,
    ): Result<Uri> = runCatching {
        require(preparedFile.isFile && preparedFile.length() > 0L) {
            "Missing prepared recording: $preparedFile"
        }
        val resolver = context.contentResolver
        val outputUri = checkNotNull(
            resolver.insert(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                outputValues(displayName, location),
            ),
        ) { "MediaStore did not create an output row" }
        try {
            if (!(RecordingWorkspace.isShared(preparedFile) && moveIntoRow(context, preparedFile, outputUri))) {
                resolver.openOutputStream(outputUri, "w")?.use { output ->
                    preparedFile.copyEncodedMediaTo(output, COPY_BUFFER_BYTES)
                } ?: error("MediaStore did not open the output stream")
                publishPendingRow(resolver, outputUri)
            }
            outputUri
        } catch (error: Throwable) {
            // Never drop a row that holds the only copy of a take; recovery publishes it instead.
            if (preparedFile.isFile) runCatching { resolver.delete(outputUri, null, null) }
            throw error
        }
    }

    /**
     * Zero-copy Save: renames a take in the shared workspace onto its pending gallery row's own file
     * and publishes the row, so MediaProvider names, scans and owns it exactly as after a copy (about
     * 10 ms instead of a full read and write of the clip). False, with nothing moved, when the row
     * has no file path; the caller then copies. A private marker holding the take's path covers the
     * rename, so recovery finishes or undoes a Save that process death interrupts.
     */
    private fun moveIntoRow(context: Context, take: File, uri: Uri): Boolean {
        val resolver = context.contentResolver
        val target = pendingRow(resolver, uri)?.first?.let(::File) ?: return false
        val marker = RecordingWorkspace.publishMarker(context, ContentUris.parseId(uri))
        marker.parentFile?.mkdirs()
        marker.writeText(take.path)
        target.parentFile?.mkdirs()
        if (!take.renameTo(target)) {
            marker.delete()
            return false
        }
        try {
            publishPendingRow(resolver, uri)
        } catch (error: Throwable) {
            // Undo while the row is still pending; if the take cannot come back, the marker stays.
            if (target.renameTo(take)) marker.delete()
            throw error
        }
        marker.delete()
        return true
    }

    /**
     * Recovery: settles a zero-copy Save that process death interrupted. A take still in the
     * workspace never moved, so its empty row goes; a take in its row is published.
     */
    fun settleMove(context: Context, take: File, rowId: Long) {
        val resolver = context.contentResolver
        val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, rowId)
        val (path, pending) = pendingRow(resolver, uri) ?: run {
            if (!take.isFile) android.util.Log.e("DiveCameraCtrl", "Interrupted Save of $take left no gallery row")
            return
        }
        when {
            !pending -> Unit
            take.isFile || File(path).length() <= 0L -> resolver.delete(uri, null, null)
            else -> publishPendingRow(resolver, uri)
        }
    }

    /** The row's file path and pending state, pending rows included; null before Android 11. */
    @Suppress("DEPRECATION")
    private fun pendingRow(resolver: ContentResolver, uri: Uri): Pair<String, Boolean>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
        return resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.IS_PENDING), args, null)
            ?.use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getString(0)?.let { path -> path to (cursor.getInt(1) != 0) }
            }
    }

    /**
     * The playback clock without a full-file pass: rewrites only [file]'s MP4 index in place, with
     * any audio processed at the same speed and appended. A layout the editor does not know fails
     * before anything is written, leaving [file] for the remux.
     */
    fun retimeInPlace(context: Context, file: File, timestampScale: Double): Result<File> = runCatching {
        require(timestampScale.isFinite() && timestampScale > 0)
        val audio = if (!hasAudioTrack(file)) null else File(context.cacheDir, file.nameWithoutExtension + "-audio.m4a")
        try {
            audio?.let { exportPlaybackAudio(context, file, it, 1.0 / timestampScale) }
            Mp4IndexEditor.retime(file, Mp4IndexEditor.Clock.Scale(timestampScale), audio).getOrThrow()
        } finally {
            audio?.delete()
        }
    }

    private fun hasAudioTrack(file: File): Boolean {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            return (0 until extractor.trackCount).any {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
        } finally {
            extractor.release()
        }
    }

    private fun muxSegments(segmentFiles: List<File>, output: java.io.FileDescriptor) {
        val firstExtractor = MediaExtractor()
        val outputTracks = linkedMapOf<String, Int>()
        var orientation = 0
        try {
            firstExtractor.setDataSource(segmentFiles.first().absolutePath)
            val muxer = MediaMuxer(output, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                for (index in 0 until firstExtractor.trackCount) {
                    val format = firstExtractor.getTrackFormat(index)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                        outputTracks[mime.substringBefore('/')] = muxer.addTrack(format)
                        if (mime.startsWith("video/") && format.containsKey(MediaFormat.KEY_ROTATION)) {
                            orientation = format.getInteger(MediaFormat.KEY_ROTATION)
                        }
                    }
                }
                require(outputTracks.containsKey("video")) { "Recording segment has no video track" }
                if (orientation != 0) muxer.setOrientationHint(orientation)
                muxer.start()

                val buffer = ByteBuffer.allocateDirect(COPY_BUFFER_BYTES)
                val bufferInfo = MediaCodec.BufferInfo()
                var sessionOffsetUs = 0L

                segmentFiles.forEachIndexed { index, file ->
                    val durationUs = copySegment(
                        file = file,
                        muxer = muxer,
                        outputTracks = outputTracks,
                        buffer = buffer,
                        bufferInfo = bufferInfo,
                        sessionOffsetUs = sessionOffsetUs,
                        lastSegment = index == segmentFiles.lastIndex,
                    )
                    sessionOffsetUs = Math.addExact(sessionOffsetUs, durationUs)
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
        } finally {
            firstExtractor.release()
        }
    }

    private fun copySegment(
        file: File,
        muxer: MediaMuxer,
        outputTracks: Map<String, Int>,
        buffer: ByteBuffer,
        bufferInfo: MediaCodec.BufferInfo,
        sessionOffsetUs: Long,
        lastSegment: Boolean,
    ): Long {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val inputToOutput = IntArray(extractor.trackCount) { -1 }
            var videoTrack = -1
            val declaredEndsUs = LongArray(extractor.trackCount)
            var fallbackFrameUs = DEFAULT_VIDEO_FRAME_US
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                val kind = mime.substringBefore('/')
                val outputTrack = outputTracks[kind] ?: continue
                validateCompatibleTrack(kind, format)
                extractor.selectTrack(index)
                inputToOutput[index] = outputTrack
                if (kind == "video") {
                    videoTrack = index
                    if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        val rate = runCatching { format.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble() }
                            .getOrElse { format.getFloat(MediaFormat.KEY_FRAME_RATE).toDouble() }
                        if (rate.isFinite() && rate >= 1) fallbackFrameUs = (1_000_000.0 / rate).toLong().coerceAtLeast(1L)
                    }
                }
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    declaredEndsUs[index] = format.getLong(MediaFormat.KEY_DURATION)
                }
            }
            require(videoTrack >= 0) { "Recording segment ${file.name} has no compatible video track" }

            val firstSampleUs = extractor.sampleTime.takeIf { it >= 0L } ?: 0L
            val latestPtsUs = LongArray(extractor.trackCount) { -1L }
            val penultimatePtsUs = LongArray(extractor.trackCount) { -1L }
            while (true) {
                val inputTrack = extractor.sampleTrackIndex
                if (inputTrack < 0) break
                val outputTrack = inputToOutput[inputTrack]
                check(outputTrack >= 0) { "Unselected segment track $inputTrack" }
                val sampleTime = extractor.sampleTime
                // An MP4 edit can leave a negative-PTS AAC priming packet before playback starts.
                if (inputTrack != videoTrack && sampleTime < 0L) {
                    if (!extractor.advance()) break
                    continue
                }
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val sampleUs = sampleTime.coerceAtLeast(firstSampleUs) - firstSampleUs
                val previousUs = latestPtsUs[inputTrack]
                // The extractor delivers encoded video in decode order. Its B-frame PTS can
                // legitimately go backwards. AAC timestamps still progress monotonically.
                val localPtsUs = if (inputTrack == videoTrack || sampleUs > previousUs) sampleUs
                    else Math.incrementExact(previousUs)
                if (localPtsUs > previousUs) {
                    penultimatePtsUs[inputTrack] = previousUs
                    latestPtsUs[inputTrack] = localPtsUs
                } else if (localPtsUs < previousUs && localPtsUs > penultimatePtsUs[inputTrack]) {
                    penultimatePtsUs[inputTrack] = localPtsUs
                }
                val outputPtsUs = Math.addExact(sessionOffsetUs, localPtsUs)
                bufferInfo.set(0, size, outputPtsUs, muxerSampleFlags(extractor.sampleFlags))
                muxer.writeSampleData(outputTrack, buffer, bufferInfo)
                if (!extractor.advance()) break
            }

            require(latestPtsUs[videoTrack] >= 0L) { "Recording segment has no video samples" }
            var durationUs = 0L
            for (track in inputToOutput.indices) {
                val last = latestPtsUs[track]
                if (last < 0L) continue
                val previous = penultimatePtsUs[track]
                val end = declaredEndsUs[track].takeIf { it > last }
                    ?: Math.addExact(last, if (previous >= 0L) last - previous else fallbackFrameUs)
                durationUs = max(durationUs, end)
                if (lastSegment) {
                    bufferInfo.set(0, 0, Math.addExact(sessionOffsetUs, end), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    muxer.writeSampleData(inputToOutput[track], buffer, bufferInfo)
                }
            }
            return durationUs
        } finally {
            extractor.release()
        }
    }

    /** MediaExtractor and MediaCodec reuse bit values for different flags; muxing needs keyframe only. */
    private fun muxerSampleFlags(extractorFlags: Int): Int =
        if (extractorFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
            MediaCodec.BUFFER_FLAG_KEY_FRAME
        } else {
            0
        }

    private fun validateCompatibleTrack(kind: String, format: MediaFormat) {
        val mime = format.getString(MediaFormat.KEY_MIME)
        require(mime?.startsWith("$kind/") == true) { "Incompatible $kind segment track: $mime" }
    }

    private fun normalizeRelativePath(path: String): String =
        path.replace('\\', '/').trim('/').let { normalized -> "$normalized/" }

    private fun outputValues(
        displayName: String,
        location: RecordingSaveLocation,
    ) = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Video.Media.RELATIVE_PATH, normalizeRelativePath(location.relativePath))
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
    }

    private fun publishPendingRow(
        resolver: android.content.ContentResolver,
        outputUri: Uri,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val updated = resolver.update(
                outputUri,
                ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) },
                null,
                null,
            )
            // A row left pending is purged by MediaProvider after about a week. Never report it
            // as published: the caller then removes it and keeps the private take instead.
            check(updated > 0) { "MediaStore did not publish $outputUri" }
        }
    }
}

/** 'DiveControl_<ts>.mp4', take index 0 -> 'DiveControl_<ts>_1.mp4'. */
internal fun partDisplayName(displayName: String, index: Int): String =
    "${displayName.substringBeforeLast('.')}_${index + 1}.mp4"
