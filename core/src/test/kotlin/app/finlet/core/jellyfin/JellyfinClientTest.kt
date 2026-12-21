package app.finlet.core.jellyfin

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeEngine : HttpEngine {
    val requests = mutableListOf<HttpRequestSpec>()
    var nextStatus = 200
    var nextBody: String = "{}"
    var handler: ((HttpRequestSpec) -> HttpResponseData?)? = null

    override suspend fun execute(request: HttpRequestSpec): HttpResponseData {
        requests.add(request)
        handler?.invoke(request)?.let { return it }
        return HttpResponseData(nextStatus, nextBody.encodeToByteArray())
    }

    val last: HttpRequestSpec get() = requests.last()
}

class JellyfinClientTest {

    private fun makeClient(engine: FakeEngine, basePath: String = ""): JellyfinClient {
        val client = JellyfinClient(engine, deviceId = "test-device", deviceName = "Android TV")
        client.baseUrl = "http://example.com:8096$basePath".toHttpUrl()
        client.userId = "user-1"
        client.accessToken = "tok"
        return client
    }

    @Test
    fun `auth header carries client identity and token`() = runTest {
        val engine = FakeEngine()
        engine.nextBody = """{"Items":[]}"""
        val client = makeClient(engine)
        client.views()
        assertEquals(
            "MediaBrowser Client=\"MovieTime\", Device=\"Android TV\", " +
                "DeviceId=\"test-device\", Version=\"1.0\", Token=\"tok\"",
            engine.last.headers["Authorization"]
        )
    }

    @Test
    fun `continue watching asks for videos, not half-watched seasons`() = runTest {
        val engine = FakeEngine()
        engine.nextBody = """{"Items":[]}"""
        makeClient(engine).resumeItems()
        assertTrue(engine.last.url, engine.last.url.contains("MediaTypes=Video"))
    }

    @Test
    fun `auth header carries the build version`() = runTest {
        val engine = FakeEngine()
        engine.nextBody = """{"Items":[]}"""
        val client = JellyfinClient(engine, deviceId = "test-device", appVersion = "1.0.7")
        client.baseUrl = "http://example.com:8096".toHttpUrl()
        client.userId = "user-1"
        client.views()
        assertTrue(engine.last.headers["Authorization"]!!.endsWith("Version=\"1.0.7\""))
    }

    @Test
    fun `quick connect omits stale token but keeps identity`() = runTest {
        val engine = FakeEngine()
        engine.nextBody = """{"Secret":"s","Code":"1"}"""
        val client = makeClient(engine)
        client.quickConnectInitiate()
        val header = engine.last.headers["Authorization"]!!
        assertFalse(header.contains("Token="))
        assertTrue(header.contains("DeviceId=\"test-device\""))
        assertEquals("POST", engine.last.method)
    }

    @Test
    fun `reverse-proxy base path survives url joins`() = runTest {
        val engine = FakeEngine()
        engine.nextBody = """{"Items":[]}"""
        val client = makeClient(engine, basePath = "/jellyfin")
        client.views()
        assertTrue(engine.last.url.startsWith("http://example.com:8096/jellyfin/Users/user-1/Views"))
    }

    @Test
    fun `server-relative transcoding url resolves against proxied base`() {
        val engine = FakeEngine()
        val client = makeClient(engine, basePath = "/jellyfin")
        val resolved = client.resolveServerPath("/videos/abc/master.m3u8?DeviceId=x&api_key=y")
        assertEquals(
            "http://example.com:8096/jellyfin/videos/abc/master.m3u8?DeviceId=x&api_key=y",
            resolved
        )
    }

    @Test
    fun `subtitle selection disables direct play except for the off sentinel`() = runTest {
        val engine = FakeEngine()
        engine.nextBody = """{"MediaSources":[]}"""
        val client = makeClient(engine)

        client.playbackInfo("item-1", subtitleStreamIndex = 3)
        assertTrue(engine.last.url.contains("SubtitleStreamIndex=3"))
        assertTrue(engine.last.url.contains("EnableDirectPlay=false"))

        client.playbackInfo("item-1", subtitleStreamIndex = -1)
        assertTrue(engine.last.url.contains("SubtitleStreamIndex=-1"))
        assertFalse(engine.last.url.contains("EnableDirectPlay"))

        client.playbackInfo("item-1")
        assertFalse(engine.last.url.contains("SubtitleStreamIndex"))
    }

