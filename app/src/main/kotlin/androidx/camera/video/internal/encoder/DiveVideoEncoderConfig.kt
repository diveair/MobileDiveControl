package androidx.camera.video.internal.encoder

import android.annotation.SuppressLint
import android.media.MediaFormat
import android.util.Size
import androidx.camera.core.impl.Timebase

/**
 * [base] with [edit] applied to the format its encoder is configured with. CameraX 1.7.0 has no
 * way to add a format key, and VideoEncoderConfig can only be extended from its own package, so
 * this file must stay in it. A CameraX upgrade that adds a property fails the build here.
 */
@SuppressLint("RestrictedApi")
internal class DiveVideoEncoderConfig(
    private val base: VideoEncoderConfig,
    private val edit: (MediaFormat) -> Unit,
) : VideoEncoderConfig() {
    override fun toBuilder(): Builder = base.toBuilder()
    override fun getMimeType(): String = base.mimeType
    override fun getProfile(): Int = base.profile
    override fun getInputTimebase(): Timebase = base.inputTimebase
    override fun getResolution(): Size = base.resolution
    override fun getColorFormat(): Int = base.colorFormat
    override fun getDataSpace(): VideoEncoderDataSpace = base.dataSpace
    override fun getCaptureFrameRate(): Int = base.captureFrameRate
    override fun getEncodeFrameRate(): Int = base.encodeFrameRate
    override fun getIFrameInterval(): Int = base.iFrameInterval
    override fun getBitrate(): Int = base.bitrate
    override fun toMediaFormat(): MediaFormat = base.toMediaFormat().also(edit)
}
