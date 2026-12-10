package com.mobiledivecontrol.ui.camera

import com.mobiledivecontrol.DiveLog
import android.content.Context
import android.provider.MediaStore
import android.util.Log
import com.mobiledivecontrol.core.RecordingSaveLocation
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Never backed-up workspaces (in each RecordingWorkspace root) that hold takes until publish. */
internal const val RECORDING_SEGMENTS_DIRECTORY = "recording-segments"
internal const val PREPARED_RECORDINGS_DIRECTORY = "prepared-recordings"
/** A session the user deleted is renamed with this prefix first, so recovery never publishes it. */
internal const val DISCARDED_SESSION_PREFIX = "discard-"
/** Builds before the shared workspace wrote this into a session whose Delete waited behind a finalize. */
internal const val DISCARD_MARKER_FILE = ".discard"
internal const val RECORDING_SESSION_PREFIX = "session-"
/** UHD rate tests record here. Recovery never scans it; the test removes what a crash left. */
internal const val UHD_RATE_TEST_DIRECTORY = "uhd-rate-test"
/** A recovery copy must leave this much storage free, so it never takes a new take's space. */
internal const val RECOVERY_FREE_SPACE_RESERVE_BYTES = 2L * 1024L * 1024L * 1024L

/** True when copying [bytes] still leaves [RECOVERY_FREE_SPACE_RESERVE_BYTES] of [usableBytes]. */
internal fun recoveryHasRoom(usableBytes: Long, bytes: Long): Boolean =
    bytes >= 0L && usableBytes - bytes >= RECOVERY_FREE_SPACE_RESERVE_BYTES

/**
 * Publishes takes that a previous process left in a workspace: process death during a take or a
 * publish, or a publish that failed (for example on a full phone). It runs once per process, from
 * the first camera attach, on a minimum-priority thread: listing the shared workspace costs ~6 ms,
 * so main does no file work. Everything this process creates is claimed first
 * ([RecordingWorkspace.claim]), so recovery never touches a live session. Once this process
 * records, items not yet started wait for the next launch, and every copy leaves
 * [RECOVERY_FREE_SPACE_RESERVE_BYTES] free.
 */
internal object RecordingRecovery {
    private const val TAG = "DiveCameraCtrl"
    private val started = AtomicBoolean()

    /** Set on main while a recording session is open in this process. */
    @Volatile var recordingActive = false

    /** Main thread, first attach: starts the recovery thread, which reads every workspace. */
    fun start(context: Context, location: RecordingSaveLocation) {
        if (!started.compareAndSet(false, true)) return
        // Ready long before the first Record: starting a take then does no file work on main.
        RecordingWorkspace.requestSession(context)
        val app = context.applicationContext
        Thread({ recoverAll(app, location) }, "DiveRecordingRecovery")
            .apply { priority = Thread.MIN_PRIORITY }.start()
    }

    private fun recoverAll(context: Context, location: RecordingSaveLocation) {
        settleInterruptedSaves(context)
        val roots = RecordingWorkspace.roots(context)
        // Listed first, then filtered: a claim always precedes its file, so nothing of this process slips in.
        val sessions = roots.flatMap { File(it, RECORDING_SEGMENTS_DIRECTORY).listFiles().orEmpty().asList() }
            .filterNot(RecordingWorkspace::isClaimed)
        val takes = roots.flatMap { File(it, PREPARED_RECORDINGS_DIRECTORY).listFiles().orEmpty().asList() }
            .filterNot(RecordingWorkspace::isClaimed)
        for (directory in sessions) {
            if (deferredByRecording()) return
            runCatching { recoverSession(context, directory, location) }
                .onFailure { error -> Log.e(TAG, "Recording recovery failed; retained $directory", error) }
        }
        for (take in takes) {
            if (deferredByRecording()) return
            runCatching { recoverTake(context, take, location) }
                .onFailure { error -> Log.e(TAG, "Recording recovery failed; retained $take", error) }
        }
        // Discard markers whose session or take is gone (for example a take that moved into its
        // deleted session) are spent.
        val listed = (sessions + takes).filter { it.exists() }.mapTo(HashSet()) { it.name }
        for (marker in RecordingWorkspace.markers(context).listFiles().orEmpty()) {
            val name = RecordingWorkspace.markedName(marker) ?: continue
            if (name !in listed && !RecordingWorkspace.isClaimedName(name)) marker.delete()
        }
    }

    /** Finishes or undoes each zero-copy Save that process death interrupted. */
    private fun settleInterruptedSaves(context: Context) {
        for (marker in RecordingWorkspace.markers(context).listFiles().orEmpty()) {
            val rowId = RecordingWorkspace.publishedRow(marker) ?: continue
            runCatching {
                val take = File(marker.readText())
                if (RecordingWorkspace.isClaimed(take)) return@runCatching
                RecordingSessionMuxer.settleMove(context, take, rowId)
                marker.delete()
                DiveLog.i(TAG, "Settled an interrupted Save of $take (gallery row $rowId)")
            }.onFailure { error -> Log.e(TAG, "Could not settle an interrupted Save; kept $marker", error) }
        }
    }

    private fun deferredByRecording(): Boolean = recordingActive.also { active ->
        if (active) DiveLog.i(TAG, "Recording recovery deferred to the next launch while recording")
    }