    @Test
    fun `playback info sends device profile body and bitrate query`() = runTest {
        val engine = FakeEngine()
        engine.nextBody = """{"MediaSources":[]}"""
        val client = makeClient(engine)
        client.maxStreamingBitrate = StreamQuality.HIGH.maxBitrate
        client.playbackInfo("item-1")
        assertTrue(engine.last.url.contains("MaxStreamingBitrate=12000000"))
        val body = engine.last.body!!.decodeToString()
        assertTrue(body.contains("\"DeviceProfile\""))
        assertTrue(body.contains("\"MaxStreamingBitrate\":12000000"))
    }

    @Test
    fun `items query carries the flat-grid and fields conventions`() = runTest {
        val engine = FakeEngine()
        engine.nextBody = """{"Items":[]}"""
        val client = makeClient(engine)
        client.items(
            ItemQuery(
                recursive = true,
                includeItemTypes = listOf(JellyfinItemType.MOVIE, JellyfinItemType.SERIES),
                genres = listOf("Animation", "Family"),
            )
        )
        val url = engine.last.url
        assertTrue(url.contains("Recursive=true"))
        assertTrue(url.contains("IncludeItemTypes=Movie,Series") || url.contains("IncludeItemTypes=Movie%2CSeries"))
        assertTrue(url.contains("CollapseBoxSetItems=false"))
        assertTrue(url.contains("Genres=Animation%7CFamily") || url.contains("Genres=Animation|Family"))
        assertTrue(url.contains("Fields="))
    }

    @Test
    fun `item count uses the grid query with limit zero and server total`() = runTest {
        val engine = FakeEngine()
        engine.nextBody = """{"Items":[],"TotalRecordCount":8}"""
        val client = makeClient(engine)
        val count = client.itemCount(ItemQuery(
            parentId = "movies", recursive = true,
            includeItemTypes = listOf(JellyfinItemType.MOVIE), sortBy = "SortName",
        ))
        assertEquals(8, count)
        val url = engine.last.url
        assertTrue(url.contains("ParentId=movies"))
        assertTrue(url.contains("Recursive=true"))
        assertTrue(url.contains("IncludeItemTypes=Movie"))
        assertTrue(url.contains("SortBy=SortName"))
        assertTrue(url.contains("Limit=0"))
        assertTrue(url.contains("CollapseBoxSetItems=false"))
    }

    @Test
    fun `stream url embeds ApiKey and static flag`() {
        val engine = FakeEngine()
        val client = makeClient(engine)
        val url = client.streamUrl("item-1", "src-1", "mkv")!!
        assertTrue(url.contains("/Videos/item-1/stream.mkv"))
        assertTrue(url.contains("static=true"))
        assertTrue(url.contains("mediaSourceId=src-1"))
        // Jellyfin 12.4 rejects the old api_key parameter with 401.
        assertTrue(url.contains("ApiKey=tok"))
        assertFalse(url.contains("api_key"))
    }

    @Test
    fun `audio and trickplay urls carry ApiKey too`() {
        val client = makeClient(FakeEngine())
        for (url in listOf(client.audioStreamUrl("song")!!, client.trickplayUrl("m", 320, 0, null)!!)) {
            assertTrue(url, url.contains("ApiKey=tok"))
            assertFalse(url, url.contains("api_key"))
        }
    }

    private fun answer(status: Int, body: String = "") = HttpResponseData(status, body.encodeToByteArray())

    /** Answers Filters2 and the legacy route separately. */
    private fun filtersEngine(modern: HttpResponseData, legacy: HttpResponseData) = FakeEngine().apply {
        handler = { if (it.url.contains("/Items/Filters2")) modern else legacy }
    }

