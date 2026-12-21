package app.finlet.core.playback

import app.finlet.core.jellyfin.JellyfinJson
import app.finlet.core.jellyfin.MediaSourceInfo
import app.finlet.core.prefs.TrackPreferences
import kotlinx.serialization.decodeFromString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Port of MovieTimeTests/PlaybackSelectionTests.swift (the pure
// PlaybackSelector half) plus the PlaybackSelector/ResolvedPlayback parts of
// PlaybackCorrectnessTests.swift. TranscodeReasons decoding tolerance is
// covered in JellyfinModelsTest; the TrackChoice-level preference rules in
// TrackPreferencesTest.

class PlaybackResolutionTest {

    private fun source(
        container: String = "mkv",
        directPlay: Boolean? = null,
        directStream: Boolean? = null,
        transcodingUrl: String? = null,
        transcodeReasons: List<String>? = null,
        videoCodec: String? = null,
    ): MediaSourceInfo {
        val streams = buildList {
            if (videoCodec != null) {
                add(MediaSourceInfo.MediaStream(type = "Video", codec = videoCodec, index = 0))
            }
        }
        return MediaSourceInfo(
            id = "src-1",
            container = container,
            supportsDirectPlay = directPlay,
            supportsDirectStream = directStream,
            transcodingUrl = transcodingUrl,
            transcodeReasons = transcodeReasons,
            mediaStreams = streams.ifEmpty { null },
        )
    }

    // MARK: Classification ladder

    @Test
    fun `direct play wins regardless of transcoding url`() {
        val s = source(
            container = "mp4",
            directPlay = true,
            transcodingUrl = "/videos/x/master.m3u8",
            videoCodec = "h264",
        )
        assertEquals(PlaybackMethod.DIRECT_PLAY, PlaybackSelector.classify(s))
    }

    @Test
    fun `mkv with copyable video and container reason is direct stream`() {
        // The headline case: MKV + HEVC + EAC3 — server repackages, video copied.
        val s = source(
            directStream = true,
            transcodingUrl = "/videos/x/master.m3u8",
            transcodeReasons = listOf("ContainerNotSupported", "AudioCodecNotSupported"),
            videoCodec = "hevc",
        )
        assertEquals(PlaybackMethod.DIRECT_STREAM, PlaybackSelector.classify(s))
    }

    @Test
    fun `video reencode reason forces transcode`() {
        val s = source(
            transcodingUrl = "/videos/x/master.m3u8",
            transcodeReasons = listOf("VideoCodecNotSupported"),
            videoCodec = "vc1",
        )
        assertEquals(PlaybackMethod.TRANSCODE, PlaybackSelector.classify(s))

        // Even a copyable codec is a transcode when the server says the
        // video itself is the problem (e.g. level/profile beyond us).
        val levelLimited = source(
            transcodingUrl = "/videos/x/master.m3u8",
            transcodeReasons = listOf("VideoLevelNotSupported"),
            videoCodec = "hevc",
        )
        assertEquals(PlaybackMethod.TRANSCODE, PlaybackSelector.classify(levelLimited))
    }

    @Test
    fun `unknown video codec with transcoding url is transcode`() {
        val s = source(transcodingUrl = "/videos/x/master.m3u8")
        assertEquals(PlaybackMethod.TRANSCODE, PlaybackSelector.classify(s))
    }

    @Test
    fun `supports direct stream without url is direct stream`() {
        val s = source(directStream = true)
        assertEquals(PlaybackMethod.DIRECT_STREAM, PlaybackSelector.classify(s))
    }

    @Test
    fun `nothing supported is transcode`() {
        assertEquals(PlaybackMethod.TRANSCODE, PlaybackSelector.classify(source()))
    }

    // MARK: Audio track parsing

    @Test
    fun `audio tracks parse from media streams`() {
        val src = MediaSourceInfo(mediaStreams = listOf(
            MediaSourceInfo.MediaStream(type = "Video", codec = "hevc", index = 0),
            MediaSourceInfo.MediaStream(
                type = "Audio", codec = "aac", index = 1, language = "eng",
                displayTitle = "English (AAC Stereo)", isDefault = true,
            ),
            MediaSourceInfo.MediaStream(
                type = "Audio", codec = "ac3", index = 2, language = "spa",
                displayTitle = "Español (AC3 5.1)",
            ),
            MediaSourceInfo.MediaStream(type = "Subtitle", codec = "srt", index = 3),
        ))

        val tracks = PlaybackAudioTrack.tracks(src)
        assertEquals(listOf(1, 2), tracks.map { it.index })
        assertEquals("English (AAC Stereo)", tracks[0].displayName)
        assertTrue(tracks[0].isDefault)
        assertEquals("eng", tracks[0].languageCode)
        assertEquals("Español (AC3 5.1)", tracks[1].displayName)
        assertFalse(tracks[1].isDefault)
    }

    @Test
    fun `audio track display name fallbacks`() {
        val src = MediaSourceInfo(mediaStreams = listOf(
            MediaSourceInfo.MediaStream(type = "Audio", codec = "aac", index = 1, title = "Director commentary"),
            MediaSourceInfo.MediaStream(type = "Audio", codec = "aac", index = 2, language = "eng"),
            MediaSourceInfo.MediaStream(type = "Audio", codec = "aac", index = 3),
        ))
        val tracks = PlaybackAudioTrack.tracks(src)
        assertEquals("Director commentary", tracks[0].displayName)
        // Language code resolves to a human name (locale-dependent spelling,
        // but never empty and never the generic fallback).
        assertFalse(tracks[1].displayName.isEmpty())
        assertNotEquals("Track 2", tracks[1].displayName)
        assertEquals("Track 3", tracks[2].displayName)
    }

    @Test
    fun `audio tracks without index are skipped`() {
        val src = MediaSourceInfo(mediaStreams = listOf(
            MediaSourceInfo.MediaStream(type = "Audio", codec = "aac"),
            MediaSourceInfo.MediaStream(type = "Audio", codec = "aac", index = 4, displayTitle = "Usable"),
        ))
        val tracks = PlaybackAudioTrack.tracks(src)
        assertEquals(listOf(4), tracks.map { it.index })
    }

    // MARK: Subtitle track parsing

    @Test
    fun `subtitle tracks parse embedded external and pgs`() {
        val json = """
        {
            "Id": "src-1",
            "MediaStreams": [
                {"Type": "Video", "Codec": "hevc", "Index": 0},
                {"Type": "Audio", "Codec": "eac3", "Index": 1},
                {"Type": "Subtitle", "Codec": "mov_text", "Index": 2,
                 "DisplayTitle": "English (Embedded)", "Language": "eng", "IsDefault": true},
                {"Type": "Subtitle", "Codec": "subrip", "Index": 3,
                 "DisplayTitle": "English (SRT)", "IsExternal": true, "DeliveryMethod": "External"},
                {"Type": "Subtitle", "Codec": "pgssub", "Index": 4,
                 "DisplayTitle": "English (PGS)", "DeliveryMethod": "Encode"}
            ]
        }
        """.trimIndent()
        val src = JellyfinJson.decodeFromString<MediaSourceInfo>(json)
        val tracks = PlaybackSubtitleTrack.tracks(src)
        assertEquals(listOf(2, 3, 4), tracks.map { it.index })

        val embedded = tracks[0]
        assertEquals("English (Embedded)", embedded.displayName)
        assertTrue(embedded.isDefault)
        assertFalse(embedded.isExternal)
        assertFalse(embedded.isImageBased)

        val external = tracks[1]
        assertTrue(external.isExternal)
        assertFalse(external.isImageBased)

        val pgs = tracks[2]
        assertFalse(pgs.isExternal)
        assertTrue(pgs.isImageBased)
    }

    @Test
    fun `subtitle track display name fallbacks and index requirement`() {
        val src = MediaSourceInfo(mediaStreams = listOf(
            MediaSourceInfo.MediaStream(type = "Subtitle", codec = "subrip", index = 2, title = "Signs only"),
            MediaSourceInfo.MediaStream(type = "Subtitle", codec = "subrip", index = 3, language = "eng"),
            MediaSourceInfo.MediaStream(type = "Subtitle", codec = "subrip", index = 4),
            MediaSourceInfo.MediaStream(type = "Subtitle", codec = "subrip"), // no index → unusable
        ))
        val tracks = PlaybackSubtitleTrack.tracks(src)
        assertEquals(listOf(2, 3, 4), tracks.map { it.index })
        assertEquals("Signs only", tracks[0].displayName)
        assertFalse(tracks[1].displayName.isEmpty())
        assertNotEquals("Subtitle 2", tracks[1].displayName)
        assertEquals("Subtitle 3", tracks[2].displayName)
    }

    @Test
    fun `non subtitle streams are not subtitle tracks`() {
        val src = MediaSourceInfo(mediaStreams = listOf(
            MediaSourceInfo.MediaStream(type = "Video", codec = "h264", index = 0),
            MediaSourceInfo.MediaStream(type = "Audio", codec = "aac", index = 1),
        ))
        assertTrue(PlaybackSubtitleTrack.tracks(src).isEmpty())
    }

    // MARK: Track-language preference → stream indexes (source-level API)

    private fun prefSource(
        audio: List<Triple<Int, String?, Boolean>>,
        subs: List<Pair<Int, String?>> = emptyList(),
    ): MediaSourceInfo {
        val streams = audio.map { (index, lang, isDefault) ->
            MediaSourceInfo.MediaStream(type = "Audio", index = index, language = lang, isDefault = isDefault)
        } + subs.map { (index, lang) ->
            MediaSourceInfo.MediaStream(type = "Subtitle", codec = "subrip", index = index, language = lang)
        }
        return MediaSourceInfo(id = "src", mediaStreams = streams)
    }

    @Test
    fun `preferred audio index picks matching non-default track`() {
        val src = prefSource(audio = listOf(Triple(1, "eng", true), Triple(2, "fra", false)))
        val picked = PlaybackSelector.preferredTrackIndexes(
            source = src,
            preferences = TrackPreferences(audioLanguage = "fra"),
        )
        assertEquals(2, picked.audio)
        assertNull(picked.subtitle)
    }

    @Test
    fun `preferred audio matching default needs no index`() {
        // Requesting the default's own index would force a pointless
        // stream re-request.
        val src = prefSource(audio = listOf(Triple(1, "eng", true), Triple(2, "fra", false)))
        val picked = PlaybackSelector.preferredTrackIndexes(
            source = src,
            preferences = TrackPreferences(audioLanguage = "eng"),
        )
        assertNull(picked.audio)
    }

    @Test
    fun `preferred subtitle index matches language`() {
        val src = prefSource(
            audio = listOf(Triple(1, "eng", true)),
            subs = listOf(3 to "eng", 4 to "spa"),
        )
        val picked = PlaybackSelector.preferredTrackIndexes(
            source = src,
            preferences = TrackPreferences(subtitleLanguage = "spa"),
        )
        assertEquals(4, picked.subtitle)
    }

    @Test
    fun `explicit subtitle off requests off sentinel`() {
        // OFF is an enforced choice, not an absence: the resolve must send
        // Jellyfin's -1 sentinel so the server can't re-enable a default
        // subtitle track.
        val src = prefSource(audio = listOf(Triple(1, "eng", true)), subs = listOf(3 to "eng"))
        val picked = PlaybackSelector.preferredTrackIndexes(
            source = src,
            preferences = TrackPreferences(subtitleLanguage = TrackPreferences.SUBTITLES_OFF),
        )
        assertEquals(PlaybackSelector.SUBTITLE_STREAM_OFF, picked.subtitle)

        // A source with no subtitle streams has nothing to turn off — no
        // pointless re-request.
        val noSubs = prefSource(audio = listOf(Triple(1, "eng", true)))
        assertNull(
            PlaybackSelector.preferredTrackIndexes(
                source = noSubs,
                preferences = TrackPreferences(subtitleLanguage = TrackPreferences.SUBTITLES_OFF),
            ).subtitle
        )
    }

    @Test
    fun `language normalization bridges code forms through the source api`() {
        // A remembered "en-US" must match a stream tagged "eng", and "de"
        // must match a file tagged with the 639-2/B "ger".
        val bcp47 = prefSource(audio = listOf(Triple(1, "spa", true), Triple(2, "eng", false)))
        assertEquals(
            2,
            PlaybackSelector.preferredTrackIndexes(
                source = bcp47,
                preferences = TrackPreferences(audioLanguage = "en-US"),
            ).audio
        )

        val bibliographic = prefSource(audio = listOf(Triple(1, "eng", true), Triple(2, "ger", false)))
        assertEquals(
            2,
            PlaybackSelector.preferredTrackIndexes(
                source = bibliographic,
                preferences = TrackPreferences(audioLanguage = "de"),
            ).audio
        )
    }

    // MARK: PlayMethod mapping for reports

    @Test
    fun `report play method mapping`() {
        assertEquals("DirectPlay", PlaybackMethod.LOCAL_FILE.reportPlayMethod)
        assertEquals("DirectPlay", PlaybackMethod.DIRECT_PLAY.reportPlayMethod)
        assertEquals("DirectStream", PlaybackMethod.DIRECT_STREAM.reportPlayMethod)
        assertEquals("Transcode", PlaybackMethod.TRANSCODE.reportPlayMethod)
    }

    @Test
    fun `resolved playback builds report context`() {
        val resolved = ResolvedPlayback(
            url = "http://example/stream",
            method = PlaybackMethod.DIRECT_STREAM,
            mediaSourceId = "src-1",
            playSessionId = "sess-1",
        )
        val context = resolved.reportContext
        assertEquals("sess-1", context.playSessionId)
        assertEquals("src-1", context.mediaSourceId)
        assertEquals("DirectStream", context.playMethod)
    }

    // MARK: Video-copy codec set is public API

    @Test
    fun `video copy codec set covers the profile's copyable codecs`() {
        assertEquals(setOf("h264", "avc", "hevc", "h265"), PlaybackSelector.videoCopyCodecs)
    }
}
