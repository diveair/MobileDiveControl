package com.mobiledivecontrol.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CameraCatalogTest {
    @Test
    fun idleDimmingIsOneGlobalOptInAndHoldingOkDoesNotToggleItAgain() {
        val reducer = ControlReducer()
        val initial = AppState()
        val rail = reducer.reduce(initial, CameraCommand.OpenModeRail).state
        val enabled = reducer.reduce(rail, CameraCommand.ActivateModeRailEntry(CameraCatalog.IDLE_DIM_RAIL_INDEX)).state
        assertFalse(initial.camera.idleScreenDimEnabled)
        assertTrue(enabled.camera.idleScreenDimEnabled)
        assertEquals(rail.camera.activeMode, enabled.camera.activeMode)
        assertEquals(initial.diveProfile, enabled.diveProfile)
        assertEquals(enabled, reducer.reduce(enabled, CameraCommand.Confirm, repeatCount = 1).state)
        assertEquals(rail.camera.settingValues, reducer.reduce(enabled, CameraCommand.Confirm).state.camera.settingValues)
    }

    @Test fun `recording readouts reuse the quick controls and a rate change rebuilds the shutter choices`() {
        val state = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
            settingValues = mapOf("pro_video.frame_rate" to "30fps"),
        )
        val controls = CameraCatalog.settingsBarItems(state)
        val metered = state.copy(meteredExposure = MeteredExposure(iso = 200), settingsCursor = 1)
        assertTrue(CameraCatalog.settingsBarItems(metered) === controls)
        fun shutterOptions(items: List<BottomBarItem>) = items.filterIsInstance<BottomBarItem.Setting>()
            .single { it.spec.id.endsWith(".shutter_speed") }.spec.options
        val faster = state.copy(settingValues = mapOf("pro_video.frame_rate" to "60fps"))
        assertContains(shutterOptions(controls), "1/30")
        assertTrue("1/30" !in shutterOptions(CameraCatalog.settingsBarItems(faster)))
    }

    @Test fun `Video exposes QHD with Super Steady and a usable recorder profile`() {
        val caps = CameraCapabilities(availableVideoResolutions = listOf("FHD", "QHD"), superSteadySupported = true,
            videoFrameRatesByResolution = mapOf("FHD" to listOf(30), "QHD" to listOf(24, 30, 60, 120)))
        val camera = CameraCatalog.launchCameraState(CameraModeId.Video).copy(capabilities = caps,
            settingValues = mapOf("video.super_steady" to "On", "video.resolution" to "QHD", "video.frame_rate" to "60fps"))
        fun sizes(state: CameraState) = CameraCatalog.settingsFor(state).single { it.id == "video.resolution" }.options
        for (s24 in listOf(false, true)) {
            val state = camera.copy(capabilities = caps.copy(galaxyS24VideoModes = s24))
            assertContains(sizes(state), "QHD")
            assertEquals(listOf("30fps", "60fps"), CameraCatalog.settingsFor(state).single { it.id == "video.frame_rate" }.options)
            assertTrue("QHD" !in sizes(state.copy(settingValues = state.settingValues + ("video.super_steady" to "Off"))))
        }
        assertTrue("QHD" !in sizes(camera.copy(capabilities = caps.copy(superSteadySupported = false))))
        assertTrue("QHD" !in sizes(camera.copy(capabilities = caps.copy(availableVideoResolutions = listOf("FHD")))))
        assertTrue("QHD" !in sizes(camera.copy(capabilities = caps.copy(videoFrameRatesByResolution = mapOf("FHD" to listOf(30))))))
    }

    @Test fun `housing adjustments select QHD60 and return to FHD when Super Steady is disabled`() {
        val reducer = ControlReducer()
        val caps = CameraCapabilities(superSteadySupported = true, availableVideoResolutions = listOf("FHD", "QHD"),
            videoFrameRatesByResolution = mapOf("FHD" to listOf(30, 60), "QHD" to listOf(30, 60)))
        var state = AppState(camera = CameraCatalog.launchCameraState(CameraModeId.Video).copy(capabilities = caps))
        fun nudge(id: String, step: Int) {
            state = reducer.reduce(state, CameraCommand.NudgeSetting("video.$id", step)).state
        }
        nudge("super_steady", 1)
        nudge("resolution", 1)
        nudge("frame_rate", 1)
        assertEquals("0.6x", state.camera.settingValues["video.lens"])
        assertEquals("QHD", state.camera.settingValues["video.resolution"])
        assertEquals("60fps", state.camera.settingValues["video.frame_rate"])
        assertEquals("On", state.camera.settingValues["video.super_steady"])
        nudge("super_steady", -1)
        assertEquals("FHD", state.camera.settingValues["video.resolution"])
        assertEquals("Off", state.camera.settingValues["video.super_steady"])
    }

    @Test
    fun `meter changes reuse the resolved controls and camera input changes invalidate them`() {
        val state = CameraState(activeMode = CameraModeId.Pro, detectedLenses = listOf("1x", "3x"))
        val original = CameraCatalog.settingsFor(state)
        assertTrue(original === CameraCatalog.settingsFor(state.copy(meteredExposure = MeteredExposure(iso = 320))))
        val focused = state.copy(settingValues = state.settingValues + ("pro.manual_focus" to "0.635"))
        val unchangedLimits = CameraCatalog.settingsFor(focused)
        assertTrue(unchangedLimits === original)
        assertEquals("0.635", CameraCatalog.currentValue(focused, unchangedLimits.first { it.id == "pro.manual_focus" }))
        val changed = state.copy(capabilities = CameraCapabilities(isoMin = 100, isoMax = 800))
        val clipped = CameraCatalog.settingsFor(changed)
        assertTrue(clipped !== original)
        assertTrue(clipped.first { it.id == "pro.iso" }.options.all { it == "Auto" || it.toInt() in 100..800 })
        val customIso = changed.copy(settingValues = changed.settingValues + ("pro.iso" to "317"))
        assertContains(CameraCatalog.settingsFor(customIso).first { it.id == "pro.iso" }.options, "317")
        assertEquals(listOf("1x"), CameraCatalog.settingsFor(customIso.copy(detectedLenses = listOf("1x")))
            .first { it.id == "pro.lens" }.options)
        assertTrue(CameraCatalog.settingsFor(state.copy(activeMode = CameraModeId.Food)).none { it.id == "pro.iso" })
    }

    @Test
    fun `S24 capture menus intersect each shooting mode with the active lens`() {
        val all = listOf(15, 24, 26, 30, 60, 100, 120, 240)
        val rawRates = listOf("SD 480p", "HD 720p", "FHD 1920×824", "FHD", "UHD 4K", "8K").associateWith { all }
        val caps = CameraCapabilities(galaxyS24VideoModes = true, videoFrameRatesByResolution = rawRates)
        fun menu(mode: CameraModeId, prefix: String, caps: CameraCapabilities): Map<String, List<Int>> {
            val camera = CameraCatalog.launchCameraState(mode).copy(capabilities = caps)
            val sizes = CameraCatalog.settingsFor(camera).firstOrNull { it.id == "$prefix.resolution" }?.options.orEmpty()
            return sizes.associateWith { size ->
                val settings = CameraCatalog.settingsFor(camera.copy(settingValues = camera.settingValues + ("$prefix.resolution" to size)))
                settings.single { it.id == "$prefix.frame_rate" }.options.map { it.removeSuffix("fps").toInt() }
            }
        }
        val video = mapOf("HD 720p" to listOf(30), "FHD" to listOf(24, 30, 60, 120),
            "UHD 4K" to listOf(24, 30, 60, 100, 120), "8K" to listOf(24, 30))
        assertEquals(video, menu(CameraModeId.Video, "video", caps))
        assertEquals(video, menu(CameraModeId.ProVideo, "pro_video", caps))
        assertEquals(mapOf("FHD" to listOf(120, 240), "UHD 4K" to listOf(60, 100, 120)), menu(CameraModeId.SlowMotion, "slow_motion", caps))
        val s24Main = caps.copy(videoFrameRatesByResolution = rawRates + ("UHD 4K" to listOf(24, 30, 60)))
        assertEquals(mapOf("FHD" to listOf(120, 240), "UHD 4K" to listOf(60)), menu(CameraModeId.SlowMotion, "slow_motion", s24Main))
        val normalLens = caps.copy(videoFrameRatesByResolution = mapOf("FHD" to listOf(30, 60)))
        assertTrue(menu(CameraModeId.SlowMotion, "slow_motion", normalLens).isEmpty())
        val atWide = CameraCatalog.launchCameraState(CameraModeId.SlowMotion,
            detectedLenses = listOf("0.6x", "1x", "front"),
            settingValues = CameraCatalog.freshInstallSettingValues)
        val reducer = ControlReducer()
        val main = reducer.reduce(AppState(camera = atWide), CameraCommand.UpdateCameraCapabilities(
            normalLens.copy(videoCaptureLens = "0.6x"))).state.camera
        assertEquals("1x", main.settingValues["slow_motion.lens"])
        assertEquals("0.6x", main.settingValues["video.lens"])
        val updated = reducer.reduce(AppState(camera = main), CameraCommand.UpdateCameraCapabilities(
            s24Main.copy(videoCaptureLens = "1x"))).state
        val stale = reducer.reduce(updated, CameraCommand.UpdateCameraCapabilities(normalLens.copy(videoCaptureLens = "0.6x")))
        assertEquals(updated, stale.state)
        assertEquals("120fps", updated.camera.settingValues["slow_motion.frame_rate"])
        assertEquals(null, CameraCatalog.s24CaptureRates(CameraModeId.SlowMotion, caps.copy(galaxyS24VideoModes = false)))
    }
    @Test
    fun `primary rail contains the required housing modes in order`() {
        val labels = CameraCatalog.primaryRailEntries.map { it.label }
        assertEquals(
            listOf(
                "Track Heading",
                "Pro Video",
                "Slow Motion",
                "Hyperlapse",
                "Video",
                "Portrait Video",
                "Photo",
                "Portrait",
                "Food",
                "Night",
                "Expert RAW",
                "Pro",
                "Panorama",
                "Diagnostics",
                "Dive Settings",
            ),
            labels,
        )
        assertEquals(
            listOf(
                CameraModeId.ProVideo,
                CameraModeId.SlowMotion,
                CameraModeId.Hyperlapse,
                CameraModeId.Video,
                CameraModeId.PortraitVideo,
                CameraModeId.Photo,
                CameraModeId.Portrait,
                CameraModeId.Food,
                CameraModeId.Night,
                CameraModeId.ExpertRaw,
                CameraModeId.Pro,
                CameraModeId.Panorama,
            ),
            CameraCatalog.centerModeCycle,
        )
    }

    @Test
    fun `secondary rail is intentionally unused`() {
        assertTrue(CameraCatalog.secondaryModes.isEmpty())
    }

    @Test
    fun `photo mode exposes required housing settings`() {
        val settings = CameraCatalog.settingsFor(CameraModeId.Photo, GalaxyDeviceVariant.S26Ultra).map { it.id }.toSet()
        assertContains(settings, "photo.flash")
        assertContains(settings, "photo.megapixels")
        assertContains(settings, "photo.save_format")
        assertContains(settings, "photo.aspect_ratio")
        assertContains(settings, "photo.timer")
        assertContains(settings, "photo.motion_photo")
        assertContains(settings, "photo.lens")
        assertContains(settings, "photo.manual_focus")
        assertContains(settings, "photo.focus_peaking")
        assertContains(settings, "photo.exposure_compensation")
        assertContains(settings, "photo.filters")
        assertContains(settings, "photo.grid")
        assertTrue("photo.hdr_log" !in settings)
    }

    @Test
    fun `pro video exposes manual video and audio controls`() {
        val settings = CameraCatalog.settingsFor(CameraModeId.ProVideo, GalaxyDeviceVariant.S26Ultra).map { it.id }.toSet()
        assertContains(settings, "pro_video.iso")
        assertContains(settings, "pro_video.shutter_speed")
        assertContains(settings, "pro_video.resolution")
        assertContains(settings, "pro_video.frame_rate")
        assertContains(settings, "pro_video.audio_recording")
        assertContains(settings, "pro_video.focus_peaking")
        assertContains(settings, "pro_video.exposure_display")
        assertContains(settings, "pro_video.guides")
        assertContains(settings, "pro_video.video_stabilization")
        assertContains(settings, "pro_video.log")
    }

    @Test
    fun `every camera guide menu exposes the complete composition guide set`() {
        val requiredGuides = listOf(
            "Rule of Thirds + Center",
            "Rule of Thirds",
            "Phi Grid",
            "Symmetry",
            "Fibonacci Spiral Left",
            "Fibonacci Spiral Right",
            "Fibonacci Spiral Top Left",
            "Fibonacci Spiral Top Right",
            "Golden Triangles",
            "Vanishing Point",
            "Framing Depth",
            "Landscape Depth",
            "Leading Lines",
            "Lines and Patterns",
        )
        val guideSpecs = CameraCatalog.primaryRailEntries
            .mapNotNull { it.mode }
            .flatMap { CameraCatalog.settingsFor(it, GalaxyDeviceVariant.S26Ultra) }
            .filter { it.id.endsWith(".grid") || it.id.endsWith(".guides") }

        assertTrue(guideSpecs.isNotEmpty())
        guideSpecs.forEach { spec ->
            requiredGuides.forEach { guide -> assertContains(spec.options, guide) }
            assertEquals("Rule of Thirds + Center", spec.options.first())
            assertEquals("Rule of Thirds", spec.defaultValue)
        }
    }

    @Test
    fun `legacy golden guide selections migrate to their clarified names`() {
        val camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
            settingValues = mapOf("pro_video.guides" to "Golden Ratio"),
        )
        val spec = CameraCatalog.settingsFor(camera)
            .first { it.id == "pro_video.guides" }

        assertEquals("Phi Grid", CameraCatalog.currentValue(camera, spec))
    }

    @Test
    fun `slider defaults include manual controls`() {
        assertTrue("pro.iso" in CameraCatalog.defaultSliderSensitivities)
        assertTrue("expert.white_balance" in CameraCatalog.defaultSliderSensitivities)
        assertTrue("pro_video.iso" in CameraCatalog.defaultSliderSensitivities)
        assertTrue("pro_video.frame_rate" !in CameraCatalog.defaultSliderSensitivities)
    }

    @Test
    fun `settingsBarItems follows the universal template in every mode`() {
        fun ids(items: List<BottomBarItem>): List<String> = items.map { item ->
            when (item) {
                is BottomBarItem.ModesButton -> "modes"
                is BottomBarItem.Setting -> item.spec.id
                is BottomBarItem.GalleryShortcut -> "gallery"
                is BottomBarItem.LensShortcut -> "lens:${item.value}"
                is BottomBarItem.MoreSettings -> "more"
            }
        }

        // Pro: the full spine. More at far left, mode token anchored after ISO,
        // Guides occupies the final setting slot immediately left of Gallery.
        val proItems = CameraCatalog.settingsBarItems(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra, showMore = false)
        assertEquals(
            listOf(
                "more",
                "pro.lens",
                "pro.exposure_value",
                "pro.shutter_speed",
                "pro.iso",
                "modes",
                "pro.manual_focus",
                "pro.white_balance",
                "pro.slider_assignment",
                "pro.guides",
                "gallery",
            ),
            ids(proItems),
        )
        assertEquals(
            CameraCatalog.defaultSettingsCursor(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra),
            proItems.indexOf(BottomBarItem.ModesButton),
        )
        assertTrue(
            CameraCatalog.optionsMenuSettings(CameraCatalog.launchCameraState(CameraModeId.Pro))
                .none { it.id == "pro.guides" },
        )

        // Pro Video: identical shape.
        val proVideoItems = CameraCatalog.settingsBarItems(CameraModeId.ProVideo, GalaxyDeviceVariant.S26Ultra, showMore = false)
        assertEquals(
            listOf(
                "more",
                "pro_video.lens",
                "pro_video.exposure_value",
                "pro_video.shutter_speed",
                "pro_video.iso",
                "modes",
                "pro_video.manual_focus",
                "pro_video.white_balance",
                "pro_video.slider_assignment",
                "gallery",
            ),
            ids(proVideoItems),
        )

        // Photo fits every top-level setting on the bar; Focus Assist and Focus Curve are
        // sub-controls of the Focus editor rather than duplicate tiles.
        val photoItems = CameraCatalog.settingsBarItems(CameraModeId.Photo, GalaxyDeviceVariant.S26Ultra, showMore = false)
        assertEquals(
            listOf(
                "photo.flash",
                "photo.grid",
                "photo.timer",
                "photo.motion_photo",
                "photo.save_format",
                "photo.lens",
                "modes",
                "photo.exposure_compensation",
                "photo.manual_focus",
                "photo.megapixels",
                "photo.aspect_ratio",
                "photo.filters",
                "gallery",
            ),
            ids(photoItems),
        )
        assertEquals(6, CameraCatalog.defaultSettingsCursor(CameraModeId.Photo, GalaxyDeviceVariant.S26Ultra))
        assertTrue(CameraCatalog.optionsMenuSettings(CameraCatalog.launchCameraState(CameraModeId.Photo)).isEmpty())

        // Panorama keeps its native-style quick controls balanced around the mode token.
        // EV is no longer buried in Options; HDR/LOG/Guides are directly housing-navigable.
        val panoramaItems = CameraCatalog.settingsBarItems(
            CameraModeId.Panorama,
            GalaxyDeviceVariant.S26Ultra,
            showMore = false,
        )
        assertEquals(
            listOf(
                "panorama.shutter_sound",
                "panorama.hdr_log",
                "panorama.lens",
                "modes",
                "panorama.exposure",
                "panorama.slider_assignment",
                "panorama.white_balance",
                "panorama.grid",
                "gallery",
            ),
            ids(panoramaItems),
        )
        assertEquals(
            emptyList(),
            CameraCatalog.optionsMenuSettings(
                CameraCatalog.launchCameraState(CameraModeId.Panorama),
            ).map { it.id },
        )

        // Opening Options never mutates the horizontal rail. Extras belong only to the
        // independent vertical collection.
        val videoClosed = CameraCatalog.settingsBarItems(CameraModeId.Video, GalaxyDeviceVariant.S26Ultra, showMore = false)
        val videoItems = CameraCatalog.settingsBarItems(CameraModeId.Video, GalaxyDeviceVariant.S26Ultra, showMore = true)
        val videoIds = ids(videoItems)
        assertEquals(ids(videoClosed), videoIds)
        assertTrue(videoItems.none { it is BottomBarItem.LensShortcut })
        assertTrue(videoIds.contains("video.lens"))
        assertContains(videoIds, "video.flash")
        assertContains(videoIds, "video.resolution")
        assertContains(videoIds, "video.frame_rate")
        assertContains(videoIds, "video.hdr")
        assertContains(videoIds, "video.log")
        assertContains(videoIds, "video.video_format")
        assertContains(videoIds, "video.video_stabilization")
        assertContains(videoIds, "video.audio_recording")
        assertEquals("gallery", videoIds.last())
        assertEquals("more", videoIds.first())

        val videoOptions = CameraCatalog.optionsMenuSettings(
            CameraCatalog.launchCameraState(CameraModeId.Video),
        ).map { it.id }
        assertContains(videoOptions, "video.super_steady")
        assertContains(videoOptions, "video.auto_fps")
        assertContains(videoOptions, "video.aspect_ratio")
        assertContains(videoOptions, "video.filters")
        assertContains(videoOptions, "video.video_bitrate")
        assertTrue("video.flash" !in videoOptions)
        assertTrue("video.resolution" !in videoOptions)
        assertTrue("video.frame_rate" !in videoOptions)

        // The wheel's default assignment is Focus wherever focus exists.
        val slider = proItems.filterIsInstance<BottomBarItem.Setting>()
            .first { it.spec.id.endsWith(CameraCatalog.SLIDER_ASSIGNMENT_SUFFIX) }
        assertEquals("Focus", slider.spec.defaultValue)
    }

    @Test
    fun `installed Samsung modes expose their native quick controls`() {
        fun ids(mode: CameraModeId) =
            CameraCatalog.settingsFor(mode, GalaxyDeviceVariant.S26Ultra).map { it.id }.toSet()

        listOf(
            "portrait.timer",
            "portrait.aspect_ratio",
            "portrait.exposure",
            "portrait.background_effect",
            "portrait.effect_strength",
            "portrait.beauty",
            "portrait.lighting",
        ).forEach { assertContains(ids(CameraModeId.Portrait), it) }

        listOf(
            "food.color_temperature",
            "food.radial_blur",
            "food.exposure",
            "food.aspect_ratio",
        ).forEach { assertContains(ids(CameraModeId.Food), it) }

        listOf(
            "night.timer",
            "night.aspect_ratio",
            "night.exposure",
            "night.capture_time",
        ).forEach { assertContains(ids(CameraModeId.Night), it) }
        assertTrue("night.flash" !in ids(CameraModeId.Night))
        assertTrue("night.megapixels" !in ids(CameraModeId.Night))

        listOf(
            "panorama.exposure",
            "panorama.hdr_log",
            "panorama.grid",
            "panorama.shutter_sound",
        ).forEach { assertContains(ids(CameraModeId.Panorama), it) }
        assertEquals("Off", CameraCatalog.defaultSettingValues["panorama.shutter_sound"])
        assertTrue("panorama.direction" !in ids(CameraModeId.Panorama))
        assertTrue("panorama.guide" !in ids(CameraModeId.Panorama))

        listOf(
            "hyperlapse.flash",
            "hyperlapse.resolution",
            "hyperlapse.exposure",
            "hyperlapse.recording_time",
            "hyperlapse.speed",
            "hyperlapse.day_night",
            "hyperlapse.manual_focus",
            "hyperlapse.focus_peaking",
        ).forEach { assertContains(ids(CameraModeId.Hyperlapse), it) }
        assertTrue("hyperlapse.frame_rate" !in ids(CameraModeId.Hyperlapse))

        listOf(
            "video.resolution",
            "video.frame_rate",
            "video.aspect_ratio",
            "video.exposure",
            "video.auto_fps",
            "video.video_format",
            "video.video_stabilization",
            "video.super_steady",
            "video.hdr",
            "video.log",
            "video.audio_recording",
        ).forEach { assertContains(ids(CameraModeId.Video), it) }
        assertTrue("video.megapixels" !in ids(CameraModeId.Video))
        assertTrue("video.motion_photo" !in ids(CameraModeId.Video))

        listOf(
            "portrait_video.resolution",
            "portrait_video.frame_rate",
            "portrait_video.exposure",
            "portrait_video.background_effect",
            "portrait_video.effect_strength",
            "portrait_video.manual_focus",
            "portrait_video.focus_peaking",
            "portrait_video.hdr",
        ).forEach { assertContains(ids(CameraModeId.PortraitVideo), it) }

        listOf(
            "slow_motion.resolution",
            "slow_motion.frame_rate",
            "slow_motion.flash",
            "slow_motion.exposure",
            "slow_motion.focus_mode",
            "slow_motion.hdr",
        ).forEach { assertContains(ids(CameraModeId.SlowMotion), it) }
        assertTrue("slow_motion.microphone" !in ids(CameraModeId.SlowMotion))
    }

    @Test
    fun `device-check controls are classified as working or explicitly unavailable`() {
        val allSettings = CameraModeId.entries.flatMap { mode ->
            CameraCatalog.settingsFor(mode, GalaxyDeviceVariant.S26Ultra)
        }
        assertTrue(allSettings.none { it.status == CameraFeatureStatus.NeedsVerification })

        val confirmedFormerChecks = setOf(
            "food.color_temperature",
            "expert.ocean_mode",
            "expert.aqua_tone",
            "video.resolution",
            "slow_motion.focus_mode",
        )
        confirmedFormerChecks.forEach { id ->
            assertEquals(
                CameraFeatureStatus.Confirmed,
                allSettings.first { it.id == id }.status,
                id,
            )
        }

        allSettings
            .filter { it.status == CameraFeatureStatus.Unavailable }
            .forEach { spec -> assertTrue(!spec.note.isNullOrBlank(), spec.id) }
    }

    @Test
    fun `requested Expert RAW labs controls use Samsung ranges and names`() {
        val settings = CameraCatalog.settingsFor(CameraModeId.ExpertRaw, GalaxyDeviceVariant.S26Ultra)
            .associateBy { it.id }
        listOf(
            "expert.virtual_aperture",
            "expert.nd_filter",
            "expert.astrophotography",
            "expert.astro_portrait",
            "expert.multi_exposure",
            "expert.multi_exposure_shutter",
            "expert.multi_exposure_overlay",
            "expert.multi_exposure_frames",
            "expert.ocean_mode",
            "expert.aqua_tone",
            "expert.ocean_capture_interval",
        ).forEach { assertContains(settings.keys, it) }

        val aperture = settings.getValue("expert.virtual_aperture").options
        assertEquals(22, aperture.size)
        assertEquals("F1.4", aperture.first())
        assertEquals("F16.0", aperture.last())
        assertEquals(
            listOf("Add", "Average", "Bright", "Dark"),
            settings.getValue("expert.multi_exposure_overlay").options,
        )
        assertEquals(
            listOf("Off", "2s", "5s", "10s"),
            settings.getValue("expert.ocean_capture_interval").options,
        )
        val proAperture = CameraCatalog.settingsFor(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "pro.virtual_aperture" }
        assertEquals(aperture, proAperture.options)
        listOf(
            "expert.virtual_aperture",
            "expert.nd_filter",
            "expert.astrophotography",
            "expert.astro_portrait",
            "expert.multi_exposure",
            "expert.multi_exposure_shutter",
            "expert.multi_exposure_overlay",
            "expert.multi_exposure_frames",
            "expert.ocean_capture_interval",
            "pro.virtual_aperture",
            "pro.save_format",
        ).forEach { id ->
            val spec = CameraCatalog.settingsFor(
                if (id.startsWith("pro.")) CameraModeId.Pro else CameraModeId.ExpertRaw,
                GalaxyDeviceVariant.S26Ultra,
            ).first { it.id == id }
            assertEquals(CameraFeatureStatus.Confirmed, spec.status, id)
        }
    }

    @Test
    fun `raw formats are clipped to the active CameraX output capability`() {
        val unsupported = CameraCatalog.launchCameraState(CameraModeId.Pro).copy(
            capabilities = CameraCapabilities(
                rawCaptureSupported = false,
                rawJpegCaptureSupported = false,
            ),
        )
        assertEquals(
            listOf("JPEG", "PNG", "HEIF"),
            CameraCatalog.settingsFor(unsupported).first { it.id == "pro.save_format" }.options,
        )

        val rawOnly = CameraCatalog.launchCameraState(CameraModeId.ExpertRaw).copy(
            capabilities = CameraCapabilities(
                rawCaptureSupported = true,
                rawJpegCaptureSupported = false,
            ),
        )
        assertEquals(
            listOf("RAW", "JPEG", "PNG", "HEIF"),
            CameraCatalog.settingsFor(rawOnly).first { it.id == "expert.save_format" }.options,
        )

        val simultaneous = unsupported.copy(
            capabilities = CameraCapabilities(
                rawCaptureSupported = true,
                rawJpegCaptureSupported = true,
            ),
        )
        assertEquals(
            listOf("JPEG", "PNG", "HEIF", "RAW", "RAW + JPEG"),
            CameraCatalog.settingsFor(simultaneous).first { it.id == "pro.save_format" }.options,
        )
    }

    @Test
    fun `slow motion promotes every setting to housing quick bar`() {
        val camera = CameraCatalog.launchCameraState(CameraModeId.SlowMotion)
        val horizontal = CameraCatalog.settingsBarItems(camera)
            .filterIsInstance<BottomBarItem.Setting>()
            .map { it.spec.id }
        val options = CameraCatalog.optionsMenuSettings(camera).map { it.id }

        assertEquals(
            listOf(
                "slow_motion.flash",
                "slow_motion.grid",
                "slow_motion.hdr",
                "slow_motion.lens",
                "slow_motion.resolution",
                "slow_motion.exposure",
                "slow_motion.manual_focus",
                "slow_motion.white_balance",
                "slow_motion.frame_rate",
            ),
            horizontal,
        )
        // The far-left Options tile exists only for the file's Video bitrate; the other Slow Motion
        // extras stay off the housing as in every earlier build.
        assertEquals(BottomBarItem.MoreSettings, CameraCatalog.settingsBarItems(camera).first())
        assertEquals(listOf("slow_motion.video_bitrate"), options)
        val pending = camera.copy(capabilities = CameraCapabilities(pendingUhdRates = listOf(120)))
        assertEquals(options, CameraCatalog.optionsMenuSettings(pending).map { it.id })
    }

    @Test
    fun `compact native mode bars expose their practical top level controls`() {
        fun barIds(mode: CameraModeId): List<String> = CameraCatalog.settingsBarItems(
            CameraCatalog.launchCameraState(mode),
        ).mapNotNull { item ->
            when (item) {
                BottomBarItem.ModesButton -> "modes"
                BottomBarItem.GalleryShortcut -> "gallery"
                BottomBarItem.MoreSettings -> "more"
                is BottomBarItem.LensShortcut -> null
                is BottomBarItem.Setting -> item.spec.id
            }
        }

        assertEquals(
            listOf(
                "more", "portrait_video.flash", "portrait_video.grid", "portrait_video.hdr",
                "portrait_video.resolution", "portrait_video.lens", "modes",
                "portrait_video.exposure", "portrait_video.manual_focus",
                "portrait_video.background_effect", "portrait_video.effect_strength",
                "portrait_video.audio_recording", "portrait_video.frame_rate", "portrait_video.aspect_ratio", "gallery",
            ),
            barIds(CameraModeId.PortraitVideo),
        )
        assertEquals(
            listOf(
                "night.timer", "night.grid", "night.lens", "modes", "night.exposure",
                "night.capture_time", "night.aspect_ratio", "gallery",
            ),
            barIds(CameraModeId.Night),
        )
        assertEquals(
            listOf(
                "food.grid", "food.radial_blur", "food.color_temperature", "food.lens",
                "modes", "food.exposure", "food.aspect_ratio", "gallery",
            ),
            barIds(CameraModeId.Food),
        )
        assertEquals(
            listOf(
                "portrait.flash", "portrait.grid", "portrait.timer", "portrait.beauty",
                "portrait.lens", "modes", "portrait.exposure", "portrait.background_effect",
                "portrait.effect_strength", "portrait.lighting", "portrait.aspect_ratio", "gallery",
            ),
            barIds(CameraModeId.Portrait),
        )
        // Portrait Video's Options tile holds only its file choice.
        assertEquals(
            listOf("portrait_video.video_bitrate", CameraCatalog.POINTING_GESTURE_KEY),
            CameraCatalog.optionsMenuSettings(CameraCatalog.launchCameraState(CameraModeId.PortraitVideo)).map { it.id },
        )
        listOf(
            CameraModeId.Night,
            CameraModeId.Food,
            CameraModeId.Portrait,
            CameraModeId.Photo,
        ).forEach { mode ->
            assertTrue(CameraCatalog.optionsMenuSettings(CameraCatalog.launchCameraState(mode)).isEmpty(), mode.name)
        }
    }

    @Test
    fun `native special-mode option ladders match the inspected Samsung app`() {
        val hyperlapse = CameraCatalog.settingsFor(CameraModeId.Hyperlapse, GalaxyDeviceVariant.S26Ultra)
            .associateBy { it.id }
        assertEquals(
            listOf("Night 45x", "Night 15x", "Auto", "5x", "10x", "15x", "30x", "60x"),
            hyperlapse.getValue("hyperlapse.speed").options,
        )
        assertEquals(
            listOf("∞", "10m", "30m", "60m", "120m", "180m", "300m"),
            hyperlapse.getValue("hyperlapse.recording_time").options,
        )
        assertEquals("Speed", hyperlapse.getValue("hyperlapse.speed").label)
        val hyperlapseQuickBar = CameraCatalog.settingsBarItems(
            CameraCatalog.launchCameraState(CameraModeId.Hyperlapse),
        )
        fun bottomId(item: BottomBarItem): String = when (item) {
            BottomBarItem.ModesButton -> "modes"
            BottomBarItem.GalleryShortcut -> "gallery"
            BottomBarItem.MoreSettings -> "more"
            is BottomBarItem.LensShortcut -> "lens:${item.value}"
            is BottomBarItem.Setting -> item.spec.id
        }
        assertEquals(
            listOf(
                "more",
                "hyperlapse.flash",
                "hyperlapse.grid",
                "hyperlapse.day_night",
                "hyperlapse.lens",
                "hyperlapse.recording_time",
                "hyperlapse.exposure",
                "modes",
                "hyperlapse.manual_focus",
                "hyperlapse.speed",
                "hyperlapse.resolution",
                "hyperlapse.video_format",
                "gallery",
            ),
            hyperlapseQuickBar.map(::bottomId),
        )
        assertEquals(
            listOf("hyperlapse.video_bitrate", CameraCatalog.POINTING_GESTURE_KEY),
            CameraCatalog.optionsMenuSettings(
                CameraCatalog.launchCameraState(CameraModeId.Hyperlapse),
            ).map { it.id },
        )
        assertEquals(
            CameraFeatureStatus.Confirmed,
            hyperlapse.getValue("hyperlapse.day_night").status,
        )
        assertEquals(
            listOf("H.264", "HEVC / H.265"),
            hyperlapse.getValue("hyperlapse.video_format").options,
        )
        assertEquals("HEVC / H.265", hyperlapse.getValue("hyperlapse.video_format").defaultValue)

        val ultraWideFocusCamera = CameraCatalog.launchCameraState(CameraModeId.Hyperlapse).copy(
            capabilities = CameraCapabilities(manualFocusSupported = false),
            settingValues = CameraCatalog.defaultSettingValues + mapOf(
                "hyperlapse.lens" to "0.6x",
                "hyperlapse.manual_focus" to "Fixed",
            ),
        )
        val hyperlapseFocus = CameraCatalog.settingsFor(ultraWideFocusCamera)
            .first { it.id == "hyperlapse.manual_focus" }
        val proFocus = CameraCatalog.settingsFor(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "pro.manual_focus" }
        assertEquals(proFocus.kind, hyperlapseFocus.kind)
        assertEquals(proFocus.options, hyperlapseFocus.options)
        assertEquals(proFocus.defaultValue, hyperlapseFocus.defaultValue)
        assertEquals("Fixed", CameraCatalog.currentValue(ultraWideFocusCamera, hyperlapseFocus))
        assertTrue(CameraCatalog.settingsFor(ultraWideFocusCamera).any {
            it.id == "hyperlapse.focus_peaking"
        })
        val ultraWideBar = CameraCatalog.settingsBarItems(ultraWideFocusCamera)
        val modeIndex = ultraWideBar.indexOfFirst { it is BottomBarItem.ModesButton }
        assertEquals(
            "hyperlapse.manual_focus",
            (ultraWideBar[modeIndex + 1] as BottomBarItem.Setting).spec.id,
        )
        assertTrue(ultraWideBar.filterIsInstance<BottomBarItem.Setting>().none {
            it.spec.id == "hyperlapse.slider_assignment"
        })

        val portraitVideo = CameraCatalog.settingsFor(CameraModeId.PortraitVideo, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "portrait_video.background_effect" }
        assertEquals("Portrait Video Effects", portraitVideo.label)
        assertEquals(listOf("Blur", "Big circle", "Colour point", "Glitch"), portraitVideo.options)

        val food = CameraCatalog.settingsFor(CameraModeId.Food, GalaxyDeviceVariant.S26Ultra)
            .associateBy { it.id }
        assertEquals("Blur effect", food.getValue("food.radial_blur").label)
        assertEquals(
            listOf("-4", "-3", "-2", "-1", "0", "+1", "+2", "+3", "+4"),
            food.getValue("food.color_temperature").options,
        )
    }

    @Test
    fun `detected physical and front cameras are offered in every camera mode`() {
        val detected = listOf("Auto", "0.6x", "1x", "3x", "5x", "front")
        fun lenses(mode: CameraModeId) = CameraCatalog.settingsFor(mode, GalaxyDeviceVariant.S26Ultra, detected)
            .first { it.id.endsWith(".lens") }
            .options

        CameraModeId.entries
            .filterNot { CameraCatalog.profile(it, GalaxyDeviceVariant.S26Ultra).settings.none { spec -> spec.id.endsWith(".lens") } }
            .forEach { mode -> assertEquals(detected, lenses(mode), mode.name) }

        val allDetectedModes = listOf(
            CameraModeId.Photo,
            CameraModeId.ExpertRaw,
            CameraModeId.Pro,
            CameraModeId.Night,
            CameraModeId.Burst,
            CameraModeId.SingleTake,
            CameraModeId.Hyperlapse,
            CameraModeId.Video,
            CameraModeId.ProVideo,
            CameraModeId.DualRecording,
            CameraModeId.NightVideo,
        )
        allDetectedModes.forEach { mode ->
            assertEquals(detected, lenses(mode), "Unexpected lens routing choices for $mode")
        }
    }

    @Test
    fun `all selectable modes resolve full framing on a clean installation`() {
        CameraCatalog.centerModeCycle.forEach { mode ->
            val camera = CameraCatalog.launchCameraState(mode, settingValues = CameraCatalog.freshInstallSettingValues)
            val aspect = CameraCatalog.settingsFor(camera).single { it.id.endsWith(".aspect_ratio") }
            assertEquals("Full", CameraCatalog.currentValue(camera, aspect), mode.name)
        }
    }

    @Test
    fun `fresh state defaults every lens bearing mode to 0_6x`() {
        val defaults = CameraCatalog.freshInstallSettingValues
            .filterKeys { it.endsWith(".lens") }

        assertTrue(defaults.isNotEmpty())
        defaults.forEach { (settingId, value) ->
            assertEquals("0.6x", value, settingId)
        }
        assertTrue(defaults.values.none { it == "2x" })
    }

    @Test
    fun `pro options contain only controls absent from the horizontal spine`() {
        val camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo)
        val horizontalIds = CameraCatalog.settingsBarItems(camera)
            .filterIsInstance<BottomBarItem.Setting>()
            .map { it.spec.id }
            .toSet()
        val options = CameraCatalog.optionsMenuSettings(camera)
        val optionIds = options.map { it.id }.toSet()

        assertTrue(horizontalIds.intersect(optionIds).isEmpty())
        assertEquals(
            listOf(
                "pro_video.hdr",
                "pro_video.log",
                "pro_video.resolution",
                "pro_video.frame_rate",
                "pro_video.playback_fps",
                "pro_video.video_bitrate",
                "pro_video.guides",
                "pro_video.aspect_ratio",
                "pro_video.metering",
                "pro_video.video_stabilization",
                "pro_video.exposure_display",
                "pro_video.audio_recording",
                "pro_video.save_location",
                "pro_video.metadata_depth",
                "pro_video.metadata_temperature",
                "pro_video.metadata_heading",
                "pro_video.metadata_pressure",
                "pro_video.metadata_exposure",
                "pro_video.flash",
                CameraCatalog.POINTING_GESTURE_KEY,
            ),
            options.map { it.id },
        )
        listOf(
            "pro_video.resolution",
            "pro_video.frame_rate",
            "pro_video.save_location",
            "pro_video.metering",
            "pro_video.guides",
            "pro_video.exposure_display",
            "pro_video.hdr",
            "pro_video.log",
            "pro_video.video_stabilization",
            "pro_video.audio_recording",
            "pro_video.metadata_depth",
            "pro_video.metadata_temperature",
            "pro_video.metadata_heading",
        ).forEach { assertContains(optionIds, it) }
        assertTrue("pro_video.focus_peaking" !in optionIds)
        assertTrue("pro_video.focus_curve" !in optionIds)
    }

    @Test
    fun `device capability probe removes options the capture pipeline cannot execute`() {
        val caps = CameraCapabilities(
            availableVideoFrameRates = listOf(30, 60),
            availableVideoResolutions = listOf("FHD", "UHD 4K"),
            videoStabilizationSupported = false,
            ultraHdrJpegSupported = false,
        )
        val proVideo = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(capabilities = caps)
        val videoSettings = CameraCatalog.settingsFor(proVideo)
        assertEquals(
            listOf(30, 60),
            videoSettings.first { it.id == "pro_video.frame_rate" }
                .options.mapNotNull(CameraCatalog::captureFrameRateFps).distinct(),
        )
        assertEquals(
            listOf("FHD", "UHD 4K"),
            videoSettings.first { it.id == "pro_video.resolution" }.options,
        )
        assertTrue(videoSettings.none { it.id == "pro_video.video_stabilization" })

        val pro = CameraCatalog.launchCameraState(CameraModeId.Pro).copy(capabilities = caps)
        assertEquals(
            listOf("JPEG", "PNG", "HEIF", "RAW", "RAW + JPEG"),
            CameraCatalog.settingsFor(pro).first { it.id == "pro.save_format" }.options,
        )

        // Hyperlapse owns a direct Camera2/MediaRecorder path. Its FHD and UHD choices must not
        // be clipped by CameraX Recorder's quality report for the currently selected lens.
        val cameraXReportsOnlyFhd = caps.copy(availableVideoResolutions = listOf("FHD"))
        val hyperlapse = CameraCatalog.launchCameraState(CameraModeId.Hyperlapse).copy(
            capabilities = cameraXReportsOnlyFhd,
        )
        assertEquals(
            listOf("FHD", "UHD 4K"),
            CameraCatalog.settingsFor(hyperlapse)
                .first { it.id == "hyperlapse.resolution" }
                .options,
        )
    }

    @Test
    fun `pro video only offers frame rates compatible with selected resolution`() {
        val caps = CameraCapabilities(
            availableVideoFrameRates = listOf(30, 60, 120, 240),
            availableVideoResolutions = listOf("SD 480p", "HD 720p", "FHD", "UHD 4K"),
            videoFrameRatesByResolution = mapOf(
                "SD 480p" to listOf(30),
                "HD 720p" to listOf(30, 60, 120, 240),
                "FHD" to listOf(30, 60, 120),
                "UHD 4K" to listOf(24, 30, 60),
            ),
        )
        val highSpeed = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
            capabilities = caps,
            settingValues = CameraCatalog.defaultSettingValues +
                ("pro_video.resolution" to "HD 720p") +
                ("pro_video.frame_rate" to "240fps"),
        )
        val highSpeedSettings = CameraCatalog.settingsFor(highSpeed)
        val allProRates = highSpeedSettings.first { it.id == "pro_video.frame_rate" }.options
        assertEquals(
            listOf(30, 60, 120, 240),
            allProRates.mapNotNull(CameraCatalog::captureFrameRateFps).distinct(),
        )
        listOf(30, 60, 120, 240).forEach { captureFps ->
            assertContains(allProRates, "${captureFps}fps")
        }
        val playback = highSpeedSettings.first { it.id == "pro_video.playback_fps" }
        assertEquals(CameraCatalog.MATCH_CAPTURE, playback.defaultValue)
        assertTrue(listOf("23.976fps", "24fps", "29.97fps", "30fps", "48fps", "240fps").all { it in playback.options })
        assertEquals(
            listOf("SD 480p", "HD 720p", "FHD", "UHD 4K"),
            highSpeedSettings.first { it.id == "pro_video.resolution" }.options,
        )

        val sixtyFps = highSpeed.copy(
            settingValues = highSpeed.settingValues + ("pro_video.frame_rate" to "60fps"),
        )
        assertEquals(
            listOf("SD 480p", "HD 720p", "FHD", "UHD 4K"),
            CameraCatalog.settingsFor(sixtyFps)
                .first { it.id == "pro_video.resolution" }
                .options,
        )
        assertContains(
            CameraCatalog.settingsFor(CameraModeId.ProVideo, GalaxyDeviceVariant.S26Ultra)
                .first { it.id == "pro_video.resolution" }
                .options,
            "8K",
        )

        val uhd = highSpeed.copy(
            settingValues = highSpeed.settingValues +
                ("pro_video.resolution" to "UHD 4K") +
                ("pro_video.frame_rate" to "30fps"),
        )
        assertEquals(
            listOf(24, 30, 60),
            CameraCatalog.settingsFor(uhd).first { it.id == "pro_video.frame_rate" }.options.mapNotNull(CameraCatalog::captureFrameRateFps).distinct(),
        )
    }

    @Test
    fun `independent playback rates and legacy paired values`() {
        assertEquals(240, CameraCatalog.captureFrameRateFps("240fps/23.976fps playback"))
        assertEquals(23.976, CameraCatalog.playbackFrameRateFps("240fps/23.976fps playback"))
        assertEquals(60, CameraCatalog.captureFrameRateFps("60fps"))
        assertEquals(60.0, CameraCatalog.playbackFrameRateFps("60fps"))
        assertEquals(60, CameraCatalog.captureFrameRateFps("60fps/24fps playback"))
        assertEquals(24.0, CameraCatalog.playbackFrameRateFps("60fps/24fps playback"))

        val settings = CameraCatalog.settingsFor(CameraModeId.ProVideo, GalaxyDeviceVariant.S26Ultra)
        val ids = settings.map { it.id }
        val fps = settings.first { it.id == "pro_video.frame_rate" }
        assertContains(ids, "pro_video.playback_fps")
        assertTrue(fps.options.all { '/' !in it })
        assertContains(fps.options, "120fps")

        val legacy = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
            settingValues = CameraCatalog.defaultSettingValues + ("pro_video.frame_rate" to "60fps"),
        )
        val legacySpec = CameraCatalog.settingsFor(legacy).first { it.id == "pro_video.frame_rate" }
        assertEquals(
            "60fps",
            CameraCatalog.currentValue(legacy, legacySpec),
        )
    }

    @Test
    fun `eight k exposes genuine capture cadences and exact fractional playback pairs`() {
        val caps = CameraCapabilities(
            availableVideoFrameRates = listOf(24, 30),
            availableVideoResolutions = listOf("8K"),
            videoFrameRatesByResolution = mapOf("8K" to listOf(24, 30)),
        )
        val camera = CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
            capabilities = caps,
            settingValues = CameraCatalog.defaultSettingValues +
                ("pro_video.resolution" to "8K"),
        )
        val fps = CameraCatalog.settingsFor(camera)
            .first { it.id == "pro_video.frame_rate" }
            .options

        assertEquals(listOf(24, 30), fps.mapNotNull(CameraCatalog::captureFrameRateFps).distinct())
        val playback = CameraCatalog.settingsFor(camera).first { it.id == "pro_video.playback_fps" }
        assertTrue(listOf("23.976fps", "24fps", "29.97fps", "30fps", "60fps").all { it in playback.options })
    }

    @Test
    fun `slow motion offers every requested constrained output cadence`() {
        val fps = CameraCatalog.settingsFor(CameraModeId.SlowMotion, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "slow_motion.frame_rate" }
        assertEquals(listOf("24fps", "30fps", "48fps", "60fps", "100fps", "120fps", "240fps"), fps.options)
    }

    @Test
    fun `slow motion includes ordinary cadences at their supported resolutions`() {
        val caps = CameraCapabilities(
            availableVideoFrameRates = listOf(24, 30, 60, 120, 240),
            availableVideoResolutions = listOf("FHD", "UHD 4K"),
            videoFrameRatesByResolution = mapOf(
                "FHD" to listOf(24, 30, 60, 120, 240),
                "UHD 4K" to listOf(24, 30),
            ),
        )
        val camera = CameraCatalog.launchCameraState(CameraModeId.SlowMotion).copy(
            capabilities = caps,
        )

        assertEquals(
            listOf("FHD", "UHD 4K"),
            CameraCatalog.settingsFor(camera)
                .first { it.id == "slow_motion.resolution" }
                .options,
        )
    }

    /**
     * The focus ladder is now built once and shared rather than rebuilt per lookup. These pin its
     * exact shape, because the dial's feel is a function of the rung count: the reducer converts a
     * nudge into an index into this list, so adding, removing or reformatting a rung silently
     * changes how far one detent moves the lens.
     */
    @Test
    fun `focus ladder keeps AF plus exactly 201 rungs from 0_000 to 1_000`() {
        val focus = CameraCatalog.settingsFor(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "pro.manual_focus" }
            .options

        assertEquals(202, focus.size)
        assertEquals("AF", focus[0])
        assertEquals("0.000", focus[1])
        assertEquals("1.000", focus.last())
        assertEquals("0.500", focus[101])
        assertEquals("0.005", focus[2])
    }

    /**
     * The Pro EV dialer, exactly as the native camera ships it: the 81-entry exposure_value
     * array, -4.0..+4.0 at the hardware's own 0.1 step, spelled the native way ("0.0" at the
     * midpoint, signed elsewhere), and with NO Auto rung — the native dial has a reset-to-0.0
     * affordance instead, and EV authority is governed by the ISO/shutter Auto states.
     */
    @Test
    fun `pro exposure ladder has 81 numeric values and Auto`() {
        val ev = CameraCatalog.settingsFor(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "pro.exposure_value" }
            .options

        assertEquals(82, ev.size)
        assertEquals("-4.0", ev.first())
        assertEquals("0.0", ev[40])
        assertEquals("+4.0", ev[ev.lastIndex - 1])
        assertEquals("Auto", ev.last())
        // Exactly one tenth between neighbours, all the way across.
        ev.mapNotNull { it.replace("+", "").toDoubleOrNull() }.zipWithNext { a, b ->
            assertTrue(abs(b - a - 0.1) < 1e-9, "$a -> $b is not a 0.1 EV step")
        }
    }

    /** The quick EV bar every non-Pro mode shows natively: the same array's middle 41 entries. */
    @Test
    fun `photo exposure ladder matches the circular pro dial`() {
        val photo = CameraCatalog.settingsFor(CameraModeId.Photo, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "photo.exposure_compensation" }.options
        val pro = CameraCatalog.settingsFor(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "pro.exposure_value" }.options
        assertEquals(pro, photo)
    }

    /**
     * The ISO dial, exactly as the native camera ships it: Auto plus
     * MakerParameter.SENSOR_SENSITIVITY_ARRAY's fifteen values — third-stops from 50 to 800,
     * then whole stops. Pinned as a full-table equality: the count is the detent distance, the
     * values are the photographer's vocabulary, and both must match the stock Pro dial verbatim.
     */
    @Test
    fun `iso ladder is the native fifteen-value table`() {
        val iso = CameraCatalog.settingsFor(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "pro.iso" }
            .options

        assertEquals(
            listOf(
                "Auto", "25", "32", "40", "50", "64", "80", "100", "125", "160", "200", "250", "320",
                "400", "500", "640", "800", "1600", "3200",
            ),
            iso,
        )
    }

    /** ISO is the one exposure control with no mode-dependent clamp — Pro Video matches Pro exactly. */
    @Test
    fun `pro video iso ladder matches pro`() {
        val pro = CameraCatalog.settingsFor(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "pro.iso" }.options
        val proVideo = CameraCatalog.settingsFor(CameraModeId.ProVideo, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "pro_video.iso" }.options
        assertEquals(pro, proVideo)
    }

    /**
     * The shutter dial, exactly as the native camera ships it: Auto plus
     * MakerParameter.EXPOSURE_TIME_ARRAY's 37 speeds, each label parsing back to the native
     * table's exact nanosecond entry. A hand-made list, copied — not generated.
     */
    @Test
    fun `shutter ladder is the native 37-entry table`() {
        val shutter = CameraCatalog.settingsFor(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "pro.shutter_speed" }
            .options

        assertEquals(
            listOf(
                "Auto",
                "1/24000", "1/16000", "1/12000", "1/8000", "1/6000", "1/4000", "1/3000", "1/2000",
                "1/1500", "1/1000", "1/750", "1/500", "1/350", "1/250", "1/180", "1/125", "1/90",
                "1/60", "1/50", "1/45", "1/30", "1/20", "1/15", "1/10", "1/8", "1/6", "1/4",
                "0.3\"", "0.5\"", "1\"", "2\"", "4\"", "8\"", "10\"", "15\"", "20\"", "30\"",
            ),
            shutter,
        )
        assertEquals(null, CameraCatalog.shutterOptionNanos("Auto"))
        // Each label IS its native nanosecond value — the label is what reaches the request.
        val nativeNanos = listOf(
            41_667L, 62_500L, 83_333L, 125_000L, 166_667L, 250_000L, 333_333L, 500_000L,
            666_667L, 1_000_000L, 1_333_333L, 2_000_000L, 2_857_143L, 4_000_000L, 5_555_556L,
            8_000_000L, 11_111_111L, 16_666_667L, 20_000_000L, 22_222_222L, 33_333_333L,
            50_000_000L, 66_666_667L, 100_000_000L, 125_000_000L, 166_666_667L, 250_000_000L,
            300_000_000L, 500_000_000L, 1_000_000_000L, 2_000_000_000L, 4_000_000_000L,
            8_000_000_000L, 10_000_000_000L, 15_000_000_000L, 20_000_000_000L, 30_000_000_000L,
        )
        assertEquals(nativeNanos, shutter.drop(1).map { CameraCatalog.shutterOptionNanos(it) })
    }

    /**
     * The native video rule (ProUtil.getMaxVideoShutterSpeed): the slowest video rung is the
     * longest table entry not exceeding one frame period, and the fast end is the vendor floor.
     * Pro Video at 30 fps must therefore read exactly 1/12000 .. 1/30 — the range the stock
     * camera shows — once the capability floor is applied.
     */
    @Test
    fun `pro video shutter ladder is clipped to the frame period`() {
        // Rounded periods, matching videoShutterCapNs: the native rule admits the entry that IS
        // one frame period, and 1/60 spells 16666667 ns where truncating division says 16666666.
        val caps = CameraCapabilities(exposureMinNs = 83_333L, exposureMaxNs = 150_001_124L)
        val at30 = CameraCatalog.settingsFor(
            CameraModeId.ProVideo, GalaxyDeviceVariant.S26Ultra, emptyList(), caps,
            videoShutterCapNs = 33_333_333L,
        ).first { it.id == "pro_video.shutter_speed" }.options
        assertEquals("Auto", at30.first())
        assertEquals("1/12000", at30[1])
        assertEquals("1/30", at30.last())
        assertEquals(20, at30.size, "Auto + 1/12000..1/30 is 19 rungs on the native table")

        val at60 = CameraCatalog.settingsFor(
            CameraModeId.ProVideo, GalaxyDeviceVariant.S26Ultra, emptyList(), caps,
            videoShutterCapNs = 16_666_667L,
        ).first { it.id == "pro_video.shutter_speed" }.options
        assertEquals("1/60", at60.last())

        val at120 = CameraCatalog.settingsFor(
            CameraModeId.ProVideo, GalaxyDeviceVariant.S26Ultra, emptyList(), caps,
            videoShutterCapNs = 8_333_333L,
        ).first { it.id == "pro_video.shutter_speed" }.options
        assertEquals("1/125", at120.last(), "120 fps admits 1/125 as the longest entry within 8.33 ms")
    }

    /** videoShutterCapNs derives the frame period from the mode's own frame-rate setting. */
    @Test
    fun `videoShutterCapNs follows the pro video frame rate setting`() {
        val base = CameraCatalog.launchCameraState(CameraModeId.ProVideo)
        assertEquals(33_333_333L, CameraCatalog.videoShutterCapNs(base), "default 30fps")
        val at60 = base.copy(settingValues = base.settingValues + ("pro_video.frame_rate" to "60fps"))
        assertEquals(16_666_667L, CameraCatalog.videoShutterCapNs(at60))
        val photo = CameraCatalog.launchCameraState(CameraModeId.Pro)
        assertEquals(null, CameraCatalog.videoShutterCapNs(photo), "photo modes carry no frame clamp")
    }

    /**
     * EVERY SLIDER'S DEFAULT MUST NAME A REAL RUNG. This is the invariant whose absence let the
     * shutter default sit off its own ladder: the value ladders are GENERATED, so a hand-written
     * default silently stops being a member the moment the generator's spacing changes, and the
     * reducer reads the miss as index 0 — which is "Auto" on three of these four scales and the
     * fastest shutter on the fourth.
     */
    @Test
    fun `every slider default names an option on its own ladder`() {
        GalaxyDeviceVariant.entries.forEach { variant ->
            CameraModeId.entries.forEach { mode ->
                CameraCatalog.settingsFor(mode, variant)
                    .filter { it.kind == CameraSettingKind.Slider }
                    .forEach { spec ->
                        assertTrue(
                            spec.defaultValue in spec.options,
                            "$variant/$mode ${spec.id} default '${spec.defaultValue}' is not on its ladder",
                        )
                    }
            }
        }
    }

    /** Samsung's native manual table plus the three housing-specific automatic modes. */
    @Test
    fun `white balance ladder is the native 100K table followed by both auto modes`() {
        val wb = CameraCatalog.settingsFor(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "pro.white_balance" }
            .options

        assertEquals(CameraCatalog.WB_LADDER_RUNGS + 3, wb.size)
        assertEquals("2300K", wb.first())
        assertEquals("10000K", wb[CameraCatalog.WB_LADDER_RUNGS - 1])
        assertEquals(CameraCatalog.WB_AUTO_CONTINUOUS, wb[CameraCatalog.WB_LADDER_RUNGS])
        assertEquals(CameraCatalog.WB_AUTO_UNDERWATER, wb[CameraCatalog.WB_LADDER_RUNGS + 1])
        assertEquals(CameraCatalog.WB_AUTO_SHUTTER, wb.last())
        val kelvin = wb.take(CameraCatalog.WB_LADDER_RUNGS).map { it.removeSuffix("K").toInt() }
        assertTrue(kelvin.zipWithNext().all { (a, b) -> b - a == 100 })

        val proVideo = CameraCatalog.settingsFor(CameraModeId.ProVideo, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "pro_video.white_balance" }.options
        assertEquals(wb, proVideo, "the WB scale is identical in every Pro mode")
    }

    /** The Auto readouts snap metered values onto the dial by linear distance. */
    @Test
    fun `metered values snap to the nearest rung`() {
        val wbOptions = listOf("5000K", "5600K", "5700K", CameraCatalog.WB_AUTO_CONTINUOUS)
        assertEquals("5600K", CameraCatalog.nearestWhiteBalanceOption(5649, wbOptions))
        assertEquals("5700K", CameraCatalog.nearestWhiteBalanceOption(5651, wbOptions))
        assertEquals("5000K", CameraCatalog.nearestWhiteBalanceOption(40, wbOptions))
        assertEquals(null, CameraCatalog.nearestWhiteBalanceOption(5000, listOf(CameraCatalog.WB_AUTO_CONTINUOUS)))
        // ...and findNearestShutterSpeed (linear nanosecond distance over the visible options).
        val options = listOf("Auto", "1/12000", "1/8000", "1/6000", "1/30")
        assertEquals("1/8000", CameraCatalog.nearestShutterOption(126_000L, options))
        assertEquals("1/12000", CameraCatalog.nearestShutterOption(50_000L, options))
        assertEquals("1/30", CameraCatalog.nearestShutterOption(1_000_000_000L, options))
        assertEquals(null, CameraCatalog.nearestShutterOption(1_000L, listOf("Auto")))
    }

    @Test
    fun `metered lookups preserve dial order at ties and handle extreme values`() {
        val full = CameraCatalog.whiteBalanceLadder
        val manual = full.mapNotNull { option -> option.removeSuffix("K").toIntOrNull()?.let { it to option } }
        for (kelvin in 2200..10100) {
            val expected = manual.minBy { kotlin.math.abs(it.first - kelvin) }.second
            assertEquals(expected, CameraCatalog.nearestWhiteBalanceOption(kelvin, full))
        }
        val reversed = listOf("5700K", "5600K", "Auto")
        assertEquals("5700K", CameraCatalog.nearestWhiteBalanceOption(5650, reversed))
        assertEquals("5600K", CameraCatalog.nearestWhiteBalanceOption(Int.MIN_VALUE, reversed))
        assertEquals("10000K", CameraCatalog.nearestWhiteBalanceOption(Int.MAX_VALUE, full))
        val customShutters = listOf("bad", "1s", "2/4", "Auto")
        assertEquals("1s", CameraCatalog.nearestShutterOption(750_000_000L, customShutters))
        assertEquals("2/4", CameraCatalog.nearestShutterOption(Long.MIN_VALUE, customShutters))
        assertEquals("1s", CameraCatalog.nearestShutterOption(Long.MAX_VALUE, customShutters))
    }

    /** The reusable metered snap remains correct, although circular controls do not jump to it. */
    @Test
    fun `metered seed lands on the rung nearest the live value`() {
        val camera = CameraCatalog.launchCameraState(CameraModeId.Pro).copy(
            meteredExposure = MeteredExposure(iso = 137, shutterNs = 5_000_000L, wbKelvin = 5_649),
        )
        val settings = CameraCatalog.settingsFor(camera)
        val iso = settings.first { it.id == "pro.iso" }
        val shutter = settings.first { it.id == "pro.shutter_speed" }
        val wb = settings.first { it.id == "pro.white_balance" }

        assertEquals("125", CameraCatalog.meteredSeedValue(camera, iso), "137 sits nearest 125 linearly")
        assertEquals("1/180", CameraCatalog.meteredSeedValue(camera, shutter), "5.0ms sits nearest 1/180")
        val wbSeed = CameraCatalog.meteredSeedValue(camera, wb)
        assertTrue(wbSeed in wb.options && wbSeed != "Auto", "WB seed must be a real rung")
        val seedKelvin = wbSeed!!.removeSuffix("K").toInt()
        assertTrue(
            kotlin.math.abs(seedKelvin - 5_649) <= 50,
            "WB seed $wbSeed must sit within half a rung of the metered 5649",
        )

        val blind = camera.copy(meteredExposure = MeteredExposure())
        assertEquals(null, CameraCatalog.meteredSeedValue(blind, iso), "no telemetry, no seed")
    }

    /**
     * The EV authority rule, matched to what THIS app's sensor honours: our lone-manual-axis
     * implementation turns AE fully off (the vendor priority channel the native app uses is
     * closed to third parties), so the compensation index is dead the moment EITHER axis is
     * manual — and the dial must lock right there, in agreement with the controller's `!aeOff`
     * write gate, rather than at the native UI's both-manual boundary.
     */
    @Test
    fun `ev meter locks whenever either iso or shutter is manual`() {
        val base = CameraCatalog.launchCameraState(CameraModeId.Pro)
        val ev = CameraCatalog.settingsFor(base).first { it.id == "pro.exposure_value" }

        assertTrue(!CameraCatalog.evMeterLocked(base, ev), "defaults are Auto/Auto — EV live")
        val isoOnly = base.copy(settingValues = base.settingValues + ("pro.iso" to "400"))
        assertTrue(
            CameraCatalog.evMeterLocked(isoOnly, ev),
            "lone manual ISO turns AE off here, so EV must lock with it",
        )
        val both = isoOnly.copy(settingValues = isoOnly.settingValues + ("pro.shutter_speed" to "1/60"))
        assertTrue(CameraCatalog.evMeterLocked(both, ev), "full manual locks the EV meter")
        // Photo mode has no iso/shutter settings at all — EV is always live there.
        val photo = CameraCatalog.launchCameraState(CameraModeId.Photo)
        val photoEv = CameraCatalog.settingsFor(photo).first { it.id == "photo.exposure_compensation" }
        assertTrue(!CameraCatalog.evMeterLocked(photo, photoEv))
    }

    /**
     * Capability arrival must re-spell stored values onto the CLIPPED ladders. Persistence snaps
     * against the full native tables, so a real native rung the probed window removes ("0.5\"" on
     * a 0.15 s live ceiling) would otherwise sit unfound at runtime and resolve from index 0.
     */
    @Test
    fun `capability arrival re-snaps stored values onto the clipped ladders`() {
        val caps = CameraCapabilities(exposureMinNs = 83_333L, exposureMaxNs = 150_001_124L)
        val base = CameraCatalog.launchCameraState(CameraModeId.Pro)
        val camera = base.copy(
            capabilities = caps,
            settingValues = base.settingValues +
                mapOf("pro.shutter_speed" to "0.5\"", "pro.iso" to "400", "pro.white_balance" to "Auto"),
        )

        val resnapped = CameraCatalog.resnapToClippedLadders(camera)
        assertEquals(
            "1/8",
            resnapped.settingValues["pro.shutter_speed"],
            "an off-clip rung must land on the nearest surviving one",
        )
        assertEquals("400", resnapped.settingValues["pro.iso"], "on-ladder values pass through")
        assertEquals(
            CameraCatalog.WB_AUTO_CONTINUOUS,
            resnapped.settingValues["pro.white_balance"],
            "legacy Auto migrates to its exact behavioural successor",
        )
        // Idempotent: a second pass changes nothing.
        assertEquals(resnapped.settingValues, CameraCatalog.resnapToClippedLadders(resnapped).settingValues)
    }

    /**
     * The single shutter parser. Its whole reason for existing is that three near-copies used to
     * disagree, and a label one accepted and another rejected became a manual-looking HUD over an
     * auto-exposing sensor.
     */
    @Test
    fun `shutter labels parse identically whatever spelling they arrive in`() {
        assertEquals(125_000L, CameraCatalog.shutterOptionNanos("1/8000"))
        assertEquals(2_000_000_000L, CameraCatalog.shutterOptionNanos("2\""))
        assertEquals(2_000_000_000L, CameraCatalog.shutterOptionNanos("2s"))
        assertEquals(2_000_000_000L, CameraCatalog.shutterOptionNanos("2"))
        assertEquals(300_000_000L, CameraCatalog.shutterOptionNanos("0.3\""))
        assertEquals(300_000_000L, CameraCatalog.shutterOptionNanos("0.3"))
        assertEquals(500_000_000L, CameraCatalog.shutterOptionNanos("1/2"))
        assertEquals(null, CameraCatalog.shutterOptionNanos("1/0"))
        assertEquals(null, CameraCatalog.shutterOptionNanos("banana"))
        assertEquals(null, CameraCatalog.shutterOptionNanos(""))
    }

    /** Clipping may shorten a ladder but must never delete "Auto" where the scale has one. */
    @Test
    fun `capability clipping keeps Auto on every clipped ladder`() {
        val caps = CameraCapabilities(
            isoMin = 100,
            isoMax = 800,
            exposureMinNs = 83_333L,
            exposureMaxNs = 150_001_124L,
            evMin = -2.0,
            evMax = 2.0,
        )
        val clipped = CameraCatalog.settingsFor(
            CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra, listOf("1x"), caps,
        )

        listOf("pro.iso", "pro.shutter_speed", "pro.white_balance").forEach { id ->
            val spec = requireNotNull(clipped.firstOrNull { it.id == id }) {
                "$id was clipped out of existence"
            }
            assertTrue(spec.options.isNotEmpty(), "$id lost every option")
        }
        assertEquals("Auto", clipped.first { it.id == "pro.iso" }.options.first())
        assertEquals("Auto", clipped.first { it.id == "pro.shutter_speed" }.options.first())
        val clippedWb = clipped.first { it.id == "pro.white_balance" }.options
        assertEquals("2300K", clippedWb.first())
        assertEquals(CameraCatalog.WB_AUTO_CONTINUOUS, clippedWb[clippedWb.lastIndex - 2])
        assertEquals(CameraCatalog.WB_AUTO_UNDERWATER, clippedWb[clippedWb.lastIndex - 1])
        assertEquals(CameraCatalog.WB_AUTO_SHUTTER, clippedWb.last())
        // The native fast floor (the vendor characteristic's 1/12000) trims the two rungs the
        // stock dial never shows either.
        val shutter = clipped.first { it.id == "pro.shutter_speed" }.options
        assertEquals("1/12000", shutter[1], "the native floor starts the dial at 1/12000")
        assertEquals("1/8", shutter.last(), "the public 0.15s live ceiling ends the photo dial at 1/8")
        // The ISO clip narrows by value, exactly as the native findNearestIso clamp would.
        val iso = clipped.first { it.id == "pro.iso" }.options
        assertEquals(listOf("Auto", "100", "125", "160", "200", "250", "320", "400", "500", "640", "800"), iso)
        // EV has no Auto natively; a device whose window is the public +/-2.0 clips the Pro dial
        // to the middle 41 with its endpoints exact (20 * 0.1 is exact in IEEE-754), and the
        // clipped default stays "0.0".
        val ev = clipped.first { it.id == "pro.exposure_value" }
        assertEquals(42, ev.options.size)
        assertEquals("-2.0", ev.options.first())
        assertEquals("+2.0", ev.options[ev.options.lastIndex - 1])
        assertEquals("Auto", ev.options.last())
        assertEquals("0.0", ev.defaultValue)
    }

    /**
     * Guards the memoisation itself: a cached profile must be indistinguishable from a fresh one.
     * Sharing an instance is only safe while nothing downstream mutates it, so if a future change
     * makes these lists mutable this test is the tripwire.
     */
    @Test
    fun `repeated catalog lookups return equal profiles`() {
        val first = CameraCatalog.profile(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra)
        val second = CameraCatalog.profile(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra)

        assertEquals(first, second)
        assertEquals(first.settings.map { it.id }, second.settings.map { it.id })
        assertEquals(
            first.settings.map { it.options },
            second.settings.map { it.options },
        )
    }

    @Test
    fun `capability clipping still applies after repeated lookups`() {
        val caps = CameraCapabilities(isoMin = 100, isoMax = 800)
        val lenses = listOf("0.6x", "1x")

        val a = CameraCatalog.settingsFor(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra, lenses, caps)
        val b = CameraCatalog.settingsFor(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra, lenses, caps)
        val unclipped = CameraCatalog.settingsFor(CameraModeId.Pro, GalaxyDeviceVariant.S26Ultra, lenses, null)

        assertEquals(a, b)
        val clippedIso = a.first { it.id == "pro.iso" }.options
        val fullIso = unclipped.first { it.id == "pro.iso" }.options
        assertTrue(clippedIso.size < fullIso.size, "capability clipping must survive caching")
        assertEquals(lenses, a.first { it.id.endsWith(".lens") }.options)
    }

    @Test
    fun `slow motion restores the legacy 30 fps silent output while video keeps match capture`() {
        assertEquals("30fps", CameraCatalog.SLOW_MOTION_PLAYBACK_DEFAULT)
        assertEquals(CameraCatalog.SLOW_MOTION_PLAYBACK_DEFAULT, CameraCatalog.defaultSettingValues["slow_motion.playback_fps"])
        assertEquals("Off", CameraCatalog.defaultSettingValues["slow_motion.audio_recording"])
        assertEquals(CameraCatalog.MATCH_CAPTURE, CameraCatalog.defaultSettingValues["video.playback_fps"])
        assertEquals(CameraCatalog.MATCH_CAPTURE, CameraCatalog.defaultSettingValues["pro_video.playback_fps"])
        assertEquals("On", CameraCatalog.defaultSettingValues["video.audio_recording"])
        val playback = CameraCatalog.settingsFor(CameraModeId.SlowMotion, GalaxyDeviceVariant.S26Ultra)
            .first { it.id == "slow_motion.playback_fps" }
        assertTrue(CameraCatalog.MATCH_CAPTURE in playback.options, "Match capture stays selectable")
    }

    @Test
    fun `slow motion output never plays faster than it was captured`() {
        assertEquals(24.0, CameraCatalog.effectivePlaybackFps(CameraModeId.SlowMotion, "30fps", 24))
        assertEquals(30.0, CameraCatalog.effectivePlaybackFps(CameraModeId.SlowMotion, "30fps", 30))
        assertEquals(30.0, CameraCatalog.effectivePlaybackFps(CameraModeId.SlowMotion, "30fps", 240))
        assertEquals(29.97, CameraCatalog.effectivePlaybackFps(CameraModeId.SlowMotion, "29.97fps", 120))
        assertEquals(48.0, CameraCatalog.effectivePlaybackFps(CameraModeId.SlowMotion, CameraCatalog.MATCH_CAPTURE, 48))
        assertEquals(30.0, CameraCatalog.effectivePlaybackFps(CameraModeId.Video, "30fps", 24))
        assertEquals(60.0, CameraCatalog.effectivePlaybackFps(CameraModeId.ProVideo, "60fps", 30))
        assertEquals(24.0, CameraCatalog.effectivePlaybackFps(CameraModeId.ProVideo, CameraCatalog.MATCH_CAPTURE, 24))
    }

    @Test
    fun `slow motion offers 48 and 100 fps wherever their 60 and 120 fps source is probed`() {
        assertEquals(60, CameraCatalog.slowMotionSourceFps(48))
        assertEquals(120, CameraCatalog.slowMotionSourceFps(100))
        assertEquals(60, CameraCatalog.slowMotionSourceFps(60))
        assertEquals(240, CameraCatalog.slowMotionSourceFps(240))
        val caps = CameraCapabilities(
            availableVideoFrameRates = listOf(24, 30, 60, 120, 240),
            availableVideoResolutions = listOf("FHD", "UHD 4K"),
            videoFrameRatesByResolution = mapOf("FHD" to listOf(24, 30, 60, 120, 240), "UHD 4K" to listOf(24, 30, 60)),
        )
        fun rates(mode: CameraModeId, prefix: String, size: String, capabilities: CameraCapabilities = caps): List<String> {
            val camera = CameraCatalog.launchCameraState(mode).let {
                it.copy(capabilities = capabilities, settingValues = it.settingValues + ("$prefix.resolution" to size))
            }
            return CameraCatalog.settingsFor(camera).single { it.id == "$prefix.frame_rate" }.options
        }
        assertEquals(listOf("24fps", "30fps", "48fps", "60fps", "100fps", "120fps", "240fps"),
            rates(CameraModeId.SlowMotion, "slow_motion", "FHD"))
        assertEquals(listOf("24fps", "30fps", "48fps", "60fps"), rates(CameraModeId.SlowMotion, "slow_motion", "UHD 4K"))
        // Video's capture menu stays exactly what the recorder probed.
        assertEquals(listOf("24fps", "30fps", "60fps", "120fps", "240fps"), rates(CameraModeId.Video, "video", "FHD"))
        // A UHD source recorded only through a qualified direct profile cannot feed frame selection.
        val profiled = caps.copy(
            videoFrameRatesByResolution = caps.videoFrameRatesByResolution + ("UHD 4K" to listOf(30, 60, 120)),
            verifiedDirectUhdRates = setOf(60, 120),
        )
        assertEquals(listOf("30fps", "60fps", "120fps"), rates(CameraModeId.SlowMotion, "slow_motion", "UHD 4K", profiled))
        // A saved 48 or 100 stays selected when the probe arrives instead of silently becoming 60.
        for (saved in listOf("48fps", "100fps")) {
            val camera = CameraCatalog.launchCameraState(CameraModeId.SlowMotion).let {
                it.copy(capabilities = caps, settingValues = it.settingValues +
                    mapOf("slow_motion.resolution" to "FHD", "slow_motion.frame_rate" to saved))
            }
            assertEquals(saved, CameraCatalog.resnapToClippedLadders(camera).settingValues["slow_motion.frame_rate"])
        }
    }

    @Test
    fun `slow motion falls back to its highest offered capture rate`() {
        val caps = CameraCapabilities(
            availableVideoFrameRates = listOf(24, 30),
            availableVideoResolutions = listOf("FHD"),
            videoFrameRatesByResolution = mapOf("FHD" to listOf(24, 30)),
        )
        val camera = CameraCatalog.launchCameraState(CameraModeId.SlowMotion).let {
            it.copy(capabilities = caps, settingValues = it.settingValues + ("slow_motion.resolution" to "FHD"))
        }
        assertEquals("60fps", camera.settingValues["slow_motion.frame_rate"])
        val fps = CameraCatalog.settingsFor(camera).single { it.id == "slow_motion.frame_rate" }
        assertEquals("30fps", fps.defaultValue)
        assertEquals("30fps", CameraCatalog.currentValue(camera, fps))
        val s24 = camera.copy(capabilities = CameraCapabilities(galaxyS24VideoModes = true, videoCaptureLens = "1x",
            videoFrameRatesByResolution = mapOf("FHD" to listOf(120, 240))))
        assertEquals("240fps", CameraCatalog.settingsFor(s24).single { it.id == "slow_motion.frame_rate" }.defaultValue)
    }

    @Test fun `native LOG at UHD 60 keeps its own pipeline over a verified direct UHD route`() {
        val caps = CameraCapabilities(availableVideoResolutions = listOf("UHD 4K"),
            videoFrameRatesByResolution = mapOf("UHD 4K" to listOf(30, 60)), verifiedDirectUhdRates = setOf(60),
            nativeLogFrameRates = setOf(30, 60))
        fun iso(log: String) = CameraCatalog.settingsFor(CameraCatalog.launchCameraState(CameraModeId.ProVideo).copy(
            capabilities = caps, settingValues = mapOf("pro_video.resolution" to "UHD 4K",
                "pro_video.frame_rate" to "60fps", "pro_video.log" to log))).single { it.id == "pro_video.iso" }
        // The direct UHD route forces automatic exposure; native LOG keeps manual ISO.
        assertEquals(listOf("Auto"), iso("Off").options)
        assertTrue(iso("On").options.size > 1)
    }
}