    @Test
    fun `filters reads object genres from Filters2 without asking the legacy route`() = runTest {
        val engine = filtersEngine(
            modern = answer(200, """{"Genres":[{"Name":"Comedy","Id":"g1"},{"Name":" ","Id":"g2"}],"Tags":["space"]}"""),
            legacy = answer(500),
        )
        assertEquals(QueryFilters(listOf("Comedy"), listOf("space")), makeClient(engine).filters())
        assertEquals(1, engine.requests.size)
        assertTrue(engine.last.url.contains("userId=user-1"))
    }

    @Test
    fun `filters falls back to the legacy route when Filters2 fails or is empty`() = runTest {
        val legacy = answer(200, """{"Genres":["Family"],"Tags":[]}""")
        for (modern in listOf(answer(404), answer(200, """{"Genres":[],"Tags":[]}"""))) {
            assertEquals(listOf("Family"), makeClient(filtersEngine(modern, legacy)).filters().genres)
        }
    }

    @Test
    fun `an empty Filters2 answer survives a legacy failure and both failing throws`() = runTest {
        val empty = answer(200, """{"Genres":[],"Tags":[]}""")
        assertTrue(makeClient(filtersEngine(empty, answer(500))).filters().isEmpty)
        val error = runCatching { makeClient(filtersEngine(answer(404), answer(500))).filters() }.exceptionOrNull()
        assertEquals(404, (error as JellyfinException.Http).status)
    }

    @Test
    fun `media segments repeats the type key`() = runTest {
        val engine = FakeEngine().apply { nextBody = """{"Items":[]}""" }
        makeClient(engine).mediaSegments("ep")
        assertEquals(5, Regex("includeSegmentTypes=").findAll(engine.last.url).count())
        assertFalse(engine.last.url.contains("%2C"))
    }

    @Test
    fun `items sends sort order people studios and favorites`() = runTest {
        val engine = FakeEngine().apply { nextBody = """{"Items":[]}""" }
        makeClient(engine).items(
            ItemQuery(
                sortBy = ItemQuery.RECENTLY_ADDED_SORT_BY,
                sortOrder = ItemQuery.RECENTLY_ADDED_SORT_ORDER,
                personIds = listOf("p1"),
                studioIds = listOf("s1", "s2"),
                isFavorite = true,
            )
        )
        val url = engine.last.url.toHttpUrl()
        assertEquals("DateCreated,SortName", url.queryParameter("SortBy"))
        assertEquals("Descending,Ascending", url.queryParameter("SortOrder"))
        assertEquals("p1", url.queryParameter("PersonIds"))
        assertEquals("s1,s2", url.queryParameter("StudioIds"))
        assertEquals("true", url.queryParameter("IsFavorite"))
        assertTrue(url.queryParameter("Fields")!!.contains("Taglines"))

        makeClient(engine).items(ItemQuery(sortOrder = "Descending"))
        assertFalse("no SortOrder without SortBy", engine.last.url.contains("SortOrder"))
        assertFalse(engine.last.url.contains("IsFavorite"))
    }

    @Test
    fun `local trailers decodes the bare array`() = runTest {
        val engine = FakeEngine().apply { nextBody = """[{"Id":"t1","Name":"Trailer","Type":"Trailer"}]""" }
        assertEquals(listOf("t1"), makeClient(engine).localTrailers("m").map { it.id })
        assertTrue(engine.last.url.contains("/Items/m/LocalTrailers"))
    }

    @Test
    fun `playback info names the version only when one is chosen`() = runTest {
        val engine = FakeEngine().apply { nextBody = """{"MediaSources":[]}""" }
        val client = makeClient(engine)
        client.playbackInfo("m", mediaSourceId = "m-3d")
        assertTrue(engine.last.url.contains("MediaSourceId=m-3d"))
        client.playbackInfo("m")
        assertFalse(engine.last.url.contains("MediaSourceId"))
    }

