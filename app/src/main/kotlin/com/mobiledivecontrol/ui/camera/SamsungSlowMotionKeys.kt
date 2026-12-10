package com.mobiledivecontrol.ui.camera

import android.hardware.camera2.CaptureRequest
import android.util.Log

/**
 * Declares a constrained high-speed session to Samsung's HAL with the keys its own camera sends
 * for slow motion. Left undeclared, a Galaxy S25 keeps the ultrawide (camera ID 2, the 0.6 lens)
 * in its full-size sensor mode, which stops at 60 fps: the session was accepted at 120 or 240 fps,
 * delivered 60, and was saved as a clip only twice as slow as real time. Declared with Samsung's
 * slow-motion shooting mode, the HAL selects its slow-motion sensor modes: measured 240.2 fps and,
 * in a dim room, 117.3 fps at 120 on that lens (Samsung's camera recorded 116 to 118 there). On
 * the 1x lens an undeclared 240 fps session lost four frames at a time, several times a second
 * (224 to 236 fps); with the shooting mode it delivered 239.7 fps with none missing once it had
 * started.
 *
 * The shooting mode has a price: in it the HAL runs no continuous autofocus for another app. At
 * 240 fps continuous autofocus reported a scan that never ended with the lens parked at its far
 * end, and after a manual distance the lens stayed where that distance had left it. A single
 * autofocus run (AF_MODE_AUTO with a trigger) still moved the lens there and held it, sharp, with
 * no frame lost. Without the shooting mode continuous autofocus worked, and the 1x lens lost 3 to
 * 10 % of its frames at 240 fps in thirty-second takes (0.05 to 1.3 % above zoom 1.0).
 * So a camera whose lens cannot focus always gets the shooting mode, and one that focuses gets it
 * at 240 fps ([SamsungSlowMotionPolicy.slowMotionShootingMode]), where the recorder then focuses
 * with single runs of its own (PreparedCamera2Recorder.focusesOnRequest). Below that rate a camera
 * that focuses gets the other keys alone and keeps the HAL's continuous autofocus.
 *
 * The HAL does not list these keys for other apps, so they travel as session parameters. The
 * streams are then configured once, where an undeclared session configured them a second time
 * after its first request: the first frame came 233-297 ms after the camera opened, where it took
 * 390-466 ms. Every request repeats the keys; one without them would make the camera service
 * rebuild the session.
 *
 * In this mode the HAL also reads the zoom from Samsung's own key. On the logical rear camera a
 * request whose standard zoom ratio differed from that key failed (camera error 4), so each
 * request carries both, equal; the HAL then cropped as asked from 1.0 to 10.0.
 */
internal object SamsungSlowMotionKeys {
    private const val TAG = "SamsungSlowMotionKeys"
    /** Samsung's shooting mode for slow motion (the S24 route in SamsungUhdSlowMotion sends it too). */
    private const val SHOOTING_MODE_SLOW_MOTION = 13
    private fun int(name: String) = CaptureRequest.Key(name, Int::class.javaObjectType)
    private val shootingMode = int("samsung.android.control.shootingMode")
    private val minFps = int("samsung.android.control.recordingMinFps")
    private val maxFps = int("samsung.android.control.recordingMaxFps")
    /** Keys Samsung's camera sends as zero in this session; the route was measured with them set. */
    private val zeroed = listOf(
        int("samsung.android.control.recordingDrMode"),
        int("samsung.android.control.cameraClient"),
        int("samsung.android.control.ssmShotMode"),
        int("samsung.android.control.recordingExtraMode"),
        int("samsung.android.sensor.streamType"),
        int("samsung.android.control.adaptivePixelMode"),
    )
    private val softwareStabilization =
        CaptureRequest.Key("samsung.android.control.swVideoStabilization", Byte::class.javaObjectType)
    private val qualityPolicy =
        CaptureRequest.Key("samsung.android.control.specialImageQualityPolicy", Long::class.javaObjectType)
    private val zoomRatio = CaptureRequest.Key("samsung.android.scaler.zoomRatio", Float::class.javaObjectType)

