package app.finlet.core.download

import app.finlet.core.jellyfin.HttpEngine
import app.finlet.core.jellyfin.HttpRequestSpec
import app.finlet.core.jellyfin.HttpResponseData
import app.finlet.core.jellyfin.JellyfinClient
import app.finlet.core.jellyfin.JellyfinException
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Ports the downloadPlan half of JellyfinClientTests. */
class DownloadPlannerTest {
    private class Engine : HttpEngine {
        val requests = mutableListOf<HttpRequestSpec>()
        var sources: (String?) -> String = { "[]" }
        override suspend fun execute(request: HttpRequestSpec): HttpResponseData {
            requests += request
            val asked = request.url.toHttpUrl().queryParameter("MediaSourceId")
            return HttpResponseData(200, """{"MediaSources":${sources(asked)},"PlaySessionId":"session-1"}""".encodeToByteArray())
        }
    }

    private val engine = Engine()
    private val client = JellyfinClient(engine, deviceId = "device-1").apply {
        baseUrl = "http://example.com:8096/jellyfin".toHttpUrl()
        userId = "user-1"
        accessToken = "tok123"
    }

    private fun sources(json: String) { engine.sources = { json } }

    private suspend fun plan(quality: DownloadQuality, version: String? = null, runtimeTicks: Long? = null) =
        DownloadPlanner.plan(client, movie("item-9", runtimeTicks = runtimeTicks), quality, version)

    private val DownloadPlan.parsed: HttpUrl get() = url.toHttpUrl()
    private fun DownloadPlan.param(name: String) = parsed.queryParameter(name)

    private val directMp4 = """[{"Id":"source-1","Container":"mp4","Size":734003200,"SupportsDirectPlay":true,
        "MediaStreams":[{"Type":"Video","Codec":"h264","Index":0},{"Type":"Audio","Codec":"aac","Index":1}]}]"""

    @Test fun directPlayMp4IsDownloadedAsItIs() = runTest {
        sources(directMp4)
        val plan = plan(DownloadQuality.STANDARD)
        assertEquals("/jellyfin/Items/item-9/Download", plan.parsed.encodedPath)
        assertEquals("mp4", plan.fileExtension)
        assertEquals(734_003_200L, plan.expectedBytes)
        assertTrue(plan.isStatic)
    }

    @Test fun noUrlEverHoldsTheToken() = runTest {
        for (quality in DownloadQuality.entries) {
            sources(directMp4)
            val plan = plan(quality, runtimeTicks = 600L * 10_000_000)
            assertFalse(plan.url, "tok123" in plan.url)
            assertTrue(plan.headers.getValue("Authorization").contains("Token=\"tok123\""))
        }
    }

    @Test fun theProbeListContainerCountsAsMp4() = runTest {
        sources("""[{"Id":"s","Container":"mov,mp4,m4a,3gp,3g2,mj2","Size":5,"SupportsDirectPlay":true}]""")
        val plan = plan(DownloadQuality.HIGH)
        assertTrue(plan.isStatic)
        assertEquals("mp4", plan.fileExtension)
    }

    @Test fun lowTranscodesADirectPlayMp4ThatIsAboveItsCeiling() = runTest {
        sources("""[{"Id":"source-1","Container":"mp4","Size":1620000000,"SupportsDirectPlay":true,
            "MediaStreams":[{"Type":"Video","Codec":"h264"},{"Type":"Audio","Codec":"aac","Index":1}]}]""")
        val plan = plan(DownloadQuality.LOW, runtimeTicks = 7200L * 10_000_000)
        assertEquals("/jellyfin/Videos/item-9/stream.mp4", plan.parsed.encodedPath)
        assertEquals("1000000", plan.param("VideoBitRate"))
        assertEquals("1000000", plan.param("MaxVideoBitRate"))
        assertEquals("854", plan.param("MaxWidth"))
        assertEquals("480", plan.param("MaxHeight"))
        assertFalse(plan.isStatic)
        assertNull(plan.expectedBytes)
        assertEquals(1_130_400_000L, plan.estimatedBytes)
    }

