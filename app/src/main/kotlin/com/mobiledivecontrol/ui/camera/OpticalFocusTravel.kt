package com.mobiledivecontrol.ui.camera

import kotlin.math.sqrt

/** Converts between the housing dial and physical lens commands, including a measured infinity. */
internal class OpticalFocusTravel(val near: Float, val far: Float = 0f) {
    init {
        require(near.isFinite() && near > 0f && far.isFinite() && far >= 0f && far * 2 < near)
    }

    fun diopters(dial: Double): Float {
        val distance = (1.0 - dial.coerceIn(0.0, 1.0)) * near
        // Join the existing travel with the same slope. Both macro and the midrange
        // keep their original positions. Finer steps approach measured infinity.
        return if (distance >= 2.0 * far) distance.toFloat()
        else (far + distance * distance / (4.0 * far)).toFloat()
    }

    fun dial(diopters: Double): Double {
        val distance = if (diopters >= 2.0 * far || far == 0f) diopters
        else sqrt(4.0 * far * (diopters - far).coerceAtLeast(0.0))
        return (1.0 - distance / near).coerceIn(0.0, 1.0)
    }
}
