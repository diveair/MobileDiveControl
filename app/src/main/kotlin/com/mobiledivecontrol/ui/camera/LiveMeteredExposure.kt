package com.mobiledivecontrol.ui.camera

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.staticCompositionLocalOf
import com.mobiledivecontrol.core.AppState
import com.mobiledivecontrol.core.CameraState
import com.mobiledivecontrol.core.MeteredExposure

/**
 * The live metered readout the Auto chips print ("A 400", "A 1/120", "AC 5200", the EV meter).
 *
 * The camera pipeline reports it up to twice a second and it lives inside [AppState], so every
 * reading used to invalidate the parameter of every composable between the activity and the chip
 * and recompose the whole camera HUD. The screen root now hands the HUD a state with the field
 * cleared ([withoutMeteredExposure]) and publishes the live value through this local instead; a
 * composable that prints it reads [liveMeteredExposure] and is the only thing that recomposes.
 *
 * The holder, not the value, is the provided object, so the provider itself never changes and a
 * static local is the right kind. Without a provider (instrumentation composing the shell on its
 * own) the chips fall back to the reading carried by the state they were given.
 */
internal val LocalMeteredExposure = staticCompositionLocalOf<State<MeteredExposure>?> { null }

private val NO_METERED_EXPOSURE = MeteredExposure()

/** The state the HUD tree renders: identical to the receiver except for the metered readout. */
internal fun AppState.withoutMeteredExposure(): AppState =
    if (camera.meteredExposure == NO_METERED_EXPOSURE) this
    else copy(camera = camera.copy(meteredExposure = NO_METERED_EXPOSURE))

@Composable
internal fun liveMeteredExposure(cameraState: CameraState): MeteredExposure =
    LocalMeteredExposure.current?.value ?: cameraState.meteredExposure
