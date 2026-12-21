package app.finlet.android.download

import app.finlet.android.AppViewModel
import app.finlet.android.FakeJellyfinApi
import app.finlet.android.TestHarness
import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.data.JellyfinApi
import app.finlet.android.seedAnswers
import app.finlet.core.download.DownloadExtras
import app.finlet.core.download.DownloadManager
import app.finlet.core.download.DownloadManifestStore
import app.finlet.core.download.DownloadPhase
import app.finlet.core.download.DownloadPlan
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.DownloadTransfer
import app.finlet.core.download.FetchRequest
import app.finlet.core.download.FetchResult
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.parental.KidRating
import app.finlet.core.persistence.PersistenceStore
import app.finlet.core.playback.ResumeState
import java.io.File
import java.io.IOException
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Review R, second look: each test states what should hold; the ones that fail are findings. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewR2DownloadsTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private object NoTransfer : DownloadTransfer {
        override fun canRun(record: DownloadRecord) = false
        override suspend fun plan(record: DownloadRecord) = DownloadPlan(url = "http://x", fileExtension = "mp4", isStatic = true)
        override suspend fun extras(
            record: DownloadRecord, plan: DownloadPlan, folder: File, groupFolder: File?, wantsGroup: Boolean,
        ) = DownloadExtras()
        override suspend fun fetch(request: FetchRequest) = FetchResult(4, 4)
    }

    private val api = FakeJellyfinApi()

    private class World(val h: TestHarness, val model: AppViewModel) {
        fun goOffline() { h.session.effectiveAddress.value = null; h.api.baseUrl = null }
        suspend fun visible() = model.downloads.visibleRecords.first().map { it.itemId }.toSet()
    }

    /** [wrap] changes what the server does under the model in test. */
    private fun world(
        vararg records: DownloadRecord,
        profile: JellyfinUser = kid,
        wrap: (JellyfinApi) -> JellyfinApi = { it },
        block: suspend TestScope.(World) -> Unit,
    ) = runTest {
        val root = temp.newFolder()
        val store = DownloadManifestStore(root)
        store.save(records.toList(), emptyList())
        records.forEach { File(root, it.folder).apply { mkdirs() }.resolve("video.mp4").writeText("film") }
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
        val manager = DownloadManager(store, root, NoTransfer, scope, { null }, { testScheduler.currentTime })
        manager.start()
        val state = temp.newFolder().also { seedAnswers(it, kid, records.toList()) }
        val h = TestHarness(api, testScheduler, state, downloads = manager)
        val model = AppViewModel(
            session = h.session, client = wrap(api), persistence = h.persistence,
            ioDispatcher = StandardTestDispatcher(testScheduler), downloadManager = manager,
        )
        model.deviceProfileFactory = h.model.deviceProfileFactory
        model.localTimeNow = { LocalTime.NOON }
        model.elapsedNowMs = { 0 }
        h.enter(profile)
        testScheduler.runCurrent()
        block(World(h, model))
        scope.cancel()
    }

    private fun done(item: MediaItem) = DownloadRecord(
        serverId = "server", itemId = item.id, phase = DownloadPhase.DONE, item = item, groupId = item.seriesId,
        folder = "vserver${item.id}-1", fileName = "video.mp4", totalBytes = 4,
    )

    /**
     * Jellyfin 12.4: `Items?Ids=` filters by rating and tags but NOT by library
     * (LibraryManager.AddUserToQuery leaves TopParentIds out when there are ItemIds,
     * and ItemsController skips the visibility check); `Users/x/Items/id` does check.
     */
    @Test fun aTitleInALibraryTheKidMayNotOpenStaysHidden() = world(
        done(movie("m1", "G")),
        wrap = { inner ->
            object : JellyfinApi by inner {
                override suspend fun item(id: String): MediaItem = throw JellyfinException.Http(404)
            }
        },
    ) { w ->
        api.itemsHandler = { query -> if ("m1" in query.ids) listOf(movie("m1", "G")) else emptyList() }
        w.model.play(movie("m1", "G"))
        w.h.settle()
        assertNull("the server said no", w.model.playing.value)
        w.goOffline()
        assertTrue("and that is kept", w.visible().isEmpty())
        w.h.goOnline()
        w.model.downloads.refreshFromServer()
        w.goOffline()
        assertEquals("the next refresh must not turn the no into a yes", emptySet<String>(), w.visible())
        w.model.play(movie("m1", "G"))
        w.h.settle()
        assertNull("nor does it play offline", w.model.playing.value)
    }

    /** "A request that fails changes nothing." */
    @Test fun aSavedExtraIsNotRefusedBecauseTheConnectionBroke() = world(
        done(MediaItem("v1", "Beach", JellyfinItemType.VIDEO, officialRating = "G")),
        wrap = { inner ->
            object : JellyfinApi by inner {
                override suspend fun item(id: String): MediaItem = throw IOException("reset")
            }
        },
    ) { w ->
        api.itemsHandler = { emptyList() }
        assertEquals(setOf("v1"), w.visible())
        w.model.downloads.refreshFromServer()
        assertEquals(setOf("v1"), w.visible())
    }

    /** A home video over the cap is never asked for, yet filed as refused: raising the cap doesn't bring it back. */
    @Test fun aVideoOverTheCapIsNotFiledAsRefusedByTheServer() {
        val video = MediaItem("v1", "Beach", JellyfinItemType.VIDEO, officialRating = "PG")
        world(done(video)) { w ->
            api.itemsHandler = { emptyList() }
            api.fullItems["v1"] = video
            w.model.kidRatings.value = mapOf(kid.id to KidRating.TV_Y)
            w.model.downloads.refreshFromServer()
            w.goOffline()
            w.model.kidRatings.value = mapOf(kid.id to KidRating.PG)
            assertEquals(setOf("v1"), w.visible())
        }
    }

    /** Stay Signed In off (the default): opening the picker drops the stored token; Back carries on as the same grown-up. */
    @Test fun aGrownUpWhoLookedAtThePickerCanStillSave() = world(profile = grownUp) { w ->
        val vault = w.h.vault
        vault.setToken("dads", "server", "dad")
        api.accessToken = "dads"
        api.userId = "dad"
        val credentials = DownloadCredentials(w.h.session, vault, PersistenceStore(temp.newFolder()))
        val record = done(movie("m1")).copy(phase = DownloadPhase.QUEUED, requestedBy = "dad")
        assertNotNull(credentials.of(record))
        w.h.session.switchProfile()
        w.h.session.dismissProfilePicker()
        assertEquals("still in, still signed in", "dad" to "dads", w.h.session.profile.value?.id to api.accessToken)
        assertNotNull("so their saves go on", credentials.of(record))
    }

    private val film = movie("m1", "G").copy(runTimeTicks = JellyfinTicks.ticks(1000.0))

    /** Finished offline; started again on the iPad before this TV was back. */
    @Test fun aFinishIsNotLostBecauseItWasStartedAgainElsewhere() = world(done(film)) { w ->
        w.goOffline()
        w.model.pendingProgressSync = mapOf(
            "m1" to ResumeState(990.0, 1000.0, java.time.Instant.parse("2026-11-01T00:00:00Z").toEpochMilli()),
        )
        api.fullItems["m1"] = film.copy(
            userData = UserItemData(
                played = false, playbackPositionTicks = JellyfinTicks.ticks(60.0), lastPlayedDate = "2026-11-02T00:00:00Z",
            ),
        )
        w.h.goOnline()
        w.model.refreshHomeNow()
        assertEquals(listOf("m1" to true), api.markPlayedCalls)
    }

    /** The whole queue is asked about, one title after another, before Home asks for its rows. */
    @Test fun aSlowServerDoesNotKeepHomeWaitingForTheOfflineQueue() = world(profile = grownUp) { w ->
        w.goOffline()
        w.model.pendingProgressSync = (1..20).associate { "q$it" to ResumeState(100.0, 1000.0) }
        (1..20).forEach { api.itemDelayMillis["q$it"] = 60_000 }
        w.h.goOnline()
        val before = testScheduler.currentTime
        w.model.refreshHomeNow()
        assertTrue("Home waited ${testScheduler.currentTime - before} ms", testScheduler.currentTime - before < 10_000)
    }
}
