package com.mobiledivecontrol.ui.camera

import com.mobiledivecontrol.DiveLog
import android.content.Context
import android.content.Intent
import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.CamcorderProfile
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.MediaActionSound
import android.net.Uri
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.RggbChannelVector
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.util.Rational
import android.widget.Toast
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.AspectRatio
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.DiveRecorderEncoder
import androidx.camera.video.GroupableFeatures
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.ExperimentalMimeTypeApi
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.mobiledivecontrol.core.CameraCapabilities
import com.mobiledivecontrol.core.CameraCaptureType
import com.mobiledivecontrol.core.CameraCatalog
import com.mobiledivecontrol.core.CameraModeId
import com.mobiledivecontrol.core.CameraCommand
import com.mobiledivecontrol.core.CameraState
import com.mobiledivecontrol.core.CameraSettingSpec
import com.mobiledivecontrol.core.AutofocusHoldPolicy
import com.mobiledivecontrol.core.FocusCurveMode
import com.mobiledivecontrol.core.SamsungLogProfile
import com.mobiledivecontrol.core.UnderwaterFrameObservation
import com.mobiledivecontrol.core.UnderwaterWhiteBalanceEstimator
import com.mobiledivecontrol.core.UnderwaterWhiteBalanceInput
import com.mobiledivecontrol.core.UnderwaterWhiteBalanceSolution
import com.mobiledivecontrol.core.WhiteBalanceChromaticity
import com.mobiledivecontrol.ui.components.depthMetersFromPressure
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.atan
import kotlin.math.roundToInt
import kotlin.math.sqrt
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Samsung Food's relative cool/warm dial, mapped onto the app's calibrated Kelvin renderer. */
internal fun foodColourTemperatureKelvin(value: String?): Int? = value
    ?.removePrefix("+")
    ?.toIntOrNull()
    ?.coerceIn(-4, 4)
    ?.let { level -> 5_000 + level * 450 }

/** Aqua tone is a deliberately small signed Duv trim around the live underwater estimate. */
internal fun aquaToneDuv(value: String?): Double = value
    ?.removePrefix("+")
    ?.toIntOrNull()
    ?.coerceIn(-4, 4)
    ?.times(0.0015)
    ?: 0.0

internal fun hyperlapseRecordingLimitMillis(value: String?): Long? = value
    ?.removeSuffix("m")
    ?.removeSuffix("s") // legacy builds persisted the same numeric choices with the wrong unit
    ?.toLongOrNull()
    ?.takeIf { it in 1..300 }
    ?.times(60_000L)

/**
 * Samsung's recording-motion-speed result reports 100 when Auto should use the 45x night
 * cadence. Value 98 is the night-auto request sent to the HAL, not the suggestion returned by it.
 */
internal fun hyperlapseAutoUsesNightCadence(suggestedMotionSpeedMode: Int?): Boolean =
    suggestedMotionSpeedMode == 100

internal fun proVideoPlaybackFrameRate(value: String?): Double =
    CameraCatalog.playbackFrameRateFps(value)
        ?.takeIf { it.isFinite() && it > 0.0 }
        ?: 30.0

internal fun playbackTimestampScale(playbackFrameRate: Double): Double =
    playbackFrameRate.roundToInt().toDouble() / playbackFrameRate

internal fun captureToPlaybackTimestampScale(captureFrameRate: Int, playbackFrameRate: Double): Double =
    captureFrameRate.toDouble() / playbackFrameRate

internal enum class StillCaptureOutput {
    Jpeg,
    Raw,
    RawJpeg,
    UltraHdrJpeg,
}

/**
 * A model's photo size-class table bounds what is offered, but it must never leave a lens that
 * has native stills with nothing to shoot: then its largest native size stays (legacy behaviour).
 */
internal fun <T> photoClassesWithinProfile(
    classes: Map<String, T>,
    largest: Pair<String, T>,
    allowed: (String) -> Boolean,
): Map<String, T> = classes.filterKeys(allowed).ifEmpty { mapOf(largest) }

internal fun stillCaptureOutput(value: String?): StillCaptureOutput = when (value) {
    "RAW" -> StillCaptureOutput.Raw
    "RAW + JPEG" -> StillCaptureOutput.RawJpeg
    "Ultra HDR JPEG" -> StillCaptureOutput.UltraHdrJpeg
    else -> StillCaptureOutput.Jpeg
}

/** The camera can round a JPEG crop to its block alignment. Keep the closest advertised height. */
internal fun nativeJpegCropHeight(width: Int, aspect: Double, heightsAtWidth: List<Int>): Int? {
    if (width <= 0 || aspect <= 0.0 || !aspect.isFinite()) return null
    val expected = width / aspect
    return heightsAtWidth.minByOrNull { kotlin.math.abs(it - expected) }
        ?.takeIf { it > 0 && kotlin.math.abs(it - expected) <= 8.0 }
}

internal fun imageCaptureOutputFormat(value: String?): Int = when (stillCaptureOutput(value)) {
    StillCaptureOutput.Raw -> ImageCapture.OUTPUT_FORMAT_RAW
    StillCaptureOutput.RawJpeg -> ImageCapture.OUTPUT_FORMAT_RAW_JPEG
    StillCaptureOutput.UltraHdrJpeg -> ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR
    StillCaptureOutput.Jpeg -> ImageCapture.OUTPUT_FORMAT_JPEG
}

internal fun imageCaptureOutputFormat(output: StillCaptureOutput): Int = when (output) {
    StillCaptureOutput.Raw -> ImageCapture.OUTPUT_FORMAT_RAW
    StillCaptureOutput.RawJpeg -> ImageCapture.OUTPUT_FORMAT_RAW_JPEG
    StillCaptureOutput.UltraHdrJpeg -> ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR
    StillCaptureOutput.Jpeg -> ImageCapture.OUTPUT_FORMAT_JPEG
}

/**
 * Keep the requested still output ready between shots. Only shader-assisted previews need
 * the JPEG transaction fallback: CameraX rejects RAW/Ultra HDR together with CameraEffect.
 */
internal fun livePreviewCaptureOutput(
    requested: StillCaptureOutput,
    previewAssistanceRequired: Boolean = false,
): StillCaptureOutput = if (previewAssistanceRequired) StillCaptureOutput.Jpeg else requested

internal fun requiresDetachedStillCapture(requested: StillCaptureOutput): Boolean =
    requested != StillCaptureOutput.Jpeg

/**
 * Whether a CameraX graph keeps the GL preview effect. Modes with a live Focus Assist or
 * Exposure display setting keep it so toggling an assist stays an instant uniform flip, and
 * Portrait/Portrait Video draw their shader through it. A SurfaceView keeps it in every mode:
 * the display hardware does not scan out the camera's rotated YUV buffer, so SurfaceFlinger would
 * composite a directly fed SurfaceView on the GPU every frame, while the effect's upright RGBA
 * output is scanned out as is (on the S25 that costs less CPU and GPU in every direct mode). On a
 * TextureView, Food, Night, Panorama and Video up to 30 fps expose no live shader control, so the
 * effect would only copy every frame: they feed PreviewView directly. Video above 30 fps keeps
 * it everywhere, because it presents the viewfinder at half rate while thermally Reduced.
 */
internal fun previewShaderRequired(
    mode: CameraModeId,
    exposesAssistSetting: Boolean,
    captureFps: Int,
    surfaceViewPreview: Boolean,
): Boolean = surfaceViewPreview || when (mode) {
    CameraModeId.Food, CameraModeId.Night, CameraModeId.Panorama -> exposesAssistSetting
    CameraModeId.Video -> exposesAssistSetting || captureFps > 30
    else -> true
}

/**
 * A one-shot AF_TRIGGER_START ends in FOCUSED_LOCKED or NOT_FOCUSED_LOCKED, and both hold the
 * lens (the 0c03f39 contract). The S25 answers START from PASSIVE_FOCUSED with
 * NOT_FOCUSED_LOCKED, so treating that state as a failed lock released it and focus never held.
 */
internal fun afLockConfirmedByHal(state: Int?): Boolean =
    state == CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED ||
        state == CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED

/** START is due once CAF reports a settled plane, or when the settle window times out in any AF state. */
internal fun afLockStartDue(state: Int?, settleTimedOut: Boolean): Boolean =
    settleTimedOut || state == CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED

/**
 * Samsung's runningPhysicalId vendor result is an internal sensor identifier (for example 58),
 * not the public Camera2 physical ID (for example 2). Validate an optical route with the public
 * focal-length result instead; that value is in the same unit and namespace as discovery.
 */
internal fun cameraFocalLengthMatches(
    expectedMm: Float?,
    actualMm: Float?,
    toleranceMm: Float = 0.05f,
): Boolean = expectedMm == null || actualMm == null || abs(expectedMm - actualMm) <= toleranceMm

/**
 * Direct Camera2 recording owns exceptional stream sizes only while the shutter is active.
 * Keeping CameraX's idle graph at a widely-supported FHD size avoids asking Samsung's HAL to
 * configure an ordinary preview/video session for constrained-only sizes such as 1920x824 or
 * silently map its public "highest" quality to UHD while the UI says 8K.
 */
internal fun previewBindingResolution(
    selectedResolution: String?,
    directCamera2Armed: Boolean,
): String? = if (directCamera2Armed) "FHD" else selectedResolution

/** Compare the encoded frame with the requested quality after the same centre crop as CameraX. */
internal fun boundVideoSizeSatisfiesRequest(
    requestedWidth: Int, requestedHeight: Int, actualWidth: Int, actualHeight: Int, viewportRatio: Double?,
): Boolean {
    val width = maxOf(requestedWidth, requestedHeight)
    val height = minOf(requestedWidth, requestedHeight)
    val actualLong = maxOf(actualWidth, actualHeight)
    val actualShort = minOf(actualWidth, actualHeight)
    if (actualLong >= width && actualShort >= height) return true
    if (viewportRatio == null || !viewportRatio.isFinite() || viewportRatio <= 0.0 || height <= 0) return false
    val ratio = maxOf(viewportRatio, 1.0 / viewportRatio)
    // Only the cropped dimension can shrink. Allow the encoder to round it down to an even pixel.
    return if (ratio > width.toDouble() / height) {
        actualLong >= width && actualShort >= (width / ratio).toInt() / 2 * 2
    } else {
        actualShort >= height && actualLong >= (height * ratio).toInt() / 2 * 2
    }
}

/** Direct capture swaps sessions at record time; its idle CameraX preview remains a stable 30 fps. */
internal fun previewFrameRateRequestFps(
    selectedCaptureFps: Int?,
    directCamera2Armed: Boolean,
): Int? = if (directCamera2Armed) 30 else selectedCaptureFps

/** Playback speed changes only timestamps and must never tear down a healthy camera session. */
internal fun previewFrameRateSessionKey(
    frameRateValue: String?,
    directCamera2Armed: Boolean,
): String? = if (directCamera2Armed) {
    "stable-direct-camera2-preview"
} else {
    CameraCatalog.captureFrameRateFps(frameRateValue)?.let { "${it}fps" }
}

/** The fields that require a different CameraX stream graph rather than a repeating request. */
internal data class CameraGraphKey(
    val lensFacing: Int,
    val cameraId: String?,
    val resolution: String?,
    val frameRate: String?,
    val lens: String?,
    val hdrLog: String?,
    /** Samsung applies EIS as a stream/session choice; changing it live can starve preview. */
    val stabilization: String?,
    val captureFormat: String?,
    val aspectRatio: String?,
    val mode: String,
)

/**
 * True only for CameraX's deterministic stream-combination rejection, which a later bind of the
 * same use-case shape will hit again. Transient, HDR-merge and physical-camera failures are not
 * memoized so they keep retrying the full graph.
 */
internal fun isDeterministicStreamCombinationRejection(message: String?): Boolean =
    message?.contains("No supported surface combination") == true

/**
 * Modes sharing the same use-case topology do not need to tear down a healthy camera session.
 * Their exposure, focus and colour choices are repeating requests applied by [applySessionState].
 */
internal fun cameraGraphClass(
    mode: com.mobiledivecontrol.core.CameraModeId,
    detachedVideoRecorderArmed: Boolean,
    maximumInformationLog: Boolean,
): String = when {
    mode == com.mobiledivecontrol.core.CameraModeId.Panorama -> "panorama"
    mode.captureType == CameraCaptureType.Photo -> "photo"
    detachedVideoRecorderArmed -> "detached-video"
    maximumInformationLog -> "maximum-information-video"
    else -> "video"
}

/**
 * Modes that require a stable, sensor-specific stream keep every use case physically pinned.
 * Ordinary autofocus modes use Samsung's logical router so optical transitions stay seamless.
 * Panorama is pinned because its large analysis stream and projection calibration must not be
 * migrated to another physical sensor by an in-place CONTROL_ZOOM_RATIO update.
 */
internal fun shouldPinPhysicalCameraStream(
    mode: com.mobiledivecontrol.core.CameraModeId,
    manualFocusRequested: Boolean,
): Boolean = manualFocusRequested || mode in setOf(
    com.mobiledivecontrol.core.CameraModeId.Pro,
    com.mobiledivecontrol.core.CameraModeId.ExpertRaw,
    com.mobiledivecontrol.core.CameraModeId.ProVideo,
    com.mobiledivecontrol.core.CameraModeId.Panorama,
)

/**
 * A failed bind temporarily leaves [CameraRuntimeController.camera] null. Compose continues to
 * deliver the latest UI state during that release window; those updates must not cancel the
 * owned release delay and call unbindAll() again. The retry reads [latestState], so a newer graph
 * request is coalesced into that retry instead of being lost.
 */
internal fun shouldDeferCameraBind(
    cameraPresent: Boolean,
    desired: CameraGraphKey,
    pending: CameraGraphKey?,
    exhausted: CameraGraphKey?,
): Boolean = !cameraPresent && (pending != null || desired == exhausted)

/** CameraX uses this message when its dynamic camera inventory is temporarily empty. */
internal fun isTransientCameraAvailabilityFailure(message: String?): Boolean {
    val detail = message.orEmpty()
    return detail.contains("No available camera can be found", ignoreCase = true) ||
        detail.contains("ERROR_CAMERA_IN_USE", ignoreCase = true) ||
        detail.contains("CAMERA_IN_USE", ignoreCase = true)
}

/**
 * `Cams:0` is not a bad stream combination: CameraX 1.5 removed every Camera2CameraImpl after
 * Samsung's HAL reported a device/in-use error. Retrying the same provider can never succeed;
 * its inventory has to be rebuilt once CameraManager says the logical device is available.
 */
internal fun cameraProviderInventoryWasLost(message: String?): Boolean {
    val detail = message.orEmpty()
    return detail.contains("No available camera can be found", ignoreCase = true) &&
        Regex("Cams\\s*:\\s*0", RegexOption.IGNORE_CASE).containsMatchIn(detail)
}

internal fun shouldRebuildProviderAtGraphReleaseFallback(
    releasedCameraId: String?,
    cameraReleaseConfirmed: Boolean,
): Boolean = releasedCameraId != null && !cameraReleaseConfirmed

/**
 * One process-wide looper thread for every CameraX [Recorder] and its [VideoRecordEvent]s.
 * Recorder configures its MediaCodecs on this executor; MediaCodec.setCallback() without a
 * Handler delivers to the configuring thread's Looper, else the main Looper, so a looper-backed
 * executor keeps ~150 codec callbacks/s and the per-frame Status events off the main thread.
 * Created lazily and never quit: a bound Recorder may outlive any one controller.
 */
private val cameraXRecorderExecutor: Executor by lazy {
    val handler = Handler(HandlerThread("CameraX-Recorder").apply { start() }.looper)
    Executor { handler.post(it) }
}

internal const val CAMERA_GRAPH_POST_PRESENT_SETTLE_MS = 100L
internal const val CAMERA_GRAPH_REQUEST_DEBOUNCE_MS = 120L
/** Longest wait for a prepared session's first frame before it may be closed anyway. */
internal const val PREPARED_FIRST_FRAME_WAIT_MS = 2_000L
internal const val UHD_HIGH_RATE_HEVC_AUTO_BITRATE_BPS = 120_000_000

internal fun canReuseCameraDevice(releasedId: String?, requestedId: String?, previewDisconnected: Boolean): Boolean =
    previewDisconnected && releasedId != null && releasedId == requestedId

internal fun cameraGraphRequestQuietRemainingMs(
    latestRequestAtMs: Long,
    nowMs: Long,
    debounceRequired: Boolean = true,
): Long = if (!debounceRequired) {
    0L
} else {
    (CAMERA_GRAPH_REQUEST_DEBOUNCE_MS - (nowMs - latestRequestAtMs))
        .coerceAtLeast(0L)
}

/**
 * CameraX returns from bindToLifecycle before Samsung has necessarily opened/configured the
 * camera device. Replacing that graph again before its first presented frame can overlap rear ↔
 * front closes/opens and, more subtly, let the old PreviewView cancellation invalidate the new
 * graph's SurfaceRequest. Coalesce user-driven requests until the active binding presents. The
 * preview watchdog owns recovery for a graph that never presents, so navigation can never force
 * a second graph through a surface chain that is already known to be unhealthy.
 */
internal fun shouldDeferGraphTransitionUntilPresented(
    cameraPresent: Boolean,
    currentBindingGeneration: Long,
    lastDisplayedBindingGeneration: Long,
    elapsedSinceFirstPresentedMs: Long?,
): Boolean {
    if (!cameraPresent || currentBindingGeneration <= 0L) return false
    if (lastDisplayedBindingGeneration != currentBindingGeneration) {
        return true
    }
    return elapsedSinceFirstPresentedMs != null &&
        elapsedSinceFirstPresentedMs < CAMERA_GRAPH_POST_PRESENT_SETTLE_MS
}

/**
 * Still aspect ratios are an ImageCapture crop and can be changed on the bound use case. Video
 * aspect ratios select encoder surfaces, so those remain part of the stream-graph identity.
 */
internal fun cameraGraphAspectRatio(
    captureType: CameraCaptureType,
    aspectRatio: String?,
): String? = aspectRatio.takeIf { captureType == CameraCaptureType.Video }

@ExperimentalCamera2Interop
class CameraRuntimeController(
    private val context: Context,
) {
    companion object {
        private const val TAG = "DiveCameraCtrl"
        private val TORCH_VALUES = setOf("On", "Torch")
        /** Cinematic auto exposure keeps noise civil: ISO stops here, then the shutter opens. */
        private const val CINEMATIC_ISO_CEILING = 3200
        private const val HIGH_SPEED_FPS_MIN = 100
        private const val METADATA_SIDECAR_RELATIVE_PATH =
            "Download/Mobile Dive Control/Metadata/"
        private val recorderQualityLabels = listOf(
            Triple(Quality.SD, "SD 480p", GroupableFeatures.SD_RECORDING),
            Triple(Quality.HD, "HD 720p", GroupableFeatures.HD_RECORDING),
            Triple(Quality.FHD, "FHD", GroupableFeatures.FHD_RECORDING),
            Triple(Quality.UHD, "UHD 4K", GroupableFeatures.UHD_RECORDING),
        )
        /** Also bounds the viewfinder's resume cover, which normally lifts on the first frame. */
        internal const val RESUME_STREAM_CHECK_DELAY_MS = 2_500L
        private const val RESUME_STREAM_RETRY_MS = 500L
        private const val PREVIEW_HEARTBEAT_FRESH_MS = 2_000L
        private const val MAX_PREVIEW_RECOVERY_ATTEMPTS = 1
        /** A direct-HDR take with no encoded frame and no live preview frame this long after start has stalled. */
        private const val DIRECT_HDR_FIRST_FRAME_DEADLINE_MS = 3_000L
        /** Lab build only until the owner approves the direct HDR route for the regular app. */
        private val DIRECT_HDR_ALLOWED = com.mobiledivecontrol.BuildConfig.BUILD_TYPE == "depthLab"
        /** The one phone family whose 16:9 HLG video is measured safe without CameraX's node. */
        private val DIRECT_HDR_DEVICE = DIRECT_HDR_ALLOWED && SamsungRecordingKeys.available &&
            Build.MODEL.startsWith("SM-S931", ignoreCase = true)
        /**
         * The same lab build and phone family: an uncropped 16:9 SDR video at 60 fps with
         * stabilization off declares its rate to Samsung's HAL too, the one SDR setting where that
         * was measured. It costs what the HLG declaration costs: one more stream configuration
         * when the camera starts (56 ms there).
         */
        private val DECLARED_SDR_DEVICE = DIRECT_HDR_DEVICE
        /**
         * Lab build only until the owner approves it for the regular app: video auto exposure then
         * holds the selected capture rate, where the sensor ran at 60 fps whatever was selected.
         */
        private val CINEMATIC_FRAME_PIN = com.mobiledivecontrol.BuildConfig.BUILD_TYPE == "depthLab"
        /**
         * Lab build only until the owner approves it for the regular app, and only the phone family
         * it was measured on: native LOG with Samsung's own two streams (Config.leanNativeLog).
         */
        private val LEAN_NATIVE_LOG = com.mobiledivecontrol.BuildConfig.BUILD_TYPE == "depthLab" &&
            Build.MODEL.startsWith("SM-S931", ignoreCase = true)
        private const val CAMERA_GRAPH_POST_AVAILABLE_DELAY_MS = 75L
        private const val CAMERA_GRAPH_AVAILABILITY_FALLBACK_MS = 1_500L
        private const val CAMERA_BIND_RETRY_DELAY_MS = 350L
        private const val MAX_CAMERA_BIND_RETRY_ATTEMPTS = 3
        private const val CAMERA_UNAVAILABLE_POST_AVAILABLE_DELAY_MS = 150L
        private const val DEFAULT_HORIZONTAL_FOV_DEGREES = 70.0
        private const val PANORAMA_MAX_FRAMES = 40
        private const val PANORAMA_TOO_FAST_RADIANS_PER_SECOND = 1.25f
        private const val PANORAMA_THUMBNAIL_INTERVAL_MS = 100L
        private const val PANORAMA_LIVE_PREVIEW_WIDTH = 264
        private const val PANORAMA_LIVE_PREVIEW_STEP_RADIANS = 0.008726646f // 0.5 degree
        private const val PANORAMA_PROCESS_TIMEOUT_MS = 120_000L
        private val PANORAMA_CAPTURE_SIZE = Size(4000, 3000)
        private val PANORAMA_STORED_FRAME_SIZE = Size(4000, 3000)

        /** The native app's vendor "manual kelvin" AWB mode (AeAfController branch B). */
        /** XYZ (D65) to linear sRGB. */
        private val XYZ_TO_SRGB = arrayOf(
            doubleArrayOf(3.2404542, -1.5371385, -0.4985314),
            doubleArrayOf(-0.9692660, 1.8760108, 0.0415560),
            doubleArrayOf(0.0556434, -0.2040259, 1.0572252),
        )

        /** Bradford chromatic-adaptation matrix and its inverse. */
        private val BRADFORD = arrayOf(
            doubleArrayOf(0.8951, 0.2664, -0.1614),
            doubleArrayOf(-0.7502, 1.7135, 0.0367),
            doubleArrayOf(0.0389, -0.0685, 1.0296),
        )
        private val BRADFORD_INV = arrayOf(
            doubleArrayOf(0.9869929, -0.1470543, 0.1599627),
            doubleArrayOf(0.4323053, 0.5183603, 0.0492912),
            doubleArrayOf(-0.0085287, 0.0400428, 0.9684867),
        )

        /** The D65 white point in XYZ. */
        private val D65_WHITE = doubleArrayOf(0.95047, 1.0, 1.08883)

        /**
         * How far (kelvin) beyond harvested AWB data the manual dial may still play the
         * harvested curve before handing over to the calibrated pipeline. Wide enough to bridge
         * the estimate's wander, narrow enough that far extrapolation never fakes coverage.
         */
        /**
         * How far (mired) beyond the harvested span the AWB-curve correction takes to fade to
         * zero. The 110-mired version let the harvest centre's correction reach most of the
         * dial (53% weight at 8100K), dragging every distant kelvin toward the auto estimate's
         * own correction — the stable-light native comparison measured that as a systematic
         * 3-10% undershoot across 6800-10000K. With the backbone LUT now fitted from
         * interleaved native pairs the backbone is accurate on its own, so the fade only has
         * to bridge the last few percent around the span — 40 mired keeps the hand-off smooth
         * without exporting the harvest correction across the dial. (The old 45-mired hump at
         * 4300-5300K came from an UNFITTED backbone disagreeing with the harvest, not from the
         * width itself.)
         */
        private const val WB_HARVEST_FADE_MIRED = 40.0

        /** How long WB must have been continuously auto before its results are trusted as AWB truth. */
        private const val WB_AUTO_SETTLE_MS = 1_500L
        /** Never lose a shutter press if a device fails to acknowledge AWB lock promptly. */
        private const val WB_SHUTTER_LOCK_TIMEOUT_MS = 600L
        /** AU colour statistics share the analysis stream without contending with gesture work. */
        private const val UNDERWATER_ANALYSIS_INTERVAL_MS = 125L
        private const val UNDERWATER_REQUEST_INTERVAL_MS = 250L
        private const val UNDERWATER_COMMAND_KELVIN_EPSILON = 25
        private const val UNDERWATER_COMMAND_DUV_EPSILON = 0.00025
        private const val MACRO_STOP_REBIND_DEBOUNCE_MS = 450L

        /** How far the probe steps to decide which way the subject lies. */
        private const val AF_PROBE_STEP = 0.05

        /** Time for the lens and the analysis stream to catch up with the probe. */
        private const val AF_PROBE_SETTLE_MS = 90L

        /** Contrast must fall to this fraction of the best seen before the peak counts as passed. */
        private const val AF_PEAK_DROP = 0.82

        /** ...and it must stay fallen for this many frames, so noise cannot end a search. */
        private const val AF_PEAK_CONFIRM = 4

        /** Keep native CAF active until the housing has been still for this long. */
        private const val AF_MOTION_SETTLE_MS = 320L
        private const val MOTION_SENSOR_PERIOD_US = 100_000

        /** With autofocus off the camera must keep naming a focus target; this long without one ends the eased follow. */
        private const val AF_FOLLOW_TARGET_TIMEOUT_MS = 600L
        private const val AF_FOLLOW_ENABLED = false
        /**
         * `com.ss.stats.pdlib.SS_PDAF_OSD_DATA[0]`, measured on the S25 main lens 9 Dec 2026 with
         * autofocus off: signed, zero at the sharpest lens position, about 55 lens codes per unit
         * near focus and 43 far from it. A smaller figure under-corrects, so the lens approaches
         * the plane from one side instead of crossing it.
         */
        private const val PD_CODES_PER_UNIT = 45.0
        /** Share of each new plane estimate taken into the running one (the raw error is noisy). */
        private const val PD_TARGET_BLEND = 0.2
        /** Inside this many lens codes of the estimated plane the lens stays where it is. */
        private const val PD_HOLD_CODES = 30.0
        private const val AF_FOLLOW_TARGET_TIMEOUT_RESULTS = 30

        /** Held-plane monitoring is cheap but still bounded; gesture inference owns the stream. */
        private const val AF_HOLD_MONITOR_INTERVAL_MS =
            AutofocusHoldPolicy.HOLD_MONITOR_INTERVAL_MS

        /** Ignore only the first settling frames after a lock, not an entire subject change. */
        private const val AF_HOLD_MONITOR_GRACE_MS =
            AutofocusHoldPolicy.HOLD_MONITOR_GRACE_MS

        /** Give continuous-video AF a short, smooth convergence window before locking it. */
        private const val AF_LOCK_SETTLE_MS = 650L

        /** Some HALs omit the final AF state; a one-shot START still locks by contract. */
        private const val AF_LOCK_RESULT_TIMEOUT_MS = 900L

        /** One focus tick per frame-ish: the glide reads as continuous motion, not steps. */
        private const val FOCUS_SLEW_TICK_MS = 16L

        /** Below this the move is a single dial step: apply it straight, no glide. */
        private const val GLIDE_MIN_JUMP = 0.015

        /** Full-rack duration at ramp level 100 — as fast as a pull can be and still read as one. */
        private const val RACK_FASTEST_MS = 250L

        /** Full-rack duration at ramp level 1 — a slow, deliberate cinematic rack. */
        private const val RACK_SLOWEST_MS = 6_000L

        /** Even the shortest pull gets this long, so small corrections still glide. */
        private const val MIN_RACK_MS = 160L

        /** Hard ceiling on rack ticks, so a pathological value cannot stall focus. */
        private const val MAX_RACK_TICKS = 120
    }

    private data class SessionSignature(
        val flash: String?,
        val exposure: String?,
        val lens: String?,
        val hdrLog: String?,
        /** Hyperlapse Day/Night changes the repeating preview request, not only recording. */
        val dayNight: String?,
        val whiteBalance: String?,
        val filter: String?,
        val manualFocus: String?,
        val iso: String?,
        val shutter: String?,
        val resolution: String?,
        /**
         * In the signature because SENSOR_FRAME_DURATION is derived from it: without this field
         * an fps change under an unchanged manual shutter early-returns on the signature latch
         * and the repeating request keeps the OLD frame pin — a 30 fps stream under a HUD that
         * reads 60fps.
         */
        val frameRate: String?,
        val metering: String?,
        val stabilization: String?,
        val waterPressureKpa: Double?,
        val atmosphericPressureKpa: Double?,
        /** AU's high-rate result is transient, so its commandable values belong in this latch. */
        val underwaterKelvin: Int?,
        val underwaterTintTenThousandths: Int?,
        val oceanMode: Boolean,
        val aquaTone: String?,
        val cinematicExposure: CinematicExposureController.Output? = null,
        val autoFps: String? = null,
    )

    private data class CaptureMetadataSnapshot(val json: String)

    /** A stitched panorama remains private here until the diver explicitly saves or deletes it. */
    private data class PendingPanoramaReview(
        val file: File,
        val displayName: String,
        val saveLocation: com.mobiledivecontrol.core.RecordingSaveLocation,
        val metadata: CaptureMetadataSnapshot?,
        val previewBitmap: Bitmap,
    )

    private enum class DeferredPanoramaReviewAction { Save, Delete }

    private data class PhysicalLensProfile(
        val logicalCameraId: String,
        val physicalCameraId: String?,
        val facing: Int,
        val focalLengthMm: Float,
        val minFocusDistance: Float,
        val afModes: Set<Int>,
        val vendorFocusLensRange: IntRange?,
        val vendorFocusCalibration: List<Int>,
    ) {
        val supportsManualFocus: Boolean
            get() = minFocusDistance > 0f
    }

    private enum class ManualFocusTransport {
        Fixed,
        PublicDiopter,
        SamsungLensPosition,
        Hybrid,
    }

    private data class LensFocusCapabilityProfile(
        val lensValue: String,
        val transport: ManualFocusTransport,
        val minFocusDistance: Float,
        val vendorFocusLensRange: IntRange? = null,
        val vendorFocusCalibration: List<Int> = emptyList(),
        val calibrationCameraId: String? = null,
    ) {
        val supportsManualFocus: Boolean
            get() = transport != ManualFocusTransport.Fixed

        val usesPublicDiopters: Boolean
            get() = transport == ManualFocusTransport.PublicDiopter || transport == ManualFocusTransport.Hybrid

        val usesVendorLensPosition: Boolean
            get() = transport == ManualFocusTransport.SamsungLensPosition || transport == ManualFocusTransport.Hybrid
    }

    private data class ManualFocusRequest(
        val normalizedFocus: Double,
        val transport: ManualFocusTransport,
        val diopters: Float? = null,
        val vendorLensPosition: Int? = null,
        val vendorFocusValue: Float? = null,
    )

    private data class BackCameraProfile(
        val logicalCameraId: String,
        val logicalFocalLengthMm: Float,
        val physicalLenses: List<PhysicalLensProfile>,
        val maxSupportedResolution: Size?,
    )

    private var previewView: CameraPreviewHost? = null
    private var lifecycleOwner: LifecycleOwner? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var extensionsManager: ExtensionsManager? = null
    private var samsungPortrait: SamsungPortraitBokeh? = null
    private var appliedBokehPercent: Int? = null
    private val rejectedBokehLenses = mutableSetOf<String>()
    /** Each lens's resolved BOKEH extension, kept for its EV support (static per lens). */
    private val resolvedBokehByLens = mutableMapOf<String, SamsungPortraitBokeh>()
    private val vendorGestureBusy = AtomicBoolean(false)
    private var lastVendorGestureMs = 0L
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var boundJpegHeights: List<Int> = emptyList()
    private var boundPhotoClass: String? = null
    private var boundStillWidth = 0
    private var lastStillAspect: String? = null
    private var lastStillViewWidth = 0
    private var lastStillViewHeight = 0
    /** Non-null only from shutter press until the incompatible still output finishes saving. */
    private var detachedStillCaptureOutput: StillCaptureOutput? = null
    private var boundPreviewUsesEffect = false
    private var imageAnalysis: ImageAnalysis? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    @Volatile private var eightKCameraId: String? = null
    private var cachedEightKProbeKey: Pair<String, String?>? = null
    private var cachedEightKRecorderCameraId: String? = null
    private var cachedEightKRates: List<Int>? = null
    private val camera2EightKRecorder = Camera2EightKRecorder(context)
    private val preparedRecorder = PreparedCamera2Recorder(context)
    private val slowMotionZoom = SlowMotionZoomControl()
    private var probedSlowMotionRoute: String? = null
    private var preparedRetryAfterMs = 0L
    private val directRecordingClockRunnable = object : Runnable {
        override fun run() {
            if (!directCamera2RecorderBusy()) return
            currentRecordingSegmentDurationMs = when {
                camera2EightKRecorder.isBusy -> camera2EightKRecorder.elapsedDurationMs
                preparedRecorder.isBusy -> preparedRecorder.elapsedDurationMs
                else -> 0L
            }
            RecordingClock.durationMs.value =
                completedRecordingDurationMs + currentRecordingSegmentDurationMs
            RecordingClock.playbackDurationMs.value = if (preparedRecorder.config?.highSpeedFps == null &&
                preparedRecorder.config?.nativeLog != true && preparedRecorder.isBusy) {
                hyperlapsePlaybackDurationMs(
                    RecordingClock.durationMs.value,
                    RecordingClock.timeLapseSpeedFactor.value,
                )
            } else {
                RecordingClock.durationMs.value
            }
            cameraRequestHandler.postDelayed(this, 100L)
        }
    }

    private fun directCamera2RecorderBusy(): Boolean =
        camera2EightKRecorder.isBusy || preparedRecorder.isBusy

    private fun stopDirectCamera2Recorder() {
        when {
            camera2EightKRecorder.isBusy -> camera2EightKRecorder.stop()
            preparedRecorder.isBusy -> preparedRecorder.stop()
        }
    }
    /**
     * Duration is cumulative across continuation clips within one logical recording session.
     * Main writes both, except that a CameraX segment's Status events write the segment value
     * from [cameraXRecorderExecutor]; main resets it only while no CameraX segment is live.
     */
    @Volatile private var completedRecordingDurationMs = 0L
    @Volatile private var currentRecordingSegmentDurationMs = 0L
    private var recordingSegmentFinalizingForReview = false
    @Volatile private var recordingSessionActive = false
    /** Video bitrate (bit/s) chosen when the session began, null for Auto; read only while [recordingSessionActive]. */
    private var sessionRequestedVideoBitrateBps: Long? = null
    private var recordingSegmentStartGeneration = 0
    private var recordingSessionDirectory: File? = null
    private var recordingSessionDisplayName: String? = null
    private val recordingSegmentFiles = mutableListOf<File>()
    private var activeRecordingSegmentFile: File? = null
    private var recordingReviewFile: File? = null
    private var recordingReviewSegmentCount = 0
    private var recordingMetadataSnapshot: CaptureMetadataSnapshot? = null
    private val recordingFinalizeExecutor = Executors.newSingleThreadExecutor()
    /** A few ms of moov I/O per constrained take; never queued behind a publish or Save transcode. */
    private val highSpeedBatchTimingExecutor = Executors.newSingleThreadExecutor()
    private val jpegPublishExecutor = Dispatchers.IO.asExecutor()
    /** Resume/Stop/Delete pressed before CameraX returns the finalised segment URI. */
    private var pendingRecordingAction: CameraCommand? = null
    /** [RecordingClock.session] claimed by this controller's latest session. */
    private var recordingClockSession = 0L
    /**
     * 48/100 fps Slow Motion records its 60/120 fps source; Save selects the frames and encodes
     * them at the playback rate (the legacy contract). Main thread only.
     */
    private var recordingNeedsCadenceExport = false
    private var recordingCadenceFps = 48
    private var recordingCadencePlaybackFps = 30.0
    /** Explicit Video bitrate of a frame-selected take's 60/120 fps source; null keeps the export's own budget. */
    private var recordingCadenceSourceBitrateBps: Int? = null
    private var onCapabilities: ((CameraCapabilities) -> Unit)? = null
    private var onMeteredExposure: ((com.mobiledivecontrol.core.MeteredExposure) -> Unit)? = null
    private var onCameraCommand: ((CameraCommand) -> Unit)? = null

    /**
     * The EV index window writes are clamped to: the vendor aeCompensationRange where it
     * resolves ([-40,40] = +/-4.0 EV on this hardware, the native Pro dial's real span), else
     * the public range. Kept in INDEX units because CONTROL_AE_EXPOSURE_COMPENSATION is an
     * index; the write path must NOT use CameraX's exposureCompensationRange, which only ever
     * knows the public window.
     */
    @Volatile private var evCompensationIndexRange: android.util.Range<Int>? = null

    /**
     * Samsung vendor RESULT tags behind the native Auto readouts: the HAL's live AWB kelvin
     * estimate and the metered EV deviation. Resolved by name through the global vendor tag
     * descriptor; on hardware where construction or the first read throws, the slot is nulled so
     * the cost is paid once and the readout simply stays absent.
     */
    private var vendorColorTempResultKey: CaptureResult.Key<Int>? = null
    private var vendorEvMeterResultKey: CaptureResult.Key<Int>? = null
    private var vendorResultKeysProbed = false
    private var boundLensFacing: Int? = null
    private var requestedVideoLens: String? = null
    private var boundLensValue: String? = null
    private var boundLensGraphKey: String? = null
    private var boundResolution: String? = null
    private var boundVideoResolutionSatisfied = true
    private var boundFrameRate: String? = null
    private var boundHdrLogMode: String? = null
    private var boundStabilizationMode: String? = null
    private var boundCaptureFormat: String? = null
    private var boundAspectRatio: String? = null
    private var boundGraphClass: String? = null
    private var boundExpectedFocalLengthMm: Float? = null
    private var boundHdrExtension: Boolean = false
    @Volatile private var boundLogCaptureContractSatisfied: Boolean = false
    private var superSteadyUnconfirmedFrames = 0
    private var boundSuperSteadyRequested = false
    @Volatile private var maximumInformationRequestModes = MaximumInformationRequestModes()
    private var boundFocusMode: Boolean = false // true = manual focus, false = AF
    private var lastAppliedZoomRatio: Float? = null
    private var zoomRampGeneration = 0
    @Volatile private var latestState: CameraState = CameraState()
    /**
     * Transient capture state, deliberately outside persisted [CameraState]. Auto Shutter meters
     * exactly like continuous AWB until the physical shutter is pressed, then this bit is applied
     * to repeating and single capture requests until the photo completes or recording finalizes.
     */
    @Volatile private var shutterAwbLockActive = false
    private var shutterAwbLockInFlight = false
    private var shutterAwbLockGeneration = 0
    private var nativeLogAwbAction: (() -> Unit)? = null
    @Volatile private var latestWaterPressureKpa: Double? = null
    @Volatile private var latestAtmosphericPressureKpa: Double? = null
    @Volatile private var latestWaterTemperatureC: Double? = null
    @Volatile private var latestHeadingDegrees: Double? = null

    /** Barometric reading captured with the suction cover open. The only valid depth reference. */
    @Volatile private var latestSurfaceAmbientKpa: Double? = null
    private var frontCameraId: String? = null
    private var frontCameraMinFocusDistance: Float = 0f
    private var backCameraProfile: BackCameraProfile? = null
    private var backLensAssignments: Map<String, PhysicalLensProfile> = emptyMap()
    private var lensFocusCapabilities: Map<String, LensFocusCapabilityProfile> = emptyMap()
    private var activeLensProfile: PhysicalLensProfile? = null
    private val failedDirectPhysicalCameraIds = mutableSetOf<String>()
    private val unsupportedPhysicalRequestTargets = mutableSetOf<String>()

    // Device capabilities detected once at attach time via CameraManager
    private var deviceMinFocusDistance: Float = 10f // Safe default — most phones have ~10 diopters
    private var deviceHasVendorHdr: Boolean = false
    private var deviceMaxSupportedResolution: Size? = null
    private var capabilitiesDetected: Boolean = false
    private var focusAssistEnabled: Boolean = false
    private var lastFocusResultLogAtMs: Long = 0L
    private var lastAppliedSessionSignature: SessionSignature? = null
    private val focusAssistExecutor = Executors.newSingleThreadExecutor()
    // CameraEffect surface callbacks must never queue behind MediaPipe or analysis work. A
    // delayed onInputSurface/onOutputSurface callback can strand CameraX on an upstream surface
    // while PreviewView has no display target, even though the camera itself remains ACTIVE.
    private val previewEffectExecutor = Executors.newSingleThreadExecutor()
    private val underwaterTraceExecutor = Executors.newSingleThreadExecutor()
    private val underwaterTrace = UnderwaterWhiteBalanceTrace(
        File(context.getExternalFilesDir(null) ?: context.filesDir, "diagnostics"),
    )
    private val underwaterFrameAnalyzer = UnderwaterFrameAnalyzer()
    private val underwaterWbEstimator = UnderwaterWhiteBalanceEstimator()
    /** Latest estimate and the separately throttled white point actually commanded to Camera2. */
    @Volatile private var underwaterWbSolution: UnderwaterWhiteBalanceSolution? = null
    @Volatile private var underwaterCommandSolution: UnderwaterWhiteBalanceSolution? = null
    @Volatile private var lastUnderwaterObservation: UnderwaterFrameObservation? = null
    @Volatile private var underwaterApplyPosted = false
    @Volatile private var underwaterCaptureFrozen = false
    private var lastUnderwaterAnalysisAtMs = 0L
    private var lastUnderwaterCommandAtMs = 0L
    // Callback to report detected lenses back to the ViewModel/state
    private var onDetectedLenses: ((List<String>) -> Unit)? = null
    private var onPointingGesture: ((PointingGesture) -> Unit)? = null
    private var onGraphReplacementRequired: (((() -> Unit)) -> Unit)? = null
    private var onPreviewPresented: (() -> Unit)? = null
    /** Bound target when CameraX feeds a SurfaceView with no CameraEffect. Its session capture
     * callback then supplies the presented signal and the watchdog heartbeat below. */
    @Volatile private var directPresentationTarget: PreviewView? = null
    /** Whether that callback also beats the camera-side frame counter. False on RAW/Ultra HDR
     * graphs, whose analyzer already does, so no frame is counted twice. */
    @Volatile private var directCaptureHeartbeat = false
    /** The bound SurfaceView graph's Preview, re-requested while stopped: [refreshStoppedSurfaceViewPreview]. */
    private class StoppedPreviewRefresh(
        val bindGeneration: Long,
        val preview: Preview,
        val provider: Preview.SurfaceProvider,
        val target: PreviewView,
    )
    private var stoppedPreviewRefresh: StoppedPreviewRefresh? = null
    @Volatile private var lastDirectFrameAtMs = 0L
    /** The bound graph records HDR straight into the encoder (CameraX's GL node bypassed). */
    private var boundDirectHdrEncoder = false
    /** The recording the bound graph declared to Samsung's HAL; every request of that session repeats it (read on the request thread). */
    @Volatile private var boundSamsungRecording: SamsungRecording? = null
    /** From a direct-HDR bind until its first healthy preview check or ON_PAUSE: only a stall in that window is the route's failure. */
    private var directHdrBindUnproven = false
    /** The current direct-HDR take delivered an encoded frame, or the app left the foreground: it is no longer judged. */
    @Volatile private var directHdrTakeCleared = false
    /** A stalled direct-HDR take was stopped; its Finalize rebuilds the graph on CameraX's route. */
    private var directHdrStallRecoveryPending = false
    private val directHdrFirmware = DirectHdrFirmwareStore(context)
    private var pointingRecognizer: PointingGestureRecognizer? = null
    // GPU-accelerated focus peaking via OpenGL shader in the CameraX preview pipeline.
    // Replaces the old CPU bitmap overlay approach which caused jitter and drift.
    private var focusPeakingProcessor: FocusPeakingSurfaceProcessor? = null
    @Volatile private var portraitFrameShader: PortraitFrameShader? = null
    @Volatile private var portraitPhotoPreview: PortraitPhotoPreview? = null
    private var portraitPhotoCapture: PortraitPhotoCapture? = null
    @Volatile private var portraitTracker: PortraitLiveTracker? = null
    private var portraitSegmenter: PortraitSegmenter? = null
    private var portraitSegmentationFailed = false
    private val cameraRequestHandler = Handler(Looper.getMainLooper())
    @Volatile private var thermalGuard: CameraThermalGuard? = null
    internal val cameraCooling = androidx.compose.runtime.mutableStateOf(false)
    @Volatile private var reduceViewfinderLoad = false

    private fun cameraNeedsCooling() = thermalGuard?.load == CameraThermalLoad.Cooling

    private fun onCameraThermalChanged() {
        val cooling = cameraNeedsCooling()
        reduceViewfinderLoad = thermalGuard?.load == CameraThermalLoad.Reduced
        if (cooling) {
            if (!cameraCooling.value) {
                cameraCooling.value = true
                stopFocusMotionMonitor()
                pendingCaptureActionAfterGraphBind = null
                photoTimerGeneration++
                PhotoTimerState.remainingSeconds.intValue = 0
                if (expertSequenceKind != null) cancelExpertSequence("Capture interrupted while the camera cools")
                if (panoramaCaptureActive) finishPanoramaCapture()
                cancelResumeStreamCheck()
                cancelCameraBindRetry(resetAttempts = true)
                cancelUnavailableCameraRecovery()
                cancelCameraGraphBindAfterRelease()
                cancelPresentedGraphTransition()
                if (recordingSessionActive || latestState.recording) {
                    onCameraCommand?.invoke(CameraCommand.StopVideoRecording) ?: stopVideoRecording()
                }
            }
            // The recorder owns its surfaces until its normal stop/finalize callback.
            if (!recordingSessionActive) {
                preparedRecorder.suspendPreview()
                cameraProvider?.unbindAll()
                camera = null
                imageCapture = null
                cam2Session = null
                cam2Surfaces = emptyList()
                // A shutter interrupted by cooling never reaches the capture callbacks that
                // release its Auto Shutter lock. A recording's own finalize releases its lock.
                releaseShutterWhiteBalance()
            }
            // Only stills freeze Auto Underwater. Both releases are no-ops when nothing is held.
            releaseUnderwaterCaptureFreeze()
            return
        }
        focusPeakingProcessor?.reduceViewfinderLoad = reduceViewfinderLoad
        preparedRecorder.reduceUhdViewfinderLoad(reduceViewfinderLoad)
        if (cameraCooling.value && !recordingSessionActive) {
            cameraCooling.value = false
            startFocusMotionMonitor()
            if (lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true)
                bindCamera(force = true)
        }
    }

    private fun blockHotRecordingStart(): Boolean {
        if (!cameraNeedsCooling()) return false
        pendingCaptureActionAfterGraphBind = null
        onCameraCommand?.invoke(CameraCommand.StopVideoRecording)
        return true
    }

    private var photoTimerGeneration = 0
    private enum class ExpertSequenceKind {
        VirtualAperture,
        Nd,
        Astro,
        AstroPortrait,
        MultiContinuous,
        MultiManual,
        OceanInterval,
    }
    private data class ExpertCaptureFrame(
        val rawFile: File?,
        val jpegFile: File?,
    )
    private var expertSequenceGeneration = 0
    private var expertSequenceKind: ExpertSequenceKind? = null
    private var expertFrameCaptureInFlight = false
    private var expertCaptureDirectory: File? = null
    private val expertCapturedFrames = mutableListOf<ExpertCaptureFrame>()
    private var expertRequestedOutput = StillCaptureOutput.Jpeg
    private var expertEncodedFormat: String? = null
    private var expertMetadataSnapshot: CaptureMetadataSnapshot? = null
    private var expertOriginalFlashMode: Int? = null
    private var oceanIntervalMillis = 0L
    private var recordingLimitGeneration = 0
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private var focusMotionMonitorRegistered = false
    @Volatile private var lastSignificantFocusMotionAtMs = 0L

    private val panoramaExecutor = Executors.newSingleThreadExecutor()
    /** Live-strip composition never runs on CameraX's analysis or UI executors. */
    private val panoramaPreviewExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var samsungPanoramaEngine: SamsungPanoramaEngine? = null
    @Volatile private var samsungPanoramaEngineInitializing = false
    private var samsungPanoramaEngineSignature: String? = null
    private var samsungPanoramaAcceptedFrames = 0
    private var samsungPanoramaStopRequestedAtMs = 0L
    private val panoramaFrames = mutableListOf<StoredPanoramaFrame>()
    private val panoramaPreviewFrames = mutableListOf<CapturedPanoramaFrame>()
    private class PanoramaWork {
        // Accessed only by panoramaExecutor; each capture owns an independent work item.
        var stitcher: PanoramaBitmapStitcher.Incremental? = null
        var failure: Throwable? = null
    }
    private var panoramaReviewPreparing = false
    private var deferredPanoramaReviewAction: DeferredPanoramaReviewAction? = null
    private var panoramaWork = PanoramaWork()
    private var panoramaCaptureDirectory: File? = null
    @Volatile private var panoramaCaptureActive = false
    @Volatile private var panoramaCaptureInFlight = false
    @Volatile private var panoramaFrameRequestClaimed = false
    @Volatile private var panoramaCaptureDisplayRotation = 1
    @Volatile private var panoramaGuideDisplayRotation = 1
    private val panoramaFrameRequestLock = Any()
    private var panoramaRequestedRadians = 0f
    private var panoramaFinishPending = false
    private var panoramaSensorRegistered = false
    @Volatile private var panoramaGeneration = 0
    private var panoramaLiveThumbnailGeneration = 0
    /** Owned and touched only by panoramaPreviewExecutor. */
    private var panoramaLiveWorkingBitmap: Bitmap? = null
    private var panoramaLiveWorkingDirection: String? = null
    private var panoramaLiveWorkingSweepRadians: Float? = null
    private var panoramaLastSensorTimestampNs = 0L
    @Volatile private var panoramaSweepRadians = 0f
    private var panoramaCrossAxisRadians = 0f
    private var panoramaLastCapturedRadians = 0f
    @Volatile private var panoramaDirection = "Auto"
    @Volatile private var panoramaDirectionPending = false
    private var panoramaDirectionProbeRightRadians = 0f
    private var panoramaDirectionProbeUpRadians = 0f
    private var panoramaReverseRadians = 0f
    private var panoramaGravityRegistered = false
    private var panoramaBaselineElevationRadians: Float? = null
    private var panoramaMetadataSnapshot: CaptureMetadataSnapshot? = null
    @Volatile private var panoramaCaptureProfile = PanoramaDynamicRangeProfile.Off
    private var pendingPanoramaReview: PendingPanoramaReview? = null
    private var lastPanoramaThumbnailAtMs = 0L
    private var panoramaLastLivePreviewRadians = 0f
    private var panoramaBufferGeometryLogged = false
    private var panoramaSamplePixels = IntArray(0)
    private var panoramaSampleColumns = IntArray(0)
    private data class PanoramaImageCrop(
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
    )
    private var panoramaResolvedImageCrop: PanoramaImageCrop? = null
    private var panoramaLastMeaningfulMotionAtMs = 0L
    private var panoramaLastAnnouncementAtMs = 0L
    private var panoramaLastAnnouncement = ""
    private val panoramaActionSound = MediaActionSound().apply {
        load(MediaActionSound.SHUTTER_CLICK)
        load(MediaActionSound.STOP_VIDEO_RECORDING)
    }
    private val panoramaProcessTimeoutRunnable = Runnable {
        if (!PanoramaCaptureState.finalizing.value) return@Runnable
        panoramaGeneration++
        PanoramaCaptureState.finalizing.value = false
        PanoramaCaptureState.savingProgress.value = 0
        PanoramaCaptureState.message.value = "Can't create panorama. Processing timed out."
        val timedOutThumbnail = PanoramaCaptureState.liveThumbnail.value
        PanoramaCaptureState.liveThumbnail.value = null
        timedOutThumbnail?.let { bitmap ->
            cameraRequestHandler.postDelayed({ runCatching { bitmap.recycle() } }, 500L)
        }
        setPanoramaCaptureLocks(false)
        Toast.makeText(context, "Panorama processing timed out", Toast.LENGTH_LONG).show()
    }

    private val panoramaMotionListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!panoramaCaptureActive || samsungPanoramaEngine != null) return
            if (event.sensor.type == Sensor.TYPE_GRAVITY && event.values.size >= 3) {
                if (panoramaDirectionPending) {
                    panoramaCaptureDisplayRotation = panoramaPhysicalDisplayRotation(
                        gravityX = event.values[0],
                        gravityY = event.values[1],
                        fallbackDisplayRotation = panoramaCaptureDisplayRotation,
                    )
                }
                val elevation = panoramaGravityElevationRadians(
                    gravityX = event.values[0],
                    gravityY = event.values[1],
                    gravityZ = event.values[2],
                )
                val baseline = panoramaBaselineElevationRadians
                if (baseline == null) {
                    panoramaBaselineElevationRadians = elevation
                    panoramaCrossAxisRadians = 0f
                } else if (panoramaDirectionPending ||
                    panoramaDirection == "Left" || panoramaDirection == "Right"
                ) {
                    val measured = panoramaGravityCrossAxisRadians(
                        baselineElevationRadians = baseline,
                        currentElevationRadians = elevation,
                    ).coerceIn(-0.43633232f, 0.43633232f)
                    // Native pitch guidance follows stable attitude instead of raw gyro drift.
                    panoramaCrossAxisRadians = panoramaCrossAxisRadians * 0.78f + measured * 0.22f
                }
                if (panoramaDirectionPending ||
                    panoramaDirection == "Left" || panoramaDirection == "Right"
                ) {
                    updatePanoramaCrossAxisGuidance()
                }
                return
            }
            if (event.sensor.type != Sensor.TYPE_GYROSCOPE || event.values.size < 2) return
            val previousTimestamp = panoramaLastSensorTimestampNs
            panoramaLastSensorTimestampNs = event.timestamp
            if (previousTimestamp == 0L) return
            val elapsedSeconds = ((event.timestamp - previousTimestamp) / 1_000_000_000f)
                .coerceIn(0f, 0.08f)
            // Guidance is drawn in the landscape-locked activity's coordinates. Physical phone
            // rotation is applied later when raw frames are decoded for the final stitch.
            val displayRotation = panoramaGuideDisplayRotation
            val screenRates = panoramaScreenAxisRates(
                displayRotation = displayRotation,
                gyroX = event.values[0],
                gyroY = event.values[1],
            )
            if (panoramaDirectionPending) {
                if (kotlin.math.abs(screenRates.rightward) >= 0.05f) {
                    panoramaDirectionProbeRightRadians = (
                        panoramaDirectionProbeRightRadians + screenRates.rightward * elapsedSeconds
                        ).coerceIn(-0.17453292f, 0.17453292f)
                }
                if (kotlin.math.abs(screenRates.upward) >= 0.05f) {
                    panoramaDirectionProbeUpRadians = (
                        panoramaDirectionProbeUpRadians + screenRates.upward * elapsedSeconds
                        ).coerceIn(-0.17453292f, 0.17453292f)
                }
                val lockedDirection = panoramaDirectionFromAccumulatedMotion(
                    panoramaDirectionProbeRightRadians,
                    panoramaDirectionProbeUpRadians,
                )
                if (lockedDirection == null) {
                    PanoramaCaptureState.movingTooFast.value = false
                    setPanoramaGuidance("")
                    return
                }
                panoramaDirection = lockedDirection
                panoramaDirectionPending = false
                // Gravity elevation is the corrective axis for a horizontal sweep. In a vertical
                // sweep it is the main axis, so yaw correction starts cleanly from the gyro.
                if (lockedDirection == "Up" || lockedDirection == "Down") {
                    panoramaCrossAxisRadians = 0f
                }
                PanoramaCaptureState.direction.value = panoramaPreviewDirection(
                    guideDirection = panoramaDirection,
                    physicalDisplayRotation = panoramaCaptureDisplayRotation,
                )
                PanoramaCaptureState.directionLocked.value = true
                panoramaLastMeaningfulMotionAtMs = SystemClock.elapsedRealtime()
                DiveLog.i(
                    TAG,
                    "Panorama auto direction: $panoramaDirection " +
                        "rightProbe=$panoramaDirectionProbeRightRadians " +
                        "upProbe=$panoramaDirectionProbeUpRadians " +
                        "guideRotation=$panoramaGuideDisplayRotation " +
                        "physicalRotation=$panoramaCaptureDisplayRotation",
                )
            }
            val sweepRate = panoramaSweepAxisRate(
                direction = panoramaDirection,
                displayRotation = displayRotation,
                gyroX = event.values[0],
                gyroY = event.values[1],
            )
            if (!panoramaGravityRegistered ||
                panoramaDirection == "Up" || panoramaDirection == "Down"
            ) {
                val crossAxisRate = panoramaCrossAxisRate(
                    direction = panoramaDirection,
                    displayRotation = displayRotation,
                    gyroX = event.values[0],
                    gyroY = event.values[1],
                )
                panoramaCrossAxisRadians = (
                    panoramaCrossAxisRadians + crossAxisRate * elapsedSeconds
                    ).coerceIn(-0.43633232f, 0.43633232f)
                updatePanoramaCrossAxisGuidance()
            }
            val crossAxisWarning = panoramaWarningLevel(panoramaCrossAxisRadians)
            val now = SystemClock.elapsedRealtime()
            val rollRate = event.values.getOrElse(2) { 0f }
            if (sweepRate < -0.08f && !panoramaDirectionPending) {
                PanoramaCaptureState.movingTooFast.value = false
                PanoramaCaptureState.warningLevel.value = PanoramaWarningLevel.High
                panoramaReverseRadians += -sweepRate * elapsedSeconds
                if (samsungPanoramaEngine == null && panoramaShouldFinishOnReverse(
                        reverseRadians = panoramaReverseRadians,
                        sweepRadians = panoramaSweepRadians,
                        capturedFrames = panoramaFrames.size,
                    )
                ) {
                    DiveLog.i(
                        TAG,
                        "Panorama reverse finish: reverse=$panoramaReverseRadians " +
                            "sweep=$panoramaSweepRadians frames=${panoramaFrames.size}",
                    )
                    finishPanoramaCapture()
                    return
                }
                setPanoramaGuidance("Pan in one direction.")
                return
            }
            if (kotlin.math.abs(rollRate) > 0.75f) {
                PanoramaCaptureState.movingTooFast.value = false
                PanoramaCaptureState.warningLevel.value = PanoramaWarningLevel.High
                setPanoramaGuidance("Keep phone steady")
                return
            }
            if (kotlin.math.abs(sweepRate) < 0.035f) {
                PanoramaCaptureState.movingTooFast.value = false
                setPanoramaGuidance(if (
                    !panoramaDirectionPending &&
                    panoramaSweepRadians > 0f &&
                    now - panoramaLastMeaningfulMotionAtMs > 1_200L
                ) "Pan slowly" else "")
                return
            }
            panoramaReverseRadians = 0f
            panoramaLastMeaningfulMotionAtMs = now
            val wideAngle = boundLensValue == "0.6x"
            val targetRadians = panoramaTargetRadians(panoramaDirection, wideAngle)
            panoramaSweepRadians = (panoramaSweepRadians + sweepRate * elapsedSeconds)
                .coerceIn(0f, targetRadians)
            PanoramaCaptureState.progress.value = panoramaProgressFraction(
                sweepRadians = panoramaSweepRadians,
                direction = panoramaDirection,
                wideAngle = wideAngle,
            )
            PanoramaCaptureState.movingTooFast.value =
                kotlin.math.abs(sweepRate) > PANORAMA_TOO_FAST_RADIANS_PER_SECOND
            setPanoramaGuidance(when {
                PanoramaCaptureState.movingTooFast.value -> "Move slowly"
                crossAxisWarning != PanoramaWarningLevel.None -> when (PanoramaCaptureState.correction.value) {
                    PanoramaCorrection.Up -> "Tilt up"
                    PanoramaCorrection.Down -> "Tilt down"
                    PanoramaCorrection.Left -> "Move left"
                    PanoramaCorrection.Right -> "Move right"
                    PanoramaCorrection.None -> "Keep phone steady"
                }
                else -> ""
            })
            if (samsungPanoramaEngine == null && !panoramaCaptureInFlight &&
                panoramaSweepRadians - panoramaLastCapturedRadians >= PANORAMA_FRAME_STEP_RADIANS
            ) {
                takePanoramaFrame()
            }
            if (samsungPanoramaEngine == null && panoramaSweepRadians >= targetRadians &&
                !panoramaCaptureInFlight && panoramaFrames.size >= 2
            ) {
                finishPanoramaCapture()
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun updatePanoramaCrossAxisGuidance() {
        PanoramaCaptureState.crossAxisRadians.value = panoramaCrossAxisRadians
        PanoramaCaptureState.warningLevel.value = panoramaWarningLevel(panoramaCrossAxisRadians)
        PanoramaCaptureState.correction.value = panoramaCorrection(
            direction = panoramaDirection,
            crossAxisRadians = panoramaCrossAxisRadians,
        )
    }

    private val focusMotionListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type != Sensor.TYPE_GYROSCOPE || event.values.size < 3) return
            if (!AutofocusHoldPolicy.isIntentionalCameraMotion(
                    event.values[0],
                    event.values[1],
                    event.values[2],
                )
            ) return
            if (manualFocusRequestFor(latestState) != null) return
            val now = SystemClock.elapsedRealtime()
            lastSignificantFocusMotionAtMs = now
            if (preparedRecorder.focusesOnRequest) {
                // No continuous autofocus follows the movement here: one run once the housing is still.
                if (!settledRefocusPending) {
                    settledRefocusPending = true
                    cameraRequestHandler.postDelayed(settledRefocus, AF_MOTION_SETTLE_MS)
                }
                return
            }
            // Release on the first deliberate movement, while the new subject is entering the
            // frame. Waiting until motion stopped was the responsiveness regression: the lens
            // could not even begin following until the entire turn plus 320 ms had elapsed.
            // Subsequent gyro samples only extend the relock deadline; they do not resubmit AF.
            releaseAutofocusForTracking(
                "camera movement",
                AutofocusHoldPolicy.motionSettleMs(latestState.activeMode.captureType == CameraCaptureType.Video),
            )
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    // ── Native Camera2 focus control ──────────────────────────────────────
    // When manual focus is active we take FULL ownership of the Camera2
    // CameraCaptureSession repeating request. CameraX is NOT called for any
    // CameraControl operations while in direct mode, so it never fights back.
    // When auto focus is active, CameraX gets full control back.
    @Volatile private var cam2Session: CameraCaptureSession? = null
    @Volatile private var cam2Surfaces: List<android.view.Surface> = emptyList()
    @Volatile private var nativeFocusActive: Boolean = false
    @Volatile private var suggestedHyperlapseMotionSpeedMode: Int? = null
    private var suggestedHyperlapseResultKey: CaptureResult.Key<Int>? = null
    private var suggestedHyperlapseResultKeyProbed = false
    @Volatile private var cameraBindGeneration = 0L
    @Volatile
    private var sessionCaptureCallback: CameraCaptureSession.CaptureCallback =
        createSessionCaptureCallback(cameraBindGeneration)

    private fun createSessionCaptureCallback(
        generation: Long,
    ): CameraCaptureSession.CaptureCallback = object : CameraCaptureSession.CaptureCallback() {
        private val surfaceTracker = RepeatingSurfaceTracker<CameraCaptureSession, android.view.Surface>()
        private val lastCompletedResult = AtomicReference<TotalCaptureResult>()
        private val firstPresentedFrame = FirstPresentedFrameGate()
        private val presentationSession = AtomicReference<CameraCaptureSession?>()
        private val targetsMethod by lazy { CaptureRequest::class.java.getDeclaredMethod("getTargets").apply { isAccessible = true } }

        @Suppress("UNCHECKED_CAST")
        private fun targetsOf(request: CaptureRequest): List<android.view.Surface> =
            (targetsMethod.invoke(request) as? Collection<android.view.Surface>)?.toList().orEmpty()

        /** Every new CameraCaptureSession (stop/start, reopen, reconfiguration) re-arms the
         * presented signal, so the reopened stream reports its first shown frame again. */
        private fun trackPresentationSession(session: CameraCaptureSession) {
            if (presentationSession.get() === session) return
            val previous = presentationSession.getAndSet(session)
            if (previous != null && previous !== session) firstPresentedFrame.rearm()
        }

        override fun onCaptureStarted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            timestamp: Long,
            frameNumber: Long,
        ) {
            if (generation != cameraBindGeneration || directCamera2RecorderBusy() || preparedRecorder.ownsCamera) return
            // Native focus/AF requests have no CameraX tag. Never learn a stale target set
            // from our own request, or from a one-shot JPEG/RAW capture.
            if (request.tag == null) return
            try {
                surfaceTracker.changedTargets(session, frameNumber, request) {
                    when (request.get(CaptureRequest.CONTROL_CAPTURE_INTENT)) {
                        CameraMetadata.CONTROL_CAPTURE_INTENT_PREVIEW,
                        CameraMetadata.CONTROL_CAPTURE_INTENT_VIDEO_RECORD -> targetsOf(request)
                        else -> emptyList()
                    }
                }?.let { surfaces ->
                    cam2Session = session
                    cam2Surfaces = surfaces
                    focusRampBuilder = null
                    lastAppliedSessionSignature = null
                    DiveLog.i(TAG, "CameraX repeating targets changed: ${surfaces.size}; refreshing native focus route")
                    applySessionState(latestState, force = true)
                }
            } catch (error: Exception) {
                Log.w(TAG, "Could not track CameraX repeating targets", error)
            }
        }

        override fun onCaptureBufferLost(
            session: CameraCaptureSession,
            request: CaptureRequest,
            target: android.view.Surface,
            frameNumber: Long,
        ) {
            // Re-arm first, so a loss on a new session's first frame still defers that frame.
            trackPresentationSession(session)
            // That frame never reached its consumer; it must not lift the transition cover.
            firstPresentedFrame.onBufferLost()
        }

        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult,
        ) {
            super.onCaptureCompleted(session, request, result)
            // CameraX may deliver one last capture result after unbindAll() has closed that
            // session. It must never replace the newly-bound native session or trigger AF on a
            // closed CameraDevice; doing so visibly freezes the replacement preview.
            if (generation != cameraBindGeneration || cameraNeedsCooling()) return
            // Preview and VideoCapture can forward the exact same HAL result. Keep callbacks on
            // all use cases for graph handoffs, but process each distinct result once.
            if (lastCompletedResult.getAndSet(result) === result) return
            directPresentationTarget?.let { target ->
                if (!directCamera2RecorderBusy() && !preparedRecorder.ownsCamera) {
                    // SurfaceView has no frame listener. Each completed repeating result is this
                    // graph's camera-side heartbeat (watchdog and frame counter); the displayed-
                    // frame marker is recorded once, when the cover lifts.
                    val now = SystemClock.elapsedRealtime()
                    lastDirectFrameAtMs = now
                    if (directCaptureHeartbeat) CameraPipelineTelemetry.recordDirectPreviewFrame(now)
                    trackPresentationSession(session)
                    if (firstPresentedFrame.onCompleted()) {
                        // Metadata can precede the buffer: wait two vsyncs before lifting the cover.
                        target.postOnAnimation {
                            target.postOnAnimation {
                                if (generation == cameraBindGeneration && previewView?.target === target) {
                                    DiveLog.i(TAG, "CameraX direct preview presented: bind=$generation")
                                    CameraPipelineTelemetry.recordDisplayedFrame(generation)
                                    onPreviewPresented?.invoke()
                                }
                            }
                        }
                    }
                }
            }
            CameraControlTrace.record(if (nativeFocusActive) "ManualFocus" else "CameraX", request, result, context, session)
            portraitTracker?.let { tracker ->
                val face = result.get(CaptureResult.STATISTICS_FACES)?.maxByOrNull {
                    it.bounds.width().toLong() * it.bounds.height()
                }
                result.get(CaptureResult.SENSOR_TIMESTAMP)?.let { tracker.faces(face?.bounds, it) }
            }
            if (boundSuperSteadyRequested) {
                val accepted = runCatching { result.get(SamsungSuperSteady.resultKey)?.toInt() == 1 }.getOrDefault(false)
                if (accepted) superSteadyUnconfirmedFrames = 0
                // Saturates at 60: reports once and can never wrap back through 60.
                else if (superSteadyUnconfirmedFrames < 60 && ++superSteadyUnconfirmedFrames == 60) cameraRequestHandler.post {
                    reportRuntimeFailure("The camera did not confirm Samsung Super Steady")
                }
            } else superSteadyUnconfirmedFrames = 0
            // Constrained high-speed capture owns a separate Camera2 session and forces 3A auto.
            // Keep harvesting preview telemetry, but never let a late CameraX callback take over
            // its session or submit a request to a CameraDevice that the rebind already closed.
            val directCamera2SessionActive = directCamera2RecorderBusy()
            // Capture session + surfaces on first callback or session change
            if (!directCamera2SessionActive && cam2Session !== session && request.tag != null) {
                cam2Session = session
                try {
                    cam2Surfaces = targetsOf(request)
                    DiveLog.d(TAG, "Native: captured session + ${cam2Surfaces.size} surfaces")
                } catch (e: Exception) {
                    Log.w(TAG, "Native: cannot capture surfaces: ${e.message}")
                }
                // Session is now available — re-apply the current state so that
                // manual focus (which requires the native session) takes effect.
                // This fixes the startup race where applySessionState runs before
                // the session exists.
                lastAppliedSessionSignature = null
                applySessionState(latestState, force = true)
                // A session opening in auto has no diver-set plane to preserve, so give it one
                // search; from then on only movement re-triggers.
                if (manualFocusRequestFor(latestState) == null && afHoldDiopters == null) {
                    // Nothing to inherit at session start: track once, then settle and hold.
                    startAutofocusTracking("session start")
                }
            }
            // Live pipe telemetry, sampled EVERY frame (cheap reads): the lens's true plane
            // seeds the AF-to-manual glide, the HAL's auto colour transform anchors manual
            // white balance, and the AE-chosen pair completes semi-manual ISO/shutter.
            result.get(CaptureResult.LENS_FOCUS_DISTANCE)?.let { lastObservedFocusDiopters = it }
            vendorLensCurrentInfoKey?.let { key ->
                result.get(key)?.let { info ->
                    // currentInfo[3] is the live VCM position — the only truthful readback on
                    // the vendor focus path (LENS_FOCUS_DISTANCE is meaningless while the
                    // vendor key drives the lens). Samsung reads the same element.
                    if (info.size > 3) lastObservedVendorLensPos = info[3]
                }
            }
            if (afFollowActive && android.os.Looper.myLooper() === cameraRequestHandler.looper) {
                observeAutofocusFollow(result)
            } else if (AF_FOLLOW_ENABLED && !afFollowActive &&
                result.get(CaptureResult.CONTROL_AF_STATE) == CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED &&
                android.os.Looper.myLooper() === cameraRequestHandler.looper
            ) {
                // The camera's autofocus has settled: take the lens over from that plane. Checked
                // twice a second at most, so an ineligible state costs nothing per frame.
                val nowMs = SystemClock.elapsedRealtime()
                if (nowMs >= afFollowNextStartCheckMs) {
                    afFollowNextStartCheckMs = nowMs + 500L
                    if (afFollowEligible(latestState)) startAutofocusFollow("camera settled")
                }
            }
            // AWB truth is latched ONLY while white balance is genuinely auto. While a manual
            // kelvin or the underwater filter drives the request, these results echo our own
            // writes — latching them would poison the anchor with our own output.
            val observedColorGains = result.get(CaptureResult.COLOR_CORRECTION_GAINS)
            observedColorGains?.let { lastObservedColorGains = it }
            if (wbIsAuto(latestState)) {
                result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.let { lastAutoColorTransform = it }
                observedColorGains?.let { lastAutoColorGains = it }
            }
            // The exposure envelope CameraX negotiated. Our own request must inherit it, or the
            // frame rate and flicker bounds change the instant we take over the session and the
            // preview visibly jumps in brightness.
            result.get(CaptureResult.CONTROL_AE_TARGET_FPS_RANGE)?.let { lastAeFpsRange = it }
            result.get(CaptureResult.CONTROL_AE_ANTIBANDING_MODE)?.let { lastAntibandingMode = it }
            result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { lastAeExposureNs = it }
            result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { lastAeSensitivity = it }

            observeHyperlapseSuggestion(result)

            val captureNow = SystemClock.elapsedRealtime()
            observeAutofocusState(result, captureNow)

            // Periodic diagnostic logging and the live Auto readouts, on one 2 Hz throttle.
            val now = captureNow
            if (now - lastFocusResultLogAtMs < 500L) return
            lastFocusResultLogAtMs = now

            // Everything the native chips print beside "Auto": the AE-metered ISO/exposure pair
            // (public results), the HAL's live AWB kelvin estimate and the metered EV deviation
            // (Samsung vendor result tags — resolved once, and permanently absent where they do
            // not exist). Merged into state off the critical path, like the phone battery.
            if (!vendorResultKeysProbed) {
                vendorResultKeysProbed = true
                vendorColorTempResultKey = makeVendorResultKey("samsung.android.control.colorTemperature")
                vendorEvMeterResultKey = makeVendorResultKey("samsung.android.control.evCompensationValue")
            }
            val meteredWbKelvin = readVendorKelvin(result)
            val meteredEvTenths = readVendorResult(result, vendorEvMeterResultKey) { vendorEvMeterResultKey = null }
            val underwaterTelemetry = underwaterCommandSolution.takeIf { underwaterModeEnabled(latestState) }
            onMeteredExposure?.invoke(
                com.mobiledivecontrol.core.MeteredExposure(
                    iso = lastAeSensitivity,
                    shutterNs = lastAeExposureNs,
                    wbKelvin = underwaterTelemetry?.kelvin ?: meteredWbKelvin,
                    wbTintDuv = underwaterTelemetry?.tintDuv,
                    wbConfidence = underwaterTelemetry?.confidence,
                    evTenths = meteredEvTenths,
                ),
            )

            // The continuity anchor: the HAL's kelvin estimate with the gains AND transform it
            // applied, all from the same tick, kept fresh for as long as AWB paints the picture.
            // Both the latch and the harvest wait out the manual-to-Auto echo window.
            if (!wbIsAuto(latestState)) {
                wbManualSeenAtMs = now
            } else if (now - wbManualSeenAtMs > WB_AUTO_SETTLE_MS) {
                val gains = lastAutoColorGains
                if (meteredWbKelvin != null && gains != null) {
                    lastAutoWbAnchor = WbAnchor(meteredWbKelvin, gains, lastAutoColorTransform, now)
                    harvestAwbCurvePoint(meteredWbKelvin, gains, lastAutoColorTransform, now)
                }
            }

            val focalLengthMm = result.get(CaptureResult.LENS_FOCAL_LENGTH)
            val expectedFocalLengthMm = boundExpectedFocalLengthMm
            if (activeRecording != null && boundHdrLogMode == "LOG" &&
                !cameraFocalLengthMatches(expectedFocalLengthMm, focalLengthMm)
            ) {
                Log.e(
                    TAG,
                    "Log physical-camera contract changed while recording: " +
                        "expectedFocal=${expectedFocalLengthMm}mm actualFocal=${focalLengthMm}mm " +
                        "vendorPhysical=${runningPhysicalCameraId(result)}",
                )
            }
            if (!Log.isLoggable(TAG, Log.DEBUG)) return
            val fd = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
            val af = result.get(CaptureResult.CONTROL_AF_MODE)
            val afState = result.get(CaptureResult.CONTROL_AF_STATE)
            val lp = samsungFocusLensPosition(result)
            val physicalId = runningPhysicalCameraId(result)
            val noiseReductionMode = result.get(CaptureResult.NOISE_REDUCTION_MODE)
            val edgeMode = result.get(CaptureResult.EDGE_MODE)
            val controlMode = result.get(CaptureResult.CONTROL_MODE)
            val sceneMode = result.get(CaptureResult.CONTROL_SCENE_MODE)
            val tonemapMode = result.get(CaptureResult.TONEMAP_MODE)
            val aeLocked = result.get(CaptureResult.CONTROL_AE_LOCK)
            val awbLocked = result.get(CaptureResult.CONTROL_AWB_LOCK)
            val videoStabilizationMode = result.get(
                CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE,
            )
            // evIdx is the HAL's echo of CONTROL_AE_EXPOSURE_COMPENSATION — the on-metal proof
            // line for the +/-4.0 EV window: past index +/-20 the echo AND the iso x expNs
            // product must keep moving, or the wider dial saturates and must be pulled back.
            val evEcho = result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION)
            val resultGains = result.get(CaptureResult.COLOR_CORRECTION_GAINS)?.let {
                String.format(java.util.Locale.US, "%.2f/%.2f", it.red, it.blue)
            }
            DiveLog.d(
                TAG,
                "CaptureResult fd=$fd af=$af afState=$afState lpEcho=$lp lpActual=$lastObservedVendorLensPos " +
                    "wanted=$lastCommandedLensPos physical=$physicalId focal=${focalLengthMm}mm native=$nativeFocusActive " +
                    "iso=$lastAeSensitivity expNs=$lastAeExposureNs evIdx=$evEcho " +
                    "wbK=$meteredWbKelvin evMeter=$meteredEvTenths " +
                    "wbAnchor=${lastAutoWbAnchor?.kelvin} gains=$resultGains " +
                    "nr=$noiseReductionMode edge=$edgeMode tone=$tonemapMode " +
                    "control=$controlMode scene=$sceneMode aeLock=$aeLocked awbLock=$awbLocked " +
                    "eis=$videoStabilizationMode",
            )
        }
    }

    private fun observeHyperlapseSuggestion(result: CaptureResult) {
        // Samsung's native Auto speed asks the HAL whether the scene should switch to the
        // special low-light cadence (0x62). The request is armed on the idle Hyperlapse
        // preview below; capture the suggestion before shutter so MediaRecorder can be
        // configured with the resulting fixed capture rate.
        if (latestState.activeMode == com.mobiledivecontrol.core.CameraModeId.Hyperlapse &&
            currentValue(latestState, ".speed") == "Auto"
        ) {
            if (!suggestedHyperlapseResultKeyProbed) {
                suggestedHyperlapseResultKeyProbed = true
                suggestedHyperlapseResultKey = makeVendorResultKey(
                    "samsung.android.control.recordingSuggestedMotionSpeedMode",
                )
            }
            readVendorResult(result, suggestedHyperlapseResultKey) {
                suggestedHyperlapseResultKey = null
            }?.let { suggestion ->
                if (suggestion != suggestedHyperlapseMotionSpeedMode) {
                    suggestedHyperlapseMotionSpeedMode = suggestion
                    DiveLog.i(TAG, "Samsung Hyperlapse Auto suggestion=$suggestion")
                }
            }
        }
    }

    private fun makeVendorResultKey(name: String): CaptureResult.Key<Int>? = try {
        CaptureResult.Key(name, Int::class.javaObjectType)
    } catch (_: Exception) {
        null
    }

    @Suppress("UNCHECKED_CAST")
    private fun samsungHyperlapseMotionSpeedKey(cameraId: String?): CaptureRequest.Key<Int>? {
        val resolvedCameraId = cameraId ?: backCameraProfile?.logicalCameraId ?: return null
        return runCatching {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            manager.getCameraCharacteristics(resolvedCameraId)
                .availableCaptureRequestKeys
                .firstOrNull { it.name == "samsung.android.control.recordingMotionSpeedMode" }
                as? CaptureRequest.Key<Int>
        }.onFailure { error ->
            DiveLog.d(TAG, "Samsung Hyperlapse vendor request is unavailable", error)
        }.getOrNull()
    }

    /**
     * Samsung's own white-balance estimate in kelvin. The HAL reports 0 where it has none, as in
     * the variable-rate viewfinder of a 240 fps session; that is no reading, not the lowest kelvin.
     */
    private fun readVendorKelvin(result: CaptureResult): Int? =
        readVendorResult(result, vendorColorTempResultKey) { vendorColorTempResultKey = null }?.takeIf { it > 0 }

    private fun readVendorResult(
        result: CaptureResult,
        key: CaptureResult.Key<Int>?,
        onUnresolvable: () -> Unit,
    ): Int? {
        if (key == null) return null
        return try {
            result.get(key)
        } catch (_: Exception) {
            onUnresolvable()
            null
        }
    }

    internal fun attach(
        previewView: CameraPreviewHost,
        lifecycleOwner: LifecycleOwner,
        initialState: CameraState,
        onReady: (Boolean) -> Unit,
        onDetectedLenses: ((List<String>) -> Unit)? = null,
        onCapabilities: ((CameraCapabilities) -> Unit)? = null,
        onMeteredExposure: ((com.mobiledivecontrol.core.MeteredExposure) -> Unit)? = null,
        onPointingGesture: ((PointingGesture) -> Unit)? = null,
        onCameraCommand: ((CameraCommand) -> Unit)? = null,
        onGraphReplacementRequired: (((() -> Unit)) -> Unit)? = null,
        onPreviewPresented: (() -> Unit)? = null,
        readCameraState: (() -> CameraState)? = null,
    ) {
        val attachGeneration = ++cameraAttachGeneration
        // Once per process, before this process can create any recording file.
        RecordingRecovery.start(context, initialState.recordingSaveLocation)
        cameraInitializationComplete = false
        this.previewView = previewView
        this.lifecycleOwner = lifecycleOwner
        installResumeWatchdog(lifecycleOwner)
        this.onDetectedLenses = onDetectedLenses
        this.onCapabilities = onCapabilities
        this.onMeteredExposure = onMeteredExposure
        this.onPointingGesture = onPointingGesture
        this.onCameraCommand = onCameraCommand
        this.onGraphReplacementRequired = onGraphReplacementRequired
        this.onPreviewPresented = onPreviewPresented
        startFocusMotionMonitor()
        wbCalibration = runCatching { loadWbCalibration() }.getOrNull()
        loadAwbCurve()
        latestState = initialState
        thermalGuard?.close()
        thermalGuard = CameraThermalGuard(context, cameraRequestHandler, ::onCameraThermalChanged)
        onCameraThermalChanged()
        focusAssistEnabled = isFocusAssistEnabled(initialState)

        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener(
            {
                if (attachGeneration != cameraAttachGeneration ||
                    this.previewView !== previewView ||
                    this.lifecycleOwner !== lifecycleOwner
                ) return@addListener
                val provider = cameraProviderFuture.get()
                cameraProvider = provider
                val extensions = ExtensionsManager.getInstanceAsync(context, provider)
                // CameraX initializes extensions while the main thread discovers lens capabilities.
                if (!capabilitiesDetected) {
                    detectDeviceCapabilitiesViaCameraManager()
                    capabilitiesDetected = true
                }
                initExtensions(extensions) {
                    if (attachGeneration != cameraAttachGeneration ||
                        this.previewView !== previewView ||
                        this.lifecycleOwner !== lifecycleOwner
                    ) return@initExtensions
                    // applyState can run while ExtensionsManager is still resolving. It must not
                    // start a competing initial bind before this callback owns initialization.
                    // Capability discovery has updated the reducer. Compose can still be
                    // showing its previous snapshot when the extension callback arrives.
                    readCameraState?.invoke()?.let { state ->
                        if (state !== latestState) {
                            applyState(
                                state, latestWaterPressureKpa, latestAtmosphericPressureKpa,
                                latestSurfaceAmbientKpa, latestWaterTemperatureC,
                            )
                        }
                    }
                    cameraInitializationComplete = true
                    bindCamera(force = true)
                    onReady(camera != null || preparedRecorder.ownsCamera)
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    private var resumeObserver: LifecycleEventObserver? = null
    private var resumeObserverOwner: LifecycleOwner? = null
    private var pendingResumeStreamCheck: Runnable? = null
    private var lastCameraBindCompletedAtMs = 0L
    private var resumeStreamCheckStartedAtMs = 0L
    private var cameraInitializationComplete = false
    private var cameraAttachGeneration = 0L
    private var previewRecoveryAttempts = 0
    private var previewRecoveryRebindInProgress = false
    private var cameraProviderRebuildInProgress = false
    private var cameraProviderRebuildGeneration = 0L
    private var cameraBindRetryAttempts = 0
    private var pendingCameraBindRetry: Runnable? = null
    private var pendingCameraGraphBindAfterRelease: Runnable? = null
    private var graphReplacementPresentationPending = false
    private var pendingCameraAvailabilityManager: CameraManager? = null
    private var pendingCameraAvailabilityCallback: CameraManager.AvailabilityCallback? = null
    private var unavailableCameraRecoveryManager: CameraManager? = null
    private var unavailableCameraRecoveryCallback: CameraManager.AvailabilityCallback? = null
    private var pendingUnavailableCameraRecovery: Runnable? = null
    private var pendingCameraBindGraphKey: CameraGraphKey? = null
    private var exhaustedCameraBindGraphKey: CameraGraphKey? = null
    private var pendingPresentedGraphTransition: Runnable? = null
    private var presentedGraphTransitionLogged = false
    private var latestRequestedCameraGraphKey: CameraGraphKey? = null
    private var deferredNavigationGraphKey: CameraGraphKey? = null
    /**
     * Main thread only. Graph shapes whose full use-case set (with ImageAnalysis) CameraX rejected
     * as over the stream budget while the analysis-less retry bound. Binding those without the
     * analysis leg directly gives the same session and skips a failed stream-spec search. Cleared
     * with the provider in [rebuildCameraProviderAndBind]; never persisted.
     */
    private val analysisRejectedGraphs = HashSet<Triple<CameraGraphKey, CameraModeId, Boolean>>()
    private var pendingCaptureActionAfterGraphBind: (() -> Unit)? = null
    private val pendingStillCapture = PendingStillCapture()
    private val pendingStillCaptureTimeout = Runnable {
        pendingStillCapture.fail("Timed out preparing the still output")
    }
    private var latestCameraGraphRequestAtMs = 0L
    /**
     * Setting wheels are debounced so rapid detents collapse into one CameraX replacement.
     * Deliberate mode navigation is already one discrete detent and must begin immediately;
     * otherwise Panorama shows the old/black surface for the whole debounce interval before its
     * physically pinned analysis graph even starts closing.
     */
    private var latestCameraGraphRequestRequiresDebounce = true

    private fun startFocusMotionMonitor() {
        if (focusMotionMonitorRegistered) return
        val sensor = gyroscope ?: return
        focusMotionMonitorRegistered = sensorManager.registerListener(
            focusMotionListener,
            sensor,
            // Ten readings a second: a person cannot tell a faster reaction apart, and the sensor
            // hub wakes the processor a fifth as often.
            MOTION_SENSOR_PERIOD_US,
        )
    }

    private fun stopFocusMotionMonitor() {
        cameraRequestHandler.removeCallbacks(settledRefocus)
        settledRefocusPending = false
        if (!focusMotionMonitorRegistered) return
        sensorManager.unregisterListener(focusMotionListener)
        focusMotionMonitorRegistered = false
    }

    /**
     * The one pending check behind a movement where [PreparedCamera2Recorder.focusesOnRequest]:
     * gyro samples only move [lastSignificantFocusMotionAtMs], and autofocus runs once the housing
     * has been still for [AF_MOTION_SETTLE_MS].
     */
    private var settledRefocusPending = false
    private val settledRefocus = object : Runnable {
        override fun run() {
            val wait = lastSignificantFocusMotionAtMs + AF_MOTION_SETTLE_MS - SystemClock.elapsedRealtime()
            if (wait > 0L) {
                cameraRequestHandler.postDelayed(this, wait)
            } else {
                settledRefocusPending = false
                if (manualFocusRequestFor(latestState) == null) preparedRecorder.refocus()
            }
        }
    }

    /**
     * Eviction-recovery net. When another camera app takes the device and the user returns,
     * CameraX reopens the camera on its own — but a downstream failure (GL pipe, stale native
     * session) leaves the preview frozen or black with no error surfaced anywhere. If frames
     * are not streaming shortly after resume, force one full rebind. Never fires during an
     * active recording, which a rebind would kill.
     */
    private fun installResumeWatchdog(owner: LifecycleOwner) {
        resumeObserver?.let { observer -> resumeObserverOwner?.lifecycle?.removeObserver(observer) }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    thermalGuard?.setForeground(false)
                    cancelResumeStreamCheck()
                    resumeStreamCheckStartedAtMs = 0L
                    focusPeakingProcessor?.lastDrawSuccessAtMs = 0L
                    // A stall after leaving the foreground says nothing about the direct HDR route.
                    directHdrBindUnproven = false
                    directHdrTakeCleared = true
                    if (directCamera2RecorderBusy()) {
                        // Match Samsung Camera: leaving the foreground closes and saves the
                        // current segment before SurfaceView destruction and camera eviction.
                        onCameraCommand?.invoke(CameraCommand.StopVideoRecording)
                            ?: stopVideoRecording()
                    }
                    if (preparedRecorder.ownsCamera) preparedRecorder.suspendPreview()
                }
                Lifecycle.Event.ON_RESUME -> {
                    thermalGuard?.setForeground(true)
                    if (returningFromUhdTest) {
                        returningFromUhdTest = false
                        recorderProfiles.clear()
                        if (cameraInitializationComplete) reportCameraCapabilities()
                    }
                    if (cameraInitializationComplete && usesPreparedRecorder(latestState)) bindPreparedRecorder()
                    previewRecoveryAttempts = 0
                    resumeStreamCheckStartedAtMs = SystemClock.elapsedRealtime()
                    // The hardware can become available while this Activity is paused. Keep the
                    // owned recovery runnable in that case and execute it only after RESUME.
                    pendingUnavailableCameraRecovery?.let(cameraRequestHandler::post)
                    scheduleResumeStreamCheck(owner)
                }
                // Posted: CameraX detaches the camera during this same ON_STOP dispatch.
                Lifecycle.Event.ON_STOP -> cameraRequestHandler.post { refreshStoppedSurfaceViewPreview(owner) }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        resumeObserver = observer
        resumeObserverOwner = owner
    }

    /** Keeps at most one post-resume health check alive for the current preview surface. */
    private fun scheduleResumeStreamCheck(
        owner: LifecycleOwner,
        delayMs: Long = RESUME_STREAM_CHECK_DELAY_MS,
    ) {
        cancelResumeStreamCheck()
        val expectedPreview = previewView ?: return
        val expectedBindGeneration = cameraBindGeneration
        lateinit var check: Runnable
        check = Runnable {
            if (pendingResumeStreamCheck !== check) return@Runnable
            pendingResumeStreamCheck = null
            if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@Runnable
            if (cameraCooling.value) return@Runnable
            val pv = previewView?.takeIf { it === expectedPreview } ?: return@Runnable
            // A mode/setting change has already replaced the graph this check was created for.
            // Never let an old health check tear down the newer, healthy graph.
            if (cameraBindGeneration != expectedBindGeneration) return@Runnable
            val now = SystemClock.elapsedRealtime()
            if (!cameraInitializationComplete) {
                scheduleResumeStreamCheck(owner, RESUME_STREAM_RETRY_MS)
                return@Runnable
            }
            val effectProcessor = focusPeakingProcessor
            val effectHeartbeatFresh = effectProcessor?.let { processor ->
                processor.lastDrawSuccessAtMs > 0L &&
                    now - processor.lastDrawSuccessAtMs < PREVIEW_HEARTBEAT_FRESH_MS
            } ?: false
            // On a direct SurfaceView graph STREAMING only means "camera open"; require the
            // session-callback heartbeat as well, exactly as an effect graph requires its GL draw.
            val directHeartbeatRequired = !boundPreviewUsesEffect && directPresentationTarget != null
            val directFrameAtMs = lastDirectFrameAtMs
            val presentationHealthy = previewPresentationHealthy(
                previewStreaming = pv.target.previewStreamState.value == PreviewView.StreamState.STREAMING,
                effectProcessorPresent = (boundPreviewUsesEffect && effectProcessor != null) || directHeartbeatRequired,
                effectHeartbeatFresh = if (directHeartbeatRequired) {
                    directFrameAtMs > 0L && now - directFrameAtMs < PREVIEW_HEARTBEAT_FRESH_MS
                } else effectHeartbeatFresh,
            )
            if (activeRecording != null || directCamera2RecorderBusy() || preparedRecorder.ownsCamera) {
                return@Runnable
            }
            val resumeStartedAt = resumeStreamCheckStartedAtMs.takeIf { it > 0L } ?: now
            val elapsedSinceBind = lastCameraBindCompletedAtMs
                .takeIf { it > 0L }
                ?.let { now - it }
                ?: Long.MAX_VALUE
            when (
                previewRecoveryDecision(
                    cameraPresent = camera != null,
                    heartbeatFresh = presentationHealthy,
                    previewAttached = pv.isAttachedToWindow && pv.width > 0 && pv.height > 0,
                    elapsedSinceResumeMs = now - resumeStartedAt,
                    elapsedSinceBindMs = elapsedSinceBind,
                )
            ) {
                PreviewRecoveryDecision.Healthy -> {
                    previewRecoveryAttempts = 0
                    previewRecoveryRebindInProgress = false
                    directHdrBindUnproven = false
                }
                PreviewRecoveryDecision.Wait ->
                    scheduleResumeStreamCheck(owner, RESUME_STREAM_RETRY_MS)
                PreviewRecoveryDecision.Rebind -> {
                    if (samsungPortrait != null && requestsSamsungBlur(latestState)) {
                        rejectedBokehLenses += selectedLensValue(latestState)
                        CameraPipelineTelemetry.recordBindWarning("Samsung portrait preview did not start; using on-device blur")
                        bindCamera(force = true)
                        return@Runnable
                    }
                    // A direct-HDR graph that never showed a frame is the failure CameraX's
                    // workaround prevents: keep the workaround on this firmware from the rebuild
                    // below onwards. A graph that has streamed, or left the foreground, stalled for
                    // another reason and keeps its route.
                    if (directHdrBindUnproven) {
                        directHdrBindUnproven = false
                        noteDirectHdrFailure("preview stalled after bind")
                    }
                    if (cameraProviderRebuildInProgress) {
                        // Provider shutdown/acquisition is asynchronous. A second recovery here
                        // would race its callbacks and can bind two generations to one PreviewView.
                        scheduleResumeStreamCheck(owner, RESUME_STREAM_RETRY_MS)
                        return@Runnable
                    }
                    if (previewRecoveryAttempts >= MAX_PREVIEW_RECOVERY_ATTEMPTS) {
                        reportRuntimeFailure(
                            "Camera preview stopped after recovery. Change modes to retry.",
                        )
                        return@Runnable
                    }
                    previewRecoveryAttempts++
                    Log.w(
                        TAG,
                        "Preview presentation dead after surface grace — rebuilding CameraX provider " +
                            "(stream=${pv.target.previewStreamState.value}, effectHeartbeat=$effectHeartbeatFresh, " +
                            "attached=${pv.isAttachedToWindow})",
                    )
                    previewRecoveryRebindInProgress = true
                    // A same-provider rebind cannot repair a stale SurfaceOutput or a CameraX
                    // inventory whose Camera2CameraImpl was evicted. Rebuild the provider once;
                    // this method owns and cancels every other recovery callback before shutdown.
                    rebuildCameraProviderAndBind(owner, pv, cameraAttachGeneration)
                }
            }
        }
        pendingResumeStreamCheck = check
        cameraRequestHandler.postDelayed(check, delayMs.coerceAtLeast(1L))
    }

    private fun cancelResumeStreamCheck() {
        pendingResumeStreamCheck?.let(cameraRequestHandler::removeCallbacks)
        pendingResumeStreamCheck = null
    }

    /**
     * A SurfaceView loses its Surface with the window on every stop. PreviewView invalidates the
     * old request only when the new Surface arrives, after CameraX has started a session for the
     * reopened camera, so that session is torn down and a second one configured (about 340 ms
     * more than a TextureView resume on the S25). While stopped, CameraX is detached and the camera
     * closed, so the Preview pipeline is rebuilt here at no camera cost: PreviewView spends its
     * pending invalidation on the first new request and keeps the second until the Surface
     * returns, and the reopened camera configures one session, as it does for a TextureView.
     */
    private fun refreshStoppedSurfaceViewPreview(owner: LifecycleOwner) {
        val refresh = stoppedPreviewRefresh ?: return
        if (refresh.bindGeneration != cameraBindGeneration ||
            owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
            cameraProvider?.isBound(refresh.preview) != true
        ) return
        val surfaceView = (0 until refresh.target.childCount)
            .firstNotNullOfOrNull { refresh.target.getChildAt(it) as? android.view.SurfaceView } ?: return
        // A Surface that survived the stop leaves nothing pending in PreviewView.
        if (surfaceView.holder.surface.isValid) return
        refresh.preview.setSurfaceProvider(refresh.provider)
        refresh.preview.setSurfaceProvider(refresh.provider)
    }

    private fun cancelCameraBindRetry(resetAttempts: Boolean = false) {
        pendingCameraBindRetry?.let(cameraRequestHandler::removeCallbacks)
        pendingCameraBindRetry = null
        if (resetAttempts) cameraBindRetryAttempts = 0
    }

    private fun cancelUnavailableCameraRecovery() {
        pendingUnavailableCameraRecovery?.let(cameraRequestHandler::removeCallbacks)
        pendingUnavailableCameraRecovery = null
        val manager = unavailableCameraRecoveryManager
        val callback = unavailableCameraRecoveryCallback
        unavailableCameraRecoveryManager = null
        unavailableCameraRecoveryCallback = null
        if (manager != null && callback != null) {
            runCatching { manager.unregisterAvailabilityCallback(callback) }
        }
    }

    private fun cancelCameraGraphBindAfterRelease() {
        pendingCameraGraphBindAfterRelease?.let(cameraRequestHandler::removeCallbacks)
        pendingCameraGraphBindAfterRelease = null
        clearPendingCameraAvailabilityCallback()
    }

    private fun clearPendingCameraAvailabilityCallback() {
        val manager = pendingCameraAvailabilityManager
        val callback = pendingCameraAvailabilityCallback
        pendingCameraAvailabilityManager = null
        pendingCameraAvailabilityCallback = null
        if (manager != null && callback != null) {
            runCatching { manager.unregisterAvailabilityCallback(callback) }
        }
    }

    /**
     * CameraX's SurfaceView implementation completes the old graph's cancellation on the main
     * queue. Binding its replacement in the same call stack lets that stale callback clear the
     * replacement SurfaceRequest, producing a live camera session behind a permanently black
     * PreviewView. Retire the EGL output, unbind, then cross one short queue boundary before the
     * latest requested graph is allowed to acquire the preview surface.
     */
    private fun releaseCameraGraphThenBindLatest(
        provider: ProcessCameraProvider,
        owner: LifecycleOwner,
        expectedPreview: CameraPreviewHost,
        presentationPrepared: Boolean = false,
    ) {
        if (pendingCameraGraphBindAfterRelease != null) return
        if (!presentationPrepared) {
            if (graphReplacementPresentationPending) return
            val presentContinuityFrame = onGraphReplacementRequired
            if (presentContinuityFrame != null) {
                graphReplacementPresentationPending = true
                presentContinuityFrame {
                    cameraRequestHandler.post {
                        if (!graphReplacementPresentationPending) return@post
                        graphReplacementPresentationPending = false
                        if (previewView !== expectedPreview || lifecycleOwner !== owner) return@post
                        releaseCameraGraphThenBindLatest(
                            provider = provider,
                            owner = owner,
                            expectedPreview = expectedPreview,
                            presentationPrepared = true,
                        )
                    }
                }
                return
            }
        }
        val releasedCameraId = camera?.cameraInfo?.let { info ->
            runCatching { Camera2CameraInfo.from(info).cameraId }.getOrNull()
        }
        var cameraReleaseConfirmed = releasedCameraId == null
        // Reject every late session callback from the graph being retired immediately.
        cameraBindGeneration++
        val parked = focusPeakingProcessor?.suspendForDirectPreview() ?: true
        if (!parked) {
            CameraPipelineTelemetry.recordBindWarning(
                "Timed out disconnecting preview effect before graph replacement",
            )
        }
        nativeFocusActive = false
        cam2Session = null
        cam2Surfaces = emptyList()
        lastAppliedSessionSignature = null

        if (!usesPreparedRecorder(latestState) && canReuseCameraDevice(releasedCameraId,
                selectedCameraIdForBinding(latestState, desiredLensFacing(latestState)), parked)) {
            // Build the replacement while the old use cases still own the device. bindCamera
            // then unbinds/binds in one main-thread turn, allowing CameraX to replace its capture
            // session without paying for a full camera close/availability/open cycle.
            // The GL consumer is already disconnected and late callbacks are generation-gated.
            bindCamera(force = true, surfaceReleasePrepared = true)
            return
        }

        lateinit var bind: Runnable
        bind = Runnable {
            if (pendingCameraGraphBindAfterRelease !== bind) return@Runnable
            if (shouldRebuildProviderAtGraphReleaseFallback(
                    releasedCameraId,
                    cameraReleaseConfirmed,
                )
            ) {
                // The fallback timer fired without CameraManager ever reporting the old device
                // available. Binding into that same provider is unsafe: CameraX accepts the use
                // cases but its stale lifecycle graph invalidates the replacement PreviewView
                // SurfaceRequest, leaving a permanent black screen. Rebuild CameraX so the stuck
                // graph is fully retired while preserving the requested mode/effects.
                pendingCameraGraphBindAfterRelease = null
                clearPendingCameraAvailabilityCallback()
                CameraPipelineTelemetry.recordBindWarning(
                    "Camera $releasedCameraId did not release before graph fallback; rebuilding provider",
                )
                rebuildCameraProviderAndBind(
                    owner,
                    expectedPreview,
                    cameraAttachGeneration,
                )
                return@Runnable
            }
            val quietRemainingMs = cameraGraphRequestQuietRemainingMs(
                latestCameraGraphRequestAtMs,
                SystemClock.elapsedRealtime(),
                debounceRequired = latestCameraGraphRequestRequiresDebounce,
            )
            if (quietRemainingMs > 0L) {
                cameraRequestHandler.postDelayed(bind, quietRemainingMs)
                return@Runnable
            }
            pendingCameraGraphBindAfterRelease = null
            clearPendingCameraAvailabilityCallback()
            if (previewView !== expectedPreview || lifecycleOwner !== owner) return@Runnable
            if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@Runnable
            // bindCamera recomputes the key from latestState, coalescing every option selected
            // while the old surface was being released into this one replacement graph.
            bindCamera(force = true, surfaceReleasePrepared = true)
        }
        pendingCameraGraphBindAfterRelease = bind

        // CameraX returns from unbindAll before Samsung's camera service has necessarily closed
        // the logical device (including any pinned physical stream). Wait for the service's real
        // availability edge. This is the same readiness signal a competing camera app receives
        // and avoids guessing how long a particular mode/lens topology needs to drain.
        if (releasedCameraId != null) {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val callback = object : CameraManager.AvailabilityCallback() {
                override fun onCameraAvailable(cameraId: String) {
                    if (cameraId != releasedCameraId ||
                        pendingCameraGraphBindAfterRelease !== bind
                    ) return
                    cameraReleaseConfirmed = true
                    clearPendingCameraAvailabilityCallback()
                    cameraRequestHandler.removeCallbacks(bind)
                    DiveLog.d(TAG, "Camera $cameraId released; binding the latest requested graph")
                    cameraRequestHandler.postDelayed(bind, CAMERA_GRAPH_POST_AVAILABLE_DELAY_MS)
                }
            }
            pendingCameraAvailabilityManager = manager
            pendingCameraAvailabilityCallback = callback
            runCatching {
                manager.registerAvailabilityCallback(
                    ContextCompat.getMainExecutor(context),
                    callback,
                )
            }.onFailure { error ->
                clearPendingCameraAvailabilityCallback()
                CameraPipelineTelemetry.recordBindWarning(
                    "Could not observe camera release: ${error.message ?: error.javaClass.simpleName}",
                )
            }
        }
        provider.unbindAll()
        camera = null
        imageCapture = null
        imageAnalysis = null
        videoCapture = null
        clearDirectHdrBinding()
        cameraRequestHandler.postDelayed(bind, CAMERA_GRAPH_AVAILABILITY_FALLBACK_MS)
    }

    private fun cancelPresentedGraphTransition() {
        pendingPresentedGraphTransition?.let(cameraRequestHandler::removeCallbacks)
        pendingPresentedGraphTransition = null
        presentedGraphTransitionLogged = false
    }

    fun copyPreviewForTransition(callback: (android.graphics.Bitmap?) -> Unit) {
        if (preparedRecorder.ownsCamera) preparedRecorder.copyPreview(callback)
        else callback(previewView?.target?.bitmap)
    }

    /**
     * One asynchronous, half-size copy of the CameraX SurfaceView viewfinder, taken at pause
     * while its Surface still exists. A SurfaceView loses that Surface on every stop, where the
     * legacy TextureView kept its last image, so this copy covers the restart. Null when no
     * CameraX SurfaceView graph is presenting or the copy fails; never blocks the main thread.
     */
    fun copySurfaceViewPreviewForResume(callback: (android.graphics.Bitmap?) -> Unit) {
        val source = previewView?.target?.takeIf {
            it.implementationMode == PreviewView.ImplementationMode.PERFORMANCE && camera != null &&
                !preparedRecorder.ownsCamera && !directCamera2RecorderBusy()
        }?.let { target -> (0 until target.childCount).firstNotNullOfOrNull { target.getChildAt(it) as? android.view.SurfaceView } }
        if (source == null || !source.holder.surface.isValid || source.width <= 0 || source.height <= 0) {
            callback(null)
            return
        }
        val bitmap = android.graphics.Bitmap.createBitmap((source.width / 2).coerceAtLeast(1),
            (source.height / 2).coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
        try {
            android.view.PixelCopy.request(source, bitmap, { result ->
                if (result == android.view.PixelCopy.SUCCESS) callback(bitmap)
                else { bitmap.recycle(); callback(null) }
            }, cameraRequestHandler)
        } catch (_: IllegalArgumentException) {
            bitmap.recycle()
            callback(null)
        }
    }

    /** Cover both CameraX and direct Camera2 handoffs before retiring their surfaces. */
    private fun deferForPreviewContinuity(): Boolean {
        if (graphReplacementPresentationPending) return true
        val present = onGraphReplacementRequired ?: return false
        val expectedPreview = previewView
        val expectedOwner = lifecycleOwner
        graphReplacementPresentationPending = true
        present {
            cameraRequestHandler.post {
                if (!graphReplacementPresentationPending) return@post
                graphReplacementPresentationPending = false
                if (previewView !== expectedPreview || lifecycleOwner !== expectedOwner) return@post
                bindCamera(force = true, continuityPrepared = true)
            }
        }
        return true
    }

    private fun schedulePresentedGraphTransition(delayMs: Long = 50L) {
        if (pendingPresentedGraphTransition != null) return
        if (!presentedGraphTransitionLogged) {
            DiveLog.d(TAG, "Coalescing graph change until the active binding is stably presenting")
            presentedGraphTransitionLogged = true
        }
        lateinit var transition: Runnable
        transition = Runnable {
            if (pendingPresentedGraphTransition !== transition) return@Runnable
            pendingPresentedGraphTransition = null
            applyState(
                cameraState = latestState,
                waterPressureKpa = latestWaterPressureKpa,
                atmosphericPressureKpa = latestAtmosphericPressureKpa,
                surfaceAmbientKpa = latestSurfaceAmbientKpa,
                waterTemperatureC = latestWaterTemperatureC,
            )
        }
        pendingPresentedGraphTransition = transition
        cameraRequestHandler.postDelayed(transition, delayMs.coerceAtLeast(1L))
    }

    /**
     * Samsung's camera service can briefly advertise a camera while refusing a new CameraX
     * session immediately after unbind. Retrying synchronously repeats the same HAL race and, in
     * older code, threw on main. A delayed, generation-owned retry lets the old session close and
     * cannot overwrite a newer mode/setting bind.
     */
    private fun scheduleCameraBindRetry(
        owner: LifecycleOwner,
        failedGeneration: Long,
        error: Throwable,
    ) {
        if (cameraBindGeneration != failedGeneration || pendingCameraBindRetry != null) return
        if (cameraBindRetryAttempts >= MAX_CAMERA_BIND_RETRY_ATTEMPTS) {
            exhaustedCameraBindGraphKey = pendingCameraBindGraphKey
            pendingCameraBindGraphKey = null
            reportRuntimeFailure(
                "Camera session could not restart: ${error.message ?: error.javaClass.simpleName}",
            )
            return
        }
        val expectedPreview = previewView ?: return
        val attempt = ++cameraBindRetryAttempts
        lateinit var retry: Runnable
        retry = Runnable {
            if (pendingCameraBindRetry !== retry) return@Runnable
            pendingCameraBindRetry = null
            if (cameraBindGeneration != failedGeneration) return@Runnable
            if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@Runnable
            if (previewView !== expectedPreview || !expectedPreview.isAttachedToWindow) return@Runnable
            Log.w(
                TAG,
                "Retrying CameraX bind after HAL rejection (attempt $attempt/$MAX_CAMERA_BIND_RETRY_ATTEMPTS)",
            )
            bindCamera(force = true, retryAttempt = true)
        }
        pendingCameraBindRetry = retry
        cameraRequestHandler.postDelayed(retry, CAMERA_BIND_RETRY_DELAY_MS * attempt)
    }

    private fun scheduleCameraBindRecovery(
        owner: LifecycleOwner,
        failedGeneration: Long,
        error: Throwable,
    ) {
        if (isTransientCameraAvailabilityFailure(error.message)) {
            scheduleUnavailableCameraRecovery(owner, failedGeneration, error)
        } else {
            scheduleCameraBindRetry(owner, failedGeneration, error)
        }
    }

    /**
     * A competing camera client can make Samsung's HAL report every public camera unavailable.
     * CameraX 1.5 then removes those cameras from its provider and `bindToLifecycle` reports
     * `Cams:0`. Fixed-delay retries only hit that same empty inventory. Observe CameraManager's
     * real availability edge and rebuild CameraX only for the lost-inventory form of the error.
     */
    private fun scheduleUnavailableCameraRecovery(
        owner: LifecycleOwner,
        failedGeneration: Long,
        error: Throwable,
    ) {
        if (cameraBindGeneration != failedGeneration || cameraProviderRebuildInProgress) return
        if (unavailableCameraRecoveryCallback != null || pendingUnavailableCameraRecovery != null) return
        cancelCameraBindRetry(resetAttempts = true)
        val expectedPreview = previewView ?: return
        val expectedAttachGeneration = cameraAttachGeneration
        val resetProvider = cameraProviderInventoryWasLost(error.message)
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val expectedCameraId = selectedCameraIdForBinding(
            latestState,
            desiredLensFacing(latestState),
        )

        fun queueRecovery(cameraId: String) {
            if (pendingUnavailableCameraRecovery != null || cameraProviderRebuildInProgress) return
            lateinit var recovery: Runnable
            recovery = Runnable {
                if (pendingUnavailableCameraRecovery !== recovery) return@Runnable
                if (cameraProviderRebuildInProgress) {
                    cancelUnavailableCameraRecovery()
                    return@Runnable
                }
                if (cameraAttachGeneration != expectedAttachGeneration ||
                    previewView !== expectedPreview || lifecycleOwner !== owner
                ) {
                    cancelUnavailableCameraRecovery()
                    return@Runnable
                }
                // Availability callbacks are process-wide and may arrive while the app is in the
                // background. Retain this runnable; ON_RESUME posts the exact same owned work.
                if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                    !expectedPreview.isAttachedToWindow
                ) return@Runnable
                pendingUnavailableCameraRecovery = null
                val callbackManager = unavailableCameraRecoveryManager
                val callback = unavailableCameraRecoveryCallback
                unavailableCameraRecoveryManager = null
                unavailableCameraRecoveryCallback = null
                if (callbackManager != null && callback != null) {
                    runCatching { callbackManager.unregisterAvailabilityCallback(callback) }
                }
                exhaustedCameraBindGraphKey = null
                cameraBindRetryAttempts = 0
                Log.w(
                    TAG,
                    "Camera $cameraId available after HAL eviction; " +
                        if (resetProvider) "rebuilding CameraX provider" else "retrying latest graph",
                )
                if (resetProvider) {
                    rebuildCameraProviderAndBind(owner, expectedPreview, expectedAttachGeneration)
                } else {
                    bindCamera(force = true, retryAttempt = true)
                }
            }
            pendingUnavailableCameraRecovery = recovery
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                cameraRequestHandler.postDelayed(
                    recovery,
                    CAMERA_UNAVAILABLE_POST_AVAILABLE_DELAY_MS,
                )
            }
        }

        val callback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(cameraId: String) {
                if (unavailableCameraRecoveryCallback !== this) return
                if (expectedCameraId != null && cameraId != expectedCameraId) return
                queueRecovery(cameraId)
            }
        }
        unavailableCameraRecoveryManager = manager
        unavailableCameraRecoveryCallback = callback
        runCatching {
            manager.registerAvailabilityCallback(
                ContextCompat.getMainExecutor(context),
                callback,
            )
        }.onFailure { callbackError ->
            cancelUnavailableCameraRecovery()
            CameraPipelineTelemetry.recordBindWarning(
                "Could not observe unavailable camera: " +
                    (callbackError.message ?: callbackError.javaClass.simpleName),
            )
            scheduleCameraBindRetry(owner, failedGeneration, error)
        }
    }

    private fun rebuildCameraProviderAndBind(
        owner: LifecycleOwner,
        expectedPreview: CameraPreviewHost,
        expectedAttachGeneration: Long,
    ) {
        if (cameraProviderRebuildInProgress) {
            DiveLog.d(TAG, "CameraX provider rebuild already owns preview recovery")
            return
        }
        cameraProviderRebuildInProgress = true
        val rebuildGeneration = ++cameraProviderRebuildGeneration
        cameraBindGeneration++ // invalidate every callback owned by the removed Camera2CameraImpl
        cancelResumeStreamCheck()
        cancelCameraBindRetry(resetAttempts = true)
        cancelUnavailableCameraRecovery()
        cancelCameraGraphBindAfterRelease()
        graphReplacementPresentationPending = false
        cancelPresentedGraphTransition()
        focusPeakingProcessor?.suspendForDirectPreview()
        nativeFocusActive = false
        cam2Session = null
        cam2Surfaces = emptyList()
        lastAppliedSessionSignature = null
        camera = null
        imageCapture = null
        imageAnalysis = null
        videoCapture = null
        clearDirectHdrBinding()
        cameraInitializationComplete = false
        extensionsManager = null
        analysisRejectedGraphs.clear()

        val staleProvider = cameraProvider
        cameraProvider = null
        runCatching { staleProvider?.unbindAll() }
        val shutdown = runCatching { staleProvider?.shutdownAsync() }
            .onFailure { failure ->
                CameraPipelineTelemetry.recordBindWarning(
                    "CameraX provider shutdown failed: ${failure.message ?: failure.javaClass.simpleName}",
                )
            }
            .getOrNull()

        val acquireFreshProvider = Runnable {
            if (cameraProviderRebuildGeneration != rebuildGeneration ||
                cameraAttachGeneration != expectedAttachGeneration ||
                previewView !== expectedPreview || lifecycleOwner !== owner
            ) {
                if (cameraProviderRebuildGeneration == rebuildGeneration) {
                    cameraProviderRebuildInProgress = false
                }
                return@Runnable
            }
            val providerFuture = ProcessCameraProvider.getInstance(context)
            providerFuture.addListener(
                {
                    if (cameraProviderRebuildGeneration != rebuildGeneration ||
                        cameraAttachGeneration != expectedAttachGeneration ||
                        previewView !== expectedPreview || lifecycleOwner !== owner
                    ) {
                        if (cameraProviderRebuildGeneration == rebuildGeneration) {
                            cameraProviderRebuildInProgress = false
                        }
                        return@addListener
                    }
                    val provider = runCatching { providerFuture.get() }
                        .onFailure { failure ->
                            cameraProviderRebuildInProgress = false
                            reportRuntimeFailure(
                                "Camera service could not be rebuilt: " +
                                    (failure.message ?: failure.javaClass.simpleName),
                            )
                        }
                        .getOrNull() ?: return@addListener
                    cameraProvider = provider
                    initExtensions(ExtensionsManager.getInstanceAsync(context, provider)) {
                        if (cameraProviderRebuildGeneration != rebuildGeneration ||
                            cameraAttachGeneration != expectedAttachGeneration ||
                            previewView !== expectedPreview || lifecycleOwner !== owner
                        ) {
                            if (cameraProviderRebuildGeneration == rebuildGeneration) {
                                cameraProviderRebuildInProgress = false
                            }
                            return@initExtensions
                        }
                        cameraInitializationComplete = true
                        cameraProviderRebuildInProgress = false
                        bindCamera(force = true, retryAttempt = true)
                    }
                },
                ContextCompat.getMainExecutor(context),
            )
        }
        if (shutdown == null) {
            acquireFreshProvider.run()
        } else {
            shutdown.addListener(
                {
                    runCatching { shutdown.get() }.onFailure { failure ->
                        CameraPipelineTelemetry.recordBindWarning(
                            "CameraX provider shutdown completion failed: " +
                                (failure.message ?: failure.javaClass.simpleName),
                        )
                    }
                    acquireFreshProvider.run()
                },
                ContextCompat.getMainExecutor(context),
            )
        }
    }

    private fun initExtensions(
        future: com.google.common.util.concurrent.ListenableFuture<ExtensionsManager>,
        onDone: () -> Unit,
    ) {
        future.addListener(
            {
                try {
                    extensionsManager = future.get()
                    val backSelector = CameraSelector.Builder()
                        .requireLensFacing(CameraSelector.LENS_FACING_BACK)
                        .build()
                    deviceHasVendorHdr = extensionsManager?.isExtensionAvailable(
                        backSelector,
                        ExtensionMode.HDR,
                    ) ?: false
                } catch (_: Exception) {
                    deviceHasVendorHdr = false
                }
                onDone()
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    fun detach() {
        thermalGuard?.close()
        thermalGuard = null
        cameraCooling.value = false
        reduceViewfinderLoad = false
        cameraAttachGeneration++
        cameraProviderRebuildGeneration++
        cameraProviderRebuildInProgress = false
        cameraInitializationComplete = false
        // Owner rule: leaving Camera mode mid-take ends and saves it, like Stop, ON_PAUSE and
        // thermal Cooling (detach used to release the recorders and delete the take). The
        // reducer's Stop effect can no longer reach this controller, so stop here too; with
        // initialization cleared, no recorder callback rebinds the camera meanwhile. A user
        // Delete parked behind a finalize is never turned into a publish.
        // The finalize and publish then complete on this detached controller. They need only
        // context, recordingFinalizeExecutor and PreparedCamera2Recorder's finalizer, which are
        // never shut down: detach must never call preparedRecorder.dispose().
        if (recordingSessionActive && pendingRecordingAction != CameraCommand.DeleteVideoRecording) {
            onCameraCommand?.invoke(CameraCommand.StopVideoRecording)
            stopVideoRecording()
        }
        photoTimerGeneration++
        PhotoTimerState.remainingSeconds.intValue = 0
        cameraBindGeneration++
        cancelExpertSequence("", announce = false)
        ExpertRawCaptureState.reset()
        discardPendingPanoramaReview(deleteFile = true)
        cancelPanoramaCapture("Camera closed")
        val panoramaEngineToRelease = samsungPanoramaEngine
        samsungPanoramaEngine = null
        samsungPanoramaEngineSignature = null
        samsungPanoramaEngineInitializing = false
        panoramaExecutor.execute { panoramaEngineToRelease?.release() }
        stopFocusMotionMonitor()
        cancelResumeStreamCheck()
        cancelCameraBindRetry(resetAttempts = true)
        cancelUnavailableCameraRecovery()
        cancelCameraGraphBindAfterRelease()
        graphReplacementPresentationPending = false
        cancelPresentedGraphTransition()
        cancelPreparedBitrateReopen()
        pendingCameraBindGraphKey = null
        exhaustedCameraBindGraphKey = null
        latestRequestedCameraGraphKey = null
        deferredNavigationGraphKey = null
        pendingCaptureActionAfterGraphBind = null
        pendingStillCapture.clear()
        cameraRequestHandler.removeCallbacks(pendingStillCaptureTimeout)
        latestCameraGraphRequestAtMs = 0L
        latestCameraGraphRequestRequiresDebounce = true
        resumeObserver?.let { observer -> resumeObserverOwner?.lifecycle?.removeObserver(observer) }
        resumeObserver = null
        resumeObserverOwner = null
        cameraProvider?.unbindAll()
        camera2EightKRecorder.release()
        // Idle: the same as release(). Busy: the take above finishes stopping, then releases.
        preparedRecorder.suspendPreview()
        panoramaActionSound.release()
        cameraRequestHandler.removeCallbacks(directRecordingClockRunnable)
        camera = null
        imageCapture = null
        detachedStillCaptureOutput = null
        imageAnalysis = null
        previewView = null
        lifecycleOwner = null
        boundLensFacing = null
        boundLensValue = null
        boundLensGraphKey = null
        boundResolution = null
        boundFrameRate = null
        boundHdrLogMode = null
        boundStabilizationMode = null
        boundCaptureFormat = null
        boundAspectRatio = null
        boundGraphClass = null
        boundExpectedFocalLengthMm = null
        boundHdrExtension = false
        boundLogCaptureContractSatisfied = false
        maximumInformationRequestModes = MaximumInformationRequestModes()
        boundFocusMode = false
        lastAppliedZoomRatio = null
        cam2Session = null
        cam2Surfaces = emptyList()
        nativeFocusActive = false
        afSearchGen++
        afPullActive = false
        afFollowActive = false
        afFollowCapability = null
        nativeZoomOverride = null
        afTracking = false
        afLocked = false
        afLockPending = false
        afHoldStartedAtMs = 0L
        afHoldDiopters = null
        afHoldSharpness = null
        afSharpnessLossSamples = 0
        shutterAwbLockGeneration++
        shutterAwbLockInFlight = false
        shutterAwbLockActive = false
        underwaterWbSolution = null
        underwaterCommandSolution = null
        lastUnderwaterObservation = null
        underwaterApplyPosted = false
        underwaterCaptureFrozen = false
        lastUnderwaterAnalysisAtMs = 0L
        lastUnderwaterCommandAtMs = 0L
        underwaterTraceExecutor.execute { underwaterTrace.close() }
        focusAssistEnabled = false
        lastAppliedSessionSignature = null
        focusPeakingProcessor?.release()
        focusPeakingProcessor = null
        portraitFrameShader = null
        portraitPhotoPreview = null
        portraitPhotoCapture = null
        samsungPortrait = null
        appliedBokehPercent = null
        rejectedBokehLenses.clear()
        resolvedBokehByLens.clear()
        portraitTracker?.close()
        portraitTracker = null
        focusAssistExecutor.execute { portraitSegmenter?.close(); portraitSegmenter = null }
        lastCameraBindCompletedAtMs = 0L
        resumeStreamCheckStartedAtMs = 0L
        previewRecoveryAttempts = 0
        previewRecoveryRebindInProgress = false
        // MediaPipe's GPU delegate is thread-affine. Stop new analyzer work first, then enqueue
        // close behind any inference already running on the same executor that created it.
        onPointingGesture = null
        onCameraCommand = null
        onGraphReplacementRequired = null
        onPreviewPresented = null
        directPresentationTarget = null
        stoppedPreviewRefresh = null
        val recognizerToClose = pointingRecognizer
        pointingRecognizer = null
        recognizerToClose?.let { recognizer ->
            focusAssistExecutor.execute { recognizer.close() }
        }
    }

    fun updateHeading(degrees: Double?) {
        latestHeadingDegrees = degrees
    }

    /** Housing packets also arrive between camera commands. Only depth-dependent colour needs
     * camera work. Metadata always gets the latest reading, including a lost sensor. */
    fun updateDiveReadings(waterPressureKpa: Double?, atmosphericPressureKpa: Double?,
                           surfaceAmbientKpa: Double?, waterTemperatureC: Double?) {
        val pressureChanged = waterPressureKpa != latestWaterPressureKpa
        val autoFilter = pressureChanged && !cameraNeedsCooling() && currentValue(latestState, ".filters") == "Auto"
        val oldFilter = if (autoFilter) activeFilterDepthMeters(latestState) else null
        latestWaterPressureKpa = waterPressureKpa
        latestAtmosphericPressureKpa = atmosphericPressureKpa
        latestSurfaceAmbientKpa = surfaceAmbientKpa
        latestWaterTemperatureC = waterTemperatureC
        if (!pressureChanged || cameraNeedsCooling()) return
        if (underwaterModeEnabled(latestState)) {
            updateUnderwaterWhiteBalance(lastUnderwaterObservation, SystemClock.elapsedRealtime())
        } else if (autoFilter && oldFilter != activeFilterDepthMeters(latestState)) {
            applyState(latestState, waterPressureKpa, atmosphericPressureKpa, surfaceAmbientKpa, waterTemperatureC)
        }
    }

    /**
     * @param atmosphericPressureKpa the live in-shell barometric reading. Used for the auto filter
     *   only; it is not a depth reference once a vacuum has been pulled.
     * @param surfaceAmbientKpa the captured internal atmosphere used for colour-confidence
     *   weighting only. The depth calculation uses the fixed DiveIT reference.
     */
    fun applyState(
        cameraState: CameraState,
        waterPressureKpa: Double?,
        atmosphericPressureKpa: Double?,
        surfaceAmbientKpa: Double? = null,
        waterTemperatureC: Double? = null,
    ) {
        val previousMode = latestState.activeMode
        if (previousMode != cameraState.activeMode) {
            // A shot queued behind a graph change belongs to the mode it was pressed in.
            pendingCaptureActionAfterGraphBind = null
            photoTimerGeneration++
            PhotoTimerState.remainingSeconds.intValue = 0
        }
        val previousUnderwater = underwaterModeEnabled(latestState)
        val underwater = underwaterModeEnabled(cameraState)
        val now = SystemClock.elapsedRealtime()
        val pressureChanged = waterPressureKpa != latestWaterPressureKpa
        latestState = cameraState
        latestWaterPressureKpa = waterPressureKpa
        latestAtmosphericPressureKpa = atmosphericPressureKpa
        latestSurfaceAmbientKpa = surfaceAmbientKpa
        latestWaterTemperatureC = waterTemperatureC
        if (cameraNeedsCooling()) return
        if (previousMode == com.mobiledivecontrol.core.CameraModeId.Panorama &&
            cameraState.activeMode != com.mobiledivecontrol.core.CameraModeId.Panorama &&
            panoramaCaptureActive
        ) {
            cancelPanoramaCapture("Panorama cancelled")
        }
        if ((shutterAwbLockActive || shutterAwbLockInFlight) &&
            !CameraCatalog.isWhiteBalanceAutoShutter(currentValue(cameraState, ".white_balance"))
        ) {
            // Turning the WB ring away from Auto Shutter is an explicit unlock, including while
            // recording; no stale capture-only lock may survive a visible mode change.
            releaseShutterWhiteBalance()
        }
        when {
            underwater && !previousUnderwater -> seedUnderwaterWhiteBalance(cameraState, now)
            !underwater && previousUnderwater -> {
                underwaterWbSolution = null
                underwaterCommandSolution = null
                lastUnderwaterObservation = null
                underwaterCaptureFrozen = false
                underwaterTraceExecutor.execute { underwaterTrace.close() }
            }
            underwater && pressureChanged -> updateUnderwaterWhiteBalance(lastUnderwaterObservation, now)
        }
        focusAssistEnabled = isFocusAssistEnabled(cameraState)
        // Toggle GPU shader peaking — no camera rebinding needed.
        // Peaking works in both AF and manual focus modes.
        focusPeakingProcessor?.peakingEnabled = focusAssistEnabled
        focusPeakingProcessor?.exposureAssistMode = exposureAssistMode(cameraState)
        portraitFrameShader?.let { updatePortraitEffect(cameraState, it) }
        portraitPhotoPreview?.look = portraitPhotoLook(cameraState)
        if (cameraProvider == null || previewView == null || lifecycleOwner == null ||
            !cameraInitializationComplete
        ) {
            DiveLog.d(TAG, "applyState: early return (camera graph not initialized)")
            return
        }

        if (camera2EightKRecorder.isBusy) {
            camera2EightKRecorder.cameraId?.let { id ->
                camera2EightKRecorder.update(resolveLookPlan(cameraState, id, LookPipeline.EightK),
                    recorderZoomRatio(cameraState, id), manualFocusRequestFor(cameraState)?.diopters)
            }
            return
        }
        val captureCaps = cameraState.capabilities
        if (captureCaps != null &&
            cameraState.activeMode in setOf(CameraModeId.Video, CameraModeId.ProVideo, CameraModeId.SlowMotion)) {
            val lens = selectedLensValue(cameraState)
            val options = uhdRecordingOptions(cameraState)
            if ((lens != requestedVideoLens && lens != captureCaps.videoCaptureLens) || options != lastUhdOptions) {
                requestedVideoLens = lens
                lastUhdOptions = options
                reportCameraCapabilities()
            } else if (lens == captureCaps.videoCaptureLens) {
                requestedVideoLens = lens
            }
        }
        if (usesPreparedRecorder(cameraState)) {
            bindPreparedRecorder()
            return
        }
        if (preparedRecorder.ownsCamera) {
            // A mode selection may arrive while Stop is still writing the clip's MP4 index.
            // Let that transaction deliver its result before releasing its persistent surface.
            if (preparedRecorder.isBusy || recordingSegmentFinalizingForReview) return
            bindCamera(force = true)
            return
        }

        val desiredLensFacing = desiredLensFacing(cameraState)
        val directCamera2Armed = isDirectCamera2Selection(cameraState)
        val detachedVideoRecorderArmed = directCamera2Armed ||
            cameraState.activeMode == com.mobiledivecontrol.core.CameraModeId.Hyperlapse
        val desiredResolution = previewBindingResolution(
            desiredResolutionValue(cameraState),
            directCamera2Armed,
        )
        val selectedLens = selectedLensValue(cameraState)
        activeLensProfile = selectedLensProfile(cameraState)
        val desiredLensGraphKey = physicalStreamGraphKey(cameraState)
        val desiredFrameRate = frameRateSessionKey(cameraState)
        val desiredHdrLogMode = resolvedSessionHdrLogMode(cameraState)
        val maximumInformationLog =
            VideoDynamicRangePolicy.usesMaximumInformationStreamGraph(desiredHdrLogMode)
        val desiredGraphClass = cameraGraphClass(
            mode = cameraState.activeMode,
            detachedVideoRecorderArmed = detachedVideoRecorderArmed,
            maximumInformationLog = maximumInformationLog,
        )
        val desiredStabilizationMode = stabilizationGraphKey(cameraState)
        val desiredCaptureFormat = captureGraphKey(cameraState)
        val desiredAspectRatio = currentValue(cameraState, ".aspect_ratio")
        val desiredGraphAspectRatio = cameraGraphAspectRatio(cameraState.activeMode.captureType, desiredAspectRatio)
        if (cameraState.activeMode.captureType != CameraCaptureType.Video) {
            imageCapture?.let { applyStillCrop(it, desiredAspectRatio) }
        }
        val desiredGraphKey = CameraGraphKey(
            lensFacing = desiredLensFacing,
            cameraId = selectedCameraIdForBinding(cameraState, desiredLensFacing),
            resolution = desiredResolution,
            frameRate = desiredFrameRate,
            lens = desiredLensGraphKey,
            hdrLog = desiredHdrLogMode,
            stabilization = desiredStabilizationMode,
            captureFormat = desiredCaptureFormat,
            aspectRatio = desiredGraphAspectRatio,
            mode = desiredGraphClass,
        )
        val graphRequestNowMs = SystemClock.elapsedRealtime()
        if (latestRequestedCameraGraphKey != desiredGraphKey) {
            latestRequestedCameraGraphKey = desiredGraphKey
            latestCameraGraphRequestAtMs = graphRequestNowMs
            latestCameraGraphRequestRequiresDebounce = previousMode == cameraState.activeMode
            // Restart the quiet-period timer from the last actual graph selection. Sensor and
            // telemetry ticks for the same selection deliberately do not extend the debounce.
            cancelPresentedGraphTransition()
        }
        // Dynamic range is a stream property. A repeating CaptureRequest cannot turn an 8-bit
        // encoder surface into a 10-bit one, so an HDR/LOG change must create a new session.
        val needsRebind = desiredLensFacing != boundLensFacing ||
                desiredResolution != boundResolution ||
                desiredFrameRate != boundFrameRate ||
                desiredLensGraphKey != boundLensGraphKey ||
                desiredHdrLogMode != boundHdrLogMode ||
                desiredStabilizationMode != boundStabilizationMode ||
                desiredCaptureFormat != boundCaptureFormat ||
                desiredGraphAspectRatio != boundAspectRatio ||
                desiredGraphClass != boundGraphClass
        deferredNavigationGraphKey = null
        if (needsRebind) {
            if (shouldDeferCameraBind(
                    cameraPresent = camera != null,
                    desired = desiredGraphKey,
                    pending = pendingCameraBindGraphKey,
                    exhausted = exhaustedCameraBindGraphKey,
                )
            ) {
                return
            }
            val quietRemainingMs = cameraGraphRequestQuietRemainingMs(
                latestCameraGraphRequestAtMs,
                graphRequestNowMs,
                debounceRequired = latestCameraGraphRequestRequiresDebounce,
            )
            if (quietRemainingMs > 0L) {
                schedulePresentedGraphTransition(quietRemainingMs)
                return
            }
            val pipeline = CameraPipelineTelemetry.snapshot()
            val elapsedSinceFirstPresentedMs = pipeline.firstDisplayedFrameAtMs
                .takeIf {
                    it > 0L && pipeline.lastDisplayedBindingGeneration == cameraBindGeneration
                }
                ?.let { SystemClock.elapsedRealtime() - it }
            if (shouldDeferGraphTransitionUntilPresented(
                    cameraPresent = camera != null,
                    currentBindingGeneration = cameraBindGeneration,
                    lastDisplayedBindingGeneration = pipeline.lastDisplayedBindingGeneration,
                    elapsedSinceFirstPresentedMs = elapsedSinceFirstPresentedMs,
                )
            ) {
                schedulePresentedGraphTransition()
                return
            }
            cancelPresentedGraphTransition()
            DiveLog.d(TAG, "applyState: rebinding camera")
            focusSlewGen++
            bindCamera(force = true)
        } else {
            val lensChanged = selectedLens != boundLensValue
            boundLensValue = selectedLens
            if (lensChanged) reportCameraCapabilities()
            boundExpectedFocalLengthMm = activeLensProfile?.focalLengthMm
            releaseCaptureQueuedBehindRevertedGraph()
            applySessionStateWithFocusSlew(cameraState)
        }
    }

    /**
     * Returns whether applying [cameraState] must replace the active CameraX stream graph.
     *
     * This is intentionally based on the same stream properties as [applyState], rather than
     * on the selected mode's name. Several modes (for example Photo, Portrait and Food) share
     * one graph and only change repeating requests. Treating those selections as graph changes
     * made the UI wait for an IDLE -> STREAMING edge which correctly never happened, leaving a
     * captured transition frame permanently over a healthy preview.
     */
    fun requiresCameraGraphReplacement(cameraState: CameraState): Boolean {
        if (!cameraInitializationComplete || camera == null) return false
        val lensFacing = desiredLensFacing(cameraState)
        val directCamera2Armed = isDirectCamera2Selection(cameraState)
        val detachedVideoRecorderArmed = directCamera2Armed ||
            cameraState.activeMode == com.mobiledivecontrol.core.CameraModeId.Hyperlapse
        val resolution = previewBindingResolution(
            desiredResolutionValue(cameraState),
            directCamera2Armed,
        )
        val frameRate = frameRateSessionKey(cameraState)
        val hdrLogMode = resolvedSessionHdrLogMode(cameraState)
        val graphClass = cameraGraphClass(
            mode = cameraState.activeMode,
            detachedVideoRecorderArmed = detachedVideoRecorderArmed,
            maximumInformationLog =
                VideoDynamicRangePolicy.usesMaximumInformationStreamGraph(hdrLogMode),
        )
        return lensFacing != boundLensFacing ||
            resolution != boundResolution ||
            frameRate != boundFrameRate ||
            physicalStreamGraphKey(cameraState) != boundLensGraphKey ||
            hdrLogMode != boundHdrLogMode ||
            stabilizationGraphKey(cameraState) != boundStabilizationMode ||
            captureGraphKey(cameraState) != boundCaptureFormat ||
            cameraGraphAspectRatio(cameraState.activeMode.captureType, currentValue(cameraState, ".aspect_ratio")) != boundAspectRatio ||
            graphClass != boundGraphClass
    }

    // ── Focus slew ────────────────────────────────────────────────────────────────────────
    // The wheel moves the focus TARGET in sensitivity-sized strides, but the lens itself must
    // visit every 0.01 tick on the way — a glide, never a jump. Field-asked: "move through
    // each step, just at a greater rate". ~60 ticks/s, so a max-sensitivity click (11 ticks)
    // glides in ~180 ms and a full sweep takes ~1.7 s of continuous motion.

    private var focusSlewGen = 0
    private var lensFocusApplied: String? = null

    /** The exposure envelope the running pipeline negotiated, inherited on session takeover. */
    @Volatile private var lastAeFpsRange: android.util.Range<Int>? = null
    @Volatile private var lastAntibandingMode: Int? = null

    /** Last 3A settings actually pushed, so re-applying an unchanged value never disturbs them. */
    private var lastAppliedFlash: String? = null

    /** The last lens position we asked for — the thing [lastObservedVendorLensPos] must converge to. */
    @Volatile private var lastCommandedLensPos: Int? = null

    /**
     * Autofocus that HOLDS.
     *
     * Continuous AF re-hunts on its own, which underwater reads as the camera second-guessing
     * the diver: hand focus to auto and the plane you carefully set drifts away while nothing
     * in front of the lens has changed. Instead auto means "keep this plane until the camera
     * actually moves, then find the subject again" — the housing's own motion is the cue, taken
     * from the gyroscope, because it is the one signal that is about the CAMERA rather than
     * about the scene (fish swim past; that is not a reason to refocus).
     */
    /**
     * The plane autofocus is holding, in diopters, or null while a search is in flight.
     *
     * Once a search converges we stop asking the HAL to autofocus and simply command the plane
     * it found. That is what makes "auto" actually hold: a repeating request carrying AF_MODE
     * AUTO gets rebuilt whenever anything else in the session changes — a depth reading, a
     * battery tick — and each rebuild restarts the search, which walked the lens to infinity
     * while the housing sat still. A commanded distance is immune to that.
     */
    @Volatile private var afHoldDiopters: Float? = null

    /** True only while our smooth contrast pull is running; steady auto focus always holds. */
    @Volatile private var afTracking = false

    /** Camera2 AF trigger state: continuous while tracking, locked while the scene is steady. */
    @Volatile private var afLocked = false
    @Volatile private var afLockPending = false
    @Volatile private var afLockRequestedAtMs = 0L
    @Volatile private var afLockEligibleAtMs = 0L

    /** Contrast of the plane we deliberately landed on, used to detect a genuinely new scene. */
    @Volatile private var afHoldSharpness: Double? = null
    @Volatile private var afHoldStartedAtMs = 0L
    @Volatile private var lastAfHoldMonitorAtMs = 0L
    private var afSharpnessLossSamples = 0

    /**
     * A capture request kept alive for the duration of a ramp, so a focus step costs one key
     * write instead of rebuilding white balance, exposure, tonemap and zoom every frame. That
     * rebuild measured ~45 ms per step, which stretched every 16 ms tick to ~60 ms and made
     * every ramp run roughly three times slower than the rate the diver had chosen.
     */
    private var focusRampBuilder: CaptureRequest.Builder? = null
    private var focusRampSession: CameraCaptureSession? = null

    /**
     * Command a focus plane cheaply, reusing the ramp builder. False if no session owns it.
     *
     * The cached builder carries the SAME look as the full repeating request — white balance,
     * ISO/shutter, EV, tonemap, flash — via [populateSessionLook]. It used to carry a bare
     * template, so every focus step wiped the manual exposure settings off the frame (AWB back
     * to auto, AE back on) until the next full rebuild. The cache is invalidated whenever the
     * full request is submitted, so a settings change costs one rebuild on the next focus step
     * and each step after that is still a single key write.
     */
    private fun commandFocusDistance(diopters: Float): Boolean {
        val session = cam2Session ?: return false
        if (focusRampBuilder == null || focusRampSession !== session) {
            focusRampBuilder = runCatching {
                session.device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).also { b ->
                    cam2Surfaces.forEach { surface -> b.addTarget(surface) }
                    CameraControls.writeFocus(Camera2RequestSink(b), disableAf = true,
                        trigger = CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                    b.set(
                        CaptureRequest.CONTROL_CAPTURE_INTENT,
                        CameraMetadata.CONTROL_CAPTURE_INTENT_PREVIEW,
                    )
                    lastAeFpsRange?.let { r -> b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, r) }
                    lastAntibandingMode?.let { m ->
                        b.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, m)
                    }
                    camera?.let { cam ->
                        applyNativeZoom(b, latestState, cam)
                        populateSessionLook(b, latestState, cam)
                    }
                }
            }.getOrNull()
            focusRampSession = session
        }
        val builder = focusRampBuilder ?: return false
        return runCatching {
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, diopters)
            session.setRepeatingRequest(builder.build(), sessionCaptureCallback, cameraRequestHandler)
            true
        }.getOrDefault(false)
    }

    /** Newest focus measure from the analysis stream: higher means more contrast, i.e. sharper. */
    @Volatile private var latestSharpness: Double = 0.0

    private fun seedUnderwaterWhiteBalance(cameraState: CameraState, nowMs: Long): Boolean {
        // On a persisted-AU app restart there is no same-session anchor yet. Stay on OEM AWB
        // until it reports a real value; commanding an arbitrary 6500 K first caused the most
        // visible colour jump in the device trace and contaminated the estimator's first frame.
        val anchorKelvin = lastAutoWbAnchor?.kelvin
        val meteredKelvin = cameraState.meteredExposure.wbKelvin
        val seedKelvin = (anchorKelvin ?: meteredKelvin)?.coerceIn(
            CameraCatalog.WB_MIN_KELVIN,
            CameraCatalog.WB_MAX_KELVIN,
        ) ?: return false
        underwaterWbEstimator.reset(seedKelvin, 0.0, nowMs)
        underwaterWbSolution = UnderwaterWhiteBalanceSolution(
            kelvin = seedKelvin,
            tintDuv = 0.0,
            confidence = if (lastAutoWbAnchor != null) 0.35 else 0.0,
            diveLightProbability = 0.0,
        )
        underwaterCommandSolution = underwaterWbSolution
        lastUnderwaterAnalysisAtMs = 0L
        lastUnderwaterCommandAtMs = nowMs
        underwaterTraceExecutor.execute {
            underwaterTrace.start(nowMs, System.currentTimeMillis())?.let { file ->
                DiveLog.i(TAG, "AU trace started: ${file.absolutePath}")
            }
        }
        DiveLog.i(TAG, "AU seeded at ${seedKelvin}K from OEM AWB")
        return true
    }

    /** Fuse one fresh frame with the low-confidence depth/range prior, then coalesce request writes. */
    private fun updateUnderwaterWhiteBalance(
        observation: UnderwaterFrameObservation?,
        nowMs: Long,
        analysisMicros: Long? = null,
    ) {
        if (!underwaterModeEnabled(latestState)) return
        val current = underwaterWbSolution ?: run {
            if (!seedUnderwaterWhiteBalance(latestState, nowMs)) return
            underwaterWbSolution ?: return
        }
        val freshObservation = observation?.takeIf { nowMs - it.timestampMillis <= 750L }
        val anchor = lastAutoWbAnchor
        val focusCapability = selectedFocusCapability(latestState)
        val focusDiopters = lastObservedFocusDiopters
            ?.takeIf { focusCapability?.usesPublicDiopters == true && it > 0.05f }
        val subjectDistance = focusDiopters?.let { (1.0 / it).coerceIn(0.2, 5.0) }
        val depth = currentDepthMeters()
        val depthConfidence = currentDepthConfidence()
        val rangeConfidence = if (subjectDistance != null) 0.20 else 0.0
        val anchorAge = anchor?.let { (nowMs - it.capturedAtMs).coerceAtLeast(0L) }
        val observedGains = lastObservedColorGains
        val solution = underwaterWbEstimator.update(
            UnderwaterWhiteBalanceInput(
                observation = freshObservation,
                currentKelvin = current.kelvin,
                currentTintDuv = current.tintDuv,
                autoAnchorKelvin = anchor?.kelvin,
                autoAnchorAgeMillis = anchorAge,
                depthMeters = depth,
                depthConfidence = depthConfidence,
                subjectDistanceMeters = subjectDistance,
                // Public focus distance is a useful ordering cue, but the housing port has not
                // yet been metrically calibrated in water, so it remains a deliberately weak prior.
                subjectDistanceConfidence = rangeConfidence,
                timestampMillis = nowMs,
            ),
        )
        underwaterWbSolution = solution
        val commanded = underwaterCommandSolution ?: current
        val recording = latestState.recording
        val wallMillis = System.currentTimeMillis()
        underwaterTraceExecutor.execute {
            underwaterTrace.record(
                UnderwaterWhiteBalanceTrace.Sample(
                    elapsedMillis = nowMs,
                    wallMillis = wallMillis,
                    recording = recording,
                    depthMeters = depth,
                    depthConfidence = depthConfidence,
                    rangeMeters = subjectDistance,
                    rangeConfidence = rangeConfidence,
                    observation = freshObservation,
                    anchorKelvin = anchor?.kelvin,
                    anchorAgeMillis = anchorAge,
                    estimate = solution,
                    command = commanded,
                    appliedRedGain = observedGains?.red?.toDouble(),
                    appliedBlueGain = observedGains?.blue?.toDouble(),
                    analysisMicros = analysisMicros,
                ),
            )
        }
        val commandChanged = abs(solution.kelvin - commanded.kelvin) >= UNDERWATER_COMMAND_KELVIN_EPSILON ||
            abs(solution.tintDuv - commanded.tintDuv) >= UNDERWATER_COMMAND_DUV_EPSILON
        if (commandChanged && !underwaterCaptureFrozen) requestUnderwaterWhiteBalanceApply()
    }

    private fun currentDepthConfidence(): Double {
        val depth = currentDepthMeters() ?: return 0.0
        // Below roughly one pressure-sensor quantisation step, the image estimator must lead.
        val resolvedDepth = (depth / 0.75).coerceIn(0.0, 1.0)
        val baseline = if (latestSurfaceAmbientKpa != null) 1.0 else 0.45
        // SafetyState currently carries no packet timestamp. Do not invent staleness from an
        // unchanged pressure value: a stationary diver legitimately produces the same sample.
        // Even if an old value survives a disconnect, this remains a weak prior and live image
        // evidence continues to lead the estimate.
        return resolvedDepth * baseline
    }

    private fun requestUnderwaterWhiteBalanceApply() {
        if (underwaterApplyPosted || underwaterCaptureFrozen) return
        underwaterApplyPosted = true
        val now = SystemClock.elapsedRealtime()
        val delay = (lastUnderwaterCommandAtMs + UNDERWATER_REQUEST_INTERVAL_MS - now).coerceAtLeast(0L)
        cameraRequestHandler.postDelayed(underwaterApply@{
            underwaterApplyPosted = false
            if (!underwaterCaptureFrozen && underwaterModeEnabled(latestState)) {
                val estimate = underwaterWbSolution ?: return@underwaterApply
                val commanded = underwaterCommandSolution
                val changed = commanded == null ||
                    abs(estimate.kelvin - commanded.kelvin) >= UNDERWATER_COMMAND_KELVIN_EPSILON ||
                    abs(estimate.tintDuv - commanded.tintDuv) >= UNDERWATER_COMMAND_DUV_EPSILON
                if (changed) {
                    // Publish the command atomically before building its SessionSignature. Any
                    // unrelated state tick now sees the same stable command instead of bypassing
                    // this throttle with the newest sub-threshold estimate.
                    underwaterCommandSolution = estimate
                    lastUnderwaterCommandAtMs = SystemClock.elapsedRealtime()
                    deliverUnderwaterCommand()
                }
            }
        }, delay)
    }

    /**
     * Sends a newly published Auto Underwater command to whatever owns the camera. The direct
     * recorders have no CameraX session and no analysis stream, so depth is their only live
     * input; legacy reached them on the next pressure tick through applyState. Both recorders
     * drop an unchanged request themselves.
     */
    private fun deliverUnderwaterCommand() {
        when {
            cameraNeedsCooling() -> Unit
            camera2EightKRecorder.isBusy -> camera2EightKRecorder.cameraId?.let { id ->
                camera2EightKRecorder.update(resolveLookPlan(latestState, id, LookPipeline.EightK),
                    recorderZoomRatio(latestState, id), manualFocusRequestFor(latestState)?.diopters)
            }
            // Same routing as applyState: a recorder that is being replaced keeps its last look.
            preparedRecorder.ownsCamera -> if (usesPreparedRecorder(latestState)) {
                preparedRecorder.config?.cameraId?.let { preparedRecorder.update(preparedControls(it)) }
            }
            else -> applySessionState(latestState)
        }
    }

    /**
     * Whether a contrast pull is actually reading [latestSharpness] right now.
     *
     * The metric is cheap per frame but it ran on EVERY frame forever, and its value is read
     * only while a pull is searching. Cheap-times-always is the shape that cost the most heat in
     * this file already, so the analyzer skips the measurement entirely when nothing wants it.
     */
    @Volatile private var afPullActive = false

    /** Eases the lens toward the camera's own focus target while autofocus is selected for video. */
    private val afFollower = AutofocusPullFollower()

    /** True while [afFollower] owns the lens: the request carries autofocus off and [afHoldDiopters]. */
    @Volatile private var afFollowActive = false

    /** Lenses whose results carried no focus target with autofocus off; they keep the camera's own autofocus. */
    private val afFollowUnavailable = java.util.concurrent.ConcurrentHashMap.newKeySet<LensFocusCapabilityProfile>()
    private var afFollowCapability: LensFocusCapabilityProfile? = null
    private var afFollowLastTargetAtMs = 0L
    private var afFollowResultsWithoutTarget = 0
    private var afFollowLastStepNs = 0L
    private var afFollowSpeedState: CameraState? = null
    private var afFollowSpeedNearer = 0.0
    private var afFollowSpeedFarther = 0.0

    /** The zoom an eased zoom step has reached while the eased follow owns the request. */
    @Volatile private var nativeZoomOverride: Float? = null

    /** Phase-detection focus error; unlike `dofSingleData` it keeps updating with autofocus off. */
    private val vendorPhaseErrorKey: CaptureResult.Key<FloatArray>? by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) null else try {
            CaptureResult.Key("com.ss.stats.pdlib.SS_PDAF_OSD_DATA", FloatArray::class.java)
        } catch (_: Exception) {
            null
        }
    }
    private var afFollowNextStartCheckMs = 0L
    /** Running estimate of the subject plane in lens codes while the eased follow runs. */
    private var afFollowPlaneCode = Double.NaN

    /** `samsung.android.control.dofSingleData`: element 1 is the lens position phase detection asks for. */
    private val vendorFocusTargetKey: CaptureResult.Key<IntArray>? by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) null else try {
            CaptureResult.Key("samsung.android.control.dofSingleData", IntArray::class.java)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Contrast in the middle of the frame, from the RGBA analysis plane.
     *
     * Deliberately cheap: a horizontal gradient over a subsampled centre crop. It is not an
     * image-quality metric, only a monotone "is this sharper than that" signal for finding the
     * plane a subject sits on, so precision matters far less than costing nothing per frame.
     */
    private fun centreSharpness(image: androidx.camera.core.ImageProxy): Double {
        return try {
            val plane = image.planes.firstOrNull() ?: return latestSharpness
            focusSharpness(plane.buffer, image.width, image.height, plane.rowStride,
                plane.pixelStride.coerceAtLeast(1), image.format == android.graphics.ImageFormat.YUV_420_888,
                latestSharpness)
        } catch (_: Exception) {
            latestSharpness
        }
    }

    /**
     * Two consecutive soft samples release a held plane even with a stationary housing.
     */
    private fun observeHeldFocusSharpness(sharpness: Double, sampledAtMs: Long) {
        cameraRequestHandler.post {
            if (manualFocusRequestFor(latestState) != null || !afLocked || afTracking) {
                afSharpnessLossSamples = 0
                return@post
            }
            if (sampledAtMs - afHoldStartedAtMs < AF_HOLD_MONITOR_GRACE_MS) return@post

            val baseline = afHoldSharpness
            if (baseline == null || baseline <= 0.0) {
                afHoldSharpness = sharpness.takeIf { it > 0.0 }
                return@post
            }
            if (AutofocusHoldPolicy.isSustainedFocusLossSample(baseline, sharpness)) {
                afSharpnessLossSamples++
                if (afSharpnessLossSamples >= AutofocusHoldPolicy.SHARPNESS_RELEASE_SAMPLES) {
                    afSharpnessLossSamples = 0
                    if (sampledAtMs - lastSignificantFocusMotionAtMs >= AF_MOTION_SETTLE_MS) {
                        startAutofocusTracking("sustained scene focus loss")
                    }
                }
            } else {
                afSharpnessLossSamples = 0
                if (sharpness > baseline) {
                    // Learn a better reference slowly; never chase ordinary downward noise.
                    afHoldSharpness = baseline * 0.8 + sharpness * 0.2
                }
            }
        }
    }

    /** Horizontal optical field of view for the lens currently feeding the analysis stream. */
    private fun horizontalFovDegrees(): Double = runCatching {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = if (boundLensFacing == CameraSelector.LENS_FACING_FRONT) {
            frontCameraId
        } else {
            activeLensProfile?.physicalCameraId
                ?: activeLensProfile?.logicalCameraId
                ?: backCameraProfile?.logicalCameraId
        } ?: return@runCatching DEFAULT_HORIZONTAL_FOV_DEGREES
        val characteristics = manager.getCameraCharacteristics(cameraId)
        val sensorWidthMm = characteristics
            .get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            ?.width
            ?.toDouble()
            ?: return@runCatching DEFAULT_HORIZONTAL_FOV_DEGREES
        val focalLengthMm = if (boundLensFacing == CameraSelector.LENS_FACING_FRONT) {
            characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                ?.firstOrNull()?.toDouble()
        } else {
            activeLensProfile?.focalLengthMm?.toDouble()
                ?: characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                    ?.firstOrNull()?.toDouble()
        } ?: return@runCatching DEFAULT_HORIZONTAL_FOV_DEGREES
        // The zoom counts from the widest lens and the focal length is the open lens's own, so a
        // tele lens at its own ratio is unzoomed. 2x is a crop of the main lens, not a lens.
        val zoom = latestState.zoomFactor
        val lens = if (zoom <= 1.0) "" else selectedLensValue(latestState)
        val lensRatio = if (lens == "3x" || lens == "5x") requestedZoomRatio(lens) else 1.0
        val effectiveFocal = focalLengthMm * (zoom / lensRatio).coerceAtLeast(1.0)
        2.0 * atan(sensorWidthMm / (2.0 * effectiveFocal)) * 180.0 / Math.PI
    }.getOrDefault(DEFAULT_HORIZONTAL_FOV_DEGREES)

    /** Start Samsung's damped CAF from its current plane, then lock it after convergence. */
    private fun startAutofocusTracking(reason: String) {
        if (manualFocusRequestFor(latestState) != null) return
        val capability = selectedFocusCapability(latestState)
        if (capability?.supportsManualFocus == false) {
            afLocked = true
            afHoldStartedAtMs = 0L
            afTracking = false
            return
        }
        releaseAutofocusForTracking(reason, AF_LOCK_SETTLE_MS)
    }

    /**
     * CANCEL releases a prior one-shot lock; the unchanged CONTINUOUS_VIDEO repeating request
     * then tracks smoothly. Repeated gyro events only extend the settle deadline — no repeated
     * trigger is submitted and no focus operation is restarted while the housing is moving.
     */
    private fun releaseAutofocusForTracking(reason: String, settleMs: Long) {
        if (manualFocusRequestFor(latestState) != null) return
        // The eased follow already tracks every frame; movement needs nothing more from it.
        if (afFollowActive) return
        if (afFollowEligible(latestState)) {
            cameraRequestHandler.post {
                if (!afFollowActive && !startAutofocusFollow(reason)) releaseAutofocusToCamera(reason, settleMs)
            }
            return
        }
        releaseAutofocusToCamera(reason, settleMs)
    }

    private fun releaseAutofocusToCamera(reason: String, settleMs: Long) {
        if (manualFocusRequestFor(latestState) != null || afFollowActive) return
        val wasLocked = afLocked || afLockPending
        val eligibleAt = SystemClock.elapsedRealtime() + settleMs
        if (!wasLocked && afTracking) {
            // A gyro stream may report 50 times per second. Extending one deadline is enough;
            // rebuilding the repeating request for every sample would itself look like pulsing.
            afLockEligibleAtMs = eligibleAt
            return
        }
        afLocked = false
        afLockPending = false
        afTracking = true
        afHoldStartedAtMs = 0L
        val releasingCommandedPlane = afHoldDiopters != null
        afHoldDiopters = null
        afHoldSharpness = null
        afSharpnessLossSamples = 0
        afLockEligibleAtMs = eligibleAt
        if (wasLocked) submitAutofocusTrigger(CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
        // A HAL lock only needs CANCEL. Replacing CameraX's tagged repeating request here
        // also steals the results its flash/AE pre-capture sequence is waiting for.
        if (releasingCommandedPlane) camera?.let { applyCamera2Options(latestState, it) }
        if (wasLocked || reason == "session start" || reason == "entered auto") {
            DiveLog.d(TAG, "Autofocus: tracking ($reason), lock after ${settleMs}ms settle")
        }
    }

    /** One trigger frame; repeating stays IDLE, as required by the Camera2 AF state machine. */
    private fun submitAutofocusTrigger(trigger: Int): Boolean {
        val session = cam2Session ?: return false
        if (cam2Surfaces.isEmpty()) return false
        return try {
            val builder = session.device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            cam2Surfaces.forEach { builder.addTarget(it) }
            builder.set(
                CaptureRequest.CONTROL_CAPTURE_INTENT,
                CameraMetadata.CONTROL_CAPTURE_INTENT_PREVIEW,
            )
            CameraControls.writeFocus(Camera2RequestSink(builder), trigger = trigger)
            lastAeFpsRange?.let { builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            lastAntibandingMode?.let {
                builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, it)
            }
            camera?.let { bound ->
                applyNativeZoom(builder, latestState, bound)
                populateSessionLook(builder, latestState, bound)
            }
            session.capture(builder.build(), sessionCaptureCallback, cameraRequestHandler)
            if (trigger == CameraMetadata.CONTROL_AF_TRIGGER_START) {
                afLockPending = true
                afLockRequestedAtMs = SystemClock.elapsedRealtime()
                DiveLog.d(TAG, "Autofocus: one-shot lock requested")
            }
            true
        } catch (error: Exception) {
            Log.w(TAG, "Autofocus trigger $trigger failed: ${error.message}")
            false
        }
    }

    /** Lock only after CAF reports a settled plane; a timeout covers HALs omitting the state. */
    private fun observeAutofocusState(result: TotalCaptureResult, now: Long) {
        if (!afLockPending && (afLocked || !afTracking || now < afLockEligibleAtMs)) return
        if (manualFocusRequestFor(latestState) != null) return
        val state = result.get(CaptureResult.CONTROL_AF_STATE)
        if (afLockPending) {
            val lockedByHal = afLockConfirmedByHal(state)
            val timedOut = now - afLockRequestedAtMs >= AF_LOCK_RESULT_TIMEOUT_MS
            if (lockedByHal || timedOut) {
                afLockPending = false
                afLocked = true
                afTracking = false
                afHoldStartedAtMs = now
                afHoldSharpness = latestSharpness.takeIf { it > 0.0 }
                afSharpnessLossSamples = 0
                DiveLog.d(
                    TAG,
                    "Autofocus: locked state=$state${if (timedOut && !lockedByHal) " (HAL timeout)" else ""}",
                )
            }
            return
        }
        // Video keeps the camera's continuous autofocus and never locks it (9 Dec 2026, S25): a lock
        // taken while the camera was still scanning froze a soft plane, and each release restarted
        // the scan. The pre 22 November build ran continuous autofocus with no triggers.
        if (latestState.activeMode.captureType == CameraCaptureType.Video) return
        // The settle fallback fires in any AF state: a low-contrast scene can leave CAF in
        // PASSIVE_SCAN or PASSIVE_UNFOCUSED, and the hold must still engage there.
        if (afLockStartDue(state, settleTimedOut = now - afLockEligibleAtMs >= AF_LOCK_RESULT_TIMEOUT_MS)) {
            submitAutofocusTrigger(CameraMetadata.CONTROL_AF_TRIGGER_START)
        }
    }

    /** Video on the shared session only: stills need the camera library to own the request. */
    private fun afFollowAllowed(state: CameraState): Boolean =
        state.activeMode.captureType == CameraCaptureType.Video && !usesPreparedRecorder(state)

    private fun afFollowEligible(state: CameraState): Boolean {
        if (!AF_FOLLOW_ENABLED) return false
        if (!afFollowAllowed(state) || preparedRecorder.ownsCamera || manualFocusRequestFor(state) != null) return false
        if (cam2Session == null || cam2Surfaces.isEmpty() || camera == null) return false
        if (vendorPhaseErrorKey == null || lastObservedVendorLensPos == null) return false
        val capability = selectedFocusCapability(state) ?: return false
        if (!capability.supportsManualFocus || capability in afFollowUnavailable) return false
        val calibration = lensCalibration(capability)
        return calibration.fit != null && calibration.travel != null
    }

    /**
     * Take the lens from the camera exactly where it stands and ease it toward the camera's own
     * focus target from then on. Runs on the camera request thread.
     */
    private fun startAutofocusFollow(reason: String): Boolean {
        val state = latestState
        if (!afFollowEligible(state)) return false
        val boundCamera = camera ?: return false
        val capability = selectedFocusCapability(state) ?: return false
        val travel = lensCalibration(capability).travel ?: return false
        val seed = (actuatorDiopters(capability) ?: return false).coerceIn(0.0, travel.near.toDouble())
        afSearchGen++
        afPullActive = false
        afLocked = false
        afLockPending = false
        afTracking = false
        afHoldStartedAtMs = 0L
        afHoldSharpness = null
        afSharpnessLossSamples = 0
        afFollower.reset(seed)
        afHoldDiopters = seed.toFloat()
        afFollowCapability = capability
        afFollowLastTargetAtMs = SystemClock.elapsedRealtime()
        afFollowResultsWithoutTarget = 0
        afFollowLastStepNs = 0L
        afFollowSpeedState = null
        afFollowPlaneCode = Double.NaN
        afFollowActive = true
        nativeFocusActive = true
        if (!submitNativeRepeatingRequest(state, boundCamera)) {
            stopAutofocusFollow("request refused", unavailable = true)
            return false
        }
        DiveLog.d(TAG, "Autofocus: eased follow from ${"%.2f".format(seed)} dpt ($reason)")
        return true
    }

    /** Hand focus back to the camera's own continuous autofocus. Runs on the camera request thread. */
    private fun stopAutofocusFollow(reason: String, unavailable: Boolean = false) {
        if (!afFollowActive) return
        if (unavailable) afFollowCapability?.let { afFollowUnavailable.add(it) }
        afFollowActive = false
        afFollowCapability = null
        nativeZoomOverride = null
        DiveLog.d(TAG, "Autofocus: eased follow ended ($reason)")
        if (manualFocusRequestFor(latestState) != null) return
        afHoldDiopters = null
        afTracking = true
        afLockEligibleAtMs = SystemClock.elapsedRealtime() + AF_LOCK_SETTLE_MS
        if (camera != null) applySessionState(latestState, force = true)
    }

    /** One capture result while the eased follow owns the lens: read the target, move the lens a step. */
    private fun observeAutofocusFollow(result: TotalCaptureResult) {
        val state = latestState
        val capability = afFollowCapability
        if (capability == null || !afFollowAllowed(state) || manualFocusRequestFor(state) != null ||
            selectedFocusCapability(state) != capability
        ) {
            stopAutofocusFollow("focus source changed")
            return
        }
        val calibration = lensCalibration(capability)
        val fit = calibration.fit
        val travel = calibration.travel
        if (fit == null || travel == null || fit.first == 0.0) {
            stopAutofocusFollow("no lens calibration")
            return
        }
        val nowMs = SystemClock.elapsedRealtime()
        // The camera's focus target (`dofSingleData`) freezes once autofocus is off (one value for
        // 17 s, 9 Dec 2026); the phase-detection error does not. Lens code minus the scaled error
        // estimates the subject plane wherever the lens is, so that estimate is what gets smoothed.
        val phaseError = vendorPhaseErrorKey?.let { key -> runCatching { result.get(key) }.getOrNull() }?.getOrNull(0)
        val lensCode = lastObservedVendorLensPos
        var measured = Double.NaN
        if (phaseError != null && phaseError.isFinite() && lensCode != null) {
            val plane = lensCode - PD_CODES_PER_UNIT * phaseError
            afFollowPlaneCode = if (afFollowPlaneCode.isNaN()) plane
                else afFollowPlaneCode + PD_TARGET_BLEND * (plane - afFollowPlaneCode)
            val targetCode = if (kotlin.math.abs(afFollowPlaneCode - lensCode) < PD_HOLD_CODES) lensCode.toDouble()
                else afFollowPlaneCode
            measured = ((targetCode - fit.second) / fit.first).coerceIn(0.0, travel.near.toDouble())
            afFollowLastTargetAtMs = nowMs
            afFollowResultsWithoutTarget = 0
        } else if (++afFollowResultsWithoutTarget >= AF_FOLLOW_TARGET_TIMEOUT_RESULTS &&
            nowMs - afFollowLastTargetAtMs > AF_FOLLOW_TARGET_TIMEOUT_MS
        ) {
            stopAutofocusFollow("camera reports no focus target", unavailable = true)
            return
        }
        val stampNs = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
        val previousNs = afFollowLastStepNs
        if (previousNs != 0L && stampNs <= previousNs) return
        afFollowLastStepNs = stampNs
        val dt = if (previousNs == 0L) 0.0 else (stampNs - previousNs) / 1e9
        val near = travel.near.toDouble()
        if (afFollowSpeedState !== state) {
            // The ramp settings are the diver's: read them once per state, not once per frame.
            afFollowSpeedState = state
            val key = manualFocusSettingKey(state)
            fun speed(inward: Boolean): Double {
                val level = key?.let { CameraCatalog.focusRampLevel(state, it, inward = inward) } ?: 60
                return near * 1000.0 / rampDurationForLevel(level)
            }
            afFollowSpeedNearer = speed(true)
            afFollowSpeedFarther = speed(false)
        }
        val maxSpeed = if (afFollower.towardNear) afFollowSpeedNearer else afFollowSpeedFarther
        val command = afFollower.step(measured, dt, maxSpeed, near, travel.far.toDouble())?.toFloat() ?: return
        afHoldDiopters = command
        if (!commandFocusDistance(command)) camera?.let { submitNativeRepeatingRequest(state, it) }
    }

    /** Generation counter so a new search or a manual input cancels one in flight. */
    private var afSearchGen = 0

    /**
     * Autofocus that travels at the DIVER'S pace.
     *
     * The HAL's own search cannot be slowed — its speed keys are not exposed to us — and left to
     * itself it snaps the lens onto the subject, which is exactly the jolt the ramp settings
     * exist to prevent. So the decision stays with contrast (the same signal autofocus uses) but
     * the travel is ours: the lens pulls at the Inward or Outward Focus Ramp rate, watching the
     * centre of the frame sharpen, and stops on the peak. Overshooting slightly and settling
     * back is what a focus puller does, and it reads far better than arriving abruptly.
     */
    private fun runRampedAutofocus(reason: String) {
        val capability = selectedFocusCapability(latestState) ?: return
        val travel = lensCalibration(capability).travel ?: return
        if (manualFocusRequestFor(latestState) != null) return
        val startValue = dialValueForCurrentLens(capability)
            ?: afHoldDiopters?.let { travel.dial(it.toDouble()) }
            ?: return

        afSearchGen++
        afPullActive = true
        val gen = afSearchGen
        afTracking = true

        fun command(value: Double) {
            val diopters = travel.diopters(value)
            afHoldDiopters = diopters
            if (!commandFocusDistance(diopters)) {
                camera?.let { submitNativeRepeatingRequest(latestState, it) }
            }
        }

        // Which way is the subject? A short probe outward, judged on contrast.
        val probe = (startValue + AF_PROBE_STEP).coerceAtMost(1.0)
        val baseline = latestSharpness
        command(probe)
        cameraRequestHandler.postDelayed({
            if (gen != afSearchGen) return@postDelayed
            val outward = latestSharpness >= baseline
            val direction = if (outward) 1.0 else -1.0
            val level = manualFocusSettingKey(latestState)?.let { key ->
                CameraCatalog.focusRampLevel(latestState, key, inward = !outward)
            } ?: 60
            // Rate comes from the CLOCK, not from counting ticks. Each tick does real work
            // (building and submitting a capture request), so a tick is never exactly 16 ms;
            // accumulating a fixed step per tick therefore ran the pull slower than the setting
            // asked for. Interpolating against elapsed time makes the travel rate exact, and
            // identical to the rate the AF-to-rail pull already uses.
            val durationMs = rampDurationForLevel(level).toDouble()
            val startedAtMs = SystemClock.elapsedRealtime()

            var best = latestSharpness
            var bestValue = startValue
            var falling = 0

            fun step() {
                if (gen != afSearchGen) return
                val elapsed = (SystemClock.elapsedRealtime() - startedAtMs).toDouble()
                val value = startValue + direction * (elapsed / durationMs)
                if (value !in 0.0..1.0) {
                    finishRampedAutofocus(gen, bestValue, best, travel, reason)
                    return
                }
                command(value)
                val sharp = latestSharpness
                if (sharp > best) {
                    best = sharp
                    bestValue = value
                    falling = 0
                } else if (sharp < best * AF_PEAK_DROP) {
                    falling++
                    if (falling >= AF_PEAK_CONFIRM) {
                        finishRampedAutofocus(gen, bestValue, best, travel, reason)
                        return
                    }
                } else {
                    falling = 0
                }
                cameraRequestHandler.postDelayed({ step() }, FOCUS_SLEW_TICK_MS)
            }
            step()
        }, AF_PROBE_SETTLE_MS)
    }

    /**
     * Land on the sharpest plane and keep it there. Samsung's continuous-video AF kept scanning
     * after convergence on the test device (the vendor lens position oscillated while the scene
     * and public focus distance were unchanged), producing the visible pulse this search exists
     * to avoid. Gyroscope motion or sustained sharpness loss starts the next smooth pull.
     */
    private fun finishRampedAutofocus(
        gen: Int,
        bestValue: Double,
        bestSharpness: Double,
        travel: OpticalFocusTravel,
        reason: String,
    ) {
        if (gen != afSearchGen) return
        // The search is over; stop measuring until the next one asks.
        afPullActive = false
        val landed = travel.diopters(bestValue)
        afHoldDiopters = landed
        afHoldSharpness = bestSharpness.takeIf { it > 0.0 }
        afHoldStartedAtMs = SystemClock.elapsedRealtime()
        afSharpnessLossSamples = 0
        afTracking = false
        camera?.let { submitNativeRepeatingRequest(latestState, it) }
        DiveLog.d(
            TAG,
            "Autofocus: held at ${"%.2f".format(landed)} dpt (dial ${"%.2f".format(bestValue)}, $reason)",
        )
    }

    /** True while a cinematic AF<->manual pull is in flight, so the wheel may retarget it. */
    @Volatile private var cinematicPull = false

    /** The value an in-flight glide is racking toward; null when no glide is running. */
    @Volatile private var focusSlewTarget: String? = null

    /** The part of an AF->manual seed offset still to decay at one tick's dial value. */
    private class FocusSlewResidual(val gen: Int, val dial: Double, val diopters: Double)

    /** Set only while a pull that started beyond calibrated infinity is running. */
    @Volatile private var focusSlewResidual: FocusSlewResidual? = null

    /** The running pull's residual for this dial value; 0 when none applies. */
    private fun focusSlewResidualFor(dial: Double): Double =
        focusSlewResidual?.takeIf { it.gen == focusSlewGen && it.dial == dial }?.diopters ?: 0.0

    /** The lens's last reported plane, for seeding the AF→manual glide. */
    @Volatile private var lastObservedFocusDiopters: Float? = null

    /** The lens's last reported VCM position, for seeding the AF→manual handoff. */
    @Volatile private var lastObservedVendorLensPos: Int? = null

    /** The HAL's own sensor→sRGB matrix while AWB ran auto — the anchor for manual kelvin WB. */
    @Volatile private var lastAutoColorTransform: android.hardware.camera2.params.ColorSpaceTransform? = null

    /**
     * The HAL's OWN white-balance rendering, latched only while white balance is genuinely auto
     * (no manual kelvin, no underwater filter — otherwise the result would echo our own writes
     * back to us as if they were the HAL's truth).
     *
     * [lastAutoWbAnchor] pairs the HAL's AWB kelvin estimate with the gains it applied on the
     * same telemetry tick. That pair is a measured point on THIS sensor's true CCT-to-gains
     * curve, and it is what makes manual white balance colour-match the Auto readout: "A 4500K"
     * converting to manual 4500K must render the identical frame, which no idealised black-body
     * fit can promise but the HAL's own gains at 4500K do by definition.
     */
    @Volatile private var lastAutoColorGains: RggbChannelVector? = null
    /** Actual gains echoed by the HAL, including in AU; used to diagnose device-side clamping. */
    @Volatile private var lastObservedColorGains: RggbChannelVector? = null
    @Volatile private var lastAutoWbAnchor: WbAnchor? = null

    /**
     * The HAL's own white-balance rendering at one known kelvin: the AWB estimate with the gains
     * AND colour transform it applied on the same telemetry tick. This is the continuity anchor
     * for manual white balance — at the anchor kelvin the manual pipeline must reproduce this
     * frame exactly, or Auto-to-manual conversion visibly jumps.
     *
     * A NOTE ON THE VENDOR ROUTE, tried and rejected: writing the native pair
     * (CONTROL_AWB_MODE=101 + samsung.android.control.colorTemperature) from our session IS
     * accepted by this HAL — the result echoes the commanded kelvin and real gains are applied —
     * but only Samsung's GAINS arrive; the illuminant-matched colour matrix their own pipeline
     * adds does not run for third-party clients, so 10000K rendered yellow where the native app
     * renders magenta-warm. Gains can only scale channels; the green-to-magenta axis lives in
     * the TRANSFORM, so the route can never visually match native for us and manual WB now
     * computes the full pipeline itself instead.
     */
    private class WbAnchor(
        val kelvin: Int,
        val gains: RggbChannelVector,
        val transform: android.hardware.camera2.params.ColorSpaceTransform?,
        val capturedAtMs: Long,
    )

    /**
     * A MEASURED point of the native camera's own kelvin-to-gains curve, harvested from the
     * AsShotNeutral tags of DNGs the stock Pro mode saved at known manual kelvins. This is the
     * objective ground truth the user asked for: not a model of what Samsung should do, but a
     * record of what it did, on this exact unit. When the table is present it REPLACES the
     * computed gains (the transform math then derives from the same measured values), pinned by
     * mired-linear interpolation between points and clamped at the measured ends.
     */
    private class WbCalPoint(
        val kelvin: Double,
        val rGain: Double,
        val bGain: Double,
        /** Post-transform diagonal correction fitted from rendered-output measurements. */
        val tr: Double = 1.0,
        val tb: Double = 1.0,
    )

    /**
     * The HAL's OWN white-balance curve, harvested live: while WB is on Auto, every telemetry
     * tick pairs the AWB's kelvin estimate with the exact gains and colour transform it applied,
     * EMA-smoothed into 100K buckets and persisted across sessions.
     *
     * This is the curve the field asked for by name: "manual should correct just like auto, but
     * manually." Manual playback inside the harvested span IS the auto correction pinned by
     * hand — converting at the estimate is seamless by identity, and every covered kelvin
     * renders exactly as Auto would render a scene it estimated at that kelvin. Coverage grows
     * with use (dives sweep the cold half naturally); outside it, the calibrated pipeline
     * stands in.
     */
    private class AwbCurvePoint(
        var rGain: Float,
        var greenGain: Float,
        var bGain: Float,
        var transform: FloatArray?,
        var samples: Int,
    )

    private val awbCurve = java.util.concurrent.ConcurrentHashMap<Int, AwbCurvePoint>()
    @Volatile private var awbCurveDirty = false
    @Volatile private var awbCurveSavedAtMs = 0L

    /**
     * When WB was last seen NOT genuinely auto. Harvesting (and anchor latching) waits
     * [WB_AUTO_SETTLE_MS] after this: at the manual-to-Auto switch the first results still ECHO
     * our manual gains while the kelvin estimate already reads the scene — folding those frames
     * into the curve poisoned the buckets around the scene's estimate with manual-dial colour
     * ("why is 5200 so blue": blue-boosting warm-manual gains keyed under the ~5200 estimate).
     */
    @Volatile private var wbManualSeenAtMs = 0L

    @Volatile private var wbCalibration: List<WbCalPoint>? = null

    /**
     * Loads the measured curve from the app's external-files dir, where adb can push it without
     * any permission dance:
     *   /sdcard/Android/data/com.mobiledivecontrol/files/wb_calibration.json
     *   { "points": [ { "kelvin": 2300, "rGain": 1.62, "bGain": 2.88 }, ... ] }
     * Gains are sensor-space, green-normalised — exactly what 1/AsShotNeutral yields.
     */
    private fun loadWbCalibration(): List<WbCalPoint>? {
        val file = java.io.File(context.getExternalFilesDir(null), "wb_calibration.json")
        if (!file.exists()) return null
        val array = org.json.JSONObject(file.readText()).getJSONArray("points")
        val points = (0 until array.length()).map { index ->
            val point = array.getJSONObject(index)
            WbCalPoint(
                point.getDouble("kelvin"),
                point.optDouble("rGain", Double.NaN),
                point.optDouble("bGain", Double.NaN),
                point.optDouble("tr", 1.0),
                point.optDouble("tb", 1.0),
            )
        }.sortedBy { it.kelvin }
        return points.takeIf { it.size >= 2 }?.also {
            DiveLog.i(
                TAG,
                "WB calibration loaded: ${it.size} measured points " +
                    "${it.first().kelvin.toInt()}K..${it.last().kelvin.toInt()}K",
            )
        }
    }

    /** EMA-fold one live AWB sample into its 100K bucket; persist the curve at most every 20 s. */
    private fun harvestAwbCurvePoint(
        estimateKelvin: Int,
        gains: RggbChannelVector,
        transform: android.hardware.camera2.params.ColorSpaceTransform?,
        nowMs: Long,
    ) {
        if (estimateKelvin < 1500 || estimateKelvin > 12000) return
        // Plausibility gate against the sensor model: an AWB sample whose channel ratios sit
        // more than ~50% from the calibrated prediction at its own estimate is an echo of our
        // manual writes or a mid-transition frame, never a real AWB point — reject it rather
        // than average it in.
        sensorCalibratedGains(estimateKelvin)?.let { model ->
            val sampleR = gains.red / ((gains.greenEven + gains.greenOdd) / 2f)
            val sampleB = gains.blue / ((gains.greenEven + gains.greenOdd) / 2f)
            val modelR = model.red / ((model.greenEven + model.greenOdd) / 2f)
            val modelB = model.blue / ((model.greenEven + model.greenOdd) / 2f)
            if (sampleR !in modelR * 0.5f..modelR * 1.5f) return
            if (sampleB !in modelB * 0.5f..modelB * 1.5f) return
        }
        val bucket = ((estimateKelvin + 50) / 100) * 100
        val flat = transform?.let { t ->
            FloatArray(9) { i -> t.getElement(i % 3, i / 3).toFloat() }
        }
        val green = (gains.greenEven + gains.greenOdd) / 2f
        val existing = awbCurve[bucket]
        if (existing == null) {
            awbCurve[bucket] = AwbCurvePoint(gains.red, green, gains.blue, flat, 1)
        } else {
            val a = 0.1f
            existing.rGain += a * (gains.red - existing.rGain)
            existing.greenGain += a * (green - existing.greenGain)
            existing.bGain += a * (gains.blue - existing.bGain)
            if (flat != null) {
                val t = existing.transform
                if (t == null) existing.transform = flat
                else for (i in 0..8) t[i] += a * (flat[i] - t[i])
            }
            existing.samples++
        }
        awbCurveDirty = true
        if (nowMs - awbCurveSavedAtMs > 20_000L) {
            awbCurveSavedAtMs = nowMs
            persistAwbCurveAsync()
        }
    }

    private fun awbCurveFile() = java.io.File(context.getExternalFilesDir(null), "wb_awb_curve.json")

    private fun persistAwbCurveAsync() {
        if (!awbCurveDirty) return
        awbCurveDirty = false
        val snapshot = awbCurve.entries.associate { (k, v) ->
            k.toString() to org.json.JSONObject().apply {
                put("r", v.rGain.toDouble()); put("g", v.greenGain.toDouble()); put("b", v.bGain.toDouble())
                put("n", v.samples)
                v.transform?.let { t -> put("t", org.json.JSONArray(t.map { it.toDouble() })) }
            }
        }
        Thread {
            runCatching {
                awbCurveFile().writeText(org.json.JSONObject(snapshot).toString())
            }
        }.start()
    }

    private fun loadAwbCurve() {
        runCatching {
            val file = awbCurveFile()
            if (!file.exists()) return
            val json = org.json.JSONObject(file.readText())
            json.keys().forEach { key ->
                val bucket = key.toIntOrNull() ?: return@forEach
                val o = json.getJSONObject(key)
                val t = o.optJSONArray("t")?.let { arr -> FloatArray(9) { arr.getDouble(it).toFloat() } }
                awbCurve[bucket] = AwbCurvePoint(
                    o.getDouble("r").toFloat(), o.getDouble("g").toFloat(), o.getDouble("b").toFloat(),
                    t, o.optInt("n", 1),
                )
            }
            if (awbCurve.isNotEmpty()) {
                DiveLog.i(TAG, "AWB curve loaded: ${awbCurve.size} buckets ${awbCurve.keys.min()}K..${awbCurve.keys.max()}K")
            }
        }
    }

    /**
     * The harvested AWB curve evaluated at one kelvin, with the DISTANCE (in mired) from the
     * covered span. Inside the span the value interpolates between buckets (interior gaps lerp
     * across, so the span is continuous); beyond either end the edge value holds flat and the
     * distance grows — the caller uses that distance to FADE the harvested correction out
     * smoothly rather than switching curves on a cliff. One smooth spectrum, no seams.
     */
    private class HarvestedWb(
        val rGain: Float,
        val greenGain: Float,
        val bGain: Float,
        val transform: FloatArray?,
        val distanceMired: Double,
    )

    private fun harvestedWbAt(kelvin: Int): HarvestedWb? {
        if (awbCurve.isEmpty()) return null
        val keys = awbCurve.keys.sorted()
        val lower = keys.lastOrNull { it <= kelvin }
        val upper = keys.firstOrNull { it >= kelvin }
        fun point(bucket: Int) = awbCurve[bucket]!!
        return when {
            lower != null && upper != null && lower != upper -> {
                val lo = point(lower); val hi = point(upper)
                val f = (((1e6 / kelvin) - (1e6 / lower)) / ((1e6 / upper) - (1e6 / lower))).toFloat()
                HarvestedWb(
                    lo.rGain + f * (hi.rGain - lo.rGain),
                    lo.greenGain + f * (hi.greenGain - lo.greenGain),
                    lo.bGain + f * (hi.bGain - lo.bGain),
                    if (lo.transform != null && hi.transform != null) {
                        FloatArray(9) { i -> lo.transform!![i] + f * (hi.transform!![i] - lo.transform!![i]) }
                    } else lo.transform ?: hi.transform,
                    0.0,
                )
            }
            lower != null && upper != null -> point(lower).let {
                HarvestedWb(it.rGain, it.greenGain, it.bGain, it.transform, 0.0)
            }
            else -> {
                val edge = lower ?: upper ?: return null
                val p = point(edge)
                HarvestedWb(
                    p.rGain, p.greenGain, p.bGain, p.transform,
                    kotlin.math.abs(1e6 / kelvin - 1e6 / edge),
                )
            }
        }
    }

    /** Mired-linear interpolation over the measured table, clamped at the measured ends. */
    private fun interpolateWbCal(kelvin: Double, select: (WbCalPoint) -> Double): Double? {
        val lut = wbCalibration ?: return null
        if (kelvin <= lut.first().kelvin) return select(lut.first())
        if (kelvin >= lut.last().kelvin) return select(lut.last())
        val upper = lut.first { it.kelvin >= kelvin }
        val lower = lut.last { it.kelvin <= kelvin }
        if (upper === lower) return select(lower)
        val t = ((1e6 / kelvin) - (1e6 / lower.kelvin)) / ((1e6 / upper.kelvin) - (1e6 / lower.kelvin))
        return select(lower) + t * (select(upper) - select(lower))
    }

    /** The measured gains curve at one kelvin; null when the table is tr/tb-only. */
    private fun measuredWbGains(kelvin: Double): Pair<Double, Double>? {
        val r = interpolateWbCal(kelvin) { it.rGain } ?: return null
        val b = interpolateWbCal(kelvin) { it.bGain } ?: return null
        if (r.isNaN() || b.isNaN()) return null
        return r to b
    }

    /** The measured rendered-output diagonal at one kelvin, when the table carries one. */
    private fun measuredWbTransformFix(kelvin: Double): Pair<Double, Double>? {
        val tr = interpolateWbCal(kelvin) { it.tr } ?: return null
        val tb = interpolateWbCal(kelvin) { it.tb } ?: return null
        if (tr == 1.0 && tb == 1.0) return null
        return tr to tb
    }

    /**
     * This sensor's factory colour calibration, DNG-style: the XYZ-to-sensor matrix at each of
     * the two reference illuminants (calibration transform folded in where present), plus each
     * illuminant's correlated colour temperature. Read once at probe time. This is the same
     * per-unit data Samsung's own pipeline is calibrated from, and it is what lets the manual
     * kelvin dial follow the SENSOR's real colour locus instead of an idealised sRGB black body
     * — the black-body model pins green and so cannot express the green-to-magenta axis at all,
     * which is why 10000K used to render yellow where the native app renders magenta-warm.
     */
    private class SensorColorCalibration(
        val cct1: Double,
        val m1: Array<DoubleArray>,
        val cct2: Double,
        val m2: Array<DoubleArray>,
    )

    @Volatile private var sensorColorCalibration: SensorColorCalibration? = null

    /** AE's last chosen pair, so a lone manual ISO or shutter inherits a sane partner. */
    @Volatile private var lastAeExposureNs: Long? = null
    @Volatile private var lastAeSensitivity: Int? = null

    private fun manualFocusSettingKey(cameraState: CameraState): String? =
        CameraCatalog.settingsFor(cameraState.activeMode, cameraState.deviceVariant)
            .firstOrNull { it.id.endsWith(".manual_focus") }?.id

    private fun applySessionStateWithFocusSlew(cameraState: CameraState) {
        val key = manualFocusSettingKey(cameraState)
        val target = key?.let { cameraState.settingValues[it] ?: "AF" }
        val toNum = target?.toDoubleOrNull()
        // AF -> manual: seed the glide from where the lens ACTUALLY is (last observed
        // diopters, linearly normalised), so manual focus picks up from AF's plane instead
        // of jumping from wherever the value happened to sit before AF took over.
        val appliedNum = lensFocusApplied?.toDoubleOrNull()
        var seedOffset = 0.0
        val fromNum = appliedNum
            ?: if (toNum != null) {
                run {
                    // Where the lens actually IS, inverted through the same linear law, so
                    // leaving AF glides from the plane AF chose instead of jumping.
                    val capability = selectedFocusCapability(cameraState)
                    val travel = capability?.let { lensCalibration(it).travel }
                    // Actuator first — it is exact and never saturates. The reported distance is
                    // only a fallback for hardware that publishes no calibration table.
                    val seed = capability?.let { actuatorDiopters(it) } ?: lastObservedFocusDiopters?.toDouble()
                    // AF can park the glass beyond a measured infinity, where dial() clamps to
                    // 1.0. The pull then starts at the glass and decays that difference to zero.
                    if (seed != null && travel != null) seedOffset = travel.seedOffset(seed)
                    seed?.let { travel?.dial(it) }
                }
            } else {
                null
            }
        // The dial is linear in lens position (and therefore in diopters), so a glide in
        // value space is a glide in optical space: uniform, no acceleration artefacts.
        // Only JUMPS glide — a wheel walking 0.01 at a time is already continuous, and
        // re-smoothing it would let the glass lag the readout.
        // A glide already running toward THIS target must not be restarted: only the target
        // changing may interrupt it. Otherwise the rest of the state still lands, carrying the
        // glide's current focus value so the two never contradict each other.
        val activeGlideTarget = focusSlewTarget
        if (activeGlideTarget != null && activeGlideTarget == target && key != null) {
            val holdValue = lensFocusApplied ?: activeGlideTarget
            applySessionState(
                cameraState.copy(settingValues = cameraState.settingValues + (key to holdValue)),
            )
            return
        }
        // PROVENANCE, NOT MAGNITUDE, decides whether to glide. The Inward/Outward Focus Ramp
        // settings exist for AF<->rail transitions; a wheel-driven walk inside the manual scale
        // must land on the glass as fast as it lands on the readout. With ticks aggregated per
        // frame a fast spin moves further than GLIDE_MIN_JUMP each frame, so a magnitude test
        // would rack every frame at the cinematic rate and leave the lens permanently trailing
        // the diver's hand.
        val fromAf = lensFocusApplied == null || lensFocusApplied == "AF"
        val cinematic = (fromAf != (target == "AF")) || cinematicPull
        // A retarget mid-pull starts from the plane actually commanded, residual included.
        val startOffset = if (appliedNum != null) focusSlewResidualFor(appliedNum) else seedOffset
        // A seed offset is a jump in its own right, however close the two dial values are.
        if (key == null || target == null || fromNum == null || toNum == null ||
            !cinematic || (kotlin.math.abs(toNum - fromNum) <= GLIDE_MIN_JUMP && startOffset == 0.0)
        ) {
            focusSlewGen++
            focusSlewTarget = null
            cinematicPull = false
            lensFocusApplied = target
            applySessionState(cameraState)
            return
        }
        focusSlewGen++
        focusSlewTarget = target
        cinematicPull = true
        val gen = focusSlewGen
        // A focus PULL, not a jump: the lens walks from where it is to where it is going at a
        // CONSTANT rate, one step per frame, through every plane in between. Even speed is the
        // point — easing was tried and read as sluggish at the ends rather than cinematic.
        //
        // The pace is the diver's to choose, and separately per direction: Inward Focus Ramp
        // governs far-to-near, Outward Focus Ramp near-to-far, each 1 (slowest) to 100
        // (fastest). Interruptible throughout: turning the wheel retargets the pull mid-flight.
        val rampCapability = selectedFocusCapability(cameraState)
        val travel = rampCapability?.let { lensCalibration(it).travel }
        // The seed offset is optical travel too: expressed in dial units it paces like the rest.
        val dialSpan = kotlin.math.abs(toNum - fromNum) +
            (travel?.let { kotlin.math.abs(startOffset) / it.near } ?: 0.0)
        // A negative offset means the glass sits beyond infinity, so the pull moves nearer.
        val inward = toNum < fromNum || startOffset < 0.0
        val level = CameraCatalog.focusRampLevel(cameraState, key, inward)
        val fullRackMs = rampDurationForLevel(level)
        val durationMs = (dialSpan * fullRackMs).toLong().coerceIn(MIN_RACK_MS, fullRackMs)
        // Paced by the CLOCK rather than by counting ticks: a tick's work is never free, so
        // accumulating a fixed step per tick ran every ramp slower than the chosen rate.
        val startedAtMs = SystemClock.elapsedRealtime()

        fun stepAt() {
            if (gen != focusSlewGen) return
            val elapsed = (SystemClock.elapsedRealtime() - startedAtMs).toDouble()
            if (elapsed >= durationMs || travel == null) {
                focusSlewResidual = null
                lensFocusApplied = target
                focusSlewTarget = null
                cinematicPull = false
                val base = latestState
                applySessionState(base.copy(settingValues = base.settingValues + (key to target)))
                return
            }
            val fraction = elapsed / durationMs
            val value = fromNum + (toNum - fromNum) * fraction
            val label = String.format(java.util.Locale.US, "%.4f", value)
            lensFocusApplied = label
            // Linear decay to zero at arrival. Published with this tick's dial value so a hold
            // or wheel write of the same value, and every manualFocusRequestFor, carries it too.
            val residual = startOffset * (1.0 - fraction)
            if (startOffset != 0.0) focusSlewResidual = FocusSlewResidual(gen, label.toDouble(), residual)
            val diopters = travel.diopters(value, residual)
            if (!commandFocusDistance(diopters)) {
                val base = latestState
                applySessionState(base.copy(settingValues = base.settingValues + (key to label)))
            }
            cameraRequestHandler.postDelayed({ stepAt() }, FOCUS_SLEW_TICK_MS)
        }
        stepAt()
    }

    fun execute(command: CameraCommand) {
        when (command) {
            CameraCommand.VerifyUhdRates -> {
                val options = uhdRecordingOptions(latestState)
                val candidates = selectedUhdRoutes().filter { it.fps in latestState.capabilities?.pendingUhdRates.orEmpty() &&
                    options.accepts(it) }
                if (!cameraNeedsCooling() && !recordingSessionActive && candidates.isNotEmpty() && !returningFromUhdTest) {
                    returningFromUhdTest = true
                    context.startActivity(Intent(context, UhdRateTestActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("profiles", ArrayList(candidates))
                        .putExtra("recordAudio", options.audio))
                }
            }
            CameraCommand.CapturePhoto -> capturePhoto()
            CameraCommand.PanoramaReviewReady -> Unit
            CameraCommand.ArmPanoramaReviewInput -> Unit
            CameraCommand.SavePanorama -> savePendingPanorama()
            CameraCommand.DeletePanorama -> discardPendingPanoramaReview(deleteFile = true)
            CameraCommand.OpenGallery -> openGallery()
            CameraCommand.RestartCamera -> bindCamera(force = true)
            CameraCommand.ToggleVideoRecording,
            CameraCommand.StartVideoRecording -> startVideoRecording()
            CameraCommand.PauseVideoRecording -> pauseVideoRecording()
            CameraCommand.ResumeVideoRecording -> resumeVideoRecording()
            CameraCommand.StopVideoRecording -> stopVideoRecording()
            CameraCommand.DeleteVideoRecording -> deleteVideoRecording()
            // Preview visibility is reducer state. The URI arrives through RecordingClock when
            // CameraX finalises the segment, so no imperative camera call is required here.
            CameraCommand.PreviewVideoRecording -> Unit
            is CameraCommand.SetZoom -> applyLiveZoom(command.value)
            else -> Unit
        }
    }

    /** Turns CameraX's HDR GL workaround off for this bind only, or back on. Main thread, before bind. */
    @android.annotation.SuppressLint("RestrictedApi")
    private fun applyHdrEncoderRoute(direct: Boolean) {
        val holder = androidx.camera.core.impl.QuirkSettingsHolder.instance()
        // Force-disabling one quirk keeps every other quirk at its device default.
        val wanted = if (direct) {
            androidx.camera.core.impl.QuirkSettings.withQuirksForceDisabled(
                setOf<Class<out androidx.camera.core.impl.Quirk>>(
                    androidx.camera.video.internal.compat.quirk.HdrRepeatingRequestFailureQuirk::class.java,
                ),
            )
        } else androidx.camera.core.impl.QuirkSettingsHolder.DEFAULT
        if (holder.get() == wanted) return
        holder.set(wanted)
        DiveLog.i(TAG, "HDR encoder route: ${if (direct) "direct" else "CameraX default"}")
    }

    /** The graph these flags described is gone: nothing is judged or written on its behalf. */
    private fun clearDirectHdrBinding() {
        boundDirectHdrEncoder = false
        boundSamsungRecording = null
        directHdrBindUnproven = false
        directHdrStallRecoveryPending = false
    }

    /** When the bound graph's live preview last showed a frame (elapsedRealtime, 0 = never). */
    private fun previewHeartbeatAtMs(): Long =
        if (boundPreviewUsesEffect) focusPeakingProcessor?.lastDrawSuccessAtMs ?: 0L else lastDirectFrameAtMs

    private fun noteDirectHdrFailure(reason: String) {
        if (directHdrFirmware.markFailed()) {
            Log.w(TAG, "Direct HDR recording failed ($reason); CameraX GL workaround kept for ${Build.FINGERPRINT}")
            CameraPipelineTelemetry.recordBindWarning("direct HDR failed: $reason")
        }
    }

    /**
     * Both camera outputs silent after the deadline, on a preview that was live when the take began:
     * starting the take stopped the repeating request, the failure the workaround guards.
     */
    private fun checkDirectHdrTake(take: Recording?) {
        if (take == null || activeRecording !== take || !boundDirectHdrEncoder) return
        if (!DirectHdrPolicy.takeStalled(directHdrTakeCleared, previewHeartbeatAtMs(), SystemClock.elapsedRealtime(), PREVIEW_HEARTBEAT_FRESH_MS)) return
        noteDirectHdrFailure("no frame ${DIRECT_HDR_FIRST_FRAME_DEADLINE_MS} ms after record start")
        directHdrStallRecoveryPending = true
        reportRuntimeFailure("HDR recording failed: the camera delivered no frames. Press record again.")
        onCameraCommand?.invoke(CameraCommand.StopVideoRecording) ?: stopVideoRecording()
    }

    /** A camera request is never allowed to disappear into Logcat while the UI implies success. */
    private fun reportRuntimeFailure(message: String) {
        CameraPipelineTelemetry.recordRuntimeFailure(message)
        ContextCompat.getMainExecutor(context).execute {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            onCameraCommand?.invoke(CameraCommand.ReportRuntimeFailure(message))
        }
    }

    @androidx.annotation.OptIn(ExperimentalMimeTypeApi::class)
    private fun bindCamera(
        force: Boolean = false,
        retryAttempt: Boolean = false,
        surfaceReleasePrepared: Boolean = false,
        continuityPrepared: Boolean = false,
    ) {
        if (cameraNeedsCooling()) return
        if (!cameraInitializationComplete) {
            DiveLog.d(TAG, "bindCamera: deferred until camera initialization completes")
            return
        }
        val provider = cameraProvider ?: return
        val owner = lifecycleOwner ?: return
        val previewSurface = previewView ?: return
        if (usesPreparedRecorder(latestState)) {
            bindPreparedRecorder(continuityPrepared)
            return
        }
        if (preparedRecorder.ownsCamera) {
            if (preparedRecorder.isBusy || recordingSegmentFinalizingForReview) return
            if (!continuityPrepared && deferForPreviewContinuity()) return
            if (awaitPreparedFirstFrame()) return
            cancelPreparedFirstFrameWait()
            preparedRecorder.release()
        }
        cancelPresentedGraphTransition()
        if (retryAttempt) {
            pendingCameraBindRetry = null
        } else {
            // Any user-driven state change supersedes a pending recovery for the older graph.
            cancelCameraBindRetry(resetAttempts = true)
        }
        val desiredLensFacing = desiredLensFacing(latestState)
        val selectedCaptureResolution = desiredResolutionValue(latestState)
        val selectedFrameRate = currentValue(latestState, ".frame_rate")
        val desiredFrameRate = frameRateSessionKey(latestState)
        val directCamera2Recording = isDirectCamera2Selection(latestState)
        val detachedVideoRecorderArmed = directCamera2Recording ||
            latestState.activeMode == com.mobiledivecontrol.core.CameraModeId.Hyperlapse
        val desiredResolution = previewBindingResolution(
            selectedCaptureResolution,
            directCamera2Recording,
        )
        val desiredHdrLogMode = resolvedSessionHdrLogMode(latestState)
        val desiredStabilizationMode = stabilizationGraphKey(latestState)
        val graphStillCaptureOutput = detachedStillCaptureOutput ?: readyStillOutput(latestState)
        val desiredCaptureOutputFormat = imageCaptureOutputFormat(graphStillCaptureOutput)
        val desiredCaptureFormat = captureGraphKey(latestState)
        // Ordinary RAW/Ultra HDR previews are capture-ready. Shader-assisted previews retain
        // their compatible graph and use the bounded still transaction when required.
        val desiredAspectRatio = currentValue(latestState, ".aspect_ratio")
        val desiredGraphAspectRatio = cameraGraphAspectRatio(latestState.activeMode.captureType, desiredAspectRatio)
        val maximumInformationLog =
            VideoDynamicRangePolicy.usesMaximumInformationStreamGraph(desiredHdrLogMode)
        val desiredGraphClass = cameraGraphClass(
            mode = latestState.activeMode,
            detachedVideoRecorderArmed = detachedVideoRecorderArmed,
            maximumInformationLog = maximumInformationLog,
        )
        activeLensProfile = selectedLensProfile(latestState)
        val desiredLensGraphKey = physicalStreamGraphKey(latestState)
        val selectedCameraId = selectedCameraIdForBinding(latestState, desiredLensFacing)
        val desiredGraphKey = CameraGraphKey(
            lensFacing = desiredLensFacing,
            cameraId = selectedCameraId,
            resolution = desiredResolution,
            frameRate = desiredFrameRate,
            lens = desiredLensGraphKey,
            hdrLog = desiredHdrLogMode,
            stabilization = desiredStabilizationMode,
            captureFormat = desiredCaptureFormat,
            aspectRatio = desiredGraphAspectRatio,
            mode = desiredGraphClass,
        )
        val focusCapability = selectedFocusCapability(latestState)
        val manualFocusRequest = manualFocusRequestFor(latestState)
        if (desiredLensFacing == CameraSelector.LENS_FACING_BACK) {
            deviceMinFocusDistance = focusCapability?.minFocusDistance ?: activeLensProfile?.minFocusDistance ?: 0f
        } else {
            deviceMinFocusDistance = focusCapability?.minFocusDistance ?: frontCameraMinFocusDistance
        }

        if (!force && desiredLensFacing == boundLensFacing &&
            desiredResolution == boundResolution &&
            desiredFrameRate == boundFrameRate &&
            desiredLensGraphKey == boundLensGraphKey &&
            desiredHdrLogMode == boundHdrLogMode &&
            desiredStabilizationMode == boundStabilizationMode &&
            desiredCaptureFormat == boundCaptureFormat &&
            desiredGraphAspectRatio == boundAspectRatio &&
            desiredGraphClass == boundGraphClass) {
            applySessionState(latestState)
            return
        }

        if (camera != null && !surfaceReleasePrepared) {
            pendingCameraBindGraphKey = desiredGraphKey
            releaseCameraGraphThenBindLatest(provider, owner, previewSurface)
            return
        }

        CameraPipelineTelemetry.recordBindStarted(
            "mode=${latestState.activeMode.name} lens=${selectedLensValue(latestState)} " +
                "capture=$selectedCaptureResolution preview=$desiredResolution " +
                "fps=$selectedFrameRate range=$desiredFrameRate profile=$desiredHdrLogMode " +
                "stabilization=$desiredStabilizationMode " +
                "format=$desiredCaptureFormat aspect=$desiredAspectRatio",
        )
        pendingCameraBindGraphKey = desiredGraphKey
        if (exhaustedCameraBindGraphKey != desiredGraphKey) {
            exhaustedCameraBindGraphKey = null
        }

        val bindGeneration = ++cameraBindGeneration
        val bindingSessionCaptureCallback = createSessionCaptureCallback(bindGeneration)
        sessionCaptureCallback = bindingSessionCaptureCallback

        boundLogCaptureContractSatisfied = false
        maximumInformationRequestModes = MaximumInformationRequestModes()

        val selectorBuilder = CameraSelector.Builder()
            .requireLensFacing(desiredLensFacing)
        selectedCameraId?.let {
            selectorBuilder.addCameraFilter { cameraInfos ->
                cameraInfos.filter { cameraInfo ->
                    Camera2CameraInfo.from(cameraInfo).cameraId == it
                }
            }
        }
        val baseSelector = selectorBuilder.build()
        val lensLabel = selectedLensValue(latestState)
        val vendorPortrait = if (requestsSamsungBlur(latestState) && lensLabel !in rejectedBokehLenses) {
            SamsungPortraitBokeh.resolve(provider, extensionsManager, baseSelector, requestedZoomRatio(lensLabel).toFloat(),
                activeLensProfile?.physicalCameraId?.takeUnless { it == selectedCameraId })
        } else null
        vendorPortrait?.let { resolved ->
            resolvedBokehByLens[lensLabel] = resolved
            DiveLog.i(TAG, "Samsung BOKEH EV lens=$lensLabel range=${resolved.evIndexRange ?: "unsupported"} step=${resolved.evStep}")
        }
        val selector = vendorPortrait?.selector ?: baseSelector
        val previewEffectCompatible = graphStillCaptureOutput == StillCaptureOutput.Jpeg && vendorPortrait == null
        val dedicatedVideoPreview = previewEffectCompatible && !detachedVideoRecorderArmed &&
            (latestState.activeMode == CameraModeId.ProVideo || latestState.activeMode == CameraModeId.Video) &&
            selectedCaptureResolution == "UHD 4K" && CameraCatalog.captureFrameRateFps(selectedFrameRate) == 60
        val surfaceViewPreview = cameraXPreviewUsesSurfaceView(
            vendorPortrait = vendorPortrait != null,
            detachedRecorderArmed = detachedVideoRecorderArmed,
            dedicatedVideoPreview = dedicatedVideoPreview,
        )
        // Graphs with no live shader control feed PreviewView directly where that avoids work: a
        // full-frame GPU copy for every buffer (see previewShaderRequired).
        val plainPreview = !previewShaderRequired(
            latestState.activeMode,
            exposesAssistSetting = currentValue(latestState, ".focus_peaking") != null ||
                currentValue(latestState, ".exposure_display") != null,
            captureFps = CameraCatalog.captureFrameRateFps(selectedFrameRate) ?: 30,
            surfaceViewPreview = surfaceViewPreview,
        )
        // Note: vendor HDR extension (ExtensionMode.HDR) is intentionally NOT used.
        // It blocks Camera2 interop, preventing manual focus/ISO/shutter from working.
        // HDR is applied via Camera2 SCENE_MODE_HDR in applyCamera2Options instead.

        // Check if manual focus is active — if so, disable AF at bind time via Camera2Interop
        val isManualFocus = manualFocusRequest != null
        val physicalCameraId = if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            desiredLensFacing == CameraSelector.LENS_FACING_BACK &&
            selectedCameraId == backCameraProfile?.logicalCameraId &&
            shouldPinPhysicalCameraStream(
                mode = latestState.activeMode,
                manualFocusRequested = manualFocusRequest != null,
            )
        ) {
            activeLensProfile?.physicalCameraId
        } else {
            null
        }
        DiveLog.d(
            TAG,
            "bindCamera: lens=${selectedLensValue(latestState)} cameraId=$selectedCameraId physical=$physicalCameraId minFocus=$deviceMinFocusDistance manual=$isManualFocus transport=${manualFocusRequest?.transport}",
        )

        // The session is configured for the near limit by NOT baking AF_MODE_OFF into it; the
        // one-shot AF sequence then owns focus until the dial leaves 0.00.
        boundMacroStop = false
        val previewBuilder = Preview.Builder()
        if (dedicatedVideoPreview && Build.MODEL.startsWith("SM-S931", ignoreCase = true) &&
            (desiredAspectRatio == "16:9" || desiredAspectRatio == "Full")) {
            previewBuilder.setResolutionSelector(ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy(Size(1920, 1080),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                .build())
        }
        // Keep the display/assist surface SDR while HDR is encoded on its own 10-bit surface.
        if (desiredHdrLogMode == "HDR") previewBuilder.setDynamicRange(DynamicRange.SDR)
        if (currentValue(latestState, ".super_steady") == "On") {
            Camera2Interop.Extender(previewBuilder)
                .setCaptureRequestOption(SamsungSuperSteady.requestKey, 1.toByte())
                .setDeviceStateCallback(object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        runCatching { SamsungSuperSteady.configureCamera(device) }.onFailure { error ->
                            cameraRequestHandler.post { reportRuntimeFailure("Super Steady configuration failed: ${error.message}") }
                        }
                    }
                    override fun onDisconnected(device: CameraDevice) = Unit
                    override fun onError(device: CameraDevice, error: Int) = Unit
                })
        }
        val imageCaptureBuilder = ImageCapture.Builder()
            // The app deliberately owns the live autofocus/hold policy. MAXIMIZE_QUALITY adds
            // CameraX's separate AfTask before every JPEG; on Samsung that task waits forever
            // after our Camera2 focus sequence has already locked the lens. MINIMIZE_LATENCY
            // submits the still immediately, while an explicit quality value preserves the
            // same JPEG compression quality that MAXIMIZE_QUALITY used.
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setJpegQuality(100)
            .setOutputFormat(desiredCaptureOutputFormat)
        val panoramaMode = latestState.activeMode ==
            com.mobiledivecontrol.core.CameraModeId.Panorama
        if (panoramaMode) {
            panoramaResolvedImageCrop = null
            panoramaBufferGeometryLogged = false
        }
        val portraitVideo = latestState.activeMode == com.mobiledivecontrol.core.CameraModeId.PortraitVideo
        val portraitPhoto = latestState.activeMode == com.mobiledivecontrol.core.CameraModeId.Portrait
        val analysisTargetSize = if (panoramaMode) PANORAMA_CAPTURE_SIZE else if (portraitVideo) Size(640, 360) else Size(640, 480)
        val photoFailureReported = AtomicBoolean(false)
        val analysisBuilder = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            // MediaPipe accepts RGB/RGBA. Keeping this one shared 640x480 stream avoids a second
            // CameraX use case and its extra ISP/scaler cost.
            .setOutputImageFormat(if (panoramaMode) ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888 else ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .also { selector -> if (portraitVideo) selector.setAspectRatioStrategy(
                        androidx.camera.core.resolutionselector.AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY) }
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            analysisTargetSize,
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        ),
                    )
                    .build(),
            )
        val selectedGraphCameraInfo = runCatching {
            selector.filter(provider.availableCameraInfos).firstOrNull()
        }.onFailure { error ->
            Log.w(TAG, "Could not resolve selected camera info before graph bind", error)
        }.getOrNull()
        val bindStabilizationMode = selectedGraphCameraInfo?.let { info ->
            requestedVideoStabilizationMode(latestState, info)
        }
        if (portraitPhoto && vendorPortrait == null && selectedGraphCameraInfo != null) {
            val modes = Camera2CameraInfo.from(selectedGraphCameraInfo)
                .getCameraCharacteristic(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)
            val faceMode = modes?.firstOrNull { it == CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE }
                ?: modes?.firstOrNull { it == CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL }
            if (faceMode != null) {
                Camera2Interop.Extender(previewBuilder).setCaptureRequestOption(CaptureRequest.STATISTICS_FACE_DETECT_MODE, faceMode)
                Camera2Interop.Extender(analysisBuilder).setCaptureRequestOption(CaptureRequest.STATISTICS_FACE_DETECT_MODE, faceMode)
            }
        }
        bindStabilizationMode?.let { mode ->
            // Samsung's HAL briefly drains/recreates its producer when EIS is changed on an
            // already-running repeating request. Baking the mode into every stream at session
            // creation keeps the preview continuously supplied during the controlled rebind.
            Camera2Interop.Extender(previewBuilder)
                .setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, mode)
            Camera2Interop.Extender(imageCaptureBuilder)
                .setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, mode)
            Camera2Interop.Extender(analysisBuilder)
                .setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, mode)
        }
        if (latestState.activeMode == com.mobiledivecontrol.core.CameraModeId.Hyperlapse &&
            currentValue(latestState, ".speed") == "Auto"
        ) {
            samsungHyperlapseMotionSpeedKey(selectedCameraId)?.let { key ->
                // 10 is Samsung's Auto value (the native app tests this exact value before
                // consuming recordingSuggestedMotionSpeedMode). Put it on every repeating-use
                // case so CameraX stream sharing cannot silently discard the vendor request.
                Camera2Interop.Extender(previewBuilder).setCaptureRequestOption(key, 10)
                Camera2Interop.Extender(imageCaptureBuilder).setCaptureRequestOption(key, 10)
                Camera2Interop.Extender(analysisBuilder).setCaptureRequestOption(key, 10)
            }
        }
        if (physicalCameraId != null) {
            Camera2Interop.Extender(previewBuilder).setPhysicalCameraId(physicalCameraId)
            Camera2Interop.Extender(imageCaptureBuilder).setPhysicalCameraId(physicalCameraId)
            Camera2Interop.Extender(analysisBuilder).setPhysicalCameraId(physicalCameraId)
        }
        if (isManualFocus) {
            // Set AF_MODE_OFF in the repeating request template at bind time.
            // This is the only reliable way to disable Samsung's AF pipeline -
            // runtime Camera2 interop is accepted but Samsung HAL ignores AF_MODE changes.
            val distance = manualFocusRequest?.takeIf { it.vendorLensPosition == null }?.diopters
            CameraControls.writeFocus(UseCaseRequestSink(Camera2Interop.Extender(previewBuilder)), distance, disableAf = true)
            CameraControls.writeFocus(UseCaseRequestSink(Camera2Interop.Extender(imageCaptureBuilder)), distance, disableAf = true)
            CameraControls.writeFocus(UseCaseRequestSink(Camera2Interop.Extender(analysisBuilder)), distance, disableAf = true)
            manualFocusRequest?.vendorLensPosition?.let { lensPosition ->
                vendorFocusLensPositionKey()?.let { key ->
                    Camera2Interop.Extender(previewBuilder).setCaptureRequestOption(key, lensPosition)
                    Camera2Interop.Extender(imageCaptureBuilder).setCaptureRequestOption(key, lensPosition)
                    Camera2Interop.Extender(analysisBuilder).setCaptureRequestOption(key, lensPosition)
                }
            }
            boundMacroStop = false
            lastAppliedFlash = null
            focusRampBuilder = null
            DiveLog.d(
                TAG,
                "bindCamera: AF_MODE_OFF + diopters=${manualFocusRequest?.diopters} vendorLensPos=${manualFocusRequest?.vendorLensPosition} set at bind time via Extender",
            )
        }
        // Samsung owns the extension's repeating requests and autofocus. Ordinary sessions
        // register all three streams because CameraX can virtualize Preview during sharing,
        // ImageCapture is intermittent, and analysis supplies the live focus handoff.
        if (vendorPortrait == null) {
            Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(bindingSessionCaptureCallback)
            Camera2Interop.Extender(imageCaptureBuilder).setSessionCaptureCallback(bindingSessionCaptureCallback)
            Camera2Interop.Extender(analysisBuilder).setSessionCaptureCallback(bindingSessionCaptureCallback)
        }

        // A dedicated UHD 60 fps graph is never plain (Video above 30 fps and Pro Video keep the
        // effect), so below API 34 it keeps the GL-paced SurfaceView it always had.
        val previewUsesEffect = previewEffectCompatible && !plainPreview
        val target = previewSurface.select(
            if (surfaceViewPreview) PreviewView.ImplementationMode.PERFORMANCE else PreviewView.ImplementationMode.COMPATIBLE,
        )
        // Effect graphs report presentation from their GL swap; a direct SurfaceView graph has
        // only the Camera2 session callback (TextureView graphs keep the frame listener below).
        lastDirectFrameAtMs = 0L
        directCaptureHeartbeat = previewEffectCompatible
        directPresentationTarget = target.takeIf { surfaceViewPreview && !previewUsesEffect }
        var previewRequestGeneration = 0L
        val preview = previewBuilder.build()
            .also { useCase ->
                val provider = Preview.SurfaceProvider { request ->
                    if (bindGeneration != cameraBindGeneration || previewView !== previewSurface) {
                        request.willNotProvideSurface()
                        return@SurfaceProvider
                    }
                    val requestGeneration = ++previewRequestGeneration
                    target.surfaceProvider.onSurfaceRequested(request)
                    // setFrameUpdateListener throws on a PERFORMANCE PreviewView.
                    if (!surfaceViewPreview) {
                        var presented = false
                        val mainExecutor = ContextCompat.getMainExecutor(context)
                        // TextureView delivers frame updates on the UI thread. Plain previews
                        // need only the presentation timestamp after the first frame.
                        val frameExecutor = java.util.concurrent.Executor { frame ->
                            if (!presented || vendorPortrait != null) mainExecutor.execute(frame)
                            else if (plainPreview) frame.run()
                        }
                        target.setFrameUpdateListener(frameExecutor) { timestamp ->
                            if ((vendorPortrait != null || plainPreview) && bindGeneration == cameraBindGeneration &&
                                requestGeneration == previewRequestGeneration && previewView === previewSurface) {
                                CameraPipelineTelemetry.recordDisplayedFrame(bindGeneration, sourceFrameTimestampNs = timestamp)
                                if (vendorPortrait != null && imageAnalysis == null) sampleVendorPortraitGesture(target, bindGeneration)
                            }
                            if (!presented && bindGeneration == cameraBindGeneration &&
                                requestGeneration == previewRequestGeneration && previewView === previewSurface
                            ) {
                                presented = true
                                // TextureView has consumed this replacement's actual frame. StreamState
                                // can remain STREAMING across replacement, so an IDLE edge is not required.
                                DiveLog.i(TAG, "CameraX preview presented: bind=$bindGeneration request=$requestGeneration")
                                // RAW/Ultra HDR preview bypasses the GL processor, which normally
                                // supplies this generation marker. Without it every subsequent
                                // lens/focus graph change waits forever for an already visible frame.
                                if (vendorPortrait == null && !plainPreview) CameraPipelineTelemetry.recordDisplayedFrame(bindGeneration)
                                onPreviewPresented?.invoke()
                            }
                        }
                    }
                }
                useCase.setSurfaceProvider(provider)
                // API 34+ only: below 34 the dedicated UHD 60 fps SurfaceView graph resumes exactly as it always has.
                stoppedPreviewRefresh = if (surfaceViewPreview && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    StoppedPreviewRefresh(bindGeneration, useCase, provider, target)
                } else null
            }
        // Use ResolutionSelector for better resolution support including high-res modes
        val targetSize = when {
            latestState.activeMode == com.mobiledivecontrol.core.CameraModeId.Panorama -> PANORAMA_CAPTURE_SIZE
            latestState.activeMode.captureType == CameraCaptureType.Photo -> resolutionFor(desiredResolution, graphStillCaptureOutput)
            else -> null
        }
        if (targetSize != null) {
            try {
                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            targetSize,
                            ResolutionStrategy.FALLBACK_RULE_NONE,
                        )
                    )
                    .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .build()
                imageCaptureBuilder.setResolutionSelector(resolutionSelector)
            } catch (_: Exception) {
                // Fall back to target resolution if ResolutionSelector not supported
                @Suppress("DEPRECATION")
                imageCaptureBuilder.setTargetResolution(targetSize)
            }
        }

        val capture = imageCaptureBuilder.build()
        val analysis = analysisBuilder.build().also { it ->
            // The analysis stream stays bound wherever the camera allows it: an ImageAnalysis
            // with no analyzer would be INACTIVE, contribute nothing to the repeating request
            // and silence its interop capture callback (the live lens position that seeds the
            // AF handoff). Its frames feed the per-frame consumers below — the pointing
            // recognizer, cinematic AE, panorama, portrait, the preview heartbeat and the
            // underwater WB estimator — each on its own cadence. A frame nobody consumes is
            // closed immediately; nothing is retained.
            it.setAnalyzer(focusAssistExecutor) { image ->
                val now = SystemClock.elapsedRealtime()
                if (!previewEffectCompatible) {
                    CameraPipelineTelemetry.recordDirectPreviewFrame(now)
                }
                val samsungFrameSubmitted = if (panoramaMode && panoramaCaptureActive) {
                    image.image?.let { mediaImage ->
                        samsungPanoramaEngine?.process(mediaImage)
                    } ?: false
                } else {
                    false
                }
                val liveSweepRadians = panoramaSweepRadians
                if (panoramaMode &&
                    !samsungFrameSubmitted &&
                    panoramaCaptureActive &&
                    now - lastPanoramaThumbnailAtMs >= PANORAMA_THUMBNAIL_INTERVAL_MS
                ) {
                    lastPanoramaThumbnailAtMs = now
                    panoramaLastLivePreviewRadians = liveSweepRadians
                    runCatching {
                        decodePanoramaSampledFrame(
                            image,
                            PANORAMA_LIVE_PREVIEW_WIDTH,
                            panoramaCaptureProfile,
                            panoramaCaptureDisplayRotation,
                        )
                    }
                        .onFailure { error -> Log.w(TAG, "Could not update live panorama strip", error) }
                        .getOrNull()
                        ?.let { bitmap ->
                            val generation = panoramaGeneration
                            cameraRequestHandler.post {
                                if (generation == panoramaGeneration && panoramaCaptureActive) {
                                    updatePanoramaContinuousThumbnail(
                                        generation = generation,
                                        bitmap = bitmap,
                                        sweepRadians = liveSweepRadians,
                                    )
                                } else {
                                    bitmap.recycle()
                                }
                            }
                        }
                } else if (panoramaMode && !samsungFrameSubmitted &&
                    !panoramaCaptureActive &&
                    !PanoramaCaptureState.finalizing.value &&
                    now - lastPanoramaThumbnailAtMs >= (if (reduceViewfinderLoad) 250L else PANORAMA_THUMBNAIL_INTERVAL_MS)
                ) {
                    lastPanoramaThumbnailAtMs = now
                    runCatching {
                        decodePanoramaThumbnail(image, activePanoramaDynamicRangeProfile())
                    }
                        .onFailure { error -> Log.w(TAG, "Could not update panorama thumbnail", error) }
                        .getOrNull()
                        ?.let(::publishPanoramaThumbnail)
                }
                if (underwaterModeEnabled(latestState) &&
                    now - lastUnderwaterAnalysisAtMs >= UNDERWATER_ANALYSIS_INTERVAL_MS
                ) {
                    lastUnderwaterAnalysisAtMs = now
                    val analysisStartedNs = SystemClock.elapsedRealtimeNanos()
                    val observation = underwaterFrameAnalyzer.analyze(
                        image,
                        now,
                    )
                    if (observation != null) lastUnderwaterObservation = observation
                    updateUnderwaterWhiteBalance(
                        observation,
                        now,
                        analysisMicros = (SystemClock.elapsedRealtimeNanos() - analysisStartedNs) / 1_000L,
                    )
                }
                val monitorHeldPlane = afLocked && !afTracking && afHoldStartedAtMs > 0L &&
                    now - lastAfHoldMonitorAtMs >= AF_HOLD_MONITOR_INTERVAL_MS
                if (afPullActive || monitorHeldPlane) {
                    val sharpness = centreSharpness(image)
                    latestSharpness = sharpness
                    if (monitorHeldPlane) {
                        lastAfHoldMonitorAtMs = now
                        observeHeldFocusSharpness(sharpness, now)
                    }
                }
                updateCinematicExposure(image)
                if (portraitPhoto && bindGeneration == cameraBindGeneration) portraitTracker?.submit(image, reduceViewfinderLoad) { error ->
                    if (photoFailureReported.compareAndSet(false, true)) {
                        Log.e(TAG, "Portrait preview processing failed", error)
                        cameraRequestHandler.post { reportRuntimeFailure("Portrait preview failed: ${error.message}") }
                    }
                }
                val portraitShader = portraitFrameShader
                if (portraitShader != null && portraitShader.effect != 0 && portraitShader.strength > 0f &&
                    !portraitSegmentationFailed) {
                    runCatching {
                        val segmenter = portraitSegmenter ?: PortraitSegmenter(context).also { portraitSegmenter = it }
                        segmenter.analyze(image, portraitShader, reduceViewfinderLoad && !latestState.recording)
                    }.onFailure { error ->
                        portraitSegmentationFailed = true
                        cameraRequestHandler.post { reportRuntimeFailure("Portrait effects failed: ${error.message}") }
                    }
                }
                val callback = onPointingGesture
                if (!latestState.recording && !panoramaMode && callback != null &&
                    CameraCatalog.pointingGestureArmed(latestState)) {
                    gestureRecognizer().analyze(image, frontCamera = boundLensFacing == CameraSelector.LENS_FACING_FRONT)
                } else {
                    image.close()
                }
            }
        }

        // GPU focus peaking effect — sits in the preview pipeline as a CameraEffect.
        // The shader runs on every preview frame; when peaking is off it's a trivial
        // pass-through (one texture fetch per pixel, negligible cost).
        // Reuse the live GL processor across rebinds: it re-inits per SurfaceRequest
        // (each request's release callback frees only its own surfaces), and keeping it
        // alive means a rebind freezes on the last frame briefly instead of flashing
        // black — this happens on every macro-tail boundary crossing. Only detach()
        // releases it for real.
        val portraitEffectEnabled = portraitVideo && previewEffectCompatible
        val photoEffectEnabled = portraitPhoto && previewEffectCompatible
        if (portraitEffectEnabled != (portraitFrameShader != null) || photoEffectEnabled != (portraitPhotoPreview != null)) {
            focusPeakingProcessor?.suspendForDirectPreview()
            focusPeakingProcessor?.release()
            focusPeakingProcessor = null
            portraitFrameShader = if (portraitEffectEnabled) PortraitFrameShader() else null
            portraitPhotoPreview = if (photoEffectEnabled) PortraitPhotoPreview() else null
            portraitSegmentationFailed = false
        }
        portraitFrameShader?.let { updatePortraitEffect(latestState, it) }
        portraitPhotoPreview?.look = portraitPhotoLook(latestState)
        portraitTracker?.close()
        portraitTracker = portraitPhotoPreview?.let { shader ->
            PortraitLiveTracker(context, shader, selectedGraphCameraInfo, previewSurface.display?.rotation ?: android.view.Surface.ROTATION_0)
        }
        portraitPhotoCapture = if (photoEffectEnabled) PortraitPhotoCapture(context) else null
        val stillEffect = portraitPhotoCapture?.let { processor ->
            object : CameraEffect(IMAGE_CAPTURE, recordingFinalizeExecutor, processor,
                { error -> Log.e(TAG, "Portrait capture processing failed", error) }) {}
        }
        val effect = if (previewUsesEffect) {
            val processor = focusPeakingProcessor
                ?: FocusPeakingSurfaceProcessor(ContextCompat.getMainExecutor(context), portraitPhotoPreview ?: portraitFrameShader).also {
                    focusPeakingProcessor = it
                }
            processor.peakingEnabled = focusAssistEnabled
            processor.reduceViewfinderLoad = reduceViewfinderLoad
            processor.exposureAssistMode = exposureAssistMode(latestState)
            // A SurfaceView has no frame listener: the processor's first successful swap is the
            // presented signal. TextureView effect graphs keep their frame listener.
            val firstFrame: (() -> Unit)? = if (surfaceViewPreview) {
                {
                    // Leave the transition cover in place until EGL queues the new image.
                    target.postOnAnimation {
                        if (bindGeneration == cameraBindGeneration && previewView?.target === target) {
                            DiveLog.i(TAG, "CameraX effect preview presented: bind=$bindGeneration")
                            onPreviewPresented?.invoke()
                        }
                    }
                }
            } else null
            object : CameraEffect(
                if (portraitEffectEnabled) PREVIEW or CameraEffect.VIDEO_CAPTURE else PREVIEW,
                if (portraitEffectEnabled) OUTPUT_OPTION_ONE_FOR_EACH_TARGET else OUTPUT_OPTION_ONE_FOR_ALL_TARGETS,
                TRANSFORMATION_ARBITRARY,
                previewEffectExecutor,
                processor.newBinding(bindGeneration, dedicatedVideoPreview && !autoFpsAllowsVariable(latestState, 60), firstFrame),
                { error -> Log.e(TAG, "Focus peaking effect error", error) },
            ) {}
        } else {
            val parked = focusPeakingProcessor?.suspendForDirectPreview() ?: true
            if (!parked) {
                CameraPipelineTelemetry.recordBindWarning(
                    "Timed out disconnecting preview effect before $desiredCaptureFormat bind",
                )
            }
            DiveLog.i(TAG, "Direct PreviewView graph for ${latestState.activeMode} ($desiredCaptureFormat)")
            null
        }

        // Real video: a Recorder-backed VideoCapture rides in the same group. Highest
        // quality the device offers, falling down the ladder rather than failing the bind.
        val recorderBuilder = Recorder.Builder()
            .setExecutor(cameraXRecorderExecutor)
            .setQualitySelector(
                videoQualitySelector(desiredResolution),
            )
            .setAspectRatio(
                if (desiredAspectRatio == "4:3") AspectRatio.RATIO_4_3 else AspectRatio.RATIO_16_9,
            )
        if (desiredResolution == "QHD" && selectedGraphCameraInfo != null) {
            recorderBuilder.setVideoCapabilitiesSource(qhdProfileSource(selectedGraphCameraInfo))
        }
        val recorderFormat = cameraXRecorderFormat(latestState, desiredResolution)
        // Auto (null) keeps CameraX's profile-derived bit rate, exactly as the legacy app recorded.
        // LOG keeps its native-class target; otherwise the diver's Video bitrate, clamped to the
        // encoder for this codec, size and rate.
        val logRecorderBitrate = VideoDynamicRangePolicy.targetVideoBitrate(desiredHdrLogMode)
        val explicitRecorderBitrate = if (logRecorderBitrate == null) cameraXVideoBitrateBps(latestState, recorderFormat) else null
        // Owner decision (3 Dec 2026): Auto at UHD 50/60 fps in HEVC targets the 120 Mbit/s Samsung
        // Camera records; every other size, rate and codec keeps the profile-derived Auto rate.
        val autoUhdHevcBitrate = UHD_HIGH_RATE_HEVC_AUTO_BITRATE_BPS.takeIf {
            logRecorderBitrate == null && explicitRecorderBitrate == null &&
                recorderFormat.mime == MediaFormat.MIMETYPE_VIDEO_HEVC && isUhdHighRate(recorderFormat.size, recorderFormat.fps)
        }
        val recorderBitrate = logRecorderBitrate ?: explicitRecorderBitrate ?: autoUhdHevcBitrate
        recorderBitrate?.let { recorderBuilder.setTargetVideoEncodingBitRate(it) }
        DiveRecorderEncoder.holdRequestedBitrate(recorderBuilder)
        boundRecorderVideoBitrateBps = recorderBitrate
        noteVideoBitrateLimit(recorderFormat.mime, recorderFormat.size, recorderFormat.fps, explicitRecorderBitrate)
        if (desiredHdrLogMode != "HDR" && desiredHdrLogMode != "LOG") {
            recorderBuilder.setVideoMimeType(recorderFormat.mime)
        }
        val recorder = recorderBuilder.build()
        val supportedDynamicRanges = if (desiredHdrLogMode == "LOG" || desiredHdrLogMode == "HDR") {
            val selectedCameraInfo = try {
                selector.filter(provider.availableCameraInfos).firstOrNull()
            } catch (error: IllegalArgumentException) {
                Log.w(TAG, "Could not resolve the selected camera's video capabilities", error)
                null
            }
            selectedCameraInfo
                ?.let { Recorder.getVideoCapabilities(it) }
                ?.supportedDynamicRanges
                .orEmpty()
        } else {
            emptySet()
        }
        val requestedDynamicRange = VideoDynamicRangePolicy.select(
            requestedMode = desiredHdrLogMode,
            supported = supportedDynamicRanges,
        )
        val videoBuilder = VideoCapture.Builder(recorder)
            .setDynamicRange(requestedDynamicRange)
        var recordingFps: Int? = null
        if (!detachedVideoRecorderArmed && latestState.activeMode in setOf(
                com.mobiledivecontrol.core.CameraModeId.Video, com.mobiledivecontrol.core.CameraModeId.ProVideo)) {
            CameraCatalog.captureFrameRateFps(selectedFrameRate)?.let { fps ->
                val ranges = selectedGraphCameraInfo?.let { Camera2CameraInfo.from(it)
                    .getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) }
                val target = if (ranges != null && autoFpsAllowsVariable(latestState, fps)) {
                    CameraControls.selectFpsRange(ranges, fps, variable = true)?.takeIf { it.upper == fps }
                } else null
                videoBuilder.setTargetFrameRate(target ?: android.util.Range(fps, fps))
                recordingFps = fps
            }
        }
        // In the maximum-information graph VideoCapture replaces ImageAnalysis as the
        // repeating telemetry/session tap. Put every session-critical option on the encoded
        // stream itself so removing the auxiliary surfaces cannot break live manual control.
        val videoInterop = Camera2Interop.Extender(videoBuilder)
        bindStabilizationMode?.let { mode ->
            videoInterop.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, mode)
        }
        physicalCameraId?.let(videoInterop::setPhysicalCameraId)
        if (latestState.activeMode == com.mobiledivecontrol.core.CameraModeId.Hyperlapse &&
            currentValue(latestState, ".speed") == "Auto"
        ) {
            samsungHyperlapseMotionSpeedKey(selectedCameraId)?.let { key ->
                videoInterop.setCaptureRequestOption(key, 10)
            }
        }
        if (isManualFocus) {
            val distance = manualFocusRequest?.takeIf { it.vendorLensPosition == null }?.diopters
            CameraControls.writeFocus(UseCaseRequestSink(videoInterop), distance, disableAf = true)
            manualFocusRequest?.vendorLensPosition?.let { lensPosition ->
                vendorFocusLensPositionKey()?.let { key ->
                    videoInterop.setCaptureRequestOption(key, lensPosition)
                }
            }
        }
        videoInterop.setSessionCaptureCallback(bindingSessionCaptureCallback)
        // Only an uncropped 16:9 HLG video leaves CameraX's GL node; every other graph keeps the
        // workaround exactly as before. Samsung's HAL paces an encoder-fed stream from its
        // recording keys, so the direct route also needs one fixed rate to declare: Auto FPS
        // varying it keeps the node (frameRateSessionKey makes that choice a new graph). The
        // firmware record is read only for such a graph.
        val directShape = DirectHdrPolicy.directShape(
            allowed = DIRECT_HDR_DEVICE,
            hlg10 = requestedDynamicRange == DynamicRange.HLG_10_BIT,
            uncropped16x9Video = desiredAspectRatio == "16:9",
        ) && !SamsungRecordingKeys.rejected && !directHdrFirmware.failed()
        val directRecordingFps = DirectHdrPolicy.directRecordingFps(
            shape = directShape,
            fps = recordingFps,
            variableRate = directShape && directHdrVariableRate(latestState),
        )
        val directHdrEncoder = directRecordingFps != null
        // The SDR graph of the same shape declares its rate as well; Auto FPS varying the rate
        // leaves it undeclared (frameRateSessionKey makes that choice a new graph here too).
        val declaredSdrFps = DirectHdrPolicy.declaredSdrFps(
            allowed = DECLARED_SDR_DEVICE && !SamsungRecordingKeys.rejected,
            sdr = desiredHdrLogMode == "Off" && requestedDynamicRange == DynamicRange.SDR,
            uncropped16x9Video = desiredAspectRatio == "16:9",
            stabilized = desiredStabilizationMode != "Off",
            fps = recordingFps,
            variableRate = recordingFps?.let { autoFpsAllowsVariable(latestState, it) } == true,
        )
        val samsungRecording = directRecordingFps?.let { SamsungRecording(it, hlg = true) }
            ?: declaredSdrFps?.let { SamsungRecording(it, hlg = false) }
        samsungRecording?.let { SamsungRecordingKeys.write(UseCaseRequestSink(videoInterop), it) }
        val video = videoBuilder.build()
        DiveLog.i(TAG, "Video dynamic range=$requestedDynamicRange requestedMode=$desiredHdrLogMode")
        // Photo modes do not need an encoder surface. In particular, RAW+JPEG already asks
        // CameraX for two still outputs; retaining VideoCapture beside those outputs can exceed
        // the S24's guaranteed stream-combination budget and make the preview appear frozen.
        val photoMode = latestState.activeMode.captureType == CameraCaptureType.Photo
        videoCapture = video.takeUnless { panoramaMode || photoMode || detachedVideoRecorderArmed }

        val viewportRatio = when {
            photoMode || desiredAspectRatio == null -> null
            desiredAspectRatio == "1:1" -> Rational(1, 1)
            desiredAspectRatio == "4:3" -> Rational(4, 3)
            desiredAspectRatio == "Full" && previewSurface.width > 0 && previewSurface.height > 0 ->
                Rational(previewSurface.width, previewSurface.height)
            else -> Rational(16, 9)
        }
        val recordingViewport = viewportRatio?.let { ratio ->
            androidx.camera.core.ViewPort.Builder(ratio, previewSurface.display?.rotation ?: android.view.Surface.ROTATION_0)
                .setScaleType(androidx.camera.core.ViewPort.FILL_CENTER).build()
        }
        // Keep the Preview surface and effects across the reduced-graph retry. Panorama
        // draws its analysis output over this preview. RAW and direct recorders have a
        // separate surface budget and must not acquire an unused encoder here.
        fun sessionConfig(withAnalysis: Boolean): SessionConfig {
            val useCases = buildList<UseCase> {
                add(preview)
                if (photoMode && !panoramaMode) add(capture)
                if (!photoMode && !panoramaMode && !detachedVideoRecorderArmed) add(video)
                if (withAnalysis) add(analysis)
            }
            return SessionConfig.Builder(useCases).apply {
                recordingViewport?.let(::setViewPort)
                effect?.let(::addEffect)
                stillEffect?.let(::addEffect)
            }.build()
        }
        if (maximumInformationLog) {
            DiveLog.i(
                TAG,
                "Log maximum-information graph: Preview + HLG10 VideoCapture; " +
                    "still/8-bit analysis surfaces omitted",
            )
        }

        // Reset native session state before rebinding. A stale nativeFocusActive
        // from a previous lens would trigger cancelFocusAndMetering() on the new
        // camera, causing CameraX to switch physical cameras.
        nativeFocusActive = false
        cam2Session = null
        cam2Surfaces = emptyList()
        lastAppliedSessionSignature = null
        // Replacement graphs are unbound in releaseCameraGraphThenBindLatest and reach this
        // point only after old SurfaceView cancellation callbacks have drained. Initial binds
        // and delayed CameraX retry binds have no live graph, so this is a harmless no-op there.
        provider.unbindAll()
        // CameraX reads its quirks when VideoCapture builds its pipeline, so the route must be in
        // place before the bind (CameraX initialisation resets it to the default).
        clearDirectHdrBinding()
        boundSamsungRecording = samsungRecording
        applyHdrEncoderRoute(directHdrEncoder)
        // The effect's presence is part of the shape: a shared preview/video effect changes the
        // stream count CameraX has to fit.
        val analysisBindShape = Triple(desiredGraphKey, latestState.activeMode, effect != null)
        var boundAnalysis = when {
            panoramaMode -> true
            photoMode -> detachedStillCaptureOutput == null && vendorPortrait?.supportsAnalysis != false
            else -> detachedVideoRecorderArmed || !maximumInformationLog
        } && analysisBindShape !in analysisRejectedGraphs
        samsungPortrait = null
        appliedBokehPercent = null
        camera = try {
            if (directCamera2Recording) {
                // CameraX remains an ordinary, fully-observable FHD/30 preview. The shutter swaps
                // briefly to the matching direct recorder, which alone owns the constrained or
                // vendor-advertised capture stream.
                DiveLog.i(
                    TAG,
                    "Armed direct Camera2 capture: " +
                        "captureQuality=$selectedCaptureResolution captureFps=$selectedFrameRate " +
                        "stablePreviewQuality=$desiredResolution",
                )
            }
            provider.bindToLifecycle(owner, selector, sessionConfig(boundAnalysis))
        } catch (error: RuntimeException) {
            CameraPipelineTelemetry.recordBindWarning(
                "primary bind rejected for ${latestState.activeMode.name}: " +
                    (error.message ?: error.javaClass.simpleName),
            )
            val triedDirectPhysicalCamera = desiredLensFacing == CameraSelector.LENS_FACING_BACK &&
                selectedCameraId != null &&
                selectedCameraId == activeLensProfile?.physicalCameraId &&
                selectedCameraId != backCameraProfile?.logicalCameraId
            val transientCameraUnavailable = isTransientCameraAvailabilityFailure(error.message)
            if (vendorPortrait != null && !transientCameraUnavailable) {
                // A declared analysis stream can still exceed this lens's combination budget.
                // Keep the vendor preview and JPEG together. If the pair also fails, rebuild
                // the normal graph with its own matching preview and still renderer.
                try {
                    if (!vendorPortrait.supportsAnalysis) throw error
                    provider.unbindAll()
                    provider.bindToLifecycle(owner, selector, preview, capture).also { boundAnalysis = false }
                } catch (reducedError: RuntimeException) {
                    Log.w(TAG, "Samsung bokeh bind failed for $lensLabel", reducedError)
                    rejectedBokehLenses += lensLabel
                    camera = null
                    bindCamera(force = true)
                    return
                }
            } else if (!triedDirectPhysicalCamera && !maximumInformationLog && !panoramaMode &&
                !transientCameraUnavailable
            ) {
                // Preview + ImageCapture + ImageAnalysis + VideoCapture can exceed a device's
                // stream-combination budget. Shed the analysis leg — the least critical — and
                // try once more before giving up.
                try {
                    provider.bindToLifecycle(owner, selector, sessionConfig(false)).also {
                        boundAnalysis = false
                        Log.w(TAG, "Bound without ImageAnalysis: full use-case set over stream budget.")
                        if (isDeterministicStreamCombinationRejection(error.message) &&
                            analysisRejectedGraphs.add(analysisBindShape)
                        ) {
                            DiveLog.i(TAG, "Memoized analysis-less graph for ${latestState.activeMode}: $desiredGraphKey")
                        }
                    }
                } catch (reducedError: RuntimeException) {
                    CameraPipelineTelemetry.recordBindWarning(
                        "reduced graph also rejected for ${latestState.activeMode.name}: " +
                            (reducedError.message ?: reducedError.javaClass.simpleName),
                    )
                    camera = null
                    imageCapture = null
                    imageAnalysis = null
                    videoCapture = null
                    clearDirectHdrBinding()
                    scheduleCameraBindRecovery(owner, bindGeneration, reducedError)
                    return
                }
            } else if (triedDirectPhysicalCamera) {
                Log.w(
                    TAG,
                    "Direct physical camera binding failed for cameraId=$selectedCameraId, falling back to logical multi-camera binding.",
                    error,
                )
                selectedCameraId?.let { failedDirectPhysicalCameraIds += it }
                bindCamera(force = true)
                return
            } else {
                // A transient unavailable-camera result is common while Samsung's HAL is closing
                // the graph unbound directly above. Keep the requested graph/lens intact and retry
                // it after a short release window instead of silently changing camera semantics.
                camera = null
                imageCapture = null
                imageAnalysis = null
                videoCapture = null
                clearDirectHdrBinding()
                scheduleCameraBindRecovery(owner, bindGeneration, error)
                return
            }
        }
        // Report this only after a candidate actually binds. The S24 physical camera selector
        // advertises SDR and then rejects binding; its logical-camera fallback advertises HLG10.
        // Logging the rejected candidate as a final error produced a false alarm beside a valid
        // HLG recording.
        boundLogCaptureContractSatisfied = VideoDynamicRangePolicy.isCaptureContractSatisfied(
            requestedMode = desiredHdrLogMode,
            selected = requestedDynamicRange,
        )
        if (!boundLogCaptureContractSatisfied) {
            reportRuntimeFailure("$desiredHdrLogMode is not supported by this camera configuration")
        }
        imageCapture = capture.takeIf { photoMode && !maximumInformationLog && !panoramaMode }
        boundStillWidth = targetSize?.width ?: 0
        boundPhotoClass = targetSize?.takeIf { imageCapture != null &&
            (graphStillCaptureOutput == StillCaptureOutput.Jpeg || graphStillCaptureOutput == StillCaptureOutput.RawJpeg)
        }?.let { "${(it.width.toLong() * it.height / 1_000_000.0).roundToInt()}MP" }
        boundJpegHeights = if (baseGalaxyStillSizes && imageCapture != null && graphStillCaptureOutput == StillCaptureOutput.Jpeg)
            nativeStillSizes().filter { it.width == boundStillWidth }.map { it.height } else emptyList()
        lastStillAspect = null
        imageCapture?.let { applyStillCrop(it, desiredAspectRatio) }
        lastAppliedFlash = null
        boundFocusMode = isManualFocus
        boundPreviewUsesEffect = effect != null
        imageAnalysis = analysis.takeIf { boundAnalysis }
        samsungPortrait = vendorPortrait
        if (vendorPortrait != null) {
            CameraPipelineTelemetry.recordPortraitBackend("Samsung BOKEH lens=$lensLabel camera=${vendorPortrait.cameraId} zoom=${vendorPortrait.zoom} analysis=$boundAnalysis")
        } else if (portraitPhoto) {
            CameraPipelineTelemetry.recordPortraitBackend("Nauticase lens=$lensLabel")
        }
        camera?.let { refreshBoundCameraCapabilities(it) }
        boundLensFacing = desiredLensFacing
        boundLensValue = selectedLensValue(latestState)
        boundLensGraphKey = desiredLensGraphKey
        boundResolution = desiredResolution
        val expectedVideoSize = highSpeedResolutionSize(desiredResolution)
        val actualVideoSize = videoCapture?.resolutionInfo?.resolution
        boundVideoResolutionSatisfied = expectedVideoSize == null || actualVideoSize == null ||
            boundVideoSizeSatisfiesRequest(expectedVideoSize.width, expectedVideoSize.height,
                actualVideoSize.width, actualVideoSize.height, viewportRatio?.toDouble())
        if (!boundVideoResolutionSatisfied) reportRuntimeFailure(
            "Requested $desiredResolution, but this camera combination bound $actualVideoSize. Choose a lower video size.")
        boundFrameRate = desiredFrameRate
        boundHdrLogMode = desiredHdrLogMode
        boundDirectHdrEncoder = directHdrEncoder && videoCapture != null
        if (videoCapture == null) boundSamsungRecording = null
        boundStabilizationMode = desiredStabilizationMode
        boundSuperSteadyRequested = desiredStabilizationMode == "SuperSteady"
        superSteadyUnconfirmedFrames = 0
        boundCaptureFormat = desiredCaptureFormat
        boundAspectRatio = desiredGraphAspectRatio
        boundGraphClass = desiredGraphClass
        boundExpectedFocalLengthMm = activeLensProfile?.focalLengthMm
        if (panoramaMode) {
            prepareSamsungPanoramaEngine()
        }
        lastCameraBindCompletedAtMs = SystemClock.elapsedRealtime()
        CameraPipelineTelemetry.recordBindCompleted(lastCameraBindCompletedAtMs)
        cancelCameraBindRetry(resetAttempts = true)
        cancelUnavailableCameraRecovery()
        pendingCameraBindGraphKey = null
        exhaustedCameraBindGraphKey = null

        // Mode, resolution and frame-rate changes happen without lifecycle events. Verify every
        // replacement graph after the same surface-safe grace used on resume so a failed EGL
        // connection cannot remain a silent, permanent freeze.
        resumeStreamCheckStartedAtMs = lastCameraBindCompletedAtMs
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            directHdrBindUnproven = boundDirectHdrEncoder
            scheduleResumeStreamCheck(owner)
        }

        // Detect device capabilities from the bound camera

        // Apply zoom once at bind time. setZoomRatio on a logical multi-camera
        // can switch the active physical camera, so we must NOT call it from
        // applySessionState (which runs on every settings change).
        lastAppliedZoomRatio = null
        camera?.let { applyZoom(latestState, it) }
        applySessionState(latestState, force = true)
        cameraRequestHandler.removeCallbacks(pendingStillCaptureTimeout)
        pendingStillCapture.bound(imageCapture?.outputFormat)
        pendingCaptureActionAfterGraphBind?.let { action ->
            pendingCaptureActionAfterGraphBind = null
            cameraRequestHandler.post(action)
        }
    }


    // ── Video recording ──────────────────────────────────────────────────────────────

    /**
     * Preserve the first shutter press while startup or a deferred navigation graph is binding.
     *
     * The reducer changes the HUD to recording immediately. Dropping the platform action here
     * therefore leaves a convincing but false recording state until the user presses again. One
     * pending action is enough: bind completion consumes it at [bindCamera]'s success boundary.
     */
    private fun prepareDeferredCaptureGraph(awaitGraphTransition: Boolean = false, action: () -> Unit): Boolean {
        val startupNotReady = !cameraInitializationComplete || cameraProvider == null || camera == null
        val graphBinding = pendingCameraBindGraphKey != null || pendingCameraGraphBindAfterRelease != null
        val navigationDeferred = deferredNavigationGraphKey != null
        // A recording setting that replaces the graph (Video bitrate, format, size) may still be in
        // its quiet period or waiting for the active graph to present. Recording now would start
        // on the outgoing graph, which the pending transition then replaces mid-take.
        val graphTransition = awaitGraphTransition && pendingPresentedGraphTransition != null &&
            requiresCameraGraphReplacement(latestState)
        if (!startupNotReady && !graphBinding && !navigationDeferred && !graphTransition) return false
        if (pendingCaptureActionAfterGraphBind != null) return true
        pendingCaptureActionAfterGraphBind = action
        DiveLog.i(
            TAG,
            "Capture queued until camera ready: startup=$startupNotReady " +
                "binding=$graphBinding deferredNavigation=$navigationDeferred graphTransition=$graphTransition",
        )
        if (navigationDeferred) deferredNavigationGraphKey = null
        // During initial attach, its provider/extension callback already owns the first bind, and a
        // pending transition owns its own. Otherwise ensure an unexpectedly absent graph has a bind
        // that can consume the action.
        if (cameraInitializationComplete && cameraProvider != null && !graphBinding && !graphTransition) {
            bindCamera(force = true)
        }
        return true
    }

    /**
     * A shutter queued behind a graph transition that the diver then reverted (a Video bitrate
     * stepped away and back inside the quiet period, say) has no bind left to release it. The
     * bound graph already matches the selection, so start it now. One null check per applyState.
     */
    private fun releaseCaptureQueuedBehindRevertedGraph() {
        val action = pendingCaptureActionAfterGraphBind ?: return
        if (camera == null || pendingPresentedGraphTransition != null || pendingCameraBindGraphKey != null ||
            pendingCameraGraphBindAfterRelease != null || graphReplacementPresentationPending
        ) return
        pendingCaptureActionAfterGraphBind = null
        DiveLog.i(TAG, "Queued capture released: the bound graph already matches the selection")
        cameraRequestHandler.post(action)
    }

    private fun startVideoRecording() {
        if (blockHotRecordingStart()) return
        if (activeRecording != null || directCamera2RecorderBusy() || recordingSegmentFinalizingForReview) return
        if (latestState.activeMode in setOf(CameraModeId.Video, CameraModeId.ProVideo, CameraModeId.SlowMotion)) {
            val size = desiredResolutionValue(latestState)
            val fps = CameraCatalog.captureFrameRateFps(currentValue(latestState, ".frame_rate"))
            // Refuse only on evidence. Before camera information or this size's probe exists, the
            // deferral below waits for the graph and runs this gate again.
            val probed = selectedCameraInfoForCapabilities()?.let(::probeRecorderVideoCapabilities)
                ?.frameRatesByResolution?.get(size).orEmpty()
            if (recordingRateRefused(probed, fps, latestState.activeMode == CameraModeId.SlowMotion)) {
                onCameraCommand?.invoke(CameraCommand.StopVideoRecording)
                reportRuntimeFailure("This lens cannot record $size at the selected frame rate.")
                return
            }
        }
        if (usesPreparedRecorder(latestState)) {
            // The shutter can follow a settings change (frame rate, size, codec, audio, Video
            // bitrate) before the replacement recorder is open, or while a bitrate change still
            // coalesces. bindPreparedRecorder's own configuration decides: 48/100 fps Slow Motion
            // binds its 60/120 fps source and a qualified UHD profile records its own rate.
            val desired = desiredPreparedRecorderConfig(latestState)
            if (!preparedRecorder.isReady ||
                (desired != null && !preparedRecorderMatches(preparedRecorder.config, desired))
            ) {
                pendingCaptureActionAfterGraphBind = { startVideoRecording() }
                bindPreparedRecorder()
                return
            }
        } else if (prepareDeferredCaptureGraph(awaitGraphTransition = true) { startVideoRecording() }) return
        if (resolvedHdrLogMode(latestState) == "HDR" && !boundLogCaptureContractSatisfied && !usesPreparedRecorder(latestState)) {
            reportRuntimeFailure("HDR is unavailable for this lens, size and frame rate")
            return
        }
        if (!usesPreparedRecorder(latestState) && !isEightKSelection(latestState) && !boundVideoResolutionSatisfied) {
            reportRuntimeFailure("The selected video size is unavailable with these controls")
            return
        }
        if (currentValue(latestState, ".audio_recording") == "On" &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(context, "Microphone permission is missing; video will be silent", Toast.LENGTH_LONG).show()
        }
        if (resolvedHdrLogMode(latestState) == "LOG" &&
            !(preparedRecorder.config?.nativeLog == true && preparedRecorder.isReady)) {
            Log.e(TAG, "Refusing LOG recording without the native Samsung session")
            Toast.makeText(
                context,
                "Native LOG is unavailable for this camera configuration",
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        val startedAt = System.currentTimeMillis()
        // Recording segments are temporary, but they are not disposable: CameraX must finalise
        // them before preview/publish. Android may evict cacheDir files while a high-bitrate Log
        // recording is still active, so keep them in a non-backed-up workspace and delete them
        // explicitly when the session is finished. CameraX takes use the shared workspace, so Save
        // renames a clip into the gallery instead of copying it; its folder was created ahead, off
        // main. The prepared and 8K recorders keep the private one (see RecordingWorkspace).
        val shared = !usesPreparedRecorder(latestState) && !isEightKSelection(latestState) &&
            latestState.activeMode != CameraModeId.Hyperlapse
        val sessionDirectory = (if (shared) RecordingWorkspace.nextSession(context, startedAt) else null) ?: RecordingWorkspace.claim(File(
            if (shared) RecordingWorkspace.root(context) else context.noBackupFilesDir,
            "$RECORDING_SEGMENTS_DIRECTORY/$RECORDING_SESSION_PREFIX$startedAt-${System.nanoTime()}",
        ))
        if (!sessionDirectory.isDirectory && !sessionDirectory.mkdirs()) {
            Log.e(TAG, "Could not create private recording workspace: $sessionDirectory")
            return
        }
        recordingSessionDirectory = sessionDirectory
        recordingSessionDisplayName = "DiveControl_$startedAt.mp4"
        recordingMetadataSnapshot = captureMetadataSnapshot()
        recordingSegmentFiles.clear()
        activeRecordingSegmentFile = null
        recordingReviewFile = null
        // The encoder target is fixed for the whole take; the reducer also refuses changes meanwhile.
        sessionRequestedVideoBitrateBps = requestedVideoBitrateBps(latestState)
        recordingSessionActive = true
        refreshCinematicFramePeriod()
        RecordingRecovery.recordingActive = true
        recordingClockSession = ++RecordingClock.session
        RecordingClock.reviewPlaybackSpeed.value = 1f
        recordingNeedsCadenceExport = false
        completedRecordingDurationMs = 0L
        currentRecordingSegmentDurationMs = 0L
        pendingRecordingAction = null
        RecordingClock.durationMs.value = 0L
        RecordingClock.playbackDurationMs.value = 0L
        RecordingClock.timeLapseSpeedFactor.value = if (
            latestState.activeMode == com.mobiledivecontrol.core.CameraModeId.Hyperlapse
        ) {
            hyperlapseSpeedFactor(
                currentValue(latestState, ".speed"),
                currentValue(latestState, ".day_night"),
                suggestedHyperlapseMotionSpeedMode,
            )
        } else {
            1
        }
        RecordingClock.paused.value = false
        RecordingClock.reviewUri.value = null
        RecordingClock.reviewFinalizing.value = false
        startRecordingSegment()
        scheduleHyperlapseRecordingLimit()
    }

    /** The selected Hyperlapse limit is elapsed recording time; ∞ leaves it unbounded. */
    private fun scheduleHyperlapseRecordingLimit() {
        val generation = ++recordingLimitGeneration
        if (latestState.activeMode != com.mobiledivecontrol.core.CameraModeId.Hyperlapse) return
        val limitMs = hyperlapseRecordingLimitMillis(currentValue(latestState, ".recording_time"))
            ?: return
        cameraRequestHandler.postDelayed({
            if (generation == recordingLimitGeneration && recordingSessionActive) {
                DiveLog.i(TAG, "Hyperlapse recording limit reached: ${limitMs / 60_000L}m")
                // The reducer owns `camera.recording`; stopping only the platform recorder left
                // the HUD and shutter in a phantom recording state. Route the automatic stop
                // through the same command path as the housing shutter.
                onCameraCommand?.invoke(CameraCommand.StopVideoRecording) ?: stopVideoRecording()
            }
        }, limitMs)
    }

    /**
     * A paused CameraX MP4 is not guaranteed to be playable until Finalize writes its index. Each
     * review pause is therefore a private segment boundary. The segments are losslessly remuxed
     * for cumulative preview, then Stop publishes one continuous MediaStore video.
     */
    private fun startRecordingSegment() {
        if (activeRecording != null || directCamera2RecorderBusy() || recordingSegmentFinalizingForReview) return
        currentRecordingSegmentDurationMs = 0L
        RecordingClock.reviewUri.value = null
        RecordingClock.reviewFinalizing.value = false
        val generation = ++recordingSegmentStartGeneration
        withShutterWhiteBalance {
            if (generation == recordingSegmentStartGeneration &&
                recordingSessionActive &&
                !RecordingClock.paused.value
            ) {
                startRecordingSegmentNow()
            } else {
                releaseShutterWhiteBalance()
            }
        }
    }

    private fun startRecordingSegmentNow() {
        if (blockHotRecordingStart()) return
        if (activeRecording != null || directCamera2RecorderBusy()) return
        logSegmentVideoBitrate()
        if (usesNativeLogRecorder(latestState)) {
            startPreparedSegment(highSpeed = false)
            return
        }
        if (latestState.activeMode == com.mobiledivecontrol.core.CameraModeId.Hyperlapse) {
            startCamera2TimeLapseSegment()
            return
        }
        if (isEightKSelection(latestState)) {
            startCamera2EightKSegment()
            return
        }
        if (isHighSpeedSelection(latestState)) {
            startCamera2HighSpeedSegment()
            return
        }
        val capture = videoCapture ?: run {
            Log.w(TAG, "Record requested but VideoCapture is not bound — rebinding.")
            bindCamera(force = true)
            videoCapture
        } ?: run {
            releaseShutterWhiteBalance()
            return
        }
        val sessionDirectory = recordingSessionDirectory ?: run {
            releaseShutterWhiteBalance()
            return
        }
        val segmentFile = File(
            sessionDirectory,
            "segment-${(recordingSegmentFiles.size + 1).toString().padStart(4, '0')}.mp4",
        )
        activeRecordingSegmentFile = segmentFile
        val options = FileOutputOptions.Builder(segmentFile).build()
        val captureFps = CameraCatalog.captureFrameRateFps(currentValue(latestState, ".frame_rate"))
        val selectedPlaybackFps = captureFps?.let { playbackFps(latestState, it) }
        val playbackScale = if (captureFps != null && selectedPlaybackFps != null)
            captureToPlaybackTimestampScale(captureFps, selectedPlaybackFps) else 1.0
        val variablePlayback = kotlin.math.abs(playbackScale - 1.0) > 0.000_001
        // Video Auto FPS lets AE lower the rate; every other CameraX take holds a fixed rate.
        val fixedRateCapture = captureFps != null && !autoFpsAllowsVariable(latestState, captureFps)
        val hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED && currentValue(latestState, ".audio_recording") == "On"
        val pending = capture.output.prepareRecording(context, options).apply {
            if (hasAudio) withAudioEnabled()
        }
        directHdrTakeCleared = false
        // Events arrive in order on the recorder thread. Status (one per encoded frame) is handled
        // there; Finalize hops to main, after every earlier Status, so all main-confined
        // recording state stays single-threaded. Start/Pause/Resume carry no work here.
        activeRecording = pending.start(cameraXRecorderExecutor) { event ->
            when (event) {
                is VideoRecordEvent.Status -> {
                    if (!directHdrTakeCleared) directHdrTakeCleared = true
                    currentRecordingSegmentDurationMs =
                        event.recordingStats.recordedDurationNanos / 1_000_000L
                    val totalMs = completedRecordingDurationMs + currentRecordingSegmentDurationMs
                    // One Status per encoded frame; the badge prints whole seconds, so Compose
                    // only hears about second boundaries (and the first value of a segment).
                    // Snapshot state writes are legal from any thread.
                    if (shouldPublishRecordingClock(RecordingClock.durationMs.value, totalMs)) {
                        RecordingClock.durationMs.value = totalMs
                        RecordingClock.playbackDurationMs.value = totalMs
                    }
                }
                is VideoRecordEvent.Finalize -> {
                    // Owner rule: an error never deletes a take that holds frames. CameraX writes
                    // what it recorded before SOURCE_INACTIVE (Home, power key, eviction),
                    // INSUFFICIENT_STORAGE and similar errors; that take continues as a normal
                    // segment (retime, review, publish). Only an errored take's headers are read.
                    val keepTake = !event.hasError() || segmentFile.holdsEncodedMedia()
                    // CameraX's own byte count: main never stats the take (~75 us in shared storage).
                    val hasData = keepTake && (event.hasError() || event.recordingStats.numBytesRecorded > 0L)
                    if (event.hasError()) {
                        Log.w(TAG, "Recording finalize error ${event.error}; keepingTake=$keepTake", event.cause)
                    }
                    // A take that ran out of space must not end silently (9 Dec 2026: a 10 min 28 s
                    // take stopped with no message).
                    if (event.error == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE) {
                        reportRuntimeFailure(
                            if (keepTake) "Storage full. Recording stopped; the take was saved."
                            else "Storage full. Recording stopped; nothing was saved.",
                        )
                    }
                    cameraRequestHandler.post {
                        val reviewBoundary = recordingSegmentFinalizingForReview
                        activeRecording = null
                        if (directHdrStallRecoveryPending) {
                            // The stalled graph is still bound and its failure is recorded: the
                            // rebuild keeps CameraX's workaround. Posted, so this take finishes first.
                            directHdrStallRecoveryPending = false
                            val stalledGeneration = cameraBindGeneration
                            cameraRequestHandler.post { if (cameraBindGeneration == stalledGeneration) bindCamera(force = true) }
                        } else if (directHdrBindUnproven) {
                            // This take began before the graph's first health check, which skips a recording.
                            lifecycleOwner?.let { scheduleResumeStreamCheck(it, RESUME_STREAM_RETRY_MS) }
                        }
                        if (activeRecordingSegmentFile == segmentFile) {
                            activeRecordingSegmentFile = null
                        }
                        if (!keepTake) {
                            completeCameraXSegment(
                                segmentFile = segmentFile,
                                result = Result.failure(
                                    event.cause ?: IllegalStateException(
                                        "Recording finalize error ${event.error}",
                                    ),
                                ),
                                durationMs = 0L,
                                reviewBoundary = reviewBoundary,
                            )
                        } else {
                            val finalizedDurationMs = maxOf(
                                currentRecordingSegmentDurationMs,
                                event.recordingStats.recordedDurationNanos / 1_000_000L,
                            )
                            if (variablePlayback && captureFps != null && selectedPlaybackFps != null) {
                                if (!reviewBoundary) parkUnsolicitedFinalize()
                                finalizeWithPlayback(segmentFile, finalizedDurationMs, captureFps, selectedPlaybackFps,
                                    fixedRate = fixedRateCapture, reportPlaybackDuration = true) { file, duration ->
                                    // Still parked as a Stop: the unrequested end closes the session as
                                    // before. A Pause or Delete chosen during the retime makes this take
                                    // an ordinary review boundary.
                                    completeCameraXSegment(file, Result.success(file), duration,
                                        reviewBoundary || pendingRecordingAction != CameraCommand.StopVideoRecording, hasData)
                                }
                            } else {
                                completeCameraXSegment(
                                    segmentFile = segmentFile,
                                    result = Result.success(segmentFile),
                                    durationMs = finalizedDurationMs,
                                    reviewBoundary = reviewBoundary,
                                    hasData = hasData,
                                )
                            }
                        }
                    }
                }
                else -> Unit
            }
        }
        // Only a preview that was live when the take began can show that starting it stopped the camera.
        if (boundDirectHdrEncoder && !DirectHdrPolicy.heartbeatStale(
                previewHeartbeatAtMs(), SystemClock.elapsedRealtime(), PREVIEW_HEARTBEAT_FRESH_MS)) {
            val take = activeRecording
            cameraRequestHandler.postDelayed({ checkDirectHdrTake(take) }, DIRECT_HDR_FIRST_FRAME_DEADLINE_MS)
        }
        RecordingClock.paused.value = false
        DiveLog.i(
            TAG,
            "Private recording segment started: $segmentFile audio=$hasAudio " +
                "capture=${captureFps ?: "native"} playback=${selectedPlaybackFps ?: "native"}",
        )
    }

    /**
     * Lands a finalized take on its playback rate; the captured clip stays available for review
     * even if conversion fails. Fixed-rate silent capture gets an exact constant frame clock (in
     * the MP4 tables when they allow it, else a lossless presentation-order remux). Fixed-rate
     * capture with sound gives video and audio the same measured capture cadence, so the average
     * lands on the selected rate in sync. Variable-rate capture (Video Auto FPS) and unreadable
     * timing keep the nominal capture/playback ratio. One pass per take on the finalize executor
     * after Stop or Pause; no live frame is touched.
     */
    private fun finalizeWithPlayback(
        segmentFile: File,
        capturedDurationMs: Long,
        captureFps: Int,
        playbackFrameRate: Double,
        fixedRate: Boolean,
        reportPlaybackDuration: Boolean,
        slowMotionSourceFps: Int? = null,
        onComplete: (File, Long) -> Unit,
    ) {
        val output = File(segmentFile.parentFile, segmentFile.nameWithoutExtension + "-retimed.mp4")
        recordingFinalizeExecutor.execute {
            val nominalScale = captureToPlaybackTimestampScale(captureFps, playbackFrameRate)
            val timing = if (!fixedRate) null else SlowMotionMp4Clock.readVideoTiming(segmentFile)
                .onFailure { Log.w(TAG, "Recorded frame timing unreadable; using the nominal playback clock", it) }
                .getOrNull()
            if (slowMotionSourceFps != null && timing != null) logSlowMotionSourceClock(slowMotionSourceFps, timing)
            // Index only: the take keeps its bytes and gets new MP4 tables (audio, if any, is
            // processed at the same speed and appended). A layout the editor does not know is left
            // untouched and gets the lossless remux instead.
            fun scaled(scale: Double): File = RecordingSessionMuxer.retimeInPlace(context, segmentFile, scale)
                .recoverCatching { error ->
                    DiveLog.i(TAG, "Playback timing requires a full remux: ${error.message}")
                    RecordingSessionMuxer.retime(context, segmentFile, output, scale, playbackFrameRate).getOrThrow()
                }
                .getOrThrow()
            val retimed = runCatching {
                when (playbackRetimeFor(captureFps, playbackFrameRate, fixedRate, timing != null, timing?.hasAudio == true)) {
                    PlaybackRetime.Untouched -> segmentFile
                    PlaybackRetime.Nominal -> scaled(nominalScale)
                    PlaybackRetime.Measured -> {
                        val measured = checkNotNull(timing)
                        scaled(measuredTimestampScale(measured.frames, measured.firstUs(), measured.lastUs(),
                            playbackFrameRate, nominalScale))
                    }
                    PlaybackRetime.Exact -> exactPlaybackClock(segmentFile, output, playbackFrameRate, checkNotNull(timing))
                        .recoverCatching { error ->
                            Log.w(TAG, "Exact playback clock unavailable; using the nominal clock", error)
                            scaled(nominalScale)
                        }
                        .getOrThrow()
                }
            }
            ContextCompat.getMainExecutor(context).execute {
                retimed.fold(onSuccess = { file ->
                    if (file != segmentFile) segmentFile.delete()
                    onComplete(file, if (reportPlaybackDuration) {
                        (capturedDurationMs * nominalScale).toLong().coerceAtLeast(1L)
                    } else capturedDurationMs)
                }, onFailure = { error ->
                    Log.e(TAG, "Playback conversion failed for the recorded segment", error)
                    reportRuntimeFailure("Playback speed could not be changed. The clip is available at its recorded speed.")
                    onComplete(segmentFile, capturedDurationMs)
                })
            }
        }
    }

    /** In the MP4 tables (whole rates in place; any rate through the index editor), otherwise a lossless remux. */
    private fun exactPlaybackClock(
        segmentFile: File,
        output: File,
        playbackFrameRate: Double,
        timing: SlowMotionMp4Clock.VideoTiming,
    ): Result<File> = runCatching { frameClockFor(playbackFrameRate) }.mapCatching { clock ->
        val ranks = presentationRanks(timing.presentationTicks)
        val inPlace = if (clock.denominator == 1L) {
            SlowMotionMp4Clock.retimeInPlace(segmentFile, Math.toIntExact(clock.numerator))
        } else {
            Result.failure(IllegalStateException("A fractional playback clock needs the index editor"))
        }
        inPlace.recoverCatching {
            Mp4IndexEditor.retime(segmentFile, Mp4IndexEditor.Clock.Exact(clock, ranks)).getOrThrow()
        }.recoverCatching { error ->
            DiveLog.i(TAG, "Playback timing metadata requires a full remux: ${error.message}")
            RecordingSessionMuxer.retimeToFrameClock(segmentFile, output, clock, ranks).getOrThrow()
        }.getOrThrow()
    }

    /** The original capture intervals, logged once per take before the playback clock hides any gap. */
    private fun logSlowMotionSourceClock(sourceFps: Int, timing: SlowMotionMp4Clock.VideoTiming) {
        runCatching {
            val runs = timing.runs
            val intervals = runs.groupBy { it.durationTicks }.mapValues { (_, same) -> same.sumOf { it.count } }
            val gaps = runs.filter { it.durationTicks.toDouble() / timing.timeScale > 1.5 / sourceFps }
            val durationTicks = runs.fold(0L) { total, run ->
                Math.addExact(total, Math.multiplyExact(run.count, run.durationTicks))
            }
            DiveLog.i("DiveSlowMotion", "Source clock captureFps=$sourceFps clockFps=$sourceFps scale=${timing.timeScale} " +
                "frames=${timing.frames} durationTicks=$durationTicks " +
                "intervals=${intervals.entries.sortedByDescending { it.value }.take(16)} " +
                "longIntervalFrames=${gaps.sumOf { it.count }} firstGaps=${gaps.take(12)}")
        }.onFailure { Log.w(TAG, "Slow-motion source timing summary unavailable", it) }
    }

    private fun completeCameraXSegment(
        segmentFile: File,
        result: Result<File>,
        durationMs: Long,
        reviewBoundary: Boolean,
        hasData: Boolean? = null,
    ) {
        result.onSuccess { completedFile ->
            completedRecordingDurationMs += durationMs
            RecordingClock.durationMs.value = completedRecordingDurationMs
            if (hasData ?: (completedFile.isFile && completedFile.length() > 0L)) {
                recordingSegmentFiles += completedFile
            }
            DiveLog.i(TAG, "Recording review segment finalized: $completedFile durationMs=$durationMs")
        }.onFailure { error ->
            Log.e(TAG, "Recording finalize failed", error)
            segmentFile.delete()
            RecordingClock.reviewUri.value = null
        }
        currentRecordingSegmentDurationMs = 0L
        releaseShutterWhiteBalance()
        if (reviewBoundary) {
            if (recordingSegmentFiles.isEmpty()) {
                recordingSegmentFinalizingForReview = false
                RecordingClock.reviewFinalizing.value = false
                runPendingRecordingAction()
            } else {
                buildCumulativeRecordingReview()
            }
        } else {
            // An unsolicited finalisation ends the logical session too; leaving a stale
            // URI/clock behind would imply that Resume can still append.
            recordingSegmentFinalizingForReview = false
            finishRecordingSession(deleteLatest = false)
            // The reducer owns `camera.recording`; without this the HUD came back from Home or
            // a camera eviction showing a frozen REC clock. Stop is idempotent on an idle controller.
            if (latestState.recording) onCameraCommand?.invoke(CameraCommand.StopVideoRecording)
        }
    }

    private fun startCamera2EightKSegment() {
        val sessionDirectory = recordingSessionDirectory ?: run {
            releaseShutterWhiteBalance()
            return
        }
        val fps = CameraCatalog.captureFrameRateFps(currentValue(latestState, ".frame_rate"))
            ?.takeIf { it in cachedEightKRates.orEmpty() }
            ?: run {
                Log.e(TAG, "8K record requested without a supported frame rate")
                reportRuntimeFailure("This lens cannot record 8K at the selected frame rate.")
                releaseShutterWhiteBalance()
                finishRecordingSession(deleteLatest = false)
                return
            }
        val boundCamera = camera ?: run {
            Log.w(TAG, "8K record requested without a bound preview; rebinding")
            bindCamera(force = true)
            camera
        } ?: run {
            reportRuntimeFailure("8K camera session could not be opened.")
            releaseShutterWhiteBalance()
            return
        }
        val cameraId = eightKCameraId ?: Camera2CameraInfo.from(boundCamera.cameraInfo).cameraId
        camera2EightKRecorder.onCaptureTelemetry = ::observeRecorderCapture
        val segmentFile = File(
            sessionDirectory,
            "segment-${(recordingSegmentFiles.size + 1).toString().padStart(4, '0')}.mp4",
        )
        activeRecordingSegmentFile = segmentFile
        val ev = exposureValue(latestState)
            ?.replace("+", "")
            ?.toDoubleOrNull()
        val evIndex = ev?.let { evCompensationIndex(boundCamera, it) }
        val host = previewView ?: run {
            releaseShutterWhiteBalance()
            return
        }
        val playbackFrameRate = playbackFps(latestState, fps)
        val hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED && currentValue(latestState, ".audio_recording") == "On"
        val hdrLogMode = resolvedHdrLogMode(latestState)
        val eightKBitrate = eightKVideoBitrateBps(latestState, fps, hdrLogMode)
        noteVideoBitrateLimit(MediaFormat.MIMETYPE_VIDEO_HEVC, EIGHT_K_SIZE, fps, eightKBitrate)

        cameraBindGeneration++
        cameraProvider?.unbindAll()
        camera = null
        videoCapture = null
        clearDirectHdrBinding()
        imageCapture = null
        imageAnalysis = null
        cam2Session = null
        cam2Surfaces = emptyList()
        try {
            camera2EightKRecorder.start(
                Camera2EightKRecorder.Request(
                    previewHost = host.target,
                    cameraId = cameraId,
                    fps = fps,
                    outputFile = segmentFile,
                    audioEnabled = hasAudio,
                    look = resolveLookPlan(latestState, cameraId, LookPipeline.EightK),
                    zoomRatio = recorderZoomRatio(latestState, cameraId),
                    focusDiopters = manualFocusRequestFor(latestState)?.diopters,
                    hdrLogMode = hdrLogMode,
                    videoBitrateBps = eightKBitrate,
                ),
                onStarted = {
                    currentRecordingSegmentDurationMs = 0L
                    RecordingClock.paused.value = false
                    cameraRequestHandler.removeCallbacks(directRecordingClockRunnable)
                    cameraRequestHandler.post(directRecordingClockRunnable)
                    DiveLog.i(
                        TAG,
                        "Direct 8K segment started: $segmentFile capture=${fps}fps " +
                            "playback=${playbackFrameRate}fps dynamicRange=$hdrLogMode " +
                            "audio=$hasAudio",
                    )
                },
                onFinalized = { result ->
                    finalizeCamera2EightKSegment(
                        segmentFile = segmentFile,
                        result = result,
                        captureFrameRate = fps,
                        playbackFrameRate = playbackFrameRate,
                    )
                },
            )
        } catch (error: Throwable) {
            Log.e(TAG, "Could not start direct 8K recording", error)
            reportRuntimeFailure("8K recording failed to start: ${error.message ?: "camera rejected the session"}")
            activeRecordingSegmentFile = null
            releaseShutterWhiteBalance()
            finishRecordingSession(deleteLatest = false)
            bindCamera(force = true)
        }
    }

    /**
     * Owner rule: a recorder failure never deletes a take that holds frames. The kept take shows
     * the failure's usual message once, then continues as a normal segment: retimed to the
     * selected playback fps, reviewed and published. Only this error path reads its headers.
     */
    private fun keepErroredTake(
        segmentFile: File,
        result: Result<Long>,
        message: (Throwable) -> String,
    ): Result<Long> {
        val error = result.exceptionOrNull() ?: return result
        if (!segmentFile.holdsEncodedMedia()) return result
        Log.e(TAG, "Recorder failed; keeping encoded take $segmentFile", error)
        reportRuntimeFailure(message(error))
        return Result.success(currentRecordingSegmentDurationMs) // the last 100 ms clock tick
    }

    /**
     * A take that ended without Stop, Pause or Delete (a recorder error, a lost source) waits for
     * its playback retime before the session ends. Until then that end is parked as a Stop, so a
     * Stop, Pause or Delete pressed meanwhile waits for this take instead of discarding it.
     */
    private fun parkUnsolicitedFinalize() {
        if (recordingSegmentFinalizingForReview) return
        recordingSegmentFinalizingForReview = true
        if (pendingRecordingAction == null) pendingRecordingAction = CameraCommand.StopVideoRecording
    }

    private fun finalizeCamera2EightKSegment(
        segmentFile: File,
        result: Result<Long>,
        captureFrameRate: Int,
        playbackFrameRate: Double,
    ) {
        cameraRequestHandler.removeCallbacks(directRecordingClockRunnable)
        if (activeRecordingSegmentFile == segmentFile) activeRecordingSegmentFile = null
        val timestampScale = captureToPlaybackTimestampScale(
            captureFrameRate,
            playbackFrameRate,
        )
        val label = "8K ${captureFrameRate}fps/${playbackFrameRate}fps playback"
        val outcome = keepErroredTake(segmentFile, result) { error -> "$label failed: ${error.message ?: "invalid output"}" }
        if (outcome.isFailure || kotlin.math.abs(timestampScale - 1.0) <= 0.000_001) {
            finalizeCamera2VariableRateSegment(segmentFile, outcome, label)
            return
        }

        // Camera2EightKRecorder holds a fixed [fps, fps] range for the whole take.
        parkUnsolicitedFinalize()
        finalizeWithPlayback(segmentFile, outcome.getOrThrow(), captureFrameRate, playbackFrameRate,
            fixedRate = true, reportPlaybackDuration = true) { file, duration ->
            finalizeCamera2VariableRateSegment(file, Result.success(duration), label)
        }
    }

    private fun playbackFps(state: CameraState, captureFps: Int): Double =
        CameraCatalog.effectivePlaybackFps(state.activeMode, currentValue(state, ".playback_fps"), captureFps)

    private fun selectedPipeline(state: CameraState): com.mobiledivecontrol.core.CameraPipeline {
        val rate = CameraCatalog.captureFrameRateFps(currentValue(state, ".frame_rate"))
        if (verifiedUhdProfile(state, rate) != null) return com.mobiledivecontrol.core.CameraPipeline.HighSpeed
        // An S24 lens without a Slow Motion size still needs a live viewfinder for switching lenses.
        if (state.activeMode == CameraModeId.SlowMotion && rate == null && state.capabilities?.galaxyS24VideoModes == true) {
            return com.mobiledivecontrol.core.CameraPipeline.CameraX
        }
        return com.mobiledivecontrol.core.selectPipeline(state.activeMode, currentValue(state, ".resolution"),
            rate, currentValue(state, ".log") == "On", state.capabilities?.galaxyS24VideoModes == true, selectedLensValue(state))
    }

    private fun usesNativeLogRecorder(state: CameraState): Boolean =
        selectedPipeline(state) == com.mobiledivecontrol.core.CameraPipeline.NativeLog

    private fun usesPreparedRecorder(state: CameraState): Boolean =
        selectedPipeline(state) in setOf(com.mobiledivecontrol.core.CameraPipeline.NativeLog,
            com.mobiledivecontrol.core.CameraPipeline.Prepared, com.mobiledivecontrol.core.CameraPipeline.HighSpeed,
            com.mobiledivecontrol.core.CameraPipeline.RegularUhd)

    private fun preparedControls(cameraId: String): PreparedCamera2Recorder.Controls {
        val characteristics = characteristicsFor(cameraId)
        val slowMotion = latestState.activeMode == com.mobiledivecontrol.core.CameraModeId.SlowMotion
        val zoom = recorderZoomRatio(latestState, cameraId)
        return PreparedCamera2Recorder.Controls(
            look = resolveLookPlan(latestState, cameraId, if (usesNativeLogRecorder(latestState)) LookPipeline.NativeLog else LookPipeline.Prepared),
            zoom = zoom,
            torch = currentValue(latestState, ".flash") in setOf("On", "Torch"),
            focus = manualFocusRequestFor(latestState)?.diopters,
            fixedFocus = selectedFocusCapability(latestState)?.supportsManualFocus == false &&
                !(slowMotion && zoom >= 1f &&
                    (characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f),
            singleAf = currentValue(latestState, ".focus_mode") == "Single AF",
            focusAssist = isFocusAssistEnabled(latestState),
            exposureAssist = exposureAssistMode(latestState),
        )
    }

    /** The direct LOG recorder has no CameraX Camera object; preserve the same live controls. */
    private fun populateNativeLogLook(builder: CaptureRequest.Builder, cameraId: String) {
        CameraControls.writeLook(Camera2RequestSink(builder),
            resolveLookPlan(latestState, cameraId, LookPipeline.NativeLog))
    }

    private fun recorderZoomRatio(state: CameraState, cameraId: String): Float {
        val chars = characteristicsFor(cameraId)
        val range = if (Build.VERSION.SDK_INT >= 30)
            chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) else null
        val lens = selectedLensValue(state)
        val logicalZoom = slowMotionZoom.resolve(lens, requestedZoomRatio(lens).toFloat())
        val pinnedTele = lens == "3x" && selectedPipeline(state) == com.mobiledivecontrol.core.CameraPipeline.RegularUhd
        val sourceZoom = if (pinnedTele || (cameraId != backCameraProfile?.logicalCameraId && lens != "front"))
            logicalZoom / requestedZoomRatio(lens).toFloat() else logicalZoom
        // A constrained session (100 fps and up) cannot change sensor: on the logical camera a zoom below
        // the selected lens's own ratio failed every request (S25 at 240 fps, 0.9 on the 1x lens: error 4).
        val lensFloor = if (cameraId == backCameraProfile?.logicalCameraId &&
            (CameraCatalog.captureFrameRateFps(currentValue(state, ".frame_rate")) ?: 0) >= 100
        ) requestedZoomRatio(lens).toFloat() else 0f
        return sourceZoom.coerceAtLeast(lensFloor)
            .coerceIn(range?.lower ?: 1f,
                range?.upper ?: chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f)
    }

    private fun bindPreparedRecorder(continuityPrepared: Boolean = false) {
        if (cameraNeedsCooling()) return
        val host = previewView ?: return
        if (pendingCameraGraphBindAfterRelease != null) return
        if (preparedRecorder.isBusy) {
            preparedRecorder.config?.cameraId?.let { preparedRecorder.update(preparedControls(it)) }
            return
        }
        if (SystemClock.elapsedRealtime() < preparedRetryAfterMs) return
        val nativeLog = usesNativeLogRecorder(latestState)
        val slowMotion = latestState.activeMode == com.mobiledivecontrol.core.CameraModeId.SlowMotion
        val captureFps = CameraCatalog.captureFrameRateFps(currentValue(latestState, ".frame_rate"))
        val uhdProfile = verifiedUhdProfile(latestState, captureFps)
        val id = uhdProfile?.cameraId ?: selectedCameraIdForBinding(latestState, desiredLensFacing(latestState)) ?: return
        if (slowMotion) {
            val route = "$id:${selectedLensValue(latestState)}"
            if (route != probedSlowMotionRoute) {
                probedSlowMotionRoute = route
                reportCameraCapabilities()
            }
        } else probedSlowMotionRoute = null
        val size = highSpeedResolutionSize(desiredResolutionValue(latestState)) ?: return
        if (size == UhdCaptureProfile.size && captureFps in listOf(100, 120) && uhdProfile == null) return
        if (uhdProfile == null && slowMotion && (captureFps ?: 0) >= 100) {
            val map = context.getSystemService(CameraManager::class.java).getCameraCharacteristics(id)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            // The capability callback may still be updating the reducer after a lens switch.
            // Wait for its supported rate instead of opening a known-invalid front-camera session.
            val acceptsRate = runCatching { map?.getHighSpeedVideoFpsRangesFor(size)
                ?.any { it.lower == SlowMotionRecordingPolicy.sourceFrameRate(checkNotNull(captureFps)) &&
                    it.upper == it.lower } == true }.getOrDefault(false)
            if (!acceptsRate) return
        }
        val selection = preparedRecorderConfig(latestState, id, size, captureFps, uhdProfile)
        val nativeLogRates = latestState.capabilities?.nativeLogFrameRates ?: setOf(30)
        if (nativeLog && (captureFps !in nativeLogRates || size.width > 3840 || size.height > 2160 || id != "0")) {
            preparedRecorder.release()
            pendingCaptureActionAfterGraphBind = null
            reportRuntimeFailure("Native LOG currently requires the rear camera at FHD/UHD ${nativeLogRates.sorted().joinToString("/")} fps")
            return
        }
        preparedRecorder.configureNativeLogRequest = if (nativeLog) ({ builder -> populateNativeLogLook(builder, id) }) else null
        preparedRecorder.onCaptureTelemetry = ::observeRecorderCapture
        preparedRecorder.onHyperlapseCapture = ::observeHyperlapseSuggestion
        val controls = runCatching { preparedControls(id) }.getOrElse { error ->
            preparedRetryAfterMs = SystemClock.elapsedRealtime() + 2000L
            Log.w(TAG, "Recording camera temporarily unavailable", error)
            return
        }
        if (deferPreparedBitrateReopen(selection, continuityPrepared)) {
            preparedRecorder.update(controls)
            return
        }
        if (preparedRecorder.config == selection) {
            cancelPreparedBitrateReopen()
            cancelPreparedFirstFrameWait()
            preparedRecorder.update(controls)
            // Rapid navigation may return to this still-live graph while its cover is pending.
            if (continuityPrepared) onPreviewPresented?.invoke()
            return
        }
        if (camera != null) {
            // Availability of the incoming ID says nothing about a conflicting outgoing
            // CameraX device. Wait for the old ID to close before opening the direct camera.
            val provider = cameraProvider ?: return
            val owner = lifecycleOwner ?: return
            releaseCameraGraphThenBindLatest(provider, owner, host, presentationPrepared = continuityPrepared)
            return
        }
        if (!continuityPrepared && preparedRecorder.ownsCamera && deferForPreviewContinuity()) return
        if (awaitPreparedFirstFrame()) return
        cancelResumeStreamCheck()
        cancelPresentedGraphTransition()
        cancelPreparedBitrateReopen()
        cancelPreparedFirstFrameWait()
        cancelCameraBindRetry(resetAttempts = true)
        cameraBindGeneration++
        // The COMPATIBLE recorder host retires any SurfaceView graph: drop its presentation state.
        directPresentationTarget = null
        lastDirectFrameAtMs = 0L
        stoppedPreviewRefresh = null
        preparedRecorder.release()
        cameraProvider?.unbindAll()
        camera = null
        videoCapture = null
        clearDirectHdrBinding()
        imageCapture = null
        imageAnalysis = null
        cam2Session = null
        cam2Surfaces = emptyList()
        focusRampBuilder = null
        nativeFocusActive = false
        deferredNavigationGraphKey = null
        pendingCameraBindGraphKey = null
        noteVideoBitrateLimit(videoMime(selection.codec), selection.size,
            selection.highSpeedFps ?: selection.playbackFps, selection.videoBitrateBps)
        preparedRecorder.prepare(host.select(PreviewView.ImplementationMode.COMPATIBLE), selection, controls,
            onReady = {
                pendingCaptureActionAfterGraphBind?.let { action ->
                    pendingCaptureActionAfterGraphBind = null
                    cameraRequestHandler.post(action)
                }
                releasePreparedFirstFrameWait()
            },
            onPresented = { onPreviewPresented?.invoke() },
            onError = { error ->
                preparedRetryAfterMs = SystemClock.elapsedRealtime() + 2000L
                pendingCaptureActionAfterGraphBind = null
                reportRuntimeFailure("Recording preview failed: ${error.message}")
            },
        )
    }

    /**
     * The recorder [bindPreparedRecorder] opens for [state] on camera [id] at [size]. The shutter's
     * readiness check builds the same value, so both always name one configuration.
     */
    private fun preparedRecorderConfig(
        state: CameraState,
        id: String,
        size: Size,
        captureFps: Int?,
        uhdProfile: UhdCaptureProfile?,
    ): PreparedCamera2Recorder.Config {
        val highSpeed = isHighSpeedSelection(state)
        val nativeLog = usesNativeLogRecorder(state)
        val slowMotion = state.activeMode == com.mobiledivecontrol.core.CameraModeId.SlowMotion
        // 48/100 fps Slow Motion records its 60/120 fps source; Save selects the frames (legacy).
        val sourceFps = if (slowMotion && uhdProfile == null) captureFps?.let(CameraCatalog::slowMotionSourceFps) else captureFps
        val highSpeedCodec = if (uhdProfile == null && highSpeed && sourceFps != null) {
            val preferHevc = slowMotion || currentValue(state, ".video_format")?.startsWith("HEVC") == true
            val hevc = encoderSupports(size, sourceFps, MediaFormat.MIMETYPE_VIDEO_HEVC)
            if (hevc && (preferHevc || !encoderSupports(size, sourceFps, MediaFormat.MIMETYPE_VIDEO_AVC)))
                TimeLapseVideoCodec.HEVC else TimeLapseVideoCodec.H264
        } else null
        val speed = hyperlapseSpeedFactor(currentValue(state, ".speed"), currentValue(state, ".day_night"), suggestedHyperlapseMotionSpeedMode)
        val selection = uhdProfile?.config(currentValue(state, ".audio_recording") != "Off") ?: PreparedCamera2Recorder.Config(
            regularUhd = selectedPipeline(state) == com.mobiledivecontrol.core.CameraPipeline.RegularUhd,
            cameraId = id,
            size = size,
            highSpeedFps = if (highSpeed && !nativeLog) sourceFps else null,
            captureRate = if (nativeLog) 30.0 else hyperlapseCaptureRateFps(speed),
            playbackFps = if (highSpeed) checkNotNull(sourceFps) else if (nativeLog) captureFps ?: 30 else 30,
            codec = if (nativeLog) TimeLapseVideoCodec.HEVC else highSpeedCodec ?: hyperlapseVideoCodec(currentValue(state, ".video_format")),
            night = !highSpeed && !nativeLog && (currentValue(state, ".day_night") == "Night" ||
                currentValue(state, ".speed")?.startsWith("Night ") == true),
            slowMotion = slowMotion,
            nativeLog = nativeLog,
            leanNativeLog = nativeLog && LEAN_NATIVE_LOG,
            declaredHighSpeed = highSpeed && !nativeLog &&
                SamsungSlowMotionPolicy.declares(Build.MANUFACTURER, Build.MODEL, sourceFps),
            slowMotionShootingMode = highSpeed && !nativeLog && SamsungSlowMotionPolicy.slowMotionShootingMode(
                Build.MANUFACTURER, Build.MODEL, sourceFps, lensFocuses(id)),
            manualControls = highSpeed && !nativeLog &&
                SamsungSlowMotionPolicy.manualControls(Build.MANUFACTURER, Build.MODEL, sourceFps),
            recordAudio = currentValue(state, ".audio_recording") != "Off",
            nativeStabilization = currentValue(state, ".video_stabilization") == "Standard",
            hyperlapseAuto = state.activeMode == com.mobiledivecontrol.core.CameraModeId.Hyperlapse && currentValue(state, ".speed") == "Auto",
            // A logical zoom of 3x can remain a crop of the main sensor in dim light. Pin both
            // regular recorder outputs to the selected lens so its calibrated focus range is
            // applied to that lens, just as in the CameraX manual-focus graph. Keep the route
            // across AF/manual changes; high-speed and native LOG retain their required topology.
            physicalCameraId = if (Build.VERSION.SDK_INT >= 28 && !nativeLog && (captureFps ?: 0) < 100 &&
                id == backCameraProfile?.logicalCameraId) selectedLensProfile(state)?.physicalCameraId else null,
        )
        // Auto (the default) allocates nothing more on this per-applyState path.
        val bitrate = preparedVideoBitrateBps(state, selection) ?: return selection
        return selection.copy(videoBitrateBps = bitrate)
    }

    /** What [bindPreparedRecorder] opens for [state]; null until a camera and size can be named. */
    private fun desiredPreparedRecorderConfig(state: CameraState): PreparedCamera2Recorder.Config? {
        val captureFps = CameraCatalog.captureFrameRateFps(currentValue(state, ".frame_rate"))
        val uhdProfile = verifiedUhdProfile(state, captureFps)
        val id = uhdProfile?.cameraId ?: selectedCameraIdForBinding(state, desiredLensFacing(state)) ?: return null
        val size = highSpeedResolutionSize(desiredResolutionValue(state)) ?: return null
        return preparedRecorderConfig(state, id, size, captureFps, uhdProfile)
    }

    /**
     * Whether the open recorder records what [desired] names. prepare() picks the relay viewfinder
     * buffer itself, and Hyperlapse Auto re-derives its cadence from Samsung's live suggestion;
     * neither makes an open recorder stale for the shutter.
     */
    private fun preparedRecorderMatches(
        prepared: PreparedCamera2Recorder.Config?,
        desired: PreparedCamera2Recorder.Config,
    ): Boolean = prepared != null && prepared == desired.copy(
        relayViewfinder = prepared.relayViewfinder,
        captureRate = if (desired.hyperlapseAuto) prepared.captureRate else desired.captureRate,
    )

    private var preparedBitrateRequestBps: Int? = null
    private var preparedBitrateRequestAtMs = 0L
    private var pendingPreparedBitrateReopen: Runnable? = null

    /**
     * Video bitrate rungs stepped on a prepared route within the graph quiet period (a held housing
     * button repeats faster than that) reopen the camera once, after the choice rests. Separate
     * presses further apart than the quiet period still reopen once each. A waiting shutter or an
     * already covered transition reopens at once.
     */
    private fun deferPreparedBitrateReopen(
        selection: PreparedCamera2Recorder.Config,
        continuityPrepared: Boolean,
    ): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (selection.videoBitrateBps != preparedBitrateRequestBps) {
            preparedBitrateRequestBps = selection.videoBitrateBps
            preparedBitrateRequestAtMs = now
        }
        val prepared = preparedRecorder.config ?: return false
        if (continuityPrepared || pendingCaptureActionAfterGraphBind != null || prepared == selection ||
            prepared != selection.copy(videoBitrateBps = prepared.videoBitrateBps)
        ) return false
        val quietMs = cameraGraphRequestQuietRemainingMs(preparedBitrateRequestAtMs, now)
        if (quietMs <= 0L) return false
        pendingPreparedBitrateReopen?.let(cameraRequestHandler::removeCallbacks)
        val reopen = Runnable {
            pendingPreparedBitrateReopen = null
            if (cameraInitializationComplete && usesPreparedRecorder(latestState)) bindPreparedRecorder()
        }
        pendingPreparedBitrateReopen = reopen
        cameraRequestHandler.postDelayed(reopen, quietMs)
        return true
    }

    private fun cancelPreparedBitrateReopen() {
        pendingPreparedBitrateReopen?.let(cameraRequestHandler::removeCallbacks)
        pendingPreparedBitrateReopen = null
    }

    private var preparedFirstFrameWait: Runnable? = null
    private var preparedFirstFrameDeadlineMs = 0L

    /**
     * Closing a prepared session before its first frame stalls the S25 camera HAL: close() then
     * blocks the main thread for about 7 s ("waitUntilDrained failed", "Shutting down in an error
     * state"; the legacy app does the same on two quick Slow Motion frame-rate presses). A graph
     * change that would close a session still opening (quick presses on frame rate, size, lens or
     * Video bitrate) waits for that first frame, at most [PREPARED_FIRST_FRAME_WAIT_MS], and then
     * rebinds once with the latest selection. True while the caller must wait.
     */
    private fun awaitPreparedFirstFrame(): Boolean {
        if (!preparedRecorder.ownsCamera || preparedRecorder.hasFirstFrame) return false
        val now = SystemClock.elapsedRealtime()
        if (preparedFirstFrameDeadlineMs == 0L) preparedFirstFrameDeadlineMs = now + PREPARED_FIRST_FRAME_WAIT_MS
        val remainingMs = preparedFirstFrameDeadlineMs - now
        if (remainingMs <= 0L) return false
        preparedFirstFrameWait?.let(cameraRequestHandler::removeCallbacks)
        lateinit var wait: Runnable
        wait = Runnable {
            if (preparedFirstFrameWait !== wait) return@Runnable
            preparedFirstFrameWait = null
            // Paused or detached meanwhile: the resume bind opens the latest selection instead.
            if (lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != true) return@Runnable
            bindCamera(force = true, continuityPrepared = true)
        }
        preparedFirstFrameWait = wait
        cameraRequestHandler.postDelayed(wait, remainingMs)
        return true
    }

    /** The prepared session's first frame arrived: a graph change waiting for it runs now. */
    private fun releasePreparedFirstFrameWait() {
        val wait = preparedFirstFrameWait ?: return
        cameraRequestHandler.removeCallbacks(wait)
        cameraRequestHandler.post(wait)
    }

    private fun cancelPreparedFirstFrameWait() {
        preparedFirstFrameWait?.let(cameraRequestHandler::removeCallbacks)
        preparedFirstFrameWait = null
        preparedFirstFrameDeadlineMs = 0L
    }

    private fun observeRecorderCapture(result: TotalCaptureResult) {
        val now = SystemClock.elapsedRealtime()
        // The HUD refreshes twice a second. The separate qualification observer still gets every frame.
        if (preparedRecorder.config?.uhdProfile?.samsungSlowMotion == true && now - lastFocusResultLogAtMs < 500L) return
        lastAeSensitivity = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: lastAeSensitivity
        lastAeExposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: lastAeExposureNs
        lastAeFpsRange = result.get(CaptureResult.CONTROL_AE_TARGET_FPS_RANGE) ?: lastAeFpsRange
        lastObservedFocusDiopters = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: lastObservedFocusDiopters
        val gains = result.get(CaptureResult.COLOR_CORRECTION_GAINS)
        lastObservedColorGains = gains ?: lastObservedColorGains
        if (wbIsAuto(latestState)) {
            lastAutoColorTransform = result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM) ?: lastAutoColorTransform
            lastAutoColorGains = gains ?: lastAutoColorGains
        }
        if (preparedRecorder.config?.nativeLog == true && result.get(CaptureResult.CONTROL_AWB_LOCK) == true) nativeLogAwbAction?.invoke()
        if (now - lastFocusResultLogAtMs < 500L) return
        lastFocusResultLogAtMs = now
        if (!vendorResultKeysProbed) {
            vendorResultKeysProbed = true
            vendorColorTempResultKey = makeVendorResultKey("samsung.android.control.colorTemperature")
            vendorEvMeterResultKey = makeVendorResultKey("samsung.android.control.evCompensationValue")
        }
        val kelvin = readVendorKelvin(result)
        val ev = readVendorResult(result, vendorEvMeterResultKey) { vendorEvMeterResultKey = null }
        onMeteredExposure?.invoke(com.mobiledivecontrol.core.MeteredExposure(
            iso = lastAeSensitivity, shutterNs = lastAeExposureNs, wbKelvin = kelvin, evTenths = ev))
        if (!wbIsAuto(latestState)) wbManualSeenAtMs = now
        else if (now - wbManualSeenAtMs > WB_AUTO_SETTLE_MS && kelvin != null && gains != null) {
            lastAutoWbAnchor = WbAnchor(kelvin, gains, lastAutoColorTransform, now)
            harvestAwbCurvePoint(kelvin, gains, lastAutoColorTransform, now)
        }
    }

    private fun startCamera2TimeLapseSegment() = startPreparedSegment(highSpeed = false)
    private fun startCamera2HighSpeedSegment() = startPreparedSegment(highSpeed = true)

    private fun startPreparedSegment(highSpeed: Boolean) {
        if (blockHotRecordingStart()) return
        val directory = recordingSessionDirectory ?: return
        val nativeLog = preparedRecorder.config?.nativeLog == true
        if (!preparedRecorder.isReady) {
            val generation = recordingSegmentStartGeneration
            pendingCaptureActionAfterGraphBind = {
                if (generation == recordingSegmentStartGeneration && recordingSessionActive) startPreparedSegment(highSpeed)
            }
            return
        }
        val file = File(directory, "segment-${(recordingSegmentFiles.size + 1).toString().padStart(4, '0')}.mp4")
        activeRecordingSegmentFile = file
        val fps = CameraCatalog.captureFrameRateFps(currentValue(latestState, ".frame_rate")) ?: 120
        val nativeLogFps = preparedRecorder.config?.playbackFps ?: 30
        val playback = playbackFps(latestState, if (nativeLog) nativeLogFps else fps)
        val slowMotion = latestState.activeMode == CameraModeId.SlowMotion
        // The bound recorder's cadence: 60/120 fps for a 48/100 fps Slow Motion selection.
        val sourceFps = preparedRecorder.config?.highSpeedFps ?: fps
        val frameSelected = slowMotion && highSpeed && !nativeLog && sourceFps != fps
        // Constrained sessions deliver frames in capture batches whose timestamps the HAL may interpolate.
        // An exact playback clock (a silent take slowed to a fixed rate) rewrites every delta, so only
        // takes that keep their recorded relative timing need the batch timing restored.
        val keepsClock = frameSelected || preparedRecorder.config?.recordAudio == true ||
            kotlin.math.abs(captureToPlaybackTimestampScale(fps, playback) - 1.0) <= 0.000_001
        val batchSourceFps = preparedRecorder.config?.takeIf { highSpeed && !nativeLog && keepsClock && it.constrained }?.highSpeedFps
        // Read now: a release before the finalize callback clears the recorder's config.
        val sourceBitrateBps = if (frameSelected) preparedRecorder.config?.videoBitrateBps else null
        try {
            preparedRecorder.start(file,
                onStarted = {
                    currentRecordingSegmentDurationMs = 0L
                    RecordingClock.paused.value = false
                    cameraRequestHandler.removeCallbacks(directRecordingClockRunnable)
                    cameraRequestHandler.post(directRecordingClockRunnable)
                },
                onFinalized = { result ->
                    if (nativeLog) finalizeCamera2HighSpeedSegment(file, result, nativeLogFps, playback, "Native LOG")
                    else if (highSpeed) finalizeCamera2HighSpeedSegment(file, result, fps, playback,
                        slowMotionSourceFps = sourceFps.takeIf { slowMotion }, frameSelected = frameSelected,
                        sourceBitrateBps = sourceBitrateBps, batchSourceFps = batchSourceFps)
                    else finalizeCamera2VariableRateSegment(file, result, "Hyperlapse")
                },
            )
        } catch (error: Throwable) {
            if (nativeLog || highSpeed) completeCamera2HighSpeedSegment(file, Result.failure(error),
                if (nativeLog) "Native LOG" else "High-speed")
            else finalizeCamera2VariableRateSegment(file, Result.failure(error), "Hyperlapse")
        }
    }

    private fun finalizeCamera2HighSpeedSegment(
        segmentFile: File, result: Result<Long>, captureFps: Int, playbackFps: Double, label: String = "High-speed",
        slowMotionSourceFps: Int? = null, frameSelected: Boolean = false, sourceBitrateBps: Int? = null,
        batchSourceFps: Int? = null,
    ) {
        cameraRequestHandler.removeCallbacks(directRecordingClockRunnable)
        if (activeRecordingSegmentFile == segmentFile) activeRecordingSegmentFile = null
        val outcome = keepErroredTake(segmentFile, result) { error ->
            "$label recording failed: ${error.message ?: "invalid output"}"
        }
        if (batchSourceFps == null || outcome.isFailure) {
            continueCamera2HighSpeedSegment(segmentFile, outcome, captureFps, playbackFps, label,
                slowMotionSourceFps, frameSelected, sourceBitrateBps)
            return
        }
        // Restore the sensor frame period inside each capture batch (the S25 at 120 fps stamps
        // them 1/240 s apart) before review, playback conversion or Save reads the take. Only the
        // stts deltas change, off the main thread; any failure keeps the take as recorded.
        // Park an unrequested end first: a Stop, Pause or Delete arriving during the pass must wait
        // for this take instead of finishing (and deleting) the session under it.
        parkUnsolicitedFinalize()
        highSpeedBatchTimingExecutor.execute {
            SlowMotionMp4Clock.deinterpolateBatchesInPlace(segmentFile, batchSourceFps)
                .onSuccess { restored ->
                    if (restored) DiveLog.i(TAG, "High-speed batch timestamps restored: ${segmentFile.name} sourceFps=$batchSourceFps")
                }
                .onFailure { Log.w(TAG, "High-speed batch timestamps left as recorded", it) }
            ContextCompat.getMainExecutor(context).execute {
                continueCamera2HighSpeedSegment(segmentFile, outcome, captureFps, playbackFps, label,
                    slowMotionSourceFps, frameSelected, sourceBitrateBps)
            }
        }
    }

    private fun continueCamera2HighSpeedSegment(
        segmentFile: File, outcome: Result<Long>, captureFps: Int, playbackFps: Double, label: String,
        slowMotionSourceFps: Int?, frameSelected: Boolean, sourceBitrateBps: Int?,
    ) {
        if (outcome.isSuccess && frameSelected) {
            // Keep the 60/120 fps source reviewable at once: the player supplies the output speed,
            // and only Save selects the 48/100 fps frames and encodes them (the legacy contract).
            recordingNeedsCadenceExport = true
            recordingCadenceFps = captureFps
            recordingCadencePlaybackFps = playbackFps
            recordingCadenceSourceBitrateBps = sourceBitrateBps
            if (recordingClockSession == RecordingClock.session) {
                RecordingClock.reviewPlaybackSpeed.value = (playbackFps / captureFps).toFloat()
            }
            completeCamera2HighSpeedSegment(segmentFile, outcome, label)
            return
        }
        val scale = captureToPlaybackTimestampScale(captureFps, playbackFps)
        if (outcome.isFailure || kotlin.math.abs(scale - 1.0) <= 0.000_001) {
            completeCamera2HighSpeedSegment(segmentFile, outcome, label)
            return
        }
        // These recorders hold a fixed sensor cadence. The HUD clock and the review's recorded-FPS
        // readout count capture (wall-clock) time, not the slowed output's length.
        parkUnsolicitedFinalize()
        finalizeWithPlayback(segmentFile, outcome.getOrThrow(), captureFps, playbackFps, fixedRate = true,
            reportPlaybackDuration = false, slowMotionSourceFps = slowMotionSourceFps) { file, duration ->
            completeCamera2HighSpeedSegment(file, Result.success(duration), label)
        }
    }

    private fun completeCamera2HighSpeedSegment(segmentFile: File, result: Result<Long>, label: String = "High-speed") {
        val reviewBoundary = recordingSegmentFinalizingForReview
        result.onSuccess { durationMs ->
            currentRecordingSegmentDurationMs = durationMs
            completedRecordingDurationMs += durationMs
            RecordingClock.durationMs.value = completedRecordingDurationMs
            RecordingClock.playbackDurationMs.value = completedRecordingDurationMs
            if (segmentFile.isFile && segmentFile.length() > 0L) recordingSegmentFiles += segmentFile
            DiveLog.i(TAG, "$label segment finalized: $segmentFile durationMs=$durationMs")
        }.onFailure { error ->
            Log.e(TAG, "$label segment finalize failed", error)
            segmentFile.delete()
            RecordingClock.reviewUri.value = null
            reportRuntimeFailure("$label recording failed: ${error.message ?: "invalid output"}")
        }
        currentRecordingSegmentDurationMs = 0L
        releaseShutterWhiteBalance()
        rebindAfterDirectRecording()
        if (reviewBoundary) {
            if (recordingSegmentFiles.isEmpty()) {
                recordingSegmentFinalizingForReview = false
                RecordingClock.reviewFinalizing.value = false
                runPendingRecordingAction()
            } else {
                buildCumulativeRecordingReview()
            }
        } else {
            recordingSegmentFinalizingForReview = false
            finishRecordingSession(deleteLatest = false)
            // The reducer owns `camera.recording`: an unrequested end (recorder error, lost source)
            // must not leave a frozen REC clock. A user or controller Stop has already cleared it.
            if (latestState.recording) onCameraCommand?.invoke(CameraCommand.StopVideoRecording)
        }
    }

    /** A direct recorder can finish after ON_PAUSE; never rebind CameraX into a dead surface. */
    private fun rebindAfterDirectRecording() {
        if (preparedRecorder.ownsCamera) return
        val owner = lifecycleOwner
        val host = previewView
        if (owner == null || host == null ||
            !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            !host.isAttachedToWindow
        ) {
            DiveLog.i(TAG, "Skipping direct-recorder rebind while camera surface is inactive")
            return
        }
        bindCamera(force = true)
    }

    private fun finalizeCamera2VariableRateSegment(
        segmentFile: File,
        result: Result<Long>,
        modeLabel: String,
    ) {
        cameraRequestHandler.removeCallbacks(directRecordingClockRunnable)
        val reviewBoundary = recordingSegmentFinalizingForReview
        if (activeRecordingSegmentFile == segmentFile) activeRecordingSegmentFile = null
        val outcome = keepErroredTake(segmentFile, result) { error -> "$modeLabel failed: ${error.message ?: "invalid output"}" }
        outcome.onSuccess { durationMs ->
            currentRecordingSegmentDurationMs = durationMs
            completedRecordingDurationMs += durationMs
            RecordingClock.durationMs.value = completedRecordingDurationMs
            RecordingClock.playbackDurationMs.value = if (modeLabel == "Hyperlapse") {
                hyperlapsePlaybackDurationMs(
                    completedRecordingDurationMs,
                    RecordingClock.timeLapseSpeedFactor.value,
                )
            } else {
                completedRecordingDurationMs
            }
            if (segmentFile.isFile && segmentFile.length() > 0L) recordingSegmentFiles += segmentFile
            DiveLog.i(TAG, "Direct $modeLabel segment finalized: $segmentFile durationMs=$durationMs")
        }.onFailure { error ->
            Log.e(TAG, "Direct $modeLabel segment finalize failed", error)
            segmentFile.delete()
            RecordingClock.reviewUri.value = null
            reportRuntimeFailure("$modeLabel failed: ${error.message ?: "invalid output"}")
        }
        currentRecordingSegmentDurationMs = 0L
        releaseShutterWhiteBalance()
        rebindAfterDirectRecording()
        if (reviewBoundary) {
            if (recordingSegmentFiles.isEmpty()) {
                recordingSegmentFinalizingForReview = false
                RecordingClock.reviewFinalizing.value = false
                runPendingRecordingAction()
            } else {
                buildCumulativeRecordingReview()
            }
        } else {
            recordingSegmentFinalizingForReview = false
            finishRecordingSession(deleteLatest = false)
            // The reducer owns `camera.recording`: an unrequested end (recorder error, lost source)
            // must not leave a frozen REC clock. A user or controller Stop has already cleared it.
            if (latestState.recording) onCameraCommand?.invoke(CameraCommand.StopVideoRecording)
        }
    }

    private fun buildCumulativeRecordingReview() {
        // Stop and Delete already own the completed recording. Only a pause needs a review
        // copy. A Stop arriving during an ongoing review can still reuse its finished file.
        if (pendingRecordingAction == CameraCommand.StopVideoRecording ||
            pendingRecordingAction == CameraCommand.DeleteVideoRecording) {
            recordingSegmentFinalizingForReview = false
            runPendingRecordingAction()
            return
        }
        val sessionDirectory = recordingSessionDirectory ?: run {
            recordingSegmentFinalizingForReview = false
            RecordingClock.reviewFinalizing.value = false
            runPendingRecordingAction()
            return
        }
        val segments = recordingSegmentFiles.toList()
        val reviewFile = File(sessionDirectory, "review.mp4")
        val measureSlowMotion = latestState.activeMode == CameraModeId.SlowMotion
        // A 48/100 fps review plays its 60/120 fps source; the readout counts the frames Save keeps.
        val cadenceFps = recordingCadenceFps.takeIf { recordingNeedsCadenceExport }
        RecordingClock.reviewUri.value = null
        RecordingClock.reviewFrameCount.value = null
        RecordingClock.reviewFinalizing.value = true
        recordingFinalizeExecutor.execute {
            val result = RecordingSessionMuxer.buildReview(segments, reviewFile)
            val sourceFrames = if (measureSlowMotion) result.getOrNull()?.path?.let(RecordingSessionMuxer::videoFrameCount) else null
            val frameCount = if (sourceFrames != null && cadenceFps != null) {
                SlowMotionRecordingPolicy.selectedFrameCount(sourceFrames, cadenceFps)
            } else sourceFrames
            ContextCompat.getMainExecutor(context).execute completion@{
                if (recordingSessionDirectory != sessionDirectory || !recordingSessionActive) {
                    return@completion
                }
                result
                    .onSuccess { uri ->
                        // A single finalized CameraX segment is already reviewable and is
                        // deliberately returned directly to avoid a lossless-but-expensive full
                        // remux. Multi-segment sessions still return the cumulative review file.
                        // buildReview checked it on the finalize thread; Save checks it again there.
                        recordingReviewFile = uri.path?.let(::File)
                        recordingReviewSegmentCount = segments.size
                        RecordingClock.reviewFrameCount.value = frameCount
                        RecordingClock.reviewUri.value = uri
                        DiveLog.i(TAG, "Cumulative recording preview ready: $uri")
                    }
                    .onFailure { error ->
                        recordingReviewFile = null
                        RecordingClock.reviewUri.value = null
                        Log.e(TAG, "Could not build cumulative recording preview", error)
                    }
                recordingSegmentFinalizingForReview = false
                RecordingClock.reviewFinalizing.value = false
                runPendingRecordingAction()
            }
        }
    }

    private fun pauseVideoRecording() {
        recordingSegmentStartGeneration++
        RecordingClock.paused.value = true
        RecordingClock.reviewUri.value = null
        RecordingClock.reviewFinalizing.value = true
        pendingRecordingAction = null
        if (directCamera2RecorderBusy()) {
            recordingSegmentFinalizingForReview = true
            stopDirectCamera2Recorder()
            return
        }
        val recording = activeRecording
        if (recording == null) {
            RecordingClock.reviewFinalizing.value = false
            releaseShutterWhiteBalance()
            return
        }
        recordingSegmentFinalizingForReview = true
        // stop(), rather than pause(), is load-bearing: it writes the MP4 index and yields the
        // output URI required by both preview and deletion.
        recording.stop()
    }

    private fun resumeVideoRecording() {
        if (blockHotRecordingStart()) return
        RecordingClock.paused.value = false
        if (recordingSegmentFinalizingForReview) {
            pendingRecordingAction = CameraCommand.ResumeVideoRecording
            return
        }
        pendingRecordingAction = null
        if (!recordingSessionActive) {
            sessionRequestedVideoBitrateBps = requestedVideoBitrateBps(latestState)
            recordingSessionActive = true
            refreshCinematicFramePeriod()
            RecordingRecovery.recordingActive = true
        }
        startRecordingSegment()
    }

    private fun runPendingRecordingAction() {
        val action = pendingRecordingAction
        pendingRecordingAction = null
        when (action) {
            CameraCommand.ResumeVideoRecording -> resumeVideoRecording()
            CameraCommand.StopVideoRecording -> {
                finishRecordingSession(deleteLatest = false)
                // A parked unrequested end still shows REC in the reducer; see parkUnsolicitedFinalize.
                if (latestState.recording) onCameraCommand?.invoke(CameraCommand.StopVideoRecording)
            }
            CameraCommand.DeleteVideoRecording -> finishRecordingSession(deleteLatest = true)
            else -> Unit
        }
    }

    private fun stopVideoRecording() {
        if (recordingSegmentFinalizingForReview) {
            // A user Delete parked behind this finalize stays a Delete: no Stop (ON_PAUSE,
            // thermal Cooling, leaving Camera mode) may turn it into a publish.
            if (pendingRecordingAction != CameraCommand.DeleteVideoRecording) {
                pendingRecordingAction = CameraCommand.StopVideoRecording
            }
            return
        }
        if (directCamera2RecorderBusy()) {
            pendingRecordingAction = CameraCommand.StopVideoRecording
            recordingSegmentFinalizingForReview = true
            RecordingClock.reviewFinalizing.value = true
            stopDirectCamera2Recorder()
            return
        }
        val recording = activeRecording
        if (recording != null) {
            pendingRecordingAction = CameraCommand.StopVideoRecording
            recordingSegmentFinalizingForReview = true
            RecordingClock.reviewFinalizing.value = true
            recording.stop()
            return
        }
        finishRecordingSession(deleteLatest = false)
    }

    private fun deleteVideoRecording() {
        if (recordingSegmentFinalizingForReview) {
            pendingRecordingAction = CameraCommand.DeleteVideoRecording
            markRecordingSessionDiscarded()
            return
        }
        if (directCamera2RecorderBusy()) {
            pendingRecordingAction = CameraCommand.DeleteVideoRecording
            markRecordingSessionDiscarded()
            recordingSegmentFinalizingForReview = true
            RecordingClock.reviewFinalizing.value = true
            stopDirectCamera2Recorder()
            return
        }
        finishRecordingSession(deleteLatest = true)
    }

    /**
     * A Delete parked behind a finalize is durable at once: if the process dies before the parked
     * Delete runs, recovery deletes the marked workspace and never publishes it.
     */
    private fun markRecordingSessionDiscarded() {
        val directory = recordingSessionDirectory ?: return
        if (!RecordingWorkspace.markDiscarded(context, directory)) Log.w(TAG, "Could not mark the deleted recording session $directory")
        // A take still finalizing may sit in the prepared workspace, outside the directory: mark it
        // too, so crash recovery never publishes a take the diver deleted.
        preparedRecorder.inFlightTake()?.let { (take, output) ->
            if (output.parentFile == directory) RecordingWorkspace.markDiscarded(context, take)
        }
    }

    private fun finishRecordingSession(deleteLatest: Boolean) {
        recordingSegmentStartGeneration++
        recordingLimitGeneration++
        val sessionDirectory = recordingSessionDirectory
        val segments = recordingSegmentFiles.toList()
        // A resumed recording can finalize spontaneously. Its old review covers only the
        // prefix of this append-only segment list.
        val preparedReview = recordingReviewFile?.takeIf { recordingReviewSegmentCount == segments.size }
        // The clock is process-wide. A detached controller finishing its last take must not reset
        // the clock of a session that a newer controller has started since.
        val ownsRecordingClock = recordingClockSession == RecordingClock.session
        if (ownsRecordingClock) RecordingClock.reviewPlaybackSpeed.value = 1f
        val needsCadenceExport = recordingNeedsCadenceExport
        val cadenceFps = recordingCadenceFps
        val cadencePlaybackFps = recordingCadencePlaybackFps
        val cadenceSourceBitrateBps = recordingCadenceSourceBitrateBps
        recordingNeedsCadenceExport = false
        recordingCadenceSourceBitrateBps = null
        val displayName = recordingSessionDisplayName
            ?: "DiveControl_${System.currentTimeMillis()}.mp4"
        val saveLocation = latestState.recordingSaveLocation
        val metadataSnapshot = recordingMetadataSnapshot
        recordingSessionActive = false
        refreshCinematicFramePeriod()
        sessionRequestedVideoBitrateBps = null
        if (cameraCooling.value) onCameraThermalChanged()
        pendingRecordingAction = null
        recordingSegmentFinalizingForReview = false
        recordingSessionDirectory = null
        recordingSessionDisplayName = null
        recordingSegmentFiles.clear()
        activeRecordingSegmentFile = null
        recordingReviewFile = null
        recordingMetadataSnapshot = null
        completedRecordingDurationMs = 0L
        currentRecordingSegmentDurationMs = 0L
        if (ownsRecordingClock) {
            RecordingClock.durationMs.value = 0L
            RecordingClock.playbackDurationMs.value = 0L
            RecordingClock.timeLapseSpeedFactor.value = 1
            RecordingClock.paused.value = false
            RecordingClock.reviewUri.value = null
            RecordingClock.reviewFinalizing.value = false
            // A newer controller's session keeps recovery waiting; see recordingClockSession.
            RecordingRecovery.recordingActive = false
        }
        releaseShutterWhiteBalance()

        if (deleteLatest) {
            sessionDirectory?.takeIf(RecordingWorkspace::isShared)?.let { directory ->
                // Marked first, so a process death before the workspace thread deletes it can never
                // let recovery publish it. Shared-storage deletes cost ~2 ms a file: never on main.
                RecordingWorkspace.markDiscarded(context, directory)
                RecordingWorkspace.io.execute {
                    if (directory.deleteRecursively()) RecordingWorkspace.clearSessionMarkers(context, directory)
                    DiveLog.i(TAG, "Deleted recording session: $directory")
                }
                return
            }
            sessionDirectory?.let { directory ->
                // Renamed first, so a process death mid-delete can never let recovery publish it.
                val doomed = File(directory.parentFile, "$DISCARDED_SESSION_PREFIX${directory.name}")
                    .takeIf { directory.renameTo(it) } ?: directory
                runCatching { doomed.deleteRecursively() }
                    .onSuccess { DiveLog.i(TAG, "Deleted private recording session: $directory") }
                    .onFailure { error -> Log.e(TAG, "Could not delete recording session", error) }
            }
            return
        }
        if (segments.isEmpty()) {
            // An echoed Stop on an idle controller (the phantom-REC guard) is not a failure.
            if (sessionDirectory != null) Log.w(TAG, "Stop requested but the recording session has no valid segments")
            sessionDirectory?.let { directory -> RecordingWorkspace.io.execute { directory.deleteRecursively() } }
            return
        }

        recordingFinalizeExecutor.execute {
            val review = preparedReview?.takeIf { it.isFile && it.length() > 0L }
            // 48/100 fps Slow Motion selects its frames now. If that fails the take is still
            // saved, at its recorded 60/120 fps clock.
            val export = if (!needsCadenceExport) null else
                exportFrameSelectedSession(sessionDirectory, review, segments, cadenceFps, cadencePlaybackFps,
                    cadenceSourceBitrateBps)
                    .onFailure { error ->
                        Log.e(TAG, "Slow-motion frame selection failed; saving the recorded clip", error)
                        ContextCompat.getMainExecutor(context).execute {
                            reportRuntimeFailure("Playback speed could not be changed. The clip is available at its recorded speed.")
                        }
                    }
                    .getOrNull()
            // One clip per session. If a multi-segment join fails (a kept take without an MP4
            // index), publishSession saves every take on its own instead of keeping them private.
            val result = (export ?: review)?.let { file ->
                RecordingSessionMuxer.publishPreparedFile(context, file, displayName, saveLocation)
                    .map { uri -> listOf(displayName to uri) }
            } ?: RecordingSessionMuxer.publishSession(context, segments, displayName, saveLocation)
            result
                .onSuccess { clips ->
                    sessionDirectory?.let { directory ->
                        if (directory.deleteRecursively()) RecordingWorkspace.clearSessionMarkers(context, directory)
                    }
                    for ((name, uri) in clips) {
                        DiveLog.i(TAG, "Recording session published to ${saveLocation.relativePath}: $uri")
                        metadataSnapshot?.let {
                            writeMetadataSidecar(name, saveLocation, it)
                        }
                    }
                }
                .onFailure { error ->
                    Log.e(
                        TAG,
                        "Could not publish recording; private recovery files retained at $sessionDirectory",
                        error,
                    )
                }
        }
    }

    /**
     * Save-time frame selection for 48/100 fps Slow Motion (legacy contract): keep the selected
     * share of real frames from the 60/120 fps source, encode them once at the playback rate,
     * then give them an exact playback clock without another encode. Video only, as in legacy.
     * An explicit Video bitrate keeps its source's budget per frame through that encode.
     * Runs on [recordingFinalizeExecutor]; Media3 runs on main. Save owns the converter, so
     * changing mode or leaving the camera does not cancel a saved clip.
     */
    private fun exportFrameSelectedSession(
        directory: File?,
        review: File?,
        segments: List<File>,
        cadenceFps: Int,
        playbackFps: Double,
        sourceBitrateBps: Int?,
    ): Result<File> = runCatching {
        val workspace = checkNotNull(directory) { "Recording workspace is missing" }
        val input = review ?: File(checkNotNull(RecordingSessionMuxer.buildReview(
            segments, File(workspace, "review.mp4"),
        ).getOrThrow().path))
        val completion = java.util.concurrent.CompletableFuture<Result<File>>()
        ContextCompat.getMainExecutor(context).execute {
            runCatching {
                HighSpeedVideoTranscoder(context).transcode(
                    inputFile = input,
                    outputFile = File(workspace, "export-${cadenceFps}fps.mp4"),
                    effectiveCaptureFps = cadenceFps,
                    sourceCaptureFps = SlowMotionRecordingPolicy.sourceFrameRate(cadenceFps),
                    playbackFps = playbackFps,
                    sourceVideoBitrateBps = sourceBitrateBps,
                    onCompleted = { completion.complete(it) },
                )
            }.onFailure { completion.complete(Result.failure(it)) }
        }
        val encoded = completion.get().getOrThrow()
        // A 60 -> 48 selection keeps alternating source intervals; an index-only edit (or, for a
        // layout it does not know, a remux) evens them out. If that fails, the converter's own clock
        // already plays the right frames at the right rate.
        SlowMotionMp4Clock.readVideoTiming(encoded).mapCatching { timing ->
            val clock = frameClockFor(playbackFps)
            val ranks = presentationRanks(timing.presentationTicks)
            Mp4IndexEditor.retime(encoded, Mp4IndexEditor.Clock.Exact(clock, ranks)).recoverCatching { error ->
                DiveLog.i(TAG, "Frame-selected export timing requires a full remux: ${error.message}")
                RecordingSessionMuxer.retimeToFrameClock(encoded, File(workspace, "export-${cadenceFps}fps-retimed.mp4"),
                    clock, ranks).getOrThrow()
            }.getOrThrow()
        }.getOrElse { error ->
            Log.w(TAG, "Frame-selected export keeps the converter's frame clock", error)
            encoded
        }
    }

    /**
     * Live wheel zoom. CameraX owns the ratio; skipped while the native manual-focus session
     * has the pipe, because a CameraControl call there would tear that session down.
     */
    private fun applyLiveZoom(ratio: Double) {
        zoomRampGeneration++
        slowMotionZoom.set(selectedLensValue(latestState), ratio.toFloat())
        if (preparedRecorder.ownsCamera) {
            preparedRecorder.config?.cameraId?.let { preparedRecorder.update(preparedControls(it)) }
            return
        }
        if (nativeFocusActive) {
            applySessionState(latestState)
            return
        }
        try {
            lastAppliedZoomRatio = ratio.toFloat()
            camera?.cameraControl?.setZoomRatio(ratio.toFloat())
        } catch (e: Exception) {
            Log.w(TAG, "setZoomRatio failed: ${e.message}")
        }
    }

    /**
     * The capability probe: what THIS phone's back camera actually offers, read once from
     * Camera2 and reported into the core so the catalog can clip its option ladders to
     * reality instead of trusting a hand-written table.
     */
    private fun reportCameraCapabilities() {
        try {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val selectedCameraInfo = selectedCameraInfoForCapabilities()
            val cameraId = selectedCameraInfo
                ?.let { Camera2CameraInfo.from(it).cameraId }
                ?: selectedCameraIdForBinding(latestState, desiredLensFacing(latestState))
                ?: backCameraProfile?.logicalCameraId
                ?: manager.cameraIdList.firstOrNull { id ->
                    manager.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                } ?: return
            val chars = manager.getCameraCharacteristics(cameraId)
            val lensChars = selectedLensProfile(latestState)?.physicalCameraId
                ?.let { runCatching { manager.getCameraCharacteristics(it) }.getOrNull() } ?: chars
            val isoRange = lensChars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val exposureRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            val evStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
                ?.let { it.numerator.toDouble() / it.denominator.toDouble() }
                ?: 0.1
            // The native Pro camera sizes its rulers from Samsung's VENDOR characteristics, not
            // the public ones, and both diverge on this hardware: aeCompensationRange is [-40,40]
            // (+/-4.0 EV) against the public [-20,20], and the vendor exposureTimeRange floor is
            // 1/12000 against the public ~1/20000 — the stock dial's actual fast stop. Reading
            // them here is what lets the catalog clip its native tables to the native window.
            // Both are CameraCharacteristics values resolved through the global vendor tag
            // descriptor; on hardware where they do not resolve, the public window stands and
            // the dials honestly show the narrower range.
            val vendorEvRange = vendorCharacteristic(chars, "samsung.android.control.aeCompensationRange", IntArray::class.java)
                ?.takeIf { it.size >= 2 }
            val vendorExposureRange = vendorCharacteristic(chars, "samsung.android.sensor.info.exposureTimeRange", LongArray::class.java)
                ?.takeIf { it.size >= 2 }
            val evIndexLower = vendorEvRange?.get(0) ?: evRange?.lower
            val evIndexUpper = vendorEvRange?.get(1) ?: evRange?.upper
            evCompensationIndexRange = if (evIndexLower != null && evIndexUpper != null) {
                android.util.Range(evIndexLower, evIndexUpper)
            } else {
                null
            }
            // Fast floor: the native dial is trimmed by the vendor floor (1/12000 here), never by
            // the public one. Fall back to the same constant the native table implies, but never
            // below what this sensor can actually do.
            val shutterFloorNs = (vendorExposureRange?.get(0) ?: CameraCatalog.SHUTTER_NATIVE_MIN_NS)
                .coerceAtLeast(exposureRange?.lower ?: CameraCatalog.SHUTTER_NATIVE_MIN_NS)
            val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            val zoomMax: Double? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper?.toDouble()
            } else {
                chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)?.toDouble()
            }
            val videoCapabilities = selectedCameraInfo?.let(::probeRecorderVideoCapabilities)
            val profile = phoneResolutionProfile
            val ratesBySize = videoCapabilities?.frameRatesByResolution.orEmpty().filterKeys { it in profile.videoLabels }
            val videoFrameRates = ratesBySize.values.flatten().distinct().sorted()
            val streams = lensChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(MediaRecorder::class.java).orEmpty()
            val timeLapseSizes = listOf("FHD", "UHD 4K").filter { label ->
                val size = highSpeedResolutionSize(label)!!
                label in profile.videoLabels && size in streams && encoderSupportsVideoRate(size, 30)
            }
            val stabilizationModes = chars.get(
                CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES,
            )?.toSet().orEmpty()
            val ultraHdrSupported = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?.getOutputSizes(android.graphics.ImageFormat.JPEG_R)
                    ?.isNotEmpty() == true
            } else {
                false
            }
            val cameraXOutputFormats = selectedCameraInfo
                ?.let { ImageCapture.getImageCaptureCapabilities(it).supportedOutputFormats }
                .orEmpty()
            val caps = CameraCapabilities(
                pendingUhdRates = videoCapabilities?.pendingUhdRates.orEmpty(),
                verifiedDirectUhdRates = verifiedUhdByLens[selectedLensValue(latestState) to uhdRecordingOptions(latestState)].orEmpty().keys,
                videoCaptureLens = selectedLensValue(latestState),
                galaxyS24VideoModes = Build.MANUFACTURER.equals("samsung", ignoreCase = true) &&
                    Build.MODEL.startsWith("SM-S921", ignoreCase = true),
                // Samsung Pro Video records FHD/UHD 60 Log on the S25; other phones keep 30 fps.
                nativeLogFrameRates = if (Build.MANUFACTURER.equals("samsung", ignoreCase = true) &&
                    Build.MODEL.startsWith("SM-S931", ignoreCase = true)) setOf(30, 60) else setOf(30),
                highSpeedManualControls = SamsungSlowMotionPolicy.manualControls(Build.MANUFACTURER, Build.MODEL, HIGH_SPEED_FPS_MIN),
                isoMin = isoRange?.lower,
                isoMax = isoRange?.upper,
                exposureMinNs = if (exposureRange != null) shutterFloorNs else null,
                // The public ceiling stands: the vendor 30 s tail is the stock app's private
                // still-capture pipeline, not a live-preview range this session can hold.
                exposureMaxNs = exposureRange?.upper,
                evMin = evIndexLower?.let { it * evStep },
                evMax = evIndexUpper?.let { it * evStep },
                manualFocusSupported = if (latestState.activeMode == com.mobiledivecontrol.core.CameraModeId.SlowMotion)
                    selectedFocusCapability(latestState)?.supportsManualFocus ?: (minFocus > 0f)
                    else minFocus > 0f,
                zoomMaxRatio = zoomMax,
                torchSupported = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
                superSteadySupported = SamsungSuperSteady.supported(chars),
                availableVideoFrameRates = videoFrameRates,
                enforceResolutionList = true,
                timeLapseResolutions = timeLapseSizes,
                videoBitrateRangeBps = videoBitrateCatalogRange,
                availableVideoResolutions = ratesBySize.keys.toList(),
                availablePhotoResolutions = photoSizesForSelectedLens(output = stillCaptureOutput(currentValue(latestState, ".save_format"))).keys.toList(),
                encodedPhotoFormats = if (Build.VERSION.SDK_INT >= 29) buildList {
                    add("PNG")
                    if (hasHevcEncoder) add("HEIF")
                } else emptyList(),
                videoFrameRatesByResolution = ratesBySize,
                videoStabilizationSupported =
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in stabilizationModes,
                ultraHdrJpegSupported = ultraHdrSupported,
                rawCaptureSupported = ImageCapture.OUTPUT_FORMAT_RAW in cameraXOutputFormats ||
                    ImageCapture.OUTPUT_FORMAT_RAW_JPEG in cameraXOutputFormats,
                rawJpegCaptureSupported = ImageCapture.OUTPUT_FORMAT_RAW_JPEG in cameraXOutputFormats,
            )
            sensorColorCalibration = runCatching { readSensorColorCalibration(chars) }.getOrNull()
            DiveLog.i(
                TAG,
                "Camera capabilities probed: $caps (vendorEv=${vendorEvRange?.contentToString()} " +
                    "vendorExp=${vendorExposureRange?.contentToString()} evStep=$evStep " +
                    "sensorColorCal=${sensorColorCalibration?.let { "${it.cct1.toInt()}K/${it.cct2.toInt()}K" }})",
            )
            onCapabilities?.invoke(caps)
        } catch (e: Exception) {
            Log.w(TAG, "Capability probe failed: ${e.message}")
        }
    }

    private data class RecorderVideoCapabilities(
        val resolutions: List<String>,
        val frameRatesByResolution: Map<String, List<Int>>,
        val pendingUhdRates: List<Int>,
    )

    private var returningFromUhdTest = false
    private val uhdCandidatesByLens = mutableMapOf<String, List<UhdCaptureProfile>>()
    private data class UhdRecordingOptions(val codec: TimeLapseVideoCodec?, val audio: Boolean, val slowMotion: Boolean) {
        fun accepts(profile: UhdCaptureProfile) = (slowMotion || !profile.samsungSlowMotion) &&
            (codec == null || profile.codec == codec)
    }
    private val verifiedUhdByLens = java.util.concurrent.ConcurrentHashMap<Pair<String, UhdRecordingOptions>, Map<Int, UhdCaptureProfile>>()
    // The analysis thread asks for the active pipeline on every metered frame. Only a rate
    // published by discovery can select an extra UHD route. A previously removed rate simply
    // takes the full lookup, which still checks the current lens, codec and audio permission.
    private val discoveredUhdRates = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    private var lastUhdOptions: UhdRecordingOptions? = null

    private fun uhdRecordingOptions(state: CameraState): UhdRecordingOptions {
        val codec = if (state.activeMode != CameraModeId.Video) null else
            if (currentValue(state, ".video_format") == "HEVC") TimeLapseVideoCodec.HEVC else TimeLapseVideoCodec.H264
        val audio = currentValue(state, ".audio_recording") != "Off" &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        return UhdRecordingOptions(codec, audio, state.activeMode == CameraModeId.SlowMotion)
    }

    private fun selectedUhdRoutes() = uhdCandidatesByLens[selectedLensValue(latestState)].orEmpty()

    private fun verifiedUhdProfile(state: CameraState, fps: Int?): UhdCaptureProfile? {
        if (fps == null || fps < 60 || fps !in discoveredUhdRates ||
            state.activeMode !in setOf(CameraModeId.Video, CameraModeId.ProVideo, CameraModeId.SlowMotion) ||
            desiredResolutionValue(state) != "UHD 4K") return null
        // Native LOG owns its session at every rate it records (UHD 60 on qualifying phones).
        if (state.activeMode != CameraModeId.SlowMotion && currentValue(state, ".log") == "On") return null
        return verifiedUhdByLens[selectedLensValue(state) to uhdRecordingOptions(state)]?.get(fps)
    }

    /**
     * The menu is derived from the same Recorder and session types used to capture. Querying
     * Camera2 sizes alone would advertise streams the encoder cannot consume, while querying
     * CamcorderProfile alone cannot prove a high-speed camera session for that quality.
     */
    private val recorderProfiles = mutableMapOf<Pair<Triple<String, String?, String?>, UhdRecordingOptions>, RecorderVideoCapabilities>()

    private fun probeRecorderVideoCapabilities(cameraInfo: androidx.camera.core.CameraInfo): RecorderVideoCapabilities {
        val info = Camera2CameraInfo.from(cameraInfo)
        val key = Triple(info.cameraId, selectedLensProfile(latestState)?.physicalCameraId, selectedLensValue(latestState))
        val eightK = probeCamera2EightKRates(cameraInfo)
        val options = uhdRecordingOptions(latestState)
        val profileKey = key to options
        recorderProfiles[profileKey]?.let { return it }
        val normalCapabilities = Recorder.getVideoCapabilities(cameraInfo)
        val normalQualities = normalCapabilities.getSupportedQualities(DynamicRange.SDR)
        val highSpeedCapabilities = Recorder.getHighSpeedVideoCapabilities(cameraInfo)
        val highSpeedQualities = highSpeedCapabilities
            ?.getSupportedQualities(DynamicRange.SDR)
            .orEmpty()
        val cameraNumericId = Camera2CameraInfo.from(cameraInfo).cameraId.toIntOrNull()
        val camcorderHighSpeedProfiles = cameraNumericId?.let { id ->
            listOf(
                "720p" to CamcorderProfile.QUALITY_HIGH_SPEED_720P,
                "1080p" to CamcorderProfile.QUALITY_HIGH_SPEED_1080P,
                "2160p" to CamcorderProfile.QUALITY_HIGH_SPEED_2160P,
            ).filter { (_, quality) -> CamcorderProfile.hasProfile(id, quality) }
                .associate { (label, quality) ->
                    val profile = CamcorderProfile.get(id, quality)
                    label to "${profile.videoFrameWidth}x${profile.videoFrameHeight}@${profile.videoFrameRate}"
                }
        }.orEmpty()
        DiveLog.i(
            TAG,
            "High-speed capability inputs cameraId=${Camera2CameraInfo.from(cameraInfo).cameraId}: " +
                "cameraXQualities=$highSpeedQualities camcorderProfiles=$camcorderHighSpeedProfiles",
        )
        val supportedQualities = recorderQualityLabels.filter { (quality, _) -> quality in normalQualities }
        val camera2HighSpeedRates = probeCamera2HighSpeedRates(cameraInfo)
        val camera2EightKRates = eightK
        val ratesByResolution = linkedMapOf<String, List<Int>>()
        val regularRanges = info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        val fixedRates = regularRanges.filter { it.lower == it.upper }.map { it.upper }.toSet()
        val vendorRegular = vendorCharacteristic(characteristicsFor(key.second ?: key.first),
            "samsung.android.scaler.availableVideoConfigurations", IntArray::class.java)?.asList()?.chunked(6).orEmpty()
            .filter { row -> row.size == 6 && row[2] == row[3] && row[3] in fixedRates && row[3] in 1 until HIGH_SPEED_FPS_MIN }
            .groupBy({ Size(it[0], it[1]) }, { it[3] })

        // Query a real preview + recording combination once per cached lens profile.
        // Some providers support explicit recorder qualities but cannot resolve a feature
        // group. Keep their established quality-specific probe and direct Camera2 rates.
        val probePreview = Preview.Builder().build()
        val probeVideo = VideoCapture.withOutput(Recorder.Builder().build())
        // Samsung exposes QHD under Super Steady on its ultrawide. Some firmware lists
        // the camera and encoder size but omits the corresponding CamcorderProfile.
        if (key.third == "0.6x" && SamsungSuperSteady.supported(characteristicsFor(key.first))) {
            val source = qhdProfileSource(cameraInfo)
            val qhdRates = runCatching {
                val capabilities = Recorder.getVideoCapabilities(cameraInfo, source)
                if (Quality.QHD !in capabilities.getSupportedQualities(DynamicRange.SDR)) return@runCatching emptyList<Int>()
                val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.QHD))
                    .setVideoCapabilitiesSource(source).build()
                val session = SessionConfig(probePreview, VideoCapture.withOutput(recorder))
                if (!cameraInfo.isSessionConfigSupported(session)) return@runCatching emptyList<Int>()
                val size = Size(2560, 1440)
                cameraInfo.getSupportedFrameRateRanges(session).map { it.upper }.distinct().sorted()
                    .filter { (it == 30 || it == 60) && it in fixedRates && encoderSupportsVideoRate(size, it) }
            }.getOrDefault(emptyList())
            if (qhdRates.isNotEmpty()) ratesByResolution["QHD"] = qhdRates
        }
        supportedQualities.forEach { (quality, label, feature) ->
            val groupedRanges = try {
                val grouped = SessionConfig.Builder(probePreview, probeVideo).setRequiredFeatureGroup(feature).build()
                if (cameraInfo.isSessionConfigSupported(grouped)) cameraInfo.getSupportedFrameRateRanges(grouped)
                else emptySet()
            } catch (error: RuntimeException) {
                DiveLog.d(TAG, "Feature group unavailable for $label on camera ${info.cameraId}", error)
                emptySet()
            }
            val normalRanges = groupedRanges.ifEmpty {
                val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(quality)).build()
                cameraInfo.getSupportedFrameRateRanges(SessionConfig(VideoCapture.withOutput(recorder)))
            }
            val size = highSpeedResolutionSize(label)
            val normalRates = normalRanges
                .map { it.upper }
                .filter { it in 1 until HIGH_SPEED_FPS_MIN && it in fixedRates && (size == null || encoderSupportsVideoRate(size, it)) }

            val vendorRates = size?.let { vendorRegular[it]?.filter { fps -> encoderSupportsVideoRate(it, fps) } }.orEmpty()
            ratesByResolution[label] = (
                normalRates + vendorRates + camera2HighSpeedRates[label].orEmpty()
                ).distinct().sorted()
        }
        camera2HighSpeedRates.forEach { (label, rates) ->
            if (rates.isNotEmpty() && label !in ratesByResolution) {
                ratesByResolution[label] = rates
            }
        }
        if (camera2EightKRates.isNotEmpty()) {
            ratesByResolution["8K"] = camera2EightKRates
        }
        if (key.third !in setOf("Auto", "1x") && key.second != null) ratesByResolution.remove("8K")
        val physicalMap = selectedLensProfile(latestState)?.physicalCameraId
            ?.let { characteristicsFor(it).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) }
        if (physicalMap != null && key.third !in setOf("1x", "Auto")) {
            val physicalId = selectedLensProfile(latestState)?.physicalCameraId
            val mainPhysicalId = backLensAssignments["1x"]?.physicalCameraId
            val publicIds = context.getSystemService(CameraManager::class.java).cameraIdList.toSet()
            // Constrained sessions reject pinned physical outputs on this device. The main
            // logical camera and independently openable sensors retain their high-speed path;
            // a hidden telephoto must keep its regular pinned session instead of becoming a crop.
            // SM-S921's ultrawide advertises 120/240 but its capture results and frames are
            // 60 fps at both settings. Do not label that stream as high-speed footage.
            val canRouteHighSpeed = physicalId == mainPhysicalId ||
                (!Build.MODEL.uppercase().startsWith("SM-S921") && physicalId in publicIds)
            val sizes = physicalMap.getOutputSizes(MediaRecorder::class.java).orEmpty().toSet()
            ratesByResolution.entries.removeAll { (label, rates) ->
                val size = highSpeedResolutionSize(label)
                // The physical sensor's default stream map and its video recording table can
                // describe different readout modes. Respect the selected sensor's exact UHD row.
                val recordingRates = if (size == UhdCaptureProfile.size || label == "QHD" || physicalId == mainPhysicalId)
                    vendorRegular[size].orEmpty() else emptyList()
                if (size == null) label == "8K" && selectedLensValue(latestState) !in setOf("Auto", "1x")
                else if (size !in sizes && (size != UhdCaptureProfile.size || recordingRates.isEmpty())) true
                else {
                    val minDuration = if (size in sizes) physicalMap.getOutputMinFrameDuration(MediaRecorder::class.java, size) else 0L
                    val highRates = runCatching { physicalMap.getHighSpeedVideoFpsRangesFor(size).map { it.upper } }
                        .getOrDefault(emptyList())
                    val valid = rates.filter { fps ->
                        if (fps >= HIGH_SPEED_FPS_MIN) canRouteHighSpeed && fps in highRates
                        else fps in recordingRates ||
                            (size in sizes && (minDuration <= 0 || fps <= 1_000_000_000.0 / minDuration + 0.5))
                    }
                    ratesByResolution[label] = valid
                    valid.isEmpty()
                }
            }
        }
        val lens = selectedLensValue(latestState)
        val candidates = uhdCandidatesByLens.getOrPut(lens) {
            val manager = context.getSystemService(CameraManager::class.java)
            val logical = if (lens == "front") key.first else backCameraProfile?.logicalCameraId ?: key.first
            val separateLens = lens !in setOf("1x", "Auto", "front")
            val independent = key.second?.takeIf { separateLens && it in manager.cameraIdList }
            val pinned = key.second?.takeIf { separateLens && independent == null && it != logical }
            val standard = runCatching { UhdCaptureProfile.discover(context, independent ?: logical, pinned, lens,
                if (independent != null || lens == "front") 1f else requestedZoomRatio(lens).toFloat(), key.second) }
                .onFailure { Log.w(TAG, "UHD discovery unavailable for $lens", it) }.getOrDefault(emptyList())
            val samsung = runCatching { SamsungUhdSlowMotion.discover(context, logical, key.second, lens) }
                .onFailure { Log.w(TAG, "Samsung UHD Slow Motion discovery unavailable for $lens", it) }.getOrNull()
            standard + listOfNotNull(samsung)
        }
        val existingUhd = ratesByResolution["UHD 4K"].orEmpty().filter { it != 100 && it != 120 }
        val relevant = candidates.filter { it.fps !in existingUhd && options.accepts(it) }
        val qualified = relevant.filter { it.verified(context, options.audio) }.toSet()
        val selectable = relevant.filter { it.selectableOn(Build.FINGERPRINT, it in qualified) }
            .groupBy { it.fps }.mapValues { (_, routes) -> routes.firstOrNull { it in qualified } ?: routes.first() }
        discoveredUhdRates.addAll(selectable.keys)
        verifiedUhdByLens[lens to options] = selectable
        val pending = relevant.map { it.fps }.distinct() - qualified.map { it.fps }.toSet()
        ratesByResolution["UHD 4K"] = (existingUhd + selectable.keys).distinct().sorted()
        ratesByResolution.entries.removeAll { it.value.isEmpty() }
        val resolutions = ratesByResolution.keys.toList()
        DiveLog.i(
            TAG,
            "Recorder capabilities cameraId=${Camera2CameraInfo.from(cameraInfo).cameraId}: " +
                "resolutions=$resolutions lens=${key.third} physical=${key.second} fpsByResolution=$ratesByResolution",
        )
        return RecorderVideoCapabilities(resolutions, ratesByResolution, pending).also { recorderProfiles[profileKey] = it }
    }

    /**
     * The S24's public StreamConfigurationMap stops at UHD, while Samsung's native recording
     * table advertises 7680x4320 at 24/30. Check both sources, then intersect them with a public
     * HEVC encoder that accepts the same size/rate. This is the capability-gated equivalent of
     * checking getOutputSizes(MediaRecorder.class), extended for Samsung's real metadata layout.
     */
    private fun probeCamera2EightKRates(
        cameraInfo: androidx.camera.core.CameraInfo,
    ): List<Int> {
        val publicCameraId = Camera2CameraInfo.from(cameraInfo).cameraId
        val mainPhysicalId = if (cameraInfo.lensFacing == CameraSelector.LENS_FACING_BACK)
            backLensAssignments["1x"]?.physicalCameraId else null
        val probeKey = publicCameraId to mainPhysicalId
        if (cachedEightKProbeKey == probeKey) {
            eightKCameraId = cachedEightKRecorderCameraId
            return cachedEightKRates.orEmpty()
        }
        fun cache(rates: List<Int>, recorderCameraId: String?): List<Int> {
            cachedEightKProbeKey = probeKey
            cachedEightKRecorderCameraId = recorderCameraId
            cachedEightKRates = rates
            eightKCameraId = recorderCameraId
            return rates
        }
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val candidateIds = buildList {
            add(publicCameraId)
            // Samsung Camera's S24 Pro Video/8K logical device. It is omitted from
            // CameraManager.cameraIdList for ordinary clients, but some firmware revisions still
            // allow explicit characteristics/open access by ID; probe instead of assuming.
            if (!phoneResolutionProfile.requiresPublic8K && Build.MANUFACTURER.equals("samsung", ignoreCase = true) &&
                cameraInfo.lensFacing == CameraSelector.LENS_FACING_BACK) add("56")
        }.distinct()
        candidateIds.forEach { cameraId ->
            val chars = runCatching { manager.getCameraCharacteristics(cameraId) }
                .onFailure { error ->
                    DiveLog.d(
                        TAG,
                        "8K cameraId=$cameraId characteristics inaccessible: ${error.message}",
                    )
                }
                .getOrNull() ?: return@forEach
            val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val publicEightK = streamMap
                ?.getOutputSizes(MediaRecorder::class.java)
                .orEmpty()
                .any { it.width == EIGHT_K_SIZE.width && it.height == EIGHT_K_SIZE.height }
            // On the S25 the vendor table accepts the session but the recorder receives zero frames.
            // Allow updated firmware to qualify automatically once it publishes the recorder stream.
            if (!publicEightK && phoneResolutionProfile.requiresPublic8K) return@forEach
            val vendorConfigurations = vendorCharacteristic(
                chars,
                "samsung.android.scaler.availableVideoConfigurations",
                IntArray::class.java,
            )
            val physical = mainPhysicalId?.takeIf { cameraId == publicCameraId }?.let { runCatching { manager.getCameraCharacteristics(it) }.getOrNull() }
            val fixedRates = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
                .filter { it.lower == it.upper }.mapTo(mutableSetOf()) { it.upper }
            val physicalRates = physical?.let { samsungVendorEightKFrameRates(vendorCharacteristic(it,
                "samsung.android.scaler.availableVideoConfigurations", IntArray::class.java), fixedRates) }.orEmpty()
            val vendorRates = samsungVendorEightKFrameRates(vendorConfigurations, fixedRates) + physicalRates
            val publicRates = if (publicEightK) {
                val minDuration = streamMap?.getOutputMinFrameDuration(MediaRecorder::class.java, EIGHT_K_SIZE) ?: 0L
                fixedRates.filter { fps -> minDuration > 0 && fps <= 1e9 / minDuration + 0.5 }
            } else {
                emptyList()
            }
            val advertisedRates = (vendorRates + publicRates).distinct().sorted()
            val supportedRates = advertisedRates.filter { fps -> encoderSupportsEightK(fps) }
            DiveLog.i(
                TAG,
                "8K capability cameraId=$cameraId listed=${cameraId in manager.cameraIdList} " +
                    "publicMediaRecorder=$publicEightK vendorRates=$vendorRates " +
                    "encoderIntersection=$supportedRates",
            )
            if (supportedRates.isNotEmpty()) {
                return cache(supportedRates, cameraId)
            }
        }
        return cache(emptyList(), null)
    }

    private fun encoderSupportsEightK(fps: Int): Boolean =
        encoderSupports(EIGHT_K_SIZE, fps, MediaFormat.MIMETYPE_VIDEO_HEVC)

    /**
     * Some Samsung devices publish the standard Camera2 constrained-high-speed map but omit the
     * high-speed CamcorderProfile that CameraX requires. In that case CameraX correctly returns
     * no high-speed capability even though a hardware encoder and camera stream form a valid
     * pair. Keep only the intersection; the direct Camera2 fallback records exactly these pairs.
     */
    private fun probeCamera2HighSpeedRates(
        cameraInfo: androidx.camera.core.CameraInfo,
    ): Map<String, List<Int>> {
        val streamMap = Camera2CameraInfo.from(cameraInfo).getCameraCharacteristic(
            CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP,
        ) ?: return emptyMap()
        val ratesByLabel = linkedMapOf<String, MutableSet<Int>>()
        streamMap.highSpeedVideoSizes.orEmpty().forEach { size ->
            val label = highSpeedResolutionLabel(size) ?: return@forEach
            val rates = runCatching { streamMap.getHighSpeedVideoFpsRangesFor(size) }
                .getOrDefault(emptyArray())
            DiveLog.i(
                TAG,
                "Camera2 constrained ranges ${size.width}x${size.height}: " +
                    rates.contentToString(),
            )
            rates.filter { it.lower == it.upper }.map { it.upper }
                .filter { fps ->
                    fps >= HIGH_SPEED_FPS_MIN && encoderSupportsVideoRate(size, fps)
                }
                .forEach { fps -> ratesByLabel.getOrPut(label) { linkedSetOf() } += fps }
        }
        return ratesByLabel.mapValues { (_, rates) -> rates.sorted() }.also { result ->
            DiveLog.i(TAG, "Camera2 + encoder high-speed intersection: $result")
        }
    }

    private val encoderRateCache = mutableMapOf<Triple<Size, Int, String>, Boolean>()
    private val videoEncoders by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }
    }

    private val hasHevcEncoder by lazy {
        videoEncoders.any { MediaFormat.MIMETYPE_VIDEO_HEVC in it.supportedTypes }
    }

    private fun encoderSupports(size: Size, fps: Int, mime: String): Boolean =
        encoderRateCache.getOrPut(Triple(size, fps, mime)) {
            videoEncoders.any { codec ->
                mime in codec.supportedTypes && runCatching {
                    codec.getCapabilitiesForType(mime).videoCapabilities
                        .areSizeAndRateSupported(size.width, size.height, fps.toDouble())
                }.getOrDefault(false)
            }
        }

    private fun encoderSupportsVideoRate(size: Size, fps: Int): Boolean =
        encoderSupports(size, fps, MediaFormat.MIMETYPE_VIDEO_AVC) ||
            encoderSupports(size, fps, MediaFormat.MIMETYPE_VIDEO_HEVC)

    // ── Video bitrate ───────────────────────────────────────────────────────────────────
    // Auto (null) leaves every route on its own rate, exactly as the legacy app recorded. An
    // explicit choice is a real-time target in whole Mbit/s, clamped into the window of the
    // encoder for the actual codec, size and rate, then narrowed to the Int the encoders take.

    /** Bit-rate windows by (size, fps, MIME); IntRange.EMPTY records an unknown window. Main thread only. */
    private val encoderBitrateRanges = HashMap<Triple<Size?, Int, String>, IntRange>()

    /** Window of the encoder Android picks for [mime]: the first that accepts [size] at [fps], else the first. */
    private fun encoderBitrateRange(size: Size?, fps: Int, mime: String): IntRange? =
        encoderBitrateRanges.getOrPut(Triple(size, fps, mime)) {
            val candidates = videoEncoders.filter { mime in it.supportedTypes }.mapNotNull { codec ->
                runCatching { codec.getCapabilitiesForType(mime).videoCapabilities }.getOrNull()
            }
            val chosen = candidates.firstOrNull { capabilities ->
                size == null || runCatching {
                    capabilities.areSizeAndRateSupported(size.width, size.height, fps.toDouble())
                }.getOrDefault(false)
            } ?: candidates.firstOrNull()
            chosen?.bitrateRange?.let { IntRange(it.lower, it.upper) } ?: IntRange.EMPTY
        }.takeUnless { it.isEmpty() }

    /** The window both the AVC and HEVC encoders accept; the Options ladder hides rungs outside it. */
    private val videoBitrateCatalogRange: IntRange? by lazy {
        val fhd = Size(1920, 1080)
        val windows = listOfNotNull(
            encoderBitrateRange(fhd, 30, MediaFormat.MIMETYPE_VIDEO_AVC),
            encoderBitrateRange(fhd, 30, MediaFormat.MIMETYPE_VIDEO_HEVC),
        )
        if (windows.isEmpty()) null
        else (windows.maxOf { it.first }..windows.minOf { it.last }).takeUnless { it.isEmpty() }
    }

    /** Encoder target the CameraX Recorder was last built with; null while it keeps its own default. */
    private var boundRecorderVideoBitrateBps: Int? = null
    private var lastVideoBitrateNotice: String? = null

    /** The chosen Video bitrate in bit/s; null for Auto. Pinned for the length of a recording session. */
    private fun requestedVideoBitrateBps(state: CameraState): Long? =
        if (recordingSessionActive) sessionRequestedVideoBitrateBps
        else CameraCatalog.videoBitrateMbps(currentValue(state, ".video_bitrate"))?.let { it.toLong() * 1_000_000L }

    private fun clampedVideoBitrateBps(requestedBps: Long, mime: String, size: Size?, fps: Int): Int {
        val window = encoderBitrateRange(size, fps, mime)
        return VideoDynamicRangePolicy.clampToEncoderBps(requestedBps, window?.first, window?.last)
    }

    private fun videoMime(codec: TimeLapseVideoCodec): String =
        if (codec == TimeLapseVideoCodec.HEVC) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC

    private data class CameraXRecorderFormat(val mime: String, val size: Size?, val fps: Int)

    /** Codec, nominal frame and encode rate of the CameraX Recorder; shared by the bind and the graph key. */
    private fun isUhdHighRate(size: Size?, fps: Int): Boolean =
        fps >= 50 && size != null && size.width.toLong() * size.height >= 3840L * 2160L

    private fun cameraXRecorderFormat(state: CameraState, resolution: String?): CameraXRecorderFormat {
        // Only Video/ProVideo set a target frame rate on VideoCapture; every other recorder runs at 30.
        val fps = CameraCatalog.captureFrameRateFps(currentValue(state, ".frame_rate"))
            ?.takeIf { state.activeMode == CameraModeId.Video || state.activeMode == CameraModeId.ProVideo }
            ?: 30
        val size = VideoDynamicRangePolicy.nominalVideoSize(resolution)?.let { (width, height) -> Size(width, height) }
        // HDR lets CameraX pick the 10-bit codec (HEVC); LOG is recorded natively. SDR follows the
        // mode's Video format, as in the legacy app (Pro Video has none and records AVC), and
        // falls back to AVC where HEVC cannot encode this size/rate.
        val hevc = when (resolvedSessionHdrLogMode(state)) {
            "HDR", "LOG" -> true
            // Owner decision (3 Dec 2026): Pro Video records UHD 50/60 fps in HEVC, as Samsung Camera does.
            else -> (currentValue(state, ".video_format")?.startsWith("HEVC") == true ||
                (state.activeMode == CameraModeId.ProVideo && isUhdHighRate(size, fps))) &&
                (if (size != null) encoderSupports(size, fps, MediaFormat.MIMETYPE_VIDEO_HEVC) else hasHevcEncoder)
        }
        return CameraXRecorderFormat(
            if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC, size, fps,
        )
    }

    /**
     * Explicit target for the CameraX Recorder; null for Auto and whenever [state] binds no
     * VideoCapture (stills, Hyperlapse, direct Camera2 recorders). Side-effect free: the graph key
     * reads it on every applyState.
     */
    private fun cameraXVideoBitrateBps(state: CameraState, format: CameraXRecorderFormat? = null): Int? {
        val requested = requestedVideoBitrateBps(state) ?: return null
        if (state.activeMode.captureType == CameraCaptureType.Photo ||
            state.activeMode == CameraModeId.Hyperlapse || isDirectCamera2Selection(state)
        ) return null
        val recorder = format ?: cameraXRecorderFormat(state, desiredResolutionValue(state))
        return clampedVideoBitrateBps(requested, recorder.mime, recorder.size, recorder.fps)
    }

    /**
     * Explicit target for a prepared recorder. Null keeps the route's own rate: Auto, native LOG,
     * and the S24's vendor-fixed UHD routes (3x UHD60 and Samsung UHD slow motion).
     */
    private fun preparedVideoBitrateBps(state: CameraState, selection: PreparedCamera2Recorder.Config): Int? {
        val requested = requestedVideoBitrateBps(state) ?: return null
        if (selection.nativeLog || selection.uhdProfile?.samsungSlowMotion == true ||
            (selection.uhdProfile == null && selection.regularUhd)
        ) return null
        return clampedVideoBitrateBps(requested, videoMime(selection.codec), selection.size,
            selection.highSpeedFps ?: selection.playbackFps)
    }

    /** Explicit target for the direct 8K recorder; null keeps its 100 Mb/s, which LOG always does. */
    private fun eightKVideoBitrateBps(state: CameraState, fps: Int, hdrLogMode: String): Int? {
        if (hdrLogMode == "LOG") return null
        val requested = requestedVideoBitrateBps(state) ?: return null
        return clampedVideoBitrateBps(requested, MediaFormat.MIMETYPE_VIDEO_HEVC, EIGHT_K_SIZE, fps)
    }

    /**
     * Says once, visibly, when this phone's encoder cannot take the chosen Video bitrate exactly.
     * Called only where a recorder is built, never from the graph key. A notice, not a runtime
     * failure: the take still records, at the nearest rate the encoder accepts.
     */
    private fun noteVideoBitrateLimit(mime: String, size: Size?, fps: Int, appliedBps: Int?) {
        val requested = requestedVideoBitrateBps(latestState)
        val notice = if (requested == null || appliedBps == null) null else when {
            encoderBitrateRange(size, fps, mime) == null -> if (latestState.capabilities == null) null else
                "Video bitrate ${requested / 1_000_000L} Mbps could not be checked against this phone's encoder."
            appliedBps.toLong() != requested ->
                "Video bitrate limited to ${appliedBps / 1_000_000} Mbps by this phone's encoder."
            else -> null
        }
        if (notice == lastVideoBitrateNotice) return
        lastVideoBitrateNotice = notice
        if (notice == null) return
        Log.w(TAG, notice)
        CameraPipelineTelemetry.recordBindWarning(notice)
        ContextCompat.getMainExecutor(context).execute {
            onCameraCommand?.invoke(CameraCommand.ReportRuntimeFailure(notice))
        }
    }

    /** One line per segment start: the encoder target its recorder uses. */
    private fun logSegmentVideoBitrate() {
        val (route, bps) = when {
            usesPreparedRecorder(latestState) -> "prepared" to preparedRecorder.config?.videoBitrateBps
            isEightKSelection(latestState) -> "8K" to CameraCatalog.captureFrameRateFps(currentValue(latestState, ".frame_rate"))
                ?.let { fps -> eightKVideoBitrateBps(latestState, fps, resolvedHdrLogMode(latestState)) }
            else -> "CameraX" to boundRecorderVideoBitrateBps
        }
        DiveLog.i(TAG, "Segment video bitrate: route=$route target=${bps?.let { "$it bps" } ?: "route default"}")
    }

    private fun highSpeedResolutionLabel(size: Size): String? = when (size.width to size.height) {
        1280 to 720 -> "HD 720p"
        1920 to 1080 -> "FHD"
        1920 to 824 -> "FHD 1920×824"
        3840 to 2160 -> "UHD 4K"
        else -> null
    }

    private fun selectedCameraInfoForCapabilities(): androidx.camera.core.CameraInfo? {
        val provider = cameraProvider ?: return null
        val lensFacing = desiredLensFacing(latestState)
        val selectedId = selectedCameraIdForBinding(latestState, lensFacing)
        camera?.cameraInfo?.let { info ->
            if (info.lensFacing == lensFacing && (selectedId == null || Camera2CameraInfo.from(info).cameraId == selectedId)) return info
        }
        val selectorBuilder = CameraSelector.Builder().requireLensFacing(lensFacing)
        selectedId?.let { id ->
            selectorBuilder.addCameraFilter { infos ->
                infos.filter { Camera2CameraInfo.from(it).cameraId == id }
            }
        }
        return runCatching { selectorBuilder.build().filter(provider.availableCameraInfos).firstOrNull() }
            .getOrNull()
    }

    /** A Samsung vendor characteristic by name, or null wherever the tag does not resolve. */
    private fun <T> vendorCharacteristic(
        chars: android.hardware.camera2.CameraCharacteristics,
        name: String,
        type: Class<T>,
    ): T? = try {
        chars.get(CameraCharacteristics.Key(name, type))
    } catch (_: Exception) {
        null
    }

    private fun detectDeviceCapabilitiesViaCameraManager() {
        try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            frontCameraId = cameraManager.cameraIdList.firstOrNull { cameraId ->
                cameraManager.getCameraCharacteristics(cameraId)
                    .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
            }
            frontCameraId?.let { fId ->
                frontCameraMinFocusDistance = cameraManager.getCameraCharacteristics(fId)
                    .get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                DiveLog.d(TAG, "Front camera $fId minFocusDistance=$frontCameraMinFocusDistance")
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                backCameraProfile = cameraManager.cameraIdList
                    .mapNotNull { cameraId ->
                        val chars = cameraManager.getCameraCharacteristics(cameraId)
                        val facing = chars.get(CameraCharacteristics.LENS_FACING)
                        if (facing != CameraCharacteristics.LENS_FACING_BACK) {
                            return@mapNotNull null
                        }
                        val physicalIds = chars.physicalCameraIds
                        if (physicalIds.isEmpty()) {
                            return@mapNotNull null
                        }
                        val logicalFocalLength = chars.get(
                            CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS,
                        )?.firstOrNull() ?: return@mapNotNull null
                        val physicalLenses = physicalIds.mapNotNull physicalLoop@{ physicalId ->
                            val physicalChars = cameraManager.getCameraCharacteristics(physicalId)
                            val physicalFocalLength = physicalChars.get(
                                CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS,
                            )?.firstOrNull() ?: return@physicalLoop null
                            PhysicalLensProfile(
                                logicalCameraId = cameraId,
                                physicalCameraId = physicalId,
                                facing = physicalChars.get(CameraCharacteristics.LENS_FACING)
                                    ?: CameraCharacteristics.LENS_FACING_BACK,
                                focalLengthMm = physicalFocalLength,
                                minFocusDistance = physicalChars.get(
                                    CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE,
                                ) ?: 0f,
                                afModes = physicalChars.get(
                                    CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES,
                                )?.toSet().orEmpty(),
                                vendorFocusLensRange = vendorFocusLensRange(physicalChars),
                                vendorFocusCalibration = vendorFocusCalibration(physicalChars),
                            )
                        }.distinctBy { it.physicalCameraId }
                        if (physicalLenses.isEmpty()) {
                            return@mapNotNull null
                        }
                        val streamConfigMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                        val maxResolution = streamConfigMap
                            ?.getOutputSizes(android.graphics.ImageFormat.JPEG)
                            ?.maxByOrNull { it.width * it.height }
                        BackCameraProfile(
                            logicalCameraId = cameraId,
                            logicalFocalLengthMm = logicalFocalLength,
                            physicalLenses = physicalLenses,
                            maxSupportedResolution = maxResolution,
                        )
                    }
                    .maxWithOrNull(
                        compareBy<BackCameraProfile> { it.physicalLenses.size }
                            .thenBy { profile ->
                                (profile.physicalLenses.maxOfOrNull { lens -> lens.focalLengthMm }
                                    ?: 0f) - (profile.physicalLenses.minOfOrNull { lens -> lens.focalLengthMm } ?: 0f)
                            }
                            .thenBy { profile -> profile.physicalLenses.count { lens -> lens.supportsManualFocus } },
                    )
            }

            backLensAssignments = backCameraProfile?.let(::assignBackLensLabels).orEmpty()
            lensFocusCapabilities = buildLensFocusCapabilities(backLensAssignments)
            backCameraProfile?.let { profile ->
                deviceMaxSupportedResolution = profile.maxSupportedResolution
                deviceMinFocusDistance = (backLensAssignments["1x"] ?: profile.physicalLenses.maxByOrNull { lens ->
                    lens.minFocusDistance
                })?.minFocusDistance ?: 0f
                DiveLog.d(
                    TAG,
                    "Detected back lenses: ${
                        backLensAssignments.entries.joinToString { (label, lens) ->
                            "$label=${lens.physicalCameraId ?: lens.logicalCameraId}@${lens.focalLengthMm}mm minFocus=${lens.minFocusDistance}"
                        }
                    }",
                )
                // ── Detailed diagnostics for each physical lens ──
                for ((label, lens) in backLensAssignments) {
                    try {
                        val camId = lens.physicalCameraId ?: lens.logicalCameraId
                        val chars = cameraManager.getCameraCharacteristics(camId)
                        val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                        val minFd = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
                        val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                        val hwLevel = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
                        DiveLog.d(
                            TAG,
                            "DIAG [$label] camId=$camId focal=${focalLengths?.toList()} minFocusDist=$minFd afModes=${afModes?.toList()} hwLevel=$hwLevel vendorRange=${lens.vendorFocusLensRange} transport=${lensFocusCapabilities[label]?.transport}",
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "DIAG [$label] failed: ${e.message}")
                    }
                }
                // Also check the logical camera's AF/focus capabilities
                try {
                    val logicalChars = cameraManager.getCameraCharacteristics(profile.logicalCameraId)
                    val afModes = logicalChars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                    val minFd = logicalChars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
                    DiveLog.d(TAG, "DIAG [logical] camId=${profile.logicalCameraId} minFocusDist=$minFd afModes=${afModes?.toList()}")
                } catch (_: Exception) {}
                // Front camera diagnostics
                frontCameraId?.let { fId ->
                    try {
                        val fChars = cameraManager.getCameraCharacteristics(fId)
                        val afModes = fChars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                        val minFd = fChars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
                        val focalLengths = fChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                        DiveLog.d(TAG, "DIAG [front] camId=$fId focal=${ focalLengths?.toList() } minFocusDist=$minFd afModes=${afModes?.toList()}")
                    } catch (_: Exception) {}
                }
                // ── Report detected lenses back to the UI state ──
                reportDetectedLenses()
                return
            }

            // Fallback for devices where CameraManager does not expose logical physical lens info.
            for (id in cameraManager.cameraIdList) {
                val chars = cameraManager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    deviceMinFocusDistance = chars.get(
                        CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE,
                    ) ?: 10f

                    val streamConfigMap = chars.get(
                        CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP,
                    )
                    if (streamConfigMap != null) {
                        val outputSizes = streamConfigMap.getOutputSizes(android.graphics.ImageFormat.JPEG)
                        deviceMaxSupportedResolution = outputSizes?.maxByOrNull { it.width * it.height }
                    }
                    break
                }
            }
            // Report even for fallback devices
            reportDetectedLenses()
        } catch (_: Exception) {
            // Keep safe defaults
        }
    }

    /**
     * Build the dynamic lens list from detected hardware and report it via callback.
     * This list includes "Auto" as the first option, then all detected physical lenses,
     * plus "front" if detected. Digital crops are deliberately not presented as lenses.
     */
    private fun reportDetectedLenses() {
        val lenses = mutableListOf("Auto")
        // Add in optical order. Every entry corresponds to a real camera sensor.
        if (backLensAssignments.containsKey("0.6x")) lenses.add("0.6x")
        if (backLensAssignments.containsKey("1x")) lenses.add("1x")
        if (backLensAssignments.containsKey("3x")) lenses.add("3x")
        if (backLensAssignments.containsKey("5x")) lenses.add("5x")
        if (frontCameraId != null) lenses.add("front")
        DiveLog.d(TAG, "Detected lenses for UI: $lenses")
        onDetectedLenses?.invoke(lenses)
        reportCameraCapabilities()
    }

    private fun applySessionState(cameraState: CameraState, force: Boolean = false) {
        if (force) {
            focusSlewGen++
            lensFocusApplied = manualFocusSettingKey(cameraState)
                ?.let { cameraState.settingValues[it] ?: "AF" }
        }
        val boundCamera = camera ?: return
        val vendor = samsungPortrait
        if (vendor != null) {
            if (!requestsSamsungBlur(cameraState)) return
            val percent = samsungBokehPercent(portraitPhotoLook(cameraState).level)
            if (percent != appliedBokehPercent) {
                try {
                    checkNotNull(extensionsManager?.getCameraExtensionsControl(boundCamera.cameraControl))
                        .setExtensionStrength(percent)
                } catch (error: RuntimeException) {
                    val generation = cameraBindGeneration
                    if (rejectedBokehLenses.add(selectedLensValue(cameraState))) {
                        Log.w(TAG, "Samsung portrait strength control unavailable", error)
                        cameraRequestHandler.post { if (generation == cameraBindGeneration) bindCamera(force = true) }
                    }
                    return
                }
                appliedBokehPercent = percent
                CameraPipelineTelemetry.recordPortraitBackend("Samsung strength=$percent")
            }
            applyZoom(cameraState, boundCamera)
            applyFlash(cameraState)
            val exposure = boundCamera.cameraInfo.exposureState
            val ev = currentValue(cameraState, ".exposure")?.toFloatOrNull() ?: 0f
            if (exposure.isExposureCompensationSupported && exposure.exposureCompensationStep.toFloat() > 0f) {
                val index = kotlin.math.round(ev / exposure.exposureCompensationStep.toFloat()).toInt()
                    .coerceIn(exposure.exposureCompensationRange.lower, exposure.exposureCompensationRange.upper)
                // CameraX moves the state index only when it accepts a write (not while the camera
                // is inactive), so the state itself is the latch: a dropped write is retried on the
                // next state, and a quick X -> Y -> X still lands on X.
                if (exposure.exposureCompensationIndex != index) {
                    boundCamera.cameraControl.setExposureCompensationIndex(index)
                }
            }
            return
        }
        val filterValue = currentValue(cameraState, ".filters")
        val underwater = underwaterModeEnabled(cameraState)
        val underwaterSolution = underwaterCommandSolution.takeIf { underwater }
        val signature = SessionSignature(
            flash = currentValue(cameraState, ".flash"),
            exposure = exposureValue(cameraState),
            lens = currentValue(cameraState, ".lens"),
            // Panorama's three looks are applied to its RGBA analysis/stitch pixels. Reissuing
            // Samsung's live tonemap/noise request for this UI-only change can strand the
            // Preview surface even though capture results continue, so its session key is fixed.
            hdrLog = if (cameraState.activeMode == com.mobiledivecontrol.core.CameraModeId.Panorama) {
                "PanoramaSoftwareProfile"
            } else {
                resolvedHdrLogMode(cameraState)
            },
            dayNight = currentValue(cameraState, ".day_night"),
            whiteBalance = resolvedWhiteBalanceValue(cameraState),
            filter = filterValue,
            manualFocus = currentValue(cameraState, ".manual_focus"),
            iso = currentValue(cameraState, ".iso"),
            shutter = currentValue(cameraState, ".shutter_speed"),
            resolution = desiredResolutionValue(cameraState),
            frameRate = currentValue(cameraState, ".frame_rate"),
            metering = currentValue(cameraState, ".metering"),
            stabilization = currentValue(cameraState, ".video_stabilization"),
            // Auto filter: the 0.5 m depth bucket, not raw pressure, so sensor noise cannot
            // re-issue the whole request on every telemetry tick.
            waterPressureKpa = activeFilterDepthMeters(cameraState)?.takeIf { filterValue == "Auto" },
            atmosphericPressureKpa = null,
            // Cinematic auto exposure re-applies on each emitted step.
            cinematicExposure = null,
            autoFps = currentValue(cameraState, ".auto_fps"),
            underwaterKelvin = underwaterSolution?.kelvin,
            underwaterTintTenThousandths = underwaterSolution?.let {
                (it.tintDuv * 10_000.0).roundToInt()
            },
            oceanMode = oceanModeEnabled(cameraState),
            aquaTone = currentValue(cameraState, ".aqua_tone"),
        )
        if (!force && signature == lastAppliedSessionSignature) {
            return
        }

        // WHEEL FAST PATH: the focus plane moved and nothing else did, from one manual value to
        // another. Rebuilding the whole capture request for that — white balance, exposure,
        // tonemap, zoom, colour correction — measured ~45 ms, far longer than the 16 ms cadence
        // the wheel delivers, so continuous turning stalled and caught up in visible bursts.
        // Write just the focus key through the cached ramp builder, exactly as the glide does.
        //
        // Requiring BOTH sides to be numeric keeps every AF transition on the full path, where
        // the autofocus bookkeeping below lives.
        val previous = lastAppliedSessionSignature
        if (!force && previous != null &&
            previous.manualFocus != signature.manualFocus &&
            previous.manualFocus?.toDoubleOrNull() != null &&
            signature.manualFocus?.toDoubleOrNull() != null &&
            previous.copy(manualFocus = signature.manualFocus) == signature
        ) {
            val capability = selectedFocusCapability(cameraState)
            val travel = capability?.let { lensCalibration(it).travel }
            val dial = signature.manualFocus.toDouble().coerceIn(0.0, 1.0)
            if (travel != null && commandFocusDistance(travel.diopters(dial, focusSlewResidualFor(dial)))) {
                lastAppliedSessionSignature = signature
                lensFocusApplied = signature.manualFocus
                if (Log.isLoggable(TAG, Log.DEBUG)) {
                    DiveLog.d(TAG, "wheelFocus ${signature.manualFocus}")
                }
                return
            }
            // No session to write to — fall through and rebuild properly.
        }

        if (!force && previous != null && afFollowActive && nativeFocusActive &&
            previous.copy(filter = signature.filter, waterPressureKpa = signature.waterPressureKpa,
                atmosphericPressureKpa = signature.atmosphericPressureKpa) == signature) {
            // The same cheap update the autofocus path always had for a depth or filter tick,
            // written into our cached request instead of rebuilding it.
            val session = cam2Session
            val builder = focusRampBuilder?.takeIf { focusRampSession === session }
            if (session != null && builder != null && runCatching {
                    populateSessionLook(builder, cameraState, boundCamera)
                    session.setRepeatingRequest(builder.build(), sessionCaptureCallback, cameraRequestHandler)
                }.isSuccess
            ) {
                lastAppliedSessionSignature = signature
                return
            }
        }

        if (!force && previous != null && !nativeFocusActive &&
            previous.copy(filter = signature.filter, waterPressureKpa = signature.waterPressureKpa,
                atmosphericPressureKpa = signature.atmosphericPressureKpa) == signature) {
            val builder = CaptureRequestOptions.Builder()
            val sink = CameraXRequestSink(builder)
            val look = resolveLookPlan(cameraState, boundCameraId(boundCamera), LookPipeline.CameraXBundle)
            CameraControls.writeScene(sink, look)
            CameraControls.writeWhiteBalance(sink, look.whitePoint)
            Camera2CameraControl.from(boundCamera.cameraControl).addCaptureRequestOptions(builder.build())
            lastAppliedSessionSignature = signature
            return
        }

        val manualFocusRequest = manualFocusRequestFor(cameraState)
        val isManualFocus = manualFocusRequest != null
        // On the logical rear camera this is the native seamless lens-switch path. The cached
        // ratio makes ordinary state emissions free while a real lens change reaches the HAL.
        applyZoom(cameraState, boundCamera)
        if (isManualFocus) {
            // Leaving auto: forget the held plane, the dial owns focus again.
            afFollowActive = false
            afFollowCapability = null
            nativeZoomOverride = null
            afSearchGen++
            afPullActive = false
            afLocked = false
            afLockPending = false
            afHoldStartedAtMs = 0L
            afHoldDiopters = null
            afHoldSharpness = null
            afSharpnessLossSamples = 0
            afTracking = false
        } else if (afHoldDiopters == null && !afTracking && lensFocusApplied?.toDoubleOrNull() != null) {
            // Entering auto from a plane the diver set: start the search THERE, so the pull runs
            // from their plane to the subject at the ramp rate rather than jumping.
            afHoldDiopters = manualFocusRequestFor(
                cameraState.copy(
                    settingValues = cameraState.settingValues +
                        (manualFocusSettingKey(cameraState).orEmpty() to lensFocusApplied.orEmpty()),
                ),
            )?.diopters
            afHoldSharpness = null
            cameraRequestHandler.post { startAutofocusTracking("entered auto") }
        }

        if (afFollowActive && !isManualFocus && !afFollowAllowed(cameraState)) {
            // The mode changed under the eased follow (a still mode, a prepared recorder): the
            // camera library must own this request, so focus goes back to the camera here.
            afFollowActive = false
            afFollowCapability = null
            nativeZoomOverride = null
            afHoldDiopters = null
            afTracking = true
            afLockEligibleAtMs = SystemClock.elapsedRealtime() + AF_LOCK_SETTLE_MS
        }
        if (isManualFocus || afFollowActive) {
            // ── NATIVE MODE: one writer, and it must be this one ─────────
            // Our own repeating request is what actually moves the lens between frames. Routing
            // focus through CameraX's option bundle instead looked right in the logs but only
            // ever took effect at bind time, so focus changed on restart and nowhere else.
            //
            // It also has to be the ONLY writer: when both drive the session they alternate with
            // slightly different 3A state and the preview pulses in brightness as focus moves.
            // So nothing else is applied here — this request already carries flash, exposure,
            // ISO, shutter, white balance and tonemap alongside the focus distance.
            nativeFocusActive = true
            if (!submitNativeRepeatingRequest(cameraState, boundCamera)) {
                // Do not latch the signature on failure — the next state tick must retry
                // instead of being suppressed by an "already applied" latch.
                return
            }
        } else {
            // ── CAMERAX AUTOFOCUS MODE ───────────────────────────────────
            // ImageCapture waits for CameraX-tagged repeating results before issuing a still.
            // Replacing that request with our raw Camera2 repeating request left the preview
            // alive but wedged every still capture forever at "request in-flight". Direct
            // Camera2 ownership is therefore restricted to manual focus; autofocus and every
            // still pre-capture sequence remain owned by CameraX.
            // EV rides applyCamera2Options' bundle, not a separate CameraX call: two writers
            // alternating on the same session is what used to make the preview pulse.
            applyFlash(cameraState)
            applyCamera2Options(cameraState, boundCamera)
            if (nativeFocusActive) {
                nativeFocusActive = false
                boundCamera.cameraControl.cancelFocusAndMetering()
                DiveLog.d(TAG, "Returning to CameraX control — forced re-establish")
            }
        }
        lastAppliedSessionSignature = signature
    }

    /** Whether the SESSION currently bound was configured with the near limit engaged. */
    private var boundMacroStop: Boolean = false
    @Volatile private var pendingMacroStop: Boolean = false
    private val macroStopRebindRunnable = Runnable {
        if (pendingMacroStop != boundMacroStop) {
            DiveLog.d(TAG, "Macro stop " + (if (pendingMacroStop) "engaged" else "released") + " — rebinding session")
            bindCamera(force = true)
        }
    }

    /**
     * The macro stop is a session parameter, so entering or leaving it needs a rebind. Debounced,
     * so a wheel spinning through 0.00 does not pay for it — only settling there does.
     */
    private fun scheduleMacroStopRebindIfNeeded(engaged: Boolean) {
        pendingMacroStop = engaged
        cameraRequestHandler.removeCallbacks(macroStopRebindRunnable)
        if (engaged != boundMacroStop) {
            cameraRequestHandler.postDelayed(macroStopRebindRunnable, MACRO_STOP_REBIND_DEBOUNCE_MS)
        }
    }

    /**
     * Submit a repeating request directly on the Camera2 CameraCaptureSession.
     * Includes ALL camera settings (focus, AE, AWB, ISO, shutter, HDR).
     * CameraX is completely bypassed — no CameraControl calls while this is active.
     */
    /**
     * Everything about the frame's LOOK — tonemap, white balance, ISO/shutter, EV, flash — in
     * one writer, shared by the full repeating request AND the cached focus-ramp builder.
     *
     * It exists because these used to live inline in [submitNativeRepeatingRequest] only, while
     * [commandFocusDistance]'s cached builder carried a bare TEMPLATE_PREVIEW: the moment any
     * focus step ran, the repeating request silently reverted to template defaults — AWB auto,
     * AE on, no EV, no LOG curve — and every manual exposure setting fell off the frame until
     * the next full rebuild. "Adjusting focus changes my white balance" was exactly this.
     */
    private fun populateSessionLook(
        builder: CaptureRequest.Builder,
        cameraState: CameraState,
        boundCamera: Camera,
    ) {
        // LOG ISP modes first; the shared look may then override stabilization exactly as the
        // former inline writer did.
        applyMaximumInformationLogControls(builder, cameraState)
        CameraControls.writeLook(
            Camera2RequestSink(builder),
            resolveLookPlan(cameraState, boundCameraId(boundCamera), LookPipeline.NativeSession),
        )
    }

    // ── Shared look resolution (one precedence for every pipeline) ──────────────────────────

    /** Which request writer a [LookPlan] is resolved for; only pipeline-owned keys differ. */
    private enum class LookPipeline {
        /** CameraX interop bundle (autofocus); CameraX TorchControl owns the flash unit. */
        CameraXBundle,
        /** Direct Camera2 repeating request on the CameraX session (manual focus / AF ramp). */
        NativeSession,
        /** [PreparedCamera2Recorder] regular session (Hyperlapse, 100 fps Pro Video). */
        Prepared,
        /** [PreparedCamera2Recorder] native Samsung LOG: Samsung's own Kelvin renderer. */
        NativeLog,
        /** [Camera2EightKRecorder]. */
        EightK,
    }

    private val characteristicsCache = java.util.concurrent.ConcurrentHashMap<String, CameraCharacteristics>()

    // ── Cinematic "Auto" EV (video): smooth exposure driven from the analysis stream ──
    private val cinematicExposure = CinematicExposureController()
    private var cinematicCamera: Camera? = null
    @Volatile private var cinematicExposureOutput: CinematicExposureController.Output? = null
    @Volatile private var cinematicExposureActive = false

    /** Whether this state asks for cinematic auto exposure and the pipeline can meter it. */
    private fun cinematicExposureWanted(state: CameraState): Boolean =
        state.activeMode.captureType == CameraCaptureType.Video &&
            exposureValue(state) == CameraCatalog.EV_AUTO &&
            currentValue(state, ".iso")?.toIntOrNull() == null &&
            currentValue(state, ".shutter_speed")?.let { parseShutterNs(it) } == null &&
            !usesPreparedRecorder(state)

    /**
     * One frame of the selected capture rate. With AE off the HAL takes the frame rate from
     * SENSOR_FRAME_DURATION alone: left unset, the S25 ran every stream at 60 fps under a 30 fps
     * recording (measured 59.4 fps). Truncated like the HAL's own durations (16666666, 33333333).
     */
    private fun cinematicFramePeriodNs(state: CameraState): Long? {
        val fps = CameraCatalog.captureFrameRateFps(currentValue(state, ".frame_rate")) ?: return null
        // Owner decision 9 Dec 2026: a 60 fps video mode shows its viewfinder at 30 fps until a take
        // starts. Only the frame length changes; the shutter limit stays that of the recording rate,
        // so exposure does not step at record start. The explicit 60 fps value replaces the idle one
        // in CameraX's merged bundle.
        if (fps == 60 && (state.activeMode == CameraModeId.Video || state.activeMode == CameraModeId.ProVideo)) {
            return if (recordingSessionActive) 16_666_666L else 33_333_333L
        }
        if (!CINEMATIC_FRAME_PIN) return null
        return if (fps > 0) 1_000_000_000L / fps else null
    }

    /**
     * Analysis-thread step of the cinematic exposure loop (see [CinematicExposureController]).
     * Cost: one 768-sample meter plus O(1) control math per analysis frame.
     */
    private fun updateCinematicExposure(image: androidx.camera.core.ImageProxy) {
        val state = latestState
        val boundCamera = camera
        if (cinematicCamera !== boundCamera) {
            cinematicExposure.reset()
            cinematicExposureOutput = null
            cinematicExposureActive = false
            cinematicCamera = boundCamera
        }
        if (boundCamera == null || !cinematicExposureWanted(state)) {
            if (cinematicExposureActive) {
                cinematicExposureActive = false
                cinematicExposureOutput = null
                cinematicExposure.reset()
                // Hand exposure back to AE with one full request rebuild.
                cameraRequestHandler.post { applySessionState(latestState) }
            }
            return
        }
        if (!cinematicExposure.isSeeded) {
            val iso = lastAeSensitivity ?: return
            val ns = lastAeExposureNs ?: return
            cinematicExposure.seed(iso, ns)
        }
        cinematicExposureActive = true
        val plane = image.planes.firstOrNull() ?: return
        val meter = cinematicExposure.meter(
            plane.buffer, image.width, image.height, plane.rowStride, plane.pixelStride,
        )
        val chars = characteristicsFor(boundCameraId(boundCamera))
        val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: return
        val exposureRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: return
        val fps = CameraCatalog.captureFrameRateFps(currentValue(state, ".frame_rate"))?.coerceAtLeast(1) ?: 30
        val limits = CinematicExposureController.Limits(
            isoMin = isoRange.lower,
            isoMax = minOf(isoRange.upper, CINEMATIC_ISO_CEILING).coerceAtLeast(isoRange.lower),
            exposureMinNs = exposureRange.lower,
            exposureMaxNs = exposureRange.upper,
            // A pinned frame keeps its length only while the shutter leaves the readout gap free.
            framePeriodNs = (1_000_000_000L / fps).let {
                if (CINEMATIC_FRAME_PIN) CinematicExposureController.longestShutterNs(it) else it
            },
        )
        // The newest capture result's exposure stands for the metered frame's (a frame or two apart).
        val frameIso = lastAeSensitivity
        val frameNs = lastAeExposureNs
        val frameLogExposure = if (frameIso != null && frameNs != null && frameIso > 0 && frameNs > 0L)
            CinematicExposureController.log2(frameIso * (frameNs / 1e9)) else Double.NaN
        val out = cinematicExposure.onFrame(meter, image.imageInfo.timestamp, limits, fps, frameLogExposure) ?: return
        cinematicExposureOutput = out
        cameraRequestHandler.post { applyCinematicExposureFast(out) }
    }

    /**
     * Writes ONLY the sensor exposure: merged into CameraX's bundle (no full rebuild), or through
     * the direct session when manual focus owns the pipe.
     */
    /** Re-sends the current exposure so the frame length follows a take starting or ending. */
    private fun refreshCinematicFramePeriod() {
        val out = cinematicExposureOutput ?: return
        cameraRequestHandler.post { applyCinematicExposureFast(out) }
    }

    private fun applyCinematicExposureFast(out: CinematicExposureController.Output) {
        val boundCamera = camera ?: return
        if (!cinematicExposureActive || cinematicExposureOutput != out || !cinematicExposureWanted(latestState)) return
        val framePeriodNs = cinematicFramePeriodNs(latestState)
        if (nativeFocusActive) {
            val session = cam2Session
            val builder = focusRampBuilder?.takeIf { focusRampSession === session }
            if (session != null && builder != null) {
                runCatching {
                    CameraControls.writeExposure(Camera2RequestSink(builder), ExposurePlan.Manual(out.iso, out.exposureNs, framePeriodNs))
                    session.setRepeatingRequest(builder.build(), sessionCaptureCallback, cameraRequestHandler)
                }.onFailure { Log.w(TAG, "Cinematic exposure update rejected", it) }
            } else submitNativeRepeatingRequest(latestState, boundCamera)
            return
        }
        runCatching {
            val options = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, out.iso)
                .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, out.exposureNs)
                .apply { framePeriodNs?.let { setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, it) } }
                .build()
            Camera2CameraControl.from(boundCamera.cameraControl).addCaptureRequestOptions(options)
        }.onFailure { error -> Log.w(TAG, "Cinematic exposure update rejected", error) }
    }
    private val evIndexRangeCache = java.util.concurrent.ConcurrentHashMap<String, android.util.Range<Int>>()

    /** Camera2 characteristics are immutable per id; a binder round trip per request is waste. */
    private fun characteristicsFor(cameraId: String): CameraCharacteristics =
        characteristicsCache.getOrPut(cameraId) {
            context.getSystemService(CameraManager::class.java).getCameraCharacteristics(cameraId)
        }

    /** Whether camera [cameraId] has a lens that moves; a fixed-focus camera reports no nearest distance. */
    private fun lensFocuses(cameraId: String): Boolean = runCatching {
        (characteristicsFor(cameraId).get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f
    }.getOrDefault(true)

    private fun boundCameraId(boundCamera: Camera): String =
        Camera2CameraInfo.from(boundCamera.cameraInfo).cameraId

    /** Samsung's vendor EV window (±4.0 EV) where it resolves, the public one (±2.0) otherwise. */
    private fun evIndexRangeFor(cameraId: String): android.util.Range<Int> =
        evIndexRangeCache.getOrPut(cameraId) {
            val chars = characteristicsFor(cameraId)
            val vendor = vendorCharacteristic(chars, "samsung.android.control.aeCompensationRange", IntArray::class.java)
                ?.takeIf { it.size >= 2 }
            val public = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            android.util.Range(vendor?.get(0) ?: public?.lower ?: -20, vendor?.get(1) ?: public?.upper ?: 20)
        }

    /**
     * The active underwater filter depth in metres, or null when no filter applies. "0m" and
     * "Auto" without a pressure reading (topside) are Off: unity depth correction is identity.
     * Auto depth is quantised to 0.5 m so pressure noise cannot re-issue requests every tick.
     */
    private fun activeFilterDepthMeters(cameraState: CameraState): Double? {
        if (underwaterModeEnabled(cameraState)) return null
        val value = currentValue(cameraState, ".filters") ?: return null
        val depth = when {
            value == "Off" -> return null
            value == "Auto" -> currentDepthMeters()?.let { Math.round(it * 2.0) / 2.0 } ?: return null
            value.endsWith("m") -> value.removeSuffix("m").toDoubleOrNull() ?: return null
            else -> return null
        }
        return depth.takeIf { it > 0.0 }
    }

    /** Filter colour: depth correction relative to the AWB solution the filter was entered from. */
    private fun activeFilterColour(
        cameraState: CameraState,
    ): Pair<RggbChannelVector, android.hardware.camera2.params.ColorSpaceTransform?>? {
        val depth = activeFilterDepthMeters(cameraState) ?: return null
        val base = lastAutoColorGains ?: lastObservedColorGains
            ?: return underwaterFilterProfile(currentValue(cameraState, ".filters"), depth.coerceAtLeast(0.0))
                ?.let { it to lastAutoColorTransform }
        return CameraControls.relativeUnderwaterGains(base, depth) to lastAutoColorTransform
    }

    /**
     * Resolves the CameraState into the look every writer applies. Pure with respect to the
     * request: it only reads state, cached characteristics and the latest 3A telemetry.
     */
    private fun resolveLookPlan(
        cameraState: CameraState,
        cameraId: String,
        pipeline: LookPipeline,
    ): LookPlan {
        val chars = characteristicsFor(cameraId)
        val mode = cameraState.activeMode
        val photo = mode.captureType == CameraCaptureType.Photo
        val panorama = mode == com.mobiledivecontrol.core.CameraModeId.Panorama
        val cameraX = pipeline == LookPipeline.CameraXBundle || pipeline == LookPipeline.NativeSession

        // ── Scene ── HDR as a scene mode belongs to stills (Pro / Expert RAW). Video HDR is a
        // 10-bit dynamic range chosen at session creation, never a scene request.
        val hdrScene = photo && !panorama && cameraX &&
            resolvedHdrLogMode(cameraState) == "HDR" && sceneHdrAllowed(cameraState) &&
            chars.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)
                ?.contains(CameraMetadata.CONTROL_SCENE_MODE_HDR) != false
        val controlMode: Int? = when {
            pipeline == LookPipeline.CameraXBundle && boundHdrExtension -> null
            hdrScene -> CameraMetadata.CONTROL_MODE_USE_SCENE_MODE
            else -> CameraMetadata.CONTROL_MODE_AUTO
        }

        // ── Exposure ──
        val isoValue = currentValue(cameraState, ".iso")?.toIntOrNull()
        val shutterNs = currentValue(cameraState, ".shutter_speed")?.let { parseShutterNs(it) }
        val evValue = exposureValue(cameraState)
        val cinematic = cinematicExposureOutput
            ?.takeIf { evValue == CameraCatalog.EV_AUTO && isoValue == null && shutterNs == null && cinematicExposureActive && cameraX }
        val exposure: ExposurePlan = when {
            isoValue != null || shutterNs != null -> {
                // Manual ISO with an automatic shutter pins one frame period too: an exposure latched
                // from a slower rate must not stretch frames and lower the recorded rate.
                val framePeriodNs = when {
                    // Native LOG records at its selected rate (30 fps unless the phone qualifies 60).
                    pipeline == LookPipeline.NativeLog -> 1_000_000_000L /
                        (CameraCatalog.captureFrameRateFps(currentValue(cameraState, ".frame_rate"))?.takeIf { it > 0 } ?: 30)
                    else -> CameraCatalog.videoShutterCapNs(cameraState)
                }
                val lensChars = selectedLensProfile(cameraState)?.physicalCameraId
                    ?.let { runCatching { characteristicsFor(it) }.getOrNull() } ?: chars
                val isoRange = lensChars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                val exposureRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                val iso = (isoValue ?: lastAeSensitivity ?: 800)
                    .let { v -> isoRange?.let { v.coerceIn(it.lower, it.upper) } ?: v }
                val ceiling = minOf(exposureRange?.upper ?: Long.MAX_VALUE, framePeriodNs ?: Long.MAX_VALUE)
                val ns = (shutterNs ?: lastAeExposureNs ?: 16_666_666L)
                    .coerceIn(exposureRange?.lower ?: 1L, ceiling.coerceAtLeast(exposureRange?.lower ?: 1L))
                ExposurePlan.Manual(iso, ns, framePeriodNs)
            }
            cinematic != null -> ExposurePlan.Manual(cinematic.iso, cinematic.exposureNs, cinematicFramePeriodNs(cameraState))
            else -> {
                val userEv = if (evValue == CameraCatalog.EV_AUTO) 0.0 else evValue?.replace("+", "")?.toDoubleOrNull()
                // Panorama's neutral point is 0.3 EV highlight-safe; its EV stays relative to it.
                val requestedEv = if (panorama && pipeline == LookPipeline.CameraXBundle) (userEv ?: 0.0) - 0.3 else userEv
                val effectiveEv = if (userEv != null && !panorama) {
                    SamsungLogProfile.effectiveAutoExposureEv(
                        userEv = userEv,
                        calibration = samsungLogAcquisitionCalibration(cameraState),
                    )
                } else {
                    requestedEv
                }
                val step = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
                    ?.let { it.numerator.toDouble() / it.denominator.toDouble() } ?: 0.1
                ExposurePlan.Auto(
                    evIndex = effectiveEv?.let { CameraControls.evIndex(it, step, evIndexRangeFor(cameraId)) },
                    meteringRegion = meteringRegionFor(cameraState, chars),
                    writeAeMode = pipeline != LookPipeline.CameraXBundle,
                )
            }
        }

        // ── Frame rate ── Recorders own their cadence; CameraX writers request it here.
        val fpsRange = if (cameraX) fpsRangeFor(cameraState, chars) else null

        // ── White point ── the single precedence: Auto Underwater > filter > Kelvin > HAL AWB.
        val autoUnderwater = underwaterModeEnabled(cameraState)
        val wbValue = resolvedWhiteBalanceValue(cameraState)
        val whitePoint: WhitePointPlan = when {
            autoUnderwater && underwaterCommandSolution == null -> WhitePointPlan.HalAuto(locked = false)
            autoUnderwater -> underwaterWhiteBalanceColour(cameraState).let { WhitePointPlan.Gains(it.first, it.second) }
            else -> activeFilterColour(cameraState)?.let { WhitePointPlan.Gains(it.first, it.second) }
                ?: wbValue?.removeSuffix("K")?.toIntOrNull()?.let { kelvin ->
                    if (pipeline == LookPipeline.NativeLog) {
                        WhitePointPlan.VendorKelvin(kelvin)
                    } else {
                        manualWbColour(kelvin).let { WhitePointPlan.Gains(it.first, it.second) }
                    }
                }
                ?: WhitePointPlan.HalAuto(
                    locked = (pipeline == LookPipeline.CameraXBundle && panoramaCaptureActive) ||
                        (shutterAwbLockActive && CameraCatalog.isWhiteBalanceAutoShutter(wbValue)),
                )
        }

        // ── Flash ── CameraX TorchControl owns the unit on the bundle path (see applyFlash).
        val torch = if (pipeline == LookPipeline.CameraXBundle) null
            else currentValue(cameraState, ".flash") in TORCH_VALUES

        // ── Stabilization ── fixed at session creation by recorders.
        val stabilization = if (cameraX || (pipeline == LookPipeline.Prepared &&
                selectedPipeline(cameraState) == com.mobiledivecontrol.core.CameraPipeline.RegularUhd))
            requestedVideoStabilizationMode(cameraState, chars) else null

        return LookPlan(
            controlMode = controlMode,
            sceneMode = if (hdrScene) CameraMetadata.CONTROL_SCENE_MODE_HDR else null,
            exposure = exposure,
            fpsRange = fpsRange,
            whitePoint = whitePoint,
            torch = torch,
            stabilizationMode = stabilization,
            superSteady = currentValue(cameraState, ".super_steady") == "On" && SamsungSuperSteady.supported(chars),
            // CameraX's own requests carry the rate from VideoCapture's session options; the bundle
            // outlives a graph, so only requests the app builds on that session repeat it here.
            samsungRecording = boundSamsungRecording.takeIf { pipeline == LookPipeline.NativeSession },
        )
    }

    private fun meteringRegionFor(cameraState: CameraState, chars: CameraCharacteristics): MeteringRectangle? {
        val mode = currentValue(cameraState, ".metering")
        if (mode == null || mode == "Matrix") return null
        val maxRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        if (maxRegions <= 0) return null
        val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        return CameraControls.centredMeteringRegion(active, if (mode == "Spot") 0.14f else 0.52f)
    }

    /** Auto FPS ("30" / "30 and 60") lets AE drop the rate in low light, like Samsung's. */
    private fun autoFpsAllowsVariable(cameraState: CameraState, fps: Int): Boolean =
        when (currentValue(cameraState, ".auto_fps")) {
            "30fps" -> fps <= 30
            "30/60fps" -> fps <= 60
            else -> false
        }

    private fun fpsRangeFor(cameraState: CameraState, chars: CameraCharacteristics): android.util.Range<Int>? {
        val selectedCaptureFps = CameraCatalog.captureFrameRateFps(currentValue(cameraState, ".frame_rate"))
        val fps = previewFrameRateRequestFps(selectedCaptureFps, isDirectCamera2Selection(cameraState)) ?: return null
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return null
        val variable = cameraState.activeMode.captureType == CameraCaptureType.Video &&
            autoFpsAllowsVariable(cameraState, fps)
        return CameraControls.selectFpsRange(ranges, fps, variable)
    }

    private fun applyMaximumInformationLogControls(
        builder: CaptureRequest.Builder,
        cameraState: CameraState,
    ) {
        if (resolvedHdrLogMode(cameraState) != "LOG") return
        maximumInformationRequestModes.noiseReductionMode?.let { mode ->
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, mode)
        }
        maximumInformationRequestModes.edgeMode?.let { mode ->
            builder.set(CaptureRequest.EDGE_MODE, mode)
        }
        maximumInformationRequestModes.videoStabilizationMode?.let { mode ->
            builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, mode)
        }
    }

    private fun applyMaximumInformationLogControls(
        builder: CaptureRequestOptions.Builder,
        cameraState: CameraState,
    ) {
        if (resolvedHdrLogMode(cameraState) != "LOG") return
        maximumInformationRequestModes.noiseReductionMode?.let { mode ->
            builder.setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, mode)
        }
        maximumInformationRequestModes.edgeMode?.let { mode ->
            builder.setCaptureRequestOption(CaptureRequest.EDGE_MODE, mode)
        }
        maximumInformationRequestModes.videoStabilizationMode?.let { mode ->
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, mode)
        }
    }

    private fun requestedFpsRange(cameraState: CameraState, boundCamera: Camera): android.util.Range<Int>? {
        val selectedCaptureFps = CameraCatalog.captureFrameRateFps(
            currentValue(cameraState, ".frame_rate"),
        )
        val fps = previewFrameRateRequestFps(
            selectedCaptureFps,
            isDirectCamera2Selection(cameraState),
        )
            ?: return null
        val ranges = Camera2CameraInfo.from(boundCamera.cameraInfo).getCameraCharacteristic(
            CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES,
        ).orEmpty()
        return ranges
            .filter { fps in it.lower..it.upper }
            .minWithOrNull(
                compareBy<android.util.Range<Int>>(
                    { if (it.lower == fps && it.upper == fps) 0 else 1 },
                    { it.upper - it.lower },
                    { kotlin.math.abs(it.upper - fps) },
                ),
            )
    }

    private fun applyRequestedFrameRate(
        builder: CaptureRequest.Builder,
        cameraState: CameraState,
        boundCamera: Camera,
    ) {
        requestedFpsRange(cameraState, boundCamera)?.let {
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
        }
    }

    private fun applyRequestedFrameRate(
        builder: CaptureRequestOptions.Builder,
        cameraState: CameraState,
        boundCamera: Camera,
    ) {
        requestedFpsRange(cameraState, boundCamera)?.let {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
        }
    }

    private fun requestedMeteringRegion(
        cameraState: CameraState,
        boundCamera: Camera,
    ): MeteringRectangle? {
        val mode = currentValue(cameraState, ".metering")
        if (mode == null || mode == "Matrix") return null
        val info = Camera2CameraInfo.from(boundCamera.cameraInfo)
        val maxRegions = info.getCameraCharacteristic(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        if (maxRegions <= 0) return null
        val active = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            ?: return null
        val fraction = if (mode == "Spot") 0.14f else 0.52f
        val regionWidth = (active.width() * fraction).roundToInt().coerceAtLeast(1)
        val regionHeight = (active.height() * fraction).roundToInt().coerceAtLeast(1)
        val left = active.centerX() - regionWidth / 2
        val top = active.centerY() - regionHeight / 2
        val region = Rect(
            left.coerceAtLeast(active.left),
            top.coerceAtLeast(active.top),
            (left + regionWidth).coerceAtMost(active.right),
            (top + regionHeight).coerceAtMost(active.bottom),
        )
        return MeteringRectangle(region, MeteringRectangle.METERING_WEIGHT_MAX)
    }

    private fun applyRequestedMetering(
        builder: CaptureRequest.Builder,
        cameraState: CameraState,
        boundCamera: Camera,
    ) {
        requestedMeteringRegion(cameraState, boundCamera)?.let {
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(it))
        }
    }

    private fun applyRequestedMetering(
        builder: CaptureRequestOptions.Builder,
        cameraState: CameraState,
        boundCamera: Camera,
    ) {
        requestedMeteringRegion(cameraState, boundCamera)?.let {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(it))
        }
    }

    private fun stabilizationGraphKey(cameraState: CameraState): String = when {
        resolvedHdrLogMode(cameraState) == "LOG" && !usesNativeLogRecorder(cameraState) -> "Off"
        currentValue(cameraState, ".super_steady") == "On" -> "SuperSteady"
        currentValue(cameraState, ".video_stabilization") == "Standard" -> "On"
        else -> "Off"
    }

    private fun requestedVideoStabilizationMode(
        cameraState: CameraState,
        cameraInfo: androidx.camera.core.CameraInfo,
    ): Int? = requestedVideoStabilizationMode(
        cameraState,
        characteristicsFor(Camera2CameraInfo.from(cameraInfo).cameraId),
    )

    /**
     * Stabilization for this session. When on, PREVIEW_STABILIZATION is preferred where the
     * camera offers it: it stabilizes the preview AND the recording identically, so the diver
     * frames exactly what is recorded (plain EIS crops only the recording), and it is the mode
     * Super Steady builds on. Plain EIS ON is the fallback.
     */
    private fun requestedVideoStabilizationMode(
        cameraState: CameraState,
        chars: CameraCharacteristics,
    ): Int? {
        val supported = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            ?: return null
        if (stabilizationGraphKey(cameraState) == "Off") {
            return CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF.takeIf { it in supported }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION in supported
        ) {
            return CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
        }
        return CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON.takeIf { it in supported }
    }

    private fun requestedVideoStabilizationMode(
        cameraState: CameraState,
        boundCamera: Camera,
    ): Int? = requestedVideoStabilizationMode(cameraState, boundCamera.cameraInfo)

    private fun applyRequestedVideoStabilization(
        builder: CaptureRequest.Builder,
        cameraState: CameraState,
        boundCamera: Camera,
    ) {
        requestedVideoStabilizationMode(cameraState, boundCamera)?.let {
            builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, it)
        }
    }

    private fun applyRequestedVideoStabilization(
        builder: CaptureRequestOptions.Builder,
        cameraState: CameraState,
        boundCamera: Camera,
    ) {
        requestedVideoStabilizationMode(cameraState, boundCamera)?.let {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, it)
        }
    }

    private fun submitNativeRepeatingRequest(cameraState: CameraState, boundCamera: Camera): Boolean {
        val session = cam2Session
        val surfaces = cam2Surfaces
        if (session == null || surfaces.isEmpty()) {
            Log.w(TAG, "Native focus: no session yet, applying via Camera2CameraControl")
            // Session not ready — use CameraX's Camera2CameraControl to set
            // AF_MODE_OFF + focus distance. This goes through CameraX's own
            // pipeline so it won't be overridden.
            try {
                val manualFocusRequest = manualFocusRequestFor(cameraState) ?: return true
                val builder = CaptureRequestOptions.Builder()
                CameraControls.writeFocus(CameraXRequestSink(builder), manualFocusRequest.diopters,
                    disableAf = true, trigger = CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                applyNativeZoom(builder, cameraState, boundCamera)
                manualFocusRequest.vendorLensPosition?.let { lensPosition ->
                    vendorFocusLensPositionKey()?.let { key ->
                        builder.setCaptureRequestOption(key, lensPosition)
                    }
                    vendorFocusLensPosStallKey()?.let { key ->
                        builder.setCaptureRequestOption(key, lensPosition)
                    }
                }
                manualFocusRequest.vendorFocusValue?.let { focusValue ->
                    vendorFocusValueKey()?.let { key ->
                        builder.setCaptureRequestOption(key, focusValue)
                    }
                }
                manualFocusRequest.vendorLensPosition?.let {
                    vendorFocusMapEnabledKey()?.let { key ->
                        builder.setCaptureRequestOption(key, 1.toByte())
                    }
                }
                applyMaximumInformationLogControls(builder, cameraState)
                val cam2Control = Camera2CameraControl.from(boundCamera.cameraControl)
                cam2Control.setCaptureRequestOptions(builder.build())
                DiveLog.d(
                    TAG,
                    "Camera2CameraControl fallback: zoom=${nativeZoomRatio(cameraState, boundCamera)} diopters=${manualFocusRequest.diopters} vendorLensPos=${manualFocusRequest.vendorLensPosition} vendorFocus=${manualFocusRequest.vendorFocusValue}",
                )
            } catch (e: Exception) {
                Log.e(TAG, "Camera2CameraControl fallback failed", e)
                return false
            }
            return true
        }
        try {
            // The cached focus-step builder snapshots the look; a full rebuild means the look
            // may have changed, so the snapshot is dropped and the next focus step re-takes it.
            focusRampBuilder = null
            val builder = session.device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            surfaces.forEach { builder.addTarget(it) }
            builder.set(CaptureRequest.CONTROL_CAPTURE_INTENT, CameraMetadata.CONTROL_CAPTURE_INTENT_PREVIEW)
            // Inherit the running exposure envelope so taking over the session is invisible.
            lastAeFpsRange?.let { builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            lastAntibandingMode?.let { builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, it) }

            // ── Focus ──
            // Autofocus is served from this same request rather than by handing the session
            // back to CameraX. Swapping authority is what made the preview flicker when the
            // dial crossed between AF and the rail: the two requests carry subtly different
            // 3A state, so the HAL re-converges exposure at the moment of the swap even when
            // the focal plane does not move at all.
            val manualFocusRequest = manualFocusRequestFor(cameraState)
            applyNativeZoom(builder, cameraState, boundCamera)
            CameraControls.writeFocus(Camera2RequestSink(builder),
                if (manualFocusRequest == null) afHoldDiopters else manualFocusRequest.diopters,
                disableAf = manualFocusRequest != null || selectedFocusCapability(cameraState)?.supportsManualFocus == false,
                trigger = CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            if (manualFocusRequest != null) {
                applyNativeFocusRequest(builder, cameraState, manualFocusRequest, session.device.id)
            }

            populateSessionLook(builder, cameraState, boundCamera)

            session.setRepeatingRequest(builder.build(), sessionCaptureCallback, cameraRequestHandler)
            // Gated, and the capability lookup moved INSIDE the guard: composing this line cost
            // three more full catalog builds (selectedFocusCapability, selectedLensValue,
            // nativeZoomRatio) on a path that runs on every focus step. The arguments to a
            // Log.d are evaluated whether or not the line is ever written.
            if (Log.isLoggable(TAG, Log.DEBUG)) {
                val capability = selectedFocusCapability(cameraState)
                DiveLog.d(
                    TAG,
                    "Native focus applied: af=${if (manualFocusRequest == null) "auto" else "manual"} lens=${selectedLensValue(cameraState)} sessionCameraId=${session.device.id} zoom=${nativeZoomRatio(cameraState, boundCamera)} diopters=${manualFocusRequest?.diopters} minFocusDist=${capability?.minFocusDistance} transport=${capability?.transport} vendorLensPos=${manualFocusRequest?.vendorLensPosition} (norm=${manualFocusRequest?.normalizedFocus})",
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Native focus FAILED: ${e.message}", e)
            // A dead (evicted) session must not be held: clearing it routes the next apply
            // through the Camera2CameraControl fallback — which works on the reopened
            // CameraX camera — and the fresh session recaptures on its first frame.
            cam2Session = null
            cam2Surfaces = emptyList()
            return false
        }
        return true
    }

    private fun refreshBoundCameraCapabilities(boundCamera: Camera) {
        val cameraInfo = Camera2CameraInfo.from(boundCamera.cameraInfo)
        maximumInformationRequestModes = if (boundHdrLogMode == "LOG" ||
            resolvedHdrLogMode(latestState) == "LOG"
        ) {
            VideoDynamicRangePolicy.maximumInformationRequestModes(
                availableNoiseReductionModes = cameraInfo.getCameraCharacteristic(
                    CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                ),
                availableEdgeModes = cameraInfo.getCameraCharacteristic(
                    CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
                ),
                availableVideoStabilizationModes = cameraInfo.getCameraCharacteristic(
                    CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES,
                ),
            ).also { modes ->
                DiveLog.i(
                    TAG,
                    "Log information-preserving request modes: nr=${modes.noiseReductionMode} " +
                        "edge=${modes.edgeMode} eis=${modes.videoStabilizationMode}",
                )
            }
        } else {
            MaximumInformationRequestModes()
        }
        val focusCapability = selectedFocusCapability(latestState)
        if (focusCapability != null) {
            deviceMinFocusDistance = focusCapability.minFocusDistance
        } else {
            deviceMinFocusDistance = cameraInfo.getCameraCharacteristic(
                CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE,
            ) ?: 0f
        }
        // Re-probe after every successful lens/session bind. Recorder qualities and high-speed
        // ranges are camera-specific, so a list captured from the previous lens is invalid.
        reportCameraCapabilities()
    }

    /**
     * Auto Shutter is a one-touch neutral-slate calibration: Samsung AWB keeps metering during
     * preview, the physical shutter locks its converged solution, and CameraX carries that lock
     * on both repeating and single capture requests. Auto Continuous bypasses this entirely.
     */
    private fun withShutterWhiteBalance(action: () -> Unit) {
        val wbValue = currentValue(latestState, ".white_balance")
        if (!CameraCatalog.isWhiteBalanceAutoShutter(wbValue)) {
            action()
            return
        }
        if (preparedRecorder.config?.nativeLog == true) {
            if (shutterAwbLockInFlight) return
            val id = checkNotNull(preparedRecorder.config).cameraId
            val available = context.getSystemService(CameraManager::class.java)
                .getCameraCharacteristics(id).get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true
            if (!available) { action(); return }
            val generation = ++shutterAwbLockGeneration
            shutterAwbLockInFlight = true
            shutterAwbLockActive = true
            nativeLogAwbAction = {
                nativeLogAwbAction = null
                if (generation == shutterAwbLockGeneration && shutterAwbLockInFlight) {
                    shutterAwbLockInFlight = false
                    action()
                }
            }
            preparedRecorder.update(preparedControls(id))
            cameraRequestHandler.postDelayed({
                if (generation == shutterAwbLockGeneration) nativeLogAwbAction?.invoke()
            }, WB_SHUTTER_LOCK_TIMEOUT_MS)
            return
        }
        val boundCamera = camera
        if (boundCamera == null) {
            action()
            return
        }
        val lockAvailable = runCatching {
            Camera2CameraInfo.from(boundCamera.cameraInfo).getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE,
            ) == true
        }.getOrDefault(false)
        if (!lockAvailable) {
            // Honest fallback: capture with continuous Samsung AWB. Inventing a manual gain
            // from an unsupported lock would imply a calibration the hardware never confirmed.
            Log.w(TAG, "Auto Shutter requested, but CONTROL_AWB_LOCK is unavailable")
            action()
            return
        }
        // A second physical event while the first lock is being acknowledged must not create a
        // second photo/recording start. The original event completes or times out exactly once.
        if (shutterAwbLockInFlight) return

        val generation = ++shutterAwbLockGeneration
        shutterAwbLockInFlight = true
        shutterAwbLockActive = true
        // Direct-session users get the lock now; Camera2CameraControl below makes the same key
        // part of every CameraX repeating AND one-shot request, including ImageCapture.
        lastAppliedSessionSignature = null
        applySessionState(latestState, force = true)

        fun continueOnce(source: String) {
            if (generation != shutterAwbLockGeneration || !shutterAwbLockInFlight) return
            shutterAwbLockInFlight = false
            DiveLog.d(TAG, "Auto Shutter AWB locked ($source)")
            action()
        }

        try {
            val options = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                .build()
            val future = Camera2CameraControl.from(boundCamera.cameraControl)
                .addCaptureRequestOptions(options)
            future.addListener(
                {
                    val source = runCatching { future.get(); "result" }
                        .getOrElse { error ->
                            Log.w(TAG, "AWB lock acknowledgement failed: ${error.message}")
                            "fallback"
                        }
                    continueOnce(source)
                },
                ContextCompat.getMainExecutor(context),
            )
        } catch (error: Exception) {
            Log.w(TAG, "AWB lock request failed: ${error.message}")
            continueOnce("fallback")
        }
        cameraRequestHandler.postDelayed(
            { continueOnce("timeout") },
            WB_SHUTTER_LOCK_TIMEOUT_MS,
        )
    }

    private fun releaseShutterWhiteBalance() {
        if (!shutterAwbLockActive && !shutterAwbLockInFlight) return
        shutterAwbLockGeneration++
        shutterAwbLockInFlight = false
        shutterAwbLockActive = false
        nativeLogAwbAction = null
        if (preparedRecorder.config?.nativeLog == true) {
            preparedRecorder.config?.cameraId?.let { preparedRecorder.update(preparedControls(it)) }
            return
        }
        val boundCamera = camera ?: return
        try {
            val options = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, false)
                .build()
            Camera2CameraControl.from(boundCamera.cameraControl).addCaptureRequestOptions(options)
        } catch (error: Exception) {
            Log.w(TAG, "AWB unlock request failed: ${error.message}")
        }
        lastAppliedSessionSignature = null
        applySessionState(latestState, force = true)
    }

    private fun capturePhoto() {
        if (cameraNeedsCooling()) return
        // Like the video shutter, wait out a lens or graph change still coalescing: its rebind
        // closes the outgoing camera under the capture ("Camera is closed") and the shot is lost.
        // Stopping a panorama or cancelling an Expert sequence never waits, and a self-timer starts
        // its countdown at once: only its shot waits, when the countdown ends.
        val awaitGraph = !panoramaCaptureActive && expertSequenceKind == null && (currentValue(latestState, ".timer")?.removeSuffix("s")?.toLongOrNull() ?: 0L) <= 0L
        if (prepareDeferredCaptureGraph(awaitGraphTransition = awaitGraph) { capturePhoto() }) return
        if (latestState.activeMode == com.mobiledivecontrol.core.CameraModeId.Panorama) {
            if (pendingPanoramaReview != null || latestState.panoramaReviewAvailable) {
                Toast.makeText(context, "Choose Save or Delete", Toast.LENGTH_SHORT).show()
                return
            }
            if (panoramaCaptureActive) {
                // Samsung's engine owns frame sufficiency. Stop always means stop; the old
                // custom two-frame gate produced the non-native "incomplete panorama" failure.
                finishPanoramaCapture()
            } else {
                startPanoramaCapture()
            }
            return
        }
        val requestedMode = latestState.activeMode
        val delayMs = currentValue(latestState, ".timer")
            ?.removeSuffix("s")
            ?.toLongOrNull()
            ?.times(1_000L)
            ?: 0L
        if (delayMs > 0L) {
            val generation = ++photoTimerGeneration
            val deadline = SystemClock.elapsedRealtime() + delayMs
            val tick = object : Runnable {
                override fun run() {
                    if (generation != photoTimerGeneration || latestState.activeMode != requestedMode) return
                    val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                    PhotoTimerState.remainingSeconds.intValue = ((remaining + 999) / 1000).toInt()
                    if (remaining == 0L) {
                        if (!prepareDeferredCaptureGraph(awaitGraphTransition = true) { beginPhotoCapture() }) beginPhotoCapture()
                    }
                    else cameraRequestHandler.postDelayed(this, minOf(remaining, 100L))
                }
            }
            tick.run()
        } else {
            photoTimerGeneration++
            PhotoTimerState.remainingSeconds.intValue = 0
            beginPhotoCapture()
        }
    }

    private fun startPanoramaCapture() {
        if (panoramaReviewPreparing) return
        if (imageAnalysis == null) {
            Log.w(TAG, "Panorama requested without ImageAnalysis; rebinding")
            bindCamera(force = true)
        }
        val engine = samsungPanoramaEngine
        if (imageAnalysis == null || engine == null) {
            prepareSamsungPanoramaEngine()
            PanoramaCaptureState.message.value = "Preparing Samsung panorama"
            Toast.makeText(context, "Panorama camera is not ready", Toast.LENGTH_SHORT).show()
            return
        }
        panoramaGeneration++
        panoramaLiveThumbnailGeneration++
        samsungPanoramaAcceptedFrames = 0
        panoramaPreviewExecutor.execute {
            panoramaLiveWorkingBitmap?.recycle()
            panoramaLiveWorkingBitmap = null
            panoramaLiveWorkingDirection = null
            panoramaLiveWorkingSweepRadians = null
        }
        // Clear remnants from the retired Kotlin compositor. Samsung's engine owns every frame in
        // this session and never persists per-frame bitmaps or RGBA files.
        panoramaFrames.forEach { frame -> runCatching { frame.file.delete() } }
        panoramaFrames.clear()
        panoramaPreviewFrames.forEach { frame -> runCatching { frame.bitmap.recycle() } }
        panoramaPreviewFrames.clear()
        panoramaCaptureDirectory?.let { directory -> runCatching { directory.deleteRecursively() } }
        panoramaCaptureDirectory = null
        val idleReferenceFrame = PanoramaCaptureState.referenceFrame.value
        val oldLiveThumbnail = PanoramaCaptureState.liveThumbnail.value
        PanoramaCaptureState.reset()
        PanoramaCaptureState.referenceFrame.value = idleReferenceFrame
        oldLiveThumbnail?.let { frame ->
            cameraRequestHandler.postDelayed({ runCatching { frame.recycle() } }, 500L)
        }
        panoramaCaptureActive = true
        panoramaCaptureInFlight = false
        panoramaFrameRequestClaimed = false
        panoramaFinishPending = false
        panoramaLastSensorTimestampNs = 0L
        panoramaSweepRadians = 0f
        panoramaLastLivePreviewRadians = 0f
        panoramaCrossAxisRadians = 0f
        panoramaLastCapturedRadians = 0f
        panoramaReverseRadians = 0f
        panoramaBaselineElevationRadians = null
        panoramaLastMeaningfulMotionAtMs = SystemClock.elapsedRealtime()
        panoramaLastAnnouncementAtMs = 0L
        panoramaLastAnnouncement = ""
        // Samsung Panorama always determines the sweep from the user's first deliberate motion.
        panoramaDirectionPending = true
        panoramaDirection = "Auto"
        panoramaGuideDisplayRotation = previewView?.display?.rotation ?: 1
        panoramaCaptureDisplayRotation = panoramaGuideDisplayRotation
        panoramaDirectionProbeRightRadians = 0f
        panoramaDirectionProbeUpRadians = 0f
        panoramaMetadataSnapshot = captureMetadataSnapshot()
        panoramaCaptureProfile = PanoramaDynamicRangeProfile.fromSetting(
            resolvedHdrLogMode(latestState),
        )
        PanoramaCaptureState.active.value = true
        PanoramaCaptureState.finalizing.value = false
        PanoramaCaptureState.progress.value = 0f
        PanoramaCaptureState.frameCount.value = 0
        PanoramaCaptureState.movingTooFast.value = false
        PanoramaCaptureState.crossAxisRadians.value = 0f
        PanoramaCaptureState.direction.value = panoramaDirection
        PanoramaCaptureState.directionLocked.value = !panoramaDirectionPending
        setPanoramaGuidance("")
        playPanoramaActionSound(MediaActionSound.SHUTTER_CLICK)
        setPanoramaCaptureLocks(true)
        // Samsung Interface registers its own gyro listener at the native 10 ms period.
        // The retired guidance estimator must not race Samsung's direction/scan decisions.
        panoramaGravityRegistered = false
        panoramaSensorRegistered = false
        DiveLog.i(
            TAG,
            "Samsung panorama started: direction=$panoramaDirection gyro=Samsung " +
                "displayFallback=$panoramaGuideDisplayRotation",
        )
        runCatching(engine::start).onFailure { error ->
            Log.e(TAG, "Samsung panorama start failed", error)
            failSamsungPanorama("Samsung panorama could not start")
        }
    }

    private fun takePanoramaFrame() {
        if (!panoramaCaptureActive || panoramaCaptureInFlight) return
        if (imageAnalysis == null) {
            cancelPanoramaCapture("Panorama camera stopped")
            return
        }
        if (panoramaFrames.size >= PANORAMA_MAX_FRAMES) {
            finishPanoramaCapture()
            return
        }
        synchronized(panoramaFrameRequestLock) {
            panoramaRequestedRadians = panoramaSweepRadians
            panoramaFrameRequestClaimed = false
            panoramaCaptureInFlight = true
        }
    }

    /** Claims one frame from CameraX's repeating RGBA stream without interrupting Preview. */
    private fun claimPanoramaAnalysisFrame(): Pair<Int, Float>? =
        synchronized(panoramaFrameRequestLock) {
            if (!panoramaCaptureActive || !panoramaCaptureInFlight || panoramaFrameRequestClaimed) {
                null
            } else {
                panoramaFrameRequestClaimed = true
                panoramaGeneration to panoramaRequestedRadians
            }
        }

    /**
     * Persists the selected RGBA buffer without encoding it. JPEG compression previously kept the
     * capture claim open for about two seconds per keyframe, leaving only six widely separated
     * frames in a normal sweep. A packed raw write maintains the 10-degree cadence while Preview
     * continues on its independent surface.
     */
    private fun persistPanoramaAnalysisFrame(
        image: androidx.camera.core.ImageProxy,
        generation: Int,
        requestedRadians: Float,
    ) {
        if (generation != panoramaGeneration) {
            synchronized(panoramaFrameRequestLock) {
                panoramaCaptureInFlight = false
                panoramaFrameRequestClaimed = false
            }
            return
        }
        val directory = panoramaCaptureDirectory
        if (directory == null) {
            synchronized(panoramaFrameRequestLock) {
                panoramaCaptureInFlight = false
                panoramaFrameRequestClaimed = false
            }
            handlePanoramaFrameFailure("Panorama workspace is unavailable")
            return
        }
        val plane = image.planes.firstOrNull()
        val crop = panoramaImageCrop(image)
        val file = File(directory, "frame-${System.nanoTime()}.rgba")
        val frameSharpness = centreSharpness(image).coerceAtLeast(0.0)
        val frameIso = lastAeSensitivity
        val frameExposureNs = lastAeExposureNs
        val previewBitmap = runCatching {
            decodePanoramaSampledFrame(
                image,
                480,
                panoramaCaptureProfile,
                panoramaCaptureDisplayRotation,
            )
        }
            .onFailure { error -> Log.w(TAG, "Could not build panorama live keyframe", error) }
            .getOrNull()
        val stored = runCatching {
            if (image.format == android.graphics.ImageFormat.YUV_420_888) {
                val bitmap = image.toBitmap()
                try {
                    check(bitmap.width == crop.width && bitmap.height == crop.height) { "Unexpected panorama crop" }
                    val packed = java.nio.ByteBuffer.allocateDirect(bitmap.byteCount)
                    bitmap.copyPixelsToBuffer(packed)
                    packed.flip()
                    FileOutputStream(file).channel.use { channel -> while (packed.hasRemaining()) channel.write(packed) }
                } finally { bitmap.recycle() }
            } else {
                require(plane != null && plane.pixelStride == 4) {
                    "Panorama analysis stream is not RGBA"
                }
                val packedRowBytes = crop.width * 4
                val requiredBufferBytes =
                    (crop.top + crop.height - 1) * plane.rowStride +
                        crop.left * plane.pixelStride + packedRowBytes
                val source = plane.buffer.duplicate().apply { rewind() }
                require(requiredBufferBytes <= source.limit()) { "Incomplete panorama analysis buffer" }
                FileOutputStream(file).channel.use { channel ->
                    if (crop.left == 0 && crop.top == 0 &&
                        crop.width == image.width && crop.height == image.height &&
                        plane.rowStride == packedRowBytes
                    ) {
                        source.limit(packedRowBytes * crop.height)
                        while (source.hasRemaining()) channel.write(source)
                    } else {
                        for (rowIndex in 0 until crop.height) {
                            val rowStart = (crop.top + rowIndex) * plane.rowStride +
                                crop.left * plane.pixelStride
                            val row = source.duplicate().apply {
                                position(rowStart)
                                limit(rowStart + packedRowBytes)
                            }.slice()
                            while (row.hasRemaining()) channel.write(row)
                        }
                    }
                }
            }
            StoredPanoramaFrame(
                file = file,
                sweepRadians = requestedRadians,
                rawWidth = crop.width,
                rawHeight = crop.height,
                rotationDegrees = image.imageInfo.rotationDegrees,
                maximumWidth = PANORAMA_STORED_FRAME_SIZE.width,
                maximumHeight = PANORAMA_STORED_FRAME_SIZE.height,
                sensitivityIso = frameIso,
                exposureTimeNs = frameExposureNs,
                sharpness = frameSharpness,
                physicalDisplayRotation = panoramaCaptureDisplayRotation,
            )
        }
        cameraRequestHandler.post {
            synchronized(panoramaFrameRequestLock) {
                panoramaCaptureInFlight = false
                panoramaFrameRequestClaimed = false
            }
            if (generation != panoramaGeneration) {
                file.delete()
                previewBitmap?.recycle()
                return@post
            }
            stored.onSuccess { frame ->
                panoramaFrames += frame
                previewBitmap?.let { preview ->
                    panoramaPreviewFrames += CapturedPanoramaFrame(
                        bitmap = preview,
                        sweepRadians = requestedRadians,
                        physicalDisplayRotation = panoramaCaptureDisplayRotation,
                    )
                }
                panoramaLastCapturedRadians = requestedRadians
                PanoramaCaptureState.frameCount.value = panoramaFrames.size
                PanoramaCaptureState.canStop.value = panoramaFrames.size >= 2
                if (previewBitmap != null) updatePanoramaLiveThumbnail(generation)
                if (PanoramaCaptureState.directionLocked.value) queuePanoramaComposition()
                DiveLog.d(
                    TAG,
                    "Panorama stream frame ${panoramaFrames.size}: " +
                        "${frame.rawWidth}x${frame.rawHeight} raw=${file.length()} " +
                        "sweep=$requestedRadians iso=${frame.sensitivityIso} " +
                        "expNs=${frame.exposureTimeNs} sharp=${frame.sharpness} " +
                        "cameraRotation=${frame.rotationDegrees} " +
                        "physicalRotation=${frame.physicalDisplayRotation}",
                )
                when {
                    panoramaFinishPending -> finalizePanoramaFrames()
                    panoramaSweepRadians >= panoramaTargetRadians(
                        direction = panoramaDirection,
                        wideAngle = boundLensValue == "0.6x",
                    ) -> finishPanoramaCapture()
                    panoramaSweepRadians - panoramaLastCapturedRadians >= PANORAMA_FRAME_STEP_RADIANS ->
                        takePanoramaFrame()
                }
            }.onFailure { error ->
                file.delete()
                previewBitmap?.recycle()
                Log.e(TAG, "Could not persist panorama keyframe", error)
                handlePanoramaFrameFailure("Could not store panorama frame")
            }
        }
    }

    private fun handlePanoramaFrameFailure(message: String) {
        if (panoramaFrames.isEmpty()) {
            cancelPanoramaCapture(message)
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        } else if (panoramaFinishPending) {
            finalizePanoramaFrames()
        } else {
            PanoramaCaptureState.message.value = "Move slowly"
        }
    }

    private fun finishPanoramaCapture() {
        if (!panoramaCaptureActive) return
        val engine = samsungPanoramaEngine ?: run {
            failSamsungPanorama("Panorama camera stopped")
            return
        }
        panoramaCaptureActive = false
        panoramaReviewPreparing = true
        deferredPanoramaReviewAction = null
        panoramaLiveThumbnailGeneration++
        playPanoramaActionSound(MediaActionSound.STOP_VIDEO_RECORDING)
        setPanoramaCaptureLocks(false)
        cameraRequestHandler.removeCallbacks(panoramaProcessTimeoutRunnable)
        unregisterPanoramaSensor()
        PanoramaCaptureState.movingTooFast.value = false
        setPanoramaGuidance("")
        val stoppedAt = SystemClock.elapsedRealtime()
        samsungPanoramaStopRequestedAtMs = stoppedAt
        panoramaExecutor.execute {
            runCatching(engine::stop).onSuccess { hasResult ->
                if (!hasResult) cameraRequestHandler.post { cancelPanoramaCapture("") }
            }.onFailure { error ->
                Log.e(TAG, "Samsung panorama stop failed", error)
                cameraRequestHandler.post {
                    failSamsungPanorama("Panorama could not be completed")
                }
            }
        }
        DiveLog.i(TAG, "Samsung panorama stop requested at $stoppedAt")
    }

    private fun queuePanoramaComposition(): PanoramaWork {
        val work = panoramaWork
        val frames = panoramaFrames.map { it.copy(physicalDisplayRotation = panoramaCaptureDisplayRotation) }
        if (frames.isEmpty()) return work
        val direction = panoramaBitmapDirection(panoramaDirection, panoramaCaptureDisplayRotation, panoramaGuideDisplayRotation)
        val fov = Math.toRadians(horizontalFovDegrees()).toFloat()
        val cross = panoramaTargetCrossPixels(frames.first().rawWidth, frames.first().rawHeight,
            if (boundLensValue == "0.6x") 1808 else 1728, direction, panoramaCaptureDisplayRotation)
        val profile = panoramaCaptureProfile
        panoramaExecutor.execute {
            if (work.failure == null) runCatching {
                val stitcher = work.stitcher ?: PanoramaBitmapStitcher.Incremental(direction, fov, cross, profile)
                    .also { work.stitcher = it }
                for (index in stitcher.frameCount until frames.size) {
                    val started = SystemClock.elapsedRealtime()
                    stitcher.append(frames[index])
                    // The full-resolution mosaic now owns these pixels; release disk space as we go.
                    frames[index].file.delete()
                    DiveLog.i(TAG, "Panorama composed frame=${index + 1} ms=${SystemClock.elapsedRealtime() - started}")
                }
            }.onFailure { work.failure = it; Log.e(TAG, "Panorama incremental composition failed", it) }
        }
        return work
    }

    private fun finalizePanoramaFrames() {
        panoramaFinishPending = false
        panoramaDirectionPending = false
        panoramaCaptureInFlight = false
        panoramaFrameRequestClaimed = false
        val work = queuePanoramaComposition()
        val frames = panoramaFrames.toList()
        panoramaFrames.clear()
        val previews = panoramaPreviewFrames.toList()
        panoramaPreviewFrames.clear()
        // Detach ownership before allowing another capture, a lens change, or camera teardown.
        val directory = panoramaCaptureDirectory
        panoramaCaptureDirectory = null
        val metadata = panoramaMetadataSnapshot
        panoramaMetadataSnapshot = null
        val location = latestState.recordingSaveLocation
        val name = "DiveControl_Panorama_${System.currentTimeMillis()}.jpg"
        val stoppedAt = SystemClock.elapsedRealtime()
        panoramaPreviewExecutor.execute {
            panoramaLiveWorkingBitmap?.recycle()
            panoramaLiveWorkingBitmap = null
            panoramaLiveWorkingDirection = null
            panoramaLiveWorkingSweepRadians = null
            previews.forEach { runCatching { it.bitmap.recycle() } }
        }
        panoramaExecutor.execute {
            val result = runCatching {
                work.failure?.let { throw it }
                val stitched = checkNotNull(work.stitcher) { "No panorama frames" }.finish()
                try {
                    stagePanoramaReview(stitched, name, location, metadata)
                } finally { stitched.recycle() }
            }
            work.stitcher?.close()
            frames.forEach { runCatching { it.file.delete() } }
            directory?.let { runCatching { it.deleteRecursively() } }
            cameraRequestHandler.post {
                panoramaReviewPreparing = false
                result.onSuccess { review ->
                    pendingPanoramaReview = review
                    val deferredAction = deferredPanoramaReviewAction
                    deferredPanoramaReviewAction = null
                    if (deferredAction == null) {
                        val immediate = PanoramaCaptureState.reviewBitmap.value
                        PanoramaCaptureState.reviewBitmap.value = review.previewBitmap
                        if (immediate !== review.previewBitmap) immediate?.let { bitmap ->
                            cameraRequestHandler.postDelayed({ runCatching { bitmap.recycle() } }, 500L)
                        }
                    } else {
                        when (deferredAction) {
                            DeferredPanoramaReviewAction.Save -> savePendingPanorama()
                            DeferredPanoramaReviewAction.Delete -> discardPendingPanoramaReview(deleteFile = true)
                        }
                    }
                    DiveLog.i(TAG, "Panorama full-resolution review ready: frames=${frames.size} backgroundMs=${SystemClock.elapsedRealtime() - stoppedAt}")
                }.onFailure { error ->
                    val reviewWasStillVisible = deferredPanoramaReviewAction == null
                    deferredPanoramaReviewAction = null
                    if (reviewWasStillVisible) {
                        clearImmediatePanoramaReview()
                        onCameraCommand?.invoke(CameraCommand.DeletePanorama)
                    }
                    Log.e(TAG, "Panorama review failed", error)
                    Toast.makeText(context, "Panorama could not be prepared: ${error.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Builds Samsung's continuously accumulated miniature from captured keyframes. */
    private fun updatePanoramaLiveThumbnail(generation: Int) {
        val horizontalFovRadians = Math.toRadians(horizontalFovDegrees()).toFloat()
        val previewGeneration = ++panoramaLiveThumbnailGeneration
        val direction = panoramaBitmapDirection(
            guideDirection = panoramaDirection,
            physicalDisplayRotation = panoramaCaptureDisplayRotation,
            guideDisplayRotation = panoramaGuideDisplayRotation,
        )
        val portraitFrame = panoramaCaptureDisplayRotation == 0 ||
            panoramaCaptureDisplayRotation == 2
        val frame = panoramaPreviewFrames.lastOrNull() ?: return
        val directionSeedFrames = panoramaPreviewFrames.toList()
        panoramaPreviewExecutor.execute {
            val thumbnail = runCatching {
                if (panoramaLiveWorkingDirection != direction) {
                    panoramaLiveWorkingBitmap?.recycle()
                    panoramaLiveWorkingBitmap = PanoramaLiveThumbnailBuilder.build(
                        directionSeedFrames,
                        direction,
                        portraitFrame,
                        horizontalFovRadians,
                    )
                    panoramaLiveWorkingSweepRadians = directionSeedFrames.last().sweepRadians
                    panoramaLiveWorkingDirection = direction
                } else if (
                    panoramaLiveWorkingSweepRadians != null &&
                    frame.sweepRadians <= panoramaLiveWorkingSweepRadians!! + 0.001f
                ) {
                    // A continuously sampled preview frame may already be newer than this
                    // asynchronously persisted save keyframe. Never append an older view again.
                    panoramaLiveWorkingBitmap
                } else {
                    val next = PanoramaLiveThumbnailBuilder.append(
                        existing = panoramaLiveWorkingBitmap,
                        frame = frame,
                        direction = direction,
                        previousSweepRadians = panoramaLiveWorkingSweepRadians,
                        portraitFrame = portraitFrame,
                        horizontalFovRadians = horizontalFovRadians,
                    )
                    if (panoramaLiveWorkingBitmap !== next) panoramaLiveWorkingBitmap?.recycle()
                    panoramaLiveWorkingBitmap = next
                    panoramaLiveWorkingSweepRadians = frame.sweepRadians
                }
                panoramaLiveWorkingBitmap
                    ?.copy(Bitmap.Config.ARGB_8888, false)
                    ?.let { physical ->
                        rotatePanoramaBitmapBetweenDisplays(
                            source = physical,
                            sourceDisplayRotation = panoramaCaptureDisplayRotation,
                            targetDisplayRotation = panoramaGuideDisplayRotation,
                        )
                    }
            }.getOrNull()
            cameraRequestHandler.post {
                if (thumbnail == null ||
                    generation != panoramaGeneration ||
                    previewGeneration != panoramaLiveThumbnailGeneration
                ) {
                    thumbnail?.recycle()
                    return@post
                }
                val previous = PanoramaCaptureState.liveThumbnail.value
                PanoramaCaptureState.liveThumbnail.value = thumbnail
                previous?.takeUnless { it === thumbnail }?.let { bitmap ->
                    cameraRequestHandler.postDelayed({ runCatching { bitmap.recycle() } }, 500L)
                }
            }
        }
    }

    /**
     * Feeds the on-screen stitch at camera cadence without adding frames to the full-resolution
     * save set. Samsung's guide updates continuously; limiting this path to ten-degree keyframes
     * made DiveControl's strip appear static and then jump. The sampled 264 px frame keeps this
     * work small, and all bitmap composition remains on the dedicated preview executor.
     */
    private fun updatePanoramaContinuousThumbnail(
        generation: Int,
        bitmap: Bitmap,
        sweepRadians: Float,
    ) {
        val horizontalFovRadians = Math.toRadians(horizontalFovDegrees()).toFloat()
        val previewGeneration = ++panoramaLiveThumbnailGeneration
        val direction = panoramaBitmapDirection(
            guideDirection = panoramaDirection,
            physicalDisplayRotation = panoramaCaptureDisplayRotation,
            guideDisplayRotation = panoramaGuideDisplayRotation,
        )
        val portraitFrame = panoramaCaptureDisplayRotation == 0 ||
            panoramaCaptureDisplayRotation == 2
        val frame = CapturedPanoramaFrame(
            bitmap = bitmap,
            sweepRadians = sweepRadians,
            physicalDisplayRotation = panoramaCaptureDisplayRotation,
        )
        panoramaPreviewExecutor.execute {
            val thumbnail = runCatching {
                val previous = panoramaLiveWorkingBitmap
                if (panoramaLiveWorkingDirection == direction &&
                    panoramaLiveWorkingSweepRadians?.let { sweepRadians <= it } == true
                ) {
                    bitmap.recycle()
                    return@execute
                }
                val next = if (panoramaLiveWorkingDirection != direction) {
                    // The shutter keyframe was collected while direction was still Auto. Reuse
                    // that miniature as the zero-degree seed, including when the selected guide
                    // rotates into a vertical lane.
                    val seedFrames = buildList {
                        previous?.let {
                            add(
                                CapturedPanoramaFrame(
                                    bitmap = it,
                                    sweepRadians = 0f,
                                    physicalDisplayRotation = panoramaCaptureDisplayRotation,
                                ),
                            )
                        }
                        add(frame)
                    }
                    PanoramaLiveThumbnailBuilder.build(seedFrames, direction, portraitFrame, horizontalFovRadians)
                } else {
                    PanoramaLiveThumbnailBuilder.append(
                        existing = previous,
                        frame = frame,
                        direction = direction,
                        previousSweepRadians = panoramaLiveWorkingSweepRadians,
                        portraitFrame = portraitFrame,
                        horizontalFovRadians = horizontalFovRadians,
                    )
                }
                if (previous !== next) previous?.recycle()
                panoramaLiveWorkingBitmap = next
                panoramaLiveWorkingSweepRadians = sweepRadians
                panoramaLiveWorkingDirection = direction
                next?.copy(Bitmap.Config.ARGB_8888, false)?.let { physical ->
                    rotatePanoramaBitmapBetweenDisplays(
                        source = physical,
                        sourceDisplayRotation = panoramaCaptureDisplayRotation,
                        targetDisplayRotation = panoramaGuideDisplayRotation,
                    )
                }
            }
                .onFailure { error -> Log.w(TAG, "Could not compose live panorama strip", error) }
                .getOrNull()
            bitmap.recycle()
            cameraRequestHandler.post {
                if (thumbnail == null ||
                    generation != panoramaGeneration ||
                    previewGeneration != panoramaLiveThumbnailGeneration
                ) {
                    thumbnail?.recycle()
                    return@post
                }
                val previous = PanoramaCaptureState.liveThumbnail.value
                PanoramaCaptureState.liveThumbnail.value = thumbnail
                previous?.takeUnless { it === thumbnail }?.let { old ->
                    cameraRequestHandler.postDelayed({ runCatching { old.recycle() } }, 500L)
                }
            }
        }
    }

    private fun cancelPanoramaCapture(message: String) {
        val cancelSamsungCapture = panoramaCaptureActive || panoramaReviewPreparing
        if (cancelSamsungCapture) {
            panoramaExecutor.execute { samsungPanoramaEngine?.cancel() }
        }
        val cancelledWork = panoramaWork
        panoramaExecutor.execute { cancelledWork.stitcher?.close() }
        cameraRequestHandler.removeCallbacks(panoramaProcessTimeoutRunnable)
        panoramaGeneration++
        panoramaLiveThumbnailGeneration++
        panoramaCaptureActive = false
        panoramaReviewPreparing = false
        deferredPanoramaReviewAction = null
        panoramaCaptureInFlight = false
        panoramaFrameRequestClaimed = false
        panoramaFinishPending = false
        panoramaDirectionPending = false
        unregisterPanoramaSensor()
        val framesToDelete = panoramaFrames.toList()
        panoramaFrames.clear()
        val framesToRecycle = panoramaPreviewFrames.toList()
        panoramaPreviewFrames.clear()
        val directoryToDelete = panoramaCaptureDirectory
        panoramaCaptureDirectory = null
        panoramaMetadataSnapshot = null
        panoramaCaptureProfile = PanoramaDynamicRangeProfile.Off
        panoramaCrossAxisRadians = 0f
        panoramaLastLivePreviewRadians = 0f
        panoramaReverseRadians = 0f
        panoramaBaselineElevationRadians = null
        val oldReferenceFrame = PanoramaCaptureState.referenceFrame.value
        val oldLiveThumbnail = PanoramaCaptureState.liveThumbnail.value
        PanoramaCaptureState.reset()
        oldReferenceFrame?.let { frame ->
            cameraRequestHandler.postDelayed({ runCatching { frame.recycle() } }, 500L)
        }
        oldLiveThumbnail?.let { frame ->
            cameraRequestHandler.postDelayed({ runCatching { frame.recycle() } }, 500L)
        }
        panoramaPreviewExecutor.execute {
            panoramaLiveWorkingBitmap?.recycle()
            panoramaLiveWorkingBitmap = null
            panoramaLiveWorkingDirection = null
            panoramaLiveWorkingSweepRadians = null
            framesToRecycle.forEach { frame -> runCatching { frame.bitmap.recycle() } }
            framesToDelete.forEach { frame -> runCatching { frame.file.delete() } }
            directoryToDelete?.let { directory -> runCatching { directory.deleteRecursively() } }
        }
        if (message.isNotBlank()) PanoramaCaptureState.message.value = message
        setPanoramaCaptureLocks(false)
    }

    private fun unregisterPanoramaSensor() {
        if (!panoramaSensorRegistered) return
        sensorManager.unregisterListener(panoramaMotionListener)
        panoramaSensorRegistered = false
        panoramaGravityRegistered = false
        panoramaLastSensorTimestampNs = 0L
    }

    private fun setPanoramaGuidance(message: String) {
        PanoramaCaptureState.message.value = message
        if (message.isBlank()) return
        val now = SystemClock.elapsedRealtime()
        if (message == panoramaLastAnnouncement && now - panoramaLastAnnouncementAtMs < 1_500L) return
        if (now - panoramaLastAnnouncementAtMs < 650L) return
        panoramaLastAnnouncement = message
        panoramaLastAnnouncementAtMs = now
        previewView?.announceForAccessibility(message)
    }

    /**
     * Keep colour continuous across the sweep, but deliberately leave AE live. Locking both at
     * the first keyframe was the source of clipped windows/highlights later in the panorama.
     */
    private fun setPanoramaCaptureLocks(locked: Boolean) {
        val boundCamera = camera ?: return
        runCatching {
            val options = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, false)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, locked)
                .build()
            Camera2CameraControl.from(boundCamera.cameraControl).addCaptureRequestOptions(options)
        }.onFailure { error ->
            Log.w(TAG, "Could not update panorama exposure/colour locks", error)
        }
        if (!locked) {
            lastAppliedSessionSignature = null
            applySessionState(latestState, force = true)
        }
    }

    /** Copies a selected RGBA analysis frame; unlike ImageCapture this never changes the request. */
    private fun decodePanoramaAnalysisFrame(image: androidx.camera.core.ImageProxy): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val crop = panoramaImageCrop(image)
        var decoded = Bitmap.createBitmap(crop.width, crop.height, Bitmap.Config.ARGB_8888)
        val packedRowBytes = crop.width * 4
        if (crop.left == 0 && crop.top == 0 &&
            crop.width == image.width && crop.height == image.height &&
            plane.pixelStride == 4 && plane.rowStride == packedRowBytes
        ) {
            decoded.copyPixelsFromBuffer(buffer.duplicate().apply { rewind() })
        } else {
            val pixels = IntArray(crop.width * crop.height)
            for (y in 0 until crop.height) {
                val rowOffset = (crop.top + y) * plane.rowStride
                for (x in 0 until crop.width) {
                    val offset = rowOffset + (crop.left + x) * plane.pixelStride
                    if (offset < 0 || offset + 3 >= buffer.limit()) {
                        decoded.recycle()
                        return null
                    }
                    val red = buffer.get(offset).toInt() and 0xff
                    val green = buffer.get(offset + 1).toInt() and 0xff
                    val blue = buffer.get(offset + 2).toInt() and 0xff
                    val alpha = buffer.get(offset + 3).toInt() and 0xff
                    pixels[y * crop.width + x] =
                        (alpha shl 24) or (red shl 16) or (green shl 8) or blue
                }
            }
            decoded.setPixels(pixels, 0, crop.width, 0, 0, crop.width, crop.height)
        }
        return orientPanoramaBitmap(decoded, image.imageInfo.rotationDegrees)
    }

    /** Samples YUV or RGBA without allocating a full multi-megapixel bitmap. */
    private fun decodePanoramaSampledFrame(
        image: androidx.camera.core.ImageProxy,
        requestedWidth: Int,
        dynamicRangeProfile: PanoramaDynamicRangeProfile,
        physicalDisplayRotation: Int = previewView?.display?.rotation ?: 1,
    ): Bitmap? {
        val reader = AnalysisPixelReader(image)
        val plane = image.planes.firstOrNull() ?: return null
        val crop = panoramaImageCrop(image)
        if (!panoramaBufferGeometryLogged) {
            panoramaBufferGeometryLogged = true
            DiveLog.i(
                TAG,
                "Panorama source format=${image.format} geometry image=${image.width}x${image.height} " +
                    "crop=${image.cropRect} resolved=$crop " +
                    "pixelStride=${plane.pixelStride} rowStride=${plane.rowStride}",
            )
        }
        val sampleWidth = requestedWidth.coerceIn(1, crop.width)
        val sampleHeight = (sampleWidth * crop.height.toFloat() / crop.width)
            .roundToInt()
            .coerceAtLeast(1)
        // Scratch arrays are confined to the single analysis executor that runs every caller;
        // createBitmap(int[]) copies them, so reuse never aliases a published bitmap.
        val pixelCount = sampleWidth * sampleHeight
        if (panoramaSamplePixels.size < pixelCount) panoramaSamplePixels = IntArray(pixelCount)
        if (panoramaSampleColumns.size < sampleWidth) panoramaSampleColumns = IntArray(sampleWidth)
        val pixels = panoramaSamplePixels
        val columns = panoramaSampleColumns
        for (x in 0 until sampleWidth) {
            columns[x] = crop.left +
                (x * crop.width / sampleWidth).coerceAtMost(crop.width - 1)
        }
        for (y in 0 until sampleHeight) {
            val sourceY = crop.top +
                (y * crop.height / sampleHeight).coerceAtMost(crop.height - 1)
            val rowStart = y * sampleWidth
            // Any missing pixel aborts the frame, exactly like the former per-pixel `?: return null`.
            if (!reader.sampleRow(sourceY, columns, sampleWidth, pixels, rowStart)) return null
            for (index in rowStart until rowStart + sampleWidth) {
                pixels[index] = panoramaProfileArgb(pixels[index], dynamicRangeProfile)
            }
        }
        val sampled = Bitmap.createBitmap(
            pixels,
            0,
            sampleWidth,
            sampleWidth,
            sampleHeight,
            Bitmap.Config.ARGB_8888,
        )
        return orientPanoramaBitmap(
            sampled,
            image.imageInfo.rotationDegrees,
            physicalDisplayRotation,
        )
    }

    /**
     * CameraX may expose the RGBA converter's allocation rather than its populated image bounds on
     * Samsung devices. On the S24 the reported 3648x2736 plane can contain a smaller opaque image
     * in its top-left followed by transparent zero padding. Treating that padding as camera pixels
     * is what reduced the guide miniature to a corner and produced black bands in the stitch.
     */
    private fun panoramaImageCrop(image: androidx.camera.core.ImageProxy): PanoramaImageCrop {
        val reported = image.cropRect
        val left = reported.left.coerceIn(0, (image.width - 1).coerceAtLeast(0))
        val top = reported.top.coerceIn(0, (image.height - 1).coerceAtLeast(0))
        val right = reported.right.coerceIn(left + 1, image.width.coerceAtLeast(left + 1))
        val bottom = reported.bottom.coerceIn(top + 1, image.height.coerceAtLeast(top + 1))
        val reportedCrop = PanoramaImageCrop(left, top, right - left, bottom - top)
        if (image.format == android.graphics.ImageFormat.YUV_420_888) return reportedCrop
        panoramaResolvedImageCrop?.let { cached ->
            if (cached.left >= left && cached.top >= top &&
                cached.left + cached.width <= right && cached.top + cached.height <= bottom
            ) {
                return cached
            }
        }

        val plane = image.planes.firstOrNull()
        if (plane == null || plane.pixelStride < 4 || plane.rowStride <= 0) {
            return reportedCrop
        }
        val buffer = plane.buffer.duplicate().apply { rewind() }
        if (buffer.limit() < 4) return reportedCrop

        // Identify the byte which behaves like an opaque alpha channel. CameraX 1.5 exposes RGBA,
        // but scoring all four channels also tolerates Samsung/CameraX builds which used ARGB.
        val opaqueCounts = IntArray(4)
        var populatedSamples = 0
        val sampleColumns = 24
        val sampleRows = 18
        for (sampleY in 0 until sampleRows) {
            val y = top + sampleY * (bottom - top - 1).coerceAtLeast(0) /
                (sampleRows - 1).coerceAtLeast(1)
            val rowOffset = y * plane.rowStride
            for (sampleX in 0 until sampleColumns) {
                val x = left + sampleX * (right - left - 1).coerceAtLeast(0) /
                    (sampleColumns - 1).coerceAtLeast(1)
                val offset = rowOffset + x * plane.pixelStride
                if (offset < 0 || offset + 3 >= buffer.limit()) continue
                var any = false
                for (channel in 0..3) {
                    val value = buffer.get(offset + channel).toInt() and 0xff
                    if (value != 0) any = true
                    if (value >= 250) opaqueCounts[channel]++
                }
                if (any) populatedSamples++
            }
        }
        if (populatedSamples == 0) return reportedCrop
        val alphaOffset = opaqueCounts.indices.maxByOrNull(opaqueCounts::get) ?: 3
        val alphaConfidence = opaqueCounts[alphaOffset].toFloat() / populatedSamples
        if (alphaConfidence < 0.85f) return reportedCrop

        fun populatedAt(x: Int, y: Int): Boolean {
            val offset = y * plane.rowStride + x * plane.pixelStride + alphaOffset
            return offset in 0 until buffer.limit() &&
                (buffer.get(offset).toInt() and 0xff) >= 128
        }

        fun populatedColumn(x: Int): Boolean {
            var opaque = 0
            var sampled = 0
            val count = 32
            for (index in 0 until count) {
                val y = top + index * (bottom - top - 1).coerceAtLeast(0) /
                    (count - 1).coerceAtLeast(1)
                if (populatedAt(x, y)) opaque++
                sampled++
            }
            return opaque * 4 >= sampled
        }

        fun populatedRow(y: Int): Boolean {
            var opaque = 0
            var sampled = 0
            val count = 32
            for (index in 0 until count) {
                val x = left + index * (right - left - 1).coerceAtLeast(0) /
                    (count - 1).coerceAtLeast(1)
                if (populatedAt(x, y)) opaque++
                sampled++
            }
            return opaque * 4 >= sampled
        }

        var contentRight = right
        while (contentRight - 1 > left && !populatedColumn(contentRight - 1)) contentRight--
        var contentBottom = bottom
        while (contentBottom - 1 > top && !populatedRow(contentBottom - 1)) contentBottom--
        val detected = PanoramaImageCrop(
            left = left,
            top = top,
            width = contentRight - left,
            height = contentBottom - top,
        )
        val credible = detected.width >= 640 && detected.height >= 480 &&
            detected.width * 2 >= reportedCrop.width &&
            detected.height * 2 >= reportedCrop.height
        val resolved = if (credible) detected else reportedCrop
        panoramaResolvedImageCrop = resolved
        DiveLog.i(
            TAG,
            "Panorama populated RGBA bounds reported=$reportedCrop resolved=$resolved " +
                "alphaByte=$alphaOffset confidence=$alphaConfidence",
        )
        return resolved
    }

    /**
     * Builds the native guide's live miniature directly from the RGBA analysis plane. Sampling
     * only 264 pixels across keeps this below one percent of the work of copying a full frame and
     * avoids the PreviewView bitmap reads which previously stalled the visible camera surface.
     */
    private fun decodePanoramaThumbnail(
        image: androidx.camera.core.ImageProxy,
        dynamicRangeProfile: PanoramaDynamicRangeProfile,
    ): Bitmap? {
        val oriented = decodePanoramaSampledFrame(image, 264, dynamicRangeProfile) ?: return null
        val targetRatio = 1.5f
        val currentRatio = oriented.width.toFloat() / oriented.height
        val cropWidth = if (currentRatio > targetRatio) {
            (oriented.height * targetRatio).roundToInt()
        } else {
            oriented.width
        }
        val cropHeight = if (currentRatio > targetRatio) {
            oriented.height
        } else {
            (oriented.width / targetRatio).roundToInt()
        }
        val cropped = Bitmap.createBitmap(
            oriented,
            (oriented.width - cropWidth) / 2,
            (oriented.height - cropHeight) / 2,
            cropWidth,
            cropHeight,
        )
        if (cropped !== oriented) oriented.recycle()
        val thumbnail = Bitmap.createScaledBitmap(cropped, 132, 88, true)
        if (thumbnail !== cropped) cropped.recycle()
        return thumbnail
    }

    private fun orientPanoramaBitmap(
        source: Bitmap,
        rotation: Int,
        physicalDisplayRotation: Int = previewView?.display?.rotation ?: 1,
    ): Bitmap {
        var decoded = source
        if (rotation != 0) {
            val rotated = Bitmap.createBitmap(
                decoded,
                0,
                0,
                decoded.width,
                decoded.height,
                Matrix().apply { postRotate(rotation.toFloat()) },
                true,
            )
            if (rotated !== decoded) decoded.recycle()
            decoded = rotated
        }
        return orientPanoramaBitmapForPhysicalRotation(decoded, physicalDisplayRotation)
    }

    private fun publishPanoramaThumbnail(thumbnail: Bitmap) {
        cameraRequestHandler.post {
            if (latestState.activeMode != com.mobiledivecontrol.core.CameraModeId.Panorama ||
                panoramaCaptureActive ||
                PanoramaCaptureState.finalizing.value
            ) {
                thumbnail.recycle()
                return@post
            }
            val previous = PanoramaCaptureState.referenceFrame.value
            PanoramaCaptureState.referenceFrame.value = thumbnail
            previous?.let { frame ->
                cameraRequestHandler.postDelayed({ runCatching { frame.recycle() } }, 500L)
            }
        }
    }

    private fun normalizePanoramaFrame(bitmap: Bitmap): Bitmap {
        val scale = minOf(
            1f,
            PANORAMA_STORED_FRAME_SIZE.width.toFloat() / bitmap.width,
            PANORAMA_STORED_FRAME_SIZE.height.toFloat() / bitmap.height,
        )
        val targetWidth = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return if (bitmap.width == targetWidth && bitmap.height == targetHeight) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
        }
    }

    private fun stagePanoramaReview(
        bitmap: Bitmap,
        displayName: String,
        saveLocation: com.mobiledivecontrol.core.RecordingSaveLocation,
        metadata: CaptureMetadataSnapshot?,
    ): PendingPanoramaReview {
        val directory = File(context.noBackupFilesDir, "panorama-review").also { reviewDirectory ->
            check(reviewDirectory.isDirectory || reviewDirectory.mkdirs()) {
                "Could not create panorama review workspace"
            }
        }
        val stagedFile = File(directory, displayName)
        val previewScale = minOf(
            1f,
            2_400f / bitmap.width.toFloat(),
            1_400f / bitmap.height.toFloat(),
        )
        val previewWidth = (bitmap.width * previewScale).roundToInt().coerceAtLeast(1)
        val previewHeight = (bitmap.height * previewScale).roundToInt().coerceAtLeast(1)
        val previewBitmap = if (previewWidth == bitmap.width && previewHeight == bitmap.height) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            Bitmap.createScaledBitmap(bitmap, previewWidth, previewHeight, true)
        }
        try {
            FileOutputStream(stagedFile).use { stream ->
                // Preserve fine texture from the multi-frame blend; 96 visibly softened foliage
                // and lettering once the panorama was viewed at 1:1.
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 98, stream)) {
                    "JPEG encoder rejected the panorama"
                }
            }
            check(stagedFile.isFile && stagedFile.length() > 0L) {
                "Panorama staging file is empty"
            }
            return PendingPanoramaReview(
                file = stagedFile,
                displayName = displayName,
                saveLocation = saveLocation,
                metadata = metadata,
                previewBitmap = previewBitmap,
            )
        } catch (error: Throwable) {
            runCatching { stagedFile.delete() }
            previewBitmap.recycle()
            throw error
        }
    }

    /** Copies the already-encoded staged JPEG byte-for-byte; Save never recompresses the stitch. */
    private fun publishPanorama(review: PendingPanoramaReview): android.net.Uri =
        writePanoramaImage(review.displayName, review.saveLocation) { stream ->
            review.file.copyEncodedMediaTo(stream)
        }

    private fun writePanoramaImage(
        displayName: String,
        saveLocation: com.mobiledivecontrol.core.RecordingSaveLocation,
        write: (java.io.OutputStream) -> Unit,
    ): android.net.Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, saveLocation.relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore could not create the panorama")
        try {
            resolver.openOutputStream(uri, "w")?.use { stream ->
                write(stream)
            } ?: error("MediaStore returned no panorama output stream")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null,
                )
            }
            return uri
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    private fun savePendingPanorama() {
        if (panoramaReviewPreparing && pendingPanoramaReview == null) {
            deferredPanoramaReviewAction = DeferredPanoramaReviewAction.Save
            clearImmediatePanoramaReview()
            return
        }
        val review = pendingPanoramaReview ?: run {
            Toast.makeText(context, "Panorama preview is unavailable", Toast.LENGTH_SHORT).show()
            return
        }
        pendingPanoramaReview = null
        if (PanoramaCaptureState.reviewBitmap.value === review.previewBitmap) {
            PanoramaCaptureState.reviewBitmap.value = null
        }
        PanoramaCaptureState.message.value = ""
        panoramaExecutor.execute {
            val result = runCatching { publishPanorama(review) }
            result.onSuccess {
                review.metadata?.let { metadata ->
                    runCatching {
                        writeMetadataSidecar(review.displayName, review.saveLocation, metadata)
                    }.onFailure { error ->
                        Log.w(TAG, "Panorama saved but metadata sidecar failed", error)
                    }
                }
                runCatching { review.file.delete() }
            }
            ContextCompat.getMainExecutor(context).execute {
                result.onSuccess { uri ->
                    DiveLog.i(TAG, "Panorama saved from review: uri=$uri")
                    PanoramaCaptureState.message.value = "Panorama saved"
                    previewView?.announceForAccessibility("Panorama saved")
                    Toast.makeText(context, "Panorama saved", Toast.LENGTH_SHORT).show()
                    cameraRequestHandler.postDelayed(
                        { runCatching { review.previewBitmap.recycle() } },
                        500L,
                    )
                }.onFailure { error ->
                    pendingPanoramaReview = review
                    PanoramaCaptureState.reviewBitmap.value = review.previewBitmap
                    PanoramaCaptureState.message.value = "Could not save panorama"
                    onCameraCommand?.invoke(CameraCommand.PanoramaReviewReady)
                    Log.e(TAG, "Panorama review save failed", error)
                    Toast.makeText(
                        context,
                        "Could not save panorama: ${error.message}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
                cameraRequestHandler.postDelayed({
                    if (pendingPanoramaReview == null) PanoramaCaptureState.message.value = ""
                }, 1_200L)
            }
        }
    }

    private fun discardPendingPanoramaReview(deleteFile: Boolean) {
        if (deleteFile && panoramaReviewPreparing && pendingPanoramaReview == null) {
            deferredPanoramaReviewAction = DeferredPanoramaReviewAction.Delete
            clearImmediatePanoramaReview()
            return
        }
        val review = pendingPanoramaReview
        pendingPanoramaReview = null
        val displayed = PanoramaCaptureState.reviewBitmap.value
        PanoramaCaptureState.reviewBitmap.value = null
        if (deleteFile) review?.let { runCatching { it.file.delete() } }
        val bitmap = review?.previewBitmap ?: displayed
        bitmap?.let { pendingBitmap ->
            cameraRequestHandler.postDelayed({ runCatching { pendingBitmap.recycle() } }, 500L)
        }
        if (review != null && deleteFile) {
            PanoramaCaptureState.message.value = "Panorama deleted"
            DiveLog.i(TAG, "Staged panorama deleted: ${review.file.name}")
            cameraRequestHandler.postDelayed({
                if (pendingPanoramaReview == null) PanoramaCaptureState.message.value = ""
            }, 1_200L)
        }
    }

    private fun stageEncodedPanoramaReview(
        jpeg: ByteArray,
        displayName: String,
        saveLocation: com.mobiledivecontrol.core.RecordingSaveLocation,
        metadata: CaptureMetadataSnapshot?,
    ): PendingPanoramaReview {
        require(jpeg.size > 3 && jpeg[0] == 0xff.toByte() && jpeg[1] == 0xd8.toByte()) {
            "Samsung panorama result is not a JPEG"
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        check(bounds.outWidth > 0 && bounds.outHeight > 0) {
            "Samsung panorama JPEG could not be decoded"
        }
        val targetScale = minOf(
            1f,
            2_400f / bounds.outWidth.toFloat(),
            1_400f / bounds.outHeight.toFloat(),
        )
        val targetDecodeWidth = (bounds.outWidth * targetScale).roundToInt().coerceAtLeast(1)
        val targetDecodeHeight = (bounds.outHeight * targetScale).roundToInt().coerceAtLeast(1)
        var sampleSize = 1
        while (bounds.outWidth / (sampleSize * 2) >= targetDecodeWidth &&
            bounds.outHeight / (sampleSize * 2) >= targetDecodeHeight
        ) {
            sampleSize *= 2
        }
        val decoded = checkNotNull(
            BitmapFactory.decodeByteArray(
                jpeg,
                0,
                jpeg.size,
                BitmapFactory.Options().apply { inSampleSize = sampleSize },
            ),
        ) { "Samsung panorama JPEG could not be decoded" }
        val directory = File(context.noBackupFilesDir, "panorama-review").also { reviewDirectory ->
            check(reviewDirectory.isDirectory || reviewDirectory.mkdirs()) {
                "Could not create panorama review workspace"
            }
        }
        val stagedFile = File(directory, displayName)
        val previewScale = minOf(
            1f,
            2_400f / decoded.width.toFloat(),
            1_400f / decoded.height.toFloat(),
        )
        val previewWidth = (decoded.width * previewScale).roundToInt().coerceAtLeast(1)
        val previewHeight = (decoded.height * previewScale).roundToInt().coerceAtLeast(1)
        val previewBitmap = if (previewWidth == decoded.width && previewHeight == decoded.height) {
            decoded
        } else {
            Bitmap.createScaledBitmap(decoded, previewWidth, previewHeight, true).also {
                decoded.recycle()
            }
        }
        try {
            FileOutputStream(stagedFile).use { stream -> stream.write(jpeg) }
            check(stagedFile.length() == jpeg.size.toLong()) {
                "Samsung panorama staging file is incomplete"
            }
            return PendingPanoramaReview(
                file = stagedFile,
                displayName = displayName,
                saveLocation = saveLocation,
                metadata = metadata,
                previewBitmap = previewBitmap,
            )
        } catch (error: Throwable) {
            runCatching { stagedFile.delete() }
            previewBitmap.recycle()
            throw error
        }
    }

    private fun prepareSamsungPanoramaEngine() {
        val horizontalFov = horizontalFovDegrees().toFloat()
        val signature = "${selectedLensValue(latestState)}:${"%.4f".format(horizontalFov)}"
        if (samsungPanoramaEngine != null && samsungPanoramaEngineSignature == signature) return
        if (samsungPanoramaEngineInitializing) return
        samsungPanoramaEngineInitializing = true
        panoramaExecutor.execute {
            val created = runCatching {
                SamsungPanoramaEngine.create(
                    context = context,
                    horizontalViewAngle = horizontalFov,
                    listener = samsungPanoramaListener,
                )
            }
            cameraRequestHandler.post {
                samsungPanoramaEngineInitializing = false
                val stillWanted = latestState.activeMode ==
                    com.mobiledivecontrol.core.CameraModeId.Panorama &&
                    "${selectedLensValue(latestState)}:${"%.4f".format(horizontalFovDegrees().toFloat())}" ==
                    signature
                created.onSuccess { engine ->
                    if (stillWanted) {
                        val previous = samsungPanoramaEngine
                        samsungPanoramaEngine = engine
                        samsungPanoramaEngineSignature = signature
                        if (previous !== engine) panoramaExecutor.execute { previous?.release() }
                        DiveLog.i(TAG, "Samsung panorama engine ready: $signature from ${engine.sourceApk}")
                    } else {
                        panoramaExecutor.execute(engine::release)
                    }
                }.onFailure { error ->
                    samsungPanoramaEngineSignature = null
                    Log.e(TAG, "Samsung panorama engine initialization failed", error)
                    if (stillWanted) {
                        PanoramaCaptureState.message.value = "Samsung panorama engine unavailable"
                    }
                }
            }
        }
    }

    private val samsungPanoramaListener = object : SamsungPanoramaEngine.Listener {
        override fun onUiImage(bitmap: Bitmap, direction: Int) {
            val generation = panoramaGeneration
            // This is the complete mosaic returned by Samsung. Its dimensions and content
            // already contain the native scan rate and alignment; do not stitch it again.
            cameraRequestHandler.post {
                if (generation != panoramaGeneration ||
                    (!panoramaCaptureActive && !panoramaReviewPreparing)
                ) {
                    bitmap.recycle()
                    return@post
                }
                val previous = PanoramaCaptureState.liveThumbnail.value
                PanoramaCaptureState.liveThumbnail.value = bitmap
                previous?.takeUnless { it === bitmap }?.let { old ->
                    cameraRequestHandler.postDelayed({ runCatching { old.recycle() } }, 300L)
                }
            }
        }

        override fun onDirectionChanged(direction: Int) {
            cameraRequestHandler.post {
                panoramaDirection = samsungPanoramaDirectionName(direction)
                panoramaDirectionPending = false
                PanoramaCaptureState.direction.value = panoramaDirection
                PanoramaCaptureState.directionLocked.value = direction != 0
                DiveLog.i(TAG, "Samsung panorama direction=$direction ($panoramaDirection)")
            }
        }

        override fun onRectChanged(point: android.graphics.Point) {
            // ArcSoft's rect is the authoritative scan offset. The native UI mosaic already
            // contain this correction, so this callback is retained for telemetry and guidance.
            if (kotlin.math.abs(point.y) > 180) {
                cameraRequestHandler.post {
                    PanoramaCaptureState.warningLevel.value = PanoramaWarningLevel.Low
                }
            }
        }

        override fun onFrameAccepted() {
            cameraRequestHandler.post {
                if (!panoramaCaptureActive) return@post
                samsungPanoramaAcceptedFrames++
                PanoramaCaptureState.frameCount.value = samsungPanoramaAcceptedFrames
                PanoramaCaptureState.canStop.value = samsungPanoramaAcceptedFrames > 0
            }
        }

        override fun onStopRequested() {
            cameraRequestHandler.post {
                if (panoramaCaptureActive) finishPanoramaCapture()
            }
        }

        override fun onWarning(code: Int) {
            cameraRequestHandler.post {
                if (!panoramaCaptureActive) return@post
                PanoramaCaptureState.movingTooFast.value = code == 2
                setPanoramaGuidance(if (code == 2) "Move slowly" else "")
            }
        }

        override fun onError(code: Int) {
            cameraRequestHandler.post { failSamsungPanorama("Samsung panorama error $code") }
        }

        override fun onResult(result: SamsungPanoramaEngine.Result) {
            stageSamsungPanoramaResult(result)
        }
    }

    private fun stageSamsungPanoramaResult(result: SamsungPanoramaEngine.Result) {
        cameraRequestHandler.post resultReceived@{
            if (!panoramaReviewPreparing) {
                Log.w(TAG, "Ignoring Samsung panorama result after capture cancellation")
                return@resultReceived
            }
            val generation = panoramaGeneration
            val metadata = panoramaMetadataSnapshot
            panoramaMetadataSnapshot = null
            val saveLocation = latestState.recordingSaveLocation
            val displayName = "DiveControl_Panorama_${System.currentTimeMillis()}.jpg"
            panoramaExecutor.execute {
                val staged = runCatching {
                    stageEncodedPanoramaReview(
                        jpeg = result.jpeg,
                        displayName = displayName,
                        saveLocation = saveLocation,
                        metadata = metadata,
                    )
                }
                cameraRequestHandler.post stageCompleted@{
                    if (generation != panoramaGeneration || !panoramaReviewPreparing) {
                        staged.getOrNull()?.let { stale ->
                            runCatching { stale.file.delete() }
                            stale.previewBitmap.recycle()
                        }
                        return@stageCompleted
                    }
                    staged.onSuccess { review ->
                        val oldReference = PanoramaCaptureState.referenceFrame.value
                        val oldLiveThumbnail = PanoramaCaptureState.liveThumbnail.value
                        pendingPanoramaReview = review
                        panoramaReviewPreparing = false
                        deferredPanoramaReviewAction = null
                        PanoramaCaptureState.reset()
                        PanoramaCaptureState.reviewBitmap.value = review.previewBitmap
                        onCameraCommand?.invoke(CameraCommand.PanoramaReviewReady)
                        cameraRequestHandler.postDelayed(
                            { onCameraCommand?.invoke(CameraCommand.ArmPanoramaReviewInput) },
                            500L,
                        )
                        listOfNotNull(oldReference, oldLiveThumbnail)
                            .distinctBy(System::identityHashCode)
                            .forEach { old ->
                                cameraRequestHandler.postDelayed(
                                    { runCatching { old.recycle() } },
                                    300L,
                                )
                            }
                        DiveLog.i(
                            TAG,
                            "Samsung panorama review ready: jpeg=${result.jpeg.size} " +
                                "image=${result.imageSize.width}x${result.imageSize.height} " +
                                "crop=${result.croppedSize.width}x${result.croppedSize.height} " +
                                "vertical=${result.vertical} orientation=${result.orientation} " +
                                "stopToReviewMs=${SystemClock.elapsedRealtime() - samsungPanoramaStopRequestedAtMs}",
                        )
                    }.onFailure { error ->
                        Log.e(TAG, "Samsung panorama review staging failed", error)
                        failSamsungPanorama("Panorama could not be prepared")
                    }
                }
            }
        }
    }

    private fun failSamsungPanorama(message: String) {
        if (!panoramaCaptureActive && !panoramaReviewPreparing) return
        val reviewScreenWasOpen = latestState.panoramaReviewAvailable
        cancelPanoramaCapture(message)
        if (reviewScreenWasOpen) onCameraCommand?.invoke(CameraCommand.DeletePanorama)
        Log.e(TAG, message)
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    private fun samsungPanoramaDirectionName(direction: Int): String = when (direction) {
        SamsungPanoramaEngine.DIRECTION_LEFT_TO_RIGHT -> "Right"
        SamsungPanoramaEngine.DIRECTION_RIGHT_TO_LEFT -> "Left"
        SamsungPanoramaEngine.DIRECTION_BOTTOM_TO_TOP -> "Up"
        SamsungPanoramaEngine.DIRECTION_TOP_TO_BOTTOM -> "Down"
        else -> "Auto"
    }

    private fun clearImmediatePanoramaReview() {
        val displayed = PanoramaCaptureState.reviewBitmap.value
        PanoramaCaptureState.reviewBitmap.value = null
        displayed?.let { bitmap ->
            cameraRequestHandler.postDelayed({ runCatching { bitmap.recycle() } }, 500L)
        }
    }

    private fun beginPhotoCapture() {
        if (cameraNeedsCooling()) return
        underwaterCaptureFrozen = underwaterModeEnabled(latestState)
        withShutterWhiteBalance {
            if (cameraNeedsCooling()) {
                releaseShutterWhiteBalance()
                releaseUnderwaterCaptureFreeze()
                return@withShutterWhiteBalance
            }
            when (latestState.activeMode) {
                com.mobiledivecontrol.core.CameraModeId.ExpertRaw -> captureExpertRawPhoto()
                com.mobiledivecontrol.core.CameraModeId.Pro -> {
                    if (virtualApertureStrength(currentValue(latestState, ".virtual_aperture")) > 0.001) {
                        startExpertSequence(
                            kind = ExpertSequenceKind.VirtualAperture,
                            label = "Virtual aperture",
                            frameCount = 1,
                            intervalMillis = 0L,
                            blendMode = ExpertRawBlendMode.Average,
                            applyAperture = true,
                        )
                    } else {
                        capturePhotoNow()
                    }
                }
                else -> capturePhotoNow()
            }
        }
    }

    private fun releaseUnderwaterCaptureFreeze() {
        if (!underwaterCaptureFrozen) return
        underwaterCaptureFrozen = false
        requestUnderwaterWhiteBalanceApply()
    }

    private fun captureExpertRawPhoto() {
        when (expertSequenceKind) {
            ExpertSequenceKind.OceanInterval -> {
                cancelExpertSequence("Ocean interval stopped")
                releaseShutterWhiteBalance()
                releaseUnderwaterCaptureFreeze()
                return
            }
            ExpertSequenceKind.MultiManual -> {
                captureNextManualMultiExposure()
                return
            }
            null -> Unit
            else -> {
                cancelExpertSequence("Capture cancelled")
                releaseShutterWhiteBalance()
                releaseUnderwaterCaptureFreeze()
                return
            }
        }

        val oceanInterval = currentValue(latestState, ".ocean_capture_interval")
            ?.removeSuffix("s")
            ?.toLongOrNull()
            ?.times(1_000L)
            ?: 0L
        if (oceanInterval > 0L) {
            startOceanInterval(oceanInterval)
            return
        }

        if (currentValue(latestState, ".multi_exposure") == "On") {
            val frameCount = currentValue(latestState, ".multi_exposure_frames")
                ?.toIntOrNull()
                ?.coerceIn(2, 9)
                ?: 2
            val blend = multiExposureBlendMode(currentValue(latestState, ".multi_exposure_overlay"))
            if (currentValue(latestState, ".multi_exposure_shutter") == "Manual") {
                beginManualMultiExposure(frameCount, blend)
            } else {
                startExpertSequence(
                    kind = ExpertSequenceKind.MultiContinuous,
                    label = "Multi exposure",
                    frameCount = frameCount,
                    intervalMillis = 350L,
                    blendMode = blend,
                    applyAperture = virtualApertureStrength(
                        currentValue(latestState, ".virtual_aperture"),
                    ) > 0.001,
                )
            }
            return
        }

        val astroPlan = astroCapturePlan(currentValue(latestState, ".astrophotography"))
        if (astroPlan != null) {
            val portrait = currentValue(latestState, ".astro_portrait") == "On"
            startExpertSequence(
                kind = if (portrait) ExpertSequenceKind.AstroPortrait else ExpertSequenceKind.Astro,
                label = if (portrait) "Astro Portrait" else "Astrophotography",
                frameCount = astroPlan.frameCount,
                intervalMillis = astroPlan.intervalMillis,
                blendMode = if (portrait) ExpertRawBlendMode.Bright else ExpertRawBlendMode.Average,
                applyAperture = portrait || virtualApertureStrength(
                    currentValue(latestState, ".virtual_aperture"),
                ) > 0.001,
            )
            return
        }

        val ndValue = currentValue(latestState, ".nd_filter")
        val ndFrames = ndCaptureFrameCount(ndValue)
        if (ndFrames > 1) {
            startExpertSequence(
                kind = ExpertSequenceKind.Nd,
                label = "ND $ndValue",
                frameCount = ndFrames,
                intervalMillis = 125L,
                blendMode = ExpertRawBlendMode.Average,
                applyAperture = virtualApertureStrength(
                    currentValue(latestState, ".virtual_aperture"),
                ) > 0.001,
            )
            return
        }

        if (virtualApertureStrength(currentValue(latestState, ".virtual_aperture")) > 0.001) {
            startExpertSequence(
                kind = ExpertSequenceKind.VirtualAperture,
                label = "Virtual aperture",
                frameCount = 1,
                intervalMillis = 0L,
                blendMode = ExpertRawBlendMode.Average,
                applyAperture = true,
            )
        } else {
            capturePhotoNow()
        }
    }

    private fun startExpertSequence(
        kind: ExpertSequenceKind,
        label: String,
        frameCount: Int,
        intervalMillis: Long,
        blendMode: ExpertRawBlendMode,
        applyAperture: Boolean,
    ) {
        if (expertSequenceKind != null) return
        val requestedOutput = stillCaptureOutput(currentValue(latestState, ".save_format"))
        if (prepareDetachedStillCapture(
                output = requestedOutput,
                onReady = {
                    startExpertSequence(
                        kind,
                        label,
                        frameCount,
                        intervalMillis,
                        blendMode,
                        applyAperture,
                    )
                },
                onFailure = {
                    releaseShutterWhiteBalance()
                    releaseUnderwaterCaptureFreeze()
                },
            )
        ) {
            return
        }
        val capture = imageCapture ?: run {
            releaseShutterWhiteBalance()
            releaseUnderwaterCaptureFreeze()
            reportRuntimeFailure("Camera is not ready for $label.")
            return
        }
        val directory = createExpertCaptureDirectory() ?: run {
            releaseShutterWhiteBalance()
            releaseUnderwaterCaptureFreeze()
            reportRuntimeFailure("Could not create the $label capture workspace.")
            return
        }
        expertSequenceGeneration++
        val generation = expertSequenceGeneration
        expertSequenceKind = kind
        expertCaptureDirectory = directory
        expertCapturedFrames.clear()
        expertRequestedOutput = requestedOutput
        expertEncodedFormat = currentValue(latestState, ".save_format")?.takeIf { it == "PNG" || it == "HEIF" }
        expertMetadataSnapshot = captureMetadataSnapshot()
        ExpertRawCaptureState.begin("$label 0/$frameCount")
        if (kind == ExpertSequenceKind.AstroPortrait) {
            expertOriginalFlashMode = capture.flashMode
            capture.flashMode = ImageCapture.FLASH_MODE_ON
        }

        fun captureAt(index: Int) {
            if (generation != expertSequenceGeneration || expertSequenceKind != kind) return
            captureTemporaryFrame(directory, index) { result ->
                if (generation != expertSequenceGeneration || expertSequenceKind != kind) {
                    result.getOrNull()?.let(::deleteExpertFrame)
                    return@captureTemporaryFrame
                }
                result.onFailure { error ->
                    failExpertSequence("$label failed", error)
                }.onSuccess { frame ->
                    expertCapturedFrames += frame
                    if (kind == ExpertSequenceKind.AstroPortrait && index == 0) {
                        capture.flashMode = ImageCapture.FLASH_MODE_OFF
                    }
                    val captured = index + 1
                    ExpertRawCaptureState.update(
                        "$label $captured/$frameCount",
                        captured.toDouble() / frameCount * 0.72,
                    )
                    if (captured >= frameCount) {
                        processExpertFrames(label, blendMode, applyAperture)
                    } else {
                        cameraRequestHandler.postDelayed(
                            { captureAt(captured) },
                            intervalMillis,
                        )
                    }
                }
            }
        }
        captureAt(0)
    }

    private fun beginManualMultiExposure(frameCount: Int, blendMode: ExpertRawBlendMode) {
        val requestedOutput = stillCaptureOutput(currentValue(latestState, ".save_format"))
        if (prepareDetachedStillCapture(
                output = requestedOutput,
                onReady = { beginManualMultiExposure(frameCount, blendMode) },
                onFailure = {
                    releaseShutterWhiteBalance()
                    releaseUnderwaterCaptureFreeze()
                },
            )
        ) {
            return
        }
        val directory = createExpertCaptureDirectory() ?: run {
            releaseShutterWhiteBalance()
            releaseUnderwaterCaptureFreeze()
            reportRuntimeFailure("Could not create the multi-exposure workspace.")
            return
        }
        expertSequenceGeneration++
        expertSequenceKind = ExpertSequenceKind.MultiManual
        expertCaptureDirectory = directory
        expertCapturedFrames.clear()
        expertRequestedOutput = requestedOutput
        expertEncodedFormat = currentValue(latestState, ".save_format")?.takeIf { it == "PNG" || it == "HEIF" }
        expertMetadataSnapshot = captureMetadataSnapshot()
        ExpertRawCaptureState.begin("Multi exposure 0/$frameCount")
        captureNextManualMultiExposure(frameCount, blendMode)
    }

    private fun captureNextManualMultiExposure(
        configuredCount: Int? = null,
        configuredBlend: ExpertRawBlendMode? = null,
    ) {
        if (expertFrameCaptureInFlight) {
            Toast.makeText(context, "Exposure is still saving", Toast.LENGTH_SHORT).show()
            releaseShutterWhiteBalance()
            releaseUnderwaterCaptureFreeze()
            return
        }
        val directory = expertCaptureDirectory ?: run {
            cancelExpertSequence("Multi exposure reset")
            releaseShutterWhiteBalance()
            releaseUnderwaterCaptureFreeze()
            return
        }
        val frameCount = configuredCount ?: currentValue(latestState, ".multi_exposure_frames")
            ?.toIntOrNull()
            ?.coerceIn(2, 9)
            ?: 2
        val blend = configuredBlend
            ?: multiExposureBlendMode(currentValue(latestState, ".multi_exposure_overlay"))
        val index = expertCapturedFrames.size
        val generation = expertSequenceGeneration
        captureTemporaryFrame(directory, index) { result ->
            if (generation != expertSequenceGeneration ||
                expertSequenceKind != ExpertSequenceKind.MultiManual
            ) {
                result.getOrNull()?.let(::deleteExpertFrame)
                return@captureTemporaryFrame
            }
            result.onFailure { error ->
                failExpertSequence("Multi exposure failed", error)
            }.onSuccess { frame ->
                expertCapturedFrames += frame
                val captured = expertCapturedFrames.size
                ExpertRawCaptureState.update(
                    "Multi exposure $captured/$frameCount",
                    captured.toDouble() / frameCount * 0.72,
                )
                if (captured >= frameCount) {
                    processExpertFrames(
                        label = "Multi exposure",
                        blendMode = blend,
                        applyAperture = virtualApertureStrength(
                            currentValue(latestState, ".virtual_aperture"),
                        ) > 0.001,
                    )
                } else {
                    releaseShutterWhiteBalance()
                    releaseUnderwaterCaptureFreeze()
                }
            }
        }
    }

    private fun startOceanInterval(intervalMillis: Long) {
        expertSequenceGeneration++
        val generation = expertSequenceGeneration
        expertSequenceKind = ExpertSequenceKind.OceanInterval
        oceanIntervalMillis = intervalMillis
        ExpertRawCaptureState.begin("Ocean interval ${intervalMillis / 1_000}s")
        var count = 0
        fun captureNext() {
            if (generation != expertSequenceGeneration ||
                expertSequenceKind != ExpertSequenceKind.OceanInterval
            ) return
            capturePhotoNow { success ->
                if (!success) {
                    cancelExpertSequence("Ocean interval stopped")
                    return@capturePhotoNow
                }
                count++
                ExpertRawCaptureState.update("Ocean interval • $count saved", 0.0)
                cameraRequestHandler.postDelayed({
                    if (generation == expertSequenceGeneration &&
                        expertSequenceKind == ExpertSequenceKind.OceanInterval
                    ) {
                        underwaterCaptureFrozen = underwaterModeEnabled(latestState)
                        withShutterWhiteBalance(::captureNext)
                    }
                }, intervalMillis)
            }
        }
        captureNext()
    }

    private fun createExpertCaptureDirectory(): File? = File(
        context.cacheDir,
        "expert-raw/session-${System.currentTimeMillis()}-${System.nanoTime()}",
    ).takeIf { it.mkdirs() || it.isDirectory }

    private fun captureTemporaryFrame(
        directory: File,
        index: Int,
        callback: (Result<ExpertCaptureFrame>) -> Unit,
    ) {
        val capture = imageCapture ?: run {
            callback(Result.failure(IllegalStateException("Camera is not ready")))
            return
        }
        expertFrameCaptureInFlight = true
        val rawFile = File(directory, "frame-${index.toString().padStart(3, '0')}.dng")
        val jpegFile = File(directory, "frame-${index.toString().padStart(3, '0')}.jpg")
        val outputKind = when (capture.outputFormat) {
            ImageCapture.OUTPUT_FORMAT_RAW -> StillCaptureOutput.Raw
            ImageCapture.OUTPUT_FORMAT_RAW_JPEG -> StillCaptureOutput.RawJpeg
            ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR -> StillCaptureOutput.UltraHdrJpeg
            else -> StillCaptureOutput.Jpeg
        }
        val expected = if (outputKind == StillCaptureOutput.RawJpeg) 2 else 1
        val remaining = AtomicInteger(expected)
        val terminal = AtomicBoolean(false)
        val savedCallback = object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                if (remaining.decrementAndGet() != 0 || !terminal.compareAndSet(false, true)) return
                expertFrameCaptureInFlight = false
                val frame = ExpertCaptureFrame(
                    rawFile = rawFile.takeIf { it.isFile && it.length() > 0L },
                    jpegFile = jpegFile.takeIf { it.isFile && it.length() > 0L },
                )
                if (frame.jpegFile == null) {
                    callback(Result.failure(IllegalStateException("A JPEG companion is required for computational capture")))
                } else {
                    callback(Result.success(frame))
                }
            }

            override fun onError(exception: ImageCaptureException) {
                if (!terminal.compareAndSet(false, true)) return
                expertFrameCaptureInFlight = false
                rawFile.delete()
                jpegFile.delete()
                callback(Result.failure(exception))
            }
        }
        val rawOutput = ImageCapture.OutputFileOptions.Builder(rawFile).build()
        val jpegOutput = ImageCapture.OutputFileOptions.Builder(jpegFile).build()
        try {
            when (outputKind) {
                StillCaptureOutput.RawJpeg -> capture.takePicture(
                    rawOutput,
                    jpegOutput,
                    ContextCompat.getMainExecutor(context),
                    savedCallback,
                )
                StillCaptureOutput.Raw -> capture.takePicture(
                    rawOutput,
                    ContextCompat.getMainExecutor(context),
                    savedCallback,
                )
                StillCaptureOutput.Jpeg,
                StillCaptureOutput.UltraHdrJpeg -> capture.takePicture(
                    jpegOutput,
                    ContextCompat.getMainExecutor(context),
                    savedCallback,
                )
            }
        } catch (error: Exception) {
            expertFrameCaptureInFlight = false
            rawFile.delete()
            jpegFile.delete()
            callback(Result.failure(error))
        }
    }

    private fun processExpertFrames(
        label: String,
        blendMode: ExpertRawBlendMode,
        applyAperture: Boolean,
    ) {
        val generation = expertSequenceGeneration
        val frames = expertCapturedFrames.toList()
        val directory = expertCaptureDirectory ?: return
        val requestedOutput = expertRequestedOutput
        val encodedFormat = expertEncodedFormat
        val metadata = expertMetadataSnapshot
        val aperture = currentValue(latestState, ".virtual_aperture")
        ExpertRawCaptureState.update("$label processing", 0.75)
        recordingFinalizeExecutor.execute {
            val result = ExpertRawImageProcessor.combineJpegs(
                files = frames.mapNotNull { it.jpegFile },
                mode = blendMode,
            ) { progress ->
                ContextCompat.getMainExecutor(context).execute {
                    if (generation == expertSequenceGeneration) {
                        ExpertRawCaptureState.update("$label processing", 0.75 + progress * 0.17)
                    }
                }
            }.mapCatching { combined ->
                val processed = if (applyAperture) {
                    ExpertRawImageProcessor.applyVirtualAperture(combined, aperture)
                } else {
                    combined
                }
                val outputFile = File(directory, "processed.jpg")
                ExpertRawImageProcessor.writeJpeg(processed, outputFile).getOrThrow()
                processed.recycle()
                val baseName = "DiveControl_${System.currentTimeMillis()}"
                val saveLocation = latestState.recordingSaveLocation
                val published = mutableListOf<Uri>()
                if (requestedOutput == StillCaptureOutput.Raw ||
                    requestedOutput == StillCaptureOutput.RawJpeg
                ) {
                    val raw = frames.firstNotNullOfOrNull { it.rawFile }
                        ?: error("The RAW frame was not written")
                    published += publishImageFile(
                        raw,
                        "$baseName.dng",
                        "image/x-adobe-dng",
                        saveLocation,
                        cropExpertRaw = phoneResolutionProfile.modelName == "Galaxy S25",
                    )
                }
                if (requestedOutput != StillCaptureOutput.Raw) {
                    published += if (encodedFormat != null) PhotoFileEncoder.publish(
                        context, outputFile, encodedFormat, baseName, saveLocation.relativePath,
                    ) else publishImageFile(
                        outputFile,
                        "$baseName.jpg",
                        "image/jpeg",
                        saveLocation,
                    )
                }
                metadata?.let { snapshot ->
                    writeMetadataSidecar(
                        when {
                            requestedOutput == StillCaptureOutput.Raw -> "$baseName.dng"
                            encodedFormat == "PNG" -> "$baseName.png"
                            encodedFormat == "HEIF" -> "$baseName.heic"
                            else -> "$baseName.jpg"
                        },
                        saveLocation,
                        snapshot,
                    )
                }
                published
            }
            ContextCompat.getMainExecutor(context).execute {
                if (generation != expertSequenceGeneration) return@execute
                result.onSuccess {
                    completeExpertSequence("$label saved")
                }.onFailure { error ->
                    failExpertSequence("$label processing failed", error)
                }
            }
        }
    }

    private fun publishImageFile(
        source: File,
        displayName: String,
        mimeType: String,
        saveLocation: com.mobiledivecontrol.core.RecordingSaveLocation,
        cropExpertRaw: Boolean = false,
    ): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, saveLocation.relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore rejected $displayName")
        try {
            resolver.openOutputStream(uri, "w")?.use { output ->
                if (!cropExpertRaw || !S25ExpertRawCrop.write(source, output)) source.copyEncodedMediaTo(output)
            } ?: error("Could not open $displayName for writing")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                check(resolver.update(uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }, null, null) == 1)
            }
            return uri
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    private fun completeExpertSequence(message: String) {
        restoreExpertFlashMode()
        expertSequenceKind = null
        expertFrameCaptureInFlight = false
        ExpertRawCaptureState.finish(message)
        releaseShutterWhiteBalance()
        releaseUnderwaterCaptureFreeze()
        cleanupExpertCaptureFiles()
        restoreEffectedPreviewAfterStillCapture()
        cameraRequestHandler.postDelayed({
            if (expertSequenceKind == null) ExpertRawCaptureState.reset()
        }, 1_800L)
    }

    private fun failExpertSequence(message: String, error: Throwable) {
        Log.e(TAG, message, error)
        reportRuntimeFailure("$message: ${error.message ?: "camera pipeline error"}")
        cancelExpertSequence(message, announce = true)
        releaseShutterWhiteBalance()
        releaseUnderwaterCaptureFreeze()
    }

    private fun cancelExpertSequence(message: String, announce: Boolean = true) {
        expertSequenceGeneration++
        restoreExpertFlashMode()
        expertSequenceKind = null
        expertFrameCaptureInFlight = false
        oceanIntervalMillis = 0L
        cleanupExpertCaptureFiles()
        restoreEffectedPreviewAfterStillCapture()
        if (announce && message.isNotBlank()) {
            ExpertRawCaptureState.finish(message)
            cameraRequestHandler.postDelayed({
                if (expertSequenceKind == null) ExpertRawCaptureState.reset()
            }, 1_400L)
        } else {
            ExpertRawCaptureState.reset()
        }
    }

    private fun restoreExpertFlashMode() {
        val original = expertOriginalFlashMode ?: return
        expertOriginalFlashMode = null
        runCatching { imageCapture?.flashMode = original }
    }

    private fun cleanupExpertCaptureFiles() {
        expertCapturedFrames.forEach(::deleteExpertFrame)
        expertCapturedFrames.clear()
        expertCaptureDirectory?.deleteRecursively()
        expertCaptureDirectory = null
        expertMetadataSnapshot = null
    }

    private fun deleteExpertFrame(frame: ExpertCaptureFrame) {
        frame.rawFile?.delete()
        frame.jpegFile?.delete()
    }

    /**
     * Install a CameraX-incompatible still surface only for the shutter transaction.
     *
     * Returning true means the caller was handed off (or failed) and must return. The recursive
     * callback re-enters after bind with an ImageCapture whose output contract now matches.
     */
    private fun prepareDetachedStillCapture(
        output: StillCaptureOutput,
        onReady: () -> Unit,
        onFailure: () -> Unit,
    ): Boolean {
        if (!requiresDetachedStillCapture(output)) return false
        val expectedFormat = imageCaptureOutputFormat(output)
        if (imageCapture?.outputFormat == expectedFormat) {
            return false
        }
        if (detachedStillCaptureOutput != null) {
            reportRuntimeFailure("Another RAW/Ultra HDR capture is still in progress.")
            onFailure()
            return true
        }

        detachedStillCaptureOutput = output
        pendingStillCapture.begin(expectedFormat, onReady) { message ->
            cameraRequestHandler.removeCallbacks(pendingStillCaptureTimeout)
            detachedStillCaptureOutput = null
            runCatching { bindCamera(force = true) }
                .onFailure { restoreError ->
                    CameraPipelineTelemetry.recordRuntimeFailure(
                        "Effected preview restore failed: ${restoreError.message}",
                    )
                }
            reportRuntimeFailure(
                "${output.name.replace("RawJpeg", "RAW + JPEG")} capture failed: $message",
            )
            onFailure()
        }
        cameraRequestHandler.postDelayed(pendingStillCaptureTimeout, 15_000L)
        runCatching { bindCamera(force = true) }.onFailure { error ->
            pendingStillCapture.fail(error.message ?: "Camera rejected the still output")
        }
        return true
    }

    /** Restore the continuously effected preview immediately after the still output is final. */
    private fun restoreEffectedPreviewAfterStillCapture() {
        if (detachedStillCaptureOutput == null) return
        detachedStillCaptureOutput = null
        runCatching { bindCamera(force = true) }
            .onFailure { error ->
                reportRuntimeFailure(
                    "Camera preview could not resume after RAW/Ultra HDR capture: " +
                        (error.message ?: "camera rejected the effected preview graph"),
                )
            }
    }

    private fun capturePhotoNow(onFinished: (Boolean) -> Unit = {}) {
        val selectedFormat = currentValue(latestState, ".save_format")
        val convertedFormat = selectedFormat?.takeIf { it == "PNG" || it == "HEIF" }
        val captureOutput = stillCaptureOutput(currentValue(latestState, ".save_format"))
        if (prepareDetachedStillCapture(
                output = captureOutput,
                onReady = { capturePhotoNow(onFinished) },
                onFailure = {
                    releaseShutterWhiteBalance()
                    releaseUnderwaterCaptureFreeze()
                    onFinished(false)
                },
            )
        ) {
            return
        }
        val capture = imageCapture ?: run {
            reportRuntimeFailure("Photo failed: camera is not ready")
            restoreEffectedPreviewAfterStillCapture()
            releaseShutterWhiteBalance()
            releaseUnderwaterCaptureFreeze()
            onFinished(false)
            return
        }
        val baseName = "DiveControl_${System.currentTimeMillis()}"
        val capturedMode = latestState.activeMode
        val photoProcessor = portraitPhotoCapture?.takeIf { capturedMode == com.mobiledivecontrol.core.CameraModeId.Portrait }
        val shot = photoProcessor?.enqueue(portraitPhotoLook(latestState), portraitTracker?.rotationOffset ?: 0)
        fun finishPortrait() { if (shot != null) photoProcessor.finish(shot) }
        val jpegName = "$baseName.jpg"
        val rawName = "$baseName.dng"
        val saveLocation = latestState.recordingSaveLocation
        val metadataSnapshot = captureMetadataSnapshot()
        fun output(name: String, mimeType: String) = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, saveLocation.relativePath)
                }
            },
        ).build()
        // CameraX atomically renames a finished JPEG for file destinations. Its MediaStore
        // destination copies the same file through a 1 KiB buffer on this CameraX version.
        val stageJpeg = convertedFormat != null ||
            (captureOutput == StillCaptureOutput.Jpeg && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val privateJpeg = if (stageJpeg) File(context.cacheDir, "capture-${UUID.randomUUID()}.jpg") else null
        val jpegOutput = privateJpeg?.let { ImageCapture.OutputFileOptions.Builder(it).build() }
            ?: output(jpegName, "image/jpeg")
        val cropRaw = capturedMode == CameraModeId.ExpertRaw && phoneResolutionProfile.modelName == "Galaxy S25" &&
            (captureOutput == StillCaptureOutput.Raw || captureOutput == StillCaptureOutput.RawJpeg)
        val privateRaw = if (cropRaw) File(context.cacheDir, "capture-${UUID.randomUUID()}.dng") else null
        val rawOutput = privateRaw?.let { ImageCapture.OutputFileOptions.Builder(it).build() }
            ?: output(rawName, "image/x-adobe-dng")
        val expectedResults = if (captureOutput == StillCaptureOutput.RawJpeg) 2 else 1
        val remainingResults = AtomicInteger(expectedResults)
        val terminal = AtomicBoolean(false)
        val metadataName = when {
            convertedFormat == "PNG" -> "$baseName.png"
            convertedFormat == "HEIF" -> "$baseName.heic"
            captureOutput == StillCaptureOutput.Raw -> rawName
            else -> jpegName
        }

        fun finishSuccess() {
            if (remainingResults.decrementAndGet() != 0 || !terminal.compareAndSet(false, true)) return
            finishPortrait()
            metadataSnapshot?.let { snapshot ->
                recordingFinalizeExecutor.execute {
                    writeMetadataSidecar(metadataName, saveLocation, snapshot)
                }
            }
            restoreEffectedPreviewAfterStillCapture()
            releaseShutterWhiteBalance()
            releaseUnderwaterCaptureFreeze()
            onFinished(true)
        }

        val callback = object : ImageCapture.OnImageSavedCallback {
            override fun onCaptureStarted() {
                DiveLog.i(TAG, "Photo exposure started: mode=$capturedMode base=$baseName")
            }

            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                val isRaw = captureOutput == StillCaptureOutput.Raw || outputFileResults.imageFormat == android.graphics.ImageFormat.RAW_SENSOR
                val staged = if (isRaw) privateRaw else privateJpeg
                if (staged != null) {
                    // A finished image can publish while a previous movie is still finalizing.
                    // Keep bitmap encodes serialized to bound peak memory for large stills.
                    val executor = if (convertedFormat == null) jpegPublishExecutor else recordingFinalizeExecutor
                    executor.execute {
                        val result = runCatching {
                            if (convertedFormat != null && !isRaw) {
                                PhotoFileEncoder.publish(context, staged, convertedFormat, baseName, saveLocation.relativePath)
                            } else {
                                try {
                                    if (isRaw) publishImageFile(staged, rawName, "image/x-adobe-dng", saveLocation, cropExpertRaw = true)
                                    else publishImageFile(staged, jpegName, "image/jpeg", saveLocation)
                                } finally {
                                    staged.delete()
                                }
                            }
                        }
                        ContextCompat.getMainExecutor(context).execute {
                            result.onSuccess { uri ->
                                DiveLog.i(TAG, "Photo saved: mode=$capturedMode base=$baseName kind=${convertedFormat ?: captureOutput} uri=$uri")
                                finishSuccess()
                            }.onFailure { error ->
                                onError(ImageCaptureException(ImageCapture.ERROR_FILE_IO, "${convertedFormat ?: captureOutput} save failed", error))
                            }
                        }
                    }
                    return
                }
                val format = outputFileResults.imageFormat
                DiveLog.i(
                    TAG,
                    "Photo saved: mode=$capturedMode base=$baseName format=$format " +
                        "kind=$captureOutput uri=${outputFileResults.savedUri}",
                )
                finishSuccess()
            }

            override fun onError(exception: ImageCaptureException) {
                privateJpeg?.delete()
                privateRaw?.delete()
                if (!terminal.compareAndSet(false, true)) return
                finishPortrait()
                Log.e(TAG, "Photo capture failed ($captureOutput)", exception)
                restoreEffectedPreviewAfterStillCapture()
                releaseShutterWhiteBalance()
                releaseUnderwaterCaptureFreeze()
                onFinished(false)
                reportRuntimeFailure(
                    "${captureOutput.name.replace("RawJpeg", "RAW + JPEG")} capture failed: " +
                        (exception.message ?: "camera rejected the output"),
                )
            }
        }

        try {
            when (captureOutput) {
                StillCaptureOutput.RawJpeg -> capture.takePicture(
                    rawOutput,
                    jpegOutput,
                    ContextCompat.getMainExecutor(context),
                    callback,
                )
                StillCaptureOutput.Raw -> capture.takePicture(
                    rawOutput,
                    ContextCompat.getMainExecutor(context),
                    callback,
                )
                StillCaptureOutput.Jpeg,
                StillCaptureOutput.UltraHdrJpeg -> capture.takePicture(
                    jpegOutput,
                    ContextCompat.getMainExecutor(context),
                    callback,
                )
            }
        } catch (error: Throwable) {
            if (terminal.compareAndSet(false, true)) {
                privateRaw?.delete()
                privateJpeg?.delete()
                finishPortrait()
                Log.e(TAG, "Photo output is not supported by the bound camera", error)
                restoreEffectedPreviewAfterStillCapture()
                releaseShutterWhiteBalance()
                releaseUnderwaterCaptureFreeze()
                onFinished(false)
                reportRuntimeFailure(
                    "${captureOutput.name.replace("RawJpeg", "RAW + JPEG")} is not supported by this lens.",
                )
            }
        }
    }

    /**
     * Snapshot only the fields the diver enabled. A JSON sidecar is used for both JPEG and MP4
     * because Android exposes no standard MP4 keys for dive depth, water temperature or heading;
     * the sidecar keeps the values machine-readable without rewriting or recompressing media.
     */
    private fun captureMetadataSnapshot(): CaptureMetadataSnapshot? {
        fun enabled(suffix: String) = currentValue(latestState, suffix) == "On"
        val depth = enabled(".metadata_depth")
        val temperature = enabled(".metadata_temperature")
        val heading = enabled(".metadata_heading")
        val pressure = enabled(".metadata_pressure")
        val exposure = enabled(".metadata_exposure")
        if (!depth && !temperature && !heading && !pressure && !exposure) return null

        val json = JSONObject()
            .put("schema", "com.mobiledivecontrol.capture-metadata.v1")
            .put("captured_at_epoch_ms", System.currentTimeMillis())
            .put("camera_mode", latestState.activeMode.name)
        if (depth) currentDepthMeters()?.let { json.put("dive_depth_m", it) }
        if (temperature) latestWaterTemperatureC?.let { json.put("water_temperature_c", it) }
        if (heading) latestHeadingDegrees?.let { json.put("heading_degrees_magnetic", it) }
        if (pressure) {
            val values = JSONObject()
            latestWaterPressureKpa?.let { values.put("water_kpa", it) }
            latestAtmosphericPressureKpa?.let { values.put("housing_kpa", it) }
            values.put("surface_reference_kpa", com.mobiledivecontrol.core.STANDARD_SURFACE_PRESSURE_KPA)
            if (values.length() > 0) json.put("pressure", values)
        }
        if (exposure) {
            val values = JSONObject()
            currentValue(latestState, ".iso")?.let { values.put("iso_setting", it) }
            currentValue(latestState, ".shutter_speed")?.let { values.put("shutter_setting", it) }
            currentValue(latestState, ".exposure_value", ".exposure_compensation")
                ?.let { values.put("ev_setting", it) }
            resolvedWhiteBalanceValue(latestState)?.let { values.put("white_balance_setting", it) }
            latestState.meteredExposure.iso?.let { values.put("metered_iso", it) }
            latestState.meteredExposure.shutterNs?.let { values.put("metered_shutter_ns", it) }
            latestState.meteredExposure.wbKelvin?.let { values.put("metered_wb_kelvin", it) }
            json.put("exposure", values)
        }
        return CaptureMetadataSnapshot(json.toString(2))
    }

    private fun writeMetadataSidecar(
        mediaDisplayName: String,
        location: com.mobiledivecontrol.core.RecordingSaveLocation,
        snapshot: CaptureMetadataSnapshot,
    ) {
        val displayName = mediaDisplayName.substringBeforeLast('.') + ".metadata.json"
        // Android only permits generic application/json files under Download or Documents;
        // inserting them into the media file's DCIM path throws on Android 10+. Preserve an
        // explicit link to the media while publishing sidecars in a legal public collection.
        val sidecarJson = runCatching {
            JSONObject(snapshot.json)
                .put("media_display_name", mediaDisplayName)
                .put("media_relative_path", location.relativePath)
                .toString(2)
        }.getOrElse { snapshot.json }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, METADATA_SIDECAR_RELATIVE_PATH)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Files.getContentUri("external")
        }
        val uri = runCatching { resolver.insert(collection, values) }
            .onFailure { error ->
                Log.e(TAG, "Could not create metadata sidecar for $mediaDisplayName", error)
            }
            .getOrNull() ?: run {
            Log.e(TAG, "Could not create metadata sidecar for $mediaDisplayName")
            return
        }
        runCatching {
            resolver.openOutputStream(uri, "w")?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(sidecarJson)
            } ?: error("MediaStore returned no output stream")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }, null, null)
            }
            DiveLog.i(
                TAG,
                "Capture metadata written for $mediaDisplayName to " +
                    "$METADATA_SIDECAR_RELATIVE_PATH: $uri",
            )
        }.onFailure { error ->
            resolver.delete(uri, null, null)
            Log.e(TAG, "Could not write metadata sidecar for $mediaDisplayName", error)
        }
    }

    private fun applyFlash(cameraState: CameraState) {
        val flashValue = currentValue(cameraState, ".flash") ?: "Off"
        val boundCamera = camera ?: return
        // Re-asserting the torch on every focus step disturbs 3A, so unchanged values cost nothing.
        if (flashValue == lastAppliedFlash) return
        lastAppliedFlash = flashValue
        imageCapture?.flashMode = when (flashValue) {
            "Auto" -> ImageCapture.FLASH_MODE_AUTO
            "On", "Torch" -> ImageCapture.FLASH_MODE_ON
            else -> ImageCapture.FLASH_MODE_OFF
        }
        boundCamera.cameraControl.enableTorch(flashValue in TORCH_VALUES)
    }

    private fun applyZoom(cameraState: CameraState, boundCamera: Camera) {
        val lensValue = currentValue(cameraState, ".lens") ?: "1x"
        val requestedZoom = samsungPortrait?.zoom?.toDouble() ?:
            slowMotionZoom.resolve(lensValue, requestedZoomRatio(lensValue).toFloat()).toDouble()
        val zoomState = boundCamera.cameraInfo.zoomState.value
        val minZoom = zoomState?.minZoomRatio?.toDouble() ?: 1.0
        val maxZoom = zoomState?.maxZoomRatio?.toDouble() ?: 8.0
        val clamped = requestedZoom.coerceIn(minZoom, maxZoom)
        val ratio = clamped.toFloat()
        if (lastAppliedZoomRatio?.let { kotlin.math.abs(it - ratio) < 0.001f } == true) return
        val followOwnsZoom = afFollowActive && nativeFocusActive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val startRatio = (if (followOwnsZoom) nativeZoomOverride ?: lastAppliedZoomRatio else null)
            ?: zoomState?.zoomRatio ?: ratio
        val ramp = ++zoomRampGeneration
        lastAppliedZoomRatio = ratio
        if (followOwnsZoom && kotlin.math.abs(startRatio - ratio) > 0.15f) {
            // The same 180 ms ease the camera library's request gets, written into our own
            // request, so a lens button still glides while the eased follow owns the session.
            nativeZoomOverride = startRatio
            val startAt = SystemClock.uptimeMillis()
            val tick = object : Runnable {
                override fun run() {
                    if (ramp != zoomRampGeneration) return
                    if (camera !== boundCamera || !afFollowActive) {
                        nativeZoomOverride = null
                        if (camera === boundCamera) boundCamera.cameraControl.setZoomRatio(ratio)
                        return
                    }
                    val t = ((SystemClock.uptimeMillis() - startAt) / 180f).coerceIn(0f, 1f)
                    val eased = startRatio + (ratio - startRatio) * (t * t * (3f - 2f * t))
                    nativeZoomOverride = if (t < 1f) eased else null
                    val session = cam2Session
                    val builder = focusRampBuilder?.takeIf { focusRampSession === session }
                    val written = session != null && builder != null && runCatching {
                        builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, eased)
                        session.setRepeatingRequest(builder.build(), sessionCaptureCallback, cameraRequestHandler)
                    }.isSuccess
                    if (!written) submitNativeRepeatingRequest(latestState, boundCamera)
                    if (t < 1f) cameraRequestHandler.postDelayed(this, 16L)
                    else {
                        // Keep the camera library's zoom in step, then make sure ours is the request left running.
                        boundCamera.cameraControl.setZoomRatio(ratio)
                        cameraRequestHandler.postDelayed({
                            if (afFollowActive && camera === boundCamera) submitNativeRepeatingRequest(latestState, boundCamera)
                        }, 50L)
                    }
                }
            }
            cameraRequestHandler.post(tick)
            return
        }
        if (!nativeFocusActive && manualFocusRequestFor(cameraState) == null &&
            kotlin.math.abs(startRatio - ratio) > 0.15f) {
            val startAt = SystemClock.uptimeMillis()
            val tick = object : Runnable {
                override fun run() {
                    if (ramp != zoomRampGeneration || camera !== boundCamera || nativeFocusActive) return
                    val t = ((SystemClock.uptimeMillis() - startAt) / 180f).coerceIn(0f, 1f)
                    val ease = t*t*(3f-2f*t)
                    boundCamera.cameraControl.setZoomRatio(startRatio + (ratio-startRatio)*ease)
                    if (t < 1f) cameraRequestHandler.postDelayed(this, 16L)
                }
            }
            cameraRequestHandler.post(tick)
            return
        }
        boundCamera.cameraControl.setZoomRatio(ratio).addListener(
            {
                if (lastAppliedZoomRatio == ratio) {
                    DiveLog.d(TAG, "Logical camera zoom/lens route applied: ${selectedLensValue(cameraState)} ratio=$ratio")
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    private fun sceneModeAvailable(boundCamera: Camera, sceneMode: Int): Boolean = runCatching {
        Camera2CameraInfo.from(boundCamera.cameraInfo)
            .getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)
            ?.contains(sceneMode) == true
    }.getOrDefault(false)

    private fun panoramaHdrSceneAvailable(boundCamera: Camera): Boolean =
        sceneModeAvailable(boundCamera, CameraMetadata.CONTROL_SCENE_MODE_HDR)

    private fun applyCamera2Options(cameraState: CameraState, boundCamera: Camera) {
        // This method is only called in CameraX mode (auto focus).
        // When nativeFocusActive is true, submitNativeRepeatingRequest handles everything.
        val builder = CaptureRequestOptions.Builder()

        // Use AF_MODE_OFF for fixed-focus lenses (e.g. 0.6x ultrawide) that only
        // support mode 0. Setting CONTINUOUS_PICTURE on these can cause CameraX to
        // internally switch physical cameras.
        val manualFocusRequest = manualFocusRequestFor(cameraState)
        val vendorLensPosition = manualFocusRequest?.vendorLensPosition
        val isFixedFocus = selectedFocusCapability(cameraState)?.supportsManualFocus == false
        CameraControls.writeFocus(CameraXRequestSink(builder),
            manualFocusRequest?.takeIf { it.vendorLensPosition == null }?.diopters,
            disableAf = manualFocusRequest != null || isFixedFocus,
            trigger = if (manualFocusRequest != null) CameraMetadata.CONTROL_AF_TRIGGER_IDLE else null)
        if (manualFocusRequest != null) {
            vendorLensPosition?.let { pos ->
                vendorFocusLensPositionKey()?.let { key -> trySetVendorOption(builder, key, pos) }
            }
            lastCommandedLensPos = vendorLensPosition
            DiveLog.d(TAG, "CameraX manual focus: vendorLensPos=$vendorLensPosition norm=${manualFocusRequest.normalizedFocus}")
        }

        // --- Effect mode ---
        builder.setCaptureRequestOption(CaptureRequest.CONTROL_EFFECT_MODE, CameraMetadata.CONTROL_EFFECT_MODE_OFF)

        val panoramaProcessing = cameraState.activeMode ==
            com.mobiledivecontrol.core.CameraModeId.Panorama
        val hyperlapseNight = cameraState.activeMode ==
            com.mobiledivecontrol.core.CameraModeId.Hyperlapse &&
            currentValue(cameraState, ".day_night") == "Night"
        val hdrLogMode = resolvedHdrLogMode(cameraState)

        if (panoramaProcessing) {
            val info = Camera2CameraInfo.from(boundCamera.cameraInfo)
            val toneModes = info.getCameraCharacteristic(
                CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES,
            ) ?: intArrayOf()
            val edgeModes = info.getCameraCharacteristic(
                CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
            ) ?: intArrayOf()
            val noiseModes = info.getCameraCharacteristic(
                CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
            ) ?: intArrayOf()
            val aeRanges = info.getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES,
            ) ?: emptyArray()
            if (toneModes.contains(CameraMetadata.TONEMAP_MODE_HIGH_QUALITY)) {
                builder.setCaptureRequestOption(
                    CaptureRequest.TONEMAP_MODE,
                    CameraMetadata.TONEMAP_MODE_HIGH_QUALITY,
                )
            }
            if (edgeModes.contains(CameraMetadata.EDGE_MODE_HIGH_QUALITY)) {
                builder.setCaptureRequestOption(
                    CaptureRequest.EDGE_MODE,
                    CameraMetadata.EDGE_MODE_HIGH_QUALITY,
                )
            }
            if (noiseModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)) {
                builder.setCaptureRequestOption(
                    CaptureRequest.NOISE_REDUCTION_MODE,
                    CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY,
                )
            }
            aeRanges.firstOrNull { range -> range.lower == 30 && range.upper == 30 }?.let { range ->
                // Prevent AE from solving a darker section with a long, motion-soft exposure.
                builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
            }
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, false)
        }
        if (hyperlapseNight) {
            val info = Camera2CameraInfo.from(boundCamera.cameraInfo)
            val noiseModes = info.getCameraCharacteristic(
                CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
            ) ?: intArrayOf()
            if (noiseModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)) {
                builder.setCaptureRequestOption(
                    CaptureRequest.NOISE_REDUCTION_MODE,
                    CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY,
                )
            }
            if (!sceneModeAvailable(boundCamera, CameraMetadata.CONTROL_SCENE_MODE_NIGHT)) {
                // Some Samsung physical-camera IDs omit the public NIGHT scene even though the
                // logical camera offers Night Hyperlapse. In that case keep AE active and allow
                // a low-light preview cadence instead of leaving the Day request unchanged.
                val aeRanges = info.getCameraCharacteristic(
                    CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES,
                ) ?: emptyArray()
                aeRanges
                    .filter { range -> range.lower in 1..15 && range.upper <= 30 }
                    .minWithOrNull(
                        compareBy<android.util.Range<Int>> { range -> range.lower }
                            .thenByDescending { range -> range.upper },
                    )
                    ?.let { range ->
                        builder.setCaptureRequestOption(
                            CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                            range,
                        )
                    }
                builder.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_MODE,
                    CameraMetadata.CONTROL_AE_MODE_ON,
                )
                builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, false)
            }
        }
        applyMaximumInformationLogControls(builder, cameraState)
        // --- Look: scene, stabilization, white balance, exposure / EV, frame rate, metering ---
        // One shared writer for every pipeline (CameraControls). EV is written through THIS
        // bundle, never through CameraX's setExposureCompensationIndex: that API validates against
        // the public range and rejects the +/-4.0 half of the native window, while the interop
        // bundle is unvalidated and wins the request merge. One writer, no 3A tug-of-war.
        CameraControls.writeLook(
            CameraXRequestSink(builder),
            resolveLookPlan(cameraState, boundCameraId(boundCamera), LookPipeline.CameraXBundle),
        )

        try {
            val cam2Control = Camera2CameraControl.from(boundCamera.cameraControl)
            cam2Control.setCaptureRequestOptions(builder.build())
        } catch (e: Exception) {
            Log.e(TAG, "Camera2 options FAILED", e)
            reportRuntimeFailure("Camera setting was rejected: ${e.message ?: "Camera2 request failed"}")
        }
    }

    /**
     * EV in stops -> the compensation INDEX, clamped to the window the capability probe read —
     * the vendor aeCompensationRange ([-40,40] = +/-4.0 EV here, the native Pro dial's true
     * span) where it resolves, the public range otherwise. Deliberately NOT
     * ExposureState.exposureCompensationRange, which only ever knows the public window.
     */
    private fun evCompensationIndex(boundCamera: Camera, ev: Double): Int {
        val exposureState = boundCamera.cameraInfo.exposureState
        val step = exposureState.exposureCompensationStep.toFloat().takeIf { it > 0f } ?: 0.1f
        val idx = (ev / step).roundToInt()
        val widened = evCompensationIndexRange
        return if (widened != null) {
            idx.coerceIn(widened.lower, widened.upper)
        } else {
            idx.coerceIn(
                exposureState.exposureCompensationRange.lower,
                exposureState.exposureCompensationRange.upper,
            )
        }
    }

    /**
     * One parser, [CameraCatalog.shutterOptionNanos], shared with the reducer's effect mapper and
     * with capability clipping. This used to be a private near-copy that rejected bare-seconds
     * labels, so a rung clipping had accepted could reach the strip and never reach the capture
     * request — auto-exposure silently left on under a manual-looking HUD.
     */
    private fun parseShutterNs(value: String): Long? = CameraCatalog.shutterOptionNanos(value)

    private fun openGallery() {
        val intents = buildList {
            add(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_GALLERY))
            add(
                Intent(
                    Intent.ACTION_VIEW,
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ),
            )
            add(
                Intent(
                    Intent.ACTION_PICK,
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ),
            )
            add(
                Intent(
                    Intent.ACTION_VIEW,
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                ),
            )
        }.map { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION) }

        for (intent in intents) {
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                return
            }
        }
    }

    private fun desiredLensFacing(cameraState: CameraState): Int {
        return if (currentValue(cameraState, ".lens") == "front") {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
    }

    private fun desiredResolutionValue(cameraState: CameraState): String? {
        return currentValue(cameraState, ".resolution", ".megapixels")
    }

    private fun isHighSpeedSelection(cameraState: CameraState): Boolean =
        selectedPipeline(cameraState) in setOf(com.mobiledivecontrol.core.CameraPipeline.HighSpeed,
            com.mobiledivecontrol.core.CameraPipeline.RegularUhd)

    private fun isEightKSelection(cameraState: CameraState): Boolean =
        selectedPipeline(cameraState) == com.mobiledivecontrol.core.CameraPipeline.EightK

    private fun isDirectCamera2Selection(cameraState: CameraState): Boolean =
        selectedPipeline(cameraState) in setOf(com.mobiledivecontrol.core.CameraPipeline.EightK,
            com.mobiledivecontrol.core.CameraPipeline.HighSpeed, com.mobiledivecontrol.core.CameraPipeline.RegularUhd)

    /** The live preview graph only cares whether direct constrained capture is armed. */
    private fun frameRateSessionKey(cameraState: CameraState): String? {
        val detachedRecorder = isDirectCamera2Selection(cameraState)
        val key = previewFrameRateSessionKey(currentValue(cameraState, ".frame_rate"), detachedRecorder)
        // Auto FPS is a repeating-request choice, except for the graphs that declare one fixed rate
        // to Samsung's HAL (HDR recorded straight into the encoder, SDR at 60 fps): there it selects the graph.
        return if (DIRECT_HDR_DEVICE && !detachedRecorder && key != null &&
            (directHdrVariableRate(cameraState) || declaredSdrVariableRate(cameraState))) {
            "$key-auto"
        } else key
    }

    /** Auto FPS varies the rate of a 16:9 HDR CameraX video, the only graph that can record direct. */
    private fun directHdrVariableRate(cameraState: CameraState): Boolean {
        val mode = cameraState.activeMode
        if (mode != com.mobiledivecontrol.core.CameraModeId.Video &&
            mode != com.mobiledivecontrol.core.CameraModeId.ProVideo) return false
        val fps = CameraCatalog.captureFrameRateFps(currentValue(cameraState, ".frame_rate")) ?: return false
        return autoFpsAllowsVariable(cameraState, fps) && currentValue(cameraState, ".aspect_ratio") == "16:9" &&
            resolvedSessionHdrLogMode(cameraState) == "HDR"
    }

    /** Auto FPS varies the rate of an unstabilized 16:9 SDR CameraX video that would otherwise declare 60 fps. */
    private fun declaredSdrVariableRate(cameraState: CameraState): Boolean {
        val mode = cameraState.activeMode
        if (mode != com.mobiledivecontrol.core.CameraModeId.Video &&
            mode != com.mobiledivecontrol.core.CameraModeId.ProVideo) return false
        val fps = CameraCatalog.captureFrameRateFps(currentValue(cameraState, ".frame_rate")) ?: return false
        return autoFpsAllowsVariable(cameraState, fps) && DirectHdrPolicy.declaredSdrFps(
            allowed = DECLARED_SDR_DEVICE,
            sdr = resolvedSessionHdrLogMode(cameraState) == "Off",
            uncropped16x9Video = currentValue(cameraState, ".aspect_ratio") == "16:9",
            stabilized = stabilizationGraphKey(cameraState) != "Off",
            fps = fps,
            variableRate = false,
        ) != null
    }

    private fun highSpeedResolutionSize(value: String?): Size? = when (value) {
        "HD 720p" -> Size(1280, 720)
        "FHD 1920×824" -> Size(1920, 824)
        "FHD" -> Size(1920, 1080)
        "QHD" -> Size(2560, 1440)
        "UHD 4K" -> Size(3840, 2160)
        else -> null
    }

    private fun videoQualitySelector(value: String?): QualitySelector {
        val requested = when (value) {
            "SD 480p" -> Quality.SD
            "HD 720p" -> Quality.HD
            "FHD" -> Quality.FHD
            "QHD" -> Quality.QHD
            "UHD 4K" -> Quality.UHD
            else -> Quality.HIGHEST
        }
        return QualitySelector.from(requested)
    }

    private fun qhdProfileSource(info: androidx.camera.core.CameraInfo): Int =
        if (Quality.QHD in Recorder.getVideoCapabilities(info).getSupportedQualities(DynamicRange.SDR))
            Recorder.VIDEO_CAPABILITIES_SOURCE_CAMCORDER_PROFILE else Recorder.VIDEO_CAPABILITIES_SOURCE_CODEC_CAPABILITIES

    @android.annotation.SuppressLint("RestrictedApi")
    private fun applyStillCrop(capture: ImageCapture, aspect: String?) {
        val view = if (aspect == "Full") previewView?.rootView else null
        val width = view?.width ?: 0
        val height = view?.height ?: 0
        if (aspect == lastStillAspect && width == lastStillViewWidth && height == lastStillViewHeight) return
        val ratio = when (aspect) {
            "4:3" -> Rational(4, 3)
            "1:1" -> Rational(1, 1)
            "16:9" -> Rational(16, 9)
            "Full" -> if (width > 0 && height > 0) Rational(maxOf(width, height), minOf(width, height)) else return
            else -> return
        }
        // A Galaxy JPEG can be 4000 x 2252 at 16:9. Use the stream for this lens and
        // source width. Limiting the match to eight lines accommodates JPEG alignment.
        val nativeHeight = if (aspect == "16:9" || aspect == "Full")
            nativeJpegCropHeight(boundStillWidth, ratio.toDouble(), boundJpegHeights) else null
        val measured = boundPhotoClass?.let { phoneResolutionProfile.jpegSize(it, aspect ?: return) }
        if (measured != null) {
            val source = capture.resolutionInfo?.resolution ?: return
            val (w, h) = measured
            val fits = w <= source.width && h <= source.height &&
                (aspect != "Full" || kotlin.math.abs(w.toDouble() / h - ratio.toDouble()) < 0.012)
            // CameraX 1.7 applies this buffer-space viewport in its JPEG save operation.
            // The ratio alone cannot express a centered 2992-square crop of a 4000x3000 image.
            val cropWidth = if (fits) w else minOf(source.width, (source.height * ratio.toDouble()).roundToInt())
            val cropHeight = if (fits) h else minOf(source.height, (source.width / ratio.toDouble()).roundToInt())
            val left = (source.width - cropWidth) / 2
            val top = (source.height - cropHeight) / 2
            capture.setViewPortCropRect(android.graphics.Rect(left, top, left + cropWidth, top + cropHeight))
        }
        capture.setCropAspectRatio(nativeHeight?.let { Rational(boundStillWidth, it) } ?: ratio)
        lastStillAspect = aspect
        lastStillViewWidth = width
        lastStillViewHeight = height
    }

    private fun exposureAssistMode(cameraState: CameraState): Int = when (
        currentValue(cameraState, ".exposure_display")
    ) {
        "Zebra ≥70 IRE" -> 1
        "Zebra ≥95 IRE" -> 2
        "False colour" -> 3
        else -> 0
    }

    private fun resolvedHdrLogMode(cameraState: CameraState): String {
        currentValue(cameraState, ".hdr_log")?.let { return it }
        if (currentValue(cameraState, ".log") == "On") {
            return "LOG"
        }
        val hdr = currentValue(cameraState, ".hdr")
        return if (hdr == "On" || hdr == "HDR") "HDR" else "Off"
    }

    private fun activePanoramaDynamicRangeProfile(): PanoramaDynamicRangeProfile =
        if (panoramaCaptureActive || PanoramaCaptureState.finalizing.value) {
            panoramaCaptureProfile
        } else {
            PanoramaDynamicRangeProfile.fromSetting(resolvedHdrLogMode(latestState))
        }

    private fun resolvedSessionHdrLogMode(cameraState: CameraState): String {
        // A wide-dynamic-range session here means a 10-bit VideoCapture surface. Still modes
        // such as Panorama must retain ImageAnalysis, so their HDR/LOG choices stay request- and
        // stitch-level controls rather than switching to the video-only maximum-information graph.
        return if (
            isHighSpeedSelection(cameraState) ||
            cameraState.activeMode.captureType != CameraCaptureType.Video
        ) {
            "Off"
        } else {
            resolvedHdrLogMode(cameraState)
        }
    }

    private fun samsungLogAcquisitionCalibration(cameraState: CameraState) =
        SamsungLogProfile.acquisitionCalibration(
            deviceModel = Build.MODEL.orEmpty(),
            lensValue = currentValue(cameraState, ".lens"),
        ).takeIf { resolvedHdrLogMode(cameraState) == "LOG" && !usesNativeLogRecorder(cameraState) }

    private fun playPanoramaActionSound(sound: Int) {
        if (currentValue(latestState, ".shutter_sound") != "On") return
        runCatching { panoramaActionSound.play(sound) }
    }

    private fun portraitPhotoLook(state: CameraState) = PortraitPhotoLook(
        state.settingValues["portrait.background_effect"] ?: "Blur",
        state.settingValues["portrait.effect_strength"]?.toIntOrNull()?.coerceIn(0, 7)
            ?: CameraCatalog.defaultSettingValues.getValue("portrait.effect_strength").toInt(),
    )

    private fun gestureRecognizer() = pointingRecognizer ?: PointingGestureRecognizer(context) { x, confidence ->
        if (!latestState.recording) onPointingGesture?.invoke(PointingGesture(x, horizontalFovDegrees(), confidence))
    }.also { pointingRecognizer = it }

    /** Some extension sessions expose only Preview and JPEG. Sample their displayed texture
     * for the compass gesture at a bounded rate with at most one recognition outstanding. */
    private fun sampleVendorPortraitGesture(view: PreviewView, generation: Long) {
        if (onPointingGesture == null || latestState.recording || !CameraCatalog.pointingGestureArmed(latestState)) return
        val texture = view.getChildAt(0) as? android.view.TextureView ?: return
        val now = SystemClock.uptimeMillis()
        if (!texture.isAvailable || texture.width <= 0 || texture.height <= 0 ||
            now - lastVendorGestureMs < 100 || !vendorGestureBusy.compareAndSet(false, true)) return
        lastVendorGestureMs = now
        val scale = 320f / maxOf(texture.width, texture.height)
        val frame = runCatching {
            texture.getBitmap((texture.width * scale).toInt().coerceAtLeast(1), (texture.height * scale).toInt().coerceAtLeast(1))
        }.getOrNull()
        if (frame == null) {
            vendorGestureBusy.set(false)
            return
        }
        focusAssistExecutor.execute {
            try {
                if (generation == cameraBindGeneration && samsungPortrait != null && onPointingGesture != null) {
                    gestureRecognizer().analyzePreviewBitmap(frame)
                }
            } finally {
                if (!frame.isRecycled) frame.recycle()
                vendorGestureBusy.set(false)
            }
        }
    }

    private fun requestsSamsungBlur(state: CameraState): Boolean =
        state.activeMode == com.mobiledivecontrol.core.CameraModeId.Portrait &&
            Build.MANUFACTURER.equals("samsung", ignoreCase = true) &&
            portraitPhotoLook(state).let { it.name == "Blur" && it.level > 0 } &&
            samsungBokehHonoursEv(state)

    /**
     * An EV the BOKEH session would drop keeps Portrait on the app's own blur, which applies the
     * full vendor EV range as legacy did. Until a lens's extension has been resolved, only 0 EV
     * (Auto included) is known to be honoured. Crossing that boundary changes captureGraphKey,
     * so the graph swaps behind the existing transition cover.
     */
    private fun samsungBokehHonoursEv(state: CameraState): Boolean {
        val ev = currentValue(state, ".exposure")?.toFloatOrNull() ?: 0f
        if (ev == 0f) return true
        return resolvedBokehByLens[selectedLensValue(state)]?.honoursEv(ev) == true
    }

    private fun updatePortraitEffect(state: CameraState, shader: PortraitFrameShader) {
        shader.effect = when (currentValue(state, ".background_effect")) {
            "Big circle" -> 2
            "Colour point" -> 3
            "Glitch" -> 4
            else -> 1
        }
        shader.strength = (currentValue(state, ".effect_strength")?.toFloatOrNull() ?: 4f).coerceIn(0f, 7f) / 7f
    }

    private class ResolvedCatalog(val settings: List<CameraSettingSpec>) {
        // The historic aliases are resolved in catalog order, once per settings list.
        val exposure = settings.firstOrNull {
            it.id.endsWith(".exposure_compensation") || it.id.endsWith(".exposure_value") || it.id.endsWith(".exposure")
        }
        val bySuffix = buildMap {
            for (spec in settings) {
                val dot = spec.id.lastIndexOf('.')
                if (dot >= 0) putIfAbsent(spec.id.substring(dot), spec)
            }
        }
    }
    private class CatalogSelection(val state: CameraState, val catalog: ResolvedCatalog)
    @Volatile private var catalogSelection: CatalogSelection? = null

    private fun catalogFor(cameraState: CameraState): ResolvedCatalog {
        val last = catalogSelection
        if (last != null && last.state === cameraState) return last.catalog
        val settings = CameraCatalog.settingsFor(cameraState)
        val catalog = if (last != null && last.catalog.settings === settings) last.catalog else ResolvedCatalog(settings)
        catalogSelection = CatalogSelection(cameraState, catalog)
        return catalog
    }

    private fun currentValue(cameraState: CameraState, suffix: String): String? =
        catalogFor(cameraState).bySuffix[suffix]?.let { CameraCatalog.currentValue(cameraState, it) }

    private fun exposureValue(state: CameraState): String? =
        catalogFor(state).exposure?.let { CameraCatalog.currentValue(state, it) }

    private fun currentValue(cameraState: CameraState, vararg suffixes: String): String? {
        // Several legacy alternatives can match; preserve the first match in catalog order.
        val spec = catalogFor(cameraState).settings.firstOrNull { setting -> suffixes.any { setting.id.endsWith(it) } }
            ?: return null
        return CameraCatalog.currentValue(cameraState, spec)
    }

    private fun captureGraphKey(cameraState: CameraState): String? =
        detachedStillCaptureOutput?.let { "detached-still:${it.name}" }
            ?: "ready-still:${readyStillOutput(cameraState).name}:codec=${currentValue(cameraState, ".video_format")}" +
                ":portrait=${cameraState.activeMode == com.mobiledivecontrol.core.CameraModeId.PortraitVideo}" +
                ":portraitPhoto=${cameraState.activeMode == com.mobiledivecontrol.core.CameraModeId.Portrait}" +
                (if (requestsSamsungBlur(cameraState)) ":samsungBokeh=${selectedLensValue(cameraState)}" else "") +
                // The CameraX Recorder is immutable: an explicit Video bitrate selects its own graph.
                (cameraXVideoBitrateBps(cameraState)?.let { ":bitrate=$it" } ?: "")

    private fun readyStillOutput(cameraState: CameraState): StillCaptureOutput =
        if (cameraState.activeMode.captureType == CameraCaptureType.Photo) {
            livePreviewCaptureOutput(
                stillCaptureOutput(currentValue(cameraState, ".save_format")),
                previewAssistanceRequired = isFocusAssistEnabled(cameraState) || exposureAssistMode(cameraState) != 0,
            )
        } else StillCaptureOutput.Jpeg

    private fun oceanModeEnabled(cameraState: CameraState): Boolean =
        currentValue(cameraState, ".ocean_mode") == "On"

    private fun underwaterModeEnabled(cameraState: CameraState): Boolean =
        oceanModeEnabled(cameraState) || CameraCatalog.isWhiteBalanceAutoUnderwater(
            currentValue(cameraState, ".white_balance"),
        )

    /**
     * The explicit white point this frame must carry, or null while the HAL's own AWB owns colour.
     *
     * Mirrors [populateSessionLook]'s precedence exactly — Auto Underwater / Ocean Mode, then an
     * underwater filter, then a manual kelvin (or Food's tone) — so every request writer that
     * cannot share that function (the direct 8K recorder) renders the same white point.
     */
    private fun explicitWhitePointColour(
        cameraState: CameraState,
    ): Pair<RggbChannelVector, android.hardware.camera2.params.ColorSpaceTransform?>? {
        if (underwaterModeEnabled(cameraState)) {
            return if (underwaterCommandSolution != null) underwaterWhiteBalanceColour(cameraState) else null
        }
        activeFilterColour(cameraState)?.let { return it }
        val kelvin = resolvedWhiteBalanceValue(cameraState)?.removeSuffix("K")?.toIntOrNull() ?: return null
        return manualWbColour(kelvin)
    }

    /**
     * Whether HDR may be requested as CONTROL_SCENE_MODE_HDR on this frame.
     *
     * Camera2 contract: while CONTROL_MODE is USE_SCENE_MODE the device IGNORES CONTROL_AWB_MODE
     * (HDR is not FACE_PRIORITY), so AWB_MODE_OFF + COLOR_CORRECTION_GAINS never reach the image.
     * Any explicit white point — a manual kelvin, Food's tone, Auto Underwater / Ocean Mode
     * (including its AWB bootstrap, so the hand-over never flips CONTROL_MODE mid-stream), or an
     * underwater filter — therefore keeps CONTROL_MODE_AUTO. Pro photo defaults "HDR photo" to
     * On, which is exactly why white balance adjusted in Pro Video but did nothing in Pro photo.
     * Video HDR keeps its 10-bit session; only the redundant scene request is dropped.
     */
    private fun sceneHdrAllowed(cameraState: CameraState): Boolean =
        !underwaterModeEnabled(cameraState) &&
            activeFilterDepthMeters(cameraState) == null &&
            resolvedWhiteBalanceValue(cameraState)?.removeSuffix("K")?.toIntOrNull() == null

    /** Food has a relative tone control instead of a Kelvin dial; both use one renderer. */
    private fun resolvedWhiteBalanceValue(cameraState: CameraState): String? =
        currentValue(cameraState, ".white_balance")
            ?: foodColourTemperatureKelvin(currentValue(cameraState, ".color_temperature"))
                ?.let { "${it}K" }

    private fun assignBackLensLabels(profile: BackCameraProfile): Map<String, PhysicalLensProfile> {
        val sortedLenses = profile.physicalLenses.sortedBy { lens -> lens.focalLengthMm }
        if (sortedLenses.isEmpty()) {
            return emptyMap()
        }
        val mainLens = sortedLenses.minByOrNull { lens ->
            abs(lens.focalLengthMm - profile.logicalFocalLengthMm) + if (lens.supportsManualFocus) 0f else 100f
        } ?: sortedLenses.first()
        val assignments = linkedMapOf<String, PhysicalLensProfile>()
        assignments["1x"] = mainLens
        // 2x is a digital crop on the main lens sensor — same physical camera
        assignments["2x"] = mainLens

        sortedLenses
            .filter { lens -> lens.focalLengthMm < mainLens.focalLengthMm - 0.1f }
            .minByOrNull { lens -> lens.focalLengthMm }
            ?.let { ultraWideLens -> assignments["0.6x"] = ultraWideLens }

        val teleLenses = sortedLenses.filter { lens -> lens.focalLengthMm > mainLens.focalLengthMm + 0.25f }
        when (teleLenses.size) {
            0 -> Unit
            1 -> assignments["3x"] = teleLenses.first()
            else -> {
                assignments["3x"] = teleLenses.first()
                assignments["5x"] = teleLenses.last()
            }
        }
        return assignments
    }

    private fun buildLensFocusCapabilities(
        assignments: Map<String, PhysicalLensProfile>,
    ): Map<String, LensFocusCapabilityProfile> {
        return assignments.mapValues { (lensValue, profile) ->
            LensFocusCapabilityProfile(
                lensValue = lensValue,
                transport = resolveManualFocusTransport(lensValue, profile),
                minFocusDistance = profile.minFocusDistance,
                vendorFocusLensRange = profile.vendorFocusLensRange,
                vendorFocusCalibration = profile.vendorFocusCalibration,
                calibrationCameraId = profile.physicalCameraId ?: profile.logicalCameraId,
            )
        }
    }

    private fun resolveManualFocusTransport(
        lensValue: String,
        profile: PhysicalLensProfile,
    ): ManualFocusTransport {
        val hasVendorRange = profile.vendorFocusLensRange?.let { it.last > it.first } == true
        val hasAutofocusMotor = profile.afModes.any { mode ->
            mode == CameraMetadata.CONTROL_AF_MODE_AUTO ||
                mode == CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE ||
                mode == CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO ||
                mode == CameraMetadata.CONTROL_AF_MODE_MACRO
        }
        return when {
            // Main lens and its 2x crop: prefer Hybrid when a vendor lens-position range
            // exists. The public diopter key is HAL-clamped to LENS_INFO_MINIMUM_FOCUS_DISTANCE
            // (10 diopters = 10 cm on the S24 main lens) while the vendor key drives the full
            // VCM travel — the native camera's closer minimum focus lives in that gap. The
            // diopter leg stays in every request as fallback for HALs ignoring vendor tags.
            lensValue == "1x" && profile.minFocusDistance > 0f && hasVendorRange -> ManualFocusTransport.Hybrid
            lensValue == "1x" && profile.minFocusDistance > 0f -> ManualFocusTransport.PublicDiopter
            lensValue == "2x" && isMainLensProfile(profile) && profile.minFocusDistance > 0f && hasVendorRange -> ManualFocusTransport.Hybrid
            lensValue == "2x" && isMainLensProfile(profile) && profile.minFocusDistance > 0f -> ManualFocusTransport.PublicDiopter
            // Telephoto lenses: Samsung HAL requires BOTH diopter + vendor lens position
            // to reliably control the full focus range. PublicDiopter alone is ignored/clamped
            // by the HAL, causing blurry images at close focus distances.
            lensValue in setOf("3x", "5x") && profile.minFocusDistance > 0f && hasVendorRange -> ManualFocusTransport.Hybrid
            lensValue in setOf("3x", "5x") && profile.minFocusDistance > 0f -> ManualFocusTransport.PublicDiopter
            lensValue in setOf("3x", "5x") && hasVendorRange -> ManualFocusTransport.SamsungLensPosition
            // Other lenses: use diopter when available
            profile.minFocusDistance > 0f -> ManualFocusTransport.PublicDiopter
            hasVendorRange && hasAutofocusMotor -> ManualFocusTransport.SamsungLensPosition
            else -> ManualFocusTransport.Fixed
        }
    }

    private fun isMainLensProfile(profile: PhysicalLensProfile): Boolean {
        val mainLens = backLensAssignments["1x"] ?: return false
        return (profile.physicalCameraId ?: profile.logicalCameraId) ==
            (mainLens.physicalCameraId ?: mainLens.logicalCameraId)
    }

    private fun selectedFocusCapability(cameraState: CameraState): LensFocusCapabilityProfile? {
        val lensValue = selectedLensValue(cameraState)
        if (lensValue == "front") {
            return LensFocusCapabilityProfile(
                lensValue = lensValue,
                transport = if (frontCameraMinFocusDistance > 0f) {
                    ManualFocusTransport.PublicDiopter
                } else {
                    ManualFocusTransport.Fixed
                },
                minFocusDistance = frontCameraMinFocusDistance,
            )
        }
        if (lensValue == "Auto") {
            // Auto mode uses the logical camera — focus through logical camera's capabilities.
            if (backCameraProfile == null) return null
            val mainProfile = backLensAssignments["1x"]
            val logicalMinFocus = mainProfile?.minFocusDistance ?: deviceMinFocusDistance
            // The logical camera routes 1x-zoom requests to the main lens, so Auto inherits
            // the main lens's vendor focus range — without it, Auto (the default lens) stays
            // clamped to the public 10 cm floor that the dedicated 1x escapes.
            val vendorRange = mainProfile?.vendorFocusLensRange?.takeIf { it.last > it.first }
            return LensFocusCapabilityProfile(
                lensValue = "Auto",
                transport = when {
                    logicalMinFocus > 0f && vendorRange != null -> ManualFocusTransport.Hybrid
                    logicalMinFocus > 0f -> ManualFocusTransport.PublicDiopter
                    else -> ManualFocusTransport.Fixed
                },
                minFocusDistance = logicalMinFocus,
                vendorFocusLensRange = vendorRange,
                vendorFocusCalibration = mainProfile?.vendorFocusCalibration.orEmpty(),
                calibrationCameraId = mainProfile?.let { it.physicalCameraId ?: it.logicalCameraId },
            )
        }
        return lensFocusCapabilities[lensValue]
            ?: selectedLensProfile(cameraState)?.let { profile ->
                LensFocusCapabilityProfile(
                    lensValue = lensValue,
                    transport = resolveManualFocusTransport(lensValue, profile),
                    minFocusDistance = profile.minFocusDistance,
                    vendorFocusLensRange = profile.vendorFocusLensRange,
                    vendorFocusCalibration = profile.vendorFocusCalibration,
                    calibrationCameraId = profile.physicalCameraId ?: profile.logicalCameraId,
                )
            }
    }

    private fun manualFocusRequestFor(cameraState: CameraState): ManualFocusRequest? {
        val normalizedFocus = manualFocusNormalized(cameraState) ?: return null
        val capability = selectedFocusCapability(cameraState) ?: return null
        if (!capability.supportsManualFocus) {
            return null
        }
        // NATIVE-PARITY FOCUS LAW — established by decompiling the Samsung Camera app
        // (Pro / Pro Video manual focus) and verified key by key:
        //
        //   * It NEVER writes CaptureRequest.LENS_FOCUS_DISTANCE (the public key is assigned
        //     to a dead local and dropped). It writes the vendor key
        //     samsung.android.lens.focusLensPos, paired with CONTROL_AF_MODE = OFF.
        //   * Its endpoints come from samsung.android.lens.info.focusLensInfo (1..4095 here),
        //     NOT from LENS_INFO_MINIMUM_FOCUS_DISTANCE — that is exactly how it focuses
        //     closer (~5.8 cm) than the public key's 10 cm clamp.
        //   * Its dial is a NORMALIZED INDEX mapped LINEARLY onto that actuator range
        //     (MakerParameter.getAfLensPosition): step 0 -> max (macro), last -> min (far).
        //
        // The device's own focusCalibration table proves the actuator is linear in DIOPTERS
        // (DAC ~= 666 + 198.5 x diopters), so a linear dial gives uniform optical change per
        // step — which is why native feels even end to end. A metres dial (1/v) does not: it
        // moves ~90x more optically per step at 0.10 than at 0.90.
        val vendorRange = capability.vendorFocusLensRange?.takeIf { it.last > it.first }
        // The vendor lens-position key is a SESSION parameter on this HAL: written into a
        // repeating request it is faithfully echoed back in every CaptureResult while the lens
        // never moves (proven by watching samsung.android.lens.info.currentInfo[3], which does
        // track under AF). So it rides the bind-time Extender only, and the LIVE control — the
        // one the wheel drives frame to frame — is the public key, which does move the lens.
        // DISABLED, deliberately: writing it at bind time while the public key drives the live
        // request gives the HAL two authorities for one actuator, and the lens then lands
        // somewhere between them (measured: dial 0.00 reporting 5.07 D, dial 0.75 reporting
        // 10 D — scrambled). One authority only. The mapping helper is kept for the day the
        // vendor path can be driven per-frame (see samsung.android.control.shootingMode).
        // The vendor lens-position key is unreachable from here, and that is a platform limit,
        // not a tuning choice: in a repeating request this HAL echoes it back untouched while
        // the lens ignores it (with or without samsung.android.control.shootingMode), and
        // CameraX's interop options are folded into the repeating request rather than the
        // session parameters, so there is no way to install it at configure time either.
        // Consequence: our near limit is LENS_INFO_MINIMUM_FOCUS_DISTANCE (10 cm here) while
        // the stock app's privileged path reaches ~5.8 cm. Everything from 10 cm to infinity
        // is ours, linear in diopters, and moves live.
        // Every route to the vendor lens-position key has been tried on this HAL and all are
        // echoed-but-ignored: repeating request (ours and CameraX's), bind-time interop options,
        // the focusLensPosStall variant, samsung.android.control.shootingMode = 35 alongside, and
        // samsung.android.control.cameraClient = 0 (the class Samsung's own camera declares).
        // The gate is not a request tag. Until a route is found, the public key owns focus and
        // our near limit is LENS_INFO_MINIMUM_FOCUS_DISTANCE.
        @Suppress("UNUSED_EXPRESSION")
        vendorRange
        val vendorLensPosition: Int? = null
        // Linear in DIOPTERS, which is the same law native's dial follows (its actuator range
        // is linear in diopters), so the feel matches: uniform optical change per step.
        // The dial spans the lens's REAL travel, not its declared travel.
        //
        // LENS_INFO_MINIMUM_FOCUS_DISTANCE (10 dpt = 10 cm here) turns out to be a declaration,
        // not an enforced ceiling: this HAL passes larger values straight through to the
        // actuator. Measured — asking 17.3 dpt parks the lens at DAC 4088 ≈ 5.8 cm, which is
        // the stock camera's own bottom stop. We had never seen it because we coerced our own
        // request to the declared value before sending it; the clamp was ours, not the HAL's.
        // A pull leaving AF beyond calibrated infinity carries its decaying residual here too.
        val diopters = lensCalibration(capability).travel?.diopters(normalizedFocus, focusSlewResidualFor(normalizedFocus))
        // Samsung writes no Qualcomm focus-value key; neither do we.
        val vendorFocusValue: Float? = null
        if (diopters == null && vendorLensPosition == null) {
            return null
        }
        return ManualFocusRequest(
            normalizedFocus = normalizedFocus,
            transport = capability.transport,
            diopters = diopters,
            vendorLensPosition = vendorLensPosition,
            vendorFocusValue = vendorFocusValue,
        )
    }

    private fun vendorFocusLensInfoKey(): CameraCharacteristics.Key<IntArray>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return null
        }
        return CameraCharacteristics.Key("samsung.android.lens.info.focusLensInfo", IntArray::class.java)
    }

    private fun vendorFocusCalibrationKey(): CameraCharacteristics.Key<IntArray>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return null
        }
        return CameraCharacteristics.Key("samsung.android.lens.info.focusCalibration", IntArray::class.java)
    }

    private fun vendorFocusLensRange(characteristics: CameraCharacteristics): IntRange? {
        val info = vendorFocusLensInfoKey()?.let(characteristics::get) ?: return null
        if (info.size < 2) {
            return null
        }
        val start = info[0]
        val end = info[1]
        return if (end > start) start..end else null
    }

    private fun vendorFocusCalibration(characteristics: CameraCharacteristics): List<Int> {
        return vendorFocusCalibrationKey()?.let(characteristics::get)?.toList().orEmpty()
    }

    private fun vendorFocusValueKey(): CaptureRequest.Key<Float>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return null
        }
        return CaptureRequest.Key("org.quic.camera.focusvalue.FocusValue", Float::class.javaObjectType)
    }

    /**
     * Per-request lens drive. Field-verified on the S24: plain focusLensPos only takes
     * effect as a SESSION parameter (bind-time Camera2Interop) and is echoed but ignored
     * in mid-session repeating requests — the lens froze on every wheel change until the
     * Stall variant was added. focusLensPosStall moves the lens per request.
     */
    private fun vendorFocusLensPosStallKey(): CaptureRequest.Key<Int>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return try {
            CaptureRequest.Key("samsung.android.lens.focusLensPosStall", Int::class.javaObjectType)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * `samsung.android.control.cameraClient` — the HAL classifies its callers. Samsung's own
     * camera declares CAMERA_CLIENT_SAMSUNG_DEFAULT(0); a CameraX app is CAMERA_CLIENT_CAMERA_X(3)
     * (DeviceConfiguration.Parameters.CameraClient in the stock app; the public Samsung camera SDK
     * declares 0 for SDK clients and 4 for VIP clients).
     */
    private fun vendorCameraClientKey(): CaptureRequest.Key<Int>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return try {
            CaptureRequest.Key("samsung.android.control.cameraClient", Int::class.javaObjectType)
        } catch (_: Exception) {
            null
        }
    }

    /** `samsung.android.control.shootingMode` — 5 = Pro, 35 = Pro Video in Samsung's own app. */
    private fun vendorShootingModeKey(): CaptureRequest.Key<Int>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return try {
            CaptureRequest.Key("samsung.android.control.shootingMode", Int::class.javaObjectType)
        } catch (_: Exception) {
            null
        }
    }

    /** `samsung.android.lens.info.currentInfo` — element 3 is the live lens position. */
    private val vendorLensCurrentInfoKey: CaptureResult.Key<IntArray>? by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) null else try {
            CaptureResult.Key("samsung.android.lens.info.currentInfo", IntArray::class.java)
        } catch (_: Exception) {
            null
        }
    }

    private fun vendorFocusLensPositionKey(): CaptureRequest.Key<Int>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return null
        }
        return CaptureRequest.Key("samsung.android.lens.focusLensPos", Int::class.javaObjectType)
    }

    private fun vendorFocusMapEnabledKey(): CaptureRequest.Key<Byte>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return null
        }
        return CaptureRequest.Key(
            "org.codeaurora.qcamera3.sessionParameters.EnableAFFocusMap",
            Byte::class.javaObjectType,
        )
    }

    private fun runningPhysicalCameraId(result: TotalCaptureResult): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return null
        }
        val key = CaptureResult.Key("samsung.android.control.runningPhysicalId", ByteArray::class.java)
        return result.get(key)?.decodeAsciiId()
    }

    private fun samsungFocusLensPosition(result: TotalCaptureResult): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return null
        }
        val key = CaptureResult.Key("samsung.android.lens.focusLensPos", Int::class.javaObjectType)
        return result.get(key)
    }

    private fun selectedCameraIdForBinding(cameraState: CameraState, lensFacing: Int): String? {
        if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
            return frontCameraId
        }
        if ((CameraCatalog.captureFrameRateFps(currentValue(cameraState, ".frame_rate")) ?: 0) >= 100) {
            val physical = selectedLensProfile(cameraState)?.physicalCameraId
            if (physical != null && physical in context.getSystemService(CameraManager::class.java).cameraIdList)
                return physical
        }
        val selectedStillOutput = detachedStillCaptureOutput ?: readyStillOutput(cameraState)
        if (selectedStillOutput == StillCaptureOutput.Raw ||
            selectedStillOutput == StillCaptureOutput.RawJpeg
        ) {
            // CameraX derives RAW dimensions from the selected CameraInfo. Pinning camera 0's
            // 4080x3060 RAW stream to ultrawide camera 2 (4000x3000) is rejected by Samsung.
            // Open the selected public sensor for the still transaction so RAW metadata and
            // dimensions belong to that sensor. The surface-release gate serializes the switch.
            selectedLensProfile(cameraState)?.physicalCameraId?.let { physicalId ->
                val available = cameraProvider?.availableCameraInfos.orEmpty().any {
                    Camera2CameraInfo.from(it).cameraId == physicalId
                }
                if (available && physicalId !in failedDirectPhysicalCameraIds) return physicalId
            }
        }
        // Keep every rear lens on the same logical multi-camera device. Selecting public camera
        // 2/5/6 directly makes CameraX open a second Camera2CameraImpl while camera 0 is still
        // asynchronously closing; on the S24 the replacement then remains PENDING_OPEN forever.
        // bindCamera() pins Preview/ImageCapture/Analysis to the requested physical camera ID via
        // Camera2Interop, so this preserves the exact 0.6x/1x/2x/3x sensor and focus routing while
        // avoiding a cross-device close/open race. A non-logical device falls back to its only
        // physical/public camera ID.
        return backCameraProfile?.logicalCameraId
            ?: selectedLensProfile(cameraState)?.physicalCameraId
    }

    private fun selectedLensValue(cameraState: CameraState): String {
        return currentValue(cameraState, ".lens") ?: "Auto"
    }


    /**
     * Only a physical stream target changes the CameraX graph. Rear AF lens labels all share the
     * logical camera and are routed by CONTROL_ZOOM_RATIO without a black configureStreams gap.
     */
    private fun physicalStreamGraphKey(cameraState: CameraState): String {
        val lensValue = selectedLensValue(cameraState)
        if (lensValue == "front") return "front"
        val pinned = shouldPinPhysicalCameraStream(
            mode = cameraState.activeMode,
            manualFocusRequested = manualFocusRequestFor(cameraState) != null,
        )
        if (!pinned) return "rear-logical"
        val profile = selectedLensProfile(cameraState)
        return "rear-physical:${profile?.physicalCameraId ?: profile?.logicalCameraId ?: "default"}"
    }

    private fun selectedLensProfile(cameraState: CameraState): PhysicalLensProfile? {
        val lensValue = selectedLensValue(cameraState)
        if (lensValue == "front") {
            return null
        }
        // "Auto" mode: use no specific physical lens — let the logical camera manage it
        if (lensValue == "Auto") {
            return null
        }
        return when (lensValue) {
            "0.6x" -> backLensAssignments["0.6x"] ?: backLensAssignments["1x"]
            "1x" -> backLensAssignments["1x"] ?: backLensAssignments["2x"] ?: backLensAssignments["3x"] ?: backLensAssignments["0.6x"]
            "2x" -> backLensAssignments["2x"] ?: backLensAssignments["1x"] ?: backLensAssignments["3x"]
            "3x" -> backLensAssignments["3x"] ?: backLensAssignments["2x"] ?: backLensAssignments["1x"]
            "5x" -> backLensAssignments["5x"] ?: backLensAssignments["3x"] ?: backLensAssignments["2x"] ?: backLensAssignments["1x"]
            else -> backLensAssignments["1x"] ?: backLensAssignments.values.firstOrNull()
        }
    }

    private fun effectiveManualFocusNormalized(cameraState: CameraState): Double? {
        return manualFocusRequestFor(cameraState)?.normalizedFocus
    }

    private fun requestedZoomRatio(lensValue: String): Double {
        if (lensValue == "front") {
            return 1.0
        }
        // When binding to the logical camera with setPhysicalCameraId, Samsung's HAL
        // still needs CONTROL_ZOOM_RATIO to match the physical sensor so that
        // LENS_FOCUS_DISTANCE and AF commands are routed to the correct sensor.
        // Without this, focus commands go to the 1x wide sensor even when viewing 3x.
        return when (lensValue) {
            "0.6x" -> 0.6  // logical multi-camera ratio routes to the ultrawide sensor
            "1x" -> 1.0
            "2x" -> 2.0    // digital crop on main sensor
            "3x" -> 3.0    // telephoto: must match so HAL routes focus to telephoto sensor
            "5x" -> 5.0    // periscope: must match so HAL routes focus to periscope sensor
            "Auto" -> 1.0  // Auto mode: HAL manages lens switching, start at 1x
            else -> 1.0
        }
    }

    private fun nativeZoomRatio(cameraState: CameraState, boundCamera: Camera): Float {
        nativeZoomOverride?.let { return it }
        val lens = selectedLensValue(cameraState)
        val requestedZoom = slowMotionZoom.resolve(lens, requestedZoomRatio(lens).toFloat()).toDouble()
        val zoomState = boundCamera.cameraInfo.zoomState.value
        val minZoom = zoomState?.minZoomRatio?.toDouble() ?: 1.0
        val maxZoom = zoomState?.maxZoomRatio?.toDouble() ?: 8.0
        return requestedZoom.coerceIn(minZoom, maxZoom).toFloat()
    }

    private fun applyNativeZoom(
        builder: CaptureRequestOptions.Builder,
        cameraState: CameraState,
        boundCamera: Camera,
    ) {
        val zoomRatio = nativeZoomRatio(cameraState, boundCamera)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_ZOOM_RATIO, zoomRatio)
            return
        }
        cameraActiveArrayRect(boundCamera)?.let { activeArray ->
            builder.setCaptureRequestOption(
                CaptureRequest.SCALER_CROP_REGION,
                cropRegionForZoom(activeArray, zoomRatio),
            )
        }
    }

    private fun applyNativeZoom(
        builder: CaptureRequest.Builder,
        cameraState: CameraState,
        boundCamera: Camera,
    ) {
        val zoomRatio = nativeZoomRatio(cameraState, boundCamera)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomRatio)
            return
        }
        cameraActiveArrayRect(boundCamera)?.let { activeArray ->
            builder.set(
                CaptureRequest.SCALER_CROP_REGION,
                cropRegionForZoom(activeArray, zoomRatio),
            )
        }
    }

    private fun manualFocusNormalized(cameraState: CameraState): Double? {
        return currentValue(cameraState, ".manual_focus")
            ?.takeUnless { it == "AF" }
            ?.toDoubleOrNull()
            ?.coerceIn(0.0, 1.0)
    }

    /**
     * Map normalized focus (0=close/macro, 1=far/infinity) to diopter value.
     * Applies the user-selected focus curve (Linear, SquareRoot, or Logarithmic)
     * for perceptually smooth control.
     */
    private fun focusDistanceFor(
        normalizedFocus: Double,
        minFocusDistance: Float = deviceMinFocusDistance,
        curveMode: FocusCurveMode = currentFocusCurveMode(),
    ): Float {
        val clamped = normalizedFocus.coerceIn(0.0, 1.0)
        // 0 = close (macro, max diopters), 1 = far (infinity, 0 diopters)
        val curved = focusCurveFraction(1.0 - clamped, curveMode)
        return (minFocusDistance * curved.toFloat())
            .coerceIn(0f, minFocusDistance)
    }

    /**
     * The dial value is the subject distance in meters; 1.00 means infinity. Values
     * closer than the lens's public floor clamp to it (the vendor macro tail takes over
     * below on lenses that have one). This is the Samsung native MF slider's law.
     */
    private fun metersLawDiopters(normalizedFocus: Double, minFocusDistance: Float): Float {
        val v = normalizedFocus.coerceIn(0.0, 1.0)
        if (v >= 1.0) return 0f
        return (1.0 / v.coerceAtLeast(1.0 / minFocusDistance))
            .toFloat()
            .coerceIn(0f, minFocusDistance)
    }

    /**
     * Ramp level (1 slowest … 100 fastest) to a full-rack duration.
     *
     * Geometric rather than linear, so the slider's feel is even: each step changes the pace by
     * the same PROPORTION. A linear map would spend most of its travel among durations the eye
     * cannot tell apart and cram the interesting slow end into a few clicks.
     */
    private fun rampDurationForLevel(level: Int): Long {
        val t = (level.coerceIn(1, 100) - 1) / 99.0
        val ratio = RACK_FASTEST_MS.toDouble() / RACK_SLOWEST_MS.toDouble()
        return (RACK_SLOWEST_MS * Math.pow(ratio, t)).toLong().coerceIn(RACK_FASTEST_MS, RACK_SLOWEST_MS)
    }

    /**
     * Diopters at the far end of this lens's mechanical travel.
     *
     * Samsung publishes a per-unit calibration table (distance-cm, actuator-code pairs) and the
     * actuator's own range. Fitting the pairs gives code = a + b·diopters, and evaluating it at
     * the range's near end gives the closest plane the glass can actually reach — the same one
     * the stock app's bottom stop lands on. Devices without the table fall back to the declared
     * LENS_INFO_MINIMUM_FOCUS_DISTANCE, which is the honest limit when we cannot do better.
     */
    /** Least-squares fit of the lens's calibration table: actuatorCode = intercept + slope·diopters. */
    private fun focusCalibrationFit(capability: LensFocusCapabilityProfile): Pair<Double, Double>? {
        val points = capability.vendorFocusCalibration
            .chunked(2)
            .filter { it.size == 2 && it[0] > 0 && it[1] > 0 }
            .map { pair -> 100.0 / pair[0] to pair[1].toDouble() }
        if (points.size < 2) return null
        val meanD = points.sumOf { it.first } / points.size
        val meanC = points.sumOf { it.second } / points.size
        val varD = points.sumOf { (it.first - meanD) * (it.first - meanD) }
        if (varD <= 0.0) return null
        val slope = points.sumOf { (it.first - meanD) * (it.second - meanC) } / varD
        if (slope <= 0.0) return null
        return slope to (meanC - slope * meanD)
    }

    /**
     * Where the lens actually is, as a dial value.
     *
     * Read from the actuator position rather than the reported focus distance: while autofocus
     * runs, the HAL reports distance saturated at its DECLARED minimum (10 dpt) even though the
     * glass is well past it. Seeding a pull from that number made leaving AF lurch outward to
     * 10 cm and then come back — the judder. The actuator position never lies.
     */
    private fun dialValueForCurrentLens(capability: LensFocusCapabilityProfile): Double? {
        val diopters = actuatorDiopters(capability) ?: return null
        return lensCalibration(capability).travel?.dial(diopters)
    }

    /** The same actuator reading in diopters, before the dial clamps it to the calibrated curve. */
    private fun actuatorDiopters(capability: LensFocusCapabilityProfile): Double? {
        val pos = lastObservedVendorLensPos ?: return null
        val (slope, intercept) = lensCalibration(capability).fit ?: return null
        return (pos - intercept) / slope
    }

    private data class LensCalibration(
        val capability: LensFocusCapabilityProfile,
        val fit: Pair<Double, Double>?,
        val travel: OpticalFocusTravel?,
    )

    @Volatile private var lastCalibration: LensCalibration? = null

    // A bench measurement belongs to one handset and optical module. Keep it
    // out of cloud backup and ignore it after a module or calibration change.
    private val measuredInfinity by lazy {
        val values = java.util.Properties()
        val file = File(context.noBackupFilesDir, "optical-infinity.properties")
        if (file.isFile && file.length() in 1L..4096L) runCatching {
            file.inputStream().buffered().use(values::load)
        }.onFailure { values.clear() }
        values
    }

    private fun lensCalibration(capability: LensFocusCapabilityProfile): LensCalibration {
        // Only static lens characteristics participate. Read the live actuator separately on
        // every handoff. Publish the key and both derived values together across camera threads.
        lastCalibration?.let { if (it.capability == capability) return it }
        val declared = capability.minFocusDistance.takeIf { it > 0f }
        val range = capability.vendorFocusLensRange?.takeIf { it.last > it.first }
        val fit = focusCalibrationFit(capability)
        val maxDiopters = if (range != null && fit != null && declared != null) {
            val (slope, intercept) = fit
            ((range.last - intercept) / slope).toFloat().takeIf { it.isFinite() && it > declared }
        } else null
        val travel = (maxDiopters ?: declared)?.takeIf { it.isFinite() && it > 0f }?.let { near ->
            val far = if (capability.calibrationCameraId == null || capability.vendorFocusCalibration.isEmpty() || measuredInfinity.isEmpty()) null else {
                val key = Build.MODEL + "/" + capability.calibrationCameraId + "/" + capability.vendorFocusCalibration.joinToString(",")
                measuredInfinity.getProperty(key)?.toFloatOrNull()?.takeIf { it > 0f && it * 2 < near }
            }
            OpticalFocusTravel(near, far ?: 0f)
        }
        return LensCalibration(capability, fit, travel).also { lastCalibration = it }
    }

    /**
     * Dial value -> VCM position, byte-identical to Samsung's own mapping:
     * `((steps - step - 1) / (steps - 1)) * (max - min) + min`, with the exact endpoint
     * short-circuits so 0.00 and 1.00 command precisely the mechanical stops.
     */
    private fun nativeParityLensPosition(normalizedFocus: Double, range: IntRange): Int {
        val v = normalizedFocus.coerceIn(0.0, 1.0)
        if (v <= 0.0) return range.last
        if (v >= 1.0) return range.first
        return (range.first + (1.0 - v) * (range.last - range.first))
            .roundToInt()
            .coerceIn(range.first, range.last)
    }

    /** Shared response curve: fraction of full travel toward NEAR, for t in [0,1]. */
    private fun focusCurveFraction(t: Double, curveMode: FocusCurveMode = currentFocusCurveMode()): Double =
        when (curveMode) {
            FocusCurveMode.Linear -> t
            FocusCurveMode.SquareRoot -> sqrt(t)
            // ln(1 + t*e) / ln(1+e) maps [0,1] -> [0,1] with more range near macro
            FocusCurveMode.Logarithmic -> ln(1.0 + t * Math.E) / ln(1.0 + Math.E)
        }

    /** Inverse of [focusCurveFraction] — travel fraction back to t. */
    private fun inverseFocusCurveFraction(c: Double, curveMode: FocusCurveMode = currentFocusCurveMode()): Double =
        when (curveMode) {
            FocusCurveMode.Linear -> c
            FocusCurveMode.SquareRoot -> c * c
            FocusCurveMode.Logarithmic -> (kotlin.math.exp(c * ln(1.0 + Math.E)) - 1.0) / Math.E
        }.coerceIn(0.0, 1.0)

    /**
     * Read the current focus curve mode from the latest camera state.
     */
    private fun currentFocusCurveMode(): FocusCurveMode {
        val focusCurveSettingId = when (latestState.activeMode) {
            com.mobiledivecontrol.core.CameraModeId.Photo -> "photo.focus_curve"
            com.mobiledivecontrol.core.CameraModeId.Pro -> "pro.focus_curve"
            com.mobiledivecontrol.core.CameraModeId.ExpertRaw -> "expert.focus_curve"
            com.mobiledivecontrol.core.CameraModeId.ProVideo -> "pro_video.focus_curve"
            com.mobiledivecontrol.core.CameraModeId.PortraitVideo -> "portrait_video.focus_curve"
            com.mobiledivecontrol.core.CameraModeId.Hyperlapse -> "hyperlapse.focus_curve"
            com.mobiledivecontrol.core.CameraModeId.SlowMotion -> "slow_motion.focus_curve"
            else -> return FocusCurveMode.SquareRoot
        }
        val curveValue = latestState.settingValues[focusCurveSettingId] ?: "SquareRoot"
        return when (curveValue) {
            "Linear" -> FocusCurveMode.Linear
            "SquareRoot" -> FocusCurveMode.SquareRoot
            "Logarithmic" -> FocusCurveMode.Logarithmic
            else -> FocusCurveMode.SquareRoot
        }
    }

    /**
     * Native-parity dial law, matching the Samsung Pro camera MF slider exactly: the
     * value IS the subject distance in meters (their rail labels 0.10 / 0.30 / 0.90 are
     * meters), and distance converts to a VCM DAC position through the device's own
     * per-unit calibration table (samsung.android.lens.info.focusCalibration, pairs of
     * distance-cm to DAC). Field-derived on the S24 main lens: 10cm=2657, 30cm=1306,
     * 40cm=1159, 94cm=896; extrapolating the same line puts the mechanical stop 4095 at
     * ~5.8cm, matching the observed macro plane. Interpolation is linear in DIOPTERS
     * (VCM displacement is diopter-proportional), so the law self-calibrates on any
     * Samsung unit that publishes the table. 1.00 = infinity, like their top stop.
     * Without a usable table, falls back to a linear sweep across the DAC range.
     */
    private fun vendorLensPositionFor(
        normalizedFocus: Double,
        lensRange: IntRange,
        calibration: List<Int> = emptyList(),
    ): Int {
        val clamped = normalizedFocus.coerceIn(0.0, 1.0)
        val points = calibration
            .chunked(2)
            .filter { it.size == 2 && it[0] > 0 && it[1] in lensRange }
            .map { pair -> 100.0 / pair[0] to pair[1].toDouble() }
            .sortedBy { it.first }
        if (points.size < 2) {
            val span = lensRange.last - lensRange.first
            return (lensRange.first + span * (1.0 - clamped))
                .roundToInt()
                .coerceIn(lensRange.first, lensRange.last)
        }
        val dacPerDiopter = (points.last().second - points.first().second) /
            (points.last().first - points.first().first)
        // Nearest reachable plane = the mechanical stop, projected along the same line.
        val maxDiopters = points.last().first + (lensRange.last - points.last().second) / dacPerDiopter
        val targetDiopters = if (clamped >= 1.0) {
            0.0
        } else {
            (1.0 / clamped.coerceAtLeast(1.0 / maxDiopters)).coerceAtMost(maxDiopters)
        }
        val dac = when {
            targetDiopters <= points.first().first ->
                points.first().second + (targetDiopters - points.first().first) * dacPerDiopter
            targetDiopters >= points.last().first ->
                points.last().second + (targetDiopters - points.last().first) * dacPerDiopter
            else -> {
                val hi = points.first { it.first >= targetDiopters }
                val lo = points.last { it.first <= targetDiopters }
                if (hi.first == lo.first) {
                    lo.second
                } else {
                    lo.second + (targetDiopters - lo.first) * (hi.second - lo.second) / (hi.first - lo.first)
                }
            }
        }
        return dac.roundToInt().coerceIn(lensRange.first, lensRange.last)
    }

    private fun vendorFocusValueFor(normalizedFocus: Double): Float {
        val clamped = normalizedFocus.coerceIn(0.0, 1.0)
        return (1.0 - clamped).toFloat()
    }

    /** Vendor tags this HAL rejected — remembered so one bad key can't spam or abort requests. */
    private val unsupportedVendorKeys = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** Same guard as [trySetVendorKey], for CameraX's option-bundle builder. */
    private fun <T : Any> trySetVendorOption(
        builder: CaptureRequestOptions.Builder,
        key: CaptureRequest.Key<T>,
        value: T,
    ) {
        if (key.name in unsupportedVendorKeys) return
        try {
            builder.setCaptureRequestOption(key, value)
        } catch (e: IllegalArgumentException) {
            if (unsupportedVendorKeys.add(key.name)) {
                Log.w(TAG, "Vendor key unsupported on this HAL, disabled: " + key.name)
            }
        }
    }

    private fun <T> trySetVendorKey(builder: CaptureRequest.Builder, key: CaptureRequest.Key<T>, value: T): Boolean {
        if (key.name in unsupportedVendorKeys) return false
        return try {
            builder.set(key, value)
            true
        } catch (e: IllegalArgumentException) {
            // Exynos and Snapdragon S24s expose different vendor tag sets; an unknown tag
            // throws from set() and would otherwise abort the entire repeating request,
            // killing manual focus outright instead of just skipping the extra key.
            if (unsupportedVendorKeys.add(key.name)) {
                Log.w(TAG, "Vendor key unsupported on this HAL, disabled: " + key.name)
            }
            false
        }
    }

    private fun applyNativeFocusRequest(
        builder: CaptureRequest.Builder,
        cameraState: CameraState,
        request: ManualFocusRequest,
        sessionDeviceId: String?,
    ) {
        val physicalCameraId = physicalFocusCameraId(cameraState)
        var usePhysicalKeys = canUsePhysicalRequestKeys(sessionDeviceId, physicalCameraId)

        request.diopters?.let { focusDiopters ->
            if (usePhysicalKeys) {
                usePhysicalKeys = trySetPhysicalCameraKey(
                    builder = builder,
                    key = CaptureRequest.LENS_FOCUS_DISTANCE,
                    value = focusDiopters,
                    sessionDeviceId = sessionDeviceId,
                    physicalCameraId = physicalCameraId!!,
                )
            }
        }
        request.vendorLensPosition?.let { lensPosition ->
            vendorFocusLensPosStallKey()?.let { stallKey ->
                trySetVendorKey(builder, stallKey, lensPosition)
            }
            vendorFocusLensPositionKey()?.let { key ->
                if (!trySetVendorKey(builder, key, lensPosition)) return@let
                if (usePhysicalKeys) {
                    usePhysicalKeys = trySetPhysicalCameraKey(
                        builder = builder,
                        key = key,
                        value = lensPosition,
                        sessionDeviceId = sessionDeviceId,
                        physicalCameraId = physicalCameraId!!,
                    )
                }
            }
        }
        request.vendorFocusValue?.let { focusValue ->
            vendorFocusValueKey()?.let { key ->
                if (!trySetVendorKey(builder, key, focusValue)) return@let
                if (usePhysicalKeys) {
                    usePhysicalKeys = trySetPhysicalCameraKey(
                        builder = builder,
                        key = key,
                        value = focusValue,
                        sessionDeviceId = sessionDeviceId,
                        physicalCameraId = physicalCameraId!!,
                    )
                }
            }
        }
        request.vendorLensPosition?.let {
            vendorFocusMapEnabledKey()?.let { key ->
                if (!trySetVendorKey(builder, key, 1.toByte())) return@let
                if (usePhysicalKeys) {
                    usePhysicalKeys = trySetPhysicalCameraKey(
                        builder = builder,
                        key = key,
                        value = 1.toByte(),
                        sessionDeviceId = sessionDeviceId,
                        physicalCameraId = physicalCameraId!!,
                    )
                }
            }
        }
    }

    private fun canUsePhysicalRequestKeys(
        sessionDeviceId: String?,
        physicalCameraId: String?,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || sessionDeviceId == null || physicalCameraId == null) {
            return false
        }
        if (sessionDeviceId == physicalCameraId) {
            return false
        }
        return physicalRequestTargetKey(sessionDeviceId, physicalCameraId) !in unsupportedPhysicalRequestTargets
    }

    private fun physicalRequestTargetKey(sessionDeviceId: String, physicalCameraId: String): String {
        return "$sessionDeviceId->$physicalCameraId"
    }

    private fun <T> trySetPhysicalCameraKey(
        builder: CaptureRequest.Builder,
        key: CaptureRequest.Key<T>,
        value: T,
        sessionDeviceId: String?,
        physicalCameraId: String,
    ): Boolean {
        val deviceId = sessionDeviceId ?: return false
        val targetKey = physicalRequestTargetKey(deviceId, physicalCameraId)
        if (targetKey in unsupportedPhysicalRequestTargets) {
            return false
        }
        return try {
            builder.setPhysicalCameraKey(key, value, physicalCameraId)
            true
        } catch (error: IllegalArgumentException) {
            unsupportedPhysicalRequestTargets += targetKey
            Log.w(
                TAG,
                "Physical request keys disabled for sessionCameraId=$deviceId physicalCameraId=$physicalCameraId: ${error.message}",
            )
            false
        }
    }

    private fun physicalFocusCameraId(cameraState: CameraState): String? {
        if (selectedLensValue(cameraState) == "front") {
            return null
        }
        val profile = selectedLensProfile(cameraState) ?: return null
        if (isMainLensProfile(profile)) {
            return null
        }
        return profile.physicalCameraId
    }

    private fun cameraActiveArrayRect(boundCamera: Camera): Rect? {
        return Camera2CameraInfo.from(boundCamera.cameraInfo)
            .getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
    }

    private fun cropRegionForZoom(activeArray: Rect, zoomRatio: Float): Rect {
        if (zoomRatio <= 1f) {
            return Rect(activeArray)
        }
        val centerX = activeArray.centerX()
        val centerY = activeArray.centerY()
        val cropWidth = (activeArray.width() / zoomRatio).roundToInt().coerceAtLeast(1)
        val cropHeight = (activeArray.height() / zoomRatio).roundToInt().coerceAtLeast(1)
        val left = (centerX - cropWidth / 2).coerceAtLeast(activeArray.left)
        val top = (centerY - cropHeight / 2).coerceAtLeast(activeArray.top)
        val right = (left + cropWidth).coerceAtMost(activeArray.right)
        val bottom = (top + cropHeight).coerceAtMost(activeArray.bottom)
        return Rect(left, top, right, bottom)
    }

    private fun isFocusAssistEnabled(cameraState: CameraState): Boolean {
        return currentValue(cameraState, ".focus_peaking") == "On"
    }

    // Focus peaking is now handled entirely by FocusPeakingSurfaceProcessor
    // (GPU shader in the CameraX preview pipeline). No CPU bitmap overlay needed.

    private fun ByteArray.decodeAsciiId(): String {
        val endIndex = indexOf(0).let { if (it >= 0) it else size }
        return copyOfRange(0, endIndex).toString(Charsets.US_ASCII)
    }

    private val baseGalaxyStillSizes = Build.MANUFACTURER.equals("samsung", ignoreCase = true) &&
        listOf("SM-S911", "SM-S921", "SM-S931", "SM-S942").any { Build.MODEL.startsWith(it, ignoreCase = true) }
    private val phoneResolutionProfile by lazy {
        (context.applicationContext as com.mobiledivecontrol.DiveControlApp).phoneResolutions
    }
    private val stillSizesByCamera = java.util.concurrent.ConcurrentHashMap<Pair<String, Int>, List<Size>>()

    private fun nativeStillSizes(format: Int = android.graphics.ImageFormat.JPEG): List<Size> = runCatching {
        val id = selectedLensProfile(latestState)?.physicalCameraId
            ?: selectedCameraIdForBinding(latestState, desiredLensFacing(latestState)) ?: return emptyList()
        stillSizesByCamera.getOrPut(id to format) {
            val map = characteristicsFor(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?: return emptyList()
            (map.getOutputSizes(format).orEmpty().toList() + map.getHighResolutionOutputSizes(format).orEmpty())
                .distinct().sortedByDescending { it.width.toLong() * it.height }
        }
    }.getOrDefault(emptyList())

    /** Only sizes the selected lens exposes to this still pipeline. */
    private fun photoSizesForSelectedLens(preferSamsungJpeg: Boolean = false, output: StillCaptureOutput = StillCaptureOutput.Jpeg): Map<String, Size> {
        val native = when (output) {
            StillCaptureOutput.Raw -> nativeStillSizes(android.graphics.ImageFormat.RAW_SENSOR)
            StillCaptureOutput.RawJpeg -> {
                val jpegSizes = nativeStillSizes()
                nativeStillSizes(android.graphics.ImageFormat.RAW_SENSOR).filter(jpegSizes::contains)
            }
            StillCaptureOutput.UltraHdrJpeg -> nativeStillSizes(android.graphics.ImageFormat.JPEG_R)
            StillCaptureOutput.Jpeg -> nativeStillSizes()
        }
        val sizes = native
            .filter { kotlin.math.abs(it.width.toDouble() / it.height - 4.0 / 3.0) < 0.02 }
        val largest = sizes.firstOrNull() ?: return emptyMap()
        fun megapixels(size: Size) = "${(size.width.toDouble() * size.height / 1_000_000).roundToInt()}MP"
        val candidates = sizes.filter { it.width.toLong() * it.height >= 10_000_000L }.ifEmpty { listOf(largest) }
        val classes = candidates.groupBy(::megapixels)
            .mapValues { (label, values) ->
                if (preferSamsungJpeg && label == "12MP") values.firstOrNull { it.width == 4000 && it.height == 3000 } ?: values.first()
                else values.first()
            }
        return photoClassesWithinProfile(classes, megapixels(largest) to largest, phoneResolutionProfile::allowsPhoto)
            .toList().sortedBy { it.second.width }.toMap()
    }

    private fun resolutionFor(value: String?, output: StillCaptureOutput): Size? {
        val galaxyJpeg = baseGalaxyStillSizes && latestState.activeMode.captureType == CameraCaptureType.Photo &&
            output == StillCaptureOutput.Jpeg
        val sizes = photoSizesForSelectedLens(preferSamsungJpeg = galaxyJpeg || (baseGalaxyStillSizes && output != StillCaptureOutput.UltraHdrJpeg), output = output)
        val label = if (galaxyJpeg && value == null) "12MP" else value
        return sizes[label] ?: sizes.values.lastOrNull()
    }

    private fun underwaterFilterProfile(value: String?, depthMeters: Double?): RggbChannelVector? {
        val targetDepth = when {
            value == null || value == "Off" -> return null
            value == "Auto" -> depthMeters ?: 0.0
            value.endsWith("m") -> value.removeSuffix("m").toDoubleOrNull() ?: return null
            else -> return null
        }.coerceIn(0.0, 50.0)

        // Beer-Lambert attenuation model for clear seawater.
        val redAttenuation = 0.15
        val greenAttenuation = 0.07
        val blueAttenuation = 0.03

        val redGain = kotlin.math.exp((redAttenuation - blueAttenuation) * targetDepth).toFloat()
            .coerceIn(1.0f, 8.0f)
        val greenGain = kotlin.math.exp((greenAttenuation - blueAttenuation) * targetDepth).toFloat()
            .coerceIn(1.0f, 4.0f)
        val blueGain = 1.0f
        return RggbChannelVector(redGain, greenGain, greenGain, blueGain)
    }

    /** Same fixed external-pressure reference as the HUD; vacuum cannot shift depth. */
    private fun currentDepthMeters(): Double? {
        return depthMetersFromPressure(latestWaterPressureKpa)
    }

    /** The mode's manual kelvin, or null when white balance sits on Auto (or has no dial). */
    private fun manualWbKelvin(cameraState: CameraState): Int? {
        val wb = resolvedWhiteBalanceValue(cameraState) ?: return null
        if (CameraCatalog.isWhiteBalanceAuto(wb)) return null
        return wb.removeSuffix("K").toIntOrNull()
    }

    /** White balance is genuinely auto: no manual kelvin, and no underwater filter owning the gains. */
    private fun wbIsAuto(cameraState: CameraState): Boolean {
        // An active filter freezes the AWB baseline it is relative to (no feedback loop).
        if (activeFilterDepthMeters(cameraState) != null) return false
        val wb = resolvedWhiteBalanceValue(cameraState)
        if (underwaterModeEnabled(cameraState)) return underwaterCommandSolution == null
        return wb == null || CameraCatalog.isWhiteBalanceOemAuto(wb)
    }

    /**
     * AU owns one complete physical white point. The calibrated sensor pipeline remains the only
     * renderer; AU merely supplies its two coordinates (CCT and signed Duv) instead of inventing
     * independent saturation, exposure or tone controls.
     */
    private fun underwaterWhiteBalanceColour(
        cameraState: CameraState,
    ): Pair<RggbChannelVector, android.hardware.camera2.params.ColorSpaceTransform?> {
        val solution = underwaterCommandSolution ?: underwaterWbSolution ?: run {
            val seed = cameraState.meteredExposure.wbKelvin ?: lastAutoWbAnchor?.kelvin ?: 6_500
            UnderwaterWhiteBalanceSolution(
                seed.coerceIn(CameraCatalog.WB_MIN_KELVIN, CameraCatalog.WB_MAX_KELVIN),
                0.0,
                0.0,
                0.0,
            )
        }
        val tint = (solution.tintDuv + aquaToneDuv(currentValue(cameraState, ".aqua_tone")))
            .coerceIn(-0.02, 0.02)
        return computedWbColour(solution.kelvin, tint)
            ?: manualWbColour(solution.kelvin)
    }

    /**
     * The complete manual white-balance rendering for a kelvin: gains AND colour transform.
     *
     * Preferred route computes BOTH halves from the sensor's factory calibration —
     * [wbPipeline] — with a continuity correction folded into the transform so that at the
     * anchor kelvin the output is EXACTLY the frame the HAL's own AWB was rendering (that is
     * what makes Auto-to-manual seamless). Away from the anchor, the hue follows the
     * illuminant-matched matrix: warm renderings pull green DOWN toward magenta, which channel
     * gains alone can never do — the reason both the raw-gains route and Samsung's
     * gains-only vendor route read yellow at 10000K where the native app reads magenta.
     *
     * Fallback (no calibration matrices): the anchor-ratio gains with the AWB's latched
     * transform, which still colour-matches the conversion point.
     */
    private fun manualWbColour(
        kelvin: Int,
    ): Pair<RggbChannelVector, android.hardware.camera2.params.ColorSpaceTransform?> {
        // ONE CONTINUOUS CURVE from 2300K to 10000K — the field's requirement, verbatim: "one
        // smooth spectrum". The smooth analytic backbone (sensor calibration + measured LUT)
        // covers the whole dial; the harvested AWB curve — "corrects just like auto, but
        // manually" — BLENDS over it by a weight that is 1 inside the harvested span and fades
        // to 0 over [WB_HARVEST_FADE_MIRED] beyond its ends. No priority switch, no seam:
        // inside coverage manual IS the auto correction, far outside it is the calibrated
        // curve, and in between every rung moves a little of both.
        val backbone = computedWbColour(kelvin)
            ?: (anchoredWbGains(kelvin) to lastAutoColorTransform)
        val harvested = harvestedWbAt(kelvin) ?: return backbone
        val weight = (1.0 - harvested.distanceMired / WB_HARVEST_FADE_MIRED).coerceIn(0.0, 1.0).toFloat()
        if (weight <= 0f) return backbone
        val baseGains = backbone.first
        val gains = RggbChannelVector(
            baseGains.red + weight * (harvested.rGain - baseGains.red),
            baseGains.greenEven + weight * (harvested.greenGain - baseGains.greenEven),
            baseGains.greenOdd + weight * (harvested.greenGain - baseGains.greenOdd),
            baseGains.blue + weight * (harvested.bGain - baseGains.blue),
        )
        val harvestedT = harvested.transform
        val baseT = backbone.second
        val transform = when {
            harvestedT == null -> baseT
            baseT == null || weight >= 1f -> {
                val elements = IntArray(18)
                var i = 0
                for (v in harvestedT) {
                    if (!v.isFinite()) return backbone
                    elements[i++] = Math.round(v * 10_000f); elements[i++] = 10_000
                }
                android.hardware.camera2.params.ColorSpaceTransform(elements)
            }
            else -> {
                val elements = IntArray(18)
                var i = 0
                for (idx in 0..8) {
                    val baseV = baseT.getElement(idx % 3, idx / 3).toFloat()
                    val v = baseV + weight * (harvestedT[idx] - baseV)
                    if (!v.isFinite()) return backbone
                    elements[i++] = Math.round(v * 10_000f); elements[i++] = 10_000
                }
                android.hardware.camera2.params.ColorSpaceTransform(elements)
            }
        }
        return gains to transform
    }

    private class WbPipeline(val gains: RggbChannelVector, val transform: Array<DoubleArray>)

    /**
     * The DNG-style rendering pipeline at one kelvin, in Camera2's decomposition:
     * raw -> diag(gains) -> transform -> linear sRGB.
     *
     *   gains: reciprocal of the sensor's response to the illuminant, green-normalised.
     *   transform: XYZtoSRGB x Bradford(WP_K -> D65) x inv(M_K) x inv(diag(gains))
     *
     * so that for ANY scene colour, out = XYZtoSRGB x CAT x XYZ — the correct rendering under
     * the declared illuminant, hue axis included.
     */
    private fun wbPipeline(
        cal: SensorColorCalibration,
        kelvin: Int,
        tintDuv: Double = 0.0,
    ): WbPipeline? {
        val k = kelvin.coerceIn(2300, 10000).toDouble()
        val (x, y) = whitePointXy(k, tintDuv)
        if (y <= 1e-6) return null
        val whiteXyz = doubleArrayOf(x / y, 1.0, (1.0 - x - y) / y)
        val m = interpolatedSensorMatrix(cal, k)
        val r = dot(m[0], whiteXyz)
        val g = dot(m[1], whiteXyz)
        val b = dot(m[2], whiteXyz)
        if (r <= 1e-6 || g <= 1e-6 || b <= 1e-6) return null
        val (baseX, baseY) = whitePointXy(k, 0.0)
        val baseWhiteXyz = doubleArrayOf(baseX / baseY, 1.0, (1.0 - baseX - baseY) / baseY)
        val baseR = dot(m[0], baseWhiteXyz)
        val baseG = dot(m[1], baseWhiteXyz)
        val baseB = dot(m[2], baseWhiteXyz)
        if (baseR <= 1e-6 || baseG <= 1e-6 || baseB <= 1e-6) return null
        // The MEASURED native curve wins where it exists; the matrix-derived ratio is the model
        // on the zero-Duv locus. Off-locus, preserve that measured baseline and multiply only
        // the sensor-model ratio produced by the physical tint displacement. At Duv=0 this is
        // exactly the old/native-calibrated curve; tint therefore cannot disturb manual Kelvin.
        val measured = measuredWbGains(k)
        val baseRRatio = measured?.first ?: (baseG / baseR)
        val baseBRatio = measured?.second ?: (baseG / baseB)
        val rTrue = (baseRRatio * ((g / r) / (baseG / baseR))).coerceIn(0.1, 10.0)
        val bTrue = (baseBRatio * ((g / b) / (baseG / baseB))).coerceIn(0.1, 10.0)
        // MIN-NORMALISED, scalar folded into the transform. Real HALs accept only gains >= 1,
        // and matrix hardware clamps CCM entries near +/-4 — so neither half may carry the whole
        // warm-end correction alone. Normalising the gain triple to min = 1 keeps every channel
        // gain hardware-legal (2300K becomes ~(1.0, 2.5, 7.8) instead of an illegal 0.4 red),
        // and multiplying the transform by the SAME min scales its rows DOWN into range —
        // net rendering identical, nothing clipped. The old green-normalised form crushed red
        // to black at 2300K twice over: first through the sub-1 gain, then through the 1/gain
        // row the matrix had to carry.
        val minGain = minOf(rTrue, 1.0, bTrue)
        val mInv = invert3x3(m) ?: return null
        val cat = bradfordCat(whiteXyz, D65_WHITE)
        val trueGainsInv = diag3(1.0 / rTrue, 1.0, 1.0 / bTrue)
        var transform = multiply3x3(
            multiply3x3(XYZ_TO_SRGB, cat),
            multiply3x3(mInv, trueGainsInv),
        )
        transform = Array(3) { row -> DoubleArray(3) { col -> transform[row][col] * minGain } }
        // The measured rendered-output correction: a per-kelvin diagonal fitted from the
        // native-vs-ours patch measurements, folded into the transform. This is what makes the
        // dial numerically identical to the native app's rendering at the measured points.
        measuredWbTransformFix(k)?.let { (tr, tb) ->
            transform = multiply3x3(diag3(tr, 1.0, tb), transform)
        }
        // REBALANCE: matrix hardware clamps CCM entries near +/-4, and at the warm extreme the
        // adaptation still overflows that even min-normalised — which is what kept crushing red
        // at 2300K. Any overflow is traded into the gains (headroom to 16): scale the matrix
        // down into range, scale every gain up by the same factor — the rendering is identical
        // and every register stays legal.
        var gainScale = 1.0
        val maxAbs = transform.maxOf { row -> row.maxOf { kotlin.math.abs(it) } }
        if (maxAbs > 3.9) {
            gainScale = maxAbs / 3.9
            transform = Array(3) { row -> DoubleArray(3) { col -> transform[row][col] / gainScale } }
        }
        val gains = RggbChannelVector(
            (rTrue / minGain * gainScale).coerceIn(1.0, 16.0).toFloat(),
            (1.0 / minGain * gainScale).coerceIn(1.0, 16.0).toFloat(),
            (1.0 / minGain * gainScale).coerceIn(1.0, 16.0).toFloat(),
            (bTrue / minGain * gainScale).coerceIn(1.0, 16.0).toFloat(),
        )
        // Calibration-fit visibility: whether a channel hit the 16x gain ceiling or the CCM
        // rebalance is active decides whether a LUT tr/tb correction can actually be DELIVERED
        // at this kelvin — saturation here means the fit must move to the rGain/bGain rows.
        return WbPipeline(gains, transform)
    }

    /** [wbPipeline] with the anchor-continuity correction, quantised for the capture request. */
    private fun computedWbColour(
        kelvin: Int,
        tintDuv: Double = 0.0,
    ): Pair<RggbChannelVector, android.hardware.camera2.params.ColorSpaceTransform>? {
        val cal = sensorColorCalibration ?: return null
        val base = wbPipeline(cal, kelvin, tintDuv) ?: return null
        var transform = base.transform
        // A measured calibration SUPERSEDES the AWB-continuity correction, by the field's own
        // requirement: our MANUAL curve must equal the native app's manual rendering at every
        // kelvin, and our AUTO is the same HAL AWB native uses — so the Auto-to-manual seam is
        // then identical in both apps by construction. A seam-hiding correction here would make
        // our manual deviate from native's manual near the conversion point, which is exactly
        // what the requirement forbids.
        val anchor = if (wbCalibration != null) null else lastAutoWbAnchor
        val anchorTransform = anchor?.transform
        if (anchor != null && anchorTransform != null) {
            wbPipeline(cal, anchor.kelvin)?.let { reference ->
                val halTotal = multiply3x3(toMatrix(anchorTransform), rggbDiag(anchor.gains))
                invert3x3(multiply3x3(reference.transform, rggbDiag(reference.gains)))?.let { refInv ->
                    // C x model(K_anchor) == HAL's rendering at the anchor, and C rides along
                    // the whole dial: continuity exactly where the diver converted, calibrated
                    // trajectory everywhere else.
                    transform = multiply3x3(multiply3x3(halTotal, refInv), transform)
                }
            }
        }
        val quantised = toColorSpaceTransform(transform) ?: return null
        return base.gains to quantised
    }

    private fun dot(row: DoubleArray, v: DoubleArray): Double =
        row[0] * v[0] + row[1] * v[1] + row[2] * v[2]

    private fun diag3(a: Double, b: Double, c: Double): Array<DoubleArray> = arrayOf(
        doubleArrayOf(a, 0.0, 0.0),
        doubleArrayOf(0.0, b, 0.0),
        doubleArrayOf(0.0, 0.0, c),
    )

    private fun rggbDiag(gains: RggbChannelVector): Array<DoubleArray> = diag3(
        gains.red.toDouble(),
        ((gains.greenEven + gains.greenOdd) / 2.0).toDouble(),
        gains.blue.toDouble(),
    )

    private fun invert3x3(m: Array<DoubleArray>): Array<DoubleArray>? {
        val a = m[0][0]; val b = m[0][1]; val c = m[0][2]
        val d = m[1][0]; val e = m[1][1]; val f = m[1][2]
        val g = m[2][0]; val h = m[2][1]; val i = m[2][2]
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        if (kotlin.math.abs(det) < 1e-9) return null
        val inv = 1.0 / det
        return arrayOf(
            doubleArrayOf((e * i - f * h) * inv, (c * h - b * i) * inv, (b * f - c * e) * inv),
            doubleArrayOf((f * g - d * i) * inv, (a * i - c * g) * inv, (c * d - a * f) * inv),
            doubleArrayOf((d * h - e * g) * inv, (b * g - a * h) * inv, (a * e - b * d) * inv),
        )
    }

    private fun bradfordCat(fromWhiteXyz: DoubleArray, toWhiteXyz: DoubleArray): Array<DoubleArray> {
        val from = DoubleArray(3) { dot(BRADFORD[it], fromWhiteXyz) }
        val to = DoubleArray(3) { dot(BRADFORD[it], toWhiteXyz) }
        val scale = diag3(to[0] / from[0], to[1] / from[1], to[2] / from[2])
        return multiply3x3(BRADFORD_INV, multiply3x3(scale, BRADFORD))
    }

    /** Row-major (numerator, denominator) pairs; null when the matrix has run away. */
    private fun toColorSpaceTransform(
        m: Array<DoubleArray>,
    ): android.hardware.camera2.params.ColorSpaceTransform? {
        val elements = IntArray(18)
        var index = 0
        for (row in 0..2) {
            for (col in 0..2) {
                val value = m[row][col]
                if (!value.isFinite() || kotlin.math.abs(value) > 30.0) return null
                elements[index++] = Math.round(value * 10_000).toInt()
                elements[index++] = 10_000
            }
        }
        return android.hardware.camera2.params.ColorSpaceTransform(elements)
    }

    /**
     * Fallback gains when the device withholds its calibration matrices: the black-body (or
     * calibrated, when available) curve re-based through the HAL's own AWB sample so the
     * conversion point still colour-matches Auto:
     *
     *   gains(K) = halGains(K_anchor) * model(K) / model(K_anchor)
     */
    private fun anchoredWbGains(kelvin: Int): RggbChannelVector {
        val model = colorGainsForKelvin(kelvin)
        val anchor = lastAutoWbAnchor ?: return model
        val modelAtAnchor = colorGainsForKelvin(anchor.kelvin)
        fun calibrated(anchorGain: Float, target: Float, atAnchor: Float): Float =
            (anchorGain * (target / atAnchor)).coerceIn(0.1f, 8.0f)
        return RggbChannelVector(
            calibrated(anchor.gains.red, model.red, modelAtAnchor.red),
            calibrated(anchor.gains.greenEven, model.greenEven, modelAtAnchor.greenEven),
            calibrated(anchor.gains.greenOdd, model.greenOdd, modelAtAnchor.greenOdd),
            calibrated(anchor.gains.blue, model.blue, modelAtAnchor.blue),
        )
    }

    /** The two reference-illuminant matrices, calibration transform folded in where present. */
    private fun readSensorColorCalibration(
        chars: android.hardware.camera2.CameraCharacteristics,
    ): SensorColorCalibration? {
        val ct1 = chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1) ?: return null
        val ct2 = chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2) ?: return null
        val cct1 = illuminantCct(chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1) ?: return null)
            ?: return null
        val cct2 = illuminantCct(
            (chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2) ?: return null).toInt(),
        ) ?: return null
        if (cct1 == cct2) return null
        val cal1 = chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1)
        val cal2 = chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2)
        val m1 = cal1?.let { multiply3x3(toMatrix(it), toMatrix(ct1)) } ?: toMatrix(ct1)
        val m2 = cal2?.let { multiply3x3(toMatrix(it), toMatrix(ct2)) } ?: toMatrix(ct2)
        return SensorColorCalibration(cct1, m1, cct2, m2)
    }

    /** CCTs of the EXIF illuminant codes Camera2 uses; null for codes we will not guess at. */
    private fun illuminantCct(code: Int): Double? = when (code) {
        1 -> 5503.0 // DAYLIGHT
        2 -> 4230.0 // FLUORESCENT
        3 -> 2856.0 // TUNGSTEN
        17 -> 2856.0 // STANDARD_A
        18 -> 4874.0 // STANDARD_B
        19 -> 6774.0 // STANDARD_C
        20 -> 5503.0 // D55
        21 -> 6504.0 // D65
        22 -> 7504.0 // D75
        23 -> 5003.0 // D50
        24 -> 3200.0 // ISO_STUDIO_TUNGSTEN
        else -> null
    }

    /** ColorSpaceTransform stores getElement(column, row); we work row-major. */
    private fun toMatrix(t: android.hardware.camera2.params.ColorSpaceTransform): Array<DoubleArray> =
        Array(3) { row -> DoubleArray(3) { col -> t.getElement(col, row).toDouble() } }

    private fun multiply3x3(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> =
        Array(3) { r ->
            DoubleArray(3) { c -> a[r][0] * b[0][c] + a[r][1] * b[1][c] + a[r][2] * b[2][c] }
        }

    /**
     * The white point's chromaticity at a colour temperature: the Planckian locus (Kim cubic
     * approximation) below 4000K, the CIE DAYLIGHT locus at and above it. The daylight locus
     * sits BELOW the Planckian one in y — toward magenta — and photographic kelvin dials mean
     * D-series illuminants at the cold end, which is exactly the magenta component the pure
     * black-body model could never produce at 10000K.
     */
    private fun whitePointXy(kelvin: Double, tintDuv: Double = 0.0): Pair<Double, Double> {
        val xy = WhiteBalanceChromaticity.kelvinAndTintToXy(kelvin, tintDuv)
        return xy.x to xy.y
    }

    /** DNG interpolation of the two reference matrices: weights linear in inverse CCT, clamped. */
    private fun interpolatedSensorMatrix(cal: SensorColorCalibration, kelvin: Double): Array<DoubleArray> {
        val w = (((1.0 / kelvin) - (1.0 / cal.cct2)) / ((1.0 / cal.cct1) - (1.0 / cal.cct2)))
            .coerceIn(0.0, 1.0)
        return Array(3) { r ->
            DoubleArray(3) { c -> w * cal.m1[r][c] + (1.0 - w) * cal.m2[r][c] }
        }
    }

    /** The gains half of [wbPipeline] alone, for the black-body fallback's calibrated cousin. */
    private fun sensorCalibratedGains(kelvin: Int): RggbChannelVector? =
        sensorColorCalibration?.let { cal -> wbPipeline(cal, kelvin)?.gains }

    /**
     * Manual white balance done to the Camera2 contract: AWB OFF is undefined without explicit
     * colour-correction gains. First choice is [sensorCalibratedGains] — the sensor's own
     * factory colour locus; the black-body fit below is only the fallback for hardware that
     * withholds its matrices. Never applied raw any more either way: [anchoredWbGains] re-bases
     * whichever curve is in use through the HAL's live AWB sample.
     */
    private fun colorGainsForKelvin(kelvin: Int): RggbChannelVector {
        sensorCalibratedGains(kelvin)?.let { return it }
        val t = kelvin.coerceIn(2300, 10000) / 100.0
        val r: Double
        val g: Double
        val b: Double
        if (t <= 66.0) {
            r = 255.0
            g = (99.4708025861 * ln(t) - 161.1195681661).coerceIn(1.0, 255.0)
            b = if (t <= 19.0) {
                1.0
            } else {
                (138.5177312231 * ln(t - 10.0) - 305.0447927307).coerceIn(1.0, 255.0)
            }
        } else {
            r = (329.698727446 * Math.pow(t - 60.0, -0.1332047592)).coerceIn(1.0, 255.0)
            g = (288.1221695283 * Math.pow(t - 60.0, -0.0755148492)).coerceIn(1.0, 255.0)
            b = 255.0
        }
        val rGain = (g / r).toFloat().coerceIn(0.3f, 4.0f)
        val bGain = (g / b).toFloat().coerceIn(0.3f, 4.0f)
        return RggbChannelVector(rGain, 1f, 1f, bGain)
    }
}
