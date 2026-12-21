package app.finlet.core.jellyfin

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

// Sent with POST /Items/{id}/PlaybackInfo so the server knows what this
// device can play natively, and — just as important — what it may *remux*
// (copy the video stream into an HLS container, transcoding only the audio)
// instead of re-encoding the whole file.
//
// Tiers the profile expresses, best to worst:
//  1. Direct play — files ExoPlayer opens as-is (much broader than AVPlayer:
//     mkv and webm are native here).
//  2. Direct stream / remux — h264/hevc video in a container/audio combo the
//     device can't direct-play: the TranscodingProfiles list hevc+h264 as
//     allowed HLS video codecs, so the server copies the video stream and
//     only repackages/transcodes audio.
//  3. Full transcode — everything else, re-encoded server-side.
//
// NOTE: this static profile is the P1 baseline mirroring the iOS table.
// P3 replaces the codec ceilings with a runtime MediaCodecInfo capability
// query (and adds av1/vp9 direct play where the device decodes them).

@Serializable
data class DeviceProfile(
    @SerialName("Name") val name: String,
    @SerialName("MaxStreamingBitrate") val maxStreamingBitrate: Int,
    @SerialName("DirectPlayProfiles") val directPlayProfiles: List<DirectPlayProfile>,
    @SerialName("TranscodingProfiles") val transcodingProfiles: List<TranscodingProfile>,
    @SerialName("CodecProfiles") val codecProfiles: List<CodecProfile> = emptyList(),
    @SerialName("SubtitleProfiles") val subtitleProfiles: List<SubtitleProfile> = emptyList(),
) {
    /**
     * The same profile with direct play removed, so the server must answer
     * with a stream it packages itself (remux or transcode). The fallback
     * for a file this device's decoder rejected even though the profile
     * claimed it could play it (112036b in the Swift repo).
     */
    fun withoutDirectPlay(): DeviceProfile = copy(directPlayProfiles = emptyList())

    @Serializable
    data class DirectPlayProfile(
        @SerialName("Container") val container: String,
        @SerialName("Type") val type: String,
        @SerialName("VideoCodec") val videoCodec: String? = null,
        @SerialName("AudioCodec") val audioCodec: String? = null,
    )

    @Serializable
    data class TranscodingProfile(
        @SerialName("Container") val container: String,
        @SerialName("Type") val type: String,
        @SerialName("VideoCodec") val videoCodec: String,
        @SerialName("AudioCodec") val audioCodec: String,
        @SerialName("Protocol") val protocolName: String,
        @SerialName("Context") val context: String,
        @SerialName("MaxAudioChannels") val maxAudioChannels: String? = null,
        @SerialName("MinSegments") val minSegments: Int? = null,
        /**
         * Lets the server start an HLS segment on a non-keyframe when the
         * video stream is being copied — without it, remuxed seeks stall.
         */
        @SerialName("BreakOnNonKeyFrames") val breakOnNonKeyFrames: Boolean? = null,
    )

    @Serializable
    data class ProfileCondition(
        @SerialName("Condition") val condition: String,
        @SerialName("Property") val property: String,
        @SerialName("Value") val value: String,
        @SerialName("IsRequired") val isRequired: Boolean = false,
    )

    @Serializable
    data class CodecProfile(
        @SerialName("Type") val type: String,
        @SerialName("Codec") val codec: String,
        @SerialName("Conditions") val conditions: List<ProfileCondition>,
    )

    @Serializable
    data class SubtitleProfile(
        @SerialName("Format") val format: String,
        @SerialName("Method") val method: String,
    )

    companion object {
        /** Audio codecs ExoPlayer decodes in the direct-play containers. */
        const val DIRECT_PLAY_AUDIO_CODECS = "aac,ac3,eac3,alac,flac,opus,vorbis,mp3"

        /** Audio codecs allowed in the HLS transcode output. */
        const val HLS_AUDIO_CODECS = "aac,ac3,eac3"

        /**
         * Video codecs the server may copy through into HLS (the remux tier).
         * hevc FIRST: when the server must re-encode it picks the first codec
         * it can produce, and hevc main10 keeps HDR10/HLG signalling intact
         * where h264 would force an SDR tone-map.
         */
        const val HLS_VIDEO_CODECS = "hevc,h264"

        /**
         * Video range types declared so the server does NOT tone-map
         * HDR10/HLG/DV-profile-8 sources to SDR. Bare DOVI (profile 5, no
         * HDR10 fallback layer) is deliberately absent — the server keeps
         * handling it (VideoRangeTypeNotSupported → transcode).
         */
        const val SUPPORTED_VIDEO_RANGE_TYPES =
            "SDR|HDR10|HDR10Plus|HLG|DOVIWithHDR10|DOVIWithHLG|DOVIWithSDR"

        /** The profile Finlet sends for playback-info requests. */
        fun finlet(
            name: String = "Finlet Android TV",
            maxStreamingBitrate: Int = 120_000_000,
        ): DeviceProfile = DeviceProfile(
            name = name,
            maxStreamingBitrate = maxStreamingBitrate,
            directPlayProfiles = listOf(
                DirectPlayProfile(
                    container = "mp4,m4v,mov,mkv,webm",
                    type = "Video",
                    videoCodec = "h264,hevc",
                    audioCodec = DIRECT_PLAY_AUDIO_CODECS,
                ),
                DirectPlayProfile(
                    container = "ts",
                    type = "Video",
                    videoCodec = "h264",
                    audioCodec = HLS_AUDIO_CODECS,
                ),
            ),
            transcodingProfiles = listOf(
                // First match wins server-side. Listing hevc+h264 here is
                // what lets the server *copy* those video streams (remux)
                // instead of re-encoding them.
                TranscodingProfile(
                    container = "mp4",
                    type = "Video",
                    videoCodec = HLS_VIDEO_CODECS,
                    audioCodec = HLS_AUDIO_CODECS,
                    protocolName = "hls",
                    context = "Streaming",
                    maxAudioChannels = "6",
                    minSegments = 2,
                    breakOnNonKeyFrames = true,
                ),
                // Plain TS/h264 fallback for anything the fMP4 profile can't
                // satisfy (e.g. a server configured without fMP4 support).
                TranscodingProfile(
                    container = "ts",
                    type = "Video",
                    videoCodec = "h264",
                    audioCodec = "aac,ac3",
                    protocolName = "hls",
                    context = "Streaming",
                    maxAudioChannels = "6",
                    minSegments = 2,
                    breakOnNonKeyFrames = true,
                ),
            ),
            codecProfiles = listOf(
                // HEVC up to Main 10 level 5.1 — the safe floor for Android
                // TV hardware decoders; P3 will read the real ceilings from
                // MediaCodecInfo. VideoRangeType declares the HDR flavors the
                // device renders so HDR sources copy through untouched.
                CodecProfile(
                    type = "Video",
                    codec = "hevc",
                    conditions = listOf(
                        ProfileCondition("EqualsAny", "VideoProfile", "main|main 10"),
                        ProfileCondition("LessThanEqual", "VideoLevel", "153"),
                        ProfileCondition(
                            "EqualsAny", "VideoRangeType", SUPPORTED_VIDEO_RANGE_TYPES
                        ),
                    ),
                ),
                // h264 is SDR-only: there is no sane h264 HDR path, so HDR
                // sources must never match the h264 tier.
                CodecProfile(
                    type = "Video",
                    codec = "h264",
                    conditions = listOf(
                        ProfileCondition(
                            "EqualsAny", "VideoProfile",
                            "high|main|baseline|constrained baseline"
                        ),
                        ProfileCondition("LessThanEqual", "VideoLevel", "52"),
                        ProfileCondition("EqualsAny", "VideoRangeType", "SDR"),
                    ),
                ),
            ),
            subtitleProfiles = listOf(
                // Text subs ride the HLS manifest or arrive as external files
                // (fetched/converted server-side). srt is declared under both
                // names Jellyfin uses for it. ExoPlayer renders ass/ssa and
                // embedded PGS on direct play; for server-driven playback PGS
                // stays burn-in (Encode) like iOS.
                SubtitleProfile("vtt", "Hls"),
                SubtitleProfile("vtt", "External"),
                SubtitleProfile("srt", "External"),
                SubtitleProfile("subrip", "External"),
                SubtitleProfile("ass", "External"),
                SubtitleProfile("ssa", "External"),
                SubtitleProfile("mov_text", "Embed"),
                SubtitleProfile("pgssub", "Embed"),
                SubtitleProfile("pgssub", "Encode"),
            ),
        )

        /**
         * Android: deliver HLS as MPEG-TS segments only. Jellyfin's fMP4
         * remux segments can carry a negative `tfdt` (audio priming), which
         * Media3's FragmentedMp4Extractor rejects ("Top bit not zero") and
         * playback never starts. TS still lets the server copy h264/hevc
         * instead of re-encoding. Apple clients keep the fMP4 baseline.
         */
        fun tsSegmentsOnly(profile: DeviceProfile): DeviceProfile = profile.copy(
            transcodingProfiles = listOf(
                TranscodingProfile(
                    container = "ts",
                    type = "Video",
                    videoCodec = HLS_VIDEO_CODECS,
                    audioCodec = HLS_AUDIO_CODECS,
                    protocolName = "hls",
                    context = "Streaming",
                    maxAudioChannels = "6",
                    minSegments = 2,
                    breakOnNonKeyFrames = true,
                ),
            ),
        )
    }
}

/**
 * The caps the player steps down through when a streamed title keeps
 * stalling. "Auto" asks for up to 120 Mbps, which a weak Wi-Fi link to the
 * TV can't sustain; each watchdog fresh resolve drops one rung so the
 * server sends a stream the link can carry. Session-only: the next title
 * starts back at the user's setting. Mirrors `BitrateLadder` in the Swift
 * repo's `DeviceProfile.swift` (0862aa5).
 */
object BitrateLadder {
    val rungs = listOf(40_000_000, 20_000_000, 10_000_000, 4_000_000)

    /** The next cap strictly below [current], or null at the bottom. */
    fun stepDown(current: Int): Int? = rungs.firstOrNull { it < current }
}
