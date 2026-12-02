package com.mobiledivecontrol.depthlab

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.mobiledivecontrol.DiveControlApp
import com.mobiledivecontrol.MainActivity
import com.mobiledivecontrol.core.AppState
import com.mobiledivecontrol.platform.ble.HousingLinkEvent
import com.mobiledivecontrol.viewmodel.DiveViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

class DepthLabApplication : DiveControlApp() {
    private val usbAdb = MutableStateFlow(false)

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter("android.hardware.usb.action.USB_STATE")
        fun update(intent: Intent?) {
            usbAdb.value = intent?.getBooleanExtra("connected", false) == true &&
                intent.getBooleanExtra("configured", false) && intent.getBooleanExtra("adb", false)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = update(intent)
        }
        update(if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(receiver, filter))
        registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {
                if (activity !is MainActivity) return
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                if (content.findViewWithTag<TextView>("depth-lab-marker") != null) return
                val state = ViewModelProvider(activity)[DiveViewModel::class.java].state
                val marker = TextView(activity).apply {
                    tag = "depth-lab-marker"
                    text = " USB DEPTH LAB "
                    textSize = 10f
                    setTextColor(Color.WHITE)
                    setBackgroundColor(Color.rgb(22, 63, 91))
                    visibility = if (state.value.housingStandby) View.GONE else View.VISIBLE
                }
                activity.addContentView(marker, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))
                activity.lifecycleScope.launch {
                    state.map { it.housingStandby }.distinctUntilChanged().collect { sleeping ->
                        marker.visibility = if (sleeping) View.GONE else View.VISIBLE
                    }
                }
            }
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    override fun housingEventsForDisplay(state: StateFlow<AppState>): Flow<HousingLinkEvent> {
        val router = LabDepthRouter()
        val controller = UsbDepthConnection(
            wiredAdb = { usbAdb.value && Settings.Global.getInt(contentResolver, "adb_wifi_enabled", 0) == 0 },
            awaitConnectionAttempt = {
                if (!usbAdb.value) usbAdb.first { it }
                if (state.value.housingStandby) state.first { !it.housingStandby }
            },
            state = { state.value }, router = router,
        )
        return merge(super.housingEventsForDisplay(state).map { LabInput.Physical(it) }, controller.inputs())
            .mapNotNull(router::route)
    }
}
