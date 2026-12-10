package com.mobiledivecontrol.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * At 100 fps and up only the frame-rate control changes the frame rate. Manual exposure, focus and
 * white balance are settable there on a phone whose camera honours them; what the session cannot
 * carry is withheld with a reason instead of being exchanged for a slower rate.
 */
class HighSpeedManualControlsTest {
    private val reducer = ControlReducer()
    private val caps = CameraCapabilities(
        availableVideoFrameRates = listOf(24, 30, 60, 120, 240),
        availableVideoResolutions = listOf("HD 720p", "FHD", "UHD 4K"),
        videoFrameRatesByResolution = mapOf(
            "HD 720p" to listOf(24, 30, 60, 120, 240),
            "FHD" to listOf(24, 30, 60, 120, 240),
            "UHD 4K" to listOf(24, 30, 60),
        ),
    )
    private val honoured = caps.copy(highSpeedManualControls = true)
    private val manual = listOf(".iso" to "Auto", ".shutter_speed" to "Auto", ".manual_focus" to "AF",
        ".white_balance" to CameraCatalog.WB_AUTO_CONTINUOUS)

    private fun camera(mode: CameraModeId, capabilities: CameraCapabilities, fps: String = "240fps",
        extra: Map<String, String> = emptyMap()): CameraState {
        val prefix = if (mode == CameraModeId.SlowMotion) "slow_motion" else "pro_video"
        return CameraCatalog.launchCameraState(mode).copy(
            capabilities = capabilities,
            detectedLenses = listOf("0.6x", "1x", "3x", "front"),
            settingValues = CameraCatalog.defaultSettingValues + ("$prefix.resolution" to "FHD") +
                ("$prefix.frame_rate" to fps) + ("$prefix.lens" to "1x") + extra,
        )
    }

    private fun turnWheelOnChip(camera: CameraState, suffix: String): Reduction {
        val index = CameraCatalog.settingsBarItems(camera)
            .indexOfFirst { (it as? BottomBarItem.Setting)?.spec?.id?.endsWith(suffix) == true }
        assertTrue(index >= 0, "no bar chip for $suffix")
        val state = AppState(camera = camera.copy(settingsCursor = index, focusedZone = CameraUiZone.SettingsPanel))
        return reducer.reduce(state, CameraCommand.ZoomIn)
    }

    @Test
    fun `manual focus is settable at a high speed rate before the camera has reported`() {
        // What the app holds at launch, and keeps if the camera's report fails.
        val launch = CameraCapabilities(enforceResolutionList = true, highSpeedManualControls = true)
        for (mode in listOf(CameraModeId.ProVideo, CameraModeId.SlowMotion)) {
            val prefix = if (mode == CameraModeId.SlowMotion) "slow_motion" else "pro_video"
            val start = camera(mode, launch)
            assertTrue(CameraCatalog.settingsFor(start).first { it.id == "$prefix.manual_focus" }.options.size > 1, "$mode")
            val after = turnWheelOnChip(start, ".manual_focus")
            assertNotEquals("AF", after.state.camera.settingValues["$prefix.manual_focus"], "$mode")
            assertEquals("240fps", after.state.camera.settingValues["$prefix.frame_rate"], "$mode")
            assertTrue(after.state.lastWarning?.contains("unavailable") != true, "$mode ${after.state.lastWarning}")
        }
    }

    @Test
    fun `manual chips keep a high speed rate where the phone honours them`() {
        for (mode in listOf(CameraModeId.ProVideo, CameraModeId.SlowMotion)) {
            val prefix = if (mode == CameraModeId.SlowMotion) "slow_motion" else "pro_video"
            for ((suffix, automatic) in manual) {
                val start = camera(mode, honoured)
                if (CameraCatalog.settingsFor(start).none { it.id == prefix + suffix }) continue
                val after = turnWheelOnChip(start, suffix).state
                assertNotEquals(automatic, after.camera.settingValues[prefix + suffix], "$mode $suffix")
                assertEquals("240fps", after.camera.settingValues["$prefix.frame_rate"], "$mode $suffix")
            }
        }
    }

