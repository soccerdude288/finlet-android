package app.finlet.core.download

import app.finlet.core.download.FakeTransfer.Companion.BODY
import app.finlet.core.download.FakeTransfer.Companion.write
import app.finlet.core.jellyfin.HttpEngine
import app.finlet.core.jellyfin.HttpRequestSpec
import app.finlet.core.jellyfin.HttpResponseData
import app.finlet.core.jellyfin.JellyfinClient
import app.finlet.core.jellyfin.JellyfinException
import java.io.File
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Review R, second look: each test states what should hold; the ones that fail are findings. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewR2DownloadEngineTest {
    @get:Rule val temp = TemporaryFolder()

    private val store by lazy { DownloadManifestStore(temp.root) }
    private val transfer = FakeTransfer()

    private fun TestScope.launchManager(): Pair<DownloadManager, CoroutineScope> {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
        return DownloadManager(store, temp.root, transfer, scope, { null }, { testScheduler.currentTime }).also { it.start() } to scope
    }

    private fun request(id: String, by: String = "dad") =
        DownloadRequest(SERVER, movie(id), DownloadQuality.ORIGINAL, requestedBy = by)

    /** `Items/{id}/Download` is behind Jellyfin's Download policy: 403 for an account not allowed to, for good. */
    @Test fun aTitleThisAccountMayNotDownloadFailsAndSaysSo() = runTest {
        val (manager, scope) = launchManager()
        transfer.fetch = { throw RefusedException(403) }
        manager.enqueue(request("m1"))
        repeat(50) {
            advanceUntilIdle()
            manager.wake()
        }
        advanceUntilIdle()
        assertEquals("asked ${transfer.fetches.size} times", DownloadPhase.FAILED, manager.records.value[key("m1")]?.phase)
        scope.cancel()
    }

    /** A proxy in front of a Jellyfin that is restarting (502/503 for three minutes), overnight. */
    @Test fun aServerRestartingBehindAProxyDoesNotFailTheWholeQueue() = runTest {
        val (manager, scope) = launchManager()
        transfer.plan = { if (testScheduler.currentTime < 180_000) throw JellyfinException.Http(502) else FakeTransfer.staticPlan(BODY.size.toLong()) }
        transfer.fetch = { it.write(BODY) }
        (1..3).forEach { manager.enqueue(request("m$it")) }
        advanceUntilIdle()
        manager.wake()
        advanceUntilIdle()
        val phases = manager.records.value.values.map { it.phase }
        assertTrue("$phases", phases.all { it == DownloadPhase.DONE })
        scope.cancel()
    }

    /** Dad's queue waits for dad's sign-in; mum presses Save on the same title. */
    @Test fun aWaitingSaveIsTakenOverByWhoeverAsksForItAgain() = runTest {
        val (manager, scope) = launchManager()
        transfer.ready = { it.requestedBy == "mum" }
        manager.enqueue(request("m1", by = "dad"))
        advanceUntilIdle()
        manager.enqueue(request("m1", by = "mum"))
        advanceUntilIdle()
        assertEquals(DownloadPhase.DONE, manager.records.value[key("m1")]?.phase)
        scope.cancel()
    }

    /** Every film of a cut-off manifest was read back, so there is nothing left to be careful about. */
    @Test fun aManifestThatWasReadBackIsTrustedAgainSomeDay() = runTest {
        val record = record(movie("m1"), fileName = "video.mp4")
        File(temp.root, record.folder).apply { mkdirs() }.resolve("video.mp4").writeText("film")
        store.save(listOf(record), emptyList())
        // Only the last bracket is missing.
        store.manifestFile.writeText(store.manifestFile.readText().dropLast(1))
        val (manager, scope) = launchManager()
        assertEquals(1, manager.records.value.size)
        manager.enqueue(request("m2"))
        advanceUntilIdle()
        scope.cancel()
        // A save that died half-way, years later.
        val stray = File(temp.root, "vstray-9").apply { mkdirs() }.resolve(DownloadNames.PARTIAL).apply { writeText("gigabytes") }
        repeat(3) {
            val (_, next) = launchManager()
            advanceUntilIdle()
            next.cancel()
        }
        assertFalse("rubbish is cleared again", stray.exists())
    }

    /** Asking a stranger who they are: no sign-in goes with the question. */
    @Test fun whoAreYouIsAskedWithoutTheToken() = runTest {
        val seen = mutableListOf<String>()
        val client = JellyfinClient(
            object : HttpEngine {
                override suspend fun execute(request: HttpRequestSpec): HttpResponseData {
                    seen += request.url + " " + request.headers["Authorization"]
                    val body = if ("Users/Public" in request.url) "[]" else """{"Id":"B","ServerName":"B"}"""
                    return HttpResponseData(200, body.encodeToByteArray())
                }
            },
            deviceId = "d",
        )
        client.baseUrl = "http://a.test".toHttpUrl()
        client.accessToken = "token-of-A"
        client.publicInfo("http://b.test".toHttpUrl(), 1_000)
        // SessionStore.connect: the address is B's, the token still A's.
        client.baseUrl = "http://b.test".toHttpUrl()
        client.publicUsers()
        assertEquals(emptyList<String>(), seen.filter { "token-of-A" in it })
    }
}
