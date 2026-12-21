package app.finlet.core.download

import app.finlet.core.download.FakeTransfer.Companion.staticPlan
import app.finlet.core.download.FakeTransfer.Companion.write
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.MediaItem
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Review R: each test states what should hold; the ones that fail are findings. */
class ReviewRDownloadEngineTest {
    @get:Rule val temp = TemporaryFolder()
    private val transfer = FakeTransfer()
    private val store by lazy { DownloadManifestStore(temp.root) }
    private var free: Long? = null

    private fun TestScope.launchManager(): Pair<DownloadManager, CoroutineScope> {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
        return DownloadManager(store, temp.root, transfer, scope, { free }, { testScheduler.currentTime }).also { it.start() } to scope
    }

    private fun seedFile(record: DownloadRecord) =
        File(temp.root, record.folder).apply { mkdirs() }.resolve("video.mp4").apply { writeText("film") }

    @Test fun aCorruptManifestDoesNotDeleteTheFilms() = runTest {
        val film = seedFile(record(movie("m1"), fileName = "video.mp4"))
        store.manifestFile.writeText("""{"version":1,"records":[{"serverId":"srv","item""")
        val (_, scope) = launchManager()
        scope.cancel()
        assertTrue("the film is still there", film.isFile)
    }

    @Test fun aMissingManifestDoesNotDeleteTheFilms() = runTest {
        val film = seedFile(record(movie("m1"), fileName = "video.mp4"))
        val (_, scope) = launchManager()
        scope.cancel()
        assertTrue("the film is still there", film.isFile)
    }

    @Test fun oneUnreadableEntryKeepsItsFile() = runTest {
        val record = record(movie("m1"), fileName = "video.mp4")
        val film = seedFile(record)
        store.save(listOf(record), emptyList())
        // A phase written by a newer build.
        store.manifestFile.writeText(store.manifestFile.readText().replace("\"phase\":\"done\"", "\"phase\":\"verifying\""))
        val (_, scope) = launchManager()
        scope.cancel()
        assertTrue("the film is still there", film.isFile)
    }

    /** An I/O error reading the manifest is "untrusted", but the empty list is then written over it. */
    @Test fun aManifestThatCouldNotBeReadOnceIsNotOverwritten() = runTest {
        val record = record(movie("m1"), fileName = "video.mp4")
        val film = seedFile(record)
        store.save(listOf(record), emptyList())
        val good = store.manifestFile.readText()
        val real = store
        var fail = true
        val flaky = object : DownloadStore {
            override fun load() = if (fail) DownloadManifest(trusted = false) else real.load()
            override fun save(records: Collection<DownloadRecord>, groups: Collection<SavedGroup>) = real.save(records, groups)
        }
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
        DownloadManager(flaky, temp.root, transfer, scope, { free }, { testScheduler.currentTime }).start()
        scope.cancel()
        assertTrue(film.isFile)
        assertEquals("the manifest is as it was", good, store.manifestFile.readText())
        fail = false
        val next = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
        DownloadManager(flaky, temp.root, transfer, next, { free }, { testScheduler.currentTime }).start()
        next.cancel()
        assertTrue("and the next launch has not deleted the film", film.isFile)
    }

    @Test fun aTranscodeThatStopsTwelveMinutesEarlyIsNotComplete() {
        val file = File(temp.root, "v.mp4").apply { writeBytes(Mp4Fixture.fragmented(6490)) }
        assertFalse(Mp4Completeness.isComplete(file, 7200.0))
    }

    /** [DownloadFailureReason.SERVER] says "5xx that stayed". */
    @Test fun aServerErrorThatStaysIsAFailureNotAnEndlessWait() = runTest {
        val (manager, scope) = launchManager()
        transfer.fetch = { throw RefusedException(500) }
        manager.enqueue(DownloadRequest(SERVER, movie("m1"), DownloadQuality.STANDARD))
        advanceUntilIdle()
        assertFalse(manager.isTransferring.value)
        assertEquals(DownloadPhase.FAILED, manager.records.value[key("m1")]?.phase)
        scope.cancel()
    }

    /** A grown-up's sign-in was dropped and the kid's is refused: 401/403/404 for now, not for ever. */
    @Test fun aRefusedSignInDoesNotFailTheWholeQueue() = runTest {
        val (manager, scope) = launchManager()
        transfer.plan = { throw app.finlet.core.jellyfin.JellyfinException.Http(401) }
        (1..3).forEach { manager.enqueue(DownloadRequest(SERVER, movie("m$it"), DownloadQuality.STANDARD)) }
        advanceUntilIdle()
        assertTrue(
            "still waiting: ${manager.records.value.values.map { it.phase }}",
            manager.records.value.values.all { it.phase == DownloadPhase.QUEUED },
        )
        scope.cancel()
    }

    /** The version asked for is gone, so the plan is for another file: its bytes must not follow the old ones. */
    @Test fun aPartialOfAnotherVersionIsNotCarriedOnWith() = runTest {
        val old = record(movie("m1"), phase = DownloadPhase.QUEUED, mediaSourceId = "v3d").copy(validator = "then")
        store.save(listOf(old), emptyList())
        File(temp.root, old.folder).apply { mkdirs() }.resolve(DownloadNames.PARTIAL).writeText("half of 3D")
        transfer.plan = { staticPlan(100).copy(mediaSourceId = null) }
        val (_, scope) = launchManager()
        advanceUntilIdle()
        scope.cancel()
        assertNull("starts over", transfer.fetches.first().validator)
    }

    /** A home video whose rating was taken away on the server is unrated, so a kid must not see it. */
    @Test fun aHomeVideoThatLostItsRatingLosesItHereToo() = runTest {
        val video = MediaItem(id = "v1", name = "Beach", type = JellyfinItemType.VIDEO, officialRating = "G")
        val saved = record(video, fileName = "video.mp4")
        seedFile(saved)
        store.save(listOf(saved), emptyList())
        val (manager, scope) = launchManager()
        manager.applyRatings(SERVER, listOf(video.copy(officialRating = null)), emptyMap())
        scope.cancel()
        assertNull(manager.records.value[key("v1")]?.item?.officialRating)
    }

    /** A full disk answers 0; that is "no room", not "unknown". */
    @Test fun aDiskWithNothingLeftIsNotUnlimited() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
        val full = object : File(temp.root.path) { override fun getUsableSpace() = 0L }
        val manager = DownloadManager(store, full, transfer, scope)
        assertFalse(manager.hasCapacity(5_000_000_000))
        scope.cancel()
    }
}
