package androidx.camera.video

import android.annotation.SuppressLint
import androidx.camera.video.internal.encoder.DiveVideoEncoderConfig
import androidx.camera.video.internal.encoder.EncoderImpl
import androidx.camera.video.internal.encoder.VideoEncoderConfig

/**
 * Keeps a recording at the bit rate it asks for.
 *
 * In its default mode a Qualcomm encoder runs up to a quarter over the requested rate while the
 * picture is noisy. Measured on the Galaxy S25 at UHD 60 HDR in a dim room: 150 Mbit/s for the
 * 120 requested, and 0.3 W more than the same take at 125 Mbit/s. Samsung Camera configures its
 * encoder with the same key and records 120. An encoder that does not know the key ignores it.
 *
 * Recorder.Builder.setVideoEncoderFactory is package-private, so this file must stay in
 * androidx.camera.video. Check it against every CameraX upgrade.
 */
@SuppressLint("RestrictedApi")
internal object DiveRecorderEncoder {
    /** How far over its bit rate the encoder may run on complex pictures, in percent. */
    private const val BITRATE_BOOST_MARGIN = "vendor.qti-ext-enc-bitrate-boost-margin.value"

    fun holdRequestedBitrate(builder: Recorder.Builder) {
        builder.setVideoEncoderFactory { executor, config, sessionType ->
            val video = (config as? VideoEncoderConfig)
                ?.let { DiveVideoEncoderConfig(it) { format -> format.setInteger(BITRATE_BOOST_MARGIN, 0) } }
            EncoderImpl(executor, video ?: config, sessionType)
        }
    }
}
