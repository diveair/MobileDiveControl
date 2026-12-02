package com.mobiledivecontrol.ui

import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import com.mobiledivecontrol.ui.components.formatHeading
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.LifecycleOwner
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobiledivecontrol.core.AppMode
import com.mobiledivecontrol.core.stopExpanded
import com.mobiledivecontrol.core.AppState
import com.mobiledivecontrol.core.BleConnectionState
import com.mobiledivecontrol.core.CameraState
import com.mobiledivecontrol.core.CameraSettingSpec
import com.mobiledivecontrol.core.CameraCatalog
import com.mobiledivecontrol.core.CameraModeId
import com.mobiledivecontrol.core.DiveSettingsCommand
import com.mobiledivecontrol.core.HousingSealTransitions.Banner
import com.mobiledivecontrol.ui.dive.DiveAlertLayer
import com.mobiledivecontrol.ui.dive.compactStopVisible
import com.mobiledivecontrol.core.NavigationArrowMesh
import com.mobiledivecontrol.core.ProjectedArrowPoint
import com.mobiledivecontrol.theme.DiveColors
import com.mobiledivecontrol.ui.camera.ExpertRawCaptureState
import com.mobiledivecontrol.ui.camera.RecordingClock
import com.mobiledivecontrol.ui.components.ConnectionStatus
import com.mobiledivecontrol.ui.components.DepthGauge
import com.mobiledivecontrol.ui.components.liveHudNdlSeconds
import com.mobiledivecontrol.ui.components.DualBatteryIndicator
import com.mobiledivecontrol.ui.components.HousingLinkBanner
import com.mobiledivecontrol.ui.components.LinkNotice
import com.mobiledivecontrol.ui.components.rememberLinkNotice
import com.mobiledivecontrol.ui.components.SealCheckIndicator
import com.mobiledivecontrol.ui.components.VacuumCountdownChip
import com.mobiledivecontrol.platform.CompassReading
import kotlinx.coroutines.flow.StateFlow
import com.mobiledivecontrol.core.HeadingMath
import kotlin.math.abs
import kotlin.math.roundToInt
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

