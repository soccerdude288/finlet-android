package app.finlet.core.livetv

import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.JellyfinException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What `PlaybackInfo` answers for a channel, with the live-only fields. */
@Serializable
data class LiveTvPlaybackInfo(
    @SerialName("MediaSources") val mediaSources: List<Source> = emptyList(),
    @SerialName("PlaySessionId") val playSessionId: String? = null,
    @SerialName("ErrorCode") val errorCode: String? = null,
) {
    @Serializable
    data class Source(
        @SerialName("Id") val id: String? = null,
        @SerialName("Path") val path: String? = null,
        @SerialName("SupportsDirectPlay") val supportsDirectPlay: Boolean? = null,
        @SerialName("SupportsDirectStream") val supportsDirectStream: Boolean? = null,
        @SerialName("TranscodingUrl") val transcodingUrl: String? = null,
        @SerialName("TranscodeReasons") val transcodeReasons: List<String>? = null,
        @SerialName("LiveStreamId") val liveStreamId: String? = null,
        @SerialName("MediaStreams") val mediaStreams: List<Stream>? = null,
    )

    @Serializable
    data class Stream(
        @SerialName("Type") val type: String? = null,
        @SerialName("Codec") val codec: String? = null,
    )
}

enum class LiveTvTuneError(val message: String) {
    /** The tuner is busy (every tuner recording or watched) or offline. */
    TUNER_UNAVAILABLE(
        "This channel can't be tuned right now. The tuners may all be in use, or the tuner is offline. " +
            "Try again in a moment, or pick another channel."
    ),

    /** The server refused this user Live TV. */
    NOT_ALLOWED("This profile isn't allowed to watch Live TV on this server."),

    /** The server offered nothing the player can open. */
    NO_PLAYABLE_STREAM("The server didn't offer a stream Finlet can play for this channel."),

    /** The server could not be reached. */
    NETWORK("Couldn't reach the server to tune this channel."),

    /** The stream failed or dropped after the tune. */
    PLAYBACK_FAILED(
        "The channel's signal dropped, or the server stopped sending it. Try again, or pick another channel. " +
            "If every channel does this, check the tuner in the server's Live TV settings."
    );

    companion object {
        /**
         * Maps a failed tune. Jellyfin answers a busy tuner with 500, 409 or
         * 503 depending on the tuner host.
         */
        fun from(error: Throwable): LiveTvTuneError = when (error) {
            is LiveTvTuneException -> error.error
            is JellyfinException.Http -> when (error.status) {
                401, 403 -> NOT_ALLOWED
                404 -> NO_PLAYABLE_STREAM
                else -> TUNER_UNAVAILABLE
            }
            is JellyfinException.Decoding -> NO_PLAYABLE_STREAM
            else -> NETWORK
        }
    }
}

class LiveTvTuneException(val error: LiveTvTuneError) : Exception(error.message)

