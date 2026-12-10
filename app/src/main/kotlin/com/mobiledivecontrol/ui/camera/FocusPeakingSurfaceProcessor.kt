package com.mobiledivecontrol.ui.camera

import com.mobiledivecontrol.DiveLog
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import androidx.annotation.RequiresApi
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * GPU-accelerated focus peaking via OpenGL ES 2.0 fragment shader.
 *
 * Sits in the CameraX preview pipeline as a [SurfaceProcessor] within a
 * [androidx.camera.core.CameraEffect]. The Sobel edge-detection shader runs
 * on the **same** frame the user sees, at full preview resolution, with zero
 * latency. This eliminates the drift / jitter inherent in CPU bitmap overlays.
 *
 * When [peakingEnabled] is `false` the shader is a trivial texture pass-through
 * (single texture fetch per pixel — negligible GPU cost).
 */
class FocusPeakingSurfaceProcessor internal constructor(
    private val cbExecutor: Executor,
    private val frameShader: SurfaceFrameShader? = null,
) : SurfaceProcessor {

    companion object {
        private const val TAG = "FocusPeaking"

        // ── Vertex shader ─────────────────────────────────────────────
        private const val VS = """
attribute vec4 aPos;
attribute vec2 aTex;
varying vec2 vTex;
uniform mat4 uSTM;
void main() {
    gl_Position = aPos;
    // uSTM is the CameraX-adjusted transform (updateTransformMatrix), which already
    // encodes every rotation/crop the OUTPUT surface expects — with or without
    // stream sharing. No hand-tuned rotation may live here: it would be correct for
    // exactly one pipeline shape and wrong the moment a use case is added.
    vTex = (uSTM * vec4(aTex, 0.0, 1.0)).xy;
}
"""

        // ── Fragment shader (Sobel edge peaking) ──────────────────────
        internal const val FS = """
#extension GL_OES_EGL_image_external : require
precision mediump float;
varying vec2 vTex;
uniform samplerExternalOES uSamp;
uniform vec2  uStep;
uniform float uOn;
uniform float uThr;
uniform float uExposure;

void main() {
    vec4 c = texture2D(uSamp, vTex);
    vec3 signalWeights = vec3(0.2627, 0.6780, 0.0593);
    float signal = dot(c.rgb, signalWeights);
    vec4 display = c;

    // Preview-signal exposure aids. This is an IRE estimate of the encoded preview signal,
    // never a claim about sensor RAW and never written to the recording surface.
    if (uExposure > 0.5 && uExposure < 2.5) {
        float threshold = uExposure < 1.5 ? 0.70 : 0.95;
        float stripe = step(6.0, mod(gl_FragCoord.x + gl_FragCoord.y, 12.0));
        float active = smoothstep(threshold - 0.015, threshold + 0.015, signal);
        vec4 zebra = mix(vec4(0.05, 0.05, 0.05, 1.0), vec4(1.0), stripe);
        display = mix(display, zebra, active * 0.78);
    } else if (uExposure > 2.5) {
        vec3 falseColour;
        if (signal < 0.03) falseColour = vec3(0.35, 0.0, 0.45);
        else if (signal < 0.10) falseColour = vec3(0.05, 0.1, 0.95);
        else if (signal < 0.42) falseColour = vec3(0.05, 0.65, 0.95);
        else if (signal < 0.58) falseColour = vec3(0.18, 0.72, 0.22);
        else if (signal < 0.70) falseColour = vec3(0.55, 0.55, 0.55);
        else if (signal < 0.90) falseColour = vec3(1.0, 0.78, 0.0);
        else falseColour = vec3(0.95, 0.05, 0.05);
        display = vec4(falseColour, 1.0);
    }

    if (uOn < 0.5) { gl_FragColor = display; return; }

    vec3 w = vec3(0.299, 0.587, 0.114);
    float lc = dot(c.rgb, w);
    if (lc >= 0.97) { gl_FragColor = display; return; }
    float tl = dot(texture2D(uSamp, vTex + uStep*vec2(-1,-1)).rgb, w);
    float tc = dot(texture2D(uSamp, vTex + uStep*vec2( 0,-1)).rgb, w);
    float tr = dot(texture2D(uSamp, vTex + uStep*vec2( 1,-1)).rgb, w);
    float ml = dot(texture2D(uSamp, vTex + uStep*vec2(-1, 0)).rgb, w);
    float mr = dot(texture2D(uSamp, vTex + uStep*vec2( 1, 0)).rgb, w);
    float bl = dot(texture2D(uSamp, vTex + uStep*vec2(-1, 1)).rgb, w);
    float bc = dot(texture2D(uSamp, vTex + uStep*vec2( 0, 1)).rgb, w);
    float br = dot(texture2D(uSamp, vTex + uStep*vec2( 1, 1)).rgb, w);

    float gx = (tr + 2.0*mr + br) - (tl + 2.0*ml + bl);
    float gy = (bl + 2.0*bc + br) - (tl + 2.0*tc + tr);
    float edge = sqrt(gx*gx + gy*gy);

    // Contrast-normalized response: dividing by local mean luma makes the measure
    // relative, so in-focus texture peaks equally in shadow and in light instead of
    // only the brightest edges crossing a fixed threshold.
    float mean = (tl + tc + tr + ml + mr + bl + bc + br) * 0.125;
    float norm = edge / (mean + 0.05);
    // Both conditions make the final overlay weight zero. Skip the four coarse taps.
    if (norm <= uThr || mean >= 0.97) { gl_FragColor = display; return; }

    // Dual-scale sharpness ratio — the true focus discriminator. A genuinely sharp
    // edge completes its transition within one pixel, so its fine-pitch gradient
    // matches its coarse-pitch gradient (ratio near 1). A defocused edge is a ramp:
    // the 1-px gradient sees only a fraction of the step the 2-px gradient sees
    // (ratio near 0.5). Vendor sharpening halos and plain contrast cannot fake this.
    float l2 = dot(texture2D(uSamp, vTex + uStep*vec2(-2.0, 0.0)).rgb, w);
    float r2 = dot(texture2D(uSamp, vTex + uStep*vec2( 2.0, 0.0)).rgb, w);
    float u2 = dot(texture2D(uSamp, vTex + uStep*vec2( 0.0,-2.0)).rgb, w);
    float d2 = dot(texture2D(uSamp, vTex + uStep*vec2( 0.0, 2.0)).rgb, w);
    float cgx = r2 - l2;
    float cgy = d2 - u2;
    float coarse = 4.0 * sqrt(cgx*cgx + cgy*cgy);
    float ratio = edge / (coarse + 0.02);

    // Blown highlights carry steep gradients whether or not they are in focus — a
    // lamp halo peaks at any lens position. Never peak on or beside saturation.
    // 0.55, not the theoretical ~0.9: the vendor ISP's noise reduction spreads even a
    // perfectly focused edge across 2-3 pixels, which alone costs a third of the ratio.
    // Genuine defocus sits near 0.3-0.4, so the margin holds.
    // Sensor noise is the dominant false positive underwater, where ISO runs into the
    // thousands. It defeats the test above because it is spatially UNCORRELATED: a noisy
    // pixel differs sharply from its immediate neighbours but carries no 2-px structure,
    // so its fine gradient is large, its coarse gradient is near zero, and the ratio lands
    // far ABOVE 1 — sailing through a one-sided "ratio > 0.55" test as if it were the
    // sharpest thing in frame. A real edge cannot do that: whatever step it makes across
    // 1 px it must also make across 2, which pins its ratio near 1.
    //
    // Two bounds close it, and neither costs a texture fetch:
    //   - an UPPER ratio bound, rejecting the physically impossible "sharper than sharp"
    //   - a floor on the coarse gradient, so a region must have real structure at 2 px
    //     and not merely a noisy centre pixel
    // SOFT, not binary. A hard threshold makes every pixel sitting near the boundary flip
    // between painted and unpainted as noise nudges it across, frame after frame — which is
    // seen as sparkle, and as isolated dots where single pixels cross alone. Grading the
    // overlay instead means a marginal pixel settles at a marginal opacity and simply stops
    // flickering. It also removes a divergent branch, so the wavefront no longer splits.
    //
    // Each factor is the same test as before, widened into a ramp:
    //   edge     - contrast-normalised gradient clearing the user's threshold
    //   focused  - the dual-scale ratio inside its band; the UPPER edge of the band is the
    //              noise rejector, since uncorrelated noise scores far above a real edge
    //   solid    - genuine 2-px structure, so a lone noisy pixel cannot light up
    //   safe     - not on or beside saturation, where any lens position looks sharp
    float edgeAmt  = smoothstep(uThr, uThr * 1.6, norm);
    float focused  = smoothstep(0.45, 0.60, ratio) * (1.0 - smoothstep(1.7, 2.2, ratio));
    float solid    = smoothstep(0.015, 0.030, coarse);
    float safe     = (1.0 - smoothstep(0.92, 0.97, lc)) * (1.0 - smoothstep(0.92, 0.97, mean));
    float amount   = edgeAmt * focused * solid * safe;

    gl_FragColor = mix(display, vec4(0.0, 0.9, 0.0, 1.0), amount);
}
"""

        private val QUAD = floatArrayOf(-1f,-1f, 1f,-1f, -1f,1f, 1f,1f)
        private val TCOORD = floatArrayOf(0f,0f, 1f,0f, 0f,1f, 1f,1f)
    }

    // ── Public knobs ──────────────────────────────────────────────────
    @Volatile var peakingEnabled = false
    @Volatile var reduceViewfinderLoad = false
        set(value) {
            if (field == value) return
            field = value
            glH.post(::updateDisplayRate)
        }
    private var lastPreviewTimestampNs = 0L
    /** 0 off, 1 zebra 70 IRE, 2 zebra 95 IRE, 3 false colour. */
    @Volatile var exposureAssistMode = 0

    /**
     * Timestamp of the last frame that actually reached the display surface. This is the
     * pipeline's true heartbeat: PreviewView's stream state only tracks the camera, so it
     * stays STREAMING while this GL stage silently drops every frame (e.g. the SurfaceView
     * surface was destroyed in background and eglSwapBuffers fails without throwing).
     */
    @Volatile var lastDrawSuccessAtMs = 0L
    @Volatile var peakingThreshold = 0.9f

    // CameraX may deliver the previous effect's SurfaceRequest/SurfaceOutput callbacks after a
    // replacement graph has already been bound. Each CameraEffect receives a generation-scoped
    // wrapper so those stale callbacks can only release their own resources, never the active
    // PreviewView surface.
    private val bindingGenerationLock = Any()
    @Volatile private var activeBindingGeneration = 0L
    @Volatile private var released = false
    private var firstOutputFrame: (() -> Unit)? = null

    /** Camera2 preview adapter. Only the display passes through peaking; encoder targets stay separate. */
    fun attachDirectPreview(size: android.util.Size, output: Surface, rotationDegrees: Int,
        onReady: (Surface) -> Unit, onPresented: () -> Unit, onError: (Throwable) -> Unit) {
        val generation = synchronized(bindingGenerationLock) { ++activeBindingGeneration }
        glH.post {
            try {
                check(!released && frameShader == null)
                eglInit()
                makeTemporarySurfaceCurrent()
                progInit()
                bufInit()
                texInit(size.width, size.height)
                directPreview = true
                firstOutputFrame = onPresented
                android.opengl.Matrix.setIdentityM(directRotation, 0)
                android.opengl.Matrix.translateM(directRotation, 0, 0.5f, 0.5f, 0f)
                android.opengl.Matrix.rotateM(directRotation, 0, -rotationDegrees.toFloat(), 0f, 0f, 1f)
                android.opengl.Matrix.translateM(directRotation, 0, -0.5f, -0.5f, 0f)
                outW = size.width
                outH = size.height
                outGeneration = generation
                outEgl = EGL14.eglCreateWindowSurface(dpy, cfg, output, intArrayOf(EGL14.EGL_NONE), 0)
                check(outEgl != EGL14.EGL_NO_SURFACE) { "Could not attach focus preview" }
                val st = checkNotNull(inST)
                st.setOnFrameAvailableListener({ draw(generation, generation, st) }, glH)
                val surface = checkNotNull(inSurf)
                cbExecutor.execute { if (!released) onReady(surface) }
            } catch (error: Throwable) { cbExecutor.execute { onError(error) } }
        }
    }

    fun newBinding(cameraBindingGeneration: Long, fixed60Display: Boolean = false, onPresented: (() -> Unit)? = null): SurfaceProcessor {
        val surfaceGeneration = synchronized(bindingGenerationLock) {
            check(!released) { "Focus peaking processor is released" }
            ++activeBindingGeneration
        }
        lastDrawSuccessAtMs = 0L
        return object : SurfaceProcessor {
            override fun onInputSurface(request: SurfaceRequest) {
                onInputSurface(surfaceGeneration, cameraBindingGeneration, request, fixed60Display)
            }

            override fun onOutputSurface(output: SurfaceOutput) {
                onOutputSurface(surfaceGeneration, output, fixed60Display, onPresented)
            }
        }
    }

    // ── GL thread ─────────────────────────────────────────────────────
    private val glThread = HandlerThread("GL-FocusPeak").apply { start() }
    private val glH = Handler(glThread.looper)

    // ── EGL ───────────────────────────────────────────────────────────
    private var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var cfg: EGLConfig? = null
    private var tmpSurf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var currentSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    // ── Input ─────────────────────────────────────────────────────────
    private var inST: SurfaceTexture? = null
    private var inSurf: Surface? = null
    private var inTex = 0

    // ── Output ────────────────────────────────────────────────────────
    private data class EffectOutput(val output: SurfaceOutput, val egl: EGLSurface, val generation: Long)
    private val effectOutputs = mutableListOf<EffectOutput>()
    // Portrait outputs whose EGL connect is waiting for the previous producer (connectEffectOutput).
    private val connectingEffectOutputs = mutableListOf<SurfaceOutput>()
    private var outEgl: EGLSurface = EGL14.EGL_NO_SURFACE
    private var outSO: SurfaceOutput? = null
    private var fixedRateDisplay: Surface? = null
    private var lastDisplaySlotNs = 0L
    private var outGeneration = 0L
    private var directPreview = false
    private val directRotation = FloatArray(16)
    private var outW = 0
    private var outH = 0
    private var inW = 0
    private var inH = 0

    // ── Program ───────────────────────────────────────────────────────
    private var prog = 0
    private var lPos = -1; private var lTex = -1
    private var lSTM = -1; private var lSamp = -1
    private var lStep = -1; private var lOn = -1; private var lThr = -1
    private var lExposure = -1
    private var vb: FloatBuffer? = null
    private var tb: FloatBuffer? = null
    private var lastSwapFailLogAtMs = 0L
    private val stm = FloatArray(16)       // raw SurfaceTexture transform
    private val outStm = FloatArray(16)    // CameraX-adjusted transform for the output surface

    // ──────────────────────────────────────────────────────────────────
    override fun onInputSurface(request: SurfaceRequest) {
        val generation = activeBindingGeneration
        onInputSurface(generation, generation, request)
    }

    private fun onInputSurface(
        surfaceGeneration: Long,
        cameraBindingGeneration: Long,
        request: SurfaceRequest,
        fixed60Display: Boolean = false,
    ) {
        val sz = request.resolution
        // The single number that sizes every other GPU decision here: StreamSharing may hand
        // this node a surface scaled for the UHD video child rather than for preview, which is
        // 4x the per-frame bandwidth on a pass that runs whether Assist is on or off.
        DiveLog.i(
            TAG,
            "peaking input surface ${sz.width}x${sz.height} " +
                "surfaceGeneration=$surfaceGeneration cameraGeneration=$cameraBindingGeneration",
        )
        val posted = glH.post {
            if (released || surfaceGeneration != activeBindingGeneration) {
                request.willNotProvideSurface()
                return@post
            }
            try {
                eglInit()
                // A previous binding leaves this context current on its PreviewView window.
                // That window may already be disconnected by the time CameraX delivers the
                // replacement input callback. Create the new external texture only while the
                // durable pbuffer is current; otherwise glGenTextures can silently operate
                // against a destroyed EGLSurface and the new binding swaps black forever.
                makeTemporarySurfaceCurrent()
                progInit()
                bufInit()
                texInit(sz.width, sz.height)
                // The release callback must free ONLY the surfaces of THIS request. On a
                // rebind (camera eviction recovery, lifecycle stop/start) the previous
                // request's callback fires AFTER the replacement input exists — a blind
                // releaseIn() here destroyed the NEW SurfaceTexture and left the preview
                // permanently black while camera frames kept flowing.
                val st = inST!!
                val surf = inSurf!!
                val tex = inTex
                request.provideSurface(surf, cbExecutor) {
                    glH.post {
                        st.release()
                        surf.release()
                        if (tex != 0) GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
                        if (inST === st) {
                            inST = null
                            inSurf = null
                            inTex = 0
                        }
                    }
                }
                if (fixed60Display && Build.VERSION.SDK_INT >= 33) {
                    listenOnDisplayClock(surfaceGeneration, cameraBindingGeneration, st)
                } else {
                    st.setOnFrameAvailableListener({ draw(surfaceGeneration, cameraBindingGeneration, st) }, glH)
                }
            } catch (e: Exception) {
                Log.e(TAG, "onInputSurface failed", e)
                runCatching { request.willNotProvideSurface() }
            }
        }
        if (!posted) runCatching { request.willNotProvideSurface() }
    }

    override fun onOutputSurface(output: SurfaceOutput) {
        onOutputSurface(activeBindingGeneration, output)
    }

    @RequiresApi(33)
    private fun listenOnDisplayClock(generation: Long, cameraGeneration: Long, input: SurfaceTexture) {
        val clock = Choreographer.getInstance() // GL thread looper
        var queued = false
        val pulse = object : Choreographer.VsyncCallback {
            override fun onVsync(data: Choreographer.FrameData) {
                queued = false
                if (!reduceViewfinderLoad || released || generation != activeBindingGeneration || inST !== input) return
                // Pick the earliest timeline that still has a submission deadline. The
                // preferred timeline can queue a finished viewfinder an extra refresh ahead.
                val now = System.nanoTime()
                val timeline = data.frameTimelines.firstOrNull { it.deadlineNanos > now }
                    ?: data.preferredFrameTimeline
                val slot = timeline.expectedPresentationTimeNanos
                val early = skipWarmPreviewFrame(reduceViewfinderLoad, lastDisplaySlotNs, slot)
                draw(generation, cameraGeneration, input, slot, early)
                // A slower viewfinder can drain a camera frame between display slots. Show the
                // newest latched image on its next slot even if the camera then stops sending.
                if (early && input.timestamp != lastPreviewTimestampNs) {
                    queued = true
                    clock.postVsyncCallback(this)
                }
            }
        }
        input.setOnFrameAvailableListener({
            // The camera already paces the full-rate preview. Waiting for another display
            // callback lets the next buffer replace this one before updateTexImage().
            if (!reduceViewfinderLoad) {
                draw(generation, cameraGeneration, input)
            } else if (!queued) {
                queued = true
                clock.postVsyncCallback(pulse)
            }
        }, glH)
    }

    private fun updateDisplayRate() {
        val surface = fixedRateDisplay ?: return
        if (Build.VERSION.SDK_INT >= 30 && surface.isValid) {
            try {
                surface.setFrameRate(if (reduceViewfinderLoad) 30f else 60f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            } catch (error: RuntimeException) {
                DiveLog.d(TAG, "Display surface retired before frame-rate hint", error)
            }
        }
    }

    /**
     * GL thread. Withdraws this processor's display-rate vote. PreviewView reuses a same-size SurfaceView
     * across graphs, so a vote left on it would pace graphs that never asked for one. A rate of 0
     * withdraws it, as the controller's setDisplayFrameRate(holder.surface, 0f) does.
     */
    private fun clearFixedRateDisplay() {
        val surface = fixedRateDisplay ?: return
        fixedRateDisplay = null
        if (Build.VERSION.SDK_INT >= 30 && surface.isValid) {
            try {
                surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            } catch (error: RuntimeException) {
                DiveLog.d(TAG, "Display surface retired before frame-rate clear", error)
            }
        }
    }

    private fun onOutputSurface(generation: Long, output: SurfaceOutput, fixed60Display: Boolean = false,
                                onPresented: (() -> Unit)? = null) {
        if (released || generation != activeBindingGeneration) {
            output.close()
            return
        }
        val posted = glH.post {
            if (released || generation != activeBindingGeneration) {
                output.close()
                return@post
            }
            try {
                // SurfaceProcessor does not guarantee callback ordering. Initialising EGL here
                // as well makes an output-first callback safe instead of relying on input-first.
                eglInit()
                // Never destroy a window surface while it is still the context's current draw
                // target. Qualcomm accepts that sequence but the next external-texture binding
                // can remain black even though eglSwapBuffers keeps returning true.
                makeTemporarySurfaceCurrent()
                progInit()
                bufInit()
                if (frameShader != null) {
                    val stale = effectOutputs.filter { it.generation != generation || it.output.targets == output.targets }
                    stale.forEach { EGL14.eglDestroySurface(dpy, it.egl); it.output.close() }
                    effectOutputs.removeAll(stale.toSet())
                    val surface = output.getSurface(cbExecutor) {
                        glH.post {
                            connectingEffectOutputs.remove(output)
                            val entry = effectOutputs.firstOrNull { it.output === output }
                            if (entry != null) {
                                makeTemporarySurfaceCurrent()
                                EGL14.eglDestroySurface(dpy, entry.egl)
                                effectOutputs.remove(entry)
                            }
                            output.close()
                        }
                    }
                    connectEffectOutput(output, surface, generation, onPresented, attempt = 0)
                    return@post
                }
                if (outEgl != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(dpy, outEgl)
                    outEgl = EGL14.EGL_NO_SURFACE
                }
                // Destroying EGL first disconnects NATIVE_WINDOW_API_EGL before CameraX closes
                // the old SurfaceOutput and hands the same PreviewView buffer queue back to us.
                outSO?.close()
                outSO = output
                outGeneration = generation
                firstOutputFrame = onPresented
                lastDisplaySlotNs = 0L
                outW = output.size.width
                outH = output.size.height
                DiveLog.i(TAG, "peaking output surface ${outW}x${outH} generation=$generation")
                val surf = output.getSurface(cbExecutor) { }
                connectPreviewOutput(output, surf, generation, fixed60Display, attempt = 0)
            } catch (e: Exception) {
                Log.e(TAG, "onOutputSurface failed", e)
                output.close()
            }
        }
        if (!posted) output.close()
    }

    /**
     * GL thread. PreviewView reuses a same-size SurfaceView across graphs, and CameraX hands it to this
     * processor without waiting for the previous direct graph's camera stream to let go. A buffer queue
     * takes one producer, so eglCreateWindowSurface fails (EGL_BAD_ALLOC) until the camera deletes that
     * stream. Retry briefly instead of freezing until the watchdog rebuilds the camera; draw() skips the
     * output and the held transition frame stays up meanwhile. suspendForDirectPreview, release() and a
     * newer output close or replace [outSO], which ends the loop.
     */
    private fun connectPreviewOutput(
        output: SurfaceOutput,
        surf: Surface,
        generation: Long,
        fixed60Display: Boolean,
        attempt: Int,
    ) {
        if (released || generation != activeBindingGeneration || outSO !== output ||
            outEgl != EGL14.EGL_NO_SURFACE) return
        val egl = EGL14.eglCreateWindowSurface(dpy, cfg, surf, intArrayOf(EGL14.EGL_NONE), 0)
        if (egl == EGL14.EGL_NO_SURFACE) {
            val error = EGL14.eglGetError()
            if (eglConnectRetryable(error, attempt)) {
                if (attempt == 0) {
                    Log.w(
                        TAG,
                        "Preview output still connected to the previous producer generation=$generation " +
                            "error=0x${Integer.toHexString(error)}; retrying",
                    )
                }
                postConnectRetry(output) { connectPreviewOutput(output, surf, generation, fixed60Display, attempt + 1) }
                return
            }
            Log.e(
                TAG,
                "Could not connect EGL to preview output generation=$generation " +
                    "error=0x${Integer.toHexString(error)} attempts=${attempt + 1}",
            )
            output.close()
            outSO = null
            clearFixedRateDisplay()
            outGeneration = 0L
            return
        }
        outEgl = egl
        if (attempt > 0) DiveLog.i(TAG, "preview output connected after $attempt retries generation=$generation")
        // The same reused Surface going to another fixed binding keeps its vote: updateDisplayRate
        // re-applies it below, so it never flaps through 0.
        if (!fixed60Display || fixedRateDisplay !== surf) clearFixedRateDisplay()
        fixedRateDisplay = surf.takeIf { fixed60Display }
        updateDisplayRate()
    }

    /**
     * GL thread. [connectPreviewOutput] for a portrait output. Between attempts the output waits in
     * [connectingEffectOutputs], not [effectOutputs], so draws skip it while the close listener,
     * suspendForDirectPreview and release() can still close it. release() quits the looper, which drops
     * a pending retry, so the list is what closes it there.
     */
    private fun connectEffectOutput(
        output: SurfaceOutput,
        surface: Surface,
        generation: Long,
        onPresented: (() -> Unit)?,
        attempt: Int,
    ) {
        // A retry that is no longer listed was closed while it waited.
        if (attempt > 0 && !connectingEffectOutputs.remove(output)) return
        if (released || generation != activeBindingGeneration) {
            output.close()
            return
        }
        val egl = EGL14.eglCreateWindowSurface(dpy, cfg, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (egl == EGL14.EGL_NO_SURFACE) {
            val error = EGL14.eglGetError()
            if (eglConnectRetryable(error, attempt)) {
                if (attempt == 0) {
                    Log.w(
                        TAG,
                        "Portrait output still connected to the previous producer generation=$generation " +
                            "error=0x${Integer.toHexString(error)}; retrying",
                    )
                }
                connectingEffectOutputs += output
                postConnectRetry(output) { connectEffectOutput(output, surface, generation, onPresented, attempt + 1) }
                return
            }
            Log.e(
                TAG,
                "Could not connect portrait output generation=$generation " +
                    "error=0x${Integer.toHexString(error)} attempts=${attempt + 1}",
            )
            output.close()
            return
        }
        if (attempt > 0) DiveLog.i(TAG, "portrait output connected after $attempt retries generation=$generation")
        if (frameShader is PortraitPhotoPreview) frameShader.onOutput(output)
        effectOutputs += EffectOutput(output, egl, generation)
        if (output.targets and androidx.camera.core.CameraEffect.PREVIEW != 0) firstOutputFrame = onPresented
    }

    /** GL thread. A later attempt runs outside onOutputSurface's try block, so it fails the same way here. */
    private fun postConnectRetry(output: SurfaceOutput, retry: () -> Unit) {
        glH.postDelayed({
            try {
                retry()
            } catch (e: Exception) {
                Log.e(TAG, "onOutputSurface failed", e)
                output.close()
            }
        }, EGL_CONNECT_RETRY_DELAY_MS)
    }

    // ── Draw ──────────────────────────────────────────────────────────
    private fun draw(
        surfaceGeneration: Long,
        cameraBindingGeneration: Long,
        requestedInput: SurfaceTexture,
        displaySlotNs: Long = 0L,
        betweenSlots: Boolean = false,
    ) {
        if (released || surfaceGeneration != activeBindingGeneration || inST !== requestedInput) return
        val st = inST ?: return
        if (frameShader != null) {
            drawEffectOutputs(surfaceGeneration, cameraBindingGeneration, st)
            return
        }
        if (outEgl == EGL14.EGL_NO_SURFACE) return
        if (outGeneration != surfaceGeneration) return
        if (outSO == null && !directPreview) return
        try {
            // SurfaceTexture.updateTexImage() requires the texture's GL context to be current.
            // After a mode/resolution rebind the old window was deliberately parked above, so
            // bind the replacement output before consuming its first camera buffer.
            if (!makeCurrent(outEgl)) {
                val error = EGL14.eglGetError()
                Log.w(
                    TAG,
                    "eglMakeCurrent failed for surfaceGeneration=$surfaceGeneration error=0x" +
                        Integer.toHexString(error),
                )
                return
            }
            st.updateTexImage()
            val sourceFrameTimestampNs = st.timestamp
            // Drain every input buffer. On this preview-only output, skip the GPU pass
            // between display frames. The encoder has its own surface.
            if (betweenSlots || skipWarmPreviewFrame(
                    reduceViewfinderLoad && displaySlotNs == 0L, lastPreviewTimestampNs, sourceFrameTimestampNs,
                )) return
            st.getTransformMatrix(stm)
            // Ask CameraX what the output surface actually wants: it composes the input
            // transform with whatever rotation/crop this pipeline shape introduces.
            if (directPreview) android.opengl.Matrix.multiplyMM(outStm, 0, stm, 0, directRotation, 0)
            else outSO?.updateTransformMatrix(outStm, stm)

            GLES20.glViewport(0, 0, outW, outH)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            // texInit selected this program and unit. updateTexImage binds the external texture.
            GLES20.glUniformMatrix4fv(lSTM, 1, false, outStm, 0)
            GLES20.glUniform1f(lOn, if (peakingEnabled) 1f else 0f)
            GLES20.glUniform1f(lThr, peakingThreshold)
            GLES20.glUniform1f(lExposure, exposureAssistMode.toFloat())

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            if (displaySlotNs != 0L) {
                // EGL supplies a lower bound, whereas Choreographer predicts the centre of
                // a refresh. Allow the panel clock to arrive fractionally before that estimate.
                EGLExt.eglPresentationTimeANDROID(dpy, outEgl, displaySlotNs - 1_000_000L)
            }
            if (EGL14.eglSwapBuffers(dpy, outEgl)) {
                lastDisplaySlotNs = displaySlotNs
                lastPreviewTimestampNs = sourceFrameTimestampNs
                firstOutputFrame?.let { callback ->
                    firstOutputFrame = null
                    cbExecutor.execute { if (!released && surfaceGeneration == activeBindingGeneration) callback() }
                }
                lastDrawSuccessAtMs = SystemClock.elapsedRealtime()
                CameraPipelineTelemetry.recordDisplayedFrame(
                    cameraBindingGeneration,
                    lastDrawSuccessAtMs,
                    sourceFrameTimestampNs,
                )
            } else {
                lastDisplaySlotNs = 0L
                currentSurface = EGL14.EGL_NO_SURFACE
                // Swap failure does NOT throw — without this check a dead output surface
                // (destroyed while backgrounded) looks like a healthy pipeline upstream.
                val now = SystemClock.elapsedRealtime()
                if (now - lastSwapFailLogAtMs > 1000L) {
                    lastSwapFailLogAtMs = now
                    val error = Integer.toHexString(EGL14.eglGetError())
                    Log.w(TAG, "eglSwapBuffers failed — output surface dead? err=0x$error")
                    CameraPipelineTelemetry.recordPreviewSwapFailure("egl=0x$error")
                }
            }
        } catch (e: Exception) {
            currentSurface = EGL14.EGL_NO_SURFACE
            Log.e(TAG, "draw error", e)
        }
    }

    // ── EGL init ──────────────────────────────────────────────────────
    private fun drawEffectOutputs(generation: Long, cameraGeneration: Long, st: SurfaceTexture) {
        try {
            // Input latching only needs this context. Keep the last live output current.
            if (currentSurface == EGL14.EGL_NO_SURFACE) makeTemporarySurfaceCurrent()
            st.updateTexImage()
            st.getTransformMatrix(stm)
            val timestamp = st.timestamp
            for (entry in effectOutputs) {
                if (entry.generation != generation) continue
                val output = entry.output
                val preview = output.targets and androidx.camera.core.CameraEffect.PREVIEW != 0
                // A combined target can feed a recording. Only skip a dedicated display surface.
                if (output.targets == androidx.camera.core.CameraEffect.PREVIEW &&
                    skipWarmPreviewFrame(reduceViewfinderLoad, lastPreviewTimestampNs, timestamp)) continue
                if (!makeCurrent(entry.egl)) continue
                output.updateTransformMatrix(outStm, stm)
                if (frameShader is PortraitPhotoPreview) frameShader.prepare(inTex, outStm)
                GLES20.glViewport(0, 0, output.size.width, output.size.height)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                GLES20.glUseProgram(prog)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, inTex)
                GLES20.glUniform1i(lSamp, 0)
                GLES20.glUniformMatrix4fv(lSTM, 1, false, outStm, 0)
                GLES20.glUniform2f(lStep, 1f / maxOf(inW, 1), 1f / maxOf(inH, 1))
                GLES20.glUniform1f(lOn, if (preview && peakingEnabled) 1f else 0f)
                GLES20.glUniform1f(lThr, peakingThreshold)
                GLES20.glUniform1f(lExposure, if (preview) exposureAssistMode.toFloat() else 0f)
                vb!!.position(0)
                GLES20.glVertexAttribPointer(lPos, 2, GLES20.GL_FLOAT, false, 0, vb)
                GLES20.glEnableVertexAttribArray(lPos)
                tb!!.position(0)
                GLES20.glVertexAttribPointer(lTex, 2, GLES20.GL_FLOAT, false, 0, tb)
                GLES20.glEnableVertexAttribArray(lTex)
                frameShader?.bind(inW, inH, timestamp)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                // The encoder needs the camera PTS. The dedicated display surface keeps EGL's automatic
                // queue time: SurfaceFlinger reads a desired present time on CLOCK_MONOTONIC, while the
                // camera stamps CLOCK_BOOTTIME, which runs ahead by any deep-sleep time.
                if (output.targets != androidx.camera.core.CameraEffect.PREVIEW) {
                    android.opengl.EGLExt.eglPresentationTimeANDROID(dpy, entry.egl, timestamp)
                }
                if (!EGL14.eglSwapBuffers(dpy, entry.egl)) {
                    currentSurface = EGL14.EGL_NO_SURFACE
                } else if (preview) {
                    lastPreviewTimestampNs = timestamp
                    firstOutputFrame?.let { callback ->
                        firstOutputFrame = null
                        cbExecutor.execute { if (!released && generation == activeBindingGeneration) callback() }
                    }
                    lastDrawSuccessAtMs = SystemClock.elapsedRealtime()
                    CameraPipelineTelemetry.recordDisplayedFrame(cameraGeneration, lastDrawSuccessAtMs, timestamp)
                }
            }
        } catch (error: Exception) {
            currentSurface = EGL14.EGL_NO_SURFACE
            Log.e(TAG, "Portrait output failed", error)
        }
    }

    private fun releaseEffectOutputs() {
        effectOutputs.forEach { EGL14.eglDestroySurface(dpy, it.egl); it.output.close() }
        effectOutputs.clear()
        // Never connected, so there is no EGL surface to destroy. Their pending retry finds them gone.
        connectingEffectOutputs.forEach { it.close() }
        connectingEffectOutputs.clear()
    }

    private fun eglInit() {
        if (dpy != EGL14.EGL_NO_DISPLAY) return
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        EGL14.eglInitialize(dpy, v, 0, v, 1)
        val ca = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE)
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, if (frameShader != null) ca.dropLast(1).toIntArray() + intArrayOf(0x3142, 1, EGL14.EGL_NONE) else ca, 0, cfgs, 0, 1, n, 0)
        cfg = cfgs[0]!!
        ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        tmpSurf = EGL14.eglCreatePbufferSurface(dpy, cfg,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        makeTemporarySurfaceCurrent()
    }

    private fun makeTemporarySurfaceCurrent() {
        check(dpy != EGL14.EGL_NO_DISPLAY && ctx != EGL14.EGL_NO_CONTEXT) {
            "EGL context is not initialized"
        }
        check(tmpSurf != EGL14.EGL_NO_SURFACE) { "EGL pbuffer surface is not initialized" }
        if (!makeCurrent(tmpSurf)) {
            val error = EGL14.eglGetError()
            throw IllegalStateException(
                "Could not make EGL pbuffer current: 0x${Integer.toHexString(error)}",
            )
        }
    }

    // This thread owns the context. A preview-only stream keeps the same draw surface
    // across input frames, including frames drained between warm viewfinder updates.
    private fun makeCurrent(surface: EGLSurface): Boolean {
        if (currentSurface === surface) return true
        val bound = EGL14.eglMakeCurrent(dpy, surface, surface, ctx)
        currentSurface = if (bound) surface else EGL14.EGL_NO_SURFACE
        return bound
    }

    private fun progInit() {
        if (prog != 0) return
        val vs = compile(GLES20.GL_VERTEX_SHADER, VS)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, frameShader?.source ?: FS)
        prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        val s = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, s, 0)
        if (s[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetProgramInfoLog(prog)
            GLES20.glDeleteProgram(prog); prog = 0
            throw RuntimeException("Link: $log")
        }
        frameShader?.onProgram(prog)
        lPos  = GLES20.glGetAttribLocation(prog, "aPos")
        lTex  = GLES20.glGetAttribLocation(prog, "aTex")
        lSTM  = GLES20.glGetUniformLocation(prog, "uSTM")
        lSamp = GLES20.glGetUniformLocation(prog, "uSamp")
        lStep = GLES20.glGetUniformLocation(prog, "uStep")
        lOn   = GLES20.glGetUniformLocation(prog, "uOn")
        lThr  = GLES20.glGetUniformLocation(prog, "uThr")
        lExposure = GLES20.glGetUniformLocation(prog, "uExposure")
    }

    private fun bufInit() {
        if (vb != null) return
        vb = fbuf(QUAD); tb = fbuf(TCOORD)
    }

    private fun texInit(w: Int, h: Int) {
        inST?.setOnFrameAvailableListener(null)
        lastPreviewTimestampNs = 0L
        inW = w
        inH = h
        // This EGL context belongs to one processor. The plain preview keeps the same
        // program and quad across frames. Reapply its input-pixel pitch on every rebind.
        if (frameShader == null) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glUseProgram(prog)
            GLES20.glUniform1i(lSamp, 0)
            GLES20.glUniform2f(lStep, 1f / maxOf(w, 1), 1f / maxOf(h, 1))
            GLES20.glVertexAttribPointer(lPos, 2, GLES20.GL_FLOAT, false, 0, vb)
            GLES20.glEnableVertexAttribArray(lPos)
            GLES20.glVertexAttribPointer(lTex, 2, GLES20.GL_FLOAT, false, 0, tb)
            GLES20.glEnableVertexAttribArray(lTex)
        }
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        inTex = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, inTex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val st = SurfaceTexture(inTex)
        st.setDefaultBufferSize(w, h)
        inST = st
        inSurf = Surface(st)
    }

    // ── Cleanup ───────────────────────────────────────────────────────
    private fun releaseIn() {
        inST?.release(); inSurf?.release()
        inST = null; inSurf = null
        if (inTex != 0) { GLES20.glDeleteTextures(1, intArrayOf(inTex), 0); inTex = 0 }
    }

    /**
     * Disconnect the EGL consumer before CameraX connects PreviewView directly.
     *
     * RAW and Ultra HDR cannot coexist with a CameraEffect. Their graph therefore bypasses this
     * processor, but the previous effect's output callback can otherwise retain the same native
     * window long enough for the direct preview bind to race it and turn black. Invalidating the
     * generation first makes late callbacks harmless; the short latch guarantees EGL has let go
     * before CameraX attempts the replacement connection.
     */
    fun suspendForDirectPreview(timeoutMs: Long = 1_000L): Boolean {
        synchronized(bindingGenerationLock) { activeBindingGeneration++ }
        lastDrawSuccessAtMs = 0L
        val parked = CountDownLatch(1)
        if (!glH.post {
                try {
                    if (
                        dpy != EGL14.EGL_NO_DISPLAY &&
                        ctx != EGL14.EGL_NO_CONTEXT &&
                        tmpSurf != EGL14.EGL_NO_SURFACE
                    ) {
                        runCatching { makeTemporarySurfaceCurrent() }
                    }
                    releaseEffectOutputs()
                    if (outEgl != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglDestroySurface(dpy, outEgl)
                        outEgl = EGL14.EGL_NO_SURFACE
                    }
                    outSO?.close()
                    outSO = null
                    // Inside the latch: bindCamera waits here before a direct UHD60 graph votes on
                    // the same reused SurfaceView, so this clear cannot overwrite that vote.
                    clearFixedRateDisplay()
                    outGeneration = 0L
                } finally {
                    parked.countDown()
                }
            }
        ) {
            return false
        }
        return parked.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    fun release() {
        released = true
        synchronized(bindingGenerationLock) { activeBindingGeneration++ }
        glH.post {
            if (
                dpy != EGL14.EGL_NO_DISPLAY &&
                ctx != EGL14.EGL_NO_CONTEXT &&
                tmpSurf != EGL14.EGL_NO_SURFACE
            ) {
                runCatching { makeTemporarySurfaceCurrent() }
            }
            releaseEffectOutputs()
            frameShader?.release()
            releaseIn()
            if (prog != 0) { GLES20.glDeleteProgram(prog); prog = 0 }
            if (outEgl != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, outEgl)
            outEgl = EGL14.EGL_NO_SURFACE
            clearFixedRateDisplay()
            outSO?.close(); outSO = null; outGeneration = 0L
            if (tmpSurf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, tmpSurf)
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            currentSurface = EGL14.EGL_NO_SURFACE
            if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx)
            if (dpy != EGL14.EGL_NO_DISPLAY) EGL14.eglTerminate(dpy)
            dpy = EGL14.EGL_NO_DISPLAY; ctx = EGL14.EGL_NO_CONTEXT
        }
        glThread.quitSafely()
    }

    // ── Helpers ───────────────────────────────────────────────────────
    private fun compile(type: Int, src: String): Int {
        val id = GLES20.glCreateShader(type)
        GLES20.glShaderSource(id, src)
        GLES20.glCompileShader(id)
        val s = IntArray(1)
        GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, s, 0)
        if (s[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetShaderInfoLog(id)
            GLES20.glDeleteShader(id)
            throw RuntimeException("Compile: $log")
        }
        return id
    }

    private fun fbuf(a: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().apply { put(a); position(0) }
}

// eglCreateWindowSurface fails with EGL_BAD_ALLOC while native_window_api_connect finds the buffer queue
// still connected to another producer, such as the previous graph's camera stream on a reused
// SurfaceView. EGL_BAD_NATIVE_WINDOW is retried the same way. An attempt counter, not a clock, bounds
// the loop: a negative or huge attempt gives up.
internal const val EGL_CONNECT_RETRY_DELAY_MS = 16L
internal const val EGL_CONNECT_MAX_RETRIES = 94 // about 1.5 s

internal fun eglConnectRetryable(eglError: Int, attempt: Int): Boolean =
    (eglError == EGL14.EGL_BAD_ALLOC || eglError == EGL14.EGL_BAD_NATIVE_WINDOW) &&
        attempt in 0 until EGL_CONNECT_MAX_RETRIES
