package com.mobiledivecontrol.ui.camera

import com.mobiledivecontrol.core.CameraCatalog

/** Slow-motion policy only; ordinary Video, Pro Video and Hyperlapse keep their own contracts. */
internal object SlowMotionRecordingPolicy {
    /** Sensor cadence that records [captureFps]: 48 and 100 fps are selected from 60 and 120 fps on Save. */
    fun sourceFrameRate(captureFps: Int): Int {
        require(captureFps > 0)
        return CameraCatalog.slowMotionSourceFps(captureFps)
    }

    /**
     * The frames Save keeps when it selects [captureFps] from [sourceFrames] recorded at
     * [sourceFrameRate]: ExactFrameDropEffect's accumulator in closed form. Rates that are not
     * frame-selected keep every frame. Never throws; never exceeds [sourceFrames].
     */
    fun selectedFrameCount(sourceFrames: Int, captureFps: Int): Int {
        if (sourceFrames <= 0 || captureFps <= 0) return sourceFrames.coerceAtLeast(0)
        val sourceFps = sourceFrameRate(captureFps).toLong()
        return ((sourceFrames.toLong() * captureFps + sourceFps - captureFps) / sourceFps).toInt()
    }

    /** Match Samsung's FHD HEVC budget per frame on the encoder's configured timestamp clock. */
    fun bitrate(width: Int, height: Int, encodedFps: Double, hevc: Boolean): Int {
        require(width > 0 && height > 0 && encodedFps.isFinite() && encodedFps > 0)
        val bitsPerFrame = 340_000.0 * width * height / (1920.0 * 1080.0)
        return (bitsPerFrame * encodedFps * if (hevc) 1.0 else 1.5)
            .coerceIn(8_000_000.0, Int.MAX_VALUE.toDouble()).toInt()
    }

    /**
     * Export target for a 48/100 fps take recorded at an explicit Video bitrate: the same budget
     * per frame as its [sourceFps] capture, on the [playbackFps] clock the export encodes at.
     */
    fun exportBitrate(sourceBitrateBps: Int, sourceFps: Int, playbackFps: Double): Int {
        require(sourceBitrateBps > 0 && sourceFps > 0 && playbackFps.isFinite() && playbackFps > 0)
        return (sourceBitrateBps.toDouble() * playbackFps / sourceFps)
            .coerceIn(1.0, Int.MAX_VALUE.toDouble()).toInt()
    }
}

/** Lens buttons establish an optical ratio; explicit wheel zoom overrides it until another lens. */
internal class SlowMotionZoomControl {
    private var lens: String? = null
    private var override: Float? = null

    fun resolve(selectedLens: String, opticalRatio: Float): Float {
        if (lens != selectedLens) { lens = selectedLens; override = null }
        return override ?: opticalRatio
    }

    fun set(selectedLens: String, ratio: Float) {
        lens = selectedLens
        override = ratio
    }
}
