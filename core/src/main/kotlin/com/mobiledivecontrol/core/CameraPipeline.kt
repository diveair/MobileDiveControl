package com.mobiledivecontrol.core

/** Session selection depends only on resolved settings, never on Android objects. */
enum class CameraPipeline { CameraX, Prepared, NativeLog, HighSpeed, EightK, RegularUhd }

data class PipelineCaps(
    val manualExposure: Boolean = true,
    /** Manual white balance, colour filters and manual focus. */
    val manualWhiteBalance: Boolean = true,
    val cropAspect: Boolean = true,
    val hdr: Boolean = true,
    /** Focus peaking is drawn by a viewfinder stage that a session of 100 fps or more does not have. */
    val focusPeaking: Boolean = true,
)

fun selectPipeline(mode: CameraModeId, resolution: String?, fps: Int?, log: Boolean,
    s24VideoModes: Boolean = false, lens: String? = null): CameraPipeline = when {
    log && mode in setOf(CameraModeId.Video, CameraModeId.ProVideo) -> CameraPipeline.NativeLog
    mode == CameraModeId.Hyperlapse -> CameraPipeline.Prepared
    resolution == "8K" -> CameraPipeline.EightK
    s24VideoModes && resolution == "UHD 4K" && fps == 60 && lens == "3x" &&
        mode in setOf(CameraModeId.Video, CameraModeId.ProVideo, CameraModeId.SlowMotion) -> CameraPipeline.RegularUhd
    (fps ?: 0) >= 100 || mode == CameraModeId.SlowMotion -> CameraPipeline.HighSpeed
    else -> CameraPipeline.CameraX
}

/** [highSpeedManual]: the phone's camera honours manual exposure, focus and white balance at 100 fps and up. */
fun pipelineCaps(pipeline: CameraPipeline, fps: Int?, highSpeedManual: Boolean = false): PipelineCaps {
    val highSpeed = isHighSpeedSession(pipeline, fps)
    return PipelineCaps(
        manualExposure = !highSpeed || highSpeedManual,
        manualWhiteBalance = !highSpeed || highSpeedManual,
        cropAspect = pipeline == CameraPipeline.CameraX,
        hdr = pipeline == CameraPipeline.CameraX,
        focusPeaking = !highSpeed,
    )
}

/** A session of 100 fps or more. Only the frame-rate control leaves it, so what it cannot carry is withheld there. */
fun isHighSpeedSession(pipeline: CameraPipeline, fps: Int?): Boolean =
    pipeline == CameraPipeline.HighSpeed && (fps ?: 0) >= 100