    @Test fun lowKeepsTheOriginalWhenTheFileIsAlreadyUnderTheCeiling() = runTest {
        sources("""[{"Id":"source-1","Container":"mp4","Size":450000000,"SupportsDirectPlay":true,
            "MediaStreams":[{"Type":"Video","Codec":"h264"}]}]""")
        val plan = plan(DownloadQuality.LOW, runtimeTicks = 7200L * 10_000_000)
        assertEquals("/jellyfin/Items/item-9/Download", plan.parsed.encodedPath)
    }

    @Test fun anIncompatibleSourceIsTranscoded() = runTest {
        sources("""[{"Id":"source-1","Container":"mkv","Size":2147483648,"SupportsDirectPlay":false}]""")
        val plan = plan(DownloadQuality.HIGH)
        assertEquals("/jellyfin/Videos/item-9/stream.mp4", plan.parsed.encodedPath)
        assertEquals("mp4", plan.fileExtension)
        assertNull(plan.expectedBytes)
        assertEquals("h264", plan.param("VideoCodec"))
        assertEquals("aac", plan.param("AudioCodec"))
        assertEquals(DownloadQuality.HIGH.maxBitrate.toString(), plan.param("VideoBitRate"))
        assertEquals("false", plan.param("static"))
    }

    /** iOS transcodes this; ExoPlayer plays MKV, and the server has just said so. */
    @Test fun anMkvThisTvDirectPlaysIsDownloadedAsItIs() = runTest {
        sources("""[{"Id":"source-1","Container":"mkv","Size":9,"SupportsDirectPlay":true}]""")
        val plan = plan(DownloadQuality.STANDARD)
        assertTrue(plan.isStatic)
        assertEquals("mkv", plan.fileExtension)
    }

    @Test fun aCopyableVideoIsRemuxedWithoutABitrateCap() = runTest {
        sources("""[{"Id":"source-1","Container":"avi","Size":77,"SupportsDirectPlay":false,
            "MediaStreams":[{"Type":"Video","Codec":"hevc","Index":0},{"Type":"Audio","Codec":"dts","Index":1}]}]""")
        val plan = plan(DownloadQuality.STANDARD)
        assertEquals("/jellyfin/Videos/item-9/stream.mp4", plan.parsed.encodedPath)
        assertEquals("h264,hevc", plan.param("VideoCodec"))
        assertEquals("aac,ac3,eac3", plan.param("AudioCodec"))
        assertEquals("true", plan.param("AllowVideoStreamCopy"))
        assertEquals("true", plan.param("AllowAudioStreamCopy"))
        assertEquals("source-1", plan.param("mediaSourceId"))
        assertEquals("false", plan.param("static"))
        assertNull(plan.param("MaxVideoBitRate"))
        assertEquals("about the source: the video is copied", 77L, plan.estimatedBytes)
    }

    @Test fun aTranscodeIsThisTvsOwn() = runTest {
        sources("""[{"Id":"source-1","Container":"avi"}]""")
        val plan = plan(DownloadQuality.LOW)
        assertEquals("device-1", plan.param("DeviceId"))
        assertEquals("session-1", plan.param("PlaySessionId"))
    }

    @Test fun originalNeverTranscodesWhateverTheContainer() = runTest {
        sources("""[{"Id":"source-1","Container":"wmv","Size":5,"SupportsDirectPlay":false}]""")
        val plan = plan(DownloadQuality.ORIGINAL)
        assertTrue(plan.isStatic)
        assertEquals("bin", plan.fileExtension)
        assertEquals(5L, plan.expectedBytes)
    }

    // Versions