    @Test
    fun `user for token asks as that token and not its own`() = runTest {
        val engine = FakeEngine().apply { nextBody = """{"Id":"k","Name":"Kid"}""" }
        val client = makeClient(engine)
        assertEquals("k", client.userForToken("other").id)
        val header = engine.last.headers["Authorization"]!!
        assertTrue(header.contains("Token=\"other\""))
        assertFalse(header.contains("Token=\"tok\""))
        assertTrue(engine.last.url.endsWith("/Users/Me"))

        engine.nextStatus = 401
        val error = runCatching { client.userForToken("gone") }.exceptionOrNull()
        assertEquals(401, (error as JellyfinException.Http).status)
    }

    @Test
    fun `clearing a resume position posts only the position`() = runTest {
        val engine = FakeEngine().apply { nextBody = "" }
        makeClient(engine).clearResumePosition("m")
        assertEquals("POST", engine.last.method)
        assertTrue(engine.last.url.contains("/UserItems/m/UserData?userId=user-1"))
        assertEquals("""{"PlaybackPositionTicks":0}""", engine.last.body!!.decodeToString())
    }

    @Test
    fun `http errors surface with status`() = runTest {
        val engine = FakeEngine()
        engine.nextStatus = 401
        val client = makeClient(engine)
        try {
            client.views()
            throw AssertionError("expected JellyfinException.Http")
        } catch (e: JellyfinException.Http) {
            assertEquals(401, e.status)
        }
    }

    @Test
    fun `client log filename parses both casings and tolerates junk`() {
        assertEquals(
            "server.log",
            JellyfinClient.clientLogFileName("""{"FileName":"server.log"}""".encodeToByteArray())
        )
        assertEquals(
            "server.log",
            JellyfinClient.clientLogFileName("""{"fileName":"server.log"}""".encodeToByteArray())
        )
        assertNull(JellyfinClient.clientLogFileName(ByteArray(0)))
        assertNull(JellyfinClient.clientLogFileName("not json".encodeToByteArray()))
    }

    @Test
    fun `display prefs write is read-modify-write preserving siblings`() = runTest {
        val engine = FakeEngine()
        engine.nextBody = """{"Id":"usersettings","CustomPrefs":{"avatarEmoji":"🦊"}}"""
        val client = makeClient(engine)
        client.setCustomPref("homeRowCuration", "{}")
        val posted = engine.last.body!!.decodeToString()
        assertTrue(posted.contains("avatarEmoji"))
        assertTrue(posted.contains("homeRowCuration"))
        assertTrue(engine.last.url.contains("client=MovieTime"))
    }

