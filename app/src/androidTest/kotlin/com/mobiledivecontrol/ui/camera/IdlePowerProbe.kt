package com.mobiledivecontrol.ui.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Isolated idle-viewfinder power probe: rebuilds the lab app's idle Pro Video (UHD 60 HDR) camera
 * session on camera "0" with plain Camera2, holds one repeating request for a fixed time and reports
 * delivered frame rates. One `variant` names exactly one change from the baseline; power and load are
 * measured from outside (adb). Nothing here enters the application's camera path.
 *
 * Baseline, as read from the lab app's `dumpsys media.camera` on 10 Dec 2026:
 * - 1920x1080 IMPLEMENTATION_DEFINED preview into a GPU-texture consumer, standard profile;
 * - 640x480 YUV_420_888 ImageReader (4 images);
 * - 3840x2160 video-encoder input surface, HLG10 profile, configured but never targeted while idle;
 * - every output bound to physical camera 5; operating mode NORMAL;
 * - TEMPLATE_RECORD, AE off with explicit ISO / exposure / 33.33 ms frame duration, AF continuous video,
 *   Samsung recordingMaxFps = recordingMinFps = 60 and recordingDrMode = 3 (HLG), also as session keys.
 */
internal object IdlePowerProbe {
    private const val TAG = "IdlePowerProbe"
    private const val PHYSICAL = "5"
    private val recMax = CaptureRequest.Key("samsung.android.control.recordingMaxFps", Int::class.javaObjectType)
    private val recMin = CaptureRequest.Key("samsung.android.control.recordingMinFps", Int::class.javaObjectType)
    private val recDr = CaptureRequest.Key("samsung.android.control.recordingDrMode", Int::class.javaObjectType)

    val variants = listOf(
        "base", "noEncoder", "noAnalysis", "analysis320", "drSdr", "encoderSdr", "halAe",
        "nrOff", "nrFast", "nrHq", "edgeOff", "edgeFast", "vstabOn", "oisOff", "hotPixelOff",
        "intentPreview", "fd24", "fd15", "noMaxFps", "noMinFps", "noDrMode", "previewOnly1080", "preview720",
    )

    /** Streams of one variant. */
    private class Plan(val preview: Size, val analysis: Size?, val encoder: Boolean, val encoderHlg: Boolean)

    private fun plan(variant: String) = when (variant) {
        "noEncoder" -> Plan(Size(1920, 1080), Size(640, 480), encoder = false, encoderHlg = true)
        "noAnalysis" -> Plan(Size(1920, 1080), null, encoder = true, encoderHlg = true)
        "analysis320" -> Plan(Size(1920, 1080), Size(320, 240), encoder = true, encoderHlg = true)
        "encoderSdr" -> Plan(Size(1920, 1080), Size(640, 480), encoder = true, encoderHlg = false)
        "previewOnly1080" -> Plan(Size(1920, 1080), null, encoder = false, encoderHlg = true)
        "preview720" -> Plan(Size(1280, 720), null, encoder = false, encoderHlg = true)
        else -> Plan(Size(1920, 1080), Size(640, 480), encoder = true, encoderHlg = true)
    }

