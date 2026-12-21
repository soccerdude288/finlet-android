package app.finlet.core.download

import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.JellyfinClient
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSourceInfo
import app.finlet.core.playback.MediaVersions
import app.finlet.core.playback.PlaybackAudioTrack
import app.finlet.core.playback.PlaybackSelector
import app.finlet.core.playback.PlaybackSubtitleTrack
import app.finlet.core.playback.VideoMediaInfo
import java.util.Locale
import okhttp3.HttpUrl

/** Where the bytes of one save come from. Built when the transfer starts; never stored. */
data class DownloadPlan(
    val url: String,
    /** Sign-in travels here, so no URL ever holds a token. */
    val headers: Map<String, String> = emptyMap(),
    val fileExtension: String,
    val expectedBytes: Long? = null,
    val estimatedBytes: Long? = null,
    /** The source file as it is: it has a length and can be resumed. */
    val isStatic: Boolean,
    /** The version that will really be saved; null = the item's own. */
    val mediaSourceId: String? = null,
    val audio: List<SavedTrack> = emptyList(),
    val subtitles: List<SavedTrack> = emptyList(),
    /** Subtitle file URLs by [SavedTrack.index]. */
    val subtitleUrls: Map<Int, String> = emptyMap(),
)

/**
 * Chooses what to ask the server for (port of `downloadPlan` in
 * JellyfinClient.swift). The container rule is Android's: the device profile
 * says what ExoPlayer plays, so a file the server would direct-play here is
 * saved as it is, MKV included.
 */
object DownloadPlanner {

    enum class Kind { ORIGINAL, REMUX, TRANSCODE }

    private val directContainers = setOf("mp4", "m4v", "mov", "mkv", "webm", "ts")
    private val textSubtitles = mapOf("subrip" to "srt", "srt" to "srt", "webvtt" to "vtt", "vtt" to "vtt", "ass" to "ass", "ssa" to "ass", "mov_text" to "srt")
    private val safeId = Regex("[A-Za-z0-9-]{1,64}")

    fun kind(item: MediaItem, quality: DownloadQuality, source: MediaSourceInfo?): Kind {
        if (quality.isOriginal) return Kind.ORIGINAL
        // A tier the file is already under is just Original; one it is not
        // under has to be re-encoded. With nothing to compare, the shortcuts.
        if (quality.shrinks(item.runTimeTicks, source?.size) == true) return Kind.TRANSCODE
        if (source?.supportsDirectPlay == true &&
            VideoMediaInfo.primaryContainer(source.container) in directContainers
        ) {
            return Kind.ORIGINAL
        }
        return if (videoCodec(source) in PlaybackSelector.videoCopyCodecs) Kind.REMUX else Kind.TRANSCODE
    }

    /** What a save of [item] will weigh: exact for the source file, else a guess. */
    fun size(item: MediaItem, quality: DownloadQuality, source: MediaSourceInfo?): Long? =
        when (kind(item, quality, source)) {
            Kind.ORIGINAL -> source?.size?.takeIf { it > 0 }
            // The video is copied: about the source, whatever the tier says.
            Kind.REMUX -> source?.size?.takeIf { it > 0 }
            Kind.TRANSCODE -> DownloadEstimates.estimate(item.runTimeTicks, quality, source?.size)
        }

    suspend fun plan(
        client: JellyfinClient,
        item: MediaItem,
        quality: DownloadQuality,
        mediaSourceId: String? = null,
        profile: DeviceProfile? = null,
    ): DownloadPlan {
        checkId(item.id)
        val base = client.baseUrl ?: throw JellyfinException.NotConnected()
        var wanted = mediaSourceId
        var info = client.playbackInfo(item.id, profile = profile, mediaSourceId = wanted)
        // A version the server no longer has comes back as no sources at all:
        // save the item's own file rather than nothing.
        if (wanted != null && info.mediaSources.none { it.id == wanted }) {
            wanted = null
            info = client.playbackInfo(item.id, profile = profile)
        }
        val source = MediaVersions.select(info.mediaSources, wanted)
        val kind = kind(item, quality, source)
        val headers = mapOf("Authorization" to client.authorizationHeaderValue())
        val isStatic = kind == Kind.ORIGINAL
        val subtitles = subtitles(source, isStatic)

        val url: HttpUrl = if (isStatic) {
            // `/Download` serves the file of the ITEM id it is given and ignores
            // mediaSourceId; a version's source id is a valid item id there.
            val downloadId = wanted?.takeIf { it == source?.id } ?: item.id
            checkId(downloadId)
            base.newBuilder().addPathSegment("Items").addPathSegment(downloadId).addPathSegment("Download").build()
        } else {
            transcodeUrl(base, client, item, quality, source, kind, info.playSessionId)
        }
        return DownloadPlan(
            url = url.toString(),
            headers = headers,
            fileExtension = if (isStatic) {
                DownloadNames.extension(VideoMediaInfo.primaryContainer(source?.container) ?: "mp4")
            } else {
                "mp4"
            },
            expectedBytes = if (isStatic) source?.size?.takeIf { it > 0 } else null,
            estimatedBytes = size(item, quality, source),
            isStatic = isStatic,
            mediaSourceId = wanted,
            audio = audio(source, isStatic),
            subtitles = subtitles,
            subtitleUrls = subtitles.filter { it.fileName != null }.associate {
                it.index to subtitleUrl(base, item.id, source?.id ?: item.id, it)
            },
        )
    }

