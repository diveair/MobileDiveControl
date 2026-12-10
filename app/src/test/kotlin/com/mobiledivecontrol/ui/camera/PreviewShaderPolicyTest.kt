package com.mobiledivecontrol.ui.camera

import com.mobiledivecontrol.core.CameraCatalog
import com.mobiledivecontrol.core.CameraModeId
import com.mobiledivecontrol.core.GalaxyDeviceVariant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PreviewShaderPolicyTest {
    private val directModes = setOf(CameraModeId.Food, CameraModeId.Night, CameraModeId.Panorama, CameraModeId.Video)

    private fun exposesAssistSetting(mode: CameraModeId, variant: GalaxyDeviceVariant) =
        CameraCatalog.settingsFor(mode, variant).any {
            it.id.endsWith(".focus_peaking") || it.id.endsWith(".exposure_display")
        }

    @Test fun `on a TextureView only modes without a live shader control drop the GL effect`() {
        for (variant in GalaxyDeviceVariant.entries) {
            for (mode in CameraModeId.entries) {
                val required = previewShaderRequired(mode, exposesAssistSetting(mode, variant), 30, surfaceViewPreview = false)
                assertEquals(mode !in directModes, required, "$mode on $variant")
            }
        }
    }

    @Test fun `Video above 30 fps keeps the effect on a TextureView too`() {
        for (fps in listOf(24, 25, 30)) {
            assertEquals(false, previewShaderRequired(CameraModeId.Video, false, fps, surfaceViewPreview = false), "$fps")
        }
        for (fps in listOf(48, 50, 53, 60, 100, 120)) {
            assertTrue(previewShaderRequired(CameraModeId.Video, false, fps, surfaceViewPreview = false), "$fps")
        }
        for (mode in directModes - CameraModeId.Video) {
            assertEquals(false, previewShaderRequired(mode, false, 60, surfaceViewPreview = false), "$mode")
        }
    }

    @Test fun `a SurfaceView keeps the GL effect in every mode at every rate`() {
        for (variant in GalaxyDeviceVariant.entries) for (mode in CameraModeId.entries) for (fps in listOf(24, 30, 60, 120)) {
            assertTrue(previewShaderRequired(mode, exposesAssistSetting(mode, variant), fps, surfaceViewPreview = true), "$mode $fps on $variant")
        }
    }

    @Test fun `assist-capable and portrait modes keep the effect`() {
        val keep = listOf(
            CameraModeId.ProVideo, CameraModeId.Pro, CameraModeId.Photo, CameraModeId.ExpertRaw,
            CameraModeId.Hyperlapse, CameraModeId.SlowMotion, CameraModeId.PortraitVideo, CameraModeId.Portrait,
        )
        for (variant in GalaxyDeviceVariant.entries) for (mode in keep) for (surfaceView in listOf(false, true)) {
            assertTrue(previewShaderRequired(mode, exposesAssistSetting(mode, variant), 30, surfaceView), "$mode on $variant")
        }
    }

    @Test fun `a direct mode that gains an assist setting keeps the effect`() {
        for (mode in directModes) for (surfaceView in listOf(false, true)) {
            assertTrue(previewShaderRequired(mode, exposesAssistSetting = true, captureFps = 30, surfaceViewPreview = surfaceView), "$mode")
        }
    }
}
