package com.mobiledivecontrol.ui.camera

import android.hardware.camera2.CameraMetadata
import androidx.camera.core.DynamicRange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class VideoDynamicRangePolicyTest {
    @Test
    fun `LOG never substitutes public HLG even when supported`() {
        assertEquals(
            DynamicRange.SDR,
            VideoDynamicRangePolicy.select(
                requestedMode = "LOG",
                supported = setOf(DynamicRange.SDR, DynamicRange.HLG_10_BIT),
            ),
        )
    }

    @Test
    fun `unsupported or unrequested wide range stays SDR`() {
        assertEquals(
            DynamicRange.SDR,
            VideoDynamicRangePolicy.select("LOG", setOf(DynamicRange.SDR)),
        )
        assertEquals(
            DynamicRange.SDR,
            VideoDynamicRangePolicy.select("Off", setOf(DynamicRange.SDR, DynamicRange.HLG_10_BIT)),
        )
    }

    @Test
    fun `LOG requests native class encoder bitrate without affecting standard video`() {
        assertEquals(100_000_000, VideoDynamicRangePolicy.targetVideoBitrate("LOG"))
        // Auto: standard and HDR CameraX recordings keep the Recorder's own profile bit rate.
        assertEquals(null, VideoDynamicRangePolicy.targetVideoBitrate("Off"))
        assertEquals(null, VideoDynamicRangePolicy.targetVideoBitrate("HDR"))
    }

    @Test
    fun `nominal sizes follow the CameraX quality labels`() {
        assertEquals(3840 to 2160, VideoDynamicRangePolicy.nominalVideoSize("UHD 4K"))
        assertEquals(1920 to 1080, VideoDynamicRangePolicy.nominalVideoSize("FHD"))
        assertEquals(null, VideoDynamicRangePolicy.nominalVideoSize("FHD 1920×824"))
        assertEquals(null, VideoDynamicRangePolicy.nominalVideoSize(null))
    }

    @Test
    fun `explicit bitrate inside the encoder window is used unchanged`() {
        // Illustrative encoder windows; the runtime reads the real one from MediaCodecInfo.
        assertEquals(60_000_000, VideoDynamicRangePolicy.clampToEncoderBps(60_000_000L, 1, 160_000_000))
        assertEquals(160_000_000, VideoDynamicRangePolicy.clampToEncoderBps(160_000_000L, 1, 160_000_000))
        assertEquals(160_000_000, VideoDynamicRangePolicy.clampToEncoderBps(160_000_000L, 1, 220_000_000))
        assertEquals(8_000_000, VideoDynamicRangePolicy.clampToEncoderBps(8_000_000L, 64_000, 40_000_000))
    }

    @Test
    fun `explicit bitrate is clamped into the encoder window`() {
        assertEquals(40_000_000, VideoDynamicRangePolicy.clampToEncoderBps(160_000_000L, 64_000, 40_000_000))
        assertEquals(12_000_000, VideoDynamicRangePolicy.clampToEncoderBps(8_000_000L, 12_000_000, 40_000_000))
    }

    @Test
    fun `bitrate clamp cannot overflow, wrap or go non-positive`() {
        // Requests far beyond Int and below zero narrow safely.
        assertEquals(Int.MAX_VALUE, VideoDynamicRangePolicy.clampToEncoderBps(Long.MAX_VALUE, null, null))
        assertEquals(1, VideoDynamicRangePolicy.clampToEncoderBps(Long.MIN_VALUE, null, null))
        assertEquals(1, VideoDynamicRangePolicy.clampToEncoderBps(0L, null, null))
        assertEquals(160_000_000, VideoDynamicRangePolicy.clampToEncoderBps(99_999_999_999L * 1_000_000L, 1, 160_000_000))
        // A malformed window (non-positive or inverted) still yields a positive Int.
        assertEquals(1, VideoDynamicRangePolicy.clampToEncoderBps(60_000_000L, 0, 0))
        assertEquals(1, VideoDynamicRangePolicy.clampToEncoderBps(60_000_000L, Int.MIN_VALUE, Int.MIN_VALUE))
        assertEquals(40_000_000, VideoDynamicRangePolicy.clampToEncoderBps(60_000_000L, 80_000_000, 40_000_000))
        assertEquals(60_000_000, VideoDynamicRangePolicy.clampToEncoderBps(60_000_000L, -5, Int.MAX_VALUE))
    }

    @Test
    fun `LOG contract rejects both HLG and SDR CameraX fallbacks`() {
        assertEquals(
            false,
            VideoDynamicRangePolicy.isCaptureContractSatisfied("LOG", DynamicRange.HLG_10_BIT),
        )
        assertEquals(
            false,
            VideoDynamicRangePolicy.isCaptureContractSatisfied("LOG", DynamicRange.SDR),
        )
        assertEquals(
            true,
            VideoDynamicRangePolicy.isCaptureContractSatisfied("Off", DynamicRange.SDR),
        )
    }

    @Test
    fun `only LOG uses the maximum information stream graph`() {
        assertEquals(true, VideoDynamicRangePolicy.usesMaximumInformationStreamGraph("LOG"))
        assertEquals(false, VideoDynamicRangePolicy.usesMaximumInformationStreamGraph("HDR"))
        assertEquals(false, VideoDynamicRangePolicy.usesMaximumInformationStreamGraph("Off"))
    }

    @Test
    fun `maximum information options prefer minimal processing and no electronic crop`() {
        val modes = VideoDynamicRangePolicy.maximumInformationRequestModes(
            availableNoiseReductionModes = intArrayOf(
                CameraMetadata.NOISE_REDUCTION_MODE_FAST,
                CameraMetadata.NOISE_REDUCTION_MODE_OFF,
                CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL,
            ),
            availableEdgeModes = intArrayOf(
                CameraMetadata.EDGE_MODE_FAST,
                CameraMetadata.EDGE_MODE_OFF,
            ),
            availableVideoStabilizationModes = intArrayOf(
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON,
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
            ),
        )

        assertEquals(CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL, modes.noiseReductionMode)
        assertEquals(CameraMetadata.EDGE_MODE_OFF, modes.edgeMode)
        assertEquals(
            CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
            modes.videoStabilizationMode,
        )
    }

    @Test
    fun `unsupported ISP controls are not fabricated`() {
        val modes = VideoDynamicRangePolicy.maximumInformationRequestModes(
            availableNoiseReductionModes = intArrayOf(CameraMetadata.NOISE_REDUCTION_MODE_FAST),
            availableEdgeModes = intArrayOf(CameraMetadata.EDGE_MODE_FAST),
            availableVideoStabilizationModes = intArrayOf(
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON,
            ),
        )

        assertEquals(null, modes.noiseReductionMode)
        assertEquals(null, modes.edgeMode)
        assertEquals(null, modes.videoStabilizationMode)
    }
}