    private fun transcodeUrl(
        base: HttpUrl,
        client: JellyfinClient,
        item: MediaItem,
        quality: DownloadQuality,
        source: MediaSourceInfo?,
        kind: Kind,
        playSessionId: String?,
    ): HttpUrl {
        val url = base.newBuilder().addPathSegment("Videos").addPathSegment(item.id).addPathSegment("stream.mp4")
        source?.id?.takeIf { it.isNotEmpty() }?.let { url.addQueryParameter("mediaSourceId", it) }
        // Without these the server names its output after the title alone, and
        // two TVs saving it at once would write the same file.
        url.addQueryParameter("DeviceId", client.deviceIdentity)
        playSessionId?.let { url.addQueryParameter("PlaySessionId", it) }
        if (kind == Kind.REMUX) {
            url.addQueryParameter("VideoCodec", "h264,hevc")
            url.addQueryParameter("AudioCodec", "aac,ac3,eac3")
            url.addQueryParameter("AllowVideoStreamCopy", "true")
            url.addQueryParameter("AllowAudioStreamCopy", "true")
        } else {
            url.addQueryParameter("VideoCodec", "h264")
            url.addQueryParameter("AudioCodec", "aac")
            // VideoBitRate is the name Jellyfin reads; the other is kept for
            // servers that read it.
            url.addQueryParameter("VideoBitRate", quality.maxBitrate.toString())
            url.addQueryParameter("MaxVideoBitRate", quality.maxBitrate.toString())
            quality.maxFrame?.let { (width, height) ->
                url.addQueryParameter("MaxWidth", width.toString())
                url.addQueryParameter("MaxHeight", height.toString())
            }
        }
        url.addQueryParameter("static", "false")
        return url.build()
    }

    private fun subtitleUrl(base: HttpUrl, itemId: String, sourceId: String, track: SavedTrack): String {
        checkId(sourceId)
        return base.newBuilder().addPathSegment("Videos").addPathSegment(itemId).addPathSegment(sourceId)
            .addPathSegment("Subtitles").addPathSegment(track.index.toString()).addPathSegment("0")
            .addPathSegment("Stream.${track.format}").build().toString()
    }

    /** Every audio track of the source file; a transcode carries one, the default. */
    private fun audio(source: MediaSourceInfo?, isStatic: Boolean): List<SavedTrack> {
        val tracks = source?.let(PlaybackAudioTrack::tracks).orEmpty()
        val kept = if (isStatic) tracks else listOfNotNull(tracks.firstOrNull { it.isDefault } ?: tracks.firstOrNull())
        return kept.mapIndexed { n, it ->
            SavedTrack(it.index, it.displayName, it.languageCode, it.isDefault, ordinal = n)
        }
    }

    /**
     * Text subtitles outside the file are saved beside it. Those inside play
     * from the source file; a transcode drops them, so they are saved too.
     */
    private fun subtitles(source: MediaSourceInfo?, isStatic: Boolean): List<SavedTrack> {
        val codecs = source?.mediaStreams.orEmpty()
            .filter { it.type.equals("Subtitle", ignoreCase = true) }
            .associate { it.index to it.codec?.lowercase(Locale.ROOT) }
        var embedded = 0
        return source?.let(PlaybackSubtitleTrack::tracks).orEmpty().mapNotNull { track ->
            val inFile = !track.isExternal
            val ordinal = if (inFile) embedded++ else null
            if (isStatic && inFile) {
                return@mapNotNull SavedTrack(
                    track.index, track.displayName, track.languageCode, track.isDefault, ordinal = ordinal,
                )
            }
            val format = textSubtitles[codecs[track.index]] ?: return@mapNotNull null
            val name = DownloadNames.subtitle(track.index, format) ?: return@mapNotNull null
            SavedTrack(
                track.index, track.displayName, track.languageCode, track.isDefault, fileName = name, format = format,
            )
        }
    }

    private fun videoCodec(source: MediaSourceInfo?): String? = source?.mediaStreams
        ?.firstOrNull { it.type.equals("Video", ignoreCase = true) }?.codec?.lowercase(Locale.ROOT)

    private fun checkId(id: String) {
        if (!safeId.matches(id)) throw JellyfinException.InvalidUrl()
    }
}
