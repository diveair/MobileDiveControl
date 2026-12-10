package com.mobiledivecontrol.ui.camera

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SurfaceViewPreviewPolicyTest {
    private fun usesSurfaceView(sdkInt: Int, dedicated: Boolean, vendorPortrait: Boolean = false, detached: Boolean = false) =
        cameraXPreviewUsesSurfaceView(
            vendorPortrait = vendorPortrait,
            detachedRecorderArmed = detached,
            dedicatedVideoPreview = dedicated,
            sdkInt = sdkInt,
        )

    @Test fun `from API 34 every CameraX graph uses SurfaceView except Samsung bokeh and the detached recorder host`() {
        for (sdkInt in intArrayOf(34, 36)) for (dedicated in booleanArrayOf(false, true)) {
            val case = "sdkInt=$sdkInt dedicated=$dedicated"
            assertTrue(usesSurfaceView(sdkInt, dedicated), case)
            assertFalse(usesSurfaceView(sdkInt, dedicated, vendorPortrait = true), case)
            assertFalse(usesSurfaceView(sdkInt, dedicated, detached = true), case)
            assertFalse(usesSurfaceView(sdkInt, dedicated, vendorPortrait = true, detached = true), case)
        }
    }

    @Test fun `below API 34 the dedicated UHD 60 fps video graph keeps its SurfaceView`() {
        for (sdkInt in intArrayOf(26, 31, 33)) assertTrue(usesSurfaceView(sdkInt, dedicated = true), "sdkInt=$sdkInt")
    }

    @Test fun `below API 34 every other CameraX graph keeps the TextureView`() {
        for (sdkInt in intArrayOf(26, 31, 33)) assertFalse(usesSurfaceView(sdkInt, dedicated = false), "sdkInt=$sdkInt")
    }

    @Test fun `Samsung bokeh and detached recorder graphs keep the TextureView at every API level`() {
        for (sdkInt in intArrayOf(26, 31, 33, 34, 36)) for (dedicated in booleanArrayOf(false, true)) {
            val case = "sdkInt=$sdkInt dedicated=$dedicated"
            assertFalse(usesSurfaceView(sdkInt, dedicated, vendorPortrait = true), case)
            assertFalse(usesSurfaceView(sdkInt, dedicated, detached = true), case)
            assertFalse(usesSurfaceView(sdkInt, dedicated, vendorPortrait = true, detached = true), case)
        }
    }

    @Test fun `first completed frame presents exactly once`() {
        val gate = FirstPresentedFrameGate()
        assertTrue(gate.onCompleted())
        assertFalse(gate.onCompleted())
        gate.onBufferLost()
        assertFalse(gate.onCompleted())
    }

    @Test fun `a lost buffer defers presentation to the next completed frame`() {
        val gate = FirstPresentedFrameGate()
        gate.onBufferLost()
        assertFalse(gate.onCompleted())
        assertTrue(gate.onCompleted())
        assertFalse(gate.onCompleted())
    }

    @Test fun `repeated losses collapse into one deferred frame`() {
        val gate = FirstPresentedFrameGate()
        gate.onBufferLost()
        gate.onBufferLost()
        assertFalse(gate.onCompleted())
        assertTrue(gate.onCompleted())
    }

    @Test fun `rearm after a fire allows exactly one more fire`() {
        val gate = FirstPresentedFrameGate()
        assertTrue(gate.onCompleted())
        assertFalse(gate.onCompleted())
        gate.rearm()
        assertTrue(gate.onCompleted())
        assertFalse(gate.onCompleted())
    }

    @Test fun `rearm clears a pending loss`() {
        val gate = FirstPresentedFrameGate()
        gate.onBufferLost()
        gate.rearm()
        assertTrue(gate.onCompleted())
    }

    @Test fun `a loss recorded after rearm still blocks that frame`() {
        val gate = FirstPresentedFrameGate()
        assertTrue(gate.onCompleted())
        gate.rearm()
        gate.onBufferLost()
        assertFalse(gate.onCompleted())
        assertTrue(gate.onCompleted())
    }

    @Test fun `concurrent completions fire exactly once per arm`() {
        // The camera-pipe executor and the main-thread focus requests both complete frames.
        val gate = FirstPresentedFrameGate()
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(50) { arm ->
                if (arm > 0) gate.rearm()
                val start = CountDownLatch(1)
                val workers = List(2) {
                    pool.submit(Callable {
                        start.await()
                        (1..10_000).count { gate.onCompleted() }
                    })
                }
                start.countDown()
                assertEquals(1, workers.map { it.get(10, TimeUnit.SECONDS) }.sum(), "arm $arm")
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
