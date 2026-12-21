package app.finlet.core.download

import app.finlet.core.connection.ConnectionProber
import app.finlet.core.download.FakeTransfer.Companion.BODY
import app.finlet.core.download.FakeTransfer.Companion.write
import app.finlet.core.jellyfin.HttpEngine
import app.finlet.core.jellyfin.HttpRequestSpec
import app.finlet.core.jellyfin.HttpResponseData
import app.finlet.core.jellyfin.JellyfinClient
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.ServerClock
import app.finlet.core.playback.ProgressSync
import app.finlet.core.playback.ResumeState
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the second look at the downloads found, beyond its own tests. */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadsD4EngineTest {
    @get:Rule val temp = TemporaryFolder()

    private val store by lazy { DownloadManifestStore(temp.root) }
    private val transfer = FakeTransfer()

    private fun TestScope.launchManager(): Pair<DownloadManager, CoroutineScope> {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
        return DownloadManager(store, temp.root, transfer, scope, { null }, { testScheduler.currentTime }).also { it.start() } to scope
    }

    private fun world(block: suspend TestScope.(DownloadManager) -> Unit) = runTest {
        val (manager, scope) = launchManager()
        block(manager)
        scope.cancel()
    }

    private fun request(id: String, by: String? = "dad") =
        DownloadRequest(SERVER, movie(id), DownloadQuality.STANDARD, requestedBy = by)

    private fun DownloadManager.record(id: String) = records.value.getValue(key(id))

    private fun film(folder: String): File =
        File(temp.root, folder).apply { mkdirs() }.resolve("video.mp4").apply { writeText("film") }

    // N3, N4

    @Test fun aFileThisAccountMayNotHaveFailsAtOnceAndTheNextIsTried() = world { manager ->
        transfer.fetch = { if (transfer.fetches.size == 1) throw RefusedException(403) else it.write(BODY) }
        manager.enqueue(request("m1"))
        manager.enqueue(request("m2"))
        advanceUntilIdle()
        assertEquals(DownloadFailureReason.NOT_ALLOWED, manager.record("m1").failureReason)
        assertEquals("not retried", 2, transfer.fetches.size)
        assertEquals(DownloadPhase.DONE, manager.record("m2").phase)
        val said = DownloadCopy(kid = false).failure(manager.record("m1"))
        assertTrue(said, "doesn't let this account download" in said)
        assertTrue(DownloadCopy(kid = true).failure(manager.record("m1")).contains("grown-up"))
        // Read back by the next run.
        assertEquals(DownloadFailureReason.NOT_ALLOWED, store.load().records.first { it.itemId == "m1" }.failureReason)
        // Allowed since: the same record goes on.
        assertTrue(manager.retry(key("m1")))
        advanceUntilIdle()
        assertEquals(DownloadPhase.DONE, manager.record("m1").phase)
    }

    @Test fun aGatewayIsTheServerBeingAwayFromTheFileToo() {
        for (status in listOf(502, 503, 504)) world { manager ->
            transfer.unreachable.clear()
            transfer.fetch = { throw RefusedException(status) }
            manager.enqueue(request("m$status"))
            advanceUntilIdle()
            assertEquals(DownloadPhase.QUEUED, manager.record("m$status").phase)
            assertEquals(listOf(SERVER), transfer.unreachable.distinct())
            transfer.fetch = { it.write(BODY) }
            manager.wake()
            advanceUntilIdle()
            assertEquals(DownloadPhase.DONE, manager.record("m$status").phase)
        }
    }

    @Test fun otherServerErrorsThatStayStillFail() {
        for (status in listOf(500, 501, 507)) world { manager ->
            transfer.plan = { throw JellyfinException.Http(status) }
            manager.enqueue(request("m$status"))
            advanceUntilIdle()
            assertEquals(DownloadFailureReason.SERVER, manager.record("m$status").failureReason)
        }
    }

    // N8

    @Test fun aFolderNothingNamesKeepsTheManifestDoubted() = runTest {
        val unknown = film("vunknown-1")
        store.save(listOf(record(movie("m1"), fileName = "video.mp4")), emptyList())
        film("vm1-1")
        store.manifestFile.writeText(store.manifestFile.readText().dropLast(1))
        repeat(3) {
            val (manager, scope) = launchManager()
            manager.enqueue(request("n$it"))
            advanceUntilIdle()
            scope.cancel()
        }
        assertTrue("it may be a film only the lost part named", unknown.isFile)
        assertFalse(store.load().trusted)
        assertTrue(temp.root.listFiles()!!.any { it.name.startsWith("manifest-aside") })
        // It goes (the owner's, or a file manager's): trusted again, and what was set aside is gone.
        unknown.parentFile!!.deleteRecursively()
        val (manager, scope) = launchManager()
        manager.enqueue(request("last"))
        advanceUntilIdle()
        scope.cancel()
        assertTrue(store.load().trusted)
        assertTrue(temp.root.listFiles()!!.none { it.name.startsWith("manifest-aside") })
        assertEquals("what it held is in the manifest", listOf("last", "m1", "n0", "n1", "n2"), store.load().records.map { it.itemId }.sorted())
    }

    @Test fun whatIsLeftOfASaveWhoseFilmIsGoneDoesNotKeepTheDoubtAlive() = runTest {
        val gone = record(movie("gone"), fileName = "video.mp4")
        File(temp.root, gone.folder).apply { mkdirs() }.resolve("art-primary").writeText("p")
        store.save(listOf(record(movie("m1"), fileName = "video.mp4"), gone), emptyList())
        film("vm1-1")
        store.manifestFile.writeText(store.manifestFile.readText().dropLast(1))
        val (manager, scope) = launchManager()
        manager.enqueue(request("m2"))
        advanceUntilIdle()
        scope.cancel()
        assertFalse(File(temp.root, gone.folder).exists())
        assertTrue(store.load().trusted)
    }

    @Test fun storageUsedCountsWhatNothingNames() = runTest {
        film("vm1-1")
        store.save(listOf(record(movie("m1"), fileName = "video.mp4", totalBytes = 4)), emptyList())
        film("vunknown-1").writeText("twelve bytes")
        File(temp.root, "vm1-1/art-primary").writeText("art")
        store.manifestFile.writeText(store.manifestFile.readText().dropLast(1))
        val (manager, scope) = launchManager()
        assertEquals(4L + 12 + 3, manager.storageUsed)
        scope.cancel()
    }

    // N11

    @Test fun onlyASaveThatCannotGoOnIsTakenOver() = world { manager ->
        transfer.ready = { it.requestedBy == "mum" || it.requestedBy == "dad" && it.itemId == "running" }
        transfer.fetch = { FakeTransfer.hang() }
        manager.enqueue(request("running"))
        manager.enqueue(request("running", by = "mum"))
        assertEquals("dad", manager.record("running").requestedBy)
        manager.enqueue(request("m1"))
        manager.enqueue(request("m1", by = "kid"))
        assertEquals("the kid couldn't either", "dad", manager.record("m1").requestedBy)
        assertFalse(manager.takeOver(key("m1"), "kid"))
        assertTrue(manager.takeOver(key("m1"), "mum"))
        assertEquals("mum", manager.record("m1").requestedBy)
        assertEquals("kept as it was asked for", DownloadQuality.STANDARD, manager.record("m1").quality)
    }

    @Test fun aDeletedProfilesQueueIsNobodysUntilSomeoneAdoptsIt() = world { manager ->
        transfer.ready = { it.requestedBy == "mum" }
        manager.enqueue(request("m1"))
        manager.enqueue(request("m2", by = "gran"))
        manager.enqueue(request("m3").copy(serverId = "other"))
        manager.disown(SERVER) { it == "dad" }
        assertNull(manager.record("m1").requestedBy)
        assertEquals("gran", manager.record("m2").requestedBy)
        assertEquals("dad", manager.records.value[key("m3", "other")]?.requestedBy)
        manager.adopt(SERVER, "mum")
        advanceUntilIdle()
        assertEquals(DownloadPhase.DONE, manager.record("m1").phase)
        assertEquals("still hers", "gran", manager.record("m2").requestedBy)
    }

    // N6

    private class Requests(val body: String = "{}", val date: Long? = null) : HttpEngine {
        val seen = mutableListOf<HttpRequestSpec>()
        override suspend fun execute(request: HttpRequestSpec): HttpResponseData {
            seen += request
            return HttpResponseData(200, body.encodeToByteArray(), date)
        }
    }

    private fun client(engine: HttpEngine, clock: ServerClock = ServerClock()) =
        JellyfinClient(engine, deviceId = "d", serverClock = clock).apply {
            baseUrl = "http://a.test".toHttpUrl()
            accessToken = "token-of-A"
            userId = "dad"
        }

    @Test fun signingInCarriesNoOneElsesToken() = runTest {
        val engine = Requests()
        val client = client(engine)
        runCatching { client.authenticate("nina", "") }
        runCatching { client.quickConnectEnabled() }
        runCatching { client.quickConnectInitiate() }
        runCatching { client.quickConnectState("s") }
        runCatching { client.authenticateWithQuickConnect("s") }
        assertEquals(5, engine.seen.size)
        assertTrue(engine.seen.none { "token-of-A" in it.headers.getValue("Authorization") })
    }

    @Test fun askingAsAnotherProfileUsesTheirsAlone() = runTest {
        val engine = Requests("""{"Id":"m1","Name":"M","Type":"Movie"}""")
        client(engine).itemAs("m1", "kid", "token-of-kid", "http://b.test".toHttpUrl())
        val request = engine.seen.single()
        assertEquals("http://b.test/Users/kid/Items/m1", request.url)
        assertTrue("token-of-kid" in request.headers.getValue("Authorization"))
        assertFalse("token-of-A" in request.headers.getValue("Authorization"))
    }

    @Test fun anAddressThatAnswersAsAnotherServerIsNotThisOne() = runTest {
        val url = "http://h.test".toHttpUrl()
        val other = ConnectionProber(Requests("""{"Id":"B"}"""))
        assertTrue(other.isReachable(url, 100))
        assertFalse(other.answersAs("A", url, 100))
        assertTrue(other.answersAs("B", url, 100))
        assertTrue("one that doesn't say", ConnectionProber(Requests("{}")).answersAs("A", url, 100))
    }

    // N5: the clocks

    private class Times {
        var wall = 0L
        var elapsed = 0L
        val clock = ServerClock({ wall }, { elapsed })
    }

    @Test fun theServersTimeIsCarriedForwardWhateverTheTvsClockDoes() {
        val t = Times().apply { wall = 1_000; elapsed = 50_000 }
        assertEquals("nothing heard yet", 1_000, t.clock.now())
        var told: Long? = null
        t.clock.onOffsetChanged = { told = it }
        // A year ahead of this TV; the answer took a second.
        t.elapsed = 51_000
        t.wall = 2_000
        t.clock.note(serverMillis = 31_536_000_000, sentAt = 50_000)
        assertEquals(31_536_000_000.0, t.clock.now().toDouble(), 1_500.0)
        // Its clock is set right, an hour passes.
        t.wall = 5_000_000_000
        t.elapsed += 3_600_000
        assertEquals(31_536_000_000.0 + 3_600_000, t.clock.now().toDouble(), 1_500.0)
        // The next run, without the server: this TV's clock and how far that was off.
        val next = Times().apply { wall = 10_000; clock.reset(told!!) }
        assertEquals(31_536_000_000.0 + 8_000, next.clock.now().toDouble(), 2_500.0)
    }

    @Test fun anAnswerThatTookTooLongSetsNoClock() {
        val t = Times().apply { elapsed = 60_000 }
        t.clock.note(serverMillis = 9_000_000_000, sentAt = 50_000)
        assertEquals(0, t.clock.now())
    }

    @Test fun onlyTheServerItTalksToSetsTheClientsClock() = runTest {
        val t = Times()
        val client = client(Requests("""{"Id":"B","Name":"M","Type":"Movie"}""", date = 9_000_000_000), t.clock)
        client.publicInfo("http://b.test".toHttpUrl(), 100)
        assertEquals("a stranger's answer", 0, t.clock.now())
        client.item("m1")
        assertEquals(9_000_000_000.0, t.clock.now().toDouble(), 1_500.0)
    }

    @Test fun nothingNewOnTheServerMeansThePositionHereIsNewerWithoutAskingAnyClock() {
        val known = Instant.parse("2026-11-02T00:00:00.1234567Z")
        // Made while this TV thought it was 1970.
        val local = ResumeState.of(500.0, 1_000.0, updatedAt = Instant.EPOCH, basedOn = known)
        fun merged(last: Instant) = ProgressSync.mergedResume(local, 100.0, 1_000.0, last)?.positionSeconds
        assertEquals(500.0, merged(known)!!, 0.0)
        assertEquals("it went on elsewhere", 100.0, merged(known.plusSeconds(60))!!, 0.0)
        assertEquals(
            ProgressSync.Flush.SEND, ProgressSync.flush(local, 100.0, 1_000.0, known, serverPlayed = false),
        )
    }

    @Test fun aFinishIsToldUnlessTheServerShowsIt() {
        val old = Instant.parse("2026-11-01T00:00:00Z")
        val newer = Instant.parse("2026-11-02T00:00:00Z")
        val finish = ResumeState.of(990.0, 1_000.0, old)
        fun flush(state: ResumeState, last: Instant?, played: Boolean) = ProgressSync.flush(state, 60.0, 1_000.0, last, played)
        assertEquals(ProgressSync.Flush.MARK_WATCHED, flush(finish, newer, played = false))
        assertEquals(ProgressSync.Flush.DROP, flush(finish, newer, played = true))
        assertEquals(ProgressSync.Flush.SEND, flush(finish, null, played = false))
        assertEquals(ProgressSync.Flush.DROP, flush(ResumeState.of(100.0, 1_000.0, old), newer, played = false))
        assertEquals(
            "and again since", ProgressSync.Flush.MARK_WATCHED,
            flush(ResumeState.of(12.0, 1_000.0, old).copy(finished = true), newer, played = false),
        )
    }
}
