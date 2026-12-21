package app.finlet.android.playback

import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaFormat
import app.finlet.core.jellyfin.DeviceProfile

/**
 * The P3 runtime device profile: starts from the static iOS-mirrored
 * baseline and upgrades it with what this device's decoders actually do —
 * av1/vp9 direct play where hardware decodes them, and the real hevc/h264
 * level ceilings instead of the safe-floor constants.
 *
 * Built once per process; hardware capabilities don't change underneath us.
 */
object AndroidDeviceProfile {

    /** hevc CodecProfileLevel constants → Jellyfin VideoLevel (level × 30). */
    private val HEVC_LEVELS = listOf(
        CodecProfileLevel.HEVCMainTierLevel41 to 123,
        CodecProfileLevel.HEVCMainTierLevel5 to 150,
        CodecProfileLevel.HEVCMainTierLevel51 to 153,
        CodecProfileLevel.HEVCMainTierLevel52 to 156,
        CodecProfileLevel.HEVCMainTierLevel6 to 180,
        CodecProfileLevel.HEVCMainTierLevel61 to 183,
        CodecProfileLevel.HEVCMainTierLevel62 to 186,
    )

    /** h264 CodecProfileLevel constants → Jellyfin VideoLevel (level × 10). */
    private val AVC_LEVELS = listOf(
        CodecProfileLevel.AVCLevel4 to 40,
        CodecProfileLevel.AVCLevel41 to 41,
        CodecProfileLevel.AVCLevel42 to 42,
        CodecProfileLevel.AVCLevel5 to 50,
        CodecProfileLevel.AVCLevel51 to 51,
        CodecProfileLevel.AVCLevel52 to 52,
        CodecProfileLevel.AVCLevel6 to 60,
        CodecProfileLevel.AVCLevel61 to 61,
        CodecProfileLevel.AVCLevel62 to 62,
    )

    private val built: DeviceProfile by lazy { buildProfile(120_000_000) }

    /** The runtime profile with the caller's bitrate ceiling applied. */
    fun profile(maxStreamingBitrate: Int): DeviceProfile =
        built.copy(maxStreamingBitrate = maxStreamingBitrate)

    private fun decoders() =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder }

    private fun canDecode(mime: String): Boolean =
        decoders().any { info -> info.supportedTypes.any { it.equals(mime, true) } }

    /** Highest declared level for [mime], mapped through [table]. */
    private fun maxLevel(mime: String, table: List<Pair<Int, Int>>, fallback: Int): Int {
        val declared = decoders()
            .filter { info -> info.supportedTypes.any { it.equals(mime, true) } }
            .flatMap { info ->
                runCatching {
                    info.getCapabilitiesForType(mime).profileLevels.map { it.level }
                }.getOrDefault(emptyList())
            }
        val best = table.lastOrNull { (constant, _) ->
            declared.any { it >= constant }
        }
        return best?.second ?: fallback
    }

    private fun buildProfile(maxStreamingBitrate: Int): DeviceProfile {
        val base = DeviceProfile.tsSegmentsOnly(DeviceProfile.finlet(maxStreamingBitrate = maxStreamingBitrate))

        val directVideoCodecs = buildList {
            add("h264")
            add("hevc")
            if (canDecode(MediaFormat.MIMETYPE_VIDEO_VP9)) add("vp9")
            if (canDecode(MediaFormat.MIMETYPE_VIDEO_AV1)) add("av1")
        }.joinToString(",")

        val hevcLevel = maxLevel(MediaFormat.MIMETYPE_VIDEO_HEVC, HEVC_LEVELS, 153)
        val avcLevel = maxLevel(MediaFormat.MIMETYPE_VIDEO_AVC, AVC_LEVELS, 52)

        return base.copy(
            directPlayProfiles = base.directPlayProfiles.map { p ->
                if (p.videoCodec == "h264,hevc") p.copy(videoCodec = directVideoCodecs) else p
            },
            codecProfiles = base.codecProfiles.map { cp ->
                when (cp.codec) {
                    "hevc" -> cp.copy(
                        conditions = cp.conditions.map {
                            if (it.property == "VideoLevel") it.copy(value = hevcLevel.toString())
                            else it
                        }
                    )
                    "h264" -> cp.copy(
                        conditions = cp.conditions.map {
                            if (it.property == "VideoLevel") it.copy(value = avcLevel.toString())
                            else it
                        }
                    )
                    else -> cp
                }
            },
        )
    }
}