    @Test fun anAlternateVersionDownloadsThatVersionsFile() = runTest {
        sources("""[{"Id":"src-3d","Name":"3D","Container":"mp4","Size":780172500,"SupportsDirectPlay":true}]""")
        val plan = plan(DownloadQuality.ORIGINAL, "src-3d")
        assertEquals("/jellyfin/Items/src-3d/Download", plan.parsed.encodedPath)
        assertEquals(780_172_500L, plan.expectedBytes)
        assertEquals("src-3d", plan.mediaSourceId)
        assertEquals("src-3d", engine.requests.first().url.toHttpUrl().queryParameter("MediaSourceId"))
    }

    @Test fun aVersionTheServerNoLongerHasFallsBackToTheItem() = runTest {
        engine.sources = { if (it == null) """[{"Id":"item-9","Container":"mp4","SupportsDirectPlay":true}]""" else "[]" }
        val plan = plan(DownloadQuality.STANDARD, "old-3d-id")
        assertEquals("/jellyfin/Items/item-9/Download", plan.parsed.encodedPath)
        assertNull(plan.mediaSourceId)
    }

    @Test fun thePrimaryVersionUsesTheItemId() = runTest {
        sources("""[{"Id":"other-source","Container":"mp4","SupportsDirectPlay":true}]""")
        assertEquals("/jellyfin/Items/item-9/Download", plan(DownloadQuality.STANDARD).parsed.encodedPath)
        assertNull(engine.requests.first().url.toHttpUrl().queryParameter("MediaSourceId"))
    }

    // Tracks

    private val tracked = """[{"Id":"source-1","Container":"mkv","Size":9,"SupportsDirectPlay":true,"MediaStreams":[
        {"Type":"Video","Codec":"h264","Index":0},
        {"Type":"Audio","Codec":"aac","Index":1,"Language":"jpn"},
        {"Type":"Audio","Codec":"aac","Index":2,"Language":"eng","IsDefault":true},
        {"Type":"Subtitle","Codec":"pgssub","Index":3,"Language":"eng"},
        {"Type":"Subtitle","Codec":"ass","Index":4,"Language":"eng"},
        {"Type":"Subtitle","Codec":"subrip","Index":5,"Language":"ger","IsExternal":true},
        {"Type":"Subtitle","Codec":"dvdsub","Index":6,"IsExternal":true}]}]"""

    @Test fun theSourceFileKeepsItsTracksAndGainsItsSidecars() = runTest {
        sources(tracked)
        val plan = plan(DownloadQuality.ORIGINAL)
        assertEquals(listOf(1 to 0, 2 to 1), plan.audio.map { it.index to it.ordinal })
        assertEquals(listOf(3 to 0, 4 to 1, 5 to null), plan.subtitles.map { it.index to it.ordinal })
        assertEquals("sub-5.srt", plan.subtitles.last().fileName)
        assertEquals(
            mapOf(5 to "http://example.com:8096/jellyfin/Videos/item-9/source-1/Subtitles/5/0/Stream.srt"),
            plan.subtitleUrls,
        )
    }

    @Test fun aTranscodeKeepsOneAudioTrackAndSavesTheTextSubtitles() = runTest {
        sources(tracked.replace("\"SupportsDirectPlay\":true", "\"SupportsDirectPlay\":false"))
        val plan = plan(DownloadQuality.STANDARD)
        assertEquals(listOf(2 to 0), plan.audio.map { it.index to it.ordinal })
        assertEquals(listOf("sub-4.ass", "sub-5.srt"), plan.subtitles.map { it.fileName })
        assertTrue(plan.subtitles.all { it.ordinal == null })
    }

    @Test fun anIdThatIsNotAnIdIsNeverPutInAUrl() = runTest {
        sources(directMp4)
        for (id in listOf("..", "../Users", "a/b", "")) {
            try {
                DownloadPlanner.plan(client, movie(id), DownloadQuality.ORIGINAL)
                fail("$id was used")
            } catch (_: JellyfinException.InvalidUrl) {
            }
        }
        assertTrue(engine.requests.isEmpty())
    }
}
