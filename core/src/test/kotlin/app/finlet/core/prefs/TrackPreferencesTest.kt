package app.finlet.core.prefs

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class TrackPreferencesTest {

    // Remember (per-profile language memory)

    @Test
    fun `remembering audio language records the code`() {
        val prefs = TrackPreferences().rememberingAudioLanguage("eng")
        assertEquals("eng", prefs.audioLanguage)
        assertNull(prefs.subtitleLanguage)
    }

    @Test
    fun `remembering audio ignores null and empty codes`() {
        val prefs = TrackPreferences(audioLanguage = "eng")
        assertSame(prefs, prefs.rememberingAudioLanguage(null))
        assertSame(prefs, prefs.rememberingAudioLanguage(""))
    }

    @Test
    fun `remembering the already-stored audio language is a no-op`() {
        val prefs = TrackPreferences(audioLanguage = "eng")
        assertSame(prefs, prefs.rememberingAudioLanguage("eng"))
    }

    @Test
    fun `remembering subtitle language records the code`() {
        val prefs = TrackPreferences().rememberingSubtitleLanguage("fra")
        assertEquals("fra", prefs.subtitleLanguage)
    }

    @Test
    fun `explicit off stores the off sentinel`() {
        val prefs = TrackPreferences(subtitleLanguage = "eng")
            .rememberingSubtitleLanguage(null, explicitOff = true)
        assertEquals(TrackPreferences.SUBTITLES_OFF, prefs.subtitleLanguage)
        assertEquals("off", prefs.subtitleLanguage)
    }

    @Test
    fun `null subtitle code without explicit off is ignored`() {
        val prefs = TrackPreferences(subtitleLanguage = "eng")
        assertSame(prefs, prefs.rememberingSubtitleLanguage(null))
        assertSame(prefs, prefs.rememberingSubtitleLanguage(""))
    }

    // Re-apply (preferred stream indexes)

    private val multiAudio = listOf(
        TrackChoice(index = 1, languageCode = "eng", isDefault = true),
        TrackChoice(index = 2, languageCode = "ger"),
        TrackChoice(index = 3, languageCode = "jpn"),
    )

    private val subtitles = listOf(
        TrackChoice(index = 10, languageCode = "fre"),
        TrackChoice(index = 11, languageCode = "eng"),
    )

    @Test
    fun `no preferences request nothing`() {
        val result = TrackSelection.preferredTrackIndexes(multiAudio, subtitles, TrackPreferences())
        assertNull(result.audio)
        assertNull(result.subtitle)
    }

    @Test
    fun `audio preference picks the matching stream across code forms`() {
        // Preference "de" (alpha-2) matches a track tagged "ger" (639-2/B).
        val result = TrackSelection.preferredTrackIndexes(
            multiAudio, emptyList(), TrackPreferences(audioLanguage = "de")
        )
        assertEquals(2, result.audio)
    }

    @Test
    fun `audio preference matching the default stream requests nothing`() {
        val result = TrackSelection.preferredTrackIndexes(
            multiAudio, emptyList(), TrackPreferences(audioLanguage = "en")
        )
        assertNull(result.audio)
    }

    @Test
    fun `single audio track never triggers a re-request`() {
        val single = listOf(TrackChoice(index = 1, languageCode = "ger"))
        val result = TrackSelection.preferredTrackIndexes(
            single, emptyList(), TrackPreferences(audioLanguage = "deu")
        )
        assertNull(result.audio)
    }

    @Test
    fun `unmatched audio preference requests nothing`() {
        val result = TrackSelection.preferredTrackIndexes(
            multiAudio, emptyList(), TrackPreferences(audioLanguage = "ko")
        )
        assertNull(result.audio)
    }

    @Test
    fun `subtitle preference picks the first matching stream`() {
        val result = TrackSelection.preferredTrackIndexes(
            emptyList(), subtitles, TrackPreferences(subtitleLanguage = "en")
        )
        assertEquals(11, result.subtitle)
    }

    @Test
    fun `explicit off requests the off sentinel when subtitles exist`() {
        val result = TrackSelection.preferredTrackIndexes(
            emptyList(), subtitles,
            TrackPreferences(subtitleLanguage = TrackPreferences.SUBTITLES_OFF)
        )
        assertEquals(TrackSelection.SUBTITLE_STREAM_OFF, result.subtitle)
        assertEquals(-1, result.subtitle)
    }

    @Test
    fun `explicit off with no subtitle streams requests nothing`() {
        val result = TrackSelection.preferredTrackIndexes(
            emptyList(), emptyList(),
            TrackPreferences(subtitleLanguage = TrackPreferences.SUBTITLES_OFF)
        )
        assertNull(result.subtitle)
    }

    @Test
    fun `unmatched subtitle preference requests nothing`() {
        val result = TrackSelection.preferredTrackIndexes(
            emptyList(), subtitles, TrackPreferences(subtitleLanguage = "ko")
        )
        assertNull(result.subtitle)
    }

    // Persistence shape (matches iOS Codable output)

    @Test
    fun `json round trip preserves both fields including the off sentinel`() {
        val prefs = TrackPreferences(audioLanguage = "eng", subtitleLanguage = "off")
        val encoded = Json.encodeToString(TrackPreferences.serializer(), prefs)
        assertEquals(prefs, Json.decodeFromString(TrackPreferences.serializer(), encoded))
    }

    @Test
    fun `decodes the iOS-encoded shape`() {
        val prefs = Json.decodeFromString(
            TrackPreferences.serializer(),
            """{"audioLanguage":"eng","subtitleLanguage":"off"}"""
        )
        assertEquals("eng", prefs.audioLanguage)
        assertEquals(TrackPreferences.SUBTITLES_OFF, prefs.subtitleLanguage)
    }
}
