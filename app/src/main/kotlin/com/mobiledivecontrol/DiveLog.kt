package com.mobiledivecontrol

import android.util.Log

/**
 * The app's routine log lines (debug, info, verbose), behind the Diagnostics "Logging" switch.
 * Warnings and errors do not pass through here: they are always written.
 */
object DiveLog {
    /** Follows the Diagnostics switch; on until the saved setting has been read. */
    @Volatile
    @JvmField
    var enabled = true

    fun d(tag: String, message: String): Int = if (enabled) Log.d(tag, message) else 0
    fun d(tag: String, message: String, error: Throwable?): Int = if (enabled) Log.d(tag, message, error) else 0
    fun i(tag: String, message: String): Int = if (enabled) Log.i(tag, message) else 0
    fun i(tag: String, message: String, error: Throwable?): Int = if (enabled) Log.i(tag, message, error) else 0
    fun v(tag: String, message: String): Int = if (enabled) Log.v(tag, message) else 0
    fun v(tag: String, message: String, error: Throwable?): Int = if (enabled) Log.v(tag, message, error) else 0
}
