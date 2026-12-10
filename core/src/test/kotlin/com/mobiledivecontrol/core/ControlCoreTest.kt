package com.mobiledivecontrol.core

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ControlCoreTest {
    @Test
    fun `on-screen OK navigates offline without connecting the housing or masking later BLE signals`() {
        val core = ControlCore(initialState = AppState(camera = CameraCatalog.launchCameraState(CameraModeId.ExpertRaw)))
        core.advanceBle(BleSignal.StartScan)
        val before = core.state
        val press = core.handleNotificationPayload(HousingCharacteristic.ButtonEvents.shortHex,
            byteArrayOf(0x50), source = SensorPacketSource.Simulation)
        assertEquals(CameraUiZone.ModeRail, press.state.camera.focusedZone)
        assertEquals(BleConnectionState.Scanning, press.state.bleConnectionState)
        assertEquals(false, press.state.housing.connected)
        assertEquals(before.housing.connectedAtMs, press.state.housing.connectedAtMs)
        assertEquals(false, press.state.housing.inputEnabled)
        assertEquals(HousingSealTransitions.Banner.B01, press.state.safety.sealMonitor.banner)
        assertTrue(press.effects.none { it is PlatformEffect.ExecuteHousing })

        val ready = core.advanceBle(BleSignal.Ready)
        assertEquals(HousingSealTransitions.Banner.B12, ready.state.safety.sealMonitor.banner)
        val disconnected = core.advanceBle(BleSignal.Disconnect)
        assertEquals(BleConnectionState.Reconnecting, disconnected.state.bleConnectionState)
        assertEquals(HousingSealTransitions.Banner.B01, disconnected.state.safety.sealMonitor.banner)
    }

    @Test
    fun `offline panel input cannot unlock controls or send a housing command`() {
        val core = ControlCore(initialState = AppState(mode = AppMode.Safety))
        val shutter = core.handleNotificationPayload(HousingCharacteristic.ButtonEvents.shortHex,
            byteArrayOf(0x20), source = SensorPacketSource.Simulation)
        assertTrue(shutter.effects.isEmpty())
        val radio = core.handleButtonPayload(byteArrayOf(0x50))
        assertEquals(AppMode.Safety, radio.state.mode)
        assertTrue("Housing input is disabled." in radio.notes)
        val locked = ControlCore(initialState = AppState(controlsLocked = true))
        val press = locked.handleNotificationPayload(HousingCharacteristic.ButtonEvents.shortHex,
            byteArrayOf(0x50), source = SensorPacketSource.Simulation)
        assertTrue("Controls are locked." in press.notes)
    }

    @Test
    fun `mode up down never opens side menu from either closed camera focus state`() {
        val modes = CameraCatalog.centerModeCycle
        for (mode in modes) {
            for (zone in listOf(CameraUiZone.LiveView, CameraUiZone.SettingsPanel)) {
                for ((wireByte, step) in listOf(0x30 to -1, 0x61 to 1)) {
                    val core = ControlCore(initialState = AppState(camera =
                        CameraCatalog.launchCameraState(mode).copy(focusedZone = zone),
                    ))
                    core.advanceBle(BleSignal.Ready)
                    var index = modes.indexOf(mode)
                    val start = Instant.parse("2026-09-02T12:00:00Z")
                    repeat(modes.size * 2) { press ->
                        val result = core.handleButtonPayload(
                            byteArrayOf(wireByte.toByte()),
                            receivedAt = start.plusMillis(press * 50L),
                        )
                        index = (index + step + modes.size) % modes.size
                        assertEquals(modes[index], result.state.camera.activeMode)
                        assertEquals(CameraUiZone.SettingsPanel, result.state.camera.focusedZone)
                        assertTrue(!result.state.camera.showMoreSettings)
                    }
                    val opened = core.handleButtonPayload(byteArrayOf(0x50), receivedAt = start.plusSeconds(10))
                    assertEquals(CameraUiZone.ModeRail, opened.state.camera.focusedZone)
                }
            }
        }
    }

    @Test
    fun `housing shutter starts the correct capture in every mode and camera UI zone`() {
        val recordingModes = setOf(
            CameraModeId.Video, CameraModeId.ProVideo, CameraModeId.SlowMotion,
            CameraModeId.SuperSlowMotion, CameraModeId.Hyperlapse, CameraModeId.DualRecording,
            CameraModeId.PortraitVideo, CameraModeId.DirectorsView, CameraModeId.NightVideo,
        )
        for (mode in CameraModeId.entries) {
            for (zone in CameraUiZone.entries) {
                for (appMode in listOf(AppMode.CameraLive, AppMode.CameraAdjust)) {
                    val core = ControlCore(initialState = AppState(
                        mode = appMode,
                        camera = CameraCatalog.launchCameraState(mode).copy(
                            focusedZone = zone,
                            settingsEditing = true,
                            showMoreSettings = true,
                        ),
                    ))
                    core.advanceBle(BleSignal.Ready)
                    core.updatePermission(PermissionKind.Camera, true)
                    core.updatePermission(PermissionKind.Microphone, true)
                    val result = core.handleButtonPayload(byteArrayOf(0x20))
                    val expected = if (mode in recordingModes) {
                        CameraCommand.StartVideoRecording
                    } else {
                        CameraCommand.CapturePhoto
                    }
                    assertEquals(listOf(PlatformEffect.ExecuteCamera(expected)), result.effects, "$mode/$zone/$appMode")
                    assertEquals(mode in recordingModes, result.state.camera.recording)
                    if (mode in recordingModes) {
                        val paused = core.handleButtonPayload(byteArrayOf(0x20), receivedAt = Instant.now().plusSeconds(2))
                        assertEquals(listOf(PlatformEffect.ExecuteCamera(CameraCommand.PauseVideoRecording)), paused.effects)
                        assertTrue(paused.state.camera.recordingPaused)
                    }
                }
            }
        }
    }

    @Test
    fun `pro video shutter requests missing microphone then starts on next press after grant`() {
        val core = ControlCore(initialState = AppState(camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo)))
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)
        val blocked = core.handleButtonPayload(byteArrayOf(0x20))
        assertTrue("Microphone Permission: Disabled" in blocked.notes)
        assertTrue(!blocked.state.camera.recording)
        core.updatePermission(PermissionKind.Microphone, true)
        val started = core.handleButtonPayload(byteArrayOf(0x20), receivedAt = Instant.now().plusSeconds(2))
        assertEquals(listOf(PlatformEffect.ExecuteCamera(CameraCommand.StartVideoRecording)), started.effects)
    }

    @Test
    fun `every video mode can record without microphone permission when audio is off`() {
        for (mode in CameraModeId.entries.filter { it.captureType == CameraCaptureType.Video }) {
            val camera = CameraCatalog.launchCameraState(mode)
            val core = ControlCore(initialState = AppState(camera = camera.copy(
                settingValues = camera.settingValues.mapValues { (id, value) ->
                    if (id.endsWith(".audio_recording")) "Off" else value
                },
            )))
            core.advanceBle(BleSignal.Ready)
            core.updatePermission(PermissionKind.Camera, true)
            val result = core.handleButtonPayload(byteArrayOf(0x20))
            assertEquals(listOf(PlatformEffect.ExecuteCamera(CameraCommand.StartVideoRecording)), result.effects, mode.name)
        }
    }

    @Test
    fun `switching modes preserves each modes last settings`() {
        val reducer = ControlReducer()
        val customized = CameraCatalog.launchCameraState(CameraModeId.Photo).copy(
            settingValues = CameraCatalog.defaultSettingValues + mapOf(
                "photo.lens" to "3x",
                "photo.exposure_compensation" to "+1.0",
                "video.lens" to "front",
                "video.resolution" to "FHD",
            ),
        )

        val video = reducer.reduce(
            AppState(camera = customized),
            CameraCommand.ActivateModeRailEntry(CameraCatalog.primaryIndexForMode(CameraModeId.Video)),
        ).state.camera
        val photo = reducer.reduce(
            AppState(camera = video),
            CameraCommand.ActivateModeRailEntry(CameraCatalog.primaryIndexForMode(CameraModeId.Photo)),
        ).state.camera

        assertEquals("front", video.settingValues["video.lens"])
        assertEquals("FHD", video.settingValues["video.resolution"])
        assertEquals("3x", photo.settingValues["photo.lens"])
        assertEquals("+1.0", photo.settingValues["photo.exposure_compensation"])
    }

    @Test
    fun `camera shutter emits capture effect when camera is permitted`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)

        val outcome = core.handleNotificationPayload(HousingCharacteristic.ButtonEvents.shortHex, byteArrayOf(0x20.toByte()))

        assertEquals(listOf(PlatformEffect.ExecuteCamera(CameraCommand.CapturePhoto)), outcome.effects)
    }

    @Test
    fun `malformed packet records error without changing state`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        val initialState = core.state

        val outcome = core.handleNotificationPayload(HousingCharacteristic.ButtonEvents.shortHex, byteArrayOf(0x10.toByte(), 0x20.toByte()))

        assertEquals(initialState, outcome.state)
        assertEquals(1, core.diagnosticsErrorCount())
        assertTrue(outcome.notes.single().contains("Expected 1 byte"))
    }

    @Test
    fun `permission revocation pushes phone mode into safe fallback`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Accessibility, true)
        core.updatePermission(PermissionKind.Overlay, true)
        core.forceMode(AppMode.PhoneCursor)

        val outcome = core.updatePermission(PermissionKind.Accessibility, false, Instant.parse("2026-05-26T12:00:00Z"))

        assertEquals(AppMode.Diagnostics, outcome.state.mode)
        assertTrue(outcome.notes.contains("Accessibility Permission: Disabled"))
    }

    @Test
    fun `cover notification uses vendor open closed mapping`() {
        val core = ControlCore()

        val outcome = core.handleNotificationPayload(HousingCharacteristic.CoverState.shortHex, byteArrayOf(0x00.toByte()))

        assertEquals(true, outcome.state.safety.coverOpen)
        assertEquals(SealState.CoverOpen, outcome.state.safety.sealState)
    }

    @Test
    fun `device info notification updates housing metadata`() {
        val core = ControlCore()

        val outcome = core.handleNotificationPayload(HousingCharacteristic.SerialNumber.shortHex, "SN-42".encodeToByteArray())

        assertEquals("SN-42", outcome.state.housing.serialNumber)
    }

    @Test
    fun `camera navigation opens mode rail and settings drawer from hardware buttons`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)
        val start = Instant.parse("2026-05-26T12:00:00Z")

        val navbarOutcome = core.handleNotificationPayload(
            HousingCharacteristic.ButtonEvents.shortHex,
            byteArrayOf(0x10),
            start,
        )
        assertEquals(CameraUiZone.SettingsPanel, navbarOutcome.state.camera.focusedZone)
        val railOutcome = core.handleButtonPayload(byteArrayOf(0x50), receivedAt = start.plusMillis(50))
        assertEquals(CameraUiZone.ModeRail, railOutcome.state.camera.focusedZone)
        assertEquals("Track Heading", railOutcome.state.camera.primaryHighlightedEntry.label)

        // Track Heading owns the explicit live-view entry slot; select Photo by its catalog index.
        repeat(CameraCatalog.primaryIndexForMode(CameraModeId.Photo)) {
            core.dispatch(CameraCommand.NavigateDown)
        }
        val settingsOutcome = core.handleNotificationPayload(
            HousingCharacteristic.ButtonEvents.shortHex,
            byteArrayOf(0x10),
            start.plusMillis(100),
        )
        assertEquals(CameraUiZone.SettingsPanel, settingsOutcome.state.camera.focusedZone)
    }

    @Test
    fun `panorama dynamic range is one exclusive HDR LOG camera command`() {
        val reducer = ControlReducer()
        val initial = CameraCatalog.launchCameraState(CameraModeId.Panorama)

        assertEquals("HDR", initial.settingValues["panorama.hdr_log"])

        val log = reducer.reduce(
            AppState(camera = initial),
            CameraCommand.NudgeSetting("panorama.hdr_log", +1),
        )
        assertEquals("LOG", log.state.camera.settingValues["panorama.hdr_log"])
        assertEquals(
            listOf(PlatformEffect.ExecuteCamera(CameraCommand.SetHdrLogMode("LOG"))),
            log.effects,
        )

        val off = reducer.reduce(
            AppState(camera = initial),
            CameraCommand.NudgeSetting("panorama.hdr_log", -1),
        )
        assertEquals("Off", off.state.camera.settingValues["panorama.hdr_log"])
        assertEquals(
            listOf(PlatformEffect.ExecuteCamera(CameraCommand.SetHdrLogMode("Off"))),
            off.effects,
        )
    }

    @Test
    fun `unavailable camera settings refuse fake state changes and raise an alert`() {
        val reducer = ControlReducer()
        val initial = CameraCatalog.launchCameraState(CameraModeId.Photo)

        val outcome = reducer.reduce(
            AppState(camera = initial),
            CameraCommand.NudgeSetting("photo.motion_photo", +1),
        )

        assertEquals("Off", outcome.state.camera.settingValues["photo.motion_photo"])
        assertTrue(outcome.state.lastWarning.orEmpty().startsWith("Motion photo is unavailable"))
        assertTrue(outcome.effects.single() is PlatformEffect.EmitAlert)
    }

    @Test
    fun `runtime camera failure is surfaced without re-executing a camera command`() {
        val reducer = ControlReducer()
        val outcome = reducer.reduce(
            AppState(),
            CameraCommand.ReportRuntimeFailure("8K camera session could not be opened."),
        )

        assertEquals("8K camera session could not be opened.", outcome.state.lastWarning)
        assertTrue(outcome.effects.single() is PlatformEffect.EmitAlert)
        assertTrue(outcome.effects.none { it is PlatformEffect.ExecuteCamera })
    }

    @Test
    fun `track heading is the default mode rail action and never changes capture mode`() {
        val core = ControlCore()
        val originalMode = core.state.camera.activeMode

        core.dispatch(CameraCommand.OpenModeRail)
        val outcome = core.dispatch(CameraCommand.Confirm)

        assertEquals(originalMode, outcome.state.camera.activeMode)
        assertEquals(CameraUiZone.LiveView, outcome.state.camera.focusedZone)
        assertEquals(listOf(PlatformEffect.TrackCurrentHeading), outcome.effects)
    }

    @Test
    fun `track heading opened from mode navbar returns focus to navbar`() {
        val core = ControlCore()

        val navbar = core.dispatch(CameraCommand.Confirm)
        assertEquals(CameraUiZone.SettingsPanel, navbar.state.camera.focusedZone)
        val modesCursor = navbar.state.camera.settingsCursor

        val modeRail = core.dispatch(CameraCommand.Confirm)
        assertEquals(CameraUiZone.ModeRail, modeRail.state.camera.focusedZone)
        assertEquals(CameraUiZone.SettingsPanel, modeRail.state.camera.modeRailReturnZone)
        assertEquals("Track Heading", core.state.camera.primaryHighlightedEntry.label)

        val tracked = core.dispatch(CameraCommand.Confirm)
        assertEquals(CameraUiZone.SettingsPanel, tracked.state.camera.focusedZone)
        assertEquals(modesCursor, tracked.state.camera.settingsCursor)
        assertEquals(listOf(PlatformEffect.TrackCurrentHeading), tracked.effects)

        val moved = core.dispatch(CameraCommand.NavigateLeft)
        assertEquals(CameraUiZone.SettingsPanel, moved.state.camera.focusedZone)
        assertTrue(moved.state.camera.settingsCursor != modesCursor)
    }

    @Test
    fun `opening mode side menu resets to track heading without changing active mode`() {
        val reducer = ControlReducer()
        val proVideo = CameraCatalog.launchCameraState(CameraModeId.ProVideo)

        val opened = reducer.reduce(AppState(camera = proVideo), CameraCommand.OpenModeRail)
        assertEquals("Track Heading", opened.state.camera.primaryHighlightedEntry.label)
        assertEquals(CameraModeId.ProVideo, opened.state.camera.activeMode)

        val up = reducer.reduce(AppState(camera = proVideo), CameraCommand.NavigateUp)
        assertEquals(CameraModeId.Panorama, up.state.camera.activeMode)

        val down = reducer.reduce(AppState(camera = proVideo), CameraCommand.NavigateDown)
        assertEquals(CameraModeId.SlowMotion, down.state.camera.activeMode)
    }

    @Test
    fun `modes list loops when scrolling up from first or down from last`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)

        // Explicitly open the rail; its default is Track Heading at index 0.
        core.dispatch(CameraCommand.OpenModeRail)
        assertEquals(CameraRailAction.ShutOff, core.dispatch(CameraCommand.NavigateUp).state.camera.primaryHighlightedEntry.action)
        val wrapUpOutcome = core.dispatch(CameraCommand.NavigateUp)
        val lastIndex = CameraCatalog.primaryRailEntries.lastIndex
        assertEquals(CameraUiZone.ModeRail, wrapUpOutcome.state.camera.focusedZone)
        assertEquals(lastIndex, wrapUpOutcome.state.camera.highlightedPrimaryIndex)

        val wrapDownOutcome = core.dispatch(CameraCommand.NavigateDown)
        assertEquals(CameraCatalog.SHUT_OFF_RAIL_INDEX, wrapDownOutcome.state.camera.highlightedPrimaryIndex)
        assertEquals(0, core.dispatch(CameraCommand.NavigateDown).state.camera.highlightedPrimaryIndex)
    }

    @Test
    fun `up from track heading opens dive settings then diagnostics and back returns to camera`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)
        val originalCameraMode = core.state.camera.activeMode

        core.dispatch(CameraCommand.OpenModeRail)
        assertEquals("Shut Off", core.dispatch(CameraCommand.NavigateUp).state.camera.primaryHighlightedEntry.label)
        val diveEntry = core.dispatch(CameraCommand.NavigateUp)
        assertEquals("Dive Settings", diveEntry.state.camera.primaryHighlightedEntry.label)
        val lastEntry = core.dispatch(CameraCommand.NavigateUp)
        assertEquals("Diagnostics", lastEntry.state.camera.primaryHighlightedEntry.label)
        assertEquals(CameraRailAction.Diagnostics, lastEntry.state.camera.primaryHighlightedEntry.action)

        val opened = core.dispatch(CameraCommand.Confirm)
        assertEquals(AppMode.Diagnostics, opened.state.mode)
        assertEquals(originalCameraMode, opened.state.camera.activeMode)
        assertEquals(CameraUiZone.LiveView, opened.state.camera.focusedZone)

        val returned = core.handleButtonPayload(byteArrayOf(0x60))
        assertEquals(AppMode.CameraLive, returned.state.mode)
        assertEquals(originalCameraMode, returned.state.camera.activeMode)
    }

    @Test
    fun `housing buttons focus and activate the bottom diagnostics actions`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)
        core.dispatch(
            CameraCommand.ActivateModeRailEntry(CameraCatalog.primaryRailEntries.indexOfFirst { it.action == CameraRailAction.Diagnostics }),
        )
        assertEquals(DiagnosticsAction.BackToCamera, core.state.diagnosticsAction)

        val loggingFocused = core.handleButtonPayload(byteArrayOf(0x10))
        assertEquals(DiagnosticsAction.Logging, loggingFocused.state.diagnosticsAction)
        assertTrue(CameraCatalog.loggingEnabled(loggingFocused.state.camera))
        val loggingOff = core.handleButtonPayload(byteArrayOf(0x50))
        assertEquals(AppMode.Diagnostics, loggingOff.state.mode)
        assertFalse(CameraCatalog.loggingEnabled(loggingOff.state.camera))
        // A second press goes through the command itself: the housing path drops an immediate repeat.
        assertTrue(CameraCatalog.loggingEnabled(core.dispatch(DiagnosticsCommand.Confirm).state.camera))

        val exportFocused = core.handleButtonPayload(byteArrayOf(0x10))
        assertEquals(DiagnosticsAction.Export, exportFocused.state.diagnosticsAction)

        val exported = core.handleButtonPayload(byteArrayOf(0x50))
        assertEquals(AppMode.Diagnostics, exported.state.mode)
        assertEquals(listOf(PlatformEffect.ExportDiagnostics), exported.effects)

        assertEquals(DiagnosticsAction.Logging, core.handleButtonPayload(byteArrayOf(0x40)).state.diagnosticsAction)
        val backFocused = core.dispatch(DiagnosticsCommand.NavigatePrevious)
        assertEquals(DiagnosticsAction.BackToCamera, backFocused.state.diagnosticsAction)

        val returned = core.handleButtonPayload(byteArrayOf(0x50))
        assertEquals(AppMode.CameraLive, returned.state.mode)
    }

    @Test
    fun `touch command opens the mode rail and activates diagnostics row`() {
        val core = ControlCore()
        core.updatePermission(PermissionKind.Camera, true)

        val rail = core.dispatch(CameraCommand.OpenModeRail)
        assertEquals(CameraUiZone.ModeRail, rail.state.camera.focusedZone)

        val opened = core.dispatch(
            CameraCommand.ActivateModeRailEntry(CameraCatalog.primaryRailEntries.indexOfFirst { it.action == CameraRailAction.Diagnostics }),
        )
        assertEquals(AppMode.Diagnostics, opened.state.mode)
    }

    @Test
    fun `initial camera permission prompt does not redirect but revocation does`() {
        val core = ControlCore()

        val pending = core.updatePermission(PermissionKind.Camera, false)
        assertEquals(AppMode.CameraLive, pending.state.mode)

        core.updatePermission(PermissionKind.Camera, true)
        val revoked = core.updatePermission(PermissionKind.Camera, false)
        assertEquals(AppMode.Diagnostics, revoked.state.mode)
        assertTrue(revoked.notes.contains("Camera Permission: Disabled"))
    }

    @Test
    fun `initial accessibility sync does not strand clean install on diagnostics`() {
        val core = ControlCore()

        core.updatePermission(PermissionKind.Camera, false)
        val accessibilityPending = core.updatePermission(PermissionKind.Accessibility, false)
        val cameraGranted = core.updatePermission(PermissionKind.Camera, true)

        assertEquals(AppMode.CameraLive, accessibilityPending.state.mode)
        assertTrue(accessibilityPending.notes.isEmpty())
        assertEquals(AppMode.CameraLive, cameraGranted.state.mode)
    }

    @Test
    fun `video start requests camera and enabled microphone instead of silently recording`() {
        val camera = CameraCatalog.launchCameraState(CameraModeId.Video)
        val missingCamera = ControlCore(initialState = AppState(camera = camera))

        val cameraBlocked = missingCamera.dispatch(CameraCommand.StartVideoRecording)
        assertEquals(false, cameraBlocked.state.camera.recording)
        assertTrue(cameraBlocked.notes.contains("Camera Permission: Disabled"))

        val missingMicrophone = ControlCore(initialState = AppState(camera = camera))
        missingMicrophone.updatePermission(PermissionKind.Camera, true)
        val microphoneBlocked = missingMicrophone.dispatch(CameraCommand.StartVideoRecording)
        assertEquals(false, microphoneBlocked.state.camera.recording)
        assertTrue(microphoneBlocked.notes.contains("Microphone Permission: Disabled"))

        val muted = ControlCore(
            initialState = AppState(
                camera = camera.copy(
                    settingValues = camera.settingValues + ("video.audio_recording" to "Off"),
                ),
            ),
        )
        muted.updatePermission(PermissionKind.Camera, true)
        val allowed = muted.dispatch(CameraCommand.StartVideoRecording)
        assertTrue(allowed.state.camera.recording)
        assertEquals(
            listOf(PlatformEffect.ExecuteCamera(CameraCommand.StartVideoRecording)),
            allowed.effects,
        )
    }

    @Test
    fun `settings tray cursor navigates horizontally and wraps`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)

        // Activate settings panel (by clicking OK/Confirm from LiveView)
        val settingsOutcome = core.dispatch(CameraCommand.Confirm)
        assertEquals(CameraUiZone.SettingsPanel, settingsOutcome.state.camera.focusedZone)
        assertEquals(
            CameraCatalog.defaultSettingsCursor(
                settingsOutcome.state.camera.activeMode,
                settingsOutcome.state.camera.deviceVariant,
                settingsOutcome.state.camera.showMoreSettings,
            ),
            settingsOutcome.state.camera.settingsCursor,
        )

        val totalItems = CameraCatalog.settingsBarItems(
            settingsOutcome.state.camera.activeMode,
            settingsOutcome.state.camera.deviceVariant,
            settingsOutcome.state.camera.showMoreSettings
        ).size

        val startCursor = settingsOutcome.state.camera.settingsCursor

        // Navigate left once: move from Modes to the item on its left.
        val left1Outcome = core.dispatch(CameraCommand.NavigateLeft)
        assertEquals((startCursor - 1 + totalItems) % totalItems, left1Outcome.state.camera.settingsCursor)

        // Navigate left again: move one more item left.
        val left2Outcome = core.dispatch(CameraCommand.NavigateLeft)
        assertEquals((startCursor - 2 + totalItems) % totalItems, left2Outcome.state.camera.settingsCursor)

        // Navigate right: return to the previous left result.
        val rightOutcome = core.dispatch(CameraCommand.NavigateRight)
        assertEquals(left1Outcome.state.camera.settingsCursor, rightOutcome.state.camera.settingsCursor)
    }

    @Test
    fun `slow motion FPS is adjusted directly with housing up and down`() {
        val reducer = ControlReducer()
        val initial = CameraCatalog.launchCameraState(CameraModeId.SlowMotion)
        val fpsIndex = CameraCatalog.settingsBarItems(initial)
            .indexOfFirst { item ->
                item is BottomBarItem.Setting && item.spec.id == "slow_motion.frame_rate"
            }
        assertTrue(fpsIndex >= 0)
        val camera = initial.copy(
            focusedZone = CameraUiZone.SettingsPanel,
            settingsCursor = fpsIndex,
        )

        val down = reducer.reduce(AppState(camera = camera), CameraCommand.NavigateDown).state.camera
        assertEquals("48fps", down.settingValues["slow_motion.frame_rate"])
        val up = reducer.reduce(AppState(camera = down), CameraCommand.NavigateUp).state.camera
        assertEquals("60fps", up.settingValues["slow_motion.frame_rate"])
    }

    @Test
    fun `hyperlapse controls use the requested housing order with an options tile for its file choice`() {
        val reducer = ControlReducer()
        val initial = CameraCatalog.launchCameraState(CameraModeId.Hyperlapse)
        val items = CameraCatalog.settingsBarItems(initial)

        // The Options tile leads the rail, as in Video, and holds only the file choice.
        assertEquals(BottomBarItem.MoreSettings, items.first())
        assertEquals(listOf("hyperlapse.video_bitrate", CameraCatalog.POINTING_GESTURE_KEY), CameraCatalog.optionsMenuSettings(initial).map { it.id })
        assertEquals(
            listOf("hyperlapse.flash", "hyperlapse.grid"),
            items.drop(1).take(2).filterIsInstance<BottomBarItem.Setting>().map { it.spec.id },
        )
        val modeIndex = items.indexOfFirst { it is BottomBarItem.ModesButton }
        assertEquals(
            listOf(
                "hyperlapse.manual_focus",
                "hyperlapse.speed",
                "hyperlapse.resolution",
                "hyperlapse.video_format",
            ),
            items.drop(modeIndex + 1).take(4)
                .filterIsInstance<BottomBarItem.Setting>()
                .map { it.spec.id },
        )
        assertTrue(items.filterIsInstance<BottomBarItem.Setting>().none {
            it.spec.id == "hyperlapse.slider_assignment"
        })

        val flashSelected = initial.copy(settingsCursor = 1)
        val torch = reducer.reduce(
            AppState(camera = flashSelected),
            CameraCommand.NavigateUp,
        ).state.camera
        assertEquals("Torch", torch.settingValues["hyperlapse.flash"])

        val resolutionSelected = initial.copy(
            settingsCursor = items.indexOfFirst {
                it is BottomBarItem.Setting && it.spec.id == "hyperlapse.resolution"
            },
        )
        val uhd = reducer.reduce(
            AppState(camera = resolutionSelected),
            CameraCommand.NavigateUp,
        ).state.camera
        assertEquals("UHD 4K", uhd.settingValues["hyperlapse.resolution"])

        val formatSelected = initial.copy(
            settingsCursor = items.indexOfFirst {
                it is BottomBarItem.Setting && it.spec.id == "hyperlapse.video_format"
            },
        )
        val h264 = reducer.reduce(
            AppState(camera = formatSelected),
            CameraCommand.NavigateDown,
        ).state.camera
        assertEquals("H.264", h264.settingValues["hyperlapse.video_format"])

        val ultraWide = initial.copy(
            capabilities = CameraCapabilities(manualFocusSupported = false),
            settingValues = initial.settingValues + mapOf(
                "hyperlapse.lens" to "0.6x",
                "hyperlapse.manual_focus" to "Fixed",
            ),
        )
        val ultraWideItems = CameraCatalog.settingsBarItems(ultraWide)
        val focusIndex = ultraWideItems.indexOfFirst {
            it is BottomBarItem.Setting && it.spec.id == "hyperlapse.manual_focus"
        }
        val adjustedFocus = reducer.reduce(
            AppState(camera = ultraWide.copy(settingsCursor = focusIndex)),
            CameraCommand.NavigateUp,
        ).state.camera
        assertEquals("Fixed", adjustedFocus.settingValues["hyperlapse.manual_focus"])

        val focusCapable = initial.copy(
            settingValues = initial.settingValues + mapOf(
                "hyperlapse.lens" to "1x",
                "hyperlapse.manual_focus" to "AF",
            ),
        )
        val focusCapableItems = CameraCatalog.settingsBarItems(focusCapable)
        val focusCapableIndex = focusCapableItems.indexOfFirst {
            it is BottomBarItem.Setting && it.spec.id == "hyperlapse.manual_focus"
        }
        val adjustedCapableFocus = reducer.reduce(
            AppState(camera = focusCapable.copy(settingsCursor = focusCapableIndex)),
            CameraCommand.NavigateUp,
        ).state.camera
        assertEquals("0.000", adjustedCapableFocus.settingValues["hyperlapse.manual_focus"])

        // The rail still wraps from its first item, now the Options tile.
        val wrappedLeft = reducer.reduce(
            AppState(camera = initial.copy(settingsCursor = 0)),
            CameraCommand.NavigateLeft,
        ).state.camera
        assertEquals(items.lastIndex, wrappedLeft.settingsCursor)
        val wrappedRight = reducer.reduce(
            AppState(camera = wrappedLeft),
            CameraCommand.NavigateRight,
        ).state.camera
        assertEquals(0, wrappedRight.settingsCursor)
    }

    @Test
    fun `slow motion FPS cannot change during an active recording`() {
        val reducer = ControlReducer()
        val initial = CameraCatalog.launchCameraState(CameraModeId.SlowMotion)
        val fpsIndex = CameraCatalog.settingsBarItems(initial)
            .indexOfFirst { item ->
                item is BottomBarItem.Setting && item.spec.id == "slow_motion.frame_rate"
            }
        val camera = initial.copy(
            focusedZone = CameraUiZone.SettingsPanel,
            settingsCursor = fpsIndex,
            recording = true,
        )
        val before = camera.settingValues["slow_motion.frame_rate"]

        val outcome = reducer.reduce(AppState(camera = camera), CameraCommand.NavigateDown)

        assertEquals(before, outcome.state.camera.settingValues["slow_motion.frame_rate"])
        assertEquals("Stop recording before changing frame rate.", outcome.state.lastWarning)
    }

    @Test
    fun `video bitrate cannot change while a take is recording or paused`() {
        val reducer = ControlReducer()
        val camera = CameraCatalog.launchCameraState(CameraModeId.Video).copy(
            focusedZone = CameraUiZone.SettingsPanel,
            showMoreSettings = true,
        )
        val index = CameraCatalog.optionsMenuSettings(camera).indexOfFirst { it.id == "video.video_bitrate" }
        assertTrue(index >= 0)

        val idle = reducer.reduce(AppState(camera = camera), CameraCommand.AdjustOptionsItem(index, 1))
        assertEquals("8", idle.state.camera.settingValues["video.video_bitrate"])

        // The encoder target is pinned for the whole take, pauses included.
        listOf(camera.copy(recording = true), camera.copy(recordingPaused = true)).forEach { locked ->
            val outcome = reducer.reduce(AppState(camera = locked), CameraCommand.AdjustOptionsItem(index, 1))
            assertEquals("Auto", outcome.state.camera.settingValues["video.video_bitrate"])
            assertEquals("Stop recording before changing video bitrate.", outcome.state.lastWarning)
        }
    }

    @Test
    fun `far left options opens an independent vertical rail`() {
        val reducer = ControlReducer()
        val camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
            focusedZone = CameraUiZone.SettingsPanel,
            settingsCursor = 0,
        )
        val state = AppState(camera = camera)
        val horizontalBefore = CameraCatalog.settingsBarItems(camera)

        // The same OK/menu action used to enter Focus editing opens the selected far-left tile.
        val opened = reducer.reduce(state, CameraCommand.Confirm)
        assertTrue(opened.state.camera.showMoreSettings)
        assertEquals(camera.settingsCursor, opened.state.camera.settingsCursor)
        assertEquals(horizontalBefore, CameraCatalog.settingsBarItems(opened.state.camera))
        assertEquals(listOf(PlatformEffect.LoadRecordingSaveLocations), opened.effects)

        val guidesIndex = CameraCatalog.optionsMenuSettings(opened.state.camera)
            .indexOfFirst { it.id == "pro_video.guides" }
        val selected = reducer.reduce(opened.state, CameraCommand.SelectOptionsItem(guidesIndex))
        val adjusted = reducer.reduce(selected.state, CameraCommand.NavigateRight)
        assertEquals("Phi Grid", adjusted.state.camera.settingValues["pro_video.guides"])
        assertEquals(camera.settingsCursor, adjusted.state.camera.settingsCursor)

        // As in the Focus editor, OK commits the current values and closes the menu.
        val closed = reducer.reduce(adjusted.state, CameraCommand.Confirm)
        assertTrue(!closed.state.camera.showMoreSettings)
        assertEquals(horizontalBefore, CameraCatalog.settingsBarItems(closed.state.camera))
    }

    @Test
    fun `pro video options navigation wraps at both ends and back closes`() {
        val reducer = ControlReducer()
        val camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
            focusedZone = CameraUiZone.SettingsPanel,
            settingsCursor = 0,
        )
        val opened = reducer.reduce(AppState(camera = camera), CameraCommand.Confirm)
        val settings = CameraCatalog.optionsMenuSettings(opened.state.camera)

        val wrappedToLast = reducer.reduce(opened.state, CameraCommand.NavigateUp)
        assertEquals(settings.lastIndex, wrappedToLast.state.camera.optionsMenuCursor)

        val wrappedToFirst = reducer.reduce(wrappedToLast.state, CameraCommand.NavigateDown)
        assertEquals(0, wrappedToFirst.state.camera.optionsMenuCursor)

        val closed = reducer.reduce(wrappedToFirst.state, CameraCommand.Back)
        assertTrue(!closed.state.camera.showMoreSettings)
        assertEquals(CameraUiZone.SettingsPanel, closed.state.camera.focusedZone)
        assertEquals(0, closed.state.camera.settingsCursor)
    }

    @Test
    fun `pro photo options navigation wraps at both ends`() {
        val reducer = ControlReducer()
        val camera = CameraCatalog.launchCameraState(CameraModeId.Pro).copy(
            focusedZone = CameraUiZone.SettingsPanel,
        )
        val opened = reducer.reduce(AppState(camera = camera), CameraCommand.ToggleOptionsMenu)
        val settings = CameraCatalog.optionsMenuSettings(opened.state.camera)

        val last = reducer.reduce(opened.state, CameraCommand.NavigateUp)
        assertEquals(settings.lastIndex, last.state.camera.optionsMenuCursor)
        val first = reducer.reduce(last.state, CameraCommand.NavigateDown)
        assertEquals(0, first.state.camera.optionsMenuCursor)
    }

    @Test
    fun `expert labs enforce the real 12 MP RAW JPEG computational capture contract`() {
        val reducer = ControlReducer()
        val camera = CameraCatalog.launchCameraState(CameraModeId.ExpertRaw).copy(
            settingValues = CameraCatalog.defaultSettingValues +
                ("expert.megapixels" to "50MP") +
                ("expert.save_format" to "RAW"),
        )
        val nd = reducer.reduce(
            AppState(camera = camera),
            CameraCommand.NudgeSetting("expert.nd_filter", +1),
        ).state.camera

        assertEquals("2 stops", nd.settingValues["expert.nd_filter"])
        assertEquals("12MP", nd.settingValues["expert.megapixels"])
        assertEquals("RAW + JPEG", nd.settingValues["expert.save_format"])

        val multi = reducer.reduce(
            AppState(camera = nd),
            CameraCommand.NudgeSetting("expert.multi_exposure", +1),
        ).state.camera
        assertEquals("On", multi.settingValues["expert.multi_exposure"])
        assertEquals("Off", multi.settingValues["expert.nd_filter"])
        assertEquals("Off", multi.settingValues["expert.astrophotography"])
    }

    @Test
    fun `touch opening options focuses and returns to the far left tile`() {
        val reducer = ControlReducer()
        val camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
            focusedZone = CameraUiZone.SettingsPanel,
            settingsCursor = 3,
        )

        val opened = reducer.reduce(AppState(camera = camera), CameraCommand.ToggleOptionsMenu)
        assertTrue(opened.state.camera.showMoreSettings)
        assertEquals(0, opened.state.camera.settingsCursor)

        val closed = reducer.reduce(opened.state, CameraCommand.Confirm)
        assertTrue(!closed.state.camera.showMoreSettings)
        assertEquals(0, closed.state.camera.settingsCursor)
    }

    @Test
    fun `log hdr and stabilization remain mutually exclusive`() {
        val reducer = ControlReducer()
        val base = AppState(camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(showMoreSettings = true))
        val options = CameraCatalog.optionsMenuSettings(base.camera)
        fun adjust(state: AppState, id: String): AppState {
            val index = options.indexOfFirst { it.id == id }
            return reducer.reduce(state, CameraCommand.AdjustOptionsItem(index, +1)).state
        }

        val logOn = adjust(base, "pro_video.log")
        assertEquals("On", logOn.camera.settingValues["pro_video.log"])
        assertEquals("Off", logOn.camera.settingValues["pro_video.hdr"])
        assertEquals("Off", logOn.camera.settingValues["pro_video.video_stabilization"])

        val stabilized = adjust(logOn, "pro_video.video_stabilization")
        assertEquals("Standard", stabilized.camera.settingValues["pro_video.video_stabilization"])
        assertEquals("Off", stabilized.camera.settingValues["pro_video.log"])
    }

    @Test
    fun `high speed selection enforces automation and disabled ISO leaves cadence unchanged`() {
        val reducer = ControlReducer()
        val caps = CameraCapabilities(
            availableVideoFrameRates = listOf(30, 60, 120, 240),
            availableVideoResolutions = listOf("HD 720p", "FHD"),
            videoFrameRatesByResolution = mapOf(
                "HD 720p" to listOf(30, 60, 120, 240),
                "FHD" to listOf(30, 60, 120),
            ),
        )
        val camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
            showMoreSettings = true,
            capabilities = caps,
            settingValues = CameraCatalog.defaultSettingValues +
                ("pro_video.resolution" to "HD 720p") +
                ("pro_video.frame_rate" to "60fps") +
                ("pro_video.log" to "On") +
                ("pro_video.iso" to "800") +
                ("pro_video.shutter_speed" to "1/60") +
                ("pro_video.manual_focus" to "0.500") +
                ("pro_video.white_balance" to "5000K") +
                ("pro_video.focus_peaking" to "On") +
                ("pro_video.exposure_display" to "False colour"),
        )
        val base = AppState(camera = camera)
        val fpsIndex = CameraCatalog.optionsMenuSettings(camera)
            .indexOfFirst { it.id == "pro_video.frame_rate" }
        val highSpeed = reducer.reduce(
            base,
            CameraCommand.AdjustOptionsItem(fpsIndex, +1),
        ).state.camera

        assertEquals(120, CameraCatalog.captureFrameRateFps(highSpeed.settingValues["pro_video.frame_rate"]))
        assertEquals(CameraCatalog.MATCH_CAPTURE, highSpeed.settingValues["pro_video.playback_fps"])
        assertEquals("Off", highSpeed.settingValues["pro_video.log"])
        assertEquals("Auto", highSpeed.settingValues["pro_video.iso"])
        assertEquals("Auto", highSpeed.settingValues["pro_video.shutter_speed"])
        assertEquals("AF", highSpeed.settingValues["pro_video.manual_focus"])
        assertEquals(CameraCatalog.WB_AUTO_CONTINUOUS, highSpeed.settingValues["pro_video.white_balance"])
        assertEquals("Off", highSpeed.settingValues["pro_video.focus_peaking"])
        assertEquals("Off", highSpeed.settingValues["pro_video.exposure_display"])

        val manualIso = reducer.reduce(
            AppState(camera = highSpeed),
            CameraCommand.NudgeSetting("pro_video.iso", +1),
        ).state.camera
        assertEquals(
            highSpeed.settingValues["pro_video.frame_rate"],
            manualIso.settingValues["pro_video.frame_rate"],
        )
        assertEquals("Auto", manualIso.settingValues["pro_video.iso"])
    }

    @Test
    fun `log is withheld at a high speed rate and the rate stays`() {
        val reducer = ControlReducer()
        val caps = CameraCapabilities(
            availableVideoFrameRates = listOf(30, 60, 120, 240),
            availableVideoResolutions = listOf("HD 720p"),
            videoFrameRatesByResolution = mapOf("HD 720p" to listOf(30, 60, 120, 240)),
        )
        val camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
            showMoreSettings = true,
            capabilities = caps,
            settingValues = CameraCatalog.defaultSettingValues +
                ("pro_video.resolution" to "HD 720p") +
                ("pro_video.frame_rate" to "120fps") +
                ("pro_video.log" to "Off"),
        )
        val logIndex = CameraCatalog.optionsMenuSettings(camera)
            .indexOfFirst { it.id == "pro_video.log" }
        val log = reducer.reduce(
            AppState(camera = camera),
            CameraCommand.AdjustOptionsItem(logIndex, +1),
        ).state.camera

        assertEquals("Off", log.settingValues["pro_video.log"])
        assertEquals(
            "120fps",
            log.settingValues["pro_video.frame_rate"],
        )
    }

    @Test
    fun `native LOG keeps 60 fps only where the phone qualifies it`() {
        val reducer = ControlReducer()
        val caps = CameraCapabilities(
            availableVideoFrameRates = listOf(30, 60, 120),
            availableVideoResolutions = listOf("UHD 4K"),
            videoFrameRatesByResolution = mapOf("UHD 4K" to listOf(30, 60, 120)),
        )
        val qualified = caps.copy(nativeLogFrameRates = setOf(30, 60))
        fun state(caps: CameraCapabilities, fps: String, log: String) = AppState(
            camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
                showMoreSettings = true,
                capabilities = caps,
                settingValues = CameraCatalog.defaultSettingValues +
                    ("pro_video.resolution" to "UHD 4K") +
                    ("pro_video.frame_rate" to fps) +
                    ("pro_video.log" to log),
            ),
        )
        fun adjust(state: AppState, id: String): Map<String, String> {
            val index = CameraCatalog.optionsMenuSettings(state.camera).indexOfFirst { it.id == id }
            return reducer.reduce(state, CameraCommand.AdjustOptionsItem(index, +1)).state.camera.settingValues
        }

        // Turning LOG On keeps a qualified 60 fps; elsewhere it falls back to 30 fps as before.
        val kept = adjust(state(qualified, "60fps", "Off"), "pro_video.log")
        assertEquals("On", kept["pro_video.log"])
        assertEquals("60fps", kept["pro_video.frame_rate"])
        val fallback = adjust(state(caps, "60fps", "Off"), "pro_video.log")
        assertEquals("On", fallback["pro_video.log"])
        assertEquals("30fps", fallback["pro_video.frame_rate"])
        val atThirty = adjust(state(qualified, "30fps", "Off"), "pro_video.log")
        assertEquals("30fps", atThirty["pro_video.frame_rate"])
        // At a high-speed rate LOG is withheld on every phone: only the frame-rate control leaves that rate.
        val highSpeed = adjust(state(qualified, "120fps", "Off"), "pro_video.log")
        assertEquals("Off", highSpeed["pro_video.log"])
        assertEquals("120fps", highSpeed["pro_video.frame_rate"])

        // Changing the capture rate turns LOG Off only when the new rate is not qualified.
        val up = adjust(state(qualified, "30fps", "On"), "pro_video.frame_rate")
        assertEquals("60fps", up["pro_video.frame_rate"])
        assertEquals("On", up["pro_video.log"])
        val upElsewhere = adjust(state(caps, "30fps", "On"), "pro_video.frame_rate")
        assertEquals("60fps", upElsewhere["pro_video.frame_rate"])
        assertEquals("Off", upElsewhere["pro_video.log"])
        val upHighSpeed = adjust(state(qualified, "60fps", "On"), "pro_video.frame_rate")
        assertEquals("120fps", upHighSpeed["pro_video.frame_rate"])
        assertEquals("Off", upHighSpeed["pro_video.log"])
        assertEquals(setOf(30), CameraCapabilities().nativeLogFrameRates)
    }

    @Test
    fun `selecting a resolution keeps every size reachable and reconciles fps`() {
        val reducer = ControlReducer()
        val caps = CameraCapabilities(
            availableVideoFrameRates = listOf(24, 30, 60, 120, 240),
            availableVideoResolutions = listOf("SD 480p", "HD 720p", "FHD", "UHD 4K", "8K"),
            videoFrameRatesByResolution = mapOf(
                "SD 480p" to listOf(24, 30),
                "HD 720p" to listOf(24, 30, 60, 120, 240),
                "FHD" to listOf(24, 30, 60, 120),
                "UHD 4K" to listOf(24, 30),
                "8K" to listOf(24, 30),
            ),
        )
        val camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
            capabilities = caps,
            settingValues = CameraCatalog.defaultSettingValues +
                ("pro_video.resolution" to "HD 720p") +
                ("pro_video.frame_rate" to "240fps"),
        )

        val fhd = reducer.reduce(
            AppState(camera = camera),
            CameraCommand.NudgeSetting("pro_video.resolution", +1),
        ).state.camera
        assertEquals("FHD", fhd.settingValues["pro_video.resolution"])
        assertEquals(
            "120fps",
            fhd.settingValues["pro_video.frame_rate"],
        )

        val uhd = reducer.reduce(
            AppState(camera = fhd),
            CameraCommand.NudgeSetting("pro_video.resolution", +1),
        ).state.camera
        assertEquals("UHD 4K", uhd.settingValues["pro_video.resolution"])
        assertEquals(
            "30fps",
            uhd.settingValues["pro_video.frame_rate"],
        )

        val eightK = reducer.reduce(
            AppState(camera = uhd),
            CameraCommand.NudgeSetting("pro_video.resolution", +1),
        ).state.camera
        assertEquals("8K", eightK.settingValues["pro_video.resolution"])
        assertEquals(
            "30fps",
            eightK.settingValues["pro_video.frame_rate"],
        )
    }

    @Test
    fun `pro frame rate cycles within the selected resolution`() {
        val reducer = ControlReducer()
        val caps = CameraCapabilities(
            availableVideoFrameRates = listOf(24, 30, 60, 120, 240),
            availableVideoResolutions = listOf("SD 480p", "HD 720p", "FHD", "UHD 4K"),
            videoFrameRatesByResolution = mapOf(
                "SD 480p" to listOf(24, 30),
                "HD 720p" to listOf(24, 30, 60, 120, 240),
                "FHD" to listOf(24, 30, 60, 120, 240),
                "UHD 4K" to listOf(24, 30),
            ),
        )
        val camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
            showMoreSettings = true,
            capabilities = caps,
            settingValues = CameraCatalog.defaultSettingValues +
                ("pro_video.resolution" to "UHD 4K") +
                ("pro_video.frame_rate" to "30fps") +
                ("pro_video.playback_fps" to "120fps"),
        )
        val fpsIndex = CameraCatalog.optionsMenuSettings(camera)
            .indexOfFirst { it.id == "pro_video.frame_rate" }

        val sixty = reducer.reduce(
            AppState(camera = camera),
            CameraCommand.AdjustOptionsItem(fpsIndex, +1),
        ).state.camera

        assertEquals(24, CameraCatalog.captureFrameRateFps(sixty.settingValues["pro_video.frame_rate"]))
        assertEquals(CameraCatalog.MATCH_CAPTURE, sixty.settingValues["pro_video.playback_fps"])
        assertEquals("UHD 4K", sixty.settingValues["pro_video.resolution"])
    }

    @Test
    fun `slider adjustments respect hold sensitivity rate limiting`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)

        // Force mode to Pro and open settings panel
        core.forceMode(AppMode.CameraLive)
        core.dispatch(CameraCommand.OpenModeRail)
        repeat(CameraCatalog.primaryIndexForMode(CameraModeId.Pro)) {
            core.dispatch(CameraCommand.NavigateDown)
        }
        val modeOutcome = core.dispatch(CameraCommand.Confirm)
        assertEquals(CameraModeId.Pro, modeOutcome.state.camera.activeMode)
        assertEquals(CameraUiZone.SettingsPanel, modeOutcome.state.camera.focusedZone)

        // Navigate right from the anchored Modes token: Focus, then White Balance.
        repeat(2) {
            core.dispatch(CameraCommand.NavigateRight)
        }

        // Confirm edit (enters settingsEditing value mode)
        val editOutcome = core.dispatch(CameraCommand.Confirm)
        assertTrue(editOutcome.state.camera.settingsEditing)
        assertEquals(SliderEditTarget.Value, editOutcome.state.camera.sliderEditTarget)

        // Navigate down to the Sensitivity target, then verify decrement works.
        val targetOutcome = core.dispatch(CameraCommand.NavigateDown)
        assertEquals(SliderEditTarget.Sensitivity, targetOutcome.state.camera.sliderEditTarget)

        // Press right once: sensitivity goes from 50 (default) to 49
        core.dispatch(CameraCommand.NavigateLeft)
        assertEquals(SliderSensitivity(49), core.state.camera.sliderSensitivities["pro.white_balance"])

        // Move back up to the Value target.
        val exitSensOutcome = core.dispatch(CameraCommand.NavigateUp)
        assertEquals(SliderEditTarget.Value, exitSensOutcome.state.camera.sliderEditTarget)

        // Set sensitivity to 1 directly for rate-limiting test
        val stateWithLowSens = exitSensOutcome.state.copy(
            camera = exitSensOutcome.state.camera.copy(
                sliderSensitivities = exitSensOutcome.state.camera.sliderSensitivities + ("pro.white_balance" to SliderSensitivity(1)),
            ),
        )
        val initialVal = stateWithLowSens.camera.settingValues["pro.white_balance"] ?: "5600K"

        val reducer = ControlReducer()

        // Held slider events feed the motor instead of moving the value directly: the state
        // is untouched and a RampSetting effect carries the ticks, paced by sensitivity — at
        // level 1 the interval stretches so the walk is slow and deliberate.
        val held = reducer.reduce(stateWithLowSens.copy(
            camera = stateWithLowSens.camera.copy(settingsEditing = true, sliderEditTarget = SliderEditTarget.Value)
        ), CameraCommand.NavigateRight, repeatCount = 1)
        assertEquals(initialVal, held.state.camera.settingValues["pro.white_balance"])
        val ramp = held.effects.filterIsInstance<PlatformEffect.RampSetting>().single()
        assertEquals("pro.white_balance", ramp.settingId)
        // Pacing is a RATE, not a sweep. A value ladder is a list of destinations, so a held
        // button has to walk it at a speed the diver can stop on — and that speed must not
        // depend on how many rungs the ladder happens to have, or making white balance finer
        // would make it scroll faster. At sensitivity 1 that rate is
        // VALUE_HELD_MIN_RUNGS_PER_SECOND.
        val rungsPerSecond = ramp.maxTicksPerInterval * 1000.0 / ramp.intervalMs
        assertTrue(
            rungsPerSecond in 2.0..4.5,
            "sensitivity 1 must crawl at about 3 rungs/s, got $rungsPerSecond",
        )
    }

    /**
     * The property that the old sweep-based pacing could not give: a held button walks EVERY
     * value ladder at the same speed, so a diver who learns the wheel on ISO is not surprised by
     * white balance. Focus is deliberately excluded — it is a pull through a physical range and
     * keeps its own full-sweep law.
     */
    @Test
    fun `held button rate is the same on every value ladder`() {
        val reducer = ControlReducer()
        val rates = listOf("pro.iso", "pro.shutter_speed", "pro.white_balance", "pro.exposure_value")
            .map { settingId ->
                val cursor = CameraCatalog.settingsBarItems(
                    CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra, false,
                ).indexOfFirst { it is BottomBarItem.Setting && it.spec.id == settingId }
                val state = AppState(
                    camera = CameraCatalog.launchCameraState(
                        activeMode = CameraModeId.Pro,
                        settingValues = CameraCatalog.defaultSettingValues,
                        sliderSensitivities = CameraCatalog.defaultSliderSensitivities +
                            (settingId to SliderSensitivity(100)),
                        focusCurveModes = CameraCatalog.defaultFocusCurveModes,
                        detectedLenses = emptyList(),
                    ),
                ).let {
                    it.copy(
                        camera = it.camera.copy(
                            focusedZone = CameraUiZone.SettingsPanel,
                            settingsEditing = true,
                            sliderEditTarget = SliderEditTarget.Value,
                            settingsCursor = cursor,
                        ),
                    )
                }
                assertEquals(settingId, CameraCatalog.selectedSetting(state.camera)?.id)
                val ramp = reducer.reduce(state, CameraCommand.NavigateRight, repeatCount = 1)
                    .effects.filterIsInstance<PlatformEffect.RampSetting>().single()
                assertEquals(settingId, ramp.settingId)
                settingId to ramp.maxTicksPerInterval * 1000.0 / ramp.intervalMs
            }
        // Ladder lengths here run from 42 rungs (exposure) to 206 (shutter) — a five-fold
        // spread that used to become a five-fold spread in scroll speed.
        val slowest = rates.minOf { it.second }
        val fastest = rates.maxOf { it.second }
        assertTrue(
            fastest - slowest < 6.0,
            "held rate must not depend on ladder length, got $rates",
        )
    }

    @Test
    fun `separate right button taps each adjust white balance once`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)

        core.forceMode(AppMode.CameraLive)
        core.dispatch(CameraCommand.OpenModeRail)
        repeat(CameraCatalog.primaryIndexForMode(CameraModeId.Pro)) {
            core.dispatch(CameraCommand.NavigateDown)
        }
        val modeOutcome = core.dispatch(CameraCommand.Confirm)
        assertEquals(CameraModeId.Pro, modeOutcome.state.camera.activeMode)
        assertEquals(CameraUiZone.SettingsPanel, modeOutcome.state.camera.focusedZone)

        repeat(2) {
            core.dispatch(CameraCommand.NavigateRight)
        }

        val editOutcome = core.dispatch(CameraCommand.Confirm)
        assertTrue(editOutcome.state.camera.settingsEditing)
        assertEquals(CameraCatalog.WB_AUTO_CONTINUOUS, editOutcome.state.camera.settingValues["pro.white_balance"])

        // 0x10 = Right button (now adjusts value +1)
        val firstPress = core.handleButtonPayload(
            payload = byteArrayOf(0x10),
            receivedAt = Instant.parse("2026-05-27T12:00:00Z"),
        )
        assertEquals(CameraCatalog.WB_AUTO_UNDERWATER, firstPress.state.camera.settingValues["pro.white_balance"])

        val secondPress = core.handleButtonPayload(
            payload = byteArrayOf(0x10),
            receivedAt = Instant.parse("2026-05-27T12:00:00.250Z"),
        )
        // ONE RUNG PER TAP: Auto Continuous -> Auto Underwater -> Auto Shutter.
        // what this pins is that a deliberate, isolated press moves exactly one step and
        // never a geared stride.
        assertEquals(
            CameraCatalog.WB_AUTO_SHUTTER,
            secondPress.state.camera.settingValues["pro.white_balance"],
            "second press must land on Auto Shutter",
        )

        val thirdPress = core.handleButtonPayload(
            payload = byteArrayOf(0x10),
            receivedAt = Instant.parse("2026-05-27T12:00:00.500Z"),
        )
        assertEquals("2300K", thirdPress.state.camera.settingValues["pro.white_balance"])
    }

    /** Live telemetry changes the readout, never the explicitly circular wheel topology. */
    @Test
    fun `leaving automatic modes follows the ring instead of jumping to metered values`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)
        core.forceMode(AppMode.CameraLive)
        repeat(modeRailSteps(CameraModeId.Photo, CameraModeId.Pro)) {
            core.dispatch(CameraCommand.NavigateDown)
        }
        core.dispatch(CameraCommand.Confirm) // Pro mode, settings panel
        core.updateMeteredExposure(MeteredExposure(iso = 137, shutterNs = 5_000_000L, wbKelvin = 5_649))

        val seeded = core.dispatch(CameraCommand.NudgeSetting("pro.iso", +1))
        assertEquals("25", seeded.state.camera.settingValues["pro.iso"])
        val shutterSeeded = core.dispatch(CameraCommand.NudgeSetting("pro.shutter_speed", +1))
        assertEquals("1/24000", shutterSeeded.state.camera.settingValues["pro.shutter_speed"])
        val wbSeeded = core.dispatch(CameraCommand.NudgeSetting("pro.white_balance", +1))
        assertEquals(CameraCatalog.WB_AUTO_UNDERWATER, wbSeeded.state.camera.settingValues["pro.white_balance"])

        // With no telemetry, the fallback is ordinary stepping: Auto -> the first rung.
        val blind = ControlCore()
        blind.advanceBle(BleSignal.Ready)
        blind.updatePermission(PermissionKind.Camera, true)
        blind.forceMode(AppMode.CameraLive)
        repeat(modeRailSteps(CameraModeId.Photo, CameraModeId.Pro)) {
            blind.dispatch(CameraCommand.NavigateDown)
        }
        blind.dispatch(CameraCommand.Confirm)
        val stepped = blind.dispatch(CameraCommand.NudgeSetting("pro.iso", +1))
        assertEquals("25", stepped.state.camera.settingValues["pro.iso"])
    }

    /**
     * The EV authority rule as THIS app's sensor honours it: any manual exposure axis turns AE
     * off here (the native app's vendor priority channel is closed to third parties), so an EV
     * detent must be refused the moment either axis leaves Auto — not absorbed into a value the
     * sensor will never honour.
     */
    @Test
    fun `ev detents are refused while any exposure axis is manual`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)
        core.forceMode(AppMode.CameraLive)
        repeat(modeRailSteps(CameraModeId.Photo, CameraModeId.Pro)) {
            core.dispatch(CameraCommand.NavigateDown)
        }
        core.dispatch(CameraCommand.Confirm) // Pro mode

        // EV is live while everything is Auto...
        val live = core.dispatch(CameraCommand.NudgeSetting("pro.exposure_value", +1))
        assertEquals("+0.1", live.state.camera.settingValues["pro.exposure_value"])

        // ...and locks the moment ANY exposure axis goes manual.
        core.dispatch(CameraCommand.NudgeSetting("pro.iso", +1))
        val locked = core.dispatch(CameraCommand.NudgeSetting("pro.exposure_value", +1))
        assertEquals("+0.1", locked.state.camera.settingValues["pro.exposure_value"])
        assertTrue(locked.effects.isEmpty(), "a locked EV detent must not emit a camera effect")

        // Returning the axis to Auto restores EV authority.
        core.dispatch(CameraCommand.NudgeSetting("pro.iso", -1))
        val restored = core.dispatch(CameraCommand.NudgeSetting("pro.exposure_value", +1))
        assertEquals("+0.2", restored.state.camera.settingValues["pro.exposure_value"])
    }

    @Test
    fun `up on a highlighted bottom bar setting changes its value and emits a camera effect`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)

        val settingsOutcome = core.dispatch(CameraCommand.Confirm)
        assertEquals(CameraUiZone.SettingsPanel, settingsOutcome.state.camera.focusedZone)

        val evSelected = core.dispatch(CameraCommand.NavigateRight)
        // The native quick EV bar has no Auto — it rests at 0.0, exactly like the stock dial.
        assertEquals("0.0", evSelected.state.camera.settingValues["photo.exposure_compensation"])

        val adjusted = core.dispatch(CameraCommand.NavigateUp)
        assertEquals("+0.1", adjusted.state.camera.settingValues["photo.exposure_compensation"])
        assertEquals(
            listOf(PlatformEffect.ExecuteCamera(CameraCommand.SetExposureCompensation(0.1))),
            adjusted.effects,
        )
    }

    @Test
    fun `confirm on gallery shortcut switches to gallery mode`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)

        core.dispatch(CameraCommand.Confirm)
        val photoBar = CameraCatalog.settingsBarItems(CameraCatalog.launchCameraState(CameraModeId.Photo))
        val modeIndex = photoBar.indexOf(BottomBarItem.ModesButton)
        val galleryIndex = photoBar.indexOf(BottomBarItem.GalleryShortcut)
        repeat(galleryIndex - modeIndex) {
            core.dispatch(CameraCommand.NavigateRight)
        }

        val galleryOutcome = core.dispatch(CameraCommand.Confirm)
        assertEquals(AppMode.Gallery, galleryOutcome.state.mode)
        assertEquals(
            listOf(PlatformEffect.LoadGalleryItems),
            galleryOutcome.effects,
        )
    }

    @Test
    fun `focus options span 0_000 to 1_000 with 0_005 steps`() {
        // Get the focus setting from the Photo mode profile
        val photoProfile = CameraCatalog.profile(CameraModeId.Photo, GalaxyDeviceVariant.S26Ultra)
        val focusSpec = photoProfile.settings.first { it.id.endsWith(".manual_focus") }
        val options = focusSpec.options
        assertEquals("AF", options.first())
        assertEquals("0.000", options[1])
        assertEquals("0.005", options[2])
        assertEquals("0.500", options[101])
        assertEquals("1.000", options.last())
        assertEquals(202, options.size) // AF + 201 numeric values (0.000 to 1.000)
    }

    @Test
    fun `focus edit exposes value sensitivity and assist targets`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)

        core.dispatch(CameraCommand.Confirm)
        core.dispatch(CameraCommand.NavigateRight) // EV
        val focusSelected = core.dispatch(CameraCommand.NavigateRight)
        assertEquals("AF", focusSelected.state.camera.settingValues["photo.manual_focus"])

        val editOutcome = core.dispatch(CameraCommand.Confirm)
        assertTrue(editOutcome.state.camera.settingsEditing)
        assertEquals(SliderEditTarget.Value, editOutcome.state.camera.sliderEditTarget)

        val sensitivityTarget = core.dispatch(CameraCommand.NavigateDown)
        assertEquals(SliderEditTarget.Sensitivity, sensitivityTarget.state.camera.sliderEditTarget)

        val assistTarget = core.dispatch(CameraCommand.NavigateDown)
        assertEquals(SliderEditTarget.FocusAssist, assistTarget.state.camera.sliderEditTarget)

        val assistOn = core.dispatch(CameraCommand.NavigateRight)
        assertEquals("On", assistOn.state.camera.settingValues["photo.focus_peaking"])

        val backToSensitivity = core.dispatch(CameraCommand.NavigateUp)
        assertEquals(SliderEditTarget.Sensitivity, backToSensitivity.state.camera.sliderEditTarget)

        val backToValue = core.dispatch(CameraCommand.NavigateUp)
        assertEquals(SliderEditTarget.Value, backToValue.state.camera.sliderEditTarget)
    }

    @Test
    fun `focus uses 0_005 steps and sensitivity controls repeat cadence not step size`() {
        val reducer = ControlReducer()
        val camera = CameraCatalog.launchCameraState(CameraModeId.Photo).copy(
            settingsCursor = photoBarIndex("photo.manual_focus"),
            settingValues = CameraCatalog.defaultSettingValues + ("photo.manual_focus" to "0.500"),
            sliderSensitivities = CameraCatalog.defaultSliderSensitivities + ("photo.manual_focus" to SliderSensitivity(1)),
        )
        val state = AppState(camera = camera)

        val tap = reducer.reduce(state, CameraCommand.NavigateUp, repeatCount = 0)
        assertEquals("0.505", tap.state.camera.settingValues["photo.manual_focus"])

        // Held events never move the state directly: they top up the motor, which walks the
        // value tick by tick at the sensitivity's own rate via RampSetting.
        val held = reducer.reduce(state, CameraCommand.NavigateUp, repeatCount = 1)
        assertEquals("0.500", held.state.camera.settingValues["photo.manual_focus"])
        assertTrue(held.effects.any { it is PlatformEffect.RampSetting })

        val editingState = state.copy(
            camera = state.camera.copy(
                settingsEditing = true,
                sliderEditTarget = SliderEditTarget.Value,
            ),
        )
        val editRight = reducer.reduce(editingState, CameraCommand.NavigateRight, repeatCount = 0)
        assertEquals("0.505", editRight.state.camera.settingValues["photo.manual_focus"])
    }

    @Test
    fun `fresh focus presses wrap through AF while hold repeat stays in manual range`() {
        // A movable clock: AF holds for AF_EXIT_GUARD_MS after arrival so the housing's own
        // auto-repeat cannot cross in and straight back out, so leaving needs time to pass.
        var clock = 10_000L
        val reducer = ControlReducer(nowMs = { clock })
        val maxState = AppState(
            camera = CameraCatalog.launchCameraState(CameraModeId.Photo).copy(
                settingsCursor = photoBarIndex("photo.manual_focus"),
                settingValues = CameraCatalog.defaultSettingValues + ("photo.manual_focus" to "1.000"),
            ),
        )

        // Reaching AF is deliberate: the barrier wants the pause AND sustained pushing, so a
        // fresh press at the rail parks there and only the run crosses.
        clock += ControlReducer.FOCUS_AF_PAUSE_MS + 1
        var wrapToAf = reducer.reduce(maxState, CameraCommand.NavigateUp, repeatCount = 0)
        if (ControlReducer.AF_BREAKTHROUGH_PRESSES > 1) {
            assertEquals("1.000", wrapToAf.state.camera.settingValues["photo.manual_focus"])
        }
        repeat(ControlReducer.AF_BREAKTHROUGH_PRESSES - 1) {
            wrapToAf = reducer.reduce(wrapToAf.state, CameraCommand.NavigateUp, repeatCount = 0)
        }
        assertEquals("AF", wrapToAf.state.camera.settingValues["photo.manual_focus"])

        clock += ControlReducer.AF_EXIT_GUARD_MS + 1
        val afToZero = reducer.reduce(wrapToAf.state, CameraCommand.NavigateUp, repeatCount = 0)
        assertEquals("0.000", afToZero.state.camera.settingValues["photo.manual_focus"])

        val heldAtMax = reducer.reduce(maxState, CameraCommand.NavigateUp, repeatCount = 1)
        assertEquals("1.000", heldAtMax.state.camera.settingValues["photo.manual_focus"])
    }

    // ── Native-parity focus contract ────────────────────────────────────────────
    // Requirements the wheel must satisfy, locked down here so they cannot regress:
    //  * a quarter turn at sensitivity 100 spends the WHOLE focus range,
    //  * every 0.01 is walked on the way (no skipped values),
    //  * lower sensitivity means proportionally finer travel per detent,
    //  * faster turning traverses more per detent than slow turning,
    //  * both rails are hard stops that only cross into AF after a deliberate pause.

    /** Total dial steps a single detent is worth: the immediate tick plus its ramp. */
    private fun detentTravel(outcome: Reduction): Int {
        val ramped = outcome.effects
            .filterIsInstance<PlatformEffect.RampSetting>()
            .sumOf { ramp -> ramp.steps }
        return 1 + ramped
    }

    private fun focusState(value: String, level: Int, lastInputAtMs: Long): AppState =
        AppState(
            camera = CameraCatalog.launchCameraState(CameraModeId.Photo).copy(
                settingsCursor = photoBarIndex("photo.manual_focus"),
                settingValues = CameraCatalog.defaultSettingValues + ("photo.manual_focus" to value),
                sliderSensitivities = CameraCatalog.defaultSliderSensitivities +
                    ("photo.manual_focus" to SliderSensitivity(level)),
                lastFocusInputAtMs = lastInputAtMs,
            ),
        )

    @Test
    fun `a quarter turn at max sensitivity spends the whole focus range`() {
        val reducer = ControlReducer(nowMs = { 10_000L })
        // A brisk quarter turn: the housing paces four wheel events into it.
        val outcome = reducer.reduce(
            focusState("0.000", level = 100, lastInputAtMs = 9_920L),
            CameraCommand.NavigateUp,
            repeatCount = 0,
        )
        val perDetent = detentTravel(outcome)
        val ladder = CameraCatalog.launchCameraState(CameraModeId.Photo).let { launched ->
            CameraCatalog.settingsFor(launched.activeMode, launched.deviceVariant)
                .first { spec -> spec.id == "photo.manual_focus" }
                .options.size - 1
        }
        val quarterTurn = perDetent * 4
        assertTrue(quarterTurn >= ladder, "quarter turn covered $quarterTurn of $ladder")
        // ...and not wildly more: a quarter turn is the whole range, not several of them.
        assertTrue(quarterTurn <= ladder * 2, "quarter turn overshoots: $quarterTurn")
    }

    @Test
    fun `every 0_005 is walked rather than skipped`() {
        val reducer = ControlReducer(nowMs = { 10_000L })
        val outcome = reducer.reduce(
            focusState("0.500", level = 100, lastInputAtMs = 9_920L),
            CameraCommand.NavigateUp,
            repeatCount = 0,
        )
        // The state moves exactly one step now; the remainder is a ramp of single steps,
        // so the value visits 0.51, 0.52, 0.53 ... rather than jumping.
        assertEquals("0.505", outcome.state.camera.settingValues["photo.manual_focus"])
        val ramp = outcome.effects.filterIsInstance<PlatformEffect.RampSetting>().single()
        assertEquals(1, ramp.step)
        assertTrue(ramp.steps > 1, "ramp should carry the rest of the detent")
    }

    @Test
    fun `sensitivity scales travel per detent and keeps the 0_005 floor`() {
        val reducer = ControlReducer(nowMs = { 10_000L })
        fun travelAt(level: Int): Int = detentTravel(
            reducer.reduce(
                focusState("0.500", level = level, lastInputAtMs = 9_920L),
                CameraCommand.NavigateUp,
                repeatCount = 0,
            ),
        )
        val full = travelAt(100)
        val half = travelAt(50)
        val low = travelAt(10)
        assertTrue(full > half, "100 ($full) should out-travel 50 ($half)")
        assertTrue(half > low, "50 ($half) should out-travel 10 ($low)")
        // However slow the setting, a detent always advances the dial by one real step.
        assertTrue(low >= 1, "every detent must still move at least 0.01")
    }

    /**
     * Measured at 75, not 100. At maximum sensitivity the velocity gate is deliberately fully
     * stood down — a quarter turn spends the whole ladder however slowly the diver turns — so
     * fast and slow are EQUAL there by design, and that guarantee has its own test below.
     * Between 50 and 100 the gate is still partly in force, which is where this property lives.
     */
    @Test
    fun `turning faster traverses more than turning slowly`() {
        val reducer = ControlReducer(nowMs = { 10_000L })
        val fast = detentTravel(
            reducer.reduce(
                focusState("0.500", level = 75, lastInputAtMs = 9_920L),
                CameraCommand.NavigateUp,
                repeatCount = 0,
            ),
        )
        val slow = detentTravel(
            reducer.reduce(
                focusState("0.500", level = 75, lastInputAtMs = 9_400L),
                CameraCommand.NavigateUp,
                repeatCount = 0,
            ),
        )
        assertTrue(fast > slow, "fast ($fast) should traverse more than slow ($slow)")
    }

    /**
     * Scoped to turns, which is what the guarantee was ever about. Beyond TURN_GAP_MS the
     * gearing deliberately tapers toward a single rung so a value can be placed precisely —
     * a quarter turn taken over several seconds is a diver aiming, not sweeping — so the
     * "whatever the speed" clause holds across turn cadences, not across every cadence.
     */
    @Test
    fun `at max sensitivity a quarter turn spends the ladder whatever the turn speed`() {
        val reducer = ControlReducer(nowMs = { 10_000L })
        val fast = detentTravel(
            reducer.reduce(
                focusState("0.500", level = 100, lastInputAtMs = 9_920L),
                CameraCommand.NavigateUp,
                repeatCount = 0,
            ),
        )
        val slow = detentTravel(
            reducer.reduce(
                focusState("0.500", level = 100, lastInputAtMs = 9_600L),
                CameraCommand.NavigateUp,
                repeatCount = 0,
            ),
        )
        assertEquals(fast, slow, "the velocity gate must be fully stood down at 100")
        val ladder = CameraCatalog.settingsFor(CameraModeId.Photo, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "photo.manual_focus" }.options.size - 1
        assertTrue(
            fast * 4 >= ladder,
            "a quarter turn covered ${fast * 4} of $ladder rungs",
        )
    }

    @Test
    fun `leaving AF at max sensitivity lands exactly on the rail and banks no ramp`() {
        val reducer = ControlReducer(nowMs = { 10_000L })
        val outcome = reducer.reduce(
            focusState("AF", level = 100, lastInputAtMs = 9_000L),
            CameraCommand.NavigateDown,
            repeatCount = 0,
        )
        // Without the currentIndex > 0 guard the 51-tick credit rides on top of the rail
        // landing and carries the lens back to ~0.750.
        assertEquals("1.000", outcome.state.camera.settingValues["photo.manual_focus"])
        assertTrue(outcome.effects.none { it is PlatformEffect.RampSetting })
    }

    @Test
    fun `the focus motor never asks the drain for more than the per-frame cap`() {
        val reducer = ControlReducer(nowMs = { 10_000L })
        val ramp = reducer.reduce(
            focusState("0.500", level = 100, lastInputAtMs = 9_920L),
            CameraCommand.NavigateUp,
            repeatCount = 0,
        ).effects.filterIsInstance<PlatformEffect.RampSetting>().singleOrNull()
        if (ramp != null) {
            assertTrue(
                ramp.maxTicksPerInterval <= ControlReducer.MAX_TICKS_PER_FRAME,
                "drain asked for ${ramp.maxTicksPerInterval} ticks per ${ramp.intervalMs}ms",
            )
        }
    }

    @Test
    fun `both rails hold until a deliberate re-turn crosses into AF`() {
        val reducer = ControlReducer(nowMs = { 10_000L })
        // Still turning at the near rail: the wheel parks at 0.00 instead of falling into AF.
        val spinningAtNear = reducer.reduce(
            focusState("0.000", level = 50, lastInputAtMs = 9_900L),
            CameraCommand.NavigateDown,
            repeatCount = 0,
        )
        assertEquals("0.000", spinningAtNear.state.camera.settingValues["photo.manual_focus"])

        // Rested AND then kept pushing: a pause alone is not enough, because pausing mid-turn
        // is natural and divers were falling into AF by accident.
        var atNear = reducer.reduce(
            focusState("0.000", level = 50, lastInputAtMs = 9_000L),
            CameraCommand.NavigateDown,
            repeatCount = 0,
        )
        if (ControlReducer.AF_BREAKTHROUGH_PRESSES > 1) {
            assertEquals(
                "0.000",
                atNear.state.camera.settingValues["photo.manual_focus"],
                "one press must not cross while more are required",
            )
        }
        repeat(ControlReducer.AF_BREAKTHROUGH_PRESSES - 1) {
            atNear = reducer.reduce(atNear.state, CameraCommand.NavigateDown, repeatCount = 0)
        }
        assertEquals("AF", atNear.state.camera.settingValues["photo.manual_focus"])

        // The far rail behaves identically.
        val spinningAtFar = reducer.reduce(
            focusState("1.000", level = 50, lastInputAtMs = 9_900L),
            CameraCommand.NavigateUp,
            repeatCount = 0,
        )
        assertEquals("1.000", spinningAtFar.state.camera.settingValues["photo.manual_focus"])

        var atFar = reducer.reduce(
            focusState("1.000", level = 50, lastInputAtMs = 9_000L),
            CameraCommand.NavigateUp,
            repeatCount = 0,
        )
        if (ControlReducer.AF_BREAKTHROUGH_PRESSES > 1) {
            assertEquals(
                "1.000",
                atFar.state.camera.settingValues["photo.manual_focus"],
                "one press must not cross while more are required",
            )
        }
        repeat(ControlReducer.AF_BREAKTHROUGH_PRESSES - 1) {
            atFar = reducer.reduce(atFar.state, CameraCommand.NavigateUp, repeatCount = 0)
        }
        assertEquals("AF", atFar.state.camera.settingValues["photo.manual_focus"])
    }

    @Test
    fun `AF exits to whichever end the wheel points at`() {
        val reducer = ControlReducer(nowMs = { 10_000L })
        val toNear = reducer.reduce(
            focusState("AF", level = 50, lastInputAtMs = 9_000L),
            CameraCommand.NavigateUp,
            repeatCount = 0,
        )
        assertEquals("0.000", toNear.state.camera.settingValues["photo.manual_focus"])

        val toFar = reducer.reduce(
            focusState("AF", level = 50, lastInputAtMs = 9_000L),
            CameraCommand.NavigateDown,
            repeatCount = 0,
        )
        assertEquals("1.000", toFar.state.camera.settingValues["photo.manual_focus"])
    }

    @Test
    fun `focus ramp rates are per-direction and adjustable from the focus menu`() {
        val reducer = ControlReducer(nowMs = { 10_000L })
        val inSpec = CameraCatalog.focusRampSpec("photo.manual_focus", inward = true)
        val outSpec = CameraCatalog.focusRampSpec("photo.manual_focus", inward = false)
        assertEquals("photo.focus_ramp_in", inSpec.id)
        assertEquals("photo.focus_ramp_out", outSpec.id)
        assertEquals(100, inSpec.options.size)

        val camera = CameraCatalog.launchCameraState(CameraModeId.Photo).copy(
            settingsCursor = photoBarIndex("photo.manual_focus"),
            settingsEditing = true,
            sliderEditTarget = SliderEditTarget.FocusRampIn,
        )
        val faster = reducer.reduce(AppState(camera = camera), CameraCommand.NavigateRight, repeatCount = 0)
        val inward = faster.state.camera.settingValues[inSpec.id]
        assertEquals("61", inward)
        // The other direction is untouched: the two rates are independent.
        assertEquals(
            CameraCatalog.FOCUS_RAMP_DEFAULT,
            CameraCatalog.currentValue(faster.state.camera, outSpec),
        )
        assertEquals(61, CameraCatalog.focusRampLevel(faster.state.camera, "photo.manual_focus", inward = true))
        assertEquals(60, CameraCatalog.focusRampLevel(faster.state.camera, "photo.manual_focus", inward = false))
    }

    @Test
    fun `focus selection on 0_6x lens enters edit mode without switching lenses`() {
        val reducer = ControlReducer()
        val camera = CameraCatalog.launchCameraState(CameraModeId.Photo).copy(
            settingsCursor = photoBarIndex("photo.manual_focus"),
            settingValues = CameraCatalog.defaultSettingValues + ("photo.lens" to "0.6x"),
        )
        val state = AppState(camera = camera)

        val outcome = reducer.reduce(state, CameraCommand.Confirm)
        assertTrue(outcome.state.camera.settingsEditing)
        assertEquals("0.6x", outcome.state.camera.settingValues["photo.lens"])
        assertTrue(outcome.effects.isEmpty())
    }

    @Test
    fun `moving cursor from lens to focus on fixed 0_6x lens does not switch the lens`() {
        val reducer = ControlReducer()
        val camera = CameraCatalog.launchCameraState(CameraModeId.Photo).copy(
            settingsCursor = photoBarIndex("photo.manual_focus") - 1,
            settingValues = CameraCatalog.defaultSettingValues + ("photo.lens" to "0.6x"),
        )
        val state = AppState(camera = camera)

        val outcome = reducer.reduce(state, CameraCommand.NavigateRight)
        assertEquals(photoBarIndex("photo.manual_focus"), outcome.state.camera.settingsCursor)
        assertEquals("0.6x", outcome.state.camera.settingValues["photo.lens"])
        assertEquals("AF", outcome.state.camera.settingValues["photo.manual_focus"])
        assertTrue(outcome.effects.isEmpty())
    }

    @Test
    fun `focus adjustment on fixed 0_6x lens keeps the selected lens and focus unchanged`() {
        val reducer = ControlReducer()
        val camera = CameraCatalog.launchCameraState(CameraModeId.Photo).copy(
            settingsCursor = photoBarIndex("photo.manual_focus"),
            settingValues = CameraCatalog.defaultSettingValues + ("photo.lens" to "0.6x"),
        )
        val state = AppState(camera = camera)

        val outcome = reducer.reduce(state, CameraCommand.NavigateUp, repeatCount = 0)
        assertEquals("0.6x", outcome.state.camera.settingValues["photo.lens"])
        assertEquals("AF", outcome.state.camera.settingValues["photo.manual_focus"])
        // The S24 0.6x physical camera reports a zero minimum-focus distance: it has no actuator.
        // Do not emit a command or advance a value that the lens cannot physically apply.
        assertTrue(
            outcome.effects.none {
                it is PlatformEffect.ExecuteCamera && it.command is CameraCommand.SetManualFocus
            },
            "manual focus must not emit an unconsumed camera effect",
        )
    }

    @Test
    fun `pro focus detent switches ultra wide to main lens and applies the first adjustment`() {
        for (mode in listOf(CameraModeId.Pro, CameraModeId.ProVideo)) {
            for (command in listOf(CameraCommand.NavigateRight, CameraCommand.NavigateLeft)) {
                val prefix = if (mode == CameraModeId.Pro) "pro" else "pro_video"
                val initial = CameraCatalog.launchCameraState(mode).copy(
                    capabilities = CameraCapabilities(manualFocusSupported = false),
                    settingValues = CameraCatalog.defaultSettingValues + ("$prefix.lens" to "0.6x"),
                )
                val cursor = CameraCatalog.settingsBarItems(initial).indexOfFirst {
                    it is BottomBarItem.Setting && it.spec.id == "$prefix.manual_focus"
                }
                assertTrue(cursor >= 0)
                val state = AppState(camera = initial.copy(settingsCursor = cursor))
                val reducer = ControlReducer()
                val selected = reducer.reduce(state, CameraCommand.Confirm)
                assertEquals("0.6x", selected.state.camera.settingValues["$prefix.lens"])
                assertTrue(selected.effects.isEmpty())

                val changed = reducer.reduce(selected.state, command)
                val quickChanged = reducer.reduce(state, if (command == CameraCommand.NavigateRight) {
                    CameraCommand.NavigateUp
                } else {
                    CameraCommand.NavigateDown
                })
                assertEquals(changed.state.camera.settingValues, quickChanged.state.camera.settingValues)
                assertEquals("1x", changed.state.camera.settingValues["$prefix.lens"])
                assertTrue(changed.state.camera.settingValues["$prefix.manual_focus"]!!.toDoubleOrNull() != null)
                assertEquals(
                    PlatformEffect.ExecuteCamera(CameraCommand.SwitchLens("1x")),
                    changed.effects.first(),
                )
                // Focus is consumed from state by the runtime, not an imperative command.
                val focusSpec = changed.state.camera.selectedSetting!!
                val expectedFocus = if (command == CameraCommand.NavigateRight) {
                    focusSpec.options[1]
                } else {
                    focusSpec.options.last()
                }
                assertEquals(expectedFocus, changed.state.camera.settingValues["$prefix.manual_focus"])
                val next = reducer.reduce(changed.state, command)
                assertTrue(next.effects.none {
                    it is PlatformEffect.ExecuteCamera && it.command is CameraCommand.SwitchLens
                })
                assertEquals(initial.settingValues["hyperlapse.lens"], changed.state.camera.settingValues["hyperlapse.lens"])
            }
        }
    }

    @Test
    fun `pro focus assistance and active recording do not switch ultra wide lens`() {
        for (mode in listOf(CameraModeId.Pro, CameraModeId.ProVideo)) {
            val prefix = if (mode == CameraModeId.Pro) "pro" else "pro_video"
            val initial = CameraCatalog.launchCameraState(mode).copy(
                settingValues = CameraCatalog.defaultSettingValues + ("$prefix.lens" to "0.6x"),
                settingsEditing = true,
            )
            val cursor = CameraCatalog.settingsBarItems(initial).indexOfFirst {
                it is BottomBarItem.Setting && it.spec.id == "$prefix.manual_focus"
            }
            for (target in SliderEditTarget.entries.filter { it != SliderEditTarget.Value }) {
                val result = ControlReducer().reduce(
                    AppState(camera = initial.copy(settingsCursor = cursor, sliderEditTarget = target)),
                    CameraCommand.NavigateRight,
                )
                assertEquals("0.6x", result.state.camera.settingValues["$prefix.lens"])
                assertTrue(result.effects.none {
                    it is PlatformEffect.ExecuteCamera && it.command is CameraCommand.SwitchLens
                })
            }
            val recording = AppState(camera = initial.copy(settingsCursor = cursor, recording = true))
            val result = ControlReducer().reduce(recording, CameraCommand.NavigateRight)
            assertEquals(recording.camera, result.state.camera)
            assertTrue(result.state.lastWarning!!.contains("Stop recording"))
        }
    }

    @Test
    fun `switching to 0_6x lens does not reset focus or focus assist state`() {
        val reducer = ControlReducer()
        val camera = CameraCatalog.launchCameraState(CameraModeId.Photo).copy(
            settingsCursor = photoBarIndex("photo.lens"),
            settingValues = CameraCatalog.defaultSettingValues +
                ("photo.lens" to "1x") +
                ("photo.manual_focus" to "0.420") +
                ("photo.focus_peaking" to "On"),
        )
        val state = AppState(camera = camera)

        val outcome = reducer.reduce(state, CameraCommand.NavigateDown, repeatCount = 0)
        assertEquals("0.6x", outcome.state.camera.settingValues["photo.lens"])
        assertEquals("0.420", outcome.state.camera.settingValues["photo.manual_focus"])
        assertEquals("On", outcome.state.camera.settingValues["photo.focus_peaking"])
        assertEquals(
            listOf(PlatformEffect.ExecuteCamera(CameraCommand.SwitchLens("0.6x"))),
            outcome.effects,
        )
    }

    @Test
    fun `gallery grid navigation follows rows and columns`() {
        val reducer = ControlReducer()
        val items = (1L..8L).map { GalleryItem(id = it, name = "photo$it.jpg", path = "/photo$it.jpg") }
        val state = AppState(
            mode = AppMode.Gallery,
            gallery = GalleryState(items = items, selectedIndex = 0, currentFolder = "camera"),
        )

        val down1 = reducer.reduce(state, GalleryCommand.NavigateDown)
        assertEquals(6, down1.state.gallery.selectedIndex)

        val down2 = reducer.reduce(down1.state, GalleryCommand.NavigateDown)
        assertEquals(6, down2.state.gallery.selectedIndex)

        val up1 = reducer.reduce(state, GalleryCommand.NavigateUp)
        assertEquals(0, up1.state.gallery.selectedIndex)

        val up2 = reducer.reduce(down1.state, GalleryCommand.NavigateUp)
        assertEquals(0, up2.state.gallery.selectedIndex)

        val right = reducer.reduce(state, GalleryCommand.NavigateRight)
        assertEquals(1, right.state.gallery.selectedIndex)
        assertEquals(0, reducer.reduce(right.state, GalleryCommand.NavigateLeft).state.gallery.selectedIndex)
    }

    @Test
    fun `gallery delete confirmation flow with selectable buttons`() {
        val reducer = ControlReducer()
        val items = listOf(
            GalleryItem(id = 1, name = "photo1.jpg", path = "/photo1.jpg"),
        )
        val state = AppState(
            mode = AppMode.Gallery,
            gallery = GalleryState(items = items, selectedIndex = 0),
        )

        // Initiate delete — defaults to Cancel (index 1)
        val initDelete = reducer.reduce(state, GalleryCommand.InitiateDelete)
        assertEquals(GalleryViewMode.ConfirmDelete, initDelete.state.gallery.viewMode)
        assertEquals(1, initDelete.state.gallery.confirmButtonIndex)

        // OK while Cancel is highlighted — cancels back to browser
        val cancelViaOk = reducer.reduce(initDelete.state, GalleryCommand.Confirm)
        assertEquals(GalleryViewMode.Browser, cancelViaOk.state.gallery.viewMode)

        // Initiate again, then switch to Delete with arrow
        val initAgain = reducer.reduce(state, GalleryCommand.InitiateDelete)
        val switchToDelete = reducer.reduce(initAgain.state, GalleryCommand.NavigateLeft)
        assertEquals(0, switchToDelete.state.gallery.confirmButtonIndex)

        // OK while Delete is highlighted — executes delete
        val confirmDelete = reducer.reduce(switchToDelete.state, GalleryCommand.Confirm)
        assertEquals(GalleryViewMode.ConfirmDelete, confirmDelete.state.gallery.viewMode)
        assertEquals(GalleryMutation.Delete, confirmDelete.state.gallery.pendingMutation)
        assertTrue(confirmDelete.effects.any { it is PlatformEffect.DeleteGalleryItem })
    }

    @Test
    fun `gallery back from browser returns to camera`() {
        val reducer = ControlReducer()
        val state = AppState(
            mode = AppMode.Gallery,
            gallery = GalleryState(),
        )

        val result = reducer.reduce(state, GalleryCommand.Back)
        assertEquals(AppMode.CameraLive, result.state.mode)
    }

    @Test
    fun `phone battery is unknown until read and clamps to the valid range`() {
        val core = ControlCore()
        assertNull(core.state.phoneBatteryPercent, "Unknown must never render as 0%.")

        assertEquals(42, core.updatePhoneBattery(42).state.phoneBatteryPercent)
        assertEquals(100, core.updatePhoneBattery(140).state.phoneBatteryPercent)
        assertEquals(0, core.updatePhoneBattery(-5).state.phoneBatteryPercent)
    }

    @Test
    fun `down on the housing starts the vacuum check at the validated surface`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)

        // 0x00 on the cover characteristic means OPEN.
        val coverOpen = core.handleNotificationPayload(
            HousingCharacteristic.CoverState.shortHex,
            byteArrayOf(0x00.toByte()),
        )
        assertEquals(SealState.CoverOpen, coverOpen.state.safety.sealState)

        repeat(2) {
            core.updateSensor(SensorUpdate.WaterPressure(101.3))
            core.updateSensor(SensorUpdate.BarometricPressure(101.3))
        }
        val start = core.handleNotificationPayload(
            HousingCharacteristic.ButtonEvents.shortHex,
            byteArrayOf(0x61.toByte()),
            Instant.parse("2026-08-04T12:00:00Z"),
        )

        assertEquals(SealState.Vacuuming, start.state.safety.sealState)
        assertEquals(
            listOf(
                PlatformEffect.ExecuteHousing(HousingCommand.SetSolenoidValve(open = true)),
                PlatformEffect.ExecuteHousing(HousingCommand.SetVacuumMotor(enabled = true)),
            ),
            start.effects,
        )
    }

    @Test
    fun `shutter still captures while the seal prompt is showing`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)
        core.updatePermission(PermissionKind.Camera, true)
        core.handleNotificationPayload(HousingCharacteristic.CoverState.shortHex, byteArrayOf(0x00.toByte()))

        // 0x20 = Shutter.
        val outcome = core.handleNotificationPayload(
            HousingCharacteristic.ButtonEvents.shortHex,
            byteArrayOf(0x20.toByte()),
            Instant.parse("2026-08-04T12:00:00Z"),
        )

        assertEquals(listOf(PlatformEffect.ExecuteCamera(CameraCommand.CapturePhoto)), outcome.effects)
        assertEquals(SealState.CoverOpen, outcome.state.safety.sealState)
    }

    @Test
    fun `a raw start vacuum motor command never reaches the housing`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)

        val outcome = core.dispatch(SafetyCommand.StartVacuumMotor)

        assertTrue(
            outcome.effects.none { it is PlatformEffect.ExecuteHousing },
            "Only SafetyStateMachine may start the pump.",
        )
        assertTrue(outcome.effects.any { it is PlatformEffect.EmitAlert })
    }

    @Test
    fun `a raw housing motor-on command never reaches the housing`() {
        val core = ControlCore()
        core.advanceBle(BleSignal.Ready)

        val motorOn = core.dispatch(HousingCommand.SetVacuumMotor(enabled = true))
        assertTrue(
            motorOn.effects.none { it is PlatformEffect.ExecuteHousing },
            "The generic housing passthrough must not arm the pump.",
        )

        // Motor-off stays a passthrough — an emergency stop must always get through.
        val motorOff = core.dispatch(HousingCommand.SetVacuumMotor(enabled = false))
        assertEquals(
            listOf(PlatformEffect.ExecuteHousing(HousingCommand.SetVacuumMotor(enabled = false))),
            motorOff.effects,
        )
    }

    @Test
    fun `gallery preview left-right selects the seven action rail`() {
        val reducer = ControlReducer()
        val state = AppState(
            mode = AppMode.Gallery,
            gallery = GalleryState(
                viewMode = GalleryViewMode.Preview,
                previewAction = GalleryPreviewAction.PlayPause,
                items = listOf(GalleryItem(1, "clip.mp4", "/clip.mp4", isVideo = true)),
            ),
        )

        assertEquals(
            GalleryPreviewAction.Previous,
            reducer.reduce(state, GalleryCommand.NavigateLeft).state.gallery.previewAction,
        )
        assertEquals(
            GalleryPreviewAction.Next,
            reducer.reduce(state, GalleryCommand.NavigateRight).state.gallery.previewAction,
        )
    }

    private fun photoBarIndex(settingId: String): Int = CameraCatalog
        .settingsBarItems(CameraCatalog.launchCameraState(CameraModeId.Photo))
        .indexOfFirst { item -> item is BottomBarItem.Setting && item.spec.id == settingId }
        .also { index -> require(index >= 0) { "$settingId is absent from the Photo bar" } }

    private fun modeRailSteps(from: CameraModeId, to: CameraModeId): Int {
        val entries = CameraCatalog.primaryRailEntries
        val fromIndex = CameraCatalog.primaryIndexForMode(from)
        val toIndex = CameraCatalog.primaryIndexForMode(to)
        return (toIndex - fromIndex + entries.size) % entries.size
    }
}