    @Test
    fun `the options list offers manual controls at a high speed rate where the phone honours them`() {
        val specs = CameraCatalog.settingsFor(camera(CameraModeId.ProVideo, honoured))
        for ((suffix, _) in manual) {
            val spec = specs.single { it.id == "pro_video$suffix" }
            assertNotEquals(CameraFeatureStatus.Unavailable, spec.status, suffix)
            assertTrue(spec.options.size > 1, suffix)
        }
        // What the session cannot carry stays withheld on every phone.
        for (suffix in listOf(".focus_peaking", ".exposure_display", ".log", ".hdr", ".video_stabilization")) {
            val spec = specs.single { it.id == "pro_video$suffix" }
            assertEquals(CameraFeatureStatus.Unavailable, spec.status, suffix)
            assertEquals(listOf("Off"), spec.options, suffix)
        }
    }

    @Test
    fun `a phone that does not honour them refuses manual chips and keeps the rate`() {
        for ((suffix, automatic) in manual) {
            val result = turnWheelOnChip(camera(CameraModeId.ProVideo, caps), suffix)
            assertEquals(automatic, result.state.camera.settingValues["pro_video$suffix"], suffix)
            assertEquals("240fps", result.state.camera.settingValues["pro_video.frame_rate"], suffix)
            assertTrue(assertNotNull(result.state.lastWarning, suffix).contains("unavailable"), suffix)
        }
    }

    @Test
    fun `nothing but the frame rate control leaves a high speed rate`() {
        for (capabilities in listOf(caps, honoured)) {
            val start = camera(CameraModeId.ProVideo, capabilities).copy(showMoreSettings = true)
            val options = CameraCatalog.optionsMenuSettings(start)
            // Focus peaking has no row here: the focus slider's assist target switches it.
            for (suffix in listOf(".log", ".hdr", ".video_stabilization", ".exposure_display")) {
                val index = options.indexOfFirst { it.id == "pro_video$suffix" }
                assertTrue(index >= 0, "no options row for $suffix")
                val after = reducer.reduce(AppState(camera = start), CameraCommand.AdjustOptionsItem(index, +1)).state
                assertEquals(start.settingValues["pro_video$suffix"], after.camera.settingValues["pro_video$suffix"], suffix)
                assertEquals("Off", CameraCatalog.currentValue(after.camera, options[index]), suffix)
                assertEquals("240fps", after.camera.settingValues["pro_video.frame_rate"], suffix)
                assertTrue(assertNotNull(after.lastWarning, suffix).contains("unavailable"), suffix)
            }
            val fpsIndex = options.indexOfFirst { it.id == "pro_video.frame_rate" }
            val slower = reducer.reduce(AppState(camera = start), CameraCommand.AdjustOptionsItem(fpsIndex, -1)).state
            assertEquals("120fps", slower.camera.settingValues["pro_video.frame_rate"])
        }
    }

    @Test
    fun `leaving the rate withdraws the note about a setting it withheld`() {
        val start = camera(CameraModeId.ProVideo, honoured).copy(showMoreSettings = true)
        val options = CameraCatalog.optionsMenuSettings(start)
        val refused = reducer.reduce(AppState(camera = start),
            CameraCommand.AdjustOptionsItem(options.indexOfFirst { it.id == "pro_video.log" }, +1)).state
        assertTrue(assertNotNull(refused.lastWarning).contains("unavailable"))
        // Another setting leaves the note alone; the frame-rate control withdraws it with the pipeline it described.
        val isoChip = CameraCatalog.settingsBarItems(start).indexOfFirst { (it as? BottomBarItem.Setting)?.spec?.id == "pro_video.iso" }
        assertTrue(isoChip >= 0)
        val onChip = reducer.reduce(refused.copy(camera = refused.camera.copy(showMoreSettings = false, settingsCursor = isoChip,
            focusedZone = CameraUiZone.SettingsPanel)), CameraCommand.ZoomIn).state
        assertNotEquals("Auto", onChip.camera.settingValues["pro_video.iso"])
        assertEquals(refused.lastWarning, onChip.lastWarning)
        val other = onChip.copy(camera = onChip.camera.copy(showMoreSettings = true))
        val slower = reducer.reduce(other, CameraCommand.AdjustOptionsItem(options.indexOfFirst { it.id == "pro_video.frame_rate" }, -1)).state
        assertEquals("120fps", slower.camera.settingValues["pro_video.frame_rate"])
        assertEquals(null, slower.lastWarning)
        // A note of another kind stays.
        val housing = reducer.reduce(other.copy(lastWarning = "HOUSING DISCONNECTED"),
            CameraCommand.AdjustOptionsItem(options.indexOfFirst { it.id == "pro_video.frame_rate" }, -1)).state
        assertEquals("HOUSING DISCONNECTED", housing.lastWarning)
    }

