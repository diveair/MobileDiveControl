package com.mobiledivecontrol

import android.app.Application
import android.util.Log
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.mobiledivecontrol.platform.ble.PressurePacketRecorder
import com.mobiledivecontrol.platform.ble.AndroidBleTransport
import com.mobiledivecontrol.platform.ble.HousingLink
import com.mobiledivecontrol.platform.ble.HousingStore
import com.mobiledivecontrol.platform.ble.HousingLinkEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import com.mobiledivecontrol.core.AppState
import kotlinx.coroutines.flow.onSubscription

/**
 * Process-scoped owner of the housing link.
 *
 * The link outlives every activity and view model on purpose. A configuration change, a screen
 * rotation or a view model recreation must not drop the GATT connection while the phone is sealed
 * inside the housing, because nothing can reconnect it by hand at depth.
 *
 * The transport is built through a factory lambda rather than constructed here so the link can be
 * driven by a fake transport in a JVM test without an Android radio.
 */
open class DiveControlApp : Application() {
    val phoneResolutions by lazy {
        com.mobiledivecontrol.core.PhoneCameraResolutions.forDevice(android.os.Build.MANUFACTURER, android.os.Build.MODEL)
    }

    @Volatile private var pressureRecorder: PressurePacketRecorder? = null

    /** Diagnostics owns capture; opening it starts a new marked segment, leaving it stops. */
    fun setPressureCapture(active: Boolean, surfaceBaselineKpa: Double? = null) {
        if (active && pressureRecorder == null) {
            pressureRecorder = PressurePacketRecorder(
                File(getExternalFilesDir(null) ?: filesDir, "pressure-logs"),
                CoroutineScope(SupervisorJob() + Dispatchers.IO),
                onFailure = { Log.w("DiveControl", "Pressure packet logging stopped", it) },
            )
        }
        pressureRecorder?.setEnabled(active, surfaceBaselineKpa)
    }

    val housingStore: HousingStore by lazy { HousingStore(this) }

    /** Subscribe first, then replay the current link so a packet cannot slip between the two. */
    open fun housingEventsForDisplay(state: StateFlow<AppState>): Flow<HousingLinkEvent> =
        housingLink.events.onSubscription { housingLink.snapshot().forEach { emit(it) } }

    val housingLink: HousingLink by lazy {
        HousingLink(
            context = this,
            store = housingStore,
            onDiagnosticEvent = { pressureRecorder?.record(it) },
            transportFactory = { preferredAddress -> AndroidBleTransport(this, preferredAddress) },
        )
    }
}
