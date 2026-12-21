package app.finlet.core.playback

import app.finlet.core.jellyfin.MediaSourceInfo
import app.finlet.core.prefs.LanguageCodes
import app.finlet.core.prefs.PreferredTrackIndexes
import app.finlet.core.prefs.TrackChoice
import app.finlet.core.prefs.TrackPreferences
import app.finlet.core.prefs.TrackSelection
import java.util.Locale
import java.util.MissingResourceException

// Playback path resolution
// Pure logic for "given a PlaybackInfo response, how do we actually play
// this?" — kept out of the store layer so the decision is unit-testable.
// The possible paths, best to worst:
//   LOCAL_FILE     a completed download on disk
//   DIRECT_PLAY    the player fetches the original file untouched
//   DIRECT_STREAM  server repackages (HLS), copying the video stream and at
//                  most transcoding audio — the MKV/EAC3 remux path
//   TRANSCODE      server re-encodes the video (slow, lossy, last resort)
//
// Port of MovieTime/Core/PlaybackResolution.swift. `LanguageCodes` and the
// preference re-apply logic live in app.finlet.core.prefs.

enum class PlaybackMethod {
    LOCAL_FILE,
    DIRECT_PLAY,
    DIRECT_STREAM,
    TRANSCODE;

    /**
     * The PlayMethod string Jellyfin expects in playback reports. Local
     * files play the original media untouched — report as DirectPlay.
     */
    val reportPlayMethod: String
        get() = when (this) {
            LOCAL_FILE, DIRECT_PLAY -> "DirectPlay"
            DIRECT_STREAM -> "DirectStream"
            TRANSCODE -> "Transcode"
        }
}

/**
 * ISO 639-2/T three-letter code → ISO 639-1 two-letter code, built from the
 * JDK locale tables — the JDK's display-name lookup only resolves reliably
 * from the two-letter form.
 */
private val alpha3ToAlpha2: Map<String, String> by lazy {
    buildMap {
        for (two in Locale.getISOLanguages()) {
            try {
                val three = Locale(two).isO3Language
                if (three.isNotEmpty()) putIfAbsent(three.lowercase(Locale.ROOT), two)
            } catch (_: MissingResourceException) {
                // No alpha-3 mapping for this code — skip it.
            }
        }
    }
}

/**
 * One audio track of a media source, parsed from its MediaStreams — the
 * model behind the audio-track pickers for server-driven (HLS) playback.
 */
data class PlaybackAudioTrack(
    /** The stream index within the media source (`AudioStreamIndex`). */
    val index: Int,
    val displayName: String,
    val languageCode: String? = null,
    val isDefault: Boolean = false,
) {
    companion object {
        /**
         * Every audio stream of the source, in stream order. Display name
         * preference: DisplayTitle → Title → localized language → "Track N".
         */
        fun tracks(source: MediaSourceInfo): List<PlaybackAudioTrack> {
            val audioStreams = (source.mediaStreams ?: emptyList())
                .filter { it.type?.lowercase(Locale.ROOT) == "audio" }
            return audioStreams.mapIndexedNotNull { offset, stream ->
                val index = stream.index ?: return@mapIndexedNotNull null
                val name = stream.displayTitle
                    ?: stream.title
                    ?: stream.language?.let { localizedLanguageName(it) }
                    ?: "Track ${offset + 1}"
                PlaybackAudioTrack(
                    index = index,
                    displayName = name,
                    languageCode = stream.language,
                    isDefault = stream.isDefault ?: false,
                )
            }
        }

        /**
         * "eng" → "English" (Jellyfin reports ISO 639 codes); null when the
         * code doesn't resolve to a human name.
         */
        internal fun localizedLanguageName(code: String): String? {
            if (code.isEmpty()) return null
            val alpha3 = LanguageCodes.alpha3(code) ?: return null
            val tag = alpha3ToAlpha2[alpha3] ?: alpha3
            val name = Locale(tag).getDisplayLanguage(Locale.getDefault())
            if (name.isEmpty()) return null
            // The JDK echoes the code back when it has no name for it —
            // that's "unresolvable", mirror the iOS nil.
            if (name.equals(tag, ignoreCase = true) || name.equals(alpha3, ignoreCase = true)) return null
            return name
        }
    }
}

/**
 * One subtitle stream of a media source, parsed from its MediaStreams —
 * the model behind the server-side entries of the subtitle pickers
 * (external srt/vtt, PGS burn-in, embedded tracks on HLS playback).
 */
data class PlaybackSubtitleTrack(
    /** The stream index within the media source (`SubtitleStreamIndex`). */
    val index: Int,
    val displayName: String,
    val languageCode: String? = null,
    val isDefault: Boolean = false,
    /** Sidecar file next to the media (srt/vtt on the server). */
    val isExternal: Boolean = false,
    /** Image-based subs (PGS/VobSub) — playable only via server burn-in. */
    val isImageBased: Boolean = false,
) {
    companion object {
        /** Codecs that are bitmaps rather than text. */
        internal val imageCodecs: Set<String> = setOf("pgssub", "pgs", "dvdsub", "dvbsub", "vobsub")

        /**
         * Every subtitle stream of the source, in stream order. Display name
         * preference mirrors the audio tracks: DisplayTitle → Title →
         * localized language → "Subtitle N".
         */
        fun tracks(source: MediaSourceInfo): List<PlaybackSubtitleTrack> {
            val subtitleStreams = (source.mediaStreams ?: emptyList())
                .filter { it.type?.lowercase(Locale.ROOT) == "subtitle" }
            return subtitleStreams.mapIndexedNotNull { offset, stream ->
                val index = stream.index ?: return@mapIndexedNotNull null
                val name = stream.displayTitle
                    ?: stream.title
                    ?: stream.language?.let { PlaybackAudioTrack.localizedLanguageName(it) }
                    ?: "Subtitle ${offset + 1}"
                val codec = stream.codec?.lowercase(Locale.ROOT) ?: ""
                PlaybackSubtitleTrack(
                    index = index,
                    displayName = name,
                    languageCode = stream.language,
                    isDefault = stream.isDefault ?: false,
                    isExternal = stream.isExternal ?: false,
                    isImageBased = codec in imageCodecs,
                )
            }
        }
    }
}