@Composable
fun CameraHudOverlay(
    state: AppState,
    liveWaterPressureKpa: Double? = state.safety.waterPressureKpa,
    useMetric: Boolean = true,
    modifier: Modifier = Modifier,
    bluetoothEnabled: Boolean = true,
    compassReadings: StateFlow<CompassReading>,
    onCompassMonitoring: (Boolean) -> Unit,
    lifecycleOwner: LifecycleOwner?,
    compassCovered: Boolean = false,
    targetHeading: Double? = null,
    hudVisible: Boolean = true,
    onSafetyCommand: (com.mobiledivecontrol.core.SafetyCommand) -> Unit = {},
    onDiveSettingsCommand: ((DiveSettingsCommand) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier.fillMaxSize()) {
        val menuBounds = remember { CameraMenuBounds() }
        androidx.compose.runtime.CompositionLocalProvider(LocalCameraMenuBounds provides menuBounds) { content() }

        // Full-screen menus such as Diagnostics already render these values in their own
        // layout. Keeping the camera HUD there would cover headings, formulae, and navigation.
        if (!hudVisible || state.camera.recordingLocationChooserVisible) {
            if (onDiveSettingsCommand != null) DiveAlertLayer(state, useMetric, onDiveSettingsCommand)
            return@Box
        }

        val showReadout = cameraDiveReadoutVisible(state.mode, state.camera)
        val skyGuideEnabled = remember(state.camera) { skyGuideStatusEnabled(state.camera) }
        val showSkyBearing = skyGuideEnabled && ExpertRawCaptureState.observerLatitudeDegrees.value != null &&
            ExpertRawCaptureState.observerLongitudeDegrees.value != null
        if (lifecycleOwner != null && !compassCovered && (showReadout || showSkyBearing)) {
            LifecycleResumeEffect(onCompassMonitoring, lifecycleOwner = lifecycleOwner) {
                onCompassMonitoring(true)
                onPauseOrDispose { onCompassMonitoring(false) }
            }
        }
        OverlayPill(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 16.dp, top = 16.dp),
        ) {
            Column(horizontalAlignment = Alignment.Start) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DualBatteryIndicator(
                        housingPercent = state.housing.batteryPercent,
                        phonePercent = state.phoneBatteryPercent,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    ConnectionStatus(bleState = state.bleConnectionState)
                }
                if (skyGuideEnabled) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (showSkyBearing) {
                            val reading by compassReadings.collectAsState()
                            formatSkyGuideBearing(reading.headingDegrees?.toFloat()
                                ?: ExpertRawCaptureState.skyAzimuthDegrees.value, ExpertRawCaptureState.skyAltitudeDegrees.value)
                        } else "SKY GUIDE",
                        color = DiveColors.TextPrimary,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        // The vacuum cluster owns top-centre: label, hold timer and the live reading in one
        // glance. Temperature moved down into the depth pill — the swap the diver asked for,
        // and the cluster needs the width more than a single degree figure ever did.
        //
        // The wrapper Box is measured even when the chip inside renders nothing, so the seal
        // chip's anchor below collapses back to the default the moment the cluster disappears.
        var clusterHeightPx by remember { mutableIntStateOf(0) }
        val currentResolutionStatus = remember(state.camera) { currentCameraResolutionStatusLabel(state.camera) }
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 16.dp)
                .onSizeChanged { clusterHeightPx = it.height },
        ) {
            VacuumCountdownChip(
                safety = state.safety,
                housingConnected = state.housing.connected,
            )
        }

        OverlayPill(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 16.dp, top = 16.dp),
        ) {
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = rememberClockText(),
                    color = DiveColors.TextPrimary,
                    style = MaterialTheme.typography.labelLarge,
                    fontFamily = FontFamily.Monospace,
                )
                if (currentResolutionStatus != null) {
                    Text(
                        text = currentResolutionStatus,
                        color = DiveColors.TextPrimary,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                if (state.camera.activeMode == CameraModeId.SlowMotion && state.camera.recordingPaused &&
                    RecordingClock.reviewUri.value != null) {
                    val frames = RecordingClock.reviewFrameCount.value
                    val captureMs = RecordingClock.durationMs.value
                    val measured = remember(frames, captureMs) {
                        if (frames != null && captureMs > 0) {
                            String.format(java.util.Locale.US, "%d frames · %.1f FPS avg", frames, frames * 1000.0 / captureMs)
                        } else "Recorded FPS unavailable"
                    }
                    Text(measured, style = MaterialTheme.typography.labelSmall, color = DiveColors.TextPrimary,
                        fontFamily = FontFamily.Monospace)
                }
            }
        }

        val bottomControlMenuOpen = state.mode in setOf(AppMode.CameraLive, AppMode.CameraAdjust) &&
            (state.camera.settingsEditing || state.camera.showMoreSettings)
        val measuredMenuHeight = with(LocalDensity.current) {
            val tray = menuBounds.trayHeightPx.toDp()
            if (state.camera.showMoreSettings && !state.camera.settingsEditing)
                maxOf(tray, menuBounds.optionsHeightPx.toDp() + 48.dp) else tray
        }.takeIf { it > 0.dp }
        val bottomPadding = cameraReadoutBottomPadding(state.mode, state.camera, measuredMenuHeight)

        if (showReadout) {
            HeadingReadout(state, compassReadings, targetHeading, liveWaterPressureKpa, useMetric,
                bottomControlMenuOpen, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomPadding))
            // Float in the gap above the mode button. Its height must never move the depth
            // pill or navigation arrow, including when pressure/time values alternate.
            com.mobiledivecontrol.ui.dive.AirPressureHud(
                state.airAlerts.simulation?.air ?: state.airAlerts,
                state.airAlerts.simulation?.profile ?: state.diveProfile,
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = (bottomPadding - 11.dp).coerceAtLeast(0.dp)),
            )
        }

        // Anchor the seal chip to the vacuum cluster's real bottom edge, not a guess: the cluster
        // is one line tall in the cap wait and two lines while the hold counts, and "SEAL PASSED"
        // belongs directly under the reading it certifies in both shapes.
        val density = LocalDensity.current
        val clusterBottom = with(density) { clusterHeightPx.toDp() }
        val sealTop = if (clusterHeightPx > 0) 16.dp + clusterBottom + SEAL_CLUSTER_GAP else SEAL_TOP
        val underwaterSealAlert = state.safety.sealMonitor.banner in setOf(
            com.mobiledivecontrol.core.HousingSealTransitions.Banner.B06, com.mobiledivecontrol.core.HousingSealTransitions.Banner.B07,
            com.mobiledivecontrol.core.HousingSealTransitions.Banner.B08, com.mobiledivecontrol.core.HousingSealTransitions.Banner.B10)
        val linkNotice = rememberLinkNotice(state)
        val showSeal = bluetoothEnabled && linkNotice == null && (state.bleConnectionState == com.mobiledivecontrol.core.BleConnectionState.Ready ||
            (state.housing.connected && underwaterSealAlert))
        val compactStop = onDiveSettingsCommand != null && compactStopVisible(state)
        var sealHeightPx by remember { mutableIntStateOf(0) }
        val sealVisible = showSeal && !com.mobiledivecontrol.core.airAlertVisible(state)
        SealCheckIndicator(
            safety = state.safety,
            zeroDepth = com.mobiledivecontrol.core.depthReadsZero(
                com.mobiledivecontrol.core.pressureDepthMeters(liveWaterPressureKpa), useMetric),
            housingConnected = sealVisible,
            showStatus = !compactStop,
            onTopContentHeightChanged = { sealHeightPx = it },
            onCommand = onSafetyCommand,
            topPadding = sealTop,
            coveredBackdrop = if (state.stopExpanded)
                com.mobiledivecontrol.ui.dive.safetyStopAccent(state.diveProfile) else null,
            modifier = Modifier.fillMaxSize(),
        )

        // Every housing-link state owns the same dead-centre anchor. Keeping the placement here,
        // outside the individual message variants, prevents reconnecting, Bluetooth-off and
        // failure states from drifting back to the old top-of-viewfinder slot.
        val alertAir = state.airAlerts.simulation?.air ?: state.airAlerts
        val airMessageVisible = !com.mobiledivecontrol.core.airAlertPresentationBlocked(state) &&
            (alertAir.prompt != null || alertAir.entry != null || alertAir.gasWarning?.visible == true)
        if (!airMessageVisible && !(showSeal && underwaterSealAlert)) HousingLinkBanner(
            bleState = state.bleConnectionState,
            bluetoothEnabled = bluetoothEnabled,
            housingBatteryPercent = state.housing.batteryPercent,
            reconnectingSession = state.safety.sealMonitor.wasDisconnected,
            showConnected = linkNotice == LinkNotice.Connected,
            modifier = Modifier.align(Alignment.Center),
        )
        if (onDiveSettingsCommand != null) {
            val aboveStop = if (sealVisible && state.safety.sealMonitor.banner != Banner.Status && sealHeightPx > 0)
                with(density) { sealHeightPx.toDp() } + SEAL_CLUSTER_GAP else 0.dp
            DiveAlertLayer(state, useMetric, onDiveSettingsCommand, compactTop = sealTop + aboveStop)
        }
    }
}

