package com.mobiledivecontrol.ui.camera

import androidx.compose.ui.draw.clipToBounds

import android.content.Context
import android.widget.FrameLayout
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import com.mobiledivecontrol.core.CameraState
import com.mobiledivecontrol.core.CameraCommand
import com.mobiledivecontrol.core.PlatformEffect
import com.mobiledivecontrol.core.SafetyState
import com.mobiledivecontrol.theme.DiveColors
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import com.mobiledivecontrol.platform.CompassReading

/** Owns one visible viewfinder. CameraX ties its TextureView listener to the PreviewView instance. */
internal class CameraPreviewHost(context: Context) : FrameLayout(context) {
    var target by mutableStateOf(PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
    })
        private set

    init { addView(target) }

    fun select(mode: PreviewView.ImplementationMode): PreviewView {
        if (target.implementationMode != mode) {
            removeView(target)
            target = PreviewView(context).apply { implementationMode = mode }
            addView(target)
        }
        return target
    }
}

/**
 * True when this [PreviewView.getBitmap] copy holds no frame. On a SurfaceView CameraX returns its
 * zero-filled bitmap even after a PixelCopy error or its 100 ms timeout, while a camera frame is
 * opaque at the centre under FILL_CENTER and FIT. Both getBitmap paths return a software ARGB_8888
 * bitmap; the HARDWARE guard only keeps getPixel legal if that ever changes.
 */
private fun android.graphics.Bitmap.isBlankCopy(): Boolean =
    width <= 0 || height <= 0 ||
        (config != android.graphics.Bitmap.Config.HARDWARE &&
            android.graphics.Color.alpha(getPixel(width / 2, height / 2)) == 0)

