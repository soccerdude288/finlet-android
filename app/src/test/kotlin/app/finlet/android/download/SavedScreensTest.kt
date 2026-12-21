package app.finlet.android.download

import app.finlet.android.AppViewModel
import app.finlet.android.DiscoveryTarget
import app.finlet.android.FakeJellyfinApi
import app.finlet.android.GridKind
import app.finlet.android.GridSpec
import app.finlet.android.HomeRow
import app.finlet.android.HomeRowKind
import app.finlet.android.TestHarness
import app.finlet.android.TestHarness.Companion.boxSet
import app.finlet.android.TestHarness.Companion.episode
import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.TestHarness.Companion.series
import app.finlet.android.seedAnswers
import app.finlet.android.openTab
import app.finlet.android.ui.ShellTab
import app.finlet.core.download.DownloadExtras
import app.finlet.core.download.DownloadKey
import app.finlet.core.download.DownloadManager
import app.finlet.core.download.DownloadManifestStore
import app.finlet.core.download.DownloadPhase
import app.finlet.core.download.DownloadPlan
import app.finlet.core.download.DownloadQuality
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.DownloadTransfer
import app.finlet.core.download.FetchRequest
import app.finlet.core.download.NotReadyException
import app.finlet.core.download.SavedGroup
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.PersonInfo
import app.finlet.core.parental.KidRating
import java.io.File
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the screens ask for while the server is away, through the gate. */
@OptIn(ExperimentalCoroutinesApi::class)
class SavedScreensTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private object NoTransfer : DownloadTransfer {
        override fun canRun(record: DownloadRecord) = false
        override suspend fun plan(record: DownloadRecord): DownloadPlan = throw NotReadyException()
        override suspend fun extras(
            record: DownloadRecord, plan: DownloadPlan, folder: File, groupFolder: File?, wantsGroup: Boolean,
        ) = DownloadExtras()
        override suspend fun fetch(request: FetchRequest) = throw NotReadyException()
    }

    private val api = FakeJellyfinApi()
    private val root by lazy { temp.newFolder("downloads") }
    private var reachable = true

    private class World(val h: TestHarness, val manager: DownloadManager) {
        val model: AppViewModel get() = h.model

        fun goOffline() {
            h.session.effectiveAddress.value = null
            h.api.baseUrl = null
        }

        /** The first look for the server has ended. */
        fun settled(answered: Boolean = false) {
            h.model.homeStatus.answered.value = answered
        }
    }

    private fun world(
        vararg records: DownloadRecord,
        groups: List<MediaItem> = emptyList(),
        profile: JellyfinUser = kid,
        block: suspend TestScope.(World) -> Unit,
    ) = runTest {
        val store = DownloadManifestStore(root)
        store.save(records.toList(), groups.map { SavedGroup("server", it, "g${it.id}-1") })
        records.filter { it.phase == DownloadPhase.DONE }.forEach {
            File(root, it.folder).apply { mkdirs() }.resolve("video.mp4").writeText("film")
        }
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
        val manager = DownloadManager(store, root, NoTransfer, scope, { null }, { testScheduler.currentTime })
        manager.start()
        // A kid sees only what the server has shown them.
        val state = temp.newFolder().also { seedAnswers(it, kid, records.toList()) }
        val h = TestHarness(api, testScheduler, state, downloads = manager, reachable = { reachable })
        h.enter(profile)
        h.model.localTimeNow = { LocalTime.NOON }
        h.model.elapsedNowMs = { 10_000 }
        testScheduler.runCurrent()
        block(World(h, manager))
        scope.cancel()
    }

    private fun done(
        item: MediaItem,
        groupId: String? = null,
        seriesRating: String? = null,
        server: String = "server",
        phase: DownloadPhase = DownloadPhase.DONE,
    ) = DownloadRecord(
        serverId = server, itemId = item.id, phase = phase, item = item, groupId = groupId ?: item.seriesId,
        seriesRating = seriesRating, folder = "v$server${item.id}-1", fileName = "video.mp4".takeIf { phase == DownloadPhase.DONE },
        totalBytes = 4, progress = if (phase == DownloadPhase.DONE) 1.0 else 0.0,
    )

    private fun TestScope.index(w: World): SavedIndex {
        val job = backgroundScope.launch { w.model.savedShelf.index.collect {} }
        testScheduler.advanceTimeBy(100)
        return w.model.savedShelf.index.value.also { job.cancel() }
    }

    private fun TestScope.layout(w: World): SavedLayout? {
        var last: SavedLayout? = null
        val job = backgroundScope.launch { w.model.savedShelf.layout.collect { last = it } }
        testScheduler.advanceTimeBy(100)
        job.cancel()
        return last
    }

    // Badges and the Saved page

    @Test fun marksAndTilesFollowTheProfileTheServerAndTheCap() = world(
        done(movie("g", "G")), done(movie("r", "R")), done(movie("unrated", null)),
        done(movie("elsewhere", "G"), server = "other"), done(movie("going", "R"), phase = DownloadPhase.PAUSED),
    ) { w ->
        assertEquals(setOf("g"), index(w).marks.keys)
        assertEquals(listOf("g"), layout(w)!!.tiles.map { it.id })
        assertTrue(layout(w)!!.saving.isEmpty())
        assertEquals("not even in the bytes", 4L, layout(w)!!.usedBytes)

        w.h.enter(grownUp)
        assertEquals(setOf("g", "r", "unrated", "going"), index(w).marks.keys)
        assertEquals(listOf("going"), layout(w)!!.saving.map { it.id })

        w.h.enter(kid)
        w.model.kidRatings.value = mapOf(kid.id to KidRating.TV_Y)
        assertTrue(index(w).marks.isEmpty())
        assertTrue(layout(w)!!.isEmpty)
    }

    @Test fun aKidSeesTheShowOfARatedEpisodeOnceItsRatingIsKnown() = world(
        done(episode("e1", "s1", 1, "TV-Y"), seriesRating = "TV-Y"),
        done(episode("e2", "s2", 1, "TV-Y"), seriesRating = "TV-MA"),
    ) { w ->
        api.fullItems["s1"] = series("s1", "TV-Y")
        api.fullItems["s2"] = series("s2", "TV-MA")
        assertEquals("a rated episode of a blocked show has no show page", listOf("s1"), layout(w)!!.tiles.map { it.id })
    }

    @Test fun theSavedTabStartsNowhereUntilTheManifestIsRead() = world { w ->
        assertNotNull("read, and empty", layout(w))
        assertTrue(layout(w)!!.isEmpty)
    }

    // Grids

    private fun TestScope.open(w: World, kind: GridKind): List<String> {
        w.model.openGrid(GridSpec("x", kind))
        testScheduler.advanceTimeBy(100)
        return w.model.grid.value!!.also { assertTrue(it.loadedOffline) }.items.map { it.id }
    }

    @Test fun offlineGridsListWhatIsSaved() = world(
        done(movie("b", "G").copy(genres = listOf("Family"), tags = listOf("space"))), done(movie("a", "PG")), done(movie("r", "R")),
        done(episode("e1", "s1", 1), seriesRating = "TV-Y"),
        groups = listOf(series("s1", "TV-Y").copy(genres = listOf("Family"))),
    ) { w ->
        w.goOffline()
        assertEquals(listOf("a", "b", "s1"), open(w, GridKind.Everything))
        assertEquals(listOf("a", "b"), open(w, GridKind.Library("v", "movies")))
        assertEquals(listOf("s1"), open(w, GridKind.Library("v", "tvshows")))
        assertEquals(listOf("b", "s1"), open(w, GridKind.Genre("Family")))
        assertEquals(listOf("b"), open(w, GridKind.Tag("space")))
        assertEquals(emptyList<String>(), open(w, GridKind.Playlist("p")))
        assertEquals(emptyList<String>(), open(w, GridKind.Favorites))
    }

    @Test fun aGridLoadedOfflineAsksTheServerWhenItIsBack() = world(done(movie("a", "G"))) { w ->
        api.itemsHandler = { listOf(movie("a", "G"), movie("z", "G")) }
        w.goOffline()
        assertEquals(listOf("a"), open(w, GridKind.Everything))
        w.h.goOnline()
        w.h.session.onBackOnline()
        testScheduler.advanceTimeBy(100)
        assertFalse(w.model.grid.value!!.loadedOffline)
        assertEquals(listOf("a", "z"), w.model.grid.value!!.items.map { it.id })
    }

    @Test fun peoplePagesListTheirSavedTitles() = world(
        done(movie("m", "G").copy(people = listOf(PersonInfo("p1", "Ada")))), done(movie("n", "G")),
        done(movie("r", "R").copy(people = listOf(PersonInfo("p1", "Ada")))),
    ) { w ->
        w.goOffline()
        w.model.discovery.open(DiscoveryTarget(DiscoveryTarget.Kind.PERSON, "p1", "Ada"))
        testScheduler.advanceTimeBy(100)
        val page = w.model.discovery.top(0)!!
        assertEquals(listOf("m"), page.items.map { it.id })
        assertTrue(page.loadedOffline)
        assertFalse(page.busy)
    }

    // Search

    @Test fun searchRunsOverWhatIsSaved() = world(
        done(movie("m1", "PG").copy(name = "Paddington")), done(movie("m2", "R").copy(name = "Paddle to Hell")),
        done(episode("e1", "s1", 1).copy(name = "Keepy Uppy"), seriesRating = "TV-Y"),
        groups = listOf(series("s1", "TV-Y").copy(name = "Bluey")),
    ) { w ->
        w.goOffline()
        w.model.searchStore.activate()
        testScheduler.advanceTimeBy(100)
        assertEquals("what a kid's suggestions are made of", setOf("Paddington", "Bluey"), w.model.searchStore.kidLibrary.value.map { it.name }.toSet())
        fun found(term: String): List<String> {
            w.model.search(term)
            testScheduler.advanceTimeBy(1_000)
            assertNull(w.model.searchError.value)
            return w.model.searchResults.value.map { it.name }
        }
        assertEquals(listOf("Paddington"), found("padd"))
        assertEquals("a show by its name", listOf("Bluey"), found("bluey"))
        assertEquals("an episode, by its show: a kid's results have no episodes", listOf("Bluey"), found("keepy"))
        assertEquals("spelt as a kid would", listOf("Paddington"), found("padington"))
        assertTrue(found("hell").isEmpty())
    }

    @Test fun aGrownUpFindsShowsAndEpisodes() = world(
        done(movie("m1", "R").copy(name = "Alien")),
        done(episode("e1", "s1", 1).copy(name = "The Alien"), seriesRating = "TV-MA"),
        groups = listOf(series("s1", "TV-MA").copy(name = "Alien Files")), profile = grownUp,
    ) { w ->
        w.goOffline()
        w.model.search("alien")
        testScheduler.advanceTimeBy(1_000)
        assertEquals(setOf("Alien", "The Alien", "Alien Files"), w.model.searchResults.value.map { it.name }.toSet())
    }

    // Playing

    @Test fun surpriseMePicksOnlyWhatIsHere() = world(done(movie("saved", "G")), done(movie("r", "R"))) { w ->
        w.model.rows.value = listOf(HomeRow("New", (1..30).map { movie("far$it", "G") }, HomeRowKind.RECENTLY_ADDED))
        w.goOffline()
        assertTrue(w.model.surpriseMe())
        testScheduler.advanceTimeBy(100)
        assertEquals("saved", w.model.playing.value?.item?.id)
    }

    @Test fun surpriseMeWithNothingSavedDoesNothing() = world { w ->
        w.model.rows.value = listOf(HomeRow("New", listOf(movie("far", "G")), HomeRowKind.RECENTLY_ADDED))
        w.goOffline()
        assertFalse(w.model.surpriseMe())
        assertNull(w.model.playing.value)
    }

    @Test fun finishingOfflineMarksTheOpenPage() = world(
        done(episode("e1", "s1", 1), seriesRating = "TV-Y"), done(episode("e2", "s1", 2), seriesRating = "TV-Y"),
        groups = listOf(series("s1", "TV-Y")),
    ) { w ->
        w.goOffline()
        w.model.openDetail(series("s1", "TV-Y"))
        testScheduler.advanceTimeBy(100)
        assertEquals(listOf("e1", "e2"), w.model.detail.value!!.episodes.map { it.id })
        assertTrue(w.model.detail.value!!.loadedOffline)
        w.model.reportPlaybackStopped(episode("e1", "s1", 1), 99.0, 100.0, null)
        assertEquals(listOf(true, null), w.model.detail.value!!.episodes.map { it.userData?.played })
    }

    @Test fun aDetailLoadedOfflineIsWholeAgainWhenTheServerIsBack() = world(
        done(episode("e1", "s1", 1, "TV-Y"), seriesRating = "TV-Y"), groups = listOf(series("s1", "TV-Y")),
    ) { w ->
        w.goOffline()
        w.model.openDetail(series("s1", "TV-Y"))
        testScheduler.advanceTimeBy(100)
        assertEquals(listOf("e1"), w.model.detail.value!!.episodes.map { it.id })
        api.fullItems["s1"] = series("s1", "TV-Y")
        api.episodesBySeries["s1"] = listOf(episode("e1", "s1", 1, "TV-Y"), episode("e2", "s1", 2, "TV-Y"))
        w.h.goOnline()
        w.h.session.onBackOnline()
        testScheduler.advanceTimeBy(100)
        assertEquals(listOf("e1", "e2"), w.model.detail.value!!.episodes.map { it.id })
        assertFalse(w.model.detail.value!!.loadedOffline)
    }

    // Deep links

    @Test fun aLinkToSomethingSavedOpensWithNoServer() = world(done(movie("m", "G")), done(movie("r", "R"))) { w ->
        w.goOffline()
        w.settled()
        w.model.openDeepLinkNow("finlet://item/m")
        assertEquals("m", w.model.detail.value?.item?.id)
        assertNull(w.model.pendingDeepLink)
        w.model.closeDetail()
        w.model.openDeepLinkNow("finlet://play/m")
        testScheduler.advanceTimeBy(100)
        assertEquals("m", w.model.playing.value?.item?.id)
    }

    @Test fun aLinkToAnythingElseWaitsForTheServer() = world(done(movie("m", "G")), done(movie("r", "R"))) { w ->
        w.goOffline()
        w.settled()
        for (id in listOf("far", "r")) {
            w.model.openDeepLinkNow("finlet://play/$id")
            assertEquals("finlet://play/$id", w.model.pendingDeepLink)
            assertNull(w.model.detail.value)
            assertNull(w.model.error.value)
        }
    }

    @Test fun beforeTheFirstLookForTheServerEndsALinkWaits() = world(done(movie("m", "G"))) { w ->
        w.goOffline()
        w.model.homeStatus.answered.value = null
        w.model.openDeepLinkNow("finlet://item/m")
        assertEquals("finlet://item/m", w.model.pendingDeepLink)
        assertNull(w.model.detail.value)
        w.settled()
        w.model.replayPendingDeepLink()
        assertNull(w.model.pendingDeepLink)
        assertEquals("m", w.model.detail.value?.item?.id)
    }

    @Test fun continueWatchingOfflineTakesTheFirstThatWillPlay() = world(done(movie("here", "G"))) { w ->
        w.model.rows.value = listOf(
            HomeRow("Keep Watching", listOf(movie("far", "G"), movie("here", "G")), HomeRowKind.KEEP_WATCHING),
        )
        w.goOffline()
        w.settled()
        w.model.openDeepLinkNow("finlet://continue")
        testScheduler.advanceTimeBy(100)
        assertEquals("here", w.model.playing.value?.item?.id)
    }

    // Detail's button

    @Test fun aBoxSetOfSavedMembersOpensOffline() = world(
        done(movie("m1", "G"), groupId = "c"), done(movie("m2", "R"), groupId = "c"),
        groups = listOf(boxSet("c")),
    ) { w ->
        w.goOffline()
        w.model.openDetailById("c")
        testScheduler.advanceTimeBy(100)
        assertEquals(listOf("m1"), w.model.detail.value?.members?.map { it.id })
        assertEquals(SaveMark.SOME_SAVED, index(w).marks["c"])
    }

    @Test fun theStateOfATitleIsOnlyForThoseWhoMaySeeIt() = world(
        done(movie("r", "R"), phase = DownloadPhase.PAUSED),
    ) { w ->
        var seen: DownloadRecord? = null
        val job = backgroundScope.launch { w.model.savedShelf.state(movie("r", "R")).collect { seen = it } }
        testScheduler.advanceTimeBy(100)
        assertNull(seen)
        w.h.enter(grownUp)
        testScheduler.advanceTimeBy(100)
        assertEquals(DownloadPhase.PAUSED, seen?.phase)
        job.cancel()
    }

    // Settings and tabs

    @Test fun theQualityIsKept() = world { w ->
        w.model.downloads.setQuality(DownloadQuality.HIGH)
        assertEquals(DownloadQuality.HIGH, w.model.downloads.quality.value)
    }

    @Test fun clearingAllGoesThroughTheParentProof() = world(done(movie("g", "G")), profile = grownUp) { w ->
        w.h.session.lockSettings()
        w.h.enter(kid)
        var raised = false
        w.h.session.requestParentProof("clear all downloads") { raised = true }
        assertFalse("not before the proof", raised)
        assertEquals("clear all downloads", w.h.session.parentProofRequest.value?.reason)
        assertFalse("and not by going round it", w.model.downloads.clearAll())
        w.h.session.completeParentProof()
        assertTrue(raised)
        assertNotNull(w.manager.records.value[DownloadKey("server", "g")])
    }

    @Test fun openingATabLocksSettingsBehindIt() = world { w ->
        w.model.shellTab.value = ShellTab.SETTINGS
        w.h.session.openSettingsGate()
        assertTrue(w.h.session.settingsUnlocked)
        w.model.openTab(ShellTab.SAVED)
        assertFalse(w.h.session.settingsUnlocked)
        assertEquals(ShellTab.SAVED, w.model.shellTab.value)
        w.model.openTab(ShellTab.LIVE_TV)
        assertEquals("a kid has no Live TV", ShellTab.HOME, w.model.shellTab.value)
    }

    @Test fun anOfflineGridUnderAnotherAsksWhenItIsBackOnTop() = world(done(movie("m1", "G"))) { w ->
        w.goOffline()
        w.model.openGrid(GridSpec("All", GridKind.Everything))
        w.h.settle()
        w.model.openGrid(GridSpec("Space", GridKind.Tag("Space")))
        w.h.settle()
        api.gridItems = listOf(movie("m1", "G"), movie("m2", "G"))
        w.h.goOnline()
        w.h.session.onBackOnline()
        w.h.settle()
        w.model.closeGrid()
        w.h.settle()
        assertEquals(listOf("m1", "m2"), w.model.grid.value?.items?.map { it.id })
        assertFalse(w.model.grid.value!!.loadedOffline)
    }
}