    @Test
    fun `choosing a high speed rate keeps manual values where the phone honours them`() {
        val start = camera(CameraModeId.ProVideo, honoured, fps = "60fps", extra = mapOf(
            "pro_video.iso" to "800", "pro_video.shutter_speed" to "1/60", "pro_video.manual_focus" to "0.500",
            "pro_video.white_balance" to "5000K", "pro_video.focus_peaking" to "On",
            "pro_video.exposure_display" to "False colour", "pro_video.hdr" to "On",
            "pro_video.video_stabilization" to "Standard")).copy(showMoreSettings = true)
        val fpsIndex = CameraCatalog.optionsMenuSettings(start).indexOfFirst { it.id == "pro_video.frame_rate" }
        val fast = reducer.reduce(AppState(camera = start), CameraCommand.AdjustOptionsItem(fpsIndex, +1)).state.camera
        assertEquals("120fps", fast.settingValues["pro_video.frame_rate"])
        assertEquals("800", fast.settingValues["pro_video.iso"])
        assertEquals("0.500", fast.settingValues["pro_video.manual_focus"])
        assertEquals("5000K", fast.settingValues["pro_video.white_balance"])
        // The shutter follows the frame period, as at any other rate change.
        assertEquals("1/125", fast.settingValues["pro_video.shutter_speed"])
        for (suffix in listOf(".focus_peaking", ".exposure_display", ".hdr", ".log", ".video_stabilization")) {
            assertEquals("Off", fast.settingValues["pro_video$suffix"], suffix)
        }
    }

    @Test
    fun `direct UHD at a high speed rate resets manual values on every phone`() {
        val direct = honoured.copy(verifiedDirectUhdRates = setOf(120), videoFrameRatesByResolution =
            honoured.videoFrameRatesByResolution + ("UHD 4K" to listOf(24, 30, 60, 120)))
        val start = camera(CameraModeId.ProVideo, direct, fps = "60fps", extra = mapOf(
            "pro_video.resolution" to "UHD 4K", "pro_video.iso" to "800", "pro_video.manual_focus" to "0.500",
            "pro_video.white_balance" to "5000K")).copy(showMoreSettings = true)
        val fpsIndex = CameraCatalog.optionsMenuSettings(start).indexOfFirst { it.id == "pro_video.frame_rate" }
        val fast = reducer.reduce(AppState(camera = start), CameraCommand.AdjustOptionsItem(fpsIndex, +1)).state.camera
        assertEquals("120fps", fast.settingValues["pro_video.frame_rate"])
        assertTrue(CameraCatalog.recordsHighSpeed(fast))
        for ((suffix, automatic) in manual) assertEquals(automatic, fast.settingValues["pro_video$suffix"], suffix)
    }

    @Test
    fun `colour filters and Auto Underwater stay out of a high speed session`() {
        for (mode in listOf(CameraModeId.ProVideo, CameraModeId.SlowMotion)) {
            val prefix = if (mode == CameraModeId.SlowMotion) "slow_motion" else "pro_video"
            val fast = CameraCatalog.settingsFor(camera(mode, honoured))
            val wb = fast.single { it.id == "$prefix.white_balance" }
            assertTrue(CameraCatalog.WB_AUTO_UNDERWATER !in wb.options, "$mode")
            assertTrue(CameraCatalog.WB_AUTO_CONTINUOUS in wb.options && "5000K" in wb.options, "$mode")
            fast.firstOrNull { it.id == "$prefix.filters" }?.let { filters ->
                assertEquals(CameraFeatureStatus.Unavailable, filters.status, "$mode")
                assertEquals(listOf("Off"), filters.options, "$mode")
            }
            val sixty = CameraCatalog.settingsFor(camera(mode, honoured, fps = "60fps"))
            assertTrue(CameraCatalog.WB_AUTO_UNDERWATER in sixty.single { it.id == "$prefix.white_balance" }.options, "$mode")
            sixty.firstOrNull { it.id == "$prefix.filters" }?.let { assertTrue(it.options.size > 1, "$mode") }
        }
    }