    /** The lab app's idle request, then the one change named by [variant]. */
    private fun CaptureRequest.Builder.applySettings(variant: String, iso: Int, exposureNs: Long) {
        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        if (variant == "halAe") {
            // Manual sensor values are not written; whatever the template holds is ignored with AE on.
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
        } else {
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(60, 60))
            set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureNs)
            set(CaptureRequest.SENSOR_FRAME_DURATION, when (variant) {
                "fd24" -> 41_666_667L
                "fd15" -> 66_666_667L
                else -> 33_333_333L
            })
        }
        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        set(CaptureRequest.CONTROL_CAPTURE_INTENT, if (variant == "intentPreview")
            CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW else CaptureRequest.CONTROL_CAPTURE_INTENT_VIDEO_RECORD)
        set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, if (variant == "vstabOn")
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON else CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, if (variant == "oisOff")
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF else CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
        set(CaptureRequest.NOISE_REDUCTION_MODE, when (variant) {
            "nrOff" -> CaptureRequest.NOISE_REDUCTION_MODE_OFF
            "nrHq" -> CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
            else -> CaptureRequest.NOISE_REDUCTION_MODE_FAST
        })
        set(CaptureRequest.EDGE_MODE, if (variant == "edgeOff") CaptureRequest.EDGE_MODE_OFF else CaptureRequest.EDGE_MODE_FAST)
        set(CaptureRequest.HOT_PIXEL_MODE, if (variant == "hotPixelOff") CaptureRequest.HOT_PIXEL_MODE_OFF else CaptureRequest.HOT_PIXEL_MODE_FAST)
        set(CaptureRequest.SHADING_MODE, CaptureRequest.SHADING_MODE_FAST)
        set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_FAST)
        set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_FAST)
        set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST)
        set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF)
        set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_OFF)
        set(CaptureRequest.STATISTICS_HOT_PIXEL_MAP_MODE, false)
        set(CaptureRequest.CONTROL_ZOOM_RATIO, 1f)
        if (variant != "noMaxFps") set(recMax, 60)
        if (variant != "noMinFps") set(recMin, 60)
        if (variant != "noDrMode") set(recDr, if (variant == "drSdr") 0 else 3)
    }

    /** A GPU-texture consumer that latches every preview frame and draws nothing. */
    private class TextureConsumer(size: Size) {
        val thread = HandlerThread("IdlePowerGl").apply { start() }
        private val handler = Handler(thread.looper)
        private var display = EGL14.EGL_NO_DISPLAY
        private var context = EGL14.EGL_NO_CONTEXT
        private var pbuffer = EGL14.EGL_NO_SURFACE
        private var texture: SurfaceTexture? = null
        var surface: Surface? = null
        val frames = AtomicLong()
        val lastTimestamp = AtomicLong()

        init {
            val done = CountDownLatch(1)
            val error = AtomicReference<Throwable?>()
            handler.post {
                try {
                    display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                    val version = IntArray(2)
                    check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
                    val configs = arrayOfNulls<EGLConfig>(1)
                    val count = IntArray(1)
                    check(EGL14.eglChooseConfig(display, intArrayOf(
                        EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                        EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                        EGL14.EGL_NONE), 0, configs, 0, 1, count, 0) && count[0] > 0) { "eglChooseConfig" }
                    context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                        intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
                    pbuffer = EGL14.eglCreatePbufferSurface(display, configs[0],
                        intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
                    check(EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)) { "eglMakeCurrent" }
                    val names = IntArray(1)
                    GLES20.glGenTextures(1, names, 0)
                    GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, names[0])
                    val st = SurfaceTexture(names[0])
                    st.setDefaultBufferSize(size.width, size.height)
                    st.setOnFrameAvailableListener({
                        runCatching { it.updateTexImage(); lastTimestamp.set(it.timestamp); frames.incrementAndGet() }
                    }, handler)
                    texture = st
                    surface = Surface(st)
                } catch (t: Throwable) {
                    error.set(t)
                } finally {
                    done.countDown()
                }
            }
            check(done.await(5, TimeUnit.SECONDS)) { "GL consumer did not start" }
            error.get()?.let { throw it }
        }

        fun release() {
            val done = CountDownLatch(1)
            handler.post {
                runCatching { surface?.release(); texture?.release() }
                runCatching {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    EGL14.eglDestroySurface(display, pbuffer)
                    EGL14.eglDestroyContext(display, context)
                    EGL14.eglTerminate(display)
                }
                done.countDown()
            }
            done.await(3, TimeUnit.SECONDS)
            thread.quitSafely()
        }
    }

    /** Frames counted on one output: count and last sensor timestamp, with a mark for the measured window. */
    private class Counter(val frames: () -> Long, val timestamp: () -> Long) {
        var markFrames = 0L
        var markTimestamp = 0L
        fun mark() { markFrames = frames(); markTimestamp = timestamp() }
        fun fps(): Double {
            val dt = timestamp() - markTimestamp
            return if (dt <= 0 || markTimestamp == 0L) Double.NaN else (frames() - markFrames) * 1e9 / dt
        }
    }

    private fun encoderSurface(hlg: Boolean, report: JSONObject): Pair<MediaCodec, Surface> {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, 3840, 2160).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 120_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (hlg) {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            } else {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)
            }
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            report.put("encoder", "${codec.name} 3840x2160 ${if (hlg) "Main10 HLG" else "Main SDR"}, configured, never started")
            return codec to surface
        } catch (t: Throwable) {
            codec.release()
            throw t
        }
    }

    @SuppressLint("MissingPermission")
    fun run(context: Context, variant: String, holdSeconds: Int, iso: Int, exposureNs: Long): JSONObject {
        require(variant in variants) { "Unknown variant $variant; known: $variants" }
        val plan = plan(variant)
        val report = JSONObject().put("variant", variant).put("holdSeconds", holdSeconds)
        val manager = context.getSystemService(CameraManager::class.java)
        val chars = manager.getCameraCharacteristics("0")
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val physicalIds = chars.physicalCameraIds
        report.put("capabilities", JSONObject()
            .put("physicalIds", physicalIds.toString())
            .put("noiseReductionModes", chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.toList().toString())
            .put("edgeModes", chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)?.toList().toString())
            .put("hotPixelModes", chars.get(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES)?.toList().toString())
            .put("videoStabilizationModes", chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toList().toString())
            .put("oisModes", chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.toList().toString())
            .put("dynamicRangeProfiles", chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)?.supportedProfiles.toString())
            .put("yuvSizesListed320x240", map?.getOutputSizes(ImageFormat.YUV_420_888)?.contains(Size(320, 240)))
            .put("privateSizesListed1280x720", map?.getOutputSizes(SurfaceTexture::class.java)?.contains(Size(1280, 720))))
        val cameraThread = HandlerThread("IdlePowerCamera").apply { start() }
        val handler = Handler(cameraThread.looper)
        var consumer: TextureConsumer? = null
        var reader: ImageReader? = null
        var encoder: Pair<MediaCodec, Surface>? = null
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        val failure = AtomicReference<Throwable?>()
        try {
            val preview = TextureConsumer(plan.preview).also { consumer = it }
            val analysisFrames = AtomicLong()
            val analysisTimestamp = AtomicLong()
            val analysis = plan.analysis?.let { size ->
                ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 4).apply {
                    setOnImageAvailableListener({ r ->
                        while (true) {
                            val image = runCatching { r.acquireNextImage() }.getOrNull() ?: break
                            analysisTimestamp.set(image.timestamp); analysisFrames.incrementAndGet()
                            image.close()
                        }
                    }, handler)
                }
            }.also { reader = it }
            if (plan.encoder) encoder = encoderSurface(plan.encoderHlg, report)

            val opened = CountDownLatch(1)
            manager.openCamera("0", object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) { device = camera; opened.countDown() }
                override fun onDisconnected(camera: CameraDevice) { failure.set(IllegalStateException("Disconnected")); opened.countDown() }
                override fun onError(camera: CameraDevice, error: Int) { failure.set(IllegalStateException("Camera error $error")); opened.countDown() }
            }, handler)
            check(opened.await(8, TimeUnit.SECONDS)) { "Camera did not open" }
            failure.get()?.let { throw it }
            val camera = checkNotNull(device)

            val pinPhysical = PHYSICAL in physicalIds
            fun output(surface: Surface, hlg: Boolean = false) = OutputConfiguration(surface).apply {
                if (pinPhysical) setPhysicalCameraId(PHYSICAL)
                if (hlg) setDynamicRangeProfile(DynamicRangeProfiles.HLG10)
            }
            val outputs = ArrayList<OutputConfiguration>()
            val streams = JSONArray()
            outputs += output(checkNotNull(preview.surface))
            streams.put("preview ${plan.preview} PRIVATE (GPU texture) STANDARD")
            analysis?.let { outputs += output(it.surface); streams.put("analysis ${plan.analysis} YUV_420_888 x4 STANDARD") }
            encoder?.let { outputs += output(it.second, plan.encoderHlg); streams.put("encoder 3840x2160 ${if (plan.encoderHlg) "HLG10" else "STANDARD"} (not targeted)") }
            report.put("streams", streams).put("physicalPinned", pinPhysical)

            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(checkNotNull(preview.surface))
                analysis?.let { addTarget(it.surface) }
                applySettings(variant, iso, exposureNs)
            }
            report.put("request", JSONObject()
                .put("aeMode", builder.get(CaptureRequest.CONTROL_AE_MODE))
                .put("iso", builder.get(CaptureRequest.SENSOR_SENSITIVITY))
                .put("exposureNs", builder.get(CaptureRequest.SENSOR_EXPOSURE_TIME))
                .put("frameDurationNs", builder.get(CaptureRequest.SENSOR_FRAME_DURATION))
                .put("aeFps", builder.get(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE)?.toString())
                .put("captureIntent", builder.get(CaptureRequest.CONTROL_CAPTURE_INTENT))
                .put("nr", builder.get(CaptureRequest.NOISE_REDUCTION_MODE))
                .put("edge", builder.get(CaptureRequest.EDGE_MODE))
                .put("hotPixel", builder.get(CaptureRequest.HOT_PIXEL_MODE))
                .put("vstab", builder.get(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE))
                .put("ois", builder.get(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE))
                .put("recordingMaxFps", runCatching { builder.get(recMax) }.getOrNull())
                .put("recordingMinFps", runCatching { builder.get(recMin) }.getOrNull())
                .put("recordingDrMode", runCatching { builder.get(recDr) }.getOrNull()))

            val configured = CountDownLatch(1)
            val sessionConfig = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, { handler.post(it) },
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(value: CameraCaptureSession) { session = value; configured.countDown() }
                    override fun onConfigureFailed(value: CameraCaptureSession) { failure.set(IllegalStateException("Configure failed")); configured.countDown() }
                }).apply { setSessionParameters(builder.build()) }
            report.put("sessionSupportedQuery", runCatching { camera.isSessionConfigurationSupported(sessionConfig).toString() }
                .getOrElse { "query failed: $it" })
            val configureStart = SystemClock.elapsedRealtime()
            camera.createCaptureSession(sessionConfig)
            check(configured.await(10, TimeUnit.SECONDS)) { "Session did not configure" }
            failure.get()?.let { report.put("rejected", it.toString()); return report }
            report.put("configureMs", SystemClock.elapsedRealtime() - configureStart)

            val results = AtomicLong()
            val failed = AtomicLong()
            val resultTimestamp = AtomicLong()
            val lastResult = AtomicReference<TotalCaptureResult?>()
            val firstResultAt = AtomicLong()
            val repeatStart = SystemClock.elapsedRealtime()
            checkNotNull(session).setRepeatingRequest(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                    firstResultAt.compareAndSet(0L, SystemClock.elapsedRealtime())
                    result.get(CaptureResult.SENSOR_TIMESTAMP)?.let(resultTimestamp::set)
                    results.incrementAndGet(); lastResult.set(result)
                }
                override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) { failed.incrementAndGet() }
            }, handler)
            Log.i(TAG, "variant=$variant streams=$streams started")

            val counters = linkedMapOf(
                "preview" to Counter({ preview.frames.get() }, { preview.lastTimestamp.get() }),
                "results" to Counter({ results.get() }, { resultTimestamp.get() }),
            )
            if (analysis != null) counters["analysis"] = Counter({ analysisFrames.get() }, { analysisTimestamp.get() })
            // Rates over the hold after a 5 s settle, logged every 10 s.
            val settle = 5
            SystemClock.sleep(settle * 1000L)
            counters.values.forEach { it.mark() }
            var elapsed = settle
            while (elapsed < holdSeconds) {
                val step = minOf(10, holdSeconds - elapsed)
                SystemClock.sleep(step * 1000L)
                elapsed += step
                failure.get()?.let { throw it }
                Log.i(TAG, "variant=$variant t=${elapsed}s " + counters.entries.joinToString(" ") { (k, c) -> "%s=%.3f".format(k, c.fps()) } +
                    " failed=${failed.get()}")
            }
            val fps = JSONObject()
            counters.forEach { (k, c) -> fps.put(k, "%.3f".format(c.fps())) }
            report.put("fps", fps).put("failedCaptures", failed.get())
                .put("firstResultMs", if (firstResultAt.get() == 0L) -1 else firstResultAt.get() - repeatStart)
            lastResult.get()?.let { r ->
                report.put("lastResult", JSONObject()
                    .put("aeMode", r.get(CaptureResult.CONTROL_AE_MODE))
                    .put("iso", r.get(CaptureResult.SENSOR_SENSITIVITY))
                    .put("exposureNs", r.get(CaptureResult.SENSOR_EXPOSURE_TIME))
                    .put("frameDurationNs", r.get(CaptureResult.SENSOR_FRAME_DURATION))
                    .put("afMode", r.get(CaptureResult.CONTROL_AF_MODE))
                    .put("afState", r.get(CaptureResult.CONTROL_AF_STATE))
                    .put("focusDiopters", r.get(CaptureResult.LENS_FOCUS_DISTANCE))
                    .put("nr", r.get(CaptureResult.NOISE_REDUCTION_MODE))
                    .put("edge", r.get(CaptureResult.EDGE_MODE))
                    .put("hotPixel", r.get(CaptureResult.HOT_PIXEL_MODE))
                    .put("vstab", r.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE))
                    .put("ois", r.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE))
                    .put("captureIntent", r.get(CaptureResult.CONTROL_CAPTURE_INTENT))
                    .put("physicalId", r.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)))
            }
            Log.i(TAG, "variant=$variant done fps=$fps")
            return report
        } catch (t: Throwable) {
            report.put("failure", t.toString())
            return report
        } finally {
            runCatching { session?.stopRepeating() }
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { reader?.close() }
            runCatching { encoder?.second?.release() }
            runCatching { encoder?.first?.release() }
            runCatching { consumer?.release() }
            cameraThread.quitSafely()
            Log.i(TAG, "variant=$variant released")
        }
    }
}
