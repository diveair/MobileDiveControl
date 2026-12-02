package com.mobiledivecontrol.ui.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay

internal const val IDLE_TOUCH_HELD = -1L

/** Relative dimming follows the user's current display level, including adaptive brightness. */
@Composable
internal fun IdleScreenDim(owner: LifecycleOwner, input: LongState, lastHousingPress: Long?) {
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(owner, lifecycleOwner = owner) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    val lastInput = input.longValue
    if (!resumed || lastInput == IDLE_TOUCH_HELD) return
    var dimmed by remember(lastInput, lastHousingPress) { mutableStateOf(false) }
    LaunchedEffect(lastInput, lastHousingPress) {
        delay(60_000L)
        dimmed = true
    }
    if (dimmed) Spacer(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.12f)))
}