    @Test
    fun `setCustomPrefs writes multiple keys in one POST and blanks nulls`() = runTest {
        val engine = FakeEngine()
        engine.nextBody = """{"Id":"usersettings","CustomPrefs":{"avatarId":"storybook.fox","homeRowCuration":"{}"}}"""
        val client = makeClient(engine)
        client.setCustomPrefs(
            linkedMapOf("avatarId" to null, "avatarEmoji" to "🐯"),
            userId = "kid-1",
            token = "kid-token",
        )
        assertEquals(2, engine.requests.size) // 1 GET + 1 POST
        assertEquals("GET", engine.requests[0].method)
        assertTrue(engine.requests[0].url.contains("userId=kid-1"))
        assertTrue(engine.requests[0].headers["Authorization"]!!.contains("Token=\"kid-token\""))
        assertEquals("POST", engine.requests[1].method)
        assertTrue(engine.requests[1].url.contains("userId=kid-1"))
        assertTrue(engine.requests[1].headers["Authorization"]!!.contains("Token=\"kid-token\""))
        val posted = engine.requests[1].body!!.decodeToString()
        assertTrue(posted.contains(""""homeRowCuration":"{}""""))
        assertTrue(posted.contains(""""avatarId":"""""))
        assertTrue(posted.contains(""""avatarEmoji":"🐯""""))
    }

    @Test
    fun `a failed prefs read fails the write instead of erasing the bag`() = runTest {
        val engine = FakeEngine()
        val client = makeClient(engine)
        val failures = listOf<(HttpRequestSpec) -> HttpResponseData>(
            { HttpResponseData(503, ByteArray(0)) },
            { HttpResponseData(200, "<html>proxy</html>".encodeToByteArray()) },
            { throw java.io.IOException("timeout") },
        )
        for (failure in failures) {
            engine.handler = { if (it.method == "GET") failure(it) else null }
            assertTrue(runCatching { client.setCustomPrefs(mapOf("avatarEmoji" to "🐯")) }.isFailure)
        }
        assertTrue(engine.requests.none { it.method == "POST" })
    }

    @Test
    fun `a prefs write sends back fields and keys this app does not know`() = runTest {
        val engine = FakeEngine()
        engine.nextBody = """{"Id":"guid","Client":"MovieTime","IndexBy":null,"NewField":{"a":[1]},"ShowSidebar":true,
            "CustomPrefs":{"chromecastVersion":"stable","homesection0":null,"homeRowCuration":"{}"}}"""
        val client = makeClient(engine)
        client.setCustomPrefs(mapOf("avatarEmoji" to "🐯"))
        val posted = JellyfinJson.parseToJsonElement(engine.last.body!!.decodeToString()).jsonObject
        assertEquals("guid", posted["Id"]!!.jsonPrimitive.content)
        assertEquals("""{"a":[1]}""", posted["NewField"].toString())
        assertEquals("true", posted["ShowSidebar"].toString())
        val prefs = posted["CustomPrefs"]!!.jsonObject
        assertEquals(setOf("chromecastVersion", "homesection0", "homeRowCuration", "avatarEmoji"), prefs.keys)
        assertEquals("stable", prefs["chromecastVersion"]!!.jsonPrimitive.content)
        // A null among them used to fail the read of the whole bag.
        assertEquals(mapOf("chromecastVersion" to "stable", "homeRowCuration" to "{}"), client.customPrefs())
    }

    @Test
    fun `a prefs write stays with the profile, token and server it started for`() = runTest {
        val engine = FakeEngine()
        val client = makeClient(engine)
        engine.handler = {
            // The profile and the server change while the read is out.
            client.userId = "user-2"
            client.accessToken = "tok-2"
            client.baseUrl = "http://other.example:8096".toHttpUrl()
            null
        }
        client.setCustomPrefs(mapOf("avatarEmoji" to "🐯"))
        assertEquals(listOf("GET", "POST"), engine.requests.map { it.method })
        for (request in engine.requests) {
            assertTrue(request.url.startsWith("http://example.com:8096/"))
            assertTrue(request.url.contains("userId=user-1"))
            assertTrue(request.headers["Authorization"]!!.endsWith("Token=\"tok\""))
        }
    }

    @Test
    fun `two prefs writes at once do not undo each other`() = runTest {
        var bag = "{}"
        val engine = object : HttpEngine {
            override suspend fun execute(request: HttpRequestSpec): HttpResponseData {
                val answer = if (request.method == "GET") bag else "".also { bag = request.body!!.decodeToString() }
                kotlinx.coroutines.delay(10)
                return HttpResponseData(200, answer.encodeToByteArray())
            }
        }
        val client = JellyfinClient(engine, deviceId = "d", deviceName = "TV").apply {
            baseUrl = "http://example.com:8096".toHttpUrl()
            userId = "user-1"
            accessToken = "tok"
        }
        kotlinx.coroutines.coroutineScope {
            launch { client.setCustomPrefs(mapOf("avatarId" to "animals.fox", "avatarEmoji" to "🦊")) }
            launch { client.setCustomPref("homeRowCuration", "{}") }
            launch { client.setCustomPrefs(mapOf("avatarId" to "animals.panda", "avatarEmoji" to "🐼")) }
        }
        val prefs = JellyfinJson.parseToJsonElement(bag).jsonObject["CustomPrefs"]!!.jsonObject
        assertEquals(setOf("avatarId", "avatarEmoji", "homeRowCuration"), prefs.keys)
        assertEquals("animals.panda", prefs["avatarId"]!!.jsonPrimitive.content)
    }
}
