package com.mobiledivecontrol.ui.camera

import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean

internal const val PREVIEW_RESUME_SURFACE_GRACE_MS = 8_000L
internal const val PREVIEW_BIND_SETTLE_GRACE_MS = 4_000L

internal enum class PreviewRecoveryDecision {
    Healthy,
    Wait,
    Rebind,
}

/**
 * A frame is healthy only when it reached the active PreviewView consumer.
 *
 * eglSwapBuffers can keep succeeding against a stale SurfaceOutput after CameraX has detached
 * that output from PreviewView. Conversely PreviewView's STREAMING state does not prove that a
 * CameraEffect is still swapping. Requiring both signals closes both false-positive paths.
 */
internal fun previewPresentationHealthy(
    previewStreaming: Boolean,
    effectProcessorPresent: Boolean,
    effectHeartbeatFresh: Boolean,
): Boolean = previewStreaming && (!effectProcessorPresent || effectHeartbeatFresh)

/**
 * Decides whether a post-resume preview check may tear down the camera graph.
 *
 * PreviewView restores its Surface asynchronously. During that interval the camera can already
 * be open while the GL output heartbeat is still stale. Unbinding in that state cancels the new
 * downstream SurfaceRequest and strands the camera on an upstream surface with no display target.
 */
internal fun previewRecoveryDecision(
    cameraPresent: Boolean,
    heartbeatFresh: Boolean,
    previewAttached: Boolean,
    elapsedSinceResumeMs: Long,
    elapsedSinceBindMs: Long,
    resumeSurfaceGraceMs: Long = PREVIEW_RESUME_SURFACE_GRACE_MS,
    bindSettleGraceMs: Long = PREVIEW_BIND_SETTLE_GRACE_MS,
): PreviewRecoveryDecision = when {
    cameraPresent && heartbeatFresh -> PreviewRecoveryDecision.Healthy
    !previewAttached -> PreviewRecoveryDecision.Wait
    cameraPresent && elapsedSinceBindMs in 0 until bindSettleGraceMs ->
        PreviewRecoveryDecision.Wait
    cameraPresent && elapsedSinceResumeMs < resumeSurfaceGraceMs ->
        PreviewRecoveryDecision.Wait
    else -> PreviewRecoveryDecision.Rebind
}

/**
 * CameraX feeds PreviewView's SurfaceView (PERFORMANCE) so HWUI does not recomposite the window
 * for every camera frame. A TextureView stays only where it is load-bearing: Samsung's bokeh
 * extension (its compass gesture samples the displayed texture) and a graph armed for the
 * detached recorder, whose COMPATIBLE host must not be swapped at the handoff.
 * Below API 34 only the dedicated UHD 60 fps Video/Pro Video graph uses the SurfaceView, as it
 * always has, and bindCamera keeps its GL effect there. Every other graph keeps the TextureView
 * it always had: the wider SurfaceView path has been measured only on current Android.
 */
internal fun cameraXPreviewUsesSurfaceView(
    vendorPortrait: Boolean,
    detachedRecorderArmed: Boolean,
    dedicatedVideoPreview: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Boolean = !vendorPortrait && !detachedRecorderArmed &&
    (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE || dedicatedVideoPreview)

/**
 * First-frame signal for a direct (no CameraEffect) SurfaceView preview, driven by the Camera2
 * session callback. A frame whose buffer was lost never reached the display, so it cannot end
 * the transition cover; the next completed frame does. Fires at most once per camera session
 * ([rearm] starts the next one). Safe across the camera-pipe executor and the main-thread
 * focus-request callbacks.
 */
internal class FirstPresentedFrameGate {
    private val presented = AtomicBoolean(false)
    @Volatile private var bufferLost = false

    fun onBufferLost() {
        if (!presented.get()) bufferLost = true
    }

    /** Returns true exactly once per arm: for the first completed frame not preceded by a lost buffer. */
    fun onCompleted(): Boolean {
        if (presented.get()) return false
        if (bufferLost) {
            bufferLost = false
            return false
        }
        return presented.compareAndSet(false, true)
    }

    /** A new camera session: its first completed frame may fire again. */
    fun rearm() {
        bufferLost = false
        presented.set(false)
    }
}
