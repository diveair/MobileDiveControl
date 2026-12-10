package com.mobiledivecontrol.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SlowMotionSettingsTest {
    @Test
    fun `housing FPS control uses the same resolution and rate as the recorder`() {
        for (uhdRates in listOf(listOf(60), listOf(60, 120))) {
            val rates = mapOf("FHD" to listOf(120, 240), "UHD 4K" to uhdRates)
            val caps = CameraCapabilities(galaxyS24VideoModes = true, videoCaptureLens = "1x",
                videoFrameRatesByResolution = rates)
            for ((resolution, allowed) in rates) {
                for (saved in listOf(60, 120, 240)) {
                    val base = camera(saved)
                    val state = base.copy(capabilities = caps, settingValues = base.settingValues +
                        mapOf("slow_motion.resolution" to resolution, "slow_motion.playback_fps" to "30fps"))
                    val bar = CameraCatalog.settingsBarItems(state)
                    val index = bar.indexOfFirst { it is BottomBarItem.Setting && it.spec.id == "slow_motion.frame_rate" }
                    val control = requireNotNull(state.copy(settingsCursor = index).selectedSetting)
                    val recorder = CameraCatalog.settingsFor(state).single { it.id == "slow_motion.frame_rate" }
                    assertEquals(allowed.map { "${it}fps" }, control.options)
                    assertEquals(recorder.options, control.options)
                    assertEquals(CameraCatalog.currentValue(state, recorder), CameraCatalog.currentValue(state, control))
                    if (saved in allowed) assertEquals("${saved}fps", CameraCatalog.currentValue(state, control))
                }
            }
        }
    }

    @Test
    fun `a new slow motion capture rate restores the 30 fps playback default`() {
        val reducer = ControlReducer()
        val initial = CameraCatalog.launchCameraState(CameraModeId.SlowMotion).let {
            it.copy(settingValues = it.settingValues + ("slow_motion.playback_fps" to CameraCatalog.MATCH_CAPTURE))
        }
        val fpsIndex = CameraCatalog.settingsBarItems(initial)
            .indexOfFirst { it is BottomBarItem.Setting && it.spec.id == "slow_motion.frame_rate" }
        assertTrue(fpsIndex >= 0)
        val camera = initial.copy(focusedZone = CameraUiZone.SettingsPanel, settingsCursor = fpsIndex)
        val down = reducer.reduce(AppState(camera = camera), CameraCommand.NavigateDown).state.camera
        assertEquals("48fps", down.settingValues["slow_motion.frame_rate"])
        assertEquals(CameraCatalog.SLOW_MOTION_PLAYBACK_DEFAULT, down.settingValues["slow_motion.playback_fps"])
    }

    @Test
    fun `a late high speed profile preserves the playback rate selected for review`() {
        val initial = CameraCatalog.launchCameraState(CameraModeId.SlowMotion)
        val requested = initial.copy(
            settingValues = initial.settingValues + mapOf(
                "slow_motion.resolution" to "FHD",
                "slow_motion.frame_rate" to "60fps",
                "slow_motion.playback_fps" to "30fps",
            ),
        )
        val caps = CameraCapabilities(
            galaxyS24VideoModes = true,
            videoCaptureLens = "1x",
            videoFrameRatesByResolution = mapOf("FHD" to listOf(120, 240)),
        )
        val state = CameraCatalog.resnapToClippedLadders(requested.copy(capabilities = caps))
        assertEquals("120fps", state.settingValues["slow_motion.frame_rate"])
        assertEquals("30fps", state.settingValues["slow_motion.playback_fps"])
    }

    @Test
    fun `slow motion camera limits never rewrite another modes saved settings`() {
        val original = camera(240).let { it.copy(settingValues = it.settingValues + mapOf(
            "pro.exposure_value" to "+4.0",
            "pro_video.frame_rate" to CameraCatalog.proVideoFrameRateOption(240),
            "hyperlapse.resolution" to "UHD 4K",
            "slow_motion.exposure" to "+3.0",
        ), capabilities = CameraCapabilities(evMin = -1.0, evMax = 1.0,
            availableVideoFrameRates = listOf(60, 120), availableVideoResolutions = listOf("FHD"),
            videoFrameRatesByResolution = mapOf("FHD" to listOf(60, 120)))) }
        val snapped = CameraCatalog.resnapToClippedLadders(original)
        assertEquals(original.settingValues.filterKeys { !it.startsWith("slow_motion.") },
            snapped.settingValues.filterKeys { !it.startsWith("slow_motion.") })
        assertEquals("120fps", snapped.settingValues["slow_motion.frame_rate"])
        assertEquals("+1.0", snapped.settingValues["slow_motion.exposure"])
    }

    private fun camera(fps: Int) = CameraCatalog.launchCameraState(CameraModeId.SlowMotion).let {
        it.copy(settingValues = it.settingValues + mapOf(
            "slow_motion.frame_rate" to "${fps}fps", "slow_motion.focus_mode" to "Single AF"))
    }

    @Test
    fun `camera without a flash cannot retain a stale torch selection`() {
        val camera = camera(120).let { it.copy(capabilities = CameraCapabilities(torchSupported = false),
            settingValues = it.settingValues + ("slow_motion.flash" to "Torch")) }
        val flash = CameraCatalog.settingsFor(camera).first { it.id == "slow_motion.flash" }
        assertEquals(listOf("Off"), flash.options)
        assertEquals("Off", CameraCatalog.currentValue(camera, flash))
    }

    @Test
    fun `high speed sessions cannot advertise single AF even with an older saved selection`() {
        // 100 fps records a constrained 120 fps source, where Camera2 forces continuous video AF.
        for (fps in listOf(100, 120, 240)) {
            val camera = camera(fps)
            val focus = CameraCatalog.settingsFor(camera).first { it.id == "slow_motion.focus_mode" }
            assertEquals(listOf("Continuous AF"), focus.options)
            assertEquals("Continuous AF", CameraCatalog.currentValue(camera, focus))
            assertEquals("100/120/240 fps capture uses continuous autofocus required by the camera.", focus.note)
        }
        for (fps in listOf(48, 60)) {
            val camera = camera(fps)
            val focus = CameraCatalog.settingsFor(camera).first { it.id == "slow_motion.focus_mode" }
            assertTrue("Single AF" in focus.options)
            assertEquals("Single AF", CameraCatalog.currentValue(camera, focus))
        }
    }

    @Test
    fun `playback offers match capture and only rates at or below the capture rate`() {
        val all = listOf(CameraCatalog.MATCH_CAPTURE, "23.976fps", "24fps", "25fps", "29.97fps", "30fps",
            "48fps", "50fps", "60fps", "100fps", "120fps", "240fps")
        val expected = mapOf(
            24 to all.take(3),
            30 to all.take(6),
            48 to all.take(7),
            60 to all.take(9),
            100 to all.take(10),
            240 to all,
        )
        for ((fps, options) in expected) {
            val camera = camera(fps)
            val playback = CameraCatalog.settingsFor(camera).first { it.id == "slow_motion.playback_fps" }
            assertEquals(options, playback.options)
            val default = if ("30fps" in options) "30fps" else CameraCatalog.MATCH_CAPTURE
            assertEquals(default, playback.defaultValue)
        }
        // The 30 fps default at a 24 fps capture now reads Match capture: the same 24 fps file as before.
        val slow = camera(24).let { it.copy(settingValues = it.settingValues + ("slow_motion.playback_fps" to "30fps")) }
        val playback = CameraCatalog.settingsFor(slow).first { it.id == "slow_motion.playback_fps" }
        val shown = CameraCatalog.currentValue(slow, playback)
        assertEquals(CameraCatalog.MATCH_CAPTURE, shown)
        assertEquals(CameraCatalog.effectivePlaybackFps(CameraModeId.SlowMotion, "30fps", 24),
            CameraCatalog.effectivePlaybackFps(CameraModeId.SlowMotion, shown, 24))
    }

    @Test
    fun `48 and 100 fps saves are silent so audio recording is unavailable there`() {
        for (fps in listOf(24, 30, 48, 60, 100, 120, 240)) {
            val camera = camera(fps).let { it.copy(settingValues = it.settingValues + ("slow_motion.audio_recording" to "On")) }
            val audio = CameraCatalog.settingsFor(camera).first { it.id == "slow_motion.audio_recording" }
            if (fps == 48 || fps == 100) {
                assertEquals(listOf("Off"), audio.options)
                assertEquals(CameraFeatureStatus.Unavailable, audio.status)
                assertEquals("Off", CameraCatalog.currentValue(camera, audio))
            } else {
                assertTrue("On" in audio.options)
                assertEquals("On", CameraCatalog.currentValue(camera, audio))
            }
        }
    }

    @Test
    fun `a capability resnap keeps playback and audio choices a capture rate does not offer`() {
        val saved = camera(48).let { it.copy(settingValues = it.settingValues + mapOf(
            "slow_motion.playback_fps" to "50fps", "slow_motion.audio_recording" to "On")) }
        val snapped = CameraCatalog.resnapToClippedLadders(saved)
        assertEquals("50fps", snapped.settingValues["slow_motion.playback_fps"])
        assertEquals("On", snapped.settingValues["slow_motion.audio_recording"])
        val at60 = snapped.copy(settingValues = snapped.settingValues + ("slow_motion.frame_rate" to "60fps"))
        val audio = CameraCatalog.settingsFor(at60).first { it.id == "slow_motion.audio_recording" }
        assertEquals("On", CameraCatalog.currentValue(at60, audio))
    }

    @Test
    fun `slow motion EV options respect the capture camera range`() {
        val camera = camera(120).copy(capabilities = CameraCapabilities(evMin = -1.0, evMax = 1.0))
        val ev = CameraCatalog.settingsFor(camera).first { it.id == "slow_motion.exposure" }
        assertTrue(ev.options.size > 1)
        assertTrue(ev.options.all { it == "Auto" || it.replace("+", "").toDouble() in -1.0..1.0 })
    }

    @Test
    fun `fixed focus lens has no ineffective AF choices`() {
        val camera = camera(60).copy(capabilities = CameraCapabilities(manualFocusSupported = false))
        val focus = CameraCatalog.settingsFor(camera).first { it.id == "slow_motion.focus_mode" }
        assertEquals(listOf("Fixed focus"), focus.options)
        assertEquals("Fixed focus", CameraCatalog.currentValue(camera, focus))
    }
}