    private fun recoverSession(context: Context, directory: File, location: RecordingSaveLocation) {
        if (!directory.isDirectory) return
        if (isDiscardedSession(directory) || RecordingWorkspace.isMarkedDiscarded(context, directory)) {
            // A user Delete that process death interrupted: finish it, never publish it.
            if (directory.deleteRecursively()) RecordingWorkspace.clearSessionMarkers(context, directory)
            DiveLog.i(TAG, "Deleted private recording session: $directory")
            return
        }
        if (!directory.name.startsWith(RECORDING_SESSION_PREFIX)) return
        val takes = recoverableTakes(directory) ?: return
        val displayName = RecordingWorkspace.startedAt(context, directory)?.let { "DiveControl_$it.mp4" }
            ?: recoveredSessionDisplayName(directory.name, directory.lastModified())
        if (takes.isEmpty() || isPublished(context, displayName)) {
            // Nothing was recorded, or the clip was published before its private files went.
            if (directory.deleteRecursively()) RecordingWorkspace.clearSessionMarkers(context, directory)
            DiveLog.i(TAG, "Removed leftover private recording workspace: $directory")
            return
        }
        // A single take in the shared workspace is renamed into the gallery: it needs no space.
        val bytes = if (takes.size == 1 && RecordingWorkspace.isShared(takes[0])) 0L
            else takes.fold(0L) { total, take -> Math.addExact(total, take.length()) }
        if (!recoveryHasRoom(directory.usableSpace, bytes)) {
            Log.w(TAG, "Recording recovery deferred until storage is free: $directory needs $bytes B")
            return
        }
        RecordingSessionMuxer.publishSession(context, takes, displayName, location)
            .onSuccess { clips ->
                if (directory.deleteRecursively()) RecordingWorkspace.clearSessionMarkers(context, directory)
                for ((name, uri) in clips) {
                    DiveLog.i(TAG, "Recovered recording $name published to ${location.relativePath}: $uri")
                }
            }
            .onFailure { error -> Log.e(TAG, "Recording recovery could not publish; retained $directory", error) }
    }

    private fun recoverTake(context: Context, take: File, location: RecordingSaveLocation) {
        if (!take.isFile) return
        if (take.name.endsWith(DISCARD_MARKER_FILE)) {
            // A Delete marker whose take already moved to its (discarded) session.
            if (!File(take.path.removeSuffix(DISCARD_MARKER_FILE)).exists()) take.delete()
            return
        }
        val marker = File(take.path + DISCARD_MARKER_FILE)
        if (marker.exists() || RecordingWorkspace.isMarkedDiscarded(context, take)) {
            // The diver deleted this take while it finalized and the app stopped before it moved.
            take.delete()
            marker.delete()
            RecordingWorkspace.clearDiscarded(context, take)
            DiveLog.i(TAG, "Removed a deleted take left in the workspace: $take")
            return
        }
        if (!take.holdsEncodedMedia()) {
            take.delete() // an armed recorder file that never started
            return
        }
        val displayName = "DiveControl_${take.lastModified()}.mp4"
        if (isPublished(context, displayName)) {
            take.delete()
            return
        }
        if (!RecordingWorkspace.isShared(take) && !recoveryHasRoom(take.usableSpace, take.length())) {
            Log.w(TAG, "Recording recovery deferred until storage is free: $take")
            return
        }
        RecordingSessionMuxer.publishPreparedFile(context, take, displayName, location)
            .onSuccess { uri ->
                take.delete()
                DiveLog.i(TAG, "Recovered recording $displayName published to ${location.relativePath}: $uri")
            }
            .onFailure { error -> Log.e(TAG, "Recording recovery could not publish; retained $take", error) }
    }

    private fun isPublished(context: Context, displayName: String): Boolean =
        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Video.Media._ID),
            "${MediaStore.Video.Media.DISPLAY_NAME}=?",
            arrayOf(displayName),
            null,
        )?.use { cursor -> cursor.count > 0 } ?: false
}

/** A session the user deleted: renamed with [DISCARDED_SESSION_PREFIX] or marked with [DISCARD_MARKER_FILE]. */
internal fun isDiscardedSession(directory: File): Boolean =
    directory.name.startsWith(DISCARDED_SESSION_PREFIX) || File(directory, DISCARD_MARKER_FILE).exists()

/** At most 9 digits, so the index always fits an Int. */
private val TAKE_FILE_NAME = Regex("""segment-(\d{1,9})(-retimed)?\.mp4""")

/**
 * The takes to publish from an orphaned session, in recording order, or null when the directory
 * cannot be read. Per take the '-retimed' copy (the selected playback fps) wins once it finished
 * writing; otherwise the original, so a copy cut short by process death never replaces a
 * complete take. Takes that provably hold no frames are skipped.
 */
internal fun recoverableTakes(directory: File): List<File>? {
    val names = directory.list() ?: return null
    val variants = sortedMapOf<Int, Array<File?>>()
    for (name in names) {
        val match = TAKE_FILE_NAME.matchEntire(name) ?: continue
        val slot = variants.getOrPut(match.groupValues[1].toInt()) { arrayOfNulls(2) }
        slot[if (match.groupValues[2].isEmpty()) 0 else 1] = File(directory, name)
    }
    return variants.values.mapNotNull { (original, retimed) ->
        when {
            retimed != null && retimed.holdsIndexedMedia() -> retimed
            original != null && original.holdsEncodedMedia() -> original
            retimed != null && retimed.holdsEncodedMedia() -> retimed
            else -> null
        }
    }
}

/** session-<startedAt>-<nanoTime> becomes DiveControl_<startedAt>.mp4, the name it would have had. */
internal fun recoveredSessionDisplayName(directoryName: String, lastModifiedMs: Long): String {
    val startedAt = directoryName.removePrefix(RECORDING_SESSION_PREFIX).substringBefore('-').toLongOrNull()
        ?.takeIf { it > 0L } ?: lastModifiedMs
    return "DiveControl_$startedAt.mp4"
}
