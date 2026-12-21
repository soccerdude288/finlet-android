package app.finlet.android.playback

import android.content.Context
import android.media.MediaCodecList
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioCapabilities
import app.finlet.core.livetv.LiveTvCodecSupport

/**
 * What this device can do with a broadcast as it comes off the tuner. Asked
 * at every tune: the decoders don't change, but a soundbar that takes AC-3
 * comes and goes.
 */
@OptIn(UnstableApi::class)
object LiveTvCodecs {
    private data class Decoders(
        val mpeg2Video: Boolean,
        val h264: Boolean,
        val hevc: Boolean,
        val ac3: Boolean,
        val eac3: Boolean,
        val aac: Boolean,
        val mp2: Boolean,
    )

    private val decoders: Decoders by lazy {
        val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }

        fun decodes(mime: String) = infos.any { info -> info.supportedTypes.any { it.equals(mime, true) } }

        /** Broadcast HD is 1920×1080, so a decoder that stops short of it doesn't count. */
        fun decodesHd(mime: String) = infos.any { info ->
            val type = info.supportedTypes.firstOrNull { it.equals(mime, true) } ?: return@any false
            runCatching {
                info.getCapabilitiesForType(type).videoCapabilities?.isSizeSupported(1920, 1080) == true
            }.getOrDefault(false)
        }

        Decoders(
            mpeg2Video = decodesHd(MimeTypes.VIDEO_MPEG2),
            h264 = decodesHd(MimeTypes.VIDEO_H264),
            hevc = decodesHd(MimeTypes.VIDEO_H265),
            ac3 = decodes(MimeTypes.AUDIO_AC3),
            eac3 = decodes(MimeTypes.AUDIO_E_AC3),
            aac = decodes(MimeTypes.AUDIO_AAC),
            mp2 = decodes(MimeTypes.AUDIO_MPEG_L2),
        )
    }

    /** AC-3 counts when a decoder has it or the TV or receiver takes it as it is. */
    fun support(context: Context): LiveTvCodecSupport {
        val output = runCatching {
            AudioCapabilities.getCapabilities(context, AudioAttributes.DEFAULT, null, emptyList())
        }.getOrNull()

        fun passesThrough(encoding: Int) = output?.supportsEncoding(encoding) == true

        return LiveTvCodecSupport(
            mpeg2Video = decoders.mpeg2Video,
            h264 = decoders.h264,
            hevc = decoders.hevc,
            ac3 = decoders.ac3 || passesThrough(C.ENCODING_AC3),
            eac3 = decoders.eac3 || passesThrough(C.ENCODING_E_AC3),
            aac = decoders.aac,
            mp2 = decoders.mp2,
        )
    }
}
