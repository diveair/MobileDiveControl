package com.mobiledivecontrol.ui.camera

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.RequiresApi

internal enum class CameraThermalLoad { Normal, Reduced, Cooling }

/** Present every 24–30 fps image and alternate 60 fps images on a warm viewfinder. */
internal fun skipWarmPreviewFrame(reduced: Boolean, previousNs: Long, nowNs: Long): Boolean =
    previousNs > 0 && nowNs >= previousNs &&
        (nowNs == previousNs || (reduced && nowNs - previousNs < 30_000_000L))

/**
 * Camera load requested from the platform thermal status.
 *
 * Normal up to and including MODERATE: the phone is warm, but the platform has not
 * started throttling and the stock camera keeps shooting here too. Reduced from SEVERE,
 * the status at which the platform itself throttles, or when the 10 s forecast says
 * SEVERE is imminent: the viewfinder is presented at half rate, capture is untouched.
 * Cooling only from CRITICAL: the platform reports its own mitigation is exhausted and
 * the skin or battery needs protection, so recording stops and the camera is released.
 * A forecast alone never stops the camera.
 *
 * Load falls back to the requested level only after that lower demand has held for 30 s.
 */
internal class CameraThermalPolicy {
    var load = CameraThermalLoad.Normal
        private set
    private var recoveredSince: Long? = null

    fun update(status: Int, forecast: Float, now: Long): CameraThermalLoad {
        // An unsupported forecast is NaN, so every comparison against it is false.
        val requested = when {
            status >= PowerManager.THERMAL_STATUS_CRITICAL -> CameraThermalLoad.Cooling
            status >= PowerManager.THERMAL_STATUS_SEVERE || forecast >= 1f -> CameraThermalLoad.Reduced
            else -> CameraThermalLoad.Normal
        }
        if (requested >= load) {
            load = requested
            recoveredSince = null
        } else {
            val since = recoveredSince ?: now.also { recoveredSince = it }
            if (now - since >= 30_000L) {
                load = requested
                recoveredSince = null
            }
        }
        return load
    }
}

/** One monitor per attached camera. All callbacks and the recovery clock run on the main looper. */
internal class CameraThermalGuard(private val context: Context, private val main: Handler, private val changed: () -> Unit) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val policy = CameraThermalPolicy()
    private var forecast = Float.NaN
    private var lastForecastAt: Long? = null
    private var closed = false
    private var status = if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else legacyBatteryStatus()
    @Volatile var load = policy.update(status, forecast, SystemClock.elapsedRealtime())
        private set
    private val unregister = if (Build.VERSION.SDK_INT >= 29) listen() else null
    private val sample = object : Runnable {
        override fun run() {
            if (closed) return
            val now = SystemClock.elapsedRealtime()
            if (Build.VERSION.SDK_INT >= 30 && lastForecastAt?.let { now - it < 10_000L } != true) {
                lastForecastAt = now
                forecast = power.getThermalHeadroom(10)
            }
            if (Build.VERSION.SDK_INT < 29) status = legacyBatteryStatus()
            publish()
            main.postDelayed(this, 10_000L)
        }
    }
    init { main.post(sample) }

    fun setForeground(foreground: Boolean) {
        main.removeCallbacks(sample)
        if (foreground && !closed) main.post(sample)
    }

    @RequiresApi(29)
    private fun listen(): () -> Unit {
        val listener = PowerManager.OnThermalStatusChangedListener {
            if (!closed) {
                status = it
                publish()
            }
        }
        power.addThermalStatusListener(context.mainExecutor, listener)
        return { power.removeThermalStatusListener(listener) }
    }

    /** Pre-29 phones report no thermal status: map the battery temperature to the same levels. */
    private fun legacyBatteryStatus(): Int {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenthsC = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        return when {
            tenthsC >= 450 -> PowerManager.THERMAL_STATUS_CRITICAL
            tenthsC >= 420 -> PowerManager.THERMAL_STATUS_SEVERE
            tenthsC >= 405 -> PowerManager.THERMAL_STATUS_MODERATE
            tenthsC >= 390 -> PowerManager.THERMAL_STATUS_LIGHT
            else -> PowerManager.THERMAL_STATUS_NONE
        }
    }

    private fun publish() {
        val next = policy.update(status, forecast, SystemClock.elapsedRealtime())
        if (next != load) {
            load = next
            changed()
        }
    }

    fun close() {
        closed = true
        main.removeCallbacks(sample)
        unregister?.invoke()
    }
}
