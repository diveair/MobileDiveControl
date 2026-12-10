package com.mobiledivecontrol.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A development build draws the camera's warning over the centre banner, where MENU/OK dismisses
 * it. A release build never reports one on screen, so there OK keeps its meaning.
 */
class DeveloperWarningDismissTest {
    private val router = InputRouter()
    private val reducer = ControlReducer()
    private val note = "Stop recording before changing frame rate."
    private val warned = AppState(camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo), lastWarning = note)

    private val start = java.time.Instant.parse("2026-12-06T12:00:00Z")

    private fun press(core: ControlCore, button: Int, afterMs: Long = 0) = core.handleNotificationPayload(
        HousingCharacteristic.ButtonEvents.shortHex, byteArrayOf(button.toByte()),
        receivedAt = start.plusMillis(afterMs), source = SensorPacketSource.Simulation)

    @Test
    fun `OK dismisses a warning that is on screen and does nothing else`() {
        val decision = router.route(warned, HousingButtonEvent.Ok, onScreenButton = true, developerWarningVisible = true)
        assertTrue(decision.clearWarning)
        assertTrue(decision.commands.isEmpty())
        assertNull(decision.note)
        assertNull(decision.modeOverride)
        val after = reducer.applyRouteDecision(warned, decision)
        assertEquals(warned.copy(lastWarning = null), after.state)
        assertTrue(after.effects.isEmpty())
        assertTrue(after.notes.isEmpty())
    }

    @Test
    fun `OK keeps its meaning while no warning is on screen`() {
        val plain = router.route(warned, HousingButtonEvent.Ok, onScreenButton = true)
        assertFalse(plain.clearWarning)
        assertEquals(plain, router.route(warned, HousingButtonEvent.Ok, onScreenButton = true, developerWarningVisible = false))
        // A decision that does not dismiss leaves the warning to the commands it carries.
        assertEquals(note, reducer.applyRouteDecision(warned, RouteDecision()).state.lastWarning)
    }

    @Test
    fun `every other button passes under the warning`() {
        val others = listOf(HousingButtonEvent.Up, HousingButtonEvent.Down, HousingButtonEvent.Left, HousingButtonEvent.Right,
            HousingButtonEvent.Shutter, HousingButtonEvent.ZoomIn, HousingButtonEvent.ZoomOut, HousingButtonEvent.BackOrSafety)
        for (event in others) {
            assertEquals(router.route(warned, event, onScreenButton = true),
                router.route(warned, event, onScreenButton = true, developerWarningVisible = true), "$event")
        }
    }

    @Test
    fun `standby, locked controls and disabled housing input still come first`() {
        fun route(state: AppState, onScreen: Boolean) =
            router.route(state, HousingButtonEvent.Ok, onScreenButton = onScreen, developerWarningVisible = true)
        assertFalse(route(warned.copy(housingStandby = true), true).clearWarning)
        assertFalse(route(warned.copy(controlsLocked = true), true).clearWarning)
        assertEquals("Housing input is disabled.", route(warned, false).note)
        assertFalse(route(warned, false).clearWarning)
    }

    @Test
    fun `the core dismisses on the first OK, ignores that press while it is held, and acts on the next`() {
        var shown = true
        val core = ControlCore(initialState = warned, developerWarningVisible = { shown })
        val dismissed = press(core, 0x50)
        assertNull(dismissed.state.lastWarning)
        assertEquals(warned.camera, dismissed.state.camera)
        assertTrue(dismissed.effects.isEmpty())

        // The banner is gone, and the button is still down: its repeats must not reach what was under it.
        shown = false
        assertEquals(warned.camera, press(core, 0x50, afterMs = 60).state.camera)
        assertEquals(warned.camera, press(core, 0x50, afterMs = 120).state.camera)

        val control = ControlCore(initialState = warned.copy(lastWarning = null))
        val next = press(core, 0x50, afterMs = 2_000)
        assertEquals(press(control, 0x50, afterMs = 2_000).state.camera, next.state.camera)
        assertTrue(next.state.camera != warned.camera, "the next press acts")
    }

    @Test
    fun `without the development hook the core routes OK as before`() {
        val plain = ControlCore(initialState = warned)
        val hooked = ControlCore(initialState = warned, developerWarningVisible = { false })
        val a = press(plain, 0x50)
        val b = press(hooked, 0x50)
        assertEquals(a.state.camera, b.state.camera)
        assertEquals(a.state.lastWarning, b.state.lastWarning)
        assertEquals(a.effects, b.effects)
    }
}
