package com.mobiledivecontrol.ui.camera

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Where CameraX takes stay until Save. On Android 11 and later this is DCIM/.DiveControl on the
 * gallery's own storage, so Save renames a finished clip onto its gallery entry instead of copying
 * it (RecordingSessionMuxer.publishPreparedFile). Android indexes nothing in a '.' folder, so no
 * gallery or backup sees a take before Save, and nothing there expires. MediaProvider dates a clip
 * by its file's creation: CameraX creates each take when it starts recording, while the prepared
 * and 8K recorders create theirs when they arm, possibly minutes earlier, so those keep the private
 * workspace and the copy. So do Android 10 and earlier, and a phone without a shared volume.
 *
 * Measured on the S25: a create, rename or delete in the shared folder costs about 2 ms through
 * MediaProvider, a listing about 6 ms, and each costs 20-45 us in private storage. So the main thread
 * never does one: session folders are created ahead on [io], and markers live in private storage.
 */
internal object RecordingWorkspace {
    private const val SHARED_DIRECTORY = "DCIM/.DiveControl"
    private const val MARKERS_DIRECTORY = "recording-markers"
    private const val DISCARD_PREFIX = "discard-"
    private const val PUBLISH_PREFIX = "publish-"
    private const val STARTED_PREFIX = "started-"

    /** Shared-storage file work that must stay off the main thread, in submission order. */
    val io: ExecutorService = Executors.newSingleThreadExecutor { task -> Thread(task, "DiveWorkspaceIo") }

    /** Decided once per process, so a take and the session it moves into share one mount. */
    @Suppress("DEPRECATION")
    private val shared: File? by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@lazy null
        if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) return@lazy null
        File(Environment.getExternalStorageDirectory(), SHARED_DIRECTORY)
            .takeIf { root -> (root.isDirectory || root.mkdirs()) && root.canWrite() }
    }
    private val claimed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var spareSession: Future<File>? = null

    fun root(context: Context): File = shared ?: context.noBackupFilesDir

    /** Every root that can hold takes; recovery reads both. */
    fun roots(context: Context): List<File> = listOfNotNull(shared, context.noBackupFilesDir).distinct()

    /** True for a file in the shared workspace, which Save renames instead of copying. */
    fun isShared(file: File): Boolean = shared?.let { root -> file.path.startsWith(root.path + File.separator) } == true

    /** Marks a take or session folder as this process's before it exists, so recovery skips it. */
    fun claim(file: File): File = file.also { claimed += it.path }

    fun isClaimed(file: File): Boolean = file.path in claimed || file.parentFile?.path in claimed

    fun isClaimedName(name: String): Boolean = claimed.any { path -> path.endsWith(File.separator + name) }

    /** Creates the next session folder ahead on [io]. */
    @Synchronized
    fun requestSession(context: Context) {
        if (spareSession != null) return
        val app = context.applicationContext
        spareSession = io.submit(Callable {
            claim(File(root(app), "$RECORDING_SEGMENTS_DIRECTORY/$RECORDING_SESSION_PREFIX${System.currentTimeMillis()}-${System.nanoTime()}"))
                .also { check(it.mkdirs() || it.isDirectory) { "Could not create $it" } }
        })
    }

    /**
     * The session folder created ahead, for a recording that started at [startedAt] (recorded in a
     * private marker on [io], so recovery names the clip as Save would), or null when none is ready.
     */
    fun nextSession(context: Context, startedAt: Long): File? {
        val pending = synchronized(this) { spareSession.also { spareSession = null } }
        requestSession(context)
        val directory = pending?.takeIf { it.isDone }?.let { runCatching { it.get() }.getOrNull() } ?: return null
        val marker = File(markers(context), STARTED_PREFIX + directory.name)
        io.execute { runCatching { marker.parentFile?.mkdirs(); marker.writeText(startedAt.toString()) } }
        return directory
    }

    /** The start time [nextSession] recorded for [directory]. */
    fun startedAt(context: Context, directory: File): Long? =
        runCatching { File(markers(context), STARTED_PREFIX + directory.name).readText().trim().toLong() }.getOrNull()

    /** A finished session's markers. */
    fun clearSessionMarkers(context: Context, directory: File) {
        File(markers(context), STARTED_PREFIX + directory.name).delete()
        clearDiscarded(context, directory)
    }

    // Markers are private files: cheap on main, and Android refuses non-video files in DCIM.
    fun markers(context: Context): File = File(context.noBackupFilesDir, MARKERS_DIRECTORY)

    private fun discardMarker(context: Context, item: File) = File(markers(context), DISCARD_PREFIX + item.name)

    /** A Delete that survives process death: recovery deletes [item] and never publishes it. */
    fun markDiscarded(context: Context, item: File): Boolean = runCatching {
        val marker = discardMarker(context, item)
        marker.parentFile?.mkdirs()
        marker.createNewFile() || marker.isFile
    }.getOrDefault(false)

    fun isMarkedDiscarded(context: Context, item: File): Boolean = discardMarker(context, item).isFile

    fun clearDiscarded(context: Context, item: File) {
        discardMarker(context, item).delete()
    }

    /** Names the session or take a discard or start marker was written for, or null for another marker. */
    fun markedName(marker: File): String? = listOf(DISCARD_PREFIX, STARTED_PREFIX)
        .firstOrNull { marker.name.startsWith(it) }?.let { marker.name.removePrefix(it) }

    /** Journals a zero-copy Save of gallery row [rowId]; it holds the take's path. */
    fun publishMarker(context: Context, rowId: Long): File = File(markers(context), "$PUBLISH_PREFIX$rowId")

    fun publishedRow(marker: File): Long? = marker.name.takeIf { it.startsWith(PUBLISH_PREFIX) }?.removePrefix(PUBLISH_PREFIX)?.toLongOrNull()
}