/** How to play a tuned channel, with what the session reports need. */
data class LiveTvPlaybackPlan(
    val channelId: String,
    val url: String,
    val playMethod: String,
    val mediaSourceId: String? = null,
    val liveStreamId: String? = null,
    val playSessionId: String? = null,
    /** "mpeg2video/ac3": what the tuner sends, for the playback log. */
    val sourceCodecs: String = "",
    /** The broadcast as it is, so this device's own decoders have to cope. */
    val isDirect: Boolean = false,
) {
    val isHls: Boolean get() = url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)

    companion object {
        /**
         * Picks the stream, in order: a source that is already HLS (an M3U
         * tuner), the tuner's own transport stream when the server says this
         * device can play it, else the server's HLS.
         *
         * VLC on the Apple TV plays anything, so the Swift app takes the raw
         * stream on `SupportsDirectStream` too. Here that flag alone can mean
         * "I'd convert the audio for you", and the raw audio would be silent,
         * so the server's HLS wins over it.
         */
        fun resolve(
            info: LiveTvPlaybackInfo,
            channelId: String,
            baseUrl: HttpUrl,
            token: String?,
        ): LiveTvPlaybackPlan {
            info.errorCode?.takeIf { it.isNotEmpty() }?.let { code ->
                throw LiveTvTuneException(
                    if (code == "NotAllowed") LiveTvTuneError.NOT_ALLOWED else LiveTvTuneError.NO_PLAYABLE_STREAM
                )
            }
            val source = info.mediaSources.firstOrNull()
                ?: throw LiveTvTuneException(LiveTvTuneError.NO_PLAYABLE_STREAM)
            val codecs = source.mediaStreams.orEmpty()
                .filter { it.type.equals("Video", true) || it.type.equals("Audio", true) }
                .mapNotNull { it.codec }
                .joinToString("/")

            fun plan(url: String, method: String, direct: Boolean) = LiveTvPlaybackPlan(
                channelId = channelId,
                url = url,
                playMethod = method,
                mediaSourceId = source.id,
                liveStreamId = source.liveStreamId,
                playSessionId = info.playSessionId,
                sourceCodecs = codecs,
                isDirect = direct,
            )

            if (isHlsUrl(source.path)) return plan(source.path!!, "DirectPlay", direct = true)

            val directUrl = directStreamUrl(channelId, source, info.playSessionId, baseUrl, token)
            if (source.supportsDirectPlay == true) return plan(directUrl, "DirectStream", direct = true)

            source.transcodingUrl?.takeIf { it.isNotEmpty() }?.let { relative ->
                val reasons = source.transcodeReasons ?: reasonsFrom(relative)
                // Reasons limited to container and audio mean the video is copied.
                val videoReencoded = reasons.any { reason ->
                    reason.startsWith("Video") || listOf("Bitrate", "Level", "Profile").any(reason::contains)
                }
                val method = if (videoReencoded || reasons.isEmpty()) "Transcode" else "DirectStream"
                return plan(absolute(relative, baseUrl, token), method, direct = false)
            }
            if (source.supportsDirectStream == true) return plan(directUrl, "DirectStream", direct = true)
            throw LiveTvTuneException(LiveTvTuneError.NO_PLAYABLE_STREAM)
        }

        private fun isHlsUrl(path: String?): Boolean =
            path?.toHttpUrlOrNull()?.pathSegments?.last()?.endsWith(".m3u8", ignoreCase = true) == true

        /**
         * A server path against the active base (which may carry a
         * reverse-proxy path), with the token added if the server left it off.
         */
        internal fun absolute(path: String, baseUrl: HttpUrl, token: String?): String {
            if (path.startsWith("http://", true) || path.startsWith("https://", true)) return path
            val text = baseUrl.toString().trimEnd('/') + "/" + path.trimStart('/')
            val lower = text.lowercase()
            if (token.isNullOrEmpty() || "apikey=" in lower || "api_key=" in lower) return text
            return text + (if ('?' in text) "&" else "?") + "ApiKey=" + token
        }

        /**
         * `/Videos/{channel}/stream.ts?static=true&…`: the live stream's
         * untouched bytes, authenticated like any other request. `Path` is
         * not used: the server writes its own LAN address there, wrong behind
         * a proxy.
         */
        private fun directStreamUrl(
            channelId: String,
            source: LiveTvPlaybackInfo.Source,
            playSessionId: String?,
            baseUrl: HttpUrl,
            token: String?,
        ): String {
            val relative = HttpUrl.Builder().scheme("http").host("x")
                .addPathSegment("Videos").addPathSegment(channelId).addPathSegment("stream.ts")
                .addQueryParameter("static", "true")
                .apply {
                    source.id?.takeIf { it.isNotEmpty() }?.let { addQueryParameter("MediaSourceId", it) }
                    source.liveStreamId?.takeIf { it.isNotEmpty() }?.let { addQueryParameter("LiveStreamId", it) }
                    playSessionId?.takeIf { it.isNotEmpty() }?.let { addQueryParameter("PlaySessionId", it) }
                }
                .build()
            return absolute("${relative.encodedPath}?${relative.encodedQuery}", baseUrl, token)
        }

        private fun reasonsFrom(transcodingUrl: String): List<String> {
            val url = "http://x/${transcodingUrl.trimStart('/')}".toHttpUrlOrNull() ?: return emptyList()
            val name = url.queryParameterNames.firstOrNull { it.equals("TranscodeReasons", true) } ?: return emptyList()
            return url.queryParameter(name).orEmpty().split(',').filter { it.isNotEmpty() }
        }
    }
}

sealed interface LiveTvPlaybackEvent {
    data object Start : LiveTvPlaybackEvent
    data class Progress(val isPaused: Boolean) : LiveTvPlaybackEvent
    data object Stopped : LiveTvPlaybackEvent
}

/** What this device can decode of what broadcasters send; the app fills it from MediaCodecList. */
data class LiveTvCodecSupport(
    val mpeg2Video: Boolean,
    val h264: Boolean,
    val hevc: Boolean,
    val ac3: Boolean,
    val eac3: Boolean,
    val aac: Boolean,
    val mp2: Boolean,
) {
    val videoCodecs: List<String>
        get() = listOfNotNull("mpeg2video".takeIf { mpeg2Video }, "h264".takeIf { h264 }, "hevc".takeIf { hevc })
    val audioCodecs: List<String>
        get() = listOfNotNull("ac3".takeIf { ac3 }, "eac3".takeIf { eac3 }, "aac".takeIf { aac }, "mp2".takeIf { mp2 })
}

object LiveTvDeviceProfile {
    /**
     * Direct play of the broadcast's MPEG-TS for exactly the codecs this
     * device decodes, so the server hands the tuner's stream over untouched;
     * anything else it converts to HLS. [allowDirect] false asks for the HLS
     * outright, after the decoders refused a stream they claimed to play.
     */
    fun build(
        support: LiveTvCodecSupport,
        maxStreamingBitrate: Int,
        allowDirect: Boolean = true,
    ): DeviceProfile {
        val direct = allowDirect && support.videoCodecs.isNotEmpty() && support.audioCodecs.isNotEmpty()
        return DeviceProfile(
            name = "Finlet Android TV",
            maxStreamingBitrate = maxStreamingBitrate,
            directPlayProfiles = if (!direct) emptyList() else listOf(
                DeviceProfile.DirectPlayProfile(
                    container = "ts,mpegts,m2ts",
                    type = "Video",
                    videoCodec = support.videoCodecs.joinToString(","),
                    audioCodec = support.audioCodecs.joinToString(","),
                ),
            ),
            transcodingProfiles = listOf(
                DeviceProfile.TranscodingProfile(
                    container = "ts",
                    type = "Video",
                    videoCodec = "h264",
                    audioCodec = if (support.ac3) "aac,ac3" else "aac",
                    protocolName = "hls",
                    context = "Streaming",
                ),
            ),
        )
    }
}
