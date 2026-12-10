package com.mobiledivecontrol.ui.camera

import android.content.Context
import android.os.Build
import java.io.File

/**
 * CameraX 1.7 sends every non-SDR VideoCapture on Galaxy S25/S26/Fold7 through its GL node
 * (HdrRepeatingRequestFailureQuirk, b/403450605): on those phones a 4:3 Preview beside a 16:9 HDR
 * VideoCapture makes the repeating request fail, and preview and video both stop. The node costs a
 * full-frame GPU copy plus an RGBA-to-YUV conversion in the codec for every UHD frame (about 1 W
 * of 5.6 W while recording UHD 60 HDR on an S25). On the S25 firmware tested, an uncropped 16:9 HLG
 * video recorded straight into the encoder beside both its 16:9 and its 4:3 Preview (UHD 60, UHD 30,
 * FHD 60), so those graphs leave the node; the controller's stall check returns a firmware that
 * does fail to the node for good. Pure decisions; Android objects stay in the caller.
 */
internal object DirectHdrPolicy {
    /**
     * True for the graph shape that is safe without CameraX's GL node, on a phone allowed to use it.
     * HLG is the one HDR format measured this way and the one Samsung's recording keys declare here.
     */
    fun directShape(allowed: Boolean, hlg10: Boolean, uncropped16x9Video: Boolean): Boolean =
        allowed && hlg10 && uncropped16x9Video

    /**
     * The recording rate of a graph that records straight into the encoder, or null to keep CameraX's
     * GL node. Samsung's HAL paces an encoder-fed stream from its recording keys (without them it
     * drops one or two frames a second), so the direct route needs one fixed rate to declare.
     */
    fun directRecordingFps(shape: Boolean, fps: Int?, variableRate: Boolean): Int? =
        fps?.takeIf { shape && !variableRate && it > 0 }

    /** The one SDR rate whose declaration to Samsung's HAL was measured (SamsungRecordingKeys). */
    const val DECLARED_SDR_FPS = 60

    /**
     * The rate an SDR graph declares to Samsung's HAL, or null to leave it undeclared as before.
     * Only the measured graph declares: an uncropped 16:9 video at [DECLARED_SDR_FPS], stabilization
     * off, at one fixed rate.
     */
    fun declaredSdrFps(
        allowed: Boolean,
        sdr: Boolean,
        uncropped16x9Video: Boolean,
        stabilized: Boolean,
        fps: Int?,
        variableRate: Boolean,
    ): Int? = fps?.takeIf {
        allowed && sdr && uncropped16x9Video && !stabilized && !variableRate && it == DECLARED_SDR_FPS
    }

    /** Times are elapsedRealtime milliseconds; a missing heartbeat (0) counts as stale. */
    fun heartbeatStale(heartbeatAtMs: Long, nowMs: Long, freshMs: Long): Boolean =
        heartbeatAtMs <= 0L || nowMs - heartbeatAtMs >= freshMs

    /**
     * True when a take has produced no encoded frame and the live preview has no fresh frame either:
     * the camera itself has stopped, which is the failure the workaround prevents. A take whose
     * encoder is merely slow keeps a fresh preview and is never touched.
     */
    fun takeStalled(frameSeen: Boolean, heartbeatAtMs: Long, nowMs: Long, freshMs: Long): Boolean =
        !frameSeen && heartbeatStale(heartbeatAtMs, nowMs, freshMs)
}

/**
 * Remembers, per firmware build, that direct HDR failed so the diver never meets it twice. A private
 * marker file holding the build fingerprint (an update gets a fresh trial), read once per process and
 * only for a graph that would record direct: no other graph or build touches storage. Main thread.
 */
internal class DirectHdrFirmwareStore(context: Context) {
    private val appContext = context.applicationContext
    private val marker by lazy { File(appContext.noBackupFilesDir, "direct-hdr-failed") }
    private var known: Boolean? = null

    fun failed(): Boolean = known
        ?: runCatching { marker.isFile && marker.readText() == Build.FINGERPRINT }.getOrDefault(false).also { known = it }

    /** Returns true only when this call recorded a new failure. */
    fun markFailed(): Boolean {
        if (failed()) return false
        known = true
        runCatching { marker.writeText(Build.FINGERPRINT) }
        return true
    }
}
