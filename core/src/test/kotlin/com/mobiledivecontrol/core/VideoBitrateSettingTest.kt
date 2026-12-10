package com.mobiledivecontrol.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoBitrateSettingTest {
    private val ladder = listOf("Auto", "8", "10", "15", "20", "30", "40", "50", "60", "80", "100", "120", "160")

    private fun bitrateSpec(camera: CameraState): CameraSettingSpec =
        CameraCatalog.settingsFor(camera).first { it.id.endsWith(".video_bitrate") }

    private fun camera(mode: CameraModeId, vararg values: Pair<String, String>, capabilities: CameraCapabilities? = null) =
        CameraCatalog.launchCameraState(mode).copy(
            settingValues = CameraCatalog.defaultSettingValues + values.toMap(),
            capabilities = capabilities,
        )

    @Test
    fun `every video mode offers an Auto-first file choice placed after its rate controls`() {
        val placement = mapOf(
            CameraModeId.Video to "video.playback_fps",
            CameraModeId.ProVideo to "pro_video.playback_fps",
            CameraModeId.SlowMotion to "slow_motion.playback_fps",
            CameraModeId.Hyperlapse to "hyperlapse.video_format",
            CameraModeId.PortraitVideo to "portrait_video.frame_rate",
        )
        placement.forEach { (mode, previous) ->
            val ids = CameraCatalog.settingsFor(mode, GalaxyDeviceVariant.S26Ultra).map { it.id }
            val id = previous.substringBefore('.') + ".video_bitrate"
            assertEquals(ids.indexOf(previous) + 1, ids.indexOf(id), mode.name)
            val spec = CameraCatalog.settingsFor(mode, GalaxyDeviceVariant.S26Ultra).first { it.id == id }
            assertEquals("Video bitrate", spec.label)
            assertEquals("File", spec.group)
            assertEquals(ladder, spec.options)
            assertEquals("Auto", spec.defaultValue)
            assertEquals("Auto", CameraCatalog.defaultSettingValues[id])
        }
        // Still modes and the other video modes keep their route's own rate with no new control.
        listOf(CameraModeId.Photo, CameraModeId.Pro, CameraModeId.NightVideo).forEach { mode ->
            assertTrue(CameraCatalog.settingsFor(mode, GalaxyDeviceVariant.S26Ultra).none { it.id.endsWith(".video_bitrate") }, mode.name)
        }
    }

    @Test
    fun `pro video lists the bitrate right after playback FPS in its options`() {
        val options = CameraCatalog.optionsMenuSettings(CameraCatalog.launchCameraState(CameraModeId.ProVideo)).map { it.id }
        assertEquals(options.indexOf("pro_video.playback_fps") + 1, options.indexOf("pro_video.video_bitrate"))
    }

    @Test
    fun `codec defaults match the legacy app`() {
        assertEquals("H.264", CameraCatalog.defaultSettingValues["video.video_format"])
        // Pro Video has no format choice, so its SDR CameraX recorder stays AVC as in the legacy app.
        assertTrue(CameraCatalog.settingsFor(CameraModeId.ProVideo, GalaxyDeviceVariant.S26Ultra).none { it.id.endsWith(".video_format") })
    }

    @Test
    fun `stored values parse only as positive whole megabits`() {
        assertEquals(60, CameraCatalog.videoBitrateMbps("60"))
        assertEquals(60, CameraCatalog.videoBitrateMbps(" 60 "))
        listOf(null, "Auto", "", "abc", "0", "-5", "99999999999", "1e9", "60.5", "60 Mbps").forEach { value ->
            assertNull(CameraCatalog.videoBitrateMbps(value), value.toString())
        }
    }

    @Test
    fun `garbage resolves to Auto and off-ladder numbers to the nearest rung without throwing`() {
        fun resolved(stored: String): String {
            val state = camera(CameraModeId.Video, "video.video_bitrate" to stored)
            return CameraCatalog.currentValue(state, bitrateSpec(state))
        }
        listOf("abc", "0", "-5", "99999999999", "1e9", "", "Auto", "60.5").forEach { stored ->
            assertEquals("Auto", resolved(stored), stored)
        }
        assertEquals("60", resolved("60"))
        assertEquals("60", resolved("65"))
        assertEquals("160", resolved("1000"))
        // Below the ladder the lowest rung stands in: never a value the encoder was not offered.
        assertEquals("8", resolved("5"))
    }

    @Test
    fun `rungs outside the encoder window are hidden and stored choices resolve onto the window`() {
        val capped = CameraCapabilities(videoBitrateRangeBps = 1_000_000..62_500_000)
        val state = camera(CameraModeId.Video, "video.video_bitrate" to "120", capabilities = capped)
        val spec = bitrateSpec(state)
        assertEquals(listOf("Auto", "8", "10", "15", "20", "30", "40", "50", "60"), spec.options)
        assertEquals("60", CameraCatalog.currentValue(state, spec))
        // The stored choice is untouched; a phone or route with headroom honours it again.
        assertEquals("120", state.settingValues["video.video_bitrate"])

        val floor = camera(CameraModeId.SlowMotion, "slow_motion.video_bitrate" to "8",
            capabilities = CameraCapabilities(videoBitrateRangeBps = 10_000_000..100_000_000))
        val floorSpec = bitrateSpec(floor)
        assertEquals(listOf("Auto", "10", "15", "20", "30", "40", "50", "60", "80", "100"), floorSpec.options)
        assertEquals("10", CameraCatalog.currentValue(floor, floorSpec))

        // An unknown window (no probe yet) hides nothing.
        assertEquals(ladder, bitrateSpec(camera(CameraModeId.Video, capabilities = CameraCapabilities())).options)
    }

    @Test
    fun `vendor fixed routes force Auto with a visible reason`() {
        fun assertForced(state: CameraState) {
            val spec = bitrateSpec(state)
            assertEquals(listOf("Auto"), spec.options, state.activeMode.name)
            assertEquals(CameraFeatureStatus.Unavailable, spec.status)
            assertEquals("This recording pipeline requires Auto.", spec.note)
            assertEquals("Auto", CameraCatalog.currentValue(state, spec))
        }
        // Native Samsung LOG keeps its fixed native-class bit rate.
        assertForced(camera(CameraModeId.Video, "video.log" to "On", "video.video_bitrate" to "60"))
        assertForced(camera(CameraModeId.ProVideo, "pro_video.log" to "On", "pro_video.video_bitrate" to "60"))
        // The S24's dedicated 3x UHD60 route.
        val s24 = CameraCapabilities(galaxyS24VideoModes = true, videoCaptureLens = "3x",
            videoFrameRatesByResolution = mapOf("FHD" to listOf(30, 60), "UHD 4K" to listOf(30, 60)))
        assertForced(camera(CameraModeId.Video, "video.resolution" to "UHD 4K", "video.frame_rate" to "60fps",
            "video.lens" to "3x", "video.video_bitrate" to "60", capabilities = s24))
        // The S24's Samsung UHD slow-motion route.
        val s24Uhd = CameraCapabilities(galaxyS24VideoModes = true, videoCaptureLens = "1x",
            videoFrameRatesByResolution = mapOf("FHD" to listOf(120, 240), "UHD 4K" to listOf(60, 120)),
            verifiedDirectUhdRates = setOf(120))
        assertForced(camera(CameraModeId.SlowMotion, "slow_motion.resolution" to "UHD 4K",
            "slow_motion.frame_rate" to "120fps", "slow_motion.video_bitrate" to "60", capabilities = s24Uhd))
    }

    @Test
    fun `other routes keep the explicit choice`() {
        fun resolved(state: CameraState) = CameraCatalog.currentValue(state, bitrateSpec(state))
        assertEquals("60", resolved(camera(CameraModeId.Video, "video.video_bitrate" to "60")))
        assertEquals("60", resolved(camera(CameraModeId.Video, "video.resolution" to "8K", "video.video_bitrate" to "60")))
        assertEquals("60", resolved(camera(CameraModeId.Hyperlapse, "hyperlapse.video_bitrate" to "60")))
        assertEquals("60", resolved(camera(CameraModeId.PortraitVideo, "portrait_video.video_bitrate" to "60")))
        // A verified UHD slow-motion profile on a phone without the S24's vendor route.
        val directUhd = CameraCapabilities(verifiedDirectUhdRates = setOf(120))
        assertEquals("60", resolved(camera(CameraModeId.SlowMotion, "slow_motion.resolution" to "UHD 4K",
            "slow_motion.frame_rate" to "120fps", "slow_motion.video_bitrate" to "60", capabilities = directUhd)))
    }

    @Test
    fun `capability resnap never rewrites a stored bitrate`() {
        val logOn = camera(CameraModeId.Video, "video.log" to "On", "video.video_bitrate" to "60",
            capabilities = CameraCapabilities(videoBitrateRangeBps = 1_000_000..40_000_000))
        val resnapped = CameraCatalog.resnapToClippedLadders(logOn)
        assertEquals("60", resnapped.settingValues["video.video_bitrate"])
        // Leaving LOG on a phone with headroom brings the diver's choice straight back.
        val logOff = resnapped.copy(
            settingValues = resnapped.settingValues + ("video.log" to "Off"),
            capabilities = CameraCapabilities(),
        )
        assertEquals("60", CameraCatalog.currentValue(logOff, bitrateSpec(logOff)))
    }
}
