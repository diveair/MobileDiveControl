package com.mobiledivecontrol.ui.camera

import android.hardware.camera2.CameraMetadata
import androidx.camera.core.DynamicRange

/**
 * CameraX does not represent Samsung Log. LOG uses the separate native recorder;
 * a CameraX stream can never satisfy that capture contract, including HLG10.
 */
internal object VideoDynamicRangePolicy {
    /** Native Samsung Log measured 98.9 Mbit/s at UHD30; request the nearest round target. */
    const val LOG_TARGET_VIDEO_BITRATE_BPS = 100_000_000

    fun select(requestedMode: String, supported: Set<DynamicRange>): DynamicRange =
        if (requestedMode == "HDR") {
            listOf(DynamicRange.HDR10_PLUS_10_BIT, DynamicRange.HDR10_10_BIT, DynamicRange.HLG_10_BIT)
                .firstOrNull { it in supported } ?: DynamicRange.SDR
        } else DynamicRange.SDR

    /**
     * Only LOG names a bit rate of its own. Every other CameraX recording keeps the Recorder's
     * profile-derived default (Auto, as in the legacy app) unless the diver chose an explicit
     * Video bitrate.
     */
    fun targetVideoBitrate(requestedMode: String): Int? =
        LOG_TARGET_VIDEO_BITRATE_BPS.takeIf { requestedMode == "LOG" }

    /**
     * An explicit request clamped into an encoder's advertised window, then narrowed to the Int
     * the encoder APIs take. A missing bound is open (1 or Int.MAX_VALUE), and a non-positive or
     * inverted window collapses onto its upper bound, at least 1. The result is therefore always a
     * positive Int and the narrowing can never wrap.
     */
    fun clampToEncoderBps(requestedBps: Long, lowerBps: Int?, upperBps: Int?): Int {
        val upper = (upperBps ?: Int.MAX_VALUE).coerceAtLeast(1).toLong()
        val lower = (lowerBps ?: 1).coerceAtLeast(1).toLong().coerceAtMost(upper)
        return requestedBps.coerceIn(lower, upper).toInt()
    }

    /** Nominal 16:9 frame of a CameraX video quality label; null when CameraX picks (HIGHEST). */
    fun nominalVideoSize(qualityLabel: String?): Pair<Int, Int>? = when (qualityLabel) {
        "SD 480p" -> 720 to 480
        "HD 720p" -> 1280 to 720
        "FHD" -> 1920 to 1080
        "QHD" -> 2560 to 1440
        "UHD 4K" -> 3840 to 2160
        else -> null
    }

    /** Log is an acquisition contract, not permission to silently record an 8-bit substitute. */
    @Suppress("UNUSED_PARAMETER")
    fun isCaptureContractSatisfied(requestedMode: String, selected: DynamicRange): Boolean =
        requestedMode != "LOG" && (requestedMode != "HDR" || selected != DynamicRange.SDR)

    /**
     * Log drops still capture and 8-bit RGBA analysis surfaces from the bound session. Live
     * exposure, focus and white-balance controls remain Camera2 repeating-request parameters and
     * therefore do not depend on either surface.
     */
    fun usesMaximumInformationStreamGraph(requestedMode: String): Boolean = requestedMode == "LOG"

    fun maximumInformationRequestModes(
        availableNoiseReductionModes: IntArray?,
        availableEdgeModes: IntArray?,
        availableVideoStabilizationModes: IntArray?,
    ): MaximumInformationRequestModes = MaximumInformationRequestModes(
        // MINIMAL keeps raw-domain defect/demosaic cleanup without the stronger temporal
        // filtering that can erase weak texture. OFF is the honest second choice when exposed.
        noiseReductionMode = when {
            availableNoiseReductionModes?.contains(CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL) == true ->
                CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL
            availableNoiseReductionModes?.contains(CameraMetadata.NOISE_REDUCTION_MODE_OFF) == true ->
                CameraMetadata.NOISE_REDUCTION_MODE_OFF
            else -> null
        },
        edgeMode = CameraMetadata.EDGE_MODE_OFF.takeIf {
            availableEdgeModes?.contains(CameraMetadata.EDGE_MODE_OFF) == true
        },
        // EIS crops and resamples. Optical stabilisation remains under the HAL's lens policy.
        videoStabilizationMode = CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF.takeIf {
            availableVideoStabilizationModes?.contains(
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
            ) == true
        },
    )
}

internal data class MaximumInformationRequestModes(
    val noiseReductionMode: Int? = null,
    val edgeMode: Int? = null,
    val videoStabilizationMode: Int? = null,
)
