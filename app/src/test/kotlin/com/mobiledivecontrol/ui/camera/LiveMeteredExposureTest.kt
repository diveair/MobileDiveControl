package com.mobiledivecontrol.ui.camera

import com.mobiledivecontrol.core.AppState
import com.mobiledivecontrol.core.CameraState
import com.mobiledivecontrol.core.MeteredExposure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class LiveMeteredExposureTest {
    @Test
    fun `a changed metered reading leaves the display state equal`() {
        val before = AppState(
            camera = CameraState(zoomFactor = 2.0, meteredExposure = MeteredExposure(iso = 100, shutterNs = 8_333_333L)),
        )
        val after = before.copy(
            camera = before.camera.copy(meteredExposure = MeteredExposure(iso = 400, shutterNs = 16_666_667L, wbKelvin = 5_200)),
        )
        assertEquals(before.withoutMeteredExposure(), after.withoutMeteredExposure())
        assertEquals(MeteredExposure(), after.withoutMeteredExposure().camera.meteredExposure)
        assertEquals(2.0, after.withoutMeteredExposure().camera.zoomFactor)
    }

    @Test
    fun `a state without a reading is returned as is`() {
        val plain = AppState()
        assertSame(plain, plain.withoutMeteredExposure())
    }

    @Test
    fun `every other field survives`() {
        val state = AppState(
            controlsLocked = true,
            camera = CameraState(recording = true, meteredExposure = MeteredExposure(evTenths = -3)),
        )
        assertEquals(
            state.copy(camera = state.camera.copy(meteredExposure = MeteredExposure())),
            state.withoutMeteredExposure(),
        )
    }
}