@Composable
fun StateDrivenCameraPreview(
    lifecycleOwner: LifecycleOwner,
    cameraState: CameraState,
    safetyState: SafetyState,
    effects: List<PlatformEffect>,
    onEffectsConsumed: () -> Unit,
    onDetectedLenses: ((List<String>) -> Unit)? = null,
    onCapabilities: ((com.mobiledivecontrol.core.CameraCapabilities) -> Unit)? = null,
    onMeteredExposure: ((com.mobiledivecontrol.core.MeteredExposure) -> Unit)? = null,
    onPointingGesture: ((PointingGesture) -> Unit)? = null,
    onCameraCommand: ((CameraCommand) -> Unit)? = null,
    compassReadings: StateFlow<CompassReading>,
    modifier: Modifier = Modifier,
    readCameraState: (() -> CameraState)? = null,
    /** The full live camera state when [cameraState] is the HUD's copy with the metered readout cleared. */
    liveCameraState: State<CameraState>? = null,
) {
    // The controller must see every state tick, metered readout included, exactly as before the
    // HUD stopped rendering that field; only this host reads the live holder.
    val liveState = liveCameraState?.value ?: cameraState
    val context = LocalContext.current
    val controller = remember(context) { CameraRuntimeController(context) }
    val coroutineScope = rememberCoroutineScope()
    var cameraReady by remember { mutableStateOf(false) }
    var lastStablePreviewFrame by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var heldTransitionFrame by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var awaitingReplacementStream by remember { mutableStateOf(false) }
    // True once the current stream has shown a real frame. CameraX reports STREAMING on a
    // TextureView (COMPATIBLE) only after its next frame was drawn, so STREAMING sets it there.
    // On a SurfaceView STREAMING follows the first capture result, not a shown frame, so there
    // only onPreviewPresented sets it: STREAMING alone could store a black cover frame.
    var previewFramePresented by remember { mutableStateOf(false) }
    var previewStreamState by remember {
        mutableStateOf(PreviewView.StreamState.IDLE)
    }
    // The frame currently shown as the restart cover (see the lifecycle observer below), so its
    // own fallback, cooling and detach clear only that cover and never a graph-change cover.
    var resumeCover by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    fun dropResumeCover() {
        val cover = resumeCover ?: return
        resumeCover = null
        if (heldTransitionFrame === cover) heldTransitionFrame = null
    }

    val previewView = remember(context) { CameraPreviewHost(context) }
    val presentationTarget = previewView.target

    DisposableEffect(lifecycleOwner, previewView) {
        cameraReady = false
        controller.attach(
            previewView = previewView,
            lifecycleOwner = lifecycleOwner,
            initialState = liveState,
            onReady = { ready ->
                cameraReady = ready
            },
            onDetectedLenses = onDetectedLenses,
            onCapabilities = onCapabilities,
            readCameraState = readCameraState,
            onMeteredExposure = onMeteredExposure,
            onPointingGesture = onPointingGesture,
            onCameraCommand = onCameraCommand,
            onGraphReplacementRequired = { onContinuityFramePresented ->
                // The controller invokes this at the exact teardown boundary, after all graph
                // debounce/coalescing has completed. Capture the still-live preview now and
                // acknowledge only after Compose has submitted the covering bitmap twice.
                awaitingReplacementStream = true
                previewFramePresented = false
                controller.copyPreviewForTransition { bitmap ->
                    // A SurfaceView copy can come back zero-filled after a PixelCopy error or
                    // timeout; a black cover is worse than the last known-good frame.
                    heldTransitionFrame = bitmap?.takeUnless { it.isBlankCopy() } ?: lastStablePreviewFrame
                    coroutineScope.launch {
                        withFrameNanos { }
                        withFrameNanos { }
                        onContinuityFramePresented()
                    }
                }
            },
            onPreviewPresented = {
                cameraReady = true
                // Both CameraX's TextureView and the direct recorder confirm a real replacement
                // frame. Waiting for an IDLE -> STREAMING edge could leave this cover up forever
                // while the panorama mini preview continued updating from ImageAnalysis.
                heldTransitionFrame = null
                resumeCover = null
                awaitingReplacementStream = false
                previewFramePresented = true
            },
        )

        onDispose {
            dropResumeCover()
            controller.detach()
        }
    }

    // A SurfaceView viewfinder loses its Surface on every stop (screen off, Home, Recents), where
    // the legacy TextureView kept its last image. One copy taken at pause covers the restart
    // until the reopened camera presents. A pause without a stop never shows it. One-shot work
    // per lifecycle event only.
    DisposableEffect(lifecycleOwner, controller) {
        var pauseCopy: android.graphics.Bitmap? = null
        var copyToken = 0
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    val token = ++copyToken
                    pauseCopy = null
                    controller.copySurfaceViewPreviewForResume { bitmap ->
                        if (token == copyToken) pauseCopy = bitmap?.takeUnless { it.isBlankCopy() }
                    }
                }
                Lifecycle.Event.ON_START -> {
                    val cover = pauseCopy
                    pauseCopy = null
                    copyToken++
                    if (cover != null && heldTransitionFrame == null && !controller.cameraCooling.value &&
                        previewView.target.implementationMode == PreviewView.ImplementationMode.PERFORMANCE
                    ) {
                        resumeCover = cover
                        heldTransitionFrame = cover
                        // The first presented frame normally lifts it. This is the same bound as
                        // the controller's post-resume stream check.
                        coroutineScope.launch {
                            kotlinx.coroutines.delay(CameraRuntimeController.RESUME_STREAM_CHECK_DELAY_MS)
                            if (resumeCover === cover) dropResumeCover()
                        }
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    copyToken++
                    pauseCopy = null
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            copyToken++
            pauseCopy = null
        }
    }

    LaunchedEffect(controller) {
        androidx.compose.runtime.snapshotFlow { controller.cameraCooling.value }.collect { cooling ->
            if (cooling) dropResumeCover()
        }
    }

    DisposableEffect(lifecycleOwner, presentationTarget) {
        val observer = Observer<PreviewView.StreamState> { state ->
            previewStreamState = state
            if (state == PreviewView.StreamState.STREAMING) {
                cameraReady = true
                if (presentationTarget.implementationMode == PreviewView.ImplementationMode.COMPATIBLE) {
                    previewFramePresented = true
                }
            } else {
                previewFramePresented = false
            }
        }
        presentationTarget.previewStreamState.observe(lifecycleOwner, observer)
        onDispose {
            presentationTarget.previewStreamState.removeObserver(observer)
        }
    }

    LaunchedEffect(presentationTarget, previewStreamState, awaitingReplacementStream, previewFramePresented) {
        if (previewStreamState == PreviewView.StreamState.STREAMING &&
            !awaitingReplacementStream && previewFramePresented
        ) {
            // Keep one known-good frame outside PreviewView's surface lifetime. CameraX destroys
            // and recreates TextureView's SurfaceTexture for several graph changes, so querying
            // PreviewView only at switch time is not a guarantee: the state can arrive after the
            // surface-release callback during rapid navigation.
            kotlinx.coroutines.delay(120L)
            presentationTarget.bitmap?.takeUnless { it.isBlankCopy() }?.let { lastStablePreviewFrame = it }
        }
    }

    LaunchedEffect(controller, compassReadings) {
        compassReadings.collect { controller.updateHeading(it.headingDegrees) }
    }

    LaunchedEffect(liveState) {
        controller.applyState(
            cameraState = liveState,
            waterPressureKpa = safetyState.waterPressureKpa,
            atmosphericPressureKpa = safetyState.barometricPressureKpa,
            surfaceAmbientKpa = safetyState.surfaceAmbientKpa,
            waterTemperatureC = safetyState.waterTemperatureC,
        )
    }

    LaunchedEffect(safetyState.waterPressureKpa, safetyState.barometricPressureKpa,
        safetyState.surfaceAmbientKpa, safetyState.waterTemperatureC) {
        controller.updateDiveReadings(safetyState.waterPressureKpa, safetyState.barometricPressureKpa,
            safetyState.surfaceAmbientKpa, safetyState.waterTemperatureC)
    }

    LaunchedEffect(effects) {
        if (effects.isEmpty()) {
            return@LaunchedEffect
        }
        effects.forEach { effect ->
            if (effect is PlatformEffect.ExecuteCamera) {
                controller.execute(effect.command)
            }
        }
        onEffectsConsumed()
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
        val aspectSpec = com.mobiledivecontrol.core.CameraCatalog.settingsFor(liveState)
            .firstOrNull { it.id.endsWith(".aspect_ratio") }
        val aspect = aspectSpec?.let { com.mobiledivecontrol.core.CameraCatalog.currentValue(liveState, it) }
        val ratio = when (aspect) {
            "1:1" -> 1f
            "4:3" -> 4f / 3f
            "Full" -> null
            "16:9" -> 16f / 9f
            else -> null
        }
        val frameModifier = if (ratio == null) Modifier.fillMaxSize() else {
            val width = minOf(maxWidth, maxHeight * ratio)
            Modifier.size(width, width / ratio).align(Alignment.Center)
        }
        AndroidView(
            factory = { previewView },
            // PreviewView already applies CameraX's sensor/display rotation and front mirroring.
            // A second 180-degree rotation inverted the image (and leaked across saved lens modes).
            modifier = frameModifier.clipToBounds(),
        )

        heldTransitionFrame?.let { bitmap ->
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = frameModifier,
            )
        }

        val cooling by controller.cameraCooling
        if (!cameraReady || cooling) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(DiveColors.DeepBlack),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoCamera,
                        contentDescription = null,
                        tint = DiveColors.DiveCyan,
                        modifier = Modifier.size(48.dp),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (cooling) "Camera cooling · Preview resumes automatically" else "Starting camera...",
                        color = DiveColors.TextSecondary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