    @Test
    fun `the white balance chip never lands on Auto Underwater at a high speed rate`() {
        for (command in listOf(CameraCommand.ZoomIn, CameraCommand.ZoomOut)) {
            var camera = camera(CameraModeId.ProVideo, honoured)
            val index = CameraCatalog.settingsBarItems(camera)
                .indexOfFirst { (it as? BottomBarItem.Setting)?.spec?.id == "pro_video.white_balance" }
            assertTrue(index >= 0)
            val seen = mutableSetOf<String>()
            repeat(8) {
                camera = reducer.reduce(AppState(camera = camera.copy(settingsCursor = index,
                    focusedZone = CameraUiZone.SettingsPanel)), command).state.camera
                seen += camera.settingValues.getValue("pro_video.white_balance")
            }
            assertTrue(CameraCatalog.WB_AUTO_UNDERWATER !in seen, "$command $seen")
            assertTrue(seen.size > 1, "$command $seen")
            assertEquals("240fps", camera.settingValues["pro_video.frame_rate"])
        }
    }

    @Test
    fun `choosing a high speed rate hands Auto Underwater to the camera's own white balance`() {
        val start = camera(CameraModeId.ProVideo, honoured, fps = "60fps", extra = mapOf(
            "pro_video.white_balance" to CameraCatalog.WB_AUTO_UNDERWATER)).copy(showMoreSettings = true)
        val fpsIndex = CameraCatalog.optionsMenuSettings(start).indexOfFirst { it.id == "pro_video.frame_rate" }
        val fast = reducer.reduce(AppState(camera = start), CameraCommand.AdjustOptionsItem(fpsIndex, +1)).state.camera
        assertEquals("120fps", fast.settingValues["pro_video.frame_rate"])
        assertEquals(CameraCatalog.WB_AUTO_CONTINUOUS, fast.settingValues["pro_video.white_balance"])
    }

    @Test
    fun `the focus assist target says why it is unavailable at a high speed rate`() {
        val start = camera(CameraModeId.ProVideo, honoured, extra = mapOf("pro_video.manual_focus" to "0.500"))
        val index = CameraCatalog.settingsBarItems(start)
            .indexOfFirst { (it as? BottomBarItem.Setting)?.spec?.id == "pro_video.manual_focus" }
        assertTrue(index >= 0)
        val editing = start.copy(settingsCursor = index, focusedZone = CameraUiZone.SettingsPanel,
            settingsEditing = true, sliderEditTarget = SliderEditTarget.FocusAssist)
        val after = reducer.reduce(AppState(camera = editing), CameraCommand.ZoomIn).state
        assertTrue(assertNotNull(after.lastWarning).contains("unavailable"))
        assertEquals(start.settingValues["pro_video.focus_peaking"], after.camera.settingValues["pro_video.focus_peaking"])
        // At 60 fps the same press switches the assist.
        val sixty = camera(CameraModeId.ProVideo, honoured, fps = "60fps", extra = mapOf("pro_video.manual_focus" to "0.500"))
        val slow = reducer.reduce(AppState(camera = sixty.copy(settingsCursor = index, focusedZone = CameraUiZone.SettingsPanel,
            settingsEditing = true, sliderEditTarget = SliderEditTarget.FocusAssist)), CameraCommand.ZoomIn).state
        assertNotEquals(sixty.settingValues["pro_video.focus_peaking"], slow.camera.settingValues["pro_video.focus_peaking"])
    }

