package com.mobiledivecontrol.ui.dive

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mobiledivecontrol.core.*
import com.mobiledivecontrol.ui.SEAL_TOP
import kotlin.math.roundToInt

internal val LocalAlertRecording = staticCompositionLocalOf { false }

internal fun compactStopVisible(state: AppState): Boolean {
    val profile = airWarningStopProfile(state)
    return state.stopBannerVisible && (profile.continuationPending || airAlertVisible(state) ||
        (profile.stopPresentation == DiveStopPresentation.Minimized && !profile.decompressionHold))
}

/**
 * One measured stack owns both alerts; neither can draw over the other's text or controls. The
 * compact stop strip keeps its slot under the top readouts. The alert keeps the screen's centre,
 * as every banner does, whether or not the strip is showing.
 */
@Composable
fun DiveAlertLayer(state: AppState, useMetric: Boolean, onCommand: (DiveSettingsCommand) -> Unit,
    modifier: Modifier = Modifier, compactTop: Dp = SEAL_TOP) {
    val recording = state.camera.recording && !state.camera.recordingPaused
    val airVisible = airAlertVisible(state)
    val air = state.airAlerts.simulation?.air ?: state.airAlerts
    val profile = airWarningStopProfile(state)
    val compact = compactStopVisible(state)
    if (!state.stopBannerVisible && !airVisible) return
    CompositionLocalProvider(LocalAlertRecording provides recording) {
        Box(modifier.fillMaxSize()) {
            if (airVisible && !recording && (air.entry != null || air.buddyConfirmation)) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)))
            }
            if (compact || airVisible) {
                val stripTop = if (compact) compactTop else 0.dp
                Layout(modifier = Modifier.fillMaxSize(), content = {
                    if (compact) DiveStopBanner(profile, useMetric, housingConnected = state.housing.connected, onCommand = onCommand,
                        forceCompact = airVisible, recording = recording, continuationOwnsOk = state.continuationOwnsOk(),
                        modifier = Modifier.layoutId(STOP_STRIP).padding(horizontal = 8.dp))
                    if (airVisible) Box(Modifier.fitAlert(Orientation.Vertical)) {
                        AirAlertOverlay(state, onCommand, drawScrim = false, modifier =
                            if (airIsSimpleReminder(air)) Modifier else Modifier.padding(horizontal = 8.dp))
                    }
                }) { measurables, constraints ->
                    val gap = 8.dp.roundToPx()
                    val top = stripTop.roundToPx()
                    val bounded = constraints.hasBoundedHeight
                    var strip: Placeable? = null
                    var alert: Placeable? = null
                    // The strip is composed first, so the alert is measured against the room it leaves.
                    var clear = gap
                    for (measurable in measurables) {
                        if (measurable.layoutId == STOP_STRIP) {
                            val placed = measurable.measure(Constraints(maxWidth = constraints.maxWidth,
                                maxHeight = if (bounded) (constraints.maxHeight - top).coerceAtLeast(0) else Constraints.Infinity))
                            if (placed.height > 0) clear = top + placed.height + gap
                            strip = placed
                        } else {
                            alert = measurable.measure(Constraints(maxWidth = constraints.maxWidth,
                                maxHeight = if (bounded) (constraints.maxHeight - clear - gap).coerceAtLeast(0) else Constraints.Infinity))
                        }
                    }
                    val width = if (constraints.hasBoundedWidth) constraints.maxWidth else maxOf(strip?.width ?: 0, alert?.width ?: 0)
                    val height = if (bounded) constraints.maxHeight else clear + (alert?.height ?: 0) + gap
                    layout(width, height) {
                        strip?.let { it.place(((width - it.width) / 2f).roundToInt(), top) }
                        alert?.let { it.place(((width - it.width) / 2f).roundToInt(), alertTop(height, it.height, clear)) }
                    }
                }
            } else {
                DiveStopBanner(profile, useMetric, housingConnected = state.housing.connected, onCommand = onCommand, recording = recording,
                    modifier = Modifier.align(Alignment.Center))
            }
        }
    }
}

private const val STOP_STRIP = "stop-strip"

/**
 * The top edge of an alert [height] px tall on a screen [screenHeight] px tall: on the centre line,
 * unless that would start above [clear], the first row free of the stop strip.
 */
internal fun alertTop(screenHeight: Int, height: Int, clear: Int): Int =
    maxOf(((screenHeight - height) / 2f).roundToInt(), clear)

/** Fit the whole alert in its available slot, including its labels and controls. */
internal fun Modifier.fitAlert(orientation: Orientation): Modifier = layout { measurable, constraints ->
    val horizontal = orientation == Orientation.Horizontal
    val natural = if (horizontal) constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity)
        else constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
    val card = measurable.measure(natural)
    val available = if (horizontal) constraints.maxWidth else constraints.maxHeight
    val size = if (horizontal) card.width else card.height
    val scale = if (size > available) available.toFloat() / size else 1f
    layout((card.width * scale).roundToInt(), (card.height * scale).roundToInt()) {
        card.placeWithLayer(0, 0) {
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = scale
            scaleY = scale
        }
    }
}