/**
 * A perspective-projected arrow prism lying on a virtual world-horizontal plane. The complete
 * face geometry comes from HeadingMath, so pitch and roll alter its vanishing point,
 * foreshortening and visible sides rather than merely rotating a flat icon.
 */
@Composable
private fun TargetHeadingArrow(
    liveMesh: State<NavigationArrowMesh?>,
    targetHeading: Double,
    onHeading: Boolean,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val arrowColor = if (onHeading) DiveColors.Success else DiveColors.HeadingViolet

    Spacer(
        modifier = modifier
            .size(if (compact) 16.dp else 30.dp)
            .graphicsLayer()
            .semantics {
                val turn = liveMesh.value?.yawErrorDegrees
                val direction = when {
                    onHeading -> "on target heading"
                    turn == null -> "target projected through camera perspective"
                    turn > 0.0 -> "turn right ${abs(turn).roundToInt()} degrees"
                    else -> "turn left ${abs(turn).roundToInt()} degrees"
                }
                contentDescription =
                    "Target ${targetHeading.roundToInt().mod(360)} degrees, $direction"
            }
            .drawWithCache {
                val scale = minOf(size.width, size.height) * 0.48f
                val cx = size.width * 0.5f
                val cy = size.height * 0.5f
                val path = Path()
                val bottom = DiveColors.DeepBlack.copy(alpha = 0.84f)
                val even = lerp(DiveColors.DeepBlack, arrowColor, 0.48f)
                val odd = lerp(DiveColors.DeepBlack, arrowColor, 0.32f)
                val outline = DiveColors.TextPrimary.copy(alpha = 0.84f)
                val stroke = Stroke(width = 0.8.dp.toPx())
                val top = Brush.linearGradient(
                    colors = listOf(lerp(arrowColor, DiveColors.DeepBlack, 0.15f), arrowColor),
                    start = Offset(size.width * 0.18f, size.height * 0.92f),
                    end = Offset(size.width * 0.78f, size.height * 0.06f),
                )
                fun move(p: ProjectedArrowPoint) {
                    path.rewind()
                    path.moveTo(cx + p.x.toFloat() * scale, cy + p.y.toFloat() * scale)
                }
                fun line(p: ProjectedArrowPoint) = path.lineTo(cx + p.x.toFloat() * scale, cy + p.y.toFloat() * scale)
                fun face(points: List<ProjectedArrowPoint>) {
                    move(points.first())
                    for (i in 1 until points.size) line(points[i])
                    path.close()
                }
                onDrawBehind {
                    val mesh = liveMesh.value ?: return@onDrawBehind
                    val lower = mesh.lowerFace
                    val upper = mesh.upperFace
                    face(lower)
                    drawPath(path, bottom)
                    // Draw far walls first. Their shade belongs to the physical face through a roll.
                    val walls = lower.indices.sortedBy { i ->
                        val next = (i + 1) % lower.size
                        lower[i].y + lower[next].y + upper[i].y + upper[next].y
                    }
                    for (i in walls) {
                        val next = (i + 1) % lower.size
                        move(lower[i])
                        line(lower[next])
                        line(upper[next])
                        line(upper[i])
                        path.close()
                        drawPath(path, if (i % 2 == 0) even else odd)
                    }
                    face(upper)
                    drawPath(path, top)
                    drawPath(path, outline, style = stroke)
                }
            },
    )
}


