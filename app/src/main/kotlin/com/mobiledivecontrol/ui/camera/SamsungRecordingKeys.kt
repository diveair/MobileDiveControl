package com.mobiledivecontrol.ui.camera

import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.util.Log

/**
 * What Samsung's camera HAL needs to be told about a stream that feeds the encoder directly; its
 * own camera sends the same three keys. From the two rate keys it paces the stream: without them an
 * S25 drops one or two frames a second at UHD 60 (measured 0.7-2.3 per second without, 0.1-0.15
 * with, the level of CameraX's GL route). The dynamic-range key makes it tune for HLG and deliver
 * HLG on the viewfinder stream too; without it the S25 hands an HLG session an 8-bit viewfinder.
 * Pinning the frame duration, the dynamic-range key alone and Samsung's parameter string were each
 * tried instead of the rate keys and change nothing.
 *
 * An SDR video at 60 fps declares itself the same way, with the dynamic range Samsung's camera
 * sends for SDR. The streams stay as they were and the HAL works less for them: at UHD 60 on an
 * S25 it used 161 % of a core in the viewfinder where it used 198 %, and 155 % while recording
 * where it used 195 %.
 *
 * They are session keys the HAL does not list for other apps, so CameraX cannot put them into the
 * session it creates: the camera service learns them from the first request and configures the
 * streams a second time (50-75 ms at camera start). From then on every request must repeat them; one
 * request without them makes the service rebuild the session again, about 0.4 s without frames.
 * [CameraControls.writeLook] therefore writes them for every request the app builds on that session.
 */
internal object SamsungRecordingKeys {
    private const val TAG = "SamsungRecordingKeys"
    private const val DR_MODE_SDR = 0
    private const val DR_MODE_HLG = 3
    private val maxFps = CaptureRequest.Key("samsung.android.control.recordingMaxFps", Int::class.javaObjectType)
    private val minFps = CaptureRequest.Key("samsung.android.control.recordingMinFps", Int::class.javaObjectType)
    private val drMode = CaptureRequest.Key("samsung.android.control.recordingDrMode", Int::class.javaObjectType)

    /** The vendor tags resolve only on Samsung phones; callers limit the route to tested models. */
    val available: Boolean = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    /** This firmware refused the keys: nothing writes them again and no new graph relies on them. */
    @Volatile
    var rejected = false
        private set

    /** Declares [recording] to the HAL. */
    fun write(sink: RequestSink, recording: SamsungRecording) {
        if (rejected) return
        try {
            sink.set(maxFps, recording.fps)
            sink.set(minFps, recording.fps)
            sink.set(drMode, if (recording.hlg) DR_MODE_HLG else DR_MODE_SDR)
        } catch (e: IllegalArgumentException) {
            // CameraX drops a key the camera does not know; the app's own requests then do the same.
            rejected = true
            Log.w(TAG, "Recording keys refused; requests go out without them", e)
        }
    }
}

/** A recording declared to Samsung's HAL: its one fixed rate, and HLG or else SDR. */
internal data class SamsungRecording(val fps: Int, val hlg: Boolean)
