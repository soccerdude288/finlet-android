package app.finlet.core.livetv

import app.finlet.core.jellyfin.HttpEngine
import app.finlet.core.jellyfin.HttpRequestSpec
import app.finlet.core.jellyfin.HttpResponseData
import app.finlet.core.jellyfin.JellyfinClient
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinJson
import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LiveTvApiTest {

    private class FakeEngine(var respond: (HttpRequestSpec) -> HttpResponseData) : HttpEngine {
        val requests = mutableListOf<HttpRequestSpec>()
        override suspend fun execute(request: HttpRequestSpec): HttpResponseData {
            requests += request
            return respond(request)
        }
    }

    private fun ok(json: String) = HttpResponseData(200, json.encodeToByteArray())

    private fun client(signedIn: Boolean = true) = JellyfinClient(FakeEngine { ok("{}") }, deviceId = "dev").apply {
        baseUrl = "https://host.example/jellyfin".toHttpUrl()
        if (signedIn) {
            userId = "u1"
            accessToken = "tok"
        }
    }

    private fun api(engine: FakeEngine, signedIn: Boolean = true) = JellyfinLiveTvApi(client(signedIn), engine) {
        LiveTvCodecSupport(mpeg2Video = true, h264 = true, hevc = false, ac3 = true, eac3 = false, aac = true, mp2 = false)
    }

    private fun body(request: HttpRequestSpec): JsonObject =
        JellyfinJson.parseToJsonElement(request.body!!.decodeToString()).jsonObject

    @Test
    fun `channels and programmes ask for this user's guide`() = runTest {
        val engine = FakeEngine { ok("""{"Items":[{"Id":"c1","Name":"One","ChannelNumber":"1.1"}]}""") }
        val api = api(engine)
        assertEquals("1.1", api.channels().single().number)
        val channels = engine.requests.single().url.toHttpUrl()
        assertEquals("/jellyfin/LiveTv/Channels", channels.encodedPath)
        assertEquals("u1", channels.queryParameter("userId"))
        assertTrue("Token=\"tok\"" in engine.requests.single().headers.getValue("Authorization"))
        assertTrue("Client=\"MovieTime\"" in engine.requests.single().headers.getValue("Authorization"))

        engine.respond = { ok("""{"Items":[]}""") }
        api.programs(listOf("c1", "c2"), t0, minutes(360))
        val programs = engine.requests.last().url.toHttpUrl()
        assertEquals("/jellyfin/LiveTv/Programs", programs.encodedPath)
        assertEquals("c1,c2", programs.queryParameter("ChannelIds"))
        assertEquals(LiveTvDate.format(t0), programs.queryParameter("MinEndDate"))
        assertEquals(LiveTvDate.format(minutes(360)), programs.queryParameter("MaxStartDate"))

        val before = engine.requests.size
        assertTrue(api.programs(emptyList(), t0, minutes(1)).isEmpty())
        assertEquals(before, engine.requests.size)
    }

    @Test
    fun `nothing is asked without a user`() = runTest {
        val engine = FakeEngine { ok("{}") }
        try {
            api(engine, signedIn = false).channels()
            fail("expected NotConnected")
        } catch (_: JellyfinException.NotConnected) {
        }
        assertTrue(engine.requests.isEmpty())
    }

    @Test
    fun `a tune opens the live stream with this device's profile and a long timeout`() = runTest {
        val engine = FakeEngine {
            ok("""{"MediaSources":[{"Id":"ms","SupportsDirectPlay":true,"LiveStreamId":"ls"}],"PlaySessionId":"ps"}""")
        }
        val plan = api(engine).tune("c1", allowDirect = true)
        assertEquals(
            "https://host.example/jellyfin/Videos/c1/stream.ts?static=true&MediaSourceId=ms&LiveStreamId=ls&PlaySessionId=ps&ApiKey=tok",
            plan.url,
        )
        val request = engine.requests.single()
        assertEquals("/jellyfin/Items/c1/PlaybackInfo", request.url.toHttpUrl().encodedPath)
        assertEquals("true", request.url.toHttpUrl().queryParameter("AutoOpenLiveStream"))
        assertEquals(30_000L, request.timeoutMillis)
        val sent = body(request)
        assertTrue(sent.getValue("AutoOpenLiveStream").jsonPrimitive.boolean)
        assertTrue(sent.getValue("EnableDirectPlay").jsonPrimitive.boolean)
        val direct = sent.getValue("DeviceProfile").jsonObject.getValue("DirectPlayProfiles").jsonArray.single().jsonObject
        assertEquals("mpeg2video,h264", direct.getValue("VideoCodec").jsonPrimitive.content)
        assertEquals("ac3,aac", direct.getValue("AudioCodec").jsonPrimitive.content)
    }

    @Test
    fun `the fallback tune takes no raw stream`() = runTest {
        val engine = FakeEngine {
            ok("""{"MediaSources":[{"Id":"ms","TranscodingUrl":"/videos/c1/master.m3u8?a=1","LiveStreamId":"ls"}]}""")
        }
        assertTrue(api(engine).tune("c1", allowDirect = false).isHls)
        val sent = body(engine.requests.single())
        assertFalse(sent.getValue("EnableDirectPlay").jsonPrimitive.boolean)
        assertFalse(sent.getValue("EnableDirectStream").jsonPrimitive.boolean)
        assertTrue(sent.getValue("DeviceProfile").jsonObject.getValue("DirectPlayProfiles").jsonArray.isEmpty())
    }

    @Test
    fun `a tuner opened for a stream we can't use goes straight back`() = runTest {
        val engine = FakeEngine { request ->
            ok(if ("PlaybackInfo" in request.url) """{"MediaSources":[{"Id":"ms","LiveStreamId":"ls"}]}""" else "")
        }
        try {
            api(engine).tune("c1", allowDirect = true)
            fail("expected no playable stream")
        } catch (e: LiveTvTuneException) {
            assertEquals(LiveTvTuneError.NO_PLAYABLE_STREAM, e.error)
        }
        val stopped = engine.requests.last()
        assertTrue(stopped.url.endsWith("/Sessions/Playing/Stopped"))
        assertEquals("ls", body(stopped).getValue("LiveStreamId").jsonPrimitive.content)
    }

    @Test
    fun `reports carry the live stream and never throw`() = runTest {
        val plan = LiveTvPlaybackPlan("c1", "http://x", "DirectStream", "ms", "ls", "ps")
        val engine = FakeEngine { throw IOException("gone") }
        val api = api(engine)
        api.report(LiveTvPlaybackEvent.Start, plan)
        api.report(LiveTvPlaybackEvent.Progress(isPaused = true), plan)
        api.report(LiveTvPlaybackEvent.Stopped, plan)
        assertEquals(
            listOf("Sessions/Playing", "Sessions/Playing/Progress", "Sessions/Playing/Stopped"),
            engine.requests.map { it.url.substringAfter("/jellyfin/") },
        )
        engine.requests.forEach {
            val sent = body(it)
            assertEquals("c1", sent.getValue("ItemId").jsonPrimitive.content)
            assertEquals("ls", sent.getValue("LiveStreamId").jsonPrimitive.content)
            assertEquals("ps", sent.getValue("PlaySessionId").jsonPrimitive.content)
        }
        assertTrue(body(engine.requests[1]).getValue("IsPaused").jsonPrimitive.boolean)
        assertNull(body(engine.requests[0])["IsPaused"])
    }
}
