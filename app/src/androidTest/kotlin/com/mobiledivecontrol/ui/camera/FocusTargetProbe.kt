package com.mobiledivecontrol.ui.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Isolated hardware probe for a static scene: which camera results still describe the subject's
 * focus plane while the application, not the camera, positions the lens. Experimental requests
 * never enter the application's focus path.
 */
internal object FocusTargetProbe {
    private val dofKey = CaptureResult.Key("samsung.android.control.dofSingleData", IntArray::class.java)
    private val lensInfoKey = CaptureResult.Key("samsung.android.lens.info.currentInfo", IntArray::class.java)
    private val pdKey = CaptureResult.Key("com.ss.stats.pdlib.SS_PDAF_OSD_DATA", FloatArray::class.java)
    private val lensPosRequestKey = CaptureRequest.Key("samsung.android.lens.focusLensPos", Int::class.javaObjectType)

    @SuppressLint("MissingPermission")
    fun run(context: Context, sweepOnly: Boolean = false): JSONObject {
        val manager = context.getSystemService(CameraManager::class.java)
        val report = JSONObject()
        val thread = HandlerThread("FocusTargetProbe").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(1920, 1080, ImageFormat.YUV_420_888, 3)
        val sharpness = java.util.concurrent.atomic.AtomicLong(0L)
        reader.setOnImageAvailableListener({
            it.acquireLatestImage()?.use { image ->
                // Mean absolute horizontal luma step over the centre quarter, every 2nd row.
                val plane = image.planes[0]; val buffer = plane.buffer; val stride = plane.rowStride
                var sum = 0L; var count = 0L
                var y = image.height * 3 / 8
                while (y < image.height * 5 / 8) {
                    var x = image.width * 3 / 8
                    val end = image.width * 5 / 8
                    var previous = buffer.get(y * stride + x).toInt() and 0xFF
                    while (++x < end) {
                        val value = buffer.get(y * stride + x).toInt() and 0xFF
                        sum += Math.abs(value - previous); previous = value; count++
                    }
                    y += 2
                }
                if (count > 0) sharpness.set(sum * 1000L / count)
            }
        }, handler)
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        val failure = AtomicReference<Throwable?>()
        try {
            val opened = CountDownLatch(1)
            manager.openCamera("0", object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) { device = camera; opened.countDown() }
                override fun onDisconnected(camera: CameraDevice) { failure.set(IllegalStateException("Disconnected")); opened.countDown() }
                override fun onError(camera: CameraDevice, error: Int) { failure.set(IllegalStateException("Camera error $error")); opened.countDown() }
            }, handler)
            check(opened.await(8, TimeUnit.SECONDS))
            failure.get()?.let { throw it }
            val configured = CountDownLatch(1)
            checkNotNull(device).createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                listOf(OutputConfiguration(reader.surface)), { handler.post(it) }, object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(value: CameraCaptureSession) { session = value; configured.countDown() }
                    override fun onConfigureFailed(value: CameraCaptureSession) { failure.set(IllegalStateException("Configure failed")); configured.countDown() }
                }))
            check(configured.await(8, TimeUnit.SECONDS))
            failure.get()?.let { throw it }
            val camera = checkNotNull(device)
            val live = checkNotNull(session)

            /** Runs one repeating request for [ms] and returns every completed result. */
            fun phase(ms: Long, trigger: Int? = null, configure: CaptureRequest.Builder.() -> Unit): List<TotalCaptureResult> {
                val results = java.util.Collections.synchronizedList(ArrayList<TotalCaptureResult>())
                val callback = object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) { results += result }
                }
                fun builder() = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply { addTarget(reader.surface); configure() }
                live.setRepeatingRequest(builder().build(), callback, handler)
                if (trigger != null) live.capture(builder().apply { set(CaptureRequest.CONTROL_AF_TRIGGER, trigger) }.build(), callback, handler)
                SystemClock.sleep(ms)
                return results.toList()
            }
            fun summary(name: String, results: List<TotalCaptureResult>): JSONObject {
                val tail = results.takeLast((results.size / 2).coerceAtLeast(1))
                fun span(values: List<Number>) = if (values.isEmpty()) "none" else "${values.minOf { it.toDouble() }}..${values.maxOf { it.toDouble() }}"
                return JSONObject().put("phase", name).put("frames", results.size)
                    .put("afMode", tail.lastOrNull()?.get(CaptureResult.CONTROL_AF_MODE))
                    .put("afStates", tail.mapNotNull { it.get(CaptureResult.CONTROL_AF_STATE) }.distinct().toString())
                    .put("lensDiopters", span(tail.mapNotNull { it.get(CaptureResult.LENS_FOCUS_DISTANCE) }))
                    .put("actuator", span(tail.mapNotNull { it.get(lensInfoKey)?.getOrNull(3) }))
                    .put("dofTarget", span(tail.mapNotNull { it.get(dofKey)?.getOrNull(1) }))
                    .put("dofConfidence", span(tail.mapNotNull { it.get(dofKey)?.getOrNull(2) }))
                    .put("pd", tail.mapNotNull { it.get(pdKey)?.getOrNull(0)?.toDouble() }.let { v ->
                        if (v.isEmpty()) "none" else { val m = v.average(); "%.2f sd %.2f n %d".format(m, Math.sqrt(v.sumOf { (it - m) * (it - m) } / v.size), v.distinct().size) } })
                    .put("iso", tail.lastOrNull()?.get(CaptureResult.SENSOR_SENSITIVITY))
                    .put("dofDistinctTargets", tail.mapNotNull { it.get(dofKey)?.getOrNull(1) }.distinct().size)
            }
            /** Every result key rendered as text, for finding values that follow the lens offset. */
            fun snapshot(result: TotalCaptureResult): Map<String, String> = result.keys.associate { key ->
                key.name to runCatching {
                    when (val value = result.get(key)) {
                        is IntArray -> value.take(24).toString()
                        is FloatArray -> value.take(24).toString()
                        is LongArray -> value.take(24).toString()
                        is DoubleArray -> value.take(24).toString()
                        is ByteArray -> value.take(48).toString()
                        is Array<*> -> value.take(8).toString()
                        else -> value.toString().take(200)
                    }
                }.getOrDefault("unreadable")
            }

            val phases = JSONArray()
            if (sweepOnly) {
                val reference = phase(3000) { set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) }
                phases.put(summary("continuous video (reference)", reference))
                phases.getJSONObject(0).put("sharp", sharpness.get())
                val centre = reference.last().get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 6f
                for (step in -8..8) {
                    val diopters = (centre + step * 0.25f).coerceIn(0f, 10f)
                    phases.put(summary("af off, lens $diopters D", phase(700) {
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                        set(CaptureRequest.LENS_FOCUS_DISTANCE, diopters)
                    }).put("sharp", sharpness.get()))
                }
                return report.put("phases", phases)
            }
            // 0. The camera's own continuous autofocus: the reference plane for this scene.
            val reference = phase(4000) { set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) }
            phases.put(summary("continuous video (reference)", reference))
            val referenceDiopters = reference.last().get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 2f
            val referenceSnapshot = snapshot(reference.last())

            // 1. Autofocus off, lens parked in front of and behind the subject.
            val offsets = listOf(0.3f, 9.5f, (referenceDiopters + 2f).coerceAtMost(10f), (referenceDiopters - 2f).coerceAtLeast(0f))
            val offSnapshots = ArrayList<Map<String, String>>()
            for (diopters in offsets) {
                val results = phase(1800) {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    set(CaptureRequest.LENS_FOCUS_DISTANCE, diopters)
                }
                phases.put(summary("af off, lens $diopters D", results))
                offSnapshots += snapshot(results.last())
            }
            // Keys whose value differs between the far-parked and near-parked lens (first two offsets).
            val varying = JSONObject()
            for ((name, far) in offSnapshots[0]) {
                val near = offSnapshots[1][name] ?: continue
                if (far != near) varying.put(name, JSONObject().put("lensFar", far).put("lensNear", near).put("reference", referenceSnapshot[name]))
            }
            report.put("keysThatChangeWithLensOffsetWhileAfOff", varying)

            // 2. One-shot autofocus mode left idle: does the lens hold, and does the target stay live?
            for (diopters in listOf(0.3f, 9.5f)) {
                phase(1200) {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    set(CaptureRequest.LENS_FOCUS_DISTANCE, diopters)
                }
                phases.put(summary("auto mode idle after lens $diopters D", phase(1800) {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                }))
            }
            // 3. One-shot mode idle with a commanded lens position (public and vendor keys).
            phases.put(summary("auto mode idle, LENS_FOCUS_DISTANCE 0.3", phase(1800) {
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                set(CaptureRequest.LENS_FOCUS_DISTANCE, 0.3f)
            }))
            val actuatorFar = phase(1200) {
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                set(CaptureRequest.LENS_FOCUS_DISTANCE, 0.3f)
            }.last().get(lensInfoKey)?.getOrNull(3)
            report.put("actuatorAtFar", actuatorFar)
            if (actuatorFar != null) {
                phase(1200) { set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) }
                phases.put(summary("continuous video with vendor lens position $actuatorFar", runCatching {
                    phase(1800) {
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                        set(lensPosRequestKey, actuatorFar)
                    }
                }.getOrElse { emptyList() }))
            }
            // 4. Time-shared: mostly off (lens commanded), a short stretch of continuous autofocus.
            // How far does the camera move the lens in 100 ms, and is the target fresh by then?
            for (diopters in listOf(0.3f, 9.5f)) {
                phase(1200) {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    set(CaptureRequest.LENS_FOCUS_DISTANCE, diopters)
                }
                phases.put(summary("continuous for 100 ms after lens $diopters D", phase(100) {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                }))
                phases.put(summary("continuous for 300 ms after that", phase(300) {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                }))
            }
            return report.put("referenceDiopters", referenceDiopters.toDouble()).put("phases", phases)
        } finally {
            session?.close(); device?.close(); reader.close(); thread.quitSafely()
        }
    }
}