/** Same slot the link banner uses, since the two are never both relevant with a healthy link. */
internal val SEAL_TOP = 64.dp

/** Breathing room between the vacuum cluster's bottom edge and the seal chip below it. */
private val SEAL_CLUSTER_GAP = 6.dp

/** Leaves only the final 15% of the former gap above the collapsed camera navigation tray. */
private val CAMERA_READOUT_LIVE_PADDING = 54.dp

/** Clears the shared top edge of Focus, ISO, shutter, Options and all other bottom editors. */
private val CAMERA_READOUT_MENU_PADDING = 235.dp

/** Existing lock tolerance, shared by arrow and numeric-heading colour. */
private const val TARGET_HEADING_SYNC_TOLERANCE_DEGREES = 3.0

/**
 * Lift the complete dive readout for every editor opened from a bottom control. The centre mode
 * button opens the side rail instead, so it deliberately keeps the live-view position.
 */
internal fun cameraReadoutBottomPadding(mode: AppMode, camera: CameraState, measuredMenuHeight: androidx.compose.ui.unit.Dp? = null) = when (mode) {
    AppMode.CameraLive, AppMode.CameraAdjust ->
        if (camera.settingsEditing || camera.showMoreSettings) {
            measuredMenuHeight?.plus(6.dp) ?: CAMERA_READOUT_MENU_PADDING
        } else {
            CAMERA_READOUT_LIVE_PADDING
        }
    // Gallery's preview actions and bottom-centre Back share one dock below the gauge.
    AppMode.Gallery -> 150.dp
    else -> 28.dp
}

@Composable
private fun HeadingReadout(
    state: AppState,
    compassReadings: StateFlow<CompassReading>,
    targetHeading: Double?,
    liveWaterPressureKpa: Double?,
    useMetric: Boolean,
    compact: Boolean,
    modifier: Modifier,
) {
    val reading = compassReadings.collectAsState()
    val headingLabel by remember(reading) { derivedStateOf {
        reading.value.headingDegrees?.let(::formatHeading)
    } }
    // Draw every new pose. Recompose the gauge only when its displayed values change.
    val visibleTarget = targetHeading.takeIf { state.mode == AppMode.CameraLive || state.mode == AppMode.CameraAdjust }
    val mesh = remember(reading, visibleTarget) { derivedStateOf {
        if (visibleTarget == null) null else reading.value.cameraBasis?.let { HeadingMath.navigationArrowMesh(it, visibleTarget) }
    } }
    val hasMesh by remember(mesh) { derivedStateOf { mesh.value != null } }
    val synchronized by remember(mesh) { derivedStateOf {
        mesh.value?.yawErrorDegrees?.let { abs(it) < TARGET_HEADING_SYNC_TOLERANCE_DEGREES } == true
    } }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (hasMesh && visibleTarget != null) {
            TargetHeadingArrow(liveMesh = mesh, targetHeading = visibleTarget, onHeading = synchronized, compact = compact)
            Spacer(Modifier.height(if (compact) 1.dp else 3.dp))
        }
        OverlayPill(compact = compact) {
            DepthGauge(
                modifier = Modifier.offset(y = 2.dp),
                waterPressureKpa = liveWaterPressureKpa,
                maxDepthMeters = state.maxDepthMeters,
                ndlSeconds = liveHudNdlSeconds(state.diveProfile),
                useMetric = useMetric,
                temperatureCelsius = state.safety.waterTemperatureC,
                headingLabel = headingLabel,
                headingTargetSynchronized = synchronized,
            )
        }
    }
}

internal fun cameraDiveReadoutVisible(mode: AppMode, camera: CameraState): Boolean =
    mode != AppMode.Gallery && !camera.panoramaReviewAvailable

