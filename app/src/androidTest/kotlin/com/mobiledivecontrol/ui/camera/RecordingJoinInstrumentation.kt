package com.mobiledivecontrol.ui.camera

import android.app.Activity
import android.app.Instrumentation
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Bundle
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.math.abs

/** Verifies the saved movie's playable AAC and reordered 60 fps AVC samples on the device muxer. */
class RecordingJoinInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val trial = runCatching {
            val directory = Files.createTempDirectory(targetContext.cacheDir.toPath(), "recording-join-").toFile()
            try {
                val segment = File(directory, "segment.mp4")
                context.assets.open("recording-join-60fps.mp4").use { input ->
                    segment.outputStream().use(input::copyTo)
                }
                val joined = File(directory, "review.mp4")
                RecordingSessionMuxer.buildReview(List(3) { segment }, joined).getOrThrow()
                val video = readTrack(segment, "video/avc")
                val audio = readTrack(segment, "audio/mp4a-latm")
                check(video.pts.size == 96 && video.pts.zipWithNext().any { (a, b) -> b < a })
                check(audio.pts.size == 75)
                val segmentDuration = maxOf(video.durationUs, audio.durationUs)
                for (source in listOf(video, audio)) {
                    val actual = readTrack(joined, source.mime)
                    check(actual.hashes == source.hashes + source.hashes + source.hashes)
                    for ((index, pts) in actual.pts.withIndex()) {
                        val expected = source.pts[index % source.pts.size] + segmentDuration * (index / source.pts.size)
                        check(abs(pts - expected) <= 23L) { "${source.mime} sample $index has PTS $pts, expected $expected" }
                    }
                    check(abs(actual.durationUs - (2 * segmentDuration + source.durationUs)) <= 1_000L)
                }
            } finally {
                directory.deleteRecursively()
            }
        }
        trial.exceptionOrNull()?.let { result.putString("failure", it.stackTraceToString()) }
        finish(if (trial.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    private data class Track(val mime: String, val durationUs: Long, val pts: List<Long>, val hashes: List<String>)

    private fun readTrack(file: File, mime: String): Track {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).single { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == mime }
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buffer = ByteBuffer.allocateDirect(format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
            val digest = MessageDigest.getInstance("SHA-256")
            val pts = mutableListOf<Long>()
            val hashes = mutableListOf<String>()
            while (extractor.sampleTrackIndex >= 0) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                buffer.position(0)
                buffer.limit(size)
                digest.update(buffer)
                hashes += android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP)
                pts += extractor.sampleTime
                extractor.advance()
            }
            return Track(mime, format.getLong(MediaFormat.KEY_DURATION), pts, hashes)
        } finally {
            extractor.release()
        }
    }
}