    @Test
    fun `a mode saved at a high speed rate opens at its lens ratio or above`() {
        fun enterSlowMotion(rate: String, zoom: Double): Double {
            val start = camera(CameraModeId.ProVideo, honoured, fps = "60fps", extra = mapOf(
                "slow_motion.resolution" to "FHD", "slow_motion.frame_rate" to rate, "slow_motion.lens" to "1x"))
                .copy(zoomFactor = zoom, focusedZone = CameraUiZone.LiveView)
            val next = reducer.reduce(AppState(camera = start), CameraCommand.NavigateDown).state.camera
            assertEquals(CameraModeId.SlowMotion, next.activeMode)
            return next.zoomFactor
        }
        assertEquals(1.0, enterSlowMotion("240fps", 0.7))
        assertEquals(2.5, enterSlowMotion("240fps", 2.5))
        assertEquals(0.7, enterSlowMotion("60fps", 0.7))
    }

    @Test
    fun `the zoom starts at the selected lens after launch and after a mode change`() {
        val lenses = listOf("0.6x", "1x", "3x", "front")
        val launched = CameraCatalog.launchCameraState(CameraModeId.ProVideo, detectedLenses = lenses,
            settingValues = CameraCatalog.defaultSettingValues + ("pro_video.lens" to "0.6x") +
                ("slow_motion.lens" to "3x") + ("pro_video.slider_assignment" to "Zoom"))
        assertEquals(0.6, launched.zoomFactor)
        val stepped = reducer.reduce(AppState(camera = launched.copy(focusedZone = CameraUiZone.LiveView)), CameraCommand.ZoomIn)
        assertEquals(0.7, stepped.state.camera.zoomFactor, 1e-9)

        val slowMotion = reducer.reduce(AppState(camera = launched.copy(focusedZone = CameraUiZone.LiveView)), CameraCommand.NavigateDown).state.camera
        assertEquals(CameraModeId.SlowMotion, slowMotion.activeMode)
        assertEquals(3.0, slowMotion.zoomFactor)
        assertEquals(1.0, CameraCatalog.launchCameraState(CameraModeId.ProVideo).zoomFactor)
    }

    @Test
    fun `zoom stops at the lens ratio at a high speed rate`() {
        val start = camera(CameraModeId.ProVideo, honoured, extra = mapOf("pro_video.slider_assignment" to "Zoom"))
            .copy(focusedZone = CameraUiZone.LiveView)
        val out = reducer.reduce(AppState(camera = start), CameraCommand.ZoomOut).state.camera
        assertEquals(1.0, out.zoomFactor)
        val sixty = camera(CameraModeId.ProVideo, honoured, fps = "60fps", extra = mapOf("pro_video.slider_assignment" to "Zoom"))
            .copy(focusedZone = CameraUiZone.LiveView)
        assertEquals(0.9, reducer.reduce(AppState(camera = sixty), CameraCommand.ZoomOut).state.camera.zoomFactor, 1e-9)
    }

    @Test
    fun `the zoom floor never passes the camera's highest ratio`() {
        val start = camera(CameraModeId.SlowMotion, honoured.copy(zoomMaxRatio = 2.0), extra = mapOf("slow_motion.lens" to "3x"))
        for (requested in listOf(0.5, 9.0)) {
            val zoom = reducer.reduce(AppState(camera = start), CameraCommand.SetZoom(requested)).state.camera.zoomFactor
            assertEquals(2.0, zoom)
        }
    }

    @Test
    fun `choosing a high speed rate lifts the zoom to the lens ratio`() {
        val start = camera(CameraModeId.ProVideo, honoured, fps = "60fps").copy(zoomFactor = 0.8, showMoreSettings = true)
        val fpsIndex = CameraCatalog.optionsMenuSettings(start).indexOfFirst { it.id == "pro_video.frame_rate" }
        val fast = reducer.reduce(AppState(camera = start), CameraCommand.AdjustOptionsItem(fpsIndex, +1)).state.camera
        assertEquals("120fps", fast.settingValues["pro_video.frame_rate"])
        assertEquals(1.0, fast.zoomFactor)
        val zoomed = reducer.reduce(AppState(camera = start.copy(zoomFactor = 2.5)),
            CameraCommand.AdjustOptionsItem(fpsIndex, +1)).state.camera
        assertEquals(2.5, zoomed.zoomFactor)
    }
}