/** Optional second line inside the battery/signal pill while Expert RAW Sky Guide is enabled. */
internal fun skyGuideStatusLabel(
    camera: CameraState,
    azimuthDegrees: Float,
    altitudeDegrees: Float,
    hasObserverLocation: Boolean,
): String? {
    if (!skyGuideStatusEnabled(camera)) return null
    return if (hasObserverLocation) formatSkyGuideBearing(azimuthDegrees, altitudeDegrees) else "SKY GUIDE"
}

private fun skyGuideStatusEnabled(camera: CameraState): Boolean {
    if (camera.activeMode != CameraModeId.ExpertRaw) return false
    val setting = CameraCatalog.settingsFor(camera).firstOrNull { it.id == "expert.sky_guide" }
        ?: return false
    return CameraCatalog.currentValue(camera, setting) == "On"
}

private fun formatSkyGuideBearing(azimuth: Float, altitude: Float) =
    "SKY GUIDE  ${azimuth.roundToInt().toString().padStart(3, '0')}°  ${altitude.roundToInt()}° ALT"

/** The selected file resolution, or the photo pixel count when that mode has no size selector. */
internal fun currentCameraResolutionLabel(camera: CameraState, settings: List<CameraSettingSpec> = CameraCatalog.settingsFor(camera)): String? {
    val resolution = settings.firstOrNull { it.id.endsWith(".resolution") }
        ?: settings.firstOrNull { it.id.endsWith(".megapixels") }
        ?: return null
    return detailedResolutionLabel(CameraCatalog.currentValue(camera, resolution))
}

/** One compact HUD line: active dynamic range first, followed by the encoded resolution. */
internal fun currentCameraResolutionStatusLabel(camera: CameraState): String? {
    val settings = CameraCatalog.settingsFor(camera)
    val resolution = currentCameraResolutionLabel(camera, settings) ?: return null
    val dynamicRange = currentCameraHdrLogLabel(camera, settings)
    val fps = if (camera.activeMode in setOf(CameraModeId.Video, CameraModeId.ProVideo, CameraModeId.SlowMotion)) {
        settings.firstOrNull { it.id.endsWith(".frame_rate") }?.let {
            CameraCatalog.captureFrameRateFps(CameraCatalog.currentValue(camera, it))?.let { rate -> "$rate FPS" }
        }
    } else null
    return listOfNotNull(dynamicRange, fps, resolution).joinToString(" ")
}

/** The active video dynamic-range choice, without repeating the camera mode name. */
internal fun currentCameraHdrLogLabel(camera: CameraState, settings: List<CameraSettingSpec> = CameraCatalog.settingsFor(camera)): String? {
    val log = settings.firstOrNull { it.id.endsWith(".log") }
    val hdr = settings.firstOrNull { it.id.endsWith(".hdr") || it.id.endsWith(".hdr_log") }
    val active = mutableListOf<String>()
    if (hdr != null) {
        val value = CameraCatalog.currentValue(camera, hdr)
        if (value == "On" || value == "HDR") active += "HDR"
        if (value == "LOG") active += "LOG"
    }
    if (log != null && CameraCatalog.currentValue(camera, log) == "On") active += "LOG"
    return active.distinct().joinToString(" · ").takeIf { it.isNotEmpty() }
}

/** Expand video-quality shorthand into the exact encoded frame dimensions shown in the HUD. */
internal fun detailedResolutionLabel(value: String): String = when (value) {
    "8K" -> "8K · 7680×4320"
    "UHD 4K" -> "UHD 4K · 3840×2160"
    "FHD" -> "FHD · 1920×1080"
    "FHD 1920×824" -> "FHD · 1920×824"
    "HD 720p" -> "HD · 1280×720"
    "SD 480p" -> "SD · 720×480"
    else -> value
}

/** Clears a two-line link banner so a seal failure and a link warning can coexist. */

@Composable
private fun OverlayPill(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .background(
                color = DiveColors.DeepBlack.copy(alpha = 0.62f),
                shape = RoundedCornerShape(18.dp),
            )
            .padding(horizontal = 12.dp, vertical = if (compact) 4.dp else 8.dp),
    ) {
        content()
    }
}

@Composable
private fun rememberClockText(): String {
    var text by remember { mutableStateOf(formatTimestamp()) }

    LaunchedEffect(Unit) {
        while (true) {
            text = formatTimestamp()
            delay(1000)
        }
    }

    return text
}

private fun formatTimestamp(): String {
    return LocalDateTime.now(ZoneId.systemDefault()).format(
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
    )
}