/**
 * Session identity attached to playback reports so the server can tie
 * start/progress/stop to the PlaybackInfo session it handed out — without
 * these, Jellyfin can't reliably clean up transcodes or show the session
 * in the dashboard.
 */
data class PlaybackReportContext(
    val playSessionId: String? = null,
    val mediaSourceId: String? = null,
    /** Jellyfin PlayMethod: "DirectPlay" | "DirectStream" | "Transcode". */
    val playMethod: String? = null,
)

/**
 * Everything the player needs to start: the URL, which path it represents,
 * and the server-side audio tracks (for the picker on HLS playback).
 */
data class ResolvedPlayback(
    val url: String,
    val method: PlaybackMethod,
    val mediaSourceId: String? = null,
    val playSessionId: String? = null,
    val audioTracks: List<PlaybackAudioTrack> = emptyList(),
    /**
     * The AudioStreamIndex this stream was requested with (transcode/remux
     * switching re-requests the stream with a different index).
     */
    val selectedAudioStreamIndex: Int? = null,
    /** Server-side subtitle streams of the source (external, PGS, embedded). */
    val subtitleTracks: List<PlaybackSubtitleTrack> = emptyList(),
    /**
     * The SubtitleStreamIndex this stream was requested with — non-null
     * means the server is delivering/burning that subtitle.
     */
    val selectedSubtitleStreamIndex: Int? = null,
) {
    /**
     * The report context for this resolution — what start/progress/stop
     * reports should carry so the server session stays honest.
     */
    val reportContext: PlaybackReportContext
        get() = PlaybackReportContext(
            playSessionId = playSessionId,
            mediaSourceId = mediaSourceId,
            playMethod = method.reportPlayMethod,
        )
}

object PlaybackSelector {
    /** Video codecs the device profile lets the server copy through into HLS. */
    val videoCopyCodecs: Set<String> = setOf("h264", "avc", "hevc", "h265")

    /**
     * TranscodeReasons that force a video re-encode. Anything else
     * (container/audio/subtitle reasons) leaves the video stream copyable.
     */
    internal val videoReencodeReasons: Set<String> = setOf(
        "VideoCodecNotSupported",
        "VideoCodecTagNotSupported",
        "VideoProfileNotSupported",
        "VideoLevelNotSupported",
        "VideoBitDepthNotSupported",
        "VideoFramerateNotSupported",
        "VideoResolutionNotSupported",
        "VideoBitrateNotSupported",
        "VideoRangeTypeNotSupported",
        "AnamorphicVideoNotSupported",
        "InterlacedVideoNotSupported",
        "RefFramesNotSupported",
        "ContainerBitrateExceedsLimit",
    )

    /**
     * Jellyfin's explicit "no subtitle stream" sentinel for
     * SubtitleStreamIndex — requesting it tells the server to deliver/burn
     * nothing, even where its own defaults would enable a track.
     */
    const val SUBTITLE_STREAM_OFF: Int = TrackSelection.SUBTITLE_STREAM_OFF

    /**
     * The stream indexes a resolve should request to honor the profile's
     * remembered track languages — the [MediaSourceInfo]-level entry point;
     * the rules live in [TrackSelection.preferredTrackIndexes].
     */
    fun preferredTrackIndexes(
        source: MediaSourceInfo,
        preferences: TrackPreferences,
    ): PreferredTrackIndexes = TrackSelection.preferredTrackIndexes(
        audioTracks = PlaybackAudioTrack.tracks(source).map {
            TrackChoice(index = it.index, languageCode = it.languageCode, isDefault = it.isDefault)
        },
        subtitleTracks = PlaybackSubtitleTrack.tracks(source).map {
            TrackChoice(index = it.index, languageCode = it.languageCode, isDefault = it.isDefault)
        },
        preferences = preferences,
    )

    /**
     * Classifies how a media source will actually play.
     * - DIRECT_PLAY: the server says the file is playable as-is.
     * - DIRECT_STREAM: there's a transcoding URL but the video stream will be
     *   copied (codec is copyable and no reason forces a re-encode), or the
     *   server flagged SupportsDirectStream without a URL.
     * - TRANSCODE: everything else.
     */
    fun classify(source: MediaSourceInfo): PlaybackMethod {
        if (source.supportsDirectPlay == true) return PlaybackMethod.DIRECT_PLAY
        if (source.transcodingUrl != null) {
            val reasons = (source.transcodeReasons ?: emptyList()).toSet()
            val videoCodec = source.mediaStreams
                ?.firstOrNull { it.type?.lowercase(Locale.ROOT) == "video" }
                ?.codec?.lowercase(Locale.ROOT)
            val copyable = videoCodec != null && videoCodec in videoCopyCodecs
            if (copyable && reasons.none { it in videoReencodeReasons }) {
                return PlaybackMethod.DIRECT_STREAM
            }
            return PlaybackMethod.TRANSCODE
        }
        if (source.supportsDirectStream == true) return PlaybackMethod.DIRECT_STREAM
        return PlaybackMethod.TRANSCODE
    }
}
