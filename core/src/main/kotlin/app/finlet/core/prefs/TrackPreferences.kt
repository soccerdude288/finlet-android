package app.finlet.core.prefs

import kotlinx.serialization.Serializable

/**
 * Per-profile track language preferences: the last audio/subtitle LANGUAGE
 * the profile chose in the player, applied to every later resolve (new
 * items, next sessions, Up Next chaining). Languages, not stream indexes —
 * indexes are per-file and meaningless across items.
 *
 * Port of `TrackPreferences` (MovieTime/Core/AppModels.swift) plus the
 * remember helpers from AppStoreMedia.swift and the re-apply logic from
 * `PlaybackSelector.preferredTrackIndexes` (PlaybackResolution.swift).
 * JSON shape matches the iOS Codable output: `{"audioLanguage":…,
 * "subtitleLanguage":…}` with nulls omitted.
 */
@Serializable
data class TrackPreferences(
    /** ISO-639 code of the preferred audio track ("eng"); null = no choice. */
    val audioLanguage: String? = null,
    /**
     * ISO-639 code of the preferred subtitle track; null = no choice
     * recorded; [SUBTITLES_OFF] = explicitly none.
     */
    val subtitleLanguage: String? = null,
) {

    /**
     * Records the language of a chosen audio track so later resolves keep
     * it. Blank/null codes and no-op changes return this instance.
     */
    fun rememberingAudioLanguage(languageCode: String?): TrackPreferences {
        if (languageCode.isNullOrEmpty()) return this
        if (audioLanguage == languageCode) return this
        return copy(audioLanguage = languageCode)
    }

    /**
     * Records a chosen subtitle language — or the explicit "off" choice
     * ([explicitOff]), so autoplay chains don't resurrect subtitles a kid
     * turned off.
     */
    fun rememberingSubtitleLanguage(
        languageCode: String?,
        explicitOff: Boolean = false,
    ): TrackPreferences {
        val value = if (explicitOff) SUBTITLES_OFF else languageCode
        if (value.isNullOrEmpty()) return this
        if (subtitleLanguage == value) return this
        return copy(subtitleLanguage = value)
    }

    companion object {
        /**
         * Sentinel for "the user explicitly turned subtitles off" (can't
         * collide with ISO-639 codes in practice — stored, never displayed).
         */
        const val SUBTITLES_OFF = "off"
    }
}

/**
 * Minimal view of one audio or subtitle stream, enough for preference
 * re-apply — the player layer maps its own track models onto this.
 */
data class TrackChoice(
    /** The stream index within the media source. */
    val index: Int,
    /** ISO-639 language tag as reported by the server, if any. */
    val languageCode: String? = null,
    /** Whether the server flags this stream as the default. */
    val isDefault: Boolean = false,
)

/** The stream indexes a resolve should request; null = plain default. */
data class PreferredTrackIndexes(
    val audio: Int? = null,
    val subtitle: Int? = null,
)

/**
 * Re-applies a profile's remembered track languages to a media source's
 * streams. Port of `PlaybackSelector.preferredTrackIndexes`.
 */
object TrackSelection {

    /**
     * Jellyfin's explicit "no subtitle stream" sentinel for
     * SubtitleStreamIndex — requesting it tells the server to deliver/burn
     * nothing, even where its own defaults would enable a track.
     */
    const val SUBTITLE_STREAM_OFF = -1

    /**
     * The stream indexes a resolve should request to honor the profile's
     * remembered track languages. Audio: only when the source has multiple
     * audio tracks and the preferred language is NOT already the default
     * (requesting the default's index would force an unnecessary stream
     * re-request). Subtitle: the first stream matching the preferred
     * language; an explicit "off" preference requests the
     * [SUBTITLE_STREAM_OFF] sentinel (when the source has any subtitle
     * stream to turn off) so the server can't re-enable a default track.
     * Both null = play the plain default stream.
     */
    fun preferredTrackIndexes(
        audioTracks: List<TrackChoice>,
        subtitleTracks: List<TrackChoice>,
        preferences: TrackPreferences,
    ): PreferredTrackIndexes {
        var audioIndex: Int? = null
        val wantedAudio = LanguageCodes.alpha3(preferences.audioLanguage)
        if (wantedAudio != null && audioTracks.size > 1) {
            val match = audioTracks.firstOrNull {
                LanguageCodes.alpha3(it.languageCode) == wantedAudio
            }
            if (match != null) {
                val fallback = audioTracks.firstOrNull { it.isDefault } ?: audioTracks.firstOrNull()
                if (match.index != fallback?.index) {
                    audioIndex = match.index
                }
            }
        }

        var subtitleIndex: Int? = null
        if (preferences.subtitleLanguage == TrackPreferences.SUBTITLES_OFF) {
            // Explicit OFF must reach the server (a source with no subtitle
            // streams has nothing to turn off — skip the re-request there).
            if (subtitleTracks.isNotEmpty()) {
                subtitleIndex = SUBTITLE_STREAM_OFF
            }
        } else {
            val wanted = LanguageCodes.alpha3(preferences.subtitleLanguage)
            if (wanted != null) {
                subtitleIndex = subtitleTracks.firstOrNull {
                    LanguageCodes.alpha3(it.languageCode) == wanted
                }?.index
            }
        }
        return PreferredTrackIndexes(audio = audioIndex, subtitle = subtitleIndex)
    }
}
