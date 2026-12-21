package app.finlet.android.download

import app.finlet.core.download.DownloadPhase
import app.finlet.core.download.DownloadPlan
import app.finlet.core.download.DownloadQuality
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.FetchRequest
import app.finlet.core.download.FetchResult
import app.finlet.core.download.NoSpaceException
import app.finlet.core.download.DownloadExtras
import app.finlet.core.download.NotReadyException
import app.finlet.core.download.RefusedException
import app.finlet.core.download.SavedTrack
import app.finlet.core.jellyfin.HttpEngine
import app.finlet.core.jellyfin.HttpRequestSpec
import app.finlet.core.jellyfin.HttpResponseData
import app.finlet.core.jellyfin.JellyfinClient
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The OkHttp half of saving, against a server in an interceptor. */
class OkHttpDownloadTransferTest {
    @get:Rule val temp = TemporaryFolder()

    private val film = ByteArray(300_000) { (it % 251).toByte() }
    private val requests = mutableListOf<Request>()
    private var call: Call? = null
    private var answer: (Request) -> Response = { file(it) }

    private val http = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            requests += chain.request()
            call = chain.call()
            answer(chain.request())
        }
    ).build()

    private fun respond(
        request: Request, code: Int, body: ResponseBody = ByteArray(0).toResponseBody(), vararg headers: Pair<String, String>,
    ): Response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("")
        .apply { headers.forEach { (name, value) -> header(name, value) } }.body(body).build()

    /** Jellyfin's `/Download`: ranges, If-Range against Last-Modified, 416 past the end. */
    private fun file(request: Request, bytes: ByteArray = film, modified: String = "Wed, 27 May 2026"): Response {
        val video = "video/mp4".toMediaType()
        val from = request.header("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
        if (from == null || request.header("If-Range") != modified) {
            return respond(request, 200, bytes.toResponseBody(video), "Last-Modified" to modified)
        }
        if (from >= bytes.size) return respond(request, 416, headers = arrayOf("Content-Range" to "bytes */${bytes.size}"))
        return respond(
            request, 206, bytes.copyOfRange(from, bytes.size).toResponseBody(video),
            "Content-Range" to "bytes $from-${bytes.size - 1}/${bytes.size}", "Last-Modified" to modified,
        )
    }

    private fun transfer(access: (DownloadRecord) -> DownloadAccess? = { DownloadAccess("http://server.test".toHttpUrl(), "u", "tok") }) =
        OkHttpDownloadTransfer(
            access = access,
            newClient = { JellyfinClient(engine, deviceId = "d") },
            http = http,
            io = Dispatchers.IO,
        )

    private var whoAnswers = "srv"
    private val identified = mutableListOf<String>()
    private val asked = mutableListOf<String>()

    private val engine = object : HttpEngine {
        override suspend fun execute(request: HttpRequestSpec): HttpResponseData = when {
            "/MediaSegments/" in request.url ->
                json("""{"Items":[{"Id":"g","Type":"Intro","StartTicks":0,"EndTicks":9}]}""")
            request.url.endsWith("/Items/s1") ->
                json("""{"Id":"s1","Name":"Bluey","Type":"Series","ImageTags":{"Logo":"t","Primary":"t"},"BackdropImageTags":["b"]}""")
            "/Items/" in request.url ->
                json("""{"Id":"e1","Name":"Keepy","Type":"Episode","SeriesId":"s1","Overview":"Full","ImageTags":{"Primary":"t"}}""")
                    .also { asked += request.url }
            request.url.endsWith("/System/Info/Public") -> {
                identified += request.headers.toString()
                json("""{"Id":"$whoAnswers","ServerName":"x"}""")
            }
            else -> HttpResponseData(404, ByteArray(0)).also { asked += request.url }
        }

        private fun json(text: String) = HttpResponseData(200, text.encodeToByteArray())
    }

    private val partial by lazy { File(temp.root, "v1/video.part") }

    private fun plan(static: Boolean = true) = DownloadPlan(
        url = "http://server.test/Items/m/Download", headers = mapOf("Authorization" to "MediaBrowser Token=\"tok\""),
        fileExtension = "mp4", expectedBytes = film.size.toLong(), isStatic = static,
    )

    private var started: Triple<String?, Long, Long?>? = null
    private val progress = mutableListOf<Long>()

    private fun request(validator: String? = null, static: Boolean = true, mayWrite: () -> Boolean = { true }) = FetchRequest(
        plan = plan(static), partial = partial, validator = validator,
        onStart = { v, from, total -> started = Triple(v, from, total) },
        onProgress = { written, _ -> progress += written },
        mayWrite = mayWrite,
    )

    private fun fetch(request: FetchRequest): FetchResult = runBlocking { transfer().fetch(request) }

    private fun have(bytes: ByteArray) {
        partial.parentFile!!.mkdirs()
        partial.writeBytes(bytes)
    }

    private inline fun <reified E : Throwable> fails(block: () -> Unit): E {
        try {
            block()
        } catch (e: Throwable) {
            if (e is E) return e
            throw e
        }
        fail("expected ${E::class.simpleName}")
        error("unreachable")
    }

    @Test fun aFreshDownloadIsWholeSignedByHeaderAndUncompressed() {
        assertEquals(FetchResult(film.size.toLong(), film.size.toLong()), fetch(request()))
        assertTrue(partial.readBytes().contentEquals(film))
        assertEquals(Triple("Wed, 27 May 2026", 0L, film.size.toLong()), started)
        assertEquals(film.size.toLong(), progress.last())
        val sent = requests.single()
        assertEquals("MediaBrowser Token=\"tok\"", sent.header("Authorization"))
        assertEquals("identity", sent.header("Accept-Encoding"))
        assertNull(sent.header("Range"))
        assertNull(sent.url.query)
    }

    @Test fun anInterruptedFileIsCarriedOnFromItsLastByte() {
        have(film.copyOf(100_000))
        assertEquals(FetchResult(film.size.toLong(), film.size.toLong()), fetch(request(validator = "Wed, 27 May 2026")))
        assertEquals("bytes=100000-", requests.single().header("Range"))
        assertEquals("Wed, 27 May 2026", requests.single().header("If-Range"))
        assertEquals(100_000L, started?.second)
        assertTrue(partial.readBytes().contentEquals(film))
    }

    @Test fun aFileThatChangedOnTheServerStartsOver() {
        have(ByteArray(100_000) { 9 })
        assertEquals(film.size.toLong(), fetch(request(validator = "before that")).bytes)
        assertEquals(0L, started?.second)
        assertTrue(partial.readBytes().contentEquals(film))
    }

    @Test fun withNothingToProveItBytesOnDiskAreNotTrusted() {
        have(ByteArray(100_000) { 9 })
        fetch(request(validator = null))
        assertNull(requests.single().header("Range"))
        assertTrue(partial.readBytes().contentEquals(film))
    }

    @Test fun aTranscodeIsNeverResumed() {
        have(ByteArray(10) { 9 })
        answer = { respond(it, 200, object : ResponseBody() {
            override fun contentType() = "video/mp4".toMediaType()
            override fun contentLength() = -1L
            override fun source() = Buffer().write(film)
        }) }
        assertEquals(FetchResult(film.size.toLong(), null), fetch(request(validator = "Wed, 27 May 2026", static = false)))
        assertNull(requests.single().header("Range"))
        assertTrue(partial.readBytes().contentEquals(film))
    }

    @Test fun everythingAlreadyHereIsCompleteNotAnError() {
        have(film)
        assertEquals(FetchResult(film.size.toLong(), film.size.toLong()), fetch(request(validator = "Wed, 27 May 2026")))
        assertTrue(partial.readBytes().contentEquals(film))
    }

    @Test fun moreThanTheServerHasIsThrownAway() {
        have(ByteArray(film.size + 5))
        fails<IOException> { fetch(request(validator = "Wed, 27 May 2026")) }
        assertFalse(partial.exists())
    }

    @Test fun aRangeThatIsNotTheOneAskedForIsThrownAway() {
        have(film.copyOf(1000))
        answer = { respond(it, 206, film.toResponseBody(), "Content-Range" to "bytes 5-9/${film.size}") }
        fails<IOException> { fetch(request(validator = "v")) }
        assertFalse(partial.exists())
    }

    @Test fun anErrorIsNotSavedAsAVideo() {
        for (code in listOf(401, 403, 404, 503)) {
            answer = { respond(it, code) }
            assertEquals(code, fails<RefusedException> { fetch(request()) }.status)
        }
        answer = { respond(it, 200, "<html>login</html>".toResponseBody("text/html".toMediaType())) }
        fails<RefusedException> { fetch(request()) }
        answer = { respond(it, 200, "{}".toResponseBody("application/json".toMediaType())) }
        fails<RefusedException> { fetch(request()) }
        assertFalse(partial.exists())
    }

    @Test fun aFullTvStopsTheWriting() {
        fails<NoSpaceException> { fetch(request(mayWrite = { false })) }
        assertEquals(0L, partial.length())
    }

    @Test fun cancellingEndsABlockedReadAndKeepsTheBytes() = runBlocking {
        val blocked = CompletableDeferred<Unit>()
        answer = { request ->
            respond(request, 200, object : Source {
                var sent = false
                override fun close() = Unit
                override fun timeout() = Timeout.NONE
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (!sent) {
                        sent = true
                        sink.write(film, 0, 1000)
                        return 1000
                    }
                    blocked.complete(Unit)
                    while (call?.isCanceled() != true) Thread.sleep(5)
                    throw IOException("Canceled")
                }
            }.buffer().asResponseBody("video/mp4".toMediaType()))
        }
        val job = launch(Dispatchers.IO) { transfer().fetch(request()) }
        blocked.await()
        job.cancelAndJoin()
        assertEquals(1000L, partial.length())
    }

    // Around the video

    private val episode = MediaItem("e1", "Keepy", JellyfinItemType.EPISODE, seriesId = "s1")
    private val record = DownloadRecord(
        serverId = "srv", itemId = "e1", phase = DownloadPhase.DOWNLOADING, item = episode, groupId = "s1",
        quality = DownloadQuality.LOW, folder = "v1",
    )

    @Test fun picturesSubtitlesSegmentsAndTheSeriesComeAlong() = runBlocking {
        answer = { request ->
            val path = request.url.encodedPath
            when {
                "Subtitles" in path -> respond(request, 200, "1".toResponseBody())
                path.endsWith("/Images/Backdrop") -> respond(request, 404)
                else -> respond(request, 200, "picture".toResponseBody("image/jpeg".toMediaType()))
            }
        }
        val track = SavedTrack(2, "English", fileName = "sub-2.srt", format = "srt")
        val missing = SavedTrack(3, "Gone", fileName = "sub-3.srt", format = "srt")
        val inside = SavedTrack(4, "Inside", ordinal = 0)
        val plan = plan().copy(
            subtitles = listOf(track, missing, inside),
            subtitleUrls = mapOf(2 to "http://server.test/Videos/e1/e1/Subtitles/2/0/Stream.srt"),
        )
        val folder = temp.newFolder("v1")
        val extras = transfer().extras(record, plan, folder, File(temp.root, "g1"), wantsGroup = true)
        assertEquals(setOf("Primary"), extras.artwork)
        assertEquals("picture", File(folder, "art-primary").readText())
        assertEquals(listOf(2, 4), extras.subtitles.map { it.index })
        assertEquals("1", File(folder, "sub-2.srt").readText())
        assertEquals(1, extras.segments.size)
        assertEquals("Full", extras.item?.overview)
        assertEquals("Bluey", extras.group?.item?.name)
        assertEquals("what could not be had is left out", setOf("Logo", "Primary"), extras.group?.artwork)
        assertTrue(requests.none { "tok" in it.url.toString() })
        assertTrue(folder.walk().none { it.name.endsWith(".tmp") })
    }

    @Test fun anErrorPageIsNotSavedAsAPicture() = runBlocking {
        answer = { respond(it, 200, "<html>".toResponseBody()) }
        val extras = transfer().extras(record, plan(), temp.newFolder("v1"), null, wantsGroup = false)
        assertTrue(extras.artwork.isEmpty())
        assertNull(extras.group)
    }

    @Test fun withNoSignInItWaits() {
        val waiting = transfer(access = { null })
        assertFalse(waiting.canRun(record))
        fails<NotReadyException> { runBlocking { waiting.plan(record) } }
        assertTrue(transfer().canRun(record))
    }

    /** The router may have given yesterday's address to another box. */
    @Test fun aTokenGoesToARememberedAddressOnlyOnceItHasSaidWhoItIs() = runBlocking<Unit> {
        val record = DownloadRecord(
            "srv", "m1", DownloadPhase.QUEUED, item = MediaItem("m1", "M", JellyfinItemType.MOVIE), requestedBy = "u",
        )
        val remembered = transfer { DownloadAccess("http://server.test".toHttpUrl(), "u", "tok", remembered = true) }
        whoAnswers = "someone-else"
        try {
            remembered.plan(record)
            fail()
        } catch (_: NotReadyException) {
        }
        assertEquals(DownloadExtras(), remembered.extras(record, plan(), temp.newFolder("x"), null, wantsGroup = false))
        assertTrue("nothing but the question: $asked", asked.isEmpty() && requests.isEmpty())
        assertEquals(2, identified.size)
        assertTrue("asked without the token", identified.none { "tok" in it })

        whoAnswers = "srv"
        runCatching { remembered.plan(record) }
        assertTrue(asked.isNotEmpty())
        val known = identified.size
        runCatching { transfer().plan(record) }
        assertEquals("the server in use was asked when it was connected to", known, identified.size)
    }
}
