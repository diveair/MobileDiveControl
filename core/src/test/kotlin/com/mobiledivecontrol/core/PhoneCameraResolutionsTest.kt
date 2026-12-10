package com.mobiledivecontrol.core

import kotlin.test.*

class PhoneCameraResolutionsTest {
    @Test fun regionalModelsMatchWithoutConfusingThePlusUltraOrAnotherMaker() {
        val s25 = PhoneCameraResolutions.forDevice("samsung", "SM-S931W")
        assertEquals("Galaxy S25", s25.modelName)
        assertSame(s25, PhoneCameraResolutions.forDevice("Samsung", "SM-S931B/DS"))
        assertEquals("Galaxy S25+", PhoneCameraResolutions.forDevice("Samsung", "SM-S936U1").modelName)
        assertEquals("Galaxy S25 Ultra", PhoneCameraResolutions.forDevice("Samsung", "SM-S938U1").modelName)
        assertNotSame(s25, PhoneCameraResolutions.forDevice("another maker", "SM-S931W"))
        assertEquals("Pixel 8 Pro", PhoneCameraResolutions.forDevice("Google", "Pixel 8 Pro").modelName)
        assertTrue(s25.allowsPhoto("50MP"))
        assertTrue(s25.allowsPhoto("9MP")) // Camera2 ID 3 exposes 3392 × 2544.
        assertTrue(s25.allowsPhoto("24MP")) // Stock Expert RAW exposes this class.
        assertTrue(s25.requiresPublic8K)
        assertEquals(2992 to 2992, s25.jpegSize("12MP", "1:1"))
        assertEquals(5712 to 4284, s25.jpegSize("24MP", "4:3"))
        assertEquals(8160 to 4592, s25.jpegSize("50MP", "16:9"))
        assertFalse(s25.allowsPhoto("200MP"))
        assertFalse("UHD 4K" in PhoneCameraResolutions.forDevice("Samsung", "SM-A146U").videoLabels)
    }

    @Test fun anEmptyProductionProbeOffersNoSizesAndCannotStartRecording() {
        val pending = CameraCapabilities(enforceResolutionList = true)
        for (mode in CameraModeId.entries.filter { it.captureType == CameraCaptureType.Video }) {
            val camera = CameraCatalog.launchCameraState(mode).copy(capabilities = pending)
            assertFalse(CameraCatalog.settingsFor(camera).any { it.id.endsWith(".resolution") }, mode.name)
            assertFalse(ControlReducer().reduce(AppState(camera = camera), CameraCommand.StartVideoRecording).state.camera.recording)
        }
        val photo = CameraCatalog.launchCameraState(CameraModeId.Photo).copy(capabilities = pending)
        assertFalse(CameraCatalog.settingsFor(photo).any { it.id.endsWith(".megapixels") })
        val hyper = CameraCatalog.launchCameraState(CameraModeId.Hyperlapse).copy(capabilities =
            pending.copy(availableVideoResolutions = listOf("UHD 4K"), timeLapseResolutions = listOf("FHD")))
        assertEquals(listOf("FHD"), CameraCatalog.settingsFor(hyper).single { it.id == "hyperlapse.resolution" }.options)
    }

    /** MP-02: before the first probe, or with no probed photo size, the shutter still reaches the camera. */
    @Test fun theHousingShutterIsNeverASilentNoOpWhenNoPhotoSizeIsListed() {
        val permitted = PermissionsState(camera = true)
        val pending = CameraCapabilities(enforceResolutionList = true)
        val probedWithoutStills = pending.copy(availableVideoResolutions = listOf("FHD"))
        for (capabilities in listOf(pending, probedWithoutStills)) {
            for (mode in listOf(CameraModeId.Photo, CameraModeId.Portrait, CameraModeId.Pro, CameraModeId.ExpertRaw,
                CameraModeId.Night, CameraModeId.Food)) {
                val camera = CameraCatalog.launchCameraState(mode).copy(capabilities = capabilities)
                val reduction = ControlReducer().reduce(AppState(camera = camera, permissions = permitted), CameraCommand.CapturePhoto)
                assertEquals(listOf<PlatformEffect>(PlatformEffect.ExecuteCamera(CameraCommand.CapturePhoto)), reduction.effects, mode.name)
                assertEquals(camera.captureCounter + 1, reduction.state.camera.captureCounter, mode.name)
            }
        }
        val denied = ControlReducer().reduce(AppState(camera = CameraCatalog.launchCameraState(CameraModeId.Photo)
            .copy(capabilities = pending)), CameraCommand.CapturePhoto)
        assertTrue(denied.effects.none { it is PlatformEffect.ExecuteCamera })
        assertEquals("Camera Permission: Disabled", denied.state.lastWarning)
    }

    @Test fun aSavedEightKSelectionFallsBackToACurrentlyRecordableSize() {
        val rates = mapOf("FHD" to listOf(30, 120), "UHD 4K" to listOf(30, 60, 120))
        val capabilities = CameraCapabilities(
            enforceResolutionList = true,
            availableVideoResolutions = rates.keys.toList(),
            availableVideoFrameRates = listOf(30, 60, 120),
            videoFrameRatesByResolution = rates,
        )
        for (mode in listOf(CameraModeId.Video, CameraModeId.ProVideo, CameraModeId.SlowMotion)) {
            val initial = CameraCatalog.launchCameraState(mode)
            val id = CameraCatalog.settingsFor(initial).single { it.id.endsWith(".resolution") }.id
            val camera = initial.copy(capabilities = capabilities, settingValues = initial.settingValues + (id to "8K"))
            val setting = CameraCatalog.settingsFor(camera).single { it.id == id }
            assertFalse("8K" in setting.options)
            assertTrue(CameraCatalog.currentValue(camera, setting) in rates.keys)
        }
    }
}
