package app.finlet.core.jellyfin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JellyfinModelsTest {

    @Test
    fun `unknown item type decodes as UNKNOWN`() {
        val item = JellyfinJson.decodeFromString(
            MediaItem.serializer(),
            """{"Id":"x","Name":"Trailer thing","Type":"Trailer"}"""
        )
        assertEquals(JellyfinItemType.UNKNOWN, item.type)
    }

    @Test
    fun `known item type decodes`() {
        val item = JellyfinJson.decodeFromString(
            MediaItem.serializer(),
            """{"Id":"x","Name":"A movie","Type":"Movie"}"""
        )
        assertEquals(JellyfinItemType.MOVIE, item.type)
    }

    @Test
    fun `quick connect initiate may omit Authenticated`() {
        val result = JellyfinJson.decodeFromString(
            QuickConnectResult.serializer(),
            """{"Secret":"s","Code":"123456"}"""
        )
        assertFalse(result.authenticated)
    }

    @Test
    fun `transcode reasons decode from array`() {
        val source = JellyfinJson.decodeFromString(
            MediaSourceInfo.serializer(),
            """{"Id":"m","TranscodeReasons":["VideoCodecNotSupported","AudioCodecNotSupported"]}"""
        )
        assertEquals(
            listOf("VideoCodecNotSupported", "AudioCodecNotSupported"),
            source.transcodeReasons
        )
    }

    @Test
    fun `transcode reasons decode from comma-joined string`() {
        val source = JellyfinJson.decodeFromString(
            MediaSourceInfo.serializer(),
            """{"Id":"m","TranscodeReasons":"VideoCodecNotSupported, ContainerNotSupported"}"""
        )
        assertEquals(
            listOf("VideoCodecNotSupported", "ContainerNotSupported"),
            source.transcodeReasons
        )
    }

    @Test
    fun `dotnet 7-digit fraction timestamps parse`() {
        assertNotNull(JellyfinDate.parse("2024-05-01T20:11:04.1234567Z"))
        assertNotNull(JellyfinDate.parse("2024-05-01T20:11:04Z"))
        assertNull(JellyfinDate.parse(null))
        assertNull(JellyfinDate.parse("not a date"))
    }

    @Test
    fun `grown-up detection is derived from password or admin`() {
        // Jellyfin 12 says HasPassword for everyone; the cap marks the kid.
        val cap = JellyfinUser.Policy(isAdministrator = false, maxParentalRating = 13)
        assertFalse(JellyfinUser(id = "0", name = "nina", hasPassword = true, policy = cap).isGrownUp)
        assertTrue(
            JellyfinUser(id = "0", name = "admin", policy = cap.copy(isAdministrator = true)).isGrownUp
        )
        assertFalse(JellyfinUser(id = "1", name = "kid").isGrownUp)
        assertTrue(JellyfinUser(id = "2", name = "parent", hasPassword = true).isGrownUp)
        assertTrue(
            JellyfinUser(
                id = "3", name = "admin",
                policy = JellyfinUser.Policy(isAdministrator = true)
            ).isGrownUp
        )
    }

    @Test
    fun `blur hash prefers exact tag then any of kind`() {
        val item = JellyfinJson.decodeFromString(
            MediaItem.serializer(),
            """
            {"Id":"x","Name":"n","Type":"Movie",
             "ImageTags":{"Primary":"tag1"},
             "ImageBlurHashes":{"Primary":{"tag1":"hash1","other":"hash2"}}}
            """.trimIndent()
        )
        assertEquals("hash1", item.primaryBlurHash)
        assertEquals("hash1", item.blurHash("Primary", "tag1"))
        assertNotNull(item.blurHash("Primary", "missing-tag"))
        assertNull(item.blurHash("Backdrop"))
    }

    @Test
    fun `segment types tolerate unknown values`() {
        val result = JellyfinJson.decodeFromString(
            MediaSegmentsResult.serializer(),
            """{"Items":[{"Id":"a","Type":"Intro","StartTicks":0,"EndTicks":600000000},
                        {"Id":"b","Type":"FutureThing","StartTicks":0,"EndTicks":1}]}"""
        )
        assertEquals(MediaSegment.SegmentType.INTRO, result.items[0].type)
        assertEquals(60.0, result.items[0].endSeconds, 0.001)
        assertEquals(MediaSegment.SegmentType.UNKNOWN, result.items[1].type)
    }

    @Test
    fun `device profile serializes with PascalCase keys and defaults`() {
        val json = JellyfinJson.encodeToString(
            DeviceProfile.serializer(), DeviceProfile.finlet(maxStreamingBitrate = 12_000_000)
        )
        assertTrue(json.contains("\"MaxStreamingBitrate\":12000000"))
        assertTrue(json.contains("\"Protocol\":\"hls\""))
        assertTrue(json.contains("\"IsRequired\":false"))
        // hevc listed before h264 so HDR survives a forced re-encode.
        assertTrue(json.contains("\"VideoCodec\":\"hevc,h264\""))
    }

    @Test
    fun `a cached capped kid reads back as a kid and a bare record keeps the cap`() {
        // What an earlier version stored for nina: judged by the new rule.
        val cached = JellyfinJson.decodeFromString(
            JellyfinUser.serializer(),
            """{"Id":"g","Name":"nina","HasPassword":true,"Policy":{"IsAdministrator":false,"MaxParentalRating":13}}""",
        )
        assertFalse(cached.isGrownUp)
        val bare = JellyfinUser(id = "g", name = "nina", hasPassword = true)
        assertTrue(bare.isGrownUp)
        assertFalse(bare.keepingPolicyOf(cached).isGrownUp)
        // A record that does carry a policy is the truth.
        val lifted = bare.copy(policy = JellyfinUser.Policy(isAdministrator = false))
        assertTrue(lifted.keepingPolicyOf(cached).isGrownUp)
        assertTrue(bare.copy(id = "other").keepingPolicyOf(cached).isGrownUp)
    }

    @Test
    fun `query filters decode both shapes and encode strings`() {
        val decoded = JellyfinJson.decodeFromString(
            QueryFilters.serializer(),
            """{"Genres":[{"Name":"Comedy","Id":"1"},"Family",{"Id":"2"},null],"Tags":["a"," "]}""",
        )
        assertEquals(QueryFilters(listOf("Comedy", "Family"), listOf("a")), decoded)
        val encoded = JellyfinJson.encodeToString(QueryFilters.serializer(), decoded)
        assertEquals("""{"Genres":["Comedy","Family"],"Tags":["a"]}""", encoded)
        assertEquals(decoded, JellyfinJson.decodeFromString(QueryFilters.serializer(), encoded))
        assertTrue(JellyfinJson.decodeFromString(QueryFilters.serializer(), "{}").isEmpty)
        assertTrue(JellyfinJson.decodeFromString(QueryFilters.serializer(), """{"Genres":null}""").isEmpty)
    }

    @Test
    fun `detail metadata decodes with its helpers`() {
        val movie = JellyfinJson.decodeFromString(
            MediaItem.serializer(),
            """{"Id":"m","Name":"M","Type":"Movie","Taglines":[" ","Imagine."],"CommunityRating":6.864,
               "CriticRating":87,"Studios":[{"Name":"Disney","Id":"s1"}],"LocalTrailerCount":1,
               "PremiereDate":"1992-11-25T00:00:00.0000000Z","RunTimeTicks":54000000000,
               "RemoteTrailers":[{"Url":"https://www.youtube.com/watch?v=x","Name":"T"},
                                 {"Url":"https://example.com/t.mp4"},{"Url":null}],
               "ImageTags":{"Logo":"l1"},"BackdropImageTags":["b1"],
               "UserData":{"PlaybackPositionTicks":18000000000}}""",
        )
        assertEquals("Imagine.", movie.tagline)
        assertEquals(6.864, movie.communityRating!!, 0.0)
        assertEquals(87.0, movie.criticRating!!, 0.0)
        assertEquals(listOf(NameIdPair("s1", "Disney")), movie.studios)
        assertEquals(1, movie.localTrailerCount)
        assertEquals("1992-11-25T00:00:00Z", movie.premiered.toString())
        assertEquals(listOf(true, false, false), movie.remoteTrailers!!.map { it.isYouTube })
        assertEquals(listOf(false, true, false), movie.remoteTrailers!!.map { it.isDirectlyPlayable })
        assertEquals(ImageSource("m", "l1"), movie.logoImageSource)
        assertEquals(ImageSource("m", "b1"), movie.backdropImageSource)
        assertEquals(3600.0, movie.remainingSeconds!!, 0.0)
        val now = java.time.Instant.parse("2026-11-08T20:00:00Z")
        assertEquals("2026-11-08T21:00:00Z", movie.endsAt(now).toString())
        assertFalse(RemoteTrailer("https://notyoutube.com/x").isYouTube)
    }

    @Test
    fun `an episode falls back to its series art and a group never ends`() {
        val episode = JellyfinJson.decodeFromString(
            MediaItem.serializer(),
            """{"Id":"e","Name":"E","Type":"Episode","ImageTags":{"Primary":"p"},"BackdropImageTags":[],
               "ParentLogoItemId":"s","ParentLogoImageTag":"pl","ParentBackdropItemId":"s",
               "ParentBackdropImageTags":["pb"],"SeriesPrimaryImageTag":"sp"}""",
        )
        assertEquals(ImageSource("s", "pl"), episode.logoImageSource)
        assertEquals(ImageSource("s", "pb"), episode.backdropImageSource)
        assertNull(episode.remainingSeconds)
        assertNull(episode.endsAt())
        assertNull(episode.tagline)
        val series = MediaItem(id = "s", name = "S", type = JellyfinItemType.SERIES, runTimeTicks = 600_000_000)
        assertNull(series.endsAt())
        assertNull(series.logoImageSource)
    }

    @Test
    fun `person and live tv types decode by wire name`() {
        fun type(wire: String) = JellyfinJson.decodeFromString(
            MediaItem.serializer(), """{"Id":"x","Name":"x","Type":"$wire"}""",
        ).type
        assertEquals(JellyfinItemType.PERSON, type("Person"))
        assertEquals(JellyfinItemType.TV_CHANNEL, type("TvChannel"))
        assertEquals(JellyfinItemType.LIVE_TV_CHANNEL, type("LiveTvChannel"))
        assertEquals(JellyfinItemType.PROGRAM, type("Program"))
        assertEquals(JellyfinItemType.LIVE_TV_PROGRAM, type("LiveTvProgram"))
        assertEquals(JellyfinItemType.RECORDING, type("Recording"))
        assertEquals(JellyfinItemType.UNKNOWN, type("Trailer"))
    }

    @Test fun `a cached record with no policy waits for the server`() {
        val bare = JellyfinUser("u", "U", hasPassword = true)
        assertTrue(bare.isGrownUp)
        assertFalse(bare.untilConfirmed().isGrownUp)
        assertTrue(bare.untilConfirmed().asRecorded().isGrownUp)

        // One with a policy, or with nothing to claim, has nothing to wait for.
        val admin = bare.copy(policy = JellyfinUser.Policy(isAdministrator = true))
        assertEquals(admin, admin.untilConfirmed())
        assertTrue(admin.copy(rightsUnconfirmed = true).isGrownUp)
        val child = bare.copy(hasPassword = false)
        assertEquals(child, child.untilConfirmed())
    }

    @Test fun `waiting for the server is never written down`() {
        val json = kotlinx.serialization.json.Json.encodeToString(
            JellyfinUser.serializer(), JellyfinUser("u", "U", hasPassword = true).untilConfirmed(),
        )
        assertFalse(json.contains("nconfirmed"))
    }
}