    /** This firmware refused the keys: sessions go on undeclared, as they were before. */
    @Volatile
    var rejected = false
        private set

    /**
     * Declares a session whose source rate is [fps]; [slowMotionMode] adds Samsung's slow-motion
     * shooting mode. [zoom] is the zoom ratio of the request the keys join; the session parameters
     * carry none.
     */
    fun write(builder: CaptureRequest.Builder, fps: Int, slowMotionMode: Boolean, zoom: Float? = null) {
        if (rejected) return
        try {
            if (zoom != null) builder.set(zoomRatio, zoom)
            if (slowMotionMode) builder.set(shootingMode, SHOOTING_MODE_SLOW_MOTION)
            builder.set(minFps, fps)
            builder.set(maxFps, fps)
            for (key in zeroed) builder.set(key, 0)
            builder.set(softwareStabilization, 0.toByte())
            builder.set(qualityPolicy, 0L)
        } catch (e: IllegalArgumentException) {
            rejected = true
            Log.w(TAG, "Slow-motion keys refused; the session goes on undeclared", e)
        }
    }
}

/** Which sessions [SamsungSlowMotionKeys] declares. Pure, so it is tested off the phone. */
internal object SamsungSlowMotionPolicy {
    /** The slowest rate a constrained session records. */
    const val MIN_FPS = 100
    /** From this rate a lens that focuses loses frames without Samsung's slow-motion shooting mode. */
    const val FOCUSING_LENS_SHOOTING_MODE_FPS = 240

    /** The Galaxy S25, the one phone family the declaration was measured on, at a constrained session's rates. */
    fun declares(manufacturer: String, model: String, highSpeedFps: Int?): Boolean =
        (highSpeedFps ?: 0) >= MIN_FPS && manufacturer.equals("samsung", ignoreCase = true) &&
            model.startsWith("SM-S931", ignoreCase = true)

    /**
     * Whether a session at [highSpeedFps] honours manual ISO, shutter, focus and white balance.
     * Android lets a camera run all three automatically in a constrained session; the declared
     * sessions of the Galaxy S25 were measured to follow the request instead.
     */
    fun manualControls(manufacturer: String, model: String, highSpeedFps: Int?): Boolean =
        declares(manufacturer, model, highSpeedFps)

    /**
     * Whether a declared session also names Samsung's slow-motion shooting mode. In that mode the
     * HAL runs no continuous autofocus, so a lens that cannot focus always gets it and one that
     * focuses gets it only from [FOCUSING_LENS_SHOOTING_MODE_FPS], where it lost frames without
     * the mode; the recorder then focuses that lens with single autofocus runs. Manual exposure,
     * white balance and focus were measured to be honoured with and without the mode.
     */
    fun slowMotionShootingMode(manufacturer: String, model: String, highSpeedFps: Int?, lensFocuses: Boolean): Boolean =
        declares(manufacturer, model, highSpeedFps) &&
            (!lensFocuses || (highSpeedFps ?: 0) >= FOCUSING_LENS_SHOOTING_MODE_FPS)

    /**
     * Where the lens waits before a single autofocus run, in dioptres, or null to run from where it
     * is. Manual focus reaches nearer than autofocus ([nearLimit] and past it), and a run started
     * there measures nothing in dim light: the phone reports a lock at the near limit and the
     * picture stays blurred. Such a run starts from the last autofocus distance instead, or from
     * the middle of the range when none is known.
     */
    fun autofocusStartDiopters(lens: Float?, lastAutofocus: Float?, nearLimit: Float?): Float? {
        val limit = nearLimit?.takeIf { it > 0f && it < Float.POSITIVE_INFINITY } ?: return null
        if (lens == null || lens < limit) return null
        return lastAutofocus?.takeIf { it >= 0f && it < limit } ?: limit / 2f
    }
}
