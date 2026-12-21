package app.finlet.android.download

import app.finlet.android.Announcer
import app.finlet.android.AppViewModel
import app.finlet.android.FakeJellyfinApi
import app.finlet.android.FakeSecureStore
import app.finlet.android.TestHarness
import app.finlet.android.TestHarness.Companion.boxSet
import app.finlet.android.TestHarness.Companion.episode
import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.TestHarness.Companion.series
import app.finlet.android.seedAnswers
import app.finlet.android.data.JellyfinApi
import app.finlet.android.setVersion
import app.finlet.android.ui.ShellTab
import app.finlet.core.download.DownloadCopy
import app.finlet.core.download.DownloadExtras
import app.finlet.core.download.DownloadFailureReason
import app.finlet.core.download.DownloadKey
import app.finlet.core.download.DownloadManager
import app.finlet.core.download.DownloadManifestStore
import app.finlet.core.download.DownloadPhase
import app.finlet.core.download.DownloadPlan
import app.finlet.core.download.DownloadQuality
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.DownloadTransfer
import app.finlet.core.download.FetchRequest
import app.finlet.core.download.FetchResult
import app.finlet.core.download.NoSpaceException
import app.finlet.core.download.NotReadyException
import app.finlet.core.download.SavedTrack
import app.finlet.core.download.StorageBudget
import app.finlet.core.jellyfin.ChapterInfo
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSegment
import app.finlet.core.jellyfin.MediaSourceInfo
import app.finlet.core.jellyfin.PlaybackInfoResponse
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.parental.CurfewWindow
import app.finlet.core.parental.KidRating
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import app.finlet.core.playback.ResumeState
import app.finlet.core.prefs.TrackPreferences
import java.io.File
import java.time.LocalTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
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

/** Saving through the app: the gate, the requests, and playing with no server. */
@OptIn(ExperimentalCoroutinesApi::class)
class SavedTitlesTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private class FakeTransfer : DownloadTransfer {
        var ready = false
        var fetch: suspend (FetchRequest) -> FetchResult = { throw NotReadyException() }
        override fun canRun(record: DownloadRecord) = ready
        override suspend fun plan(record: DownloadRecord) =
            DownloadPlan(url = "http://x", fileExtension = "mp4", expectedBytes = null, isStatic = true)
        override suspend fun extras(
            record: DownloadRecord, plan: DownloadPlan, folder: File, groupFolder: File?, wantsGroup: Boolean,
        ) = DownloadExtras()
        override suspend fun fetch(request: FetchRequest) = fetch.invoke(request)
    }

    private class World(
        val h: TestHarness, val manager: DownloadManager, val transfer: FakeTransfer, val scope: CoroutineScope,
    ) {
        val model: AppViewModel get() = h.model
        val saved: SavedTitles get() = h.model.downloads

        fun goOffline() {
            h.session.effectiveAddress.value = null
            h.api.baseUrl = null
        }

        fun record(id: String) = manager.records.value[DownloadKey("server", id)]
    }

    private val api = FakeJellyfinApi()
    private val root by lazy { temp.newFolder("downloads") }
    private var free: Long? = null

    /** [records] are on disk from an earlier run, each finished one with its file. */
    private fun world(
        vararg records: DownloadRecord,
        profile: JellyfinUser = kid,
        block: suspend TestScope.(World) -> Unit,
    ) = runTest {
        val store = DownloadManifestStore(root)
        store.save(records.toList(), emptyList())
        records.filter { it.phase == DownloadPhase.DONE }.forEach {
            File(root, it.folder).apply { mkdirs() }.resolve("video.mp4").writeText("film")
        }
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
        val transfer = FakeTransfer()
        val manager = DownloadManager(store, root, transfer, scope, { free }, { testScheduler.currentTime })
        manager.start()
        // A kid sees only what the server has shown them.
        val state = temp.newFolder().also { seedAnswers(it, kid, records.toList()) }
        val h = TestHarness(api, testScheduler, state, downloads = manager)
        h.enter(profile)
        // Playing a title or not must not depend on what hour the test runs.
        h.model.localTimeNow = { LocalTime.NOON }
        h.model.elapsedNowMs = { 0 }
        testScheduler.runCurrent()
        block(World(h, manager, transfer, scope))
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

    private suspend fun World.visible() = saved.visibleRecords.first().map { it.itemId }.toSet()

    // The gate: listing

    @Test fun profilesShareFilesAndNeverVisibility() = world(done(movie("g", "G")), done(movie("r", "R"))) { w ->
        assertEquals(setOf("g"), w.visible())
        w.h.enter(grownUp)
        assertEquals(setOf("g", "r"), w.visible())
        w.h.session.profile.value = null
        assertTrue("nobody in", w.visible().isEmpty())
    }

    @Test fun nothingUnratedOrUnknownBecomesVisibleOffline() = world(
        done(movie("unrated", null)), done(movie("odd", "NR")), done(movie("g", "G")),
        done(episode("known", "s1", 1), seriesRating = "TV-Y"),
        done(episode("unknown", "s2", 1)),
        done(episode("seriesUnrated", "s3", 1), seriesRating = ""),
        done(episode("seriesAbove", "s4", 1), seriesRating = "TV-14"),
        done(episode("ownAbove", "s1", 2, "PG-13"), seriesRating = "TV-Y"),
    ) { w ->
        w.goOffline()
        assertEquals(setOf("g", "known"), w.visible())
        assertEquals(listOf("known"), w.saved.episodes("s1").map { it.id })
        assertEquals(setOf("g", "s1"), w.saved.everything().map { it.id }.toSet())
        assertEquals(listOf("s1"), w.saved.library("tvshows").map { it.id })
        assertTrue(w.saved.search("unrated").isEmpty())
        assertFalse(w.saved.hasOfflineContent(series("s4", null)))
        assertTrue(w.saved.hasOfflineContent(series("s1", null)))
        assertNull(w.saved.savedItem("unrated"))
        assertNull(w.saved.savedItem("s4"))
        assertEquals("TV-Y", w.saved.savedItem("s1")?.officialRating)
    }

    @Test fun theRatingLearnedOnlineBeatsTheOneSaved() = world(done(episode("e1", "s1", 1), seriesRating = "TV-Y")) { w ->
        w.model.prepareForGate(listOf(series("s1", "TV-14")))
        w.goOffline()
        assertTrue(w.visible().isEmpty())
    }

    @Test fun onlineASavedRatingIsNotTakenOnTrust() = world(done(episode("e1", "s1", 1), seriesRating = "TV-Y")) { w ->
        api.fullItems["s1"] = series("s1", "TV-14")
        val seen = mutableListOf<Set<String>>()
        val job = launch { w.saved.visibleRecords.collect { list -> seen += list.map { it.itemId }.toSet() } }
        w.h.settle()
        job.cancel()
        assertTrue("never shown, not even at first", seen.all { it.isEmpty() })
    }

    @Test fun loweringTheCapHidesAtOnce() = world(done(movie("pg", "PG"))) { w ->
        assertEquals(setOf("pg"), w.visible())
        w.model.kidRatings.value = mapOf(kid.id to KidRating.TV_Y)
        assertTrue(w.visible().isEmpty())
    }

    @Test fun anotherServersRecordsAreNotThisOnes() = world(done(movie("g", "G"), server = "other")) { w ->
        assertTrue(w.visible().isEmpty())
        assertFalse(w.saved.hasOfflineContent(movie("g", "G")))
        assertFalse(w.saved.isPlayableHere(movie("g", "G")))
    }

    @Test fun anUnratedBoxSetShowsOfflineOnlyThroughASavedMemberAKidMaySee() = world(
        done(movie("m1", "R"), groupId = "c1"), done(movie("m2", "G"), groupId = "c2"), done(movie("m3", "R"), groupId = "c2"),
    ) { w ->
        assertTrue("online it is judged by the server's members", w.model.isBlocked(boxSet("c2")))
        w.goOffline()
        assertTrue(w.model.isBlocked(boxSet("c1")))
        assertFalse(w.model.isBlocked(boxSet("c2")))
        assertEquals(listOf("m2"), w.saved.members("c2").map { it.id })
        assertTrue(w.model.isBlocked(boxSet("c2", "R")))
    }

    @Test fun ratingsAreRefreshedSoAReRatedTitleIsGoneOfflineToo() = world(
        done(movie("m1", "G")), done(episode("e1", "s1", 1), seriesRating = "TV-Y"),
    ) { w ->
        api.fullItems["m1"] = movie("m1", "R")
        api.fullItems["e1"] = episode("e1", "s1", 1)
        api.fullItems["s1"] = series("s1", "TV-MA")
        w.saved.refreshFromServer()
        w.goOffline()
        assertTrue(w.visible().isEmpty())
        assertEquals("TV-MA", w.record("e1")?.seriesRating)
    }

    @Test fun aTitleTheServerDoesNotShowThisProfileIsHiddenFromThemAndKeepsItsRatingForOthers() = world(
        done(movie("m1", "PG")),
    ) { w ->
        w.saved.refreshFromServer()
        assertEquals("PG", w.record("m1")?.item?.officialRating)
        assertTrue(w.visible().isEmpty())
        w.h.enter(kid.copy(id = "k2"))
        api.fullItems["m1"] = movie("m1", "PG")
        w.saved.refreshFromServer()
        assertEquals(setOf("m1"), w.visible())
    }

    // The gate: acting

    @Test fun aKidCannotTouchWhatTheyCannotSee() = world(
        done(movie("r", "R")), done(movie("busy", "R"), phase = DownloadPhase.PAUSED),
        done(episode("ok", "s1", 1, "TV-Y")), done(episode("above", "s1", 2, "TV-MA")),
    ) { w ->
        w.saved.cancelOrDelete(movie("r", "R"))
        w.saved.resume(movie("busy", "R"))
        w.saved.stopAll()
        w.saved.cancelOrDelete(series("s1", "TV-Y"))
        assertNotNull(w.record("r"))
        assertEquals(DownloadPhase.PAUSED, w.record("busy")?.phase)
        assertNull(w.record("ok"))
        assertNotNull("a hidden episode survives a kid's remove", w.record("above"))
        assertNull(w.saved.state(movie("r", "R")))
    }

    @Test fun clearingEverythingTakesAGrownUpOrTheOpenWindow() = world(done(movie("g", "G"))) { w ->
        assertFalse(w.saved.clearAll())
        assertNotNull(w.record("g"))
        w.h.enter(grownUp)
        assertTrue(w.saved.clearAll())
        assertNull(w.record("g"))
        assertEquals(0L, w.saved.storageUsed)
    }

    @Test fun signingOutKeepsTheFilesAndHidesThem() = world(done(movie("g", "G")), profile = grownUp) { w ->
        w.h.session.signOut()
        w.h.settle()
        assertTrue(w.visible().isEmpty())
        assertNotNull(w.record("g"))
        assertTrue(File(root, w.record("g")!!.folder).resolve("video.mp4").isFile)
    }

    @Test fun whatAnotherProfileSavedIsNotAnnounced() = world { w ->
        val heard = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { Announcer.events.collect { heard += it } }
        w.h.enter(grownUp)
        w.saved.requestNow(movie("r", "R"))
        w.saved.requestNow(movie("g", "G"))
        w.h.enter(kid)
        api.fullItems["g"] = movie("g", "G")
        api.fullItems["r"] = movie("r", "R")
        w.saved.refreshFromServer()
        w.transfer.ready = true
        w.transfer.fetch = { request ->
            request.partial.writeText("film")
            FetchResult(4, 4)
        }
        w.manager.wake()
        w.h.settle()
        assertEquals(DownloadPhase.DONE, w.record("r")?.phase)
        assertEquals(listOf("g is saved"), heard)
    }

    // Requests

    private fun source(size: Long) = PlaybackInfoResponse(
        listOf(MediaSourceInfo(id = "src", container = "mp4", size = size, supportsDirectPlay = true)),
    )

    @Test fun savingATitleKeepsTheFullItemAndNoOnesWatchState() = world(profile = grownUp) { w ->
        api.fullItems["m1"] = movie("m1", "PG").copy(
            overview = "Full", chapters = listOf(ChapterInfo("One")), userData = UserItemData(played = true),
        )
        w.saved.requestNow(movie("m1", "PG"), DownloadQuality.LOW)
        val record = w.record("m1")!!
        assertEquals(DownloadPhase.QUEUED, record.phase)
        assertEquals("Full", record.item.overview)
        assertEquals(1, record.item.chapters?.size)
        assertNull(record.item.userData)
        assertEquals(DownloadQuality.LOW, record.quality)
        assertEquals("dad", record.requestedBy)
        assertNull(record.groupId)
    }

    @Test fun savingEpisodesStoresTheirSeriesRating() = world { w ->
        api.episodesBySeries["s1"] = listOf(episode("e1", "s1", 1), episode("e2", "s1", 2, "TV-MA"), episode("e3", "s1", 3))
        api.fullItems["s1"] = series("s1", "TV-Y")
        w.saved.requestNow(series("s1", "TV-Y"))
        assertEquals(setOf("e1", "e3"), w.manager.records.value.keys.map { it.itemId }.toSet())
        assertEquals("TV-Y", w.record("e1")?.seriesRating)
        assertEquals("s1", w.record("e1")?.groupId)

        // A single one: the series' rating is looked up when unknown.
        api.fullItems["e9"] = episode("e9", "s2", 1, "TV-Y")
        api.fullItems["s2"] = series("s2", "TV-Y7")
        w.saved.requestNow(episode("e9", "s2", 1, "TV-Y"))
        assertEquals("TV-Y7", w.record("e9")?.seriesRating)
    }

    @Test fun savingOneEpisodeQueuesOnlyThatEpisode() = world { w ->
        api.episodesBySeries["s1"] = listOf(episode("e1", "s1", 1, "TV-Y"), episode("e2", "s1", 2, "TV-Y"))
        api.fullItems["s1"] = series("s1", "TV-Y")
        w.saved.requestNow(episode("e1", "s1", 1, "TV-Y"))
        assertEquals(setOf("e1"), w.manager.records.value.keys.map { it.itemId }.toSet())
    }

    @Test fun savingABoxSetQueuesItsMembersAndNotItself() = world(profile = grownUp) { w ->
        api.itemsByParent["c1"] = listOf(movie("m1"), movie("m2"), series("s1", "G"))
        w.saved.requestNow(boxSet("c1"))
        assertEquals(setOf("m1", "m2"), w.manager.records.value.keys.map { it.itemId }.toSet())
        assertTrue(w.manager.records.value.values.all { it.groupId == "c1" })
        assertEquals(DownloadPhase.DOWNLOADING, w.saved.state(boxSet("c1"))?.phase)
    }

    @Test fun aBlockedTitleIsNotSaved() = world { w ->
        w.saved.requestNow(movie("r", "R"))
        w.saved.requestNow(movie("unrated", null))
        api.fullItems["m1"] = movie("m1", "R")
        w.saved.requestNow(movie("m1", "G"))
        assertTrue("re-rated since the card was drawn", w.manager.records.value.isEmpty())
    }

    @Test fun anExtraIsSavedWithTheRatingItsTitleLentIt() = world { w ->
        val extra = MediaItem("x1", "Extra", JellyfinItemType.VIDEO)
        api.fullItems["x1"] = extra
        api.fullItems["m1"] = movie("m1", "G")
        w.saved.requestNow(w.model.gate.playableExtra(extra, parent = movie("m1", "G")))
        assertEquals("G", w.record("x1")?.item?.officialRating)
        assertEquals("m1", w.record("x1")?.item?.ratingLentBy)
        // A home video's own rating is no loan: gone from the server, gone here.
        api.fullItems["v1"] = extra.copy(id = "v1")
        w.saved.requestNow(extra.copy(id = "v1", officialRating = "G"))
        assertNull(w.record("v1"))
    }

    @Test fun saveAllRefusesWhenTheSizesDoNotFit() = world(profile = grownUp) { w ->
        api.episodesBySeries["s1"] = listOf(episode("e1", "s1", 1, "TV-Y"), episode("e2", "s1", 2, "TV-Y"))
        api.playbackInfoById["e1"] = source(100)
        api.playbackInfoById["e2"] = source(100)
        free = StorageBudget.RESERVE_BYTES + 150
        w.saved.requestNow(series("s1", "TV-Y"), DownloadQuality.ORIGINAL)
        assertTrue(w.manager.records.value.isEmpty())
        assertEquals("Not enough storage to download s1. Free up space and try again.", w.model.error.value)
    }

    @Test fun oneTitleThatDoesNotFitIsRefusedBeforeItIsQueued() = world { w ->
        api.fullItems["m1"] = movie("m1", "G")
        api.playbackInfoById["m1"] = source(200)
        free = StorageBudget.RESERVE_BYTES + 150
        w.saved.requestNow(movie("m1", "G"), DownloadQuality.ORIGINAL)
        assertNull(w.record("m1"))
        assertEquals("This TV is full — ask a grown-up to make room", w.model.error.value)
    }

    @Test fun aFailedEpisodeListSaysSo() = world(profile = grownUp) { w ->
        api.episodesFailure = IllegalStateException("down")
        w.saved.requestNow(series("s1", "TV-Y"))
        assertEquals("Couldn't fetch the episode list. Check the connection and try again.", w.model.error.value)
        w.model.error.value = null
        w.saved.requestNow(boxSet("empty"))
        assertNotNull(w.model.error.value)
    }

    @Test fun savingNeedsTheServer() = world { w ->
        w.goOffline()
        w.saved.requestNow(movie("m1", "G"))
        assertTrue(w.manager.records.value.isEmpty())
        assertEquals("Ask a grown-up for wifi to save shows", w.model.error.value)
    }

    @Test fun aFullTvIsSaidOnceForAWholeSaveAll() = world(profile = grownUp) { w ->
        api.episodesBySeries["s1"] = (1..3).map { episode("e$it", "s1", it, "TV-Y") }
        w.saved.requestNow(series("s1", "TV-Y"))
        var messages = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            w.model.error.collect { if (it != null) { messages++; w.model.error.value = null } }
        }
        w.transfer.ready = true
        w.transfer.fetch = { throw NoSpaceException() }
        w.manager.wake()
        w.h.settle()
        assertTrue(w.manager.records.value.values.all { it.failureReason == DownloadFailureReason.INSUFFICIENT_STORAGE })
        assertEquals(1, messages)
    }

    @Test fun savingASeriesAgainTriesItsFailedEpisodesAndLeavesTheRest() = world(
        done(episode("e1", "s1", 1, "TV-Y")), done(episode("e2", "s1", 2, "TV-Y"), phase = DownloadPhase.FAILED),
        done(episode("e3", "s1", 3, "TV-Y"), phase = DownloadPhase.PAUSED),
    ) { w ->
        api.episodesBySeries["s1"] = (1..3).map { episode("e$it", "s1", it, "TV-Y") }
        api.fullItems["s1"] = series("s1", "TV-Y")
        w.saved.requestNow(series("s1", "TV-Y"))
        assertEquals(
            listOf(DownloadPhase.DONE, DownloadPhase.QUEUED, DownloadPhase.PAUSED),
            listOf("e1", "e2", "e3").map { w.record(it)?.phase },
        )
    }

    @Test fun groupActionsTouchOnlyTheChildrenTheyAreFor() = world(
        done(episode("e1", "s1", 1, "TV-Y")), done(episode("e2", "s1", 2, "TV-Y"), phase = DownloadPhase.QUEUED),
        done(episode("e3", "s1", 3, "TV-Y"), phase = DownloadPhase.FAILED),
        done(movie("m1", "G"), phase = DownloadPhase.QUEUED),
    ) { w ->
        val show = series("s1", "TV-Y")
        w.saved.pause(show)
        assertEquals(DownloadPhase.PAUSED, w.record("e2")?.phase)
        assertEquals(DownloadPhase.QUEUED, w.record("m1")?.phase)
        w.saved.resume(show)
        assertEquals(DownloadPhase.QUEUED, w.record("e2")?.phase)
        assertEquals(DownloadPhase.QUEUED, w.record("e3")?.phase)
        assertEquals(1, w.saved.summary(show).saved)
        w.saved.stopUnfinished(show)
        assertEquals(setOf("e1", "m1"), w.manager.records.value.keys.map { it.itemId }.toSet())
    }

    @Test fun theSaveMenuIsSizedFromTheChosenVersionAndChecked() = world(profile = grownUp) { w ->
        val film = movie("m1").copy(runTimeTicks = 7200L * 10_000_000)
        api.playbackInfoById["m1"] = source(1_620_000_000)
        free = StorageBudget.RESERVE_BYTES + 1_200_000_000
        val menu = w.saved.saveOptions(film)
        assertEquals(listOf(DownloadQuality.ORIGINAL, DownloadQuality.LOW), menu.options.map { it.quality })
        assertEquals(listOf(1_620_000_000L, 1_130_400_000L), menu.options.map { it.bytes })
        assertEquals(listOf(false, true), menu.options.map { it.fits })
        assertNull(menu.note)
    }

    @Test fun theQualitySettingIsKept() = world(profile = grownUp) { w ->
        assertEquals(DownloadQuality.STANDARD, w.saved.quality.value)
        w.saved.setQuality(DownloadQuality.HIGH)
        w.saved.requestNow(movie("m1"))
        assertEquals(DownloadQuality.HIGH, w.record("m1")?.quality)
        val again = AppViewModel(session = w.h.session, client = api, persistence = w.h.persistence,
            ioDispatcher = StandardTestDispatcher(testScheduler))
        assertEquals(DownloadQuality.HIGH, again.downloads.quality.value)
    }

    // Playing

    @Test fun aSavedTitlePlaysWithNoServer() = world(done(movie("m1", "G"))) { w ->
        w.goOffline()
        w.model.play(movie("m1", "G"))
        w.h.settle()
        val spec = w.model.playing.value!!
        assertTrue(spec.url, spec.url.startsWith("file:") && spec.url.endsWith("/video.mp4"))
        assertEquals("DirectPlay", spec.reportContext.playMethod)
        assertNotNull(spec.local)
        assertTrue("no server was asked", api.playbackInfoSourceIds.isEmpty())
    }

    @Test fun aSavedTitlePlaysFromTheFileOnlineToo() = world(done(movie("m1", "G"))) { w ->
        api.fullItems["m1"] = movie("m1", "G")
        w.model.play(movie("m1", "G"))
        w.h.settle()
        assertNotNull(w.model.playing.value?.local)
        assertTrue(api.playbackInfoSourceIds.isEmpty())
    }

    @Test fun aTitleThatIsNotSavedStillNeedsTheServer() = world(done(movie("busy", "G"), phase = DownloadPhase.PAUSED)) { w ->
        w.goOffline()
        for (item in listOf(movie("absent", "G"), movie("busy", "G"))) {
            w.model.play(item)
            w.h.settle()
            assertNull(w.model.playing.value)
            assertEquals("Connect to the internet to play.", w.model.error.value)
        }
    }

    @Test fun theGateIsAskedAgainAtPlayOffline() = world(
        done(movie("r", "R")), done(movie("unrated", null)), done(episode("e1", "s1", 1)),
        done(episode("e2", "s2", 1), seriesRating = "TV-14"),
    ) { w ->
        w.goOffline()
        for (item in listOf(movie("r", "R"), movie("unrated", null), episode("e1", "s1", 1), episode("e2", "s2", 1))) {
            w.model.play(item)
            w.h.settle()
            assertNull(item.id, w.model.playing.value)
        }
        // A card that says G over a record that says R.
        w.model.play(movie("r", "G"))
        w.h.settle()
        assertNull(w.model.playing.value)
        w.h.enter(grownUp)
        w.goOffline()
        w.model.play(movie("r", "R"))
        w.h.settle()
        assertNotNull(w.model.playing.value)
    }

    @Test fun onlineTheServersRatingDecidesNotTheSavedOne() = world(done(movie("m1", "G"))) { w ->
        api.fullItems["m1"] = movie("m1", "R")
        w.model.play(movie("m1", "G"))
        w.h.settle()
        assertNull(w.model.playing.value)
        assertEquals("That one isn't available on this profile.", w.model.error.value)
    }

    @Test fun curfewStillAppliesOffline() = world(done(movie("m1", "G"))) { w ->
        w.model.setKidCurfew(kid.id, CurfewWindow(enabled = true, startMinute = 8 * 60, endMinute = 9 * 60))
        w.goOffline()
        w.model.play(movie("m1", "G"))
        w.h.settle()
        assertNull(w.model.playing.value)
        assertEquals("m1", w.model.curfewBlocked.value?.id)
        w.model.grantCurfewExemption()
        w.h.settle()
        assertNotNull(w.model.playing.value)
    }

    @Test fun theSavedVersionStandsInForAnotherOnlyOffline() = world(
        done(movie("m1", "G")).copy(mediaSourceId = "src-3d"), profile = grownUp,
    ) { w ->
        api.fullItems["m1"] = movie("m1", "G")
        w.model.play(movie("m1", "G"))
        w.h.settle()
        assertNull("the primary was asked for", w.model.playing.value?.local)
        w.model.exitPlayer()
        w.model.setVersion(movie("m1"), "src-3d")
        w.model.play(movie("m1", "G"))
        w.h.settle()
        assertEquals("src-3d", w.model.playing.value?.reportContext?.mediaSourceId)
        assertNotNull(w.model.playing.value?.local)
        w.model.exitPlayer()
        w.model.setVersion(movie("m1"), null)
        w.goOffline()
        w.model.play(movie("m1", "G"))
        w.h.settle()
        assertNotNull("a different version beats a dead Play button", w.model.playing.value?.local)
    }

    private val film = movie("m1", "G").copy(runTimeTicks = JellyfinTicks.ticks(1000.0))

    @Test fun offlineProgressResumesAndIsQueued() = world(done(film)) { w ->
        w.goOffline()
        w.model.reportPlaybackStopped(film, 400.0, 1000.0, null)
        w.model.play(film)
        w.h.settle()
        assertEquals(400_000L, w.model.playing.value?.startPositionMs)
        assertEquals(400.0, w.model.pendingProgressSync["m1"]!!.positionSeconds, 0.0)

        w.model.reportPlaybackStopped(film, 960.0, 1000.0, null)
        assertNull("past 95 % there is nothing to resume", w.model.resumeState("m1"))
        w.model.play(film)
        w.h.settle()
        assertEquals(0L, w.model.playing.value?.startPositionMs)
    }

    @Test fun noProfileResumesWhereAnotherLeftOff() = world(
        done(film.copy(userData = UserItemData(playbackPositionTicks = JellyfinTicks.ticks(500.0), played = true))),
    ) { w ->
        w.goOffline()
        // Whatever an old manifest says, only this profile's own state counts.
        assertNull(w.saved.savedItem("m1")?.userData)
    }

    @Test fun watchStateIsEachProfilesOwnAndSurvivesOffline() = world(done(film), profile = grownUp) { w ->
        api.fullItems["m1"] = film.copy(userData = UserItemData(played = true))
        w.saved.refreshFromServer()
        w.goOffline()
        assertEquals(true, w.saved.savedItem("m1")?.userData?.played)
        w.h.enter(kid)
        w.goOffline()
        assertNull(w.saved.savedItem("m1")?.userData)
    }

    private fun savedSeries() = (1..3).map {
        done(
            episode("e$it", "s1", it).copy(runTimeTicks = JellyfinTicks.ticks(600.0)),
            seriesRating = if (it == 2) null else "TV-Y",
        )
    }.toTypedArray()

    @Test fun aSeriesPlaysItsNextSavedEpisodeOffline() = world(*savedSeries()) { w ->
        w.goOffline()
        w.model.play(series("s1", "TV-Y"))
        w.h.settle()
        assertEquals("e1", w.model.playing.value?.item?.id)
        w.model.reportPlaybackStopped(w.model.playing.value!!.item, 590.0, 600.0, null)
        w.model.exitPlayer()
        w.model.play(series("s1", "TV-Y"))
        w.h.settle()
        assertEquals("finished here, though no server knows yet", "e2", w.model.playing.value?.item?.id)
    }

    @Test fun upNextChainsBetweenSavedEpisodesAndNeedsTheFile() = world(*savedSeries()) { w ->
        w.goOffline()
        File(root, w.record("e2")!!.folder).deleteRecursively()
        assertEquals("e3", w.model.nextEpisodeAfter(episode("e1", "s1", 1))?.id)
        assertNull(w.model.nextEpisodeAfter(episode("e3", "s1", 3)))
        w.model.play(episode("e1", "s1", 1))
        w.h.settle()
        assertEquals(listOf("e1", "e3"), w.model.playerEpisodes(episode("e1", "s1", 1)).map { it.id })
        w.model.playEpisode(episode("e3", "s1", 3))
        w.h.settle()
        assertEquals("e3", w.model.playing.value?.item?.id)
        assertNull(w.model.playerTrouble.value)
    }

    @Test fun upNextNeverChainsIntoABlockedSavedEpisode() = world(
        done(episode("e1", "s1", 1, "TV-Y")), done(episode("e2", "s1", 2, "TV-MA")), done(episode("e3", "s1", 3, "TV-Y")),
    ) { w ->
        w.goOffline()
        assertEquals("e3", w.model.nextEpisodeAfter(episode("e1", "s1", 1))?.id)
    }

    @Test fun aServerThatGivesNoEpisodesFallsBackToTheSavedOnes() = world(*savedSeries()) { w ->
        api.episodesFailure = IllegalStateException("down")
        api.fullItems["s1"] = series("s1", "TV-Y")
        assertEquals("e2", w.model.nextEpisodeAfter(episode("e1", "s1", 1))?.id)
        // Nothing the server said: a position here must survive it.
        w.model.continueStates = mapOf("e2" to ResumeState.of(100.0, 600.0))
        w.model.play(series("s1", "TV-Y"))
        w.h.settle()
        assertEquals("e2", w.model.playing.value?.item?.id)
        assertEquals(100_000L, w.model.playing.value?.startPositionMs)
    }

    @Test fun tracksAndSegmentsComeFromTheRecord() = world(
        done(film).copy(
            audio = listOf(SavedTrack(1, "Japanese", "jpn", ordinal = 0), SavedTrack(2, "English", "eng", true, ordinal = 1)),
            subtitles = listOf(
                SavedTrack(3, "English", "eng", ordinal = 0),
                SavedTrack(4, "German", "ger", fileName = "sub-4.srt", format = "srt"),
                SavedTrack(5, "Lost", "fre", fileName = "sub-5.srt", format = "srt"),
            ),
            segments = listOf(MediaSegment("i", MediaSegment.SegmentType.INTRO, 1, 2)),
            item = film.copy(chapters = listOf(ChapterInfo("One"))),
        ),
        profile = grownUp,
    ) { w ->
        File(root, w.record("m1")!!.folder).resolve("sub-4.srt").writeText("1")
        w.goOffline()
        w.model.play(film)
        w.h.settle()
        val spec = w.model.playing.value!!
        assertEquals(listOf(false, true), spec.audioOptions.map { it.selected })
        assertEquals("the one whose file is gone is not offered", listOf(3, 4), spec.subtitleOptions.map { it.index })
        assertFalse(spec.subtitlesOn)
        assertFalse(spec.local!!.subtitlesOn)
        assertNull("the file's own default", spec.local?.audioOrdinal)
        assertEquals(1, spec.local?.segments?.size)
        assertEquals(1, spec.item.chapters?.size)

        w.model.selectSubtitleTrack(4, 5_000)
        w.h.settle()
        assertEquals(4, w.model.playing.value?.local?.subtitleFileIndex)
        assertEquals(5_000L, w.model.playing.value?.startPositionMs)
        assertTrue(w.model.playing.value!!.subtitlesOn)
        w.model.selectAudioTrack(1, 6_000)
        w.h.settle()
        assertEquals(0, w.model.playing.value?.local?.audioOrdinal)
        assertEquals("the subtitle stays chosen", 4, w.model.playing.value?.local?.subtitleFileIndex)
        w.model.selectSubtitleTrack(null, 7_000)
        w.h.settle()
        assertFalse(w.model.playing.value!!.subtitlesOn)

        // Remembered languages apply to the next one, saved or not.
        w.model.exitPlayer()
        w.model.trackPreferences.value = TrackPreferences()
        w.model.setSubtitleLanguageDefault("eng")
        w.model.play(film)
        w.h.settle()
        assertEquals(0, w.model.playing.value?.local?.subtitleOrdinal)
    }

    @Test fun aFileThisTvCannotPlayFallsBackToTheServerOnlyWhenThereIsOne() = world(done(film), profile = grownUp) { w ->
        api.fullItems["m1"] = film
        w.model.play(film)
        w.h.settle()
        assertTrue(w.model.directPlayRejected(3_000))
        w.h.settle()
        assertNull("now a stream", w.model.playing.value?.local)
        w.model.exitPlayer()
        w.goOffline()
        w.model.play(film)
        w.h.settle()
        assertNotNull(w.model.playing.value?.local)
        assertFalse("nothing to fall back to", w.model.directPlayRejected(3_000))
    }

    // Detail

    @Test fun detailOpensFromWhatIsSaved() = world(*savedSeries(), done(movie("m1", "G").copy(overview = "Saved"))) { w ->
        w.goOffline()
        w.model.openDetailById("m1")
        w.h.settle()
        assertEquals("Saved", w.model.detail.value?.item?.overview)
        w.model.openDetailById("s1")
        w.h.settle()
        assertEquals(JellyfinItemType.SERIES, w.model.detail.value?.item?.type)
        assertEquals(listOf("e1", "e2", "e3"), w.model.detail.value?.episodes?.map { it.id })
        assertFalse(w.model.detail.value!!.episodesFailed)
        w.model.openDetailById("absent")
        w.h.settle()
        assertTrue(w.model.detail.value!!.unavailable)
    }

    @Test fun detailNeverOpensAHiddenSavedTitle() = world(done(movie("r", "R")), done(episode("e1", "s1", 1))) { w ->
        w.goOffline()
        for (id in listOf("r", "s1", "e1")) {
            w.model.openDetailById(id)
            w.h.settle()
            assertTrue(id, w.model.detail.value!!.unavailable)
        }
    }

    // Whose sign-in a transfer uses

    @Test fun aTransferUsesItsRequestersSignInAndNoOneElses() = world(profile = grownUp) { w ->
        val vault = FakeSecureStore()
        val store = PersistenceStore(temp.newFolder())
        val credentials = DownloadCredentials(w.h.session, vault, store)
        val record = done(movie("m1")).copy(requestedBy = "k1")
        assertNull("the active profile's is not theirs", credentials.of(record))
        assertNull("asked for by nobody", credentials.of(record.copy(requestedBy = null)))
        vault.setToken("kids", "server", "k1")
        assertEquals("k1" to "kids", credentials.of(record)!!.let { it.userId to it.token })
        assertFalse(credentials.of(record)!!.remembered)
        credentials.remember("server", w.h.session.effectiveAddress.value!!.url)

        w.goOffline()
        assertNull("no server to ask", credentials.of(record))
        w.h.goOnline()
        vault.deleteTokens("server")
        assertNull("signed out", credentials.of(record))

        // A process with no session yet (a restarted service): the last address and the stored sign-in.
        vault.setToken("kids", "server", "k1")
        w.h.session.activeServerId.value = null
        val restarted = DownloadCredentials(w.h.session, vault, store)
        assertEquals("server.test", restarted.of(record)?.baseUrl?.host)
        assertTrue("so who is there now is asked first", restarted.of(record)!!.remembered)
        assertNull(restarted.of(record.copy(serverId = "other")))

        restarted.forget("server")
        assertNull("after signing out", DownloadCredentials(w.h.session, vault, store).of(record))
    }

    @Test fun signingOutForgetsTheAddressAndDeletingAProfileItsWatchState() = world(profile = grownUp) { w ->
        val signedOut = mutableListOf<String>()
        w.h.session.onSignedOut = { signedOut += it }
        val key = PersistenceKeys.userKey(PersistenceKeys.SAVED_WATCH_STATE, "server", kid.id)
        val answers = PersistenceKeys.userKey(PersistenceKeys.SAVED_ANSWERS, "server", kid.id)
        w.h.persistence.save(key, String.serializer(), "x")
        w.h.session.users.value = listOf(grownUp, kid)
        // The server's own list no longer has the kid.
        api.allUsers = listOf(grownUp)
        w.h.session.refreshUsers()
        assertFalse(w.h.persistence.exists(key))
        assertFalse(w.h.persistence.exists(answers))
        w.h.session.signOut()
        assertEquals(listOf("server"), signedOut)
    }

    @Test fun signingOutStopsARunningTransfer() = world(profile = grownUp) { w ->
        w.saved.requestNow(movie("m1"))
        w.transfer.ready = true
        w.transfer.fetch = { CompletableDeferred<Nothing>().await() }
        w.manager.wake()
        w.h.settle()
        assertEquals(DownloadPhase.DOWNLOADING, w.record("m1")?.phase)
        // What the real one answers once the token is gone.
        w.transfer.ready = false
        w.h.session.signOut()
        w.h.settle()
        assertEquals(DownloadPhase.QUEUED, w.record("m1")?.phase)
    }

    // Review R: what the server shows a kid

    @Test fun aKidSeesNothingTheyWereNeverAnsweredFor() = world(profile = grownUp) { w ->
        api.fullItems["m1"] = movie("m1", "G")
        w.saved.requestNow(movie("m1", "G"))
        w.h.enter(kid)
        assertTrue("online", w.visible().isEmpty())
        w.goOffline()
        assertTrue("offline", w.visible().isEmpty())
        assertTrue(w.model.isBlocked(movie("m1", "G")))
        w.h.goOnline()
        w.saved.refreshFromServer()
        assertEquals(setOf("m1"), w.visible())
        w.goOffline()
        assertEquals(setOf("m1"), w.visible())
    }

    @Test fun aRequestThatFailsChangesNoAnswer() = world(done(movie("m1", "G"))) { w ->
        api.itemsFailure = java.io.IOException("reset")
        w.saved.refreshFromServer()
        assertEquals(setOf("m1"), w.visible())
    }

    @Test fun aRefusalIsEachProfilesOwnAndSurvivesARestart() = world(done(movie("m1", "G")), profile = kid) { w ->
        w.saved.refreshFromServer()
        w.goOffline()
        assertTrue(w.visible().isEmpty())
        w.model.play(movie("m1", "G"))
        w.h.settle()
        assertNull(w.model.playing.value)
        val again = AppViewModel(
            session = w.h.session, client = api, persistence = w.h.persistence,
            ioDispatcher = StandardTestDispatcher(testScheduler), downloadManager = w.manager,
        )
        w.h.enter(kid)
        w.goOffline()
        assertTrue(again.downloads.visibleRecords.first().isEmpty())
        w.h.enter(grownUp)
        assertEquals(setOf("m1"), w.visible())
        w.h.enter(kid)
        api.fullItems["m1"] = movie("m1", "G")
        w.saved.refreshFromServer()
        assertEquals("allowed again", setOf("m1"), w.visible())
    }

    @Test fun aRefusedSeriesTakesItsEpisodesAndTileWithIt() = world(
        done(episode("e1", "s1", 1), seriesRating = "TV-Y"), done(episode("e2", "s2", 1), seriesRating = "TV-Y"),
    ) { w ->
        listOf("e1", "e2").forEach { api.fullItems[it] = w.record(it)!!.item }
        api.fullItems["s2"] = series("s2", "TV-Y")
        w.saved.refreshFromServer()
        w.goOffline()
        assertEquals(setOf("e2"), w.visible())
        assertEquals(listOf("s2"), w.saved.everything().map { it.id })
        assertNull(w.saved.savedItem("s1"))
        assertTrue(w.model.isBlocked(series("s1", "TV-Y")))
        assertFalse(w.model.isBlocked(series("s2", "TV-Y")))
        assertTrue(w.saved.episodes("s1").isEmpty())
    }

    @Test fun aRefusedBoxSetIsHiddenThoughItsMembersAreNot() = world(
        done(movie("m1", "G"), groupId = "c1"), done(movie("m2", "G"), groupId = "c2"),
    ) { w ->
        listOf(movie("m1", "G"), movie("m2", "G"), boxSet("c2")).forEach { api.fullItems[it.id] = it }
        w.saved.refreshFromServer()
        w.goOffline()
        assertEquals(setOf("m1", "m2"), w.visible())
        assertTrue(w.model.isBlocked(boxSet("c1")))
        assertFalse(w.model.isBlocked(boxSet("c2")))
        w.model.play(boxSet("c1"))
        w.h.settle()
        assertNull(w.model.playing.value)
    }

    @Test fun anExtraGoesWithTheTitleThatLentItItsRating() {
        val extra = MediaItem("x1", "Extra", JellyfinItemType.VIDEO, officialRating = "G", ratingLentBy = "film")
        val other = extra.copy(id = "x2", ratingLentBy = "film2")
        world(done(extra), done(other)) { w ->
            api.fullItems["x1"] = extra.copy(officialRating = null, ratingLentBy = null)
            api.fullItems["x2"] = other.copy(officialRating = null, ratingLentBy = null)
            api.fullItems["film"] = movie("film", "R")
            w.saved.refreshFromServer()
            w.goOffline()
            assertEquals("R", w.record("x1")?.item?.officialRating)
            assertEquals("one by the new rating, the other by the refusal", emptySet<String>(), w.visible())
            w.h.goOnline()
            api.fullItems["film"] = movie("film", "G")
            api.fullItems["film2"] = movie("film2", "PG")
            w.saved.refreshFromServer()
            assertEquals(setOf("x1", "x2"), w.visible())
            assertEquals("PG", w.record("x2")?.item?.officialRating)
        }
    }

    @Test fun aVideoAListLeavesOutIsAskedForByItself() {
        val video = MediaItem("v1", "Beach", JellyfinItemType.VIDEO, officialRating = "G")
        world(done(video), done(video.copy(id = "v2"))) { w ->
            api.itemsHandler = { emptyList() }
            api.fullItems["v1"] = video
            w.saved.refreshFromServer()
            assertEquals(setOf("v1"), w.visible())
        }
    }

    private fun refusingApi(status: Int?, calls: MutableList<String> = mutableListOf()): JellyfinApi =
        object : JellyfinApi by api {
            override suspend fun item(id: String): MediaItem {
                calls += id
                throw if (status == null) java.io.IOException("timeout") else JellyfinException.Http(status)
            }
        }

    private fun playOnline(status: Int?, startOver: Boolean, profile: JellyfinUser): Pair<AppViewModel, Set<String>> {
        lateinit var model: AppViewModel
        var visible = emptySet<String>()
        world(done(movie("m1", "G")), profile = profile) { w ->
            model = AppViewModel(
                session = w.h.session, client = refusingApi(status), persistence = w.h.persistence,
                ioDispatcher = StandardTestDispatcher(testScheduler), downloadManager = w.manager,
            ).also { it.localTimeNow = { LocalTime.NOON }; it.elapsedNowMs = { 0 } }
            // A model of its own starts from an empty session.
            w.h.enter(profile)
            model.deviceProfileFactory = w.model.deviceProfileFactory
            model.play(movie("m1", "G"), startOver)
            w.h.settle()
            w.goOffline()
            visible = model.downloads.visibleRecords.first().mapTo(HashSet()) { it.itemId }
        }
        return model to visible
    }

    @Test fun aRefusalAtPlayStopsItAndIsRemembered() {
        for (status in listOf(403, 404)) for (startOver in listOf(false, true)) {
            val (model, visible) = playOnline(status, startOver, kid)
            assertNull("$status $startOver", model.playing.value)
            assertEquals("That one isn't available on this profile.", model.error.value)
            assertTrue("and offline too", visible.isEmpty())
            temp.delete(); temp.create()
        }
    }

    @Test fun aTimeoutIsNoRefusalAndAGrownUpIsNotStopped() {
        for ((status, profile) in listOf(null to kid, 500 to kid, 404 to grownUp)) {
            val (model, _) = playOnline(status, startOver = false, profile = profile)
            assertNotNull("$status", model.playing.value?.local)
            temp.delete(); temp.create()
        }
    }

    @Test fun detailOfARefusedTitleIsNotThere() = world(done(movie("m1", "G"))) { w ->
        val model = AppViewModel(
            session = w.h.session, client = refusingApi(404), persistence = w.h.persistence,
            ioDispatcher = StandardTestDispatcher(testScheduler), downloadManager = w.manager,
        )
        w.h.enter(kid)
        assertEquals(1, model.downloads.visibleRecords.first().size)
        model.openDetail(movie("m1", "G"))
        w.h.settle()
        assertTrue(model.detail.value!!.unavailable)
        assertTrue(model.downloads.visibleRecords.first().isEmpty())
    }

    @Test fun aGrownUpWhoTurnsOutToBeAKidStartsWithNoAnswers() = world(done(movie("m1", "G")), profile = grownUp) { w ->
        api.fullItems["m1"] = movie("m1", "G")
        w.saved.refreshFromServer()
        api.fullItems.clear()
        w.h.session.profile.value = kid.copy(id = grownUp.id)
        w.saved.becameKid()
        w.goOffline()
        assertTrue(w.visible().isEmpty())
    }

    @Test fun aHomeVideoThatLostItsRatingDoesNotPlayFromAnOldCard() {
        val video = MediaItem("v1", "Beach", JellyfinItemType.VIDEO, officialRating = "G")
        world(done(video)) { w ->
            api.fullItems["v1"] = video.copy(officialRating = null)
            w.model.play(video)
            w.h.settle()
            assertNull(w.model.playing.value)
        }
    }

    // Review R: the offline queue

    @Test fun startingOverOfflineKeepsTheFinish() = world(done(film)) { w ->
        w.goOffline()
        w.model.reportPlaybackStopped(film, 990.0, 1000.0, null)
        w.model.play(film, startOver = true)
        w.h.settle()
        assertTrue(w.model.pendingProgressSync.getValue("m1").isFinished)
        assertEquals(true, w.saved.savedItem("m1")?.userData?.played)
    }

    @Test fun whatIsNotSentStaysInItsProfilesQueue() = world(done(film)) { w ->
        val key = PersistenceKeys.userKey(PersistenceKeys.PENDING_PROGRESS_SYNC, "server", kid.id)
        val serializer = MapSerializer(String.serializer(), ResumeState.serializer())
        w.goOffline()
        w.model.reportPlaybackProgress(movie("a"), 10.0, 100.0, false, null)
        w.model.reportPlaybackProgress(movie("b"), 20.0, 100.0, false, null)
        w.h.goOnline()
        // Asked about "a" when somebody else comes in.
        api.itemDelayMillis["a"] = 500
        w.model.refreshHome()
        testScheduler.advanceTimeBy(100)
        w.h.enter(grownUp)
        w.h.settle()
        assertTrue(api.reportStoppedCalls.isEmpty())
        assertEquals(setOf("a", "b"), w.h.persistence.load(key, serializer)?.keys)
    }

    @Test fun aServerThatGoesAwayMeanwhileKeepsTheQueue() = world(done(film)) { w ->
        w.goOffline()
        w.model.reportPlaybackProgress(film, 10.0, 1000.0, false, null)
        w.h.goOnline()
        api.itemDelayMillis["m1"] = 60_000
        w.model.refreshHomeNow()
        assertTrue(api.reportStoppedCalls.isEmpty())
        assertEquals(setOf("m1"), w.model.pendingProgressSync.keys)
    }

    @Test fun aReportTheServerTookReplacesAnOlderQueuedOne() = world(done(film)) { w ->
        w.goOffline()
        w.model.reportPlaybackProgress(film, 10.0, 1000.0, false, null)
        w.h.goOnline()
        w.model.reportPlaybackProgress(film, 300.0, 1000.0, false, null)
        w.h.settle()
        assertTrue(w.model.pendingProgressSync.isEmpty())
    }

    // Review R: the rest

    @Test fun aRunningSaveJudgesNothingAgain() = world(
        done(episode("e1", "s1", 1), seriesRating = "TV-Y"), done(movie("m1", "G"), phase = DownloadPhase.QUEUED),
    ) { w ->
        w.goOffline()
        var tick: (Long) -> Unit = {}
        w.transfer.ready = true
        w.transfer.fetch = { request ->
            tick = { request.onProgress(it, 1000) }
            CompletableDeferred<Nothing>().await()
        }
        w.manager.wake()
        val lists = mutableListOf<List<DownloadRecord>>()
        val indexes = mutableListOf<SavedIndex>()
        val lists_ = launch { w.saved.visibleRecords.collect { lists += it } }
        val index = launch { w.model.savedShelf.index.collect { indexes += it } }
        testScheduler.advanceTimeBy(50)
        val before = indexes.size
        for (n in 1L..20L) {
            tick(n * 50)
            testScheduler.advanceTimeBy(50)
        }
        lists_.cancel()
        index.cancel()
        assertTrue("it is shown moving", lists.mapNotNull { list -> list.firstOrNull { it.itemId == "m1" }?.progress }.toSet().size > 10)
        assertEquals("cards hear nothing", before, indexes.size)
    }

    @Test fun aRatingThatRisesIsGoneAtOnceFromARunningList() = world(done(movie("m1", "G")), done(movie("m2", "G"))) { w ->
        val seen = mutableListOf<List<DownloadRecord>>()
        val job = launch { w.saved.visibleRecords.collect { seen += it } }
        testScheduler.advanceTimeBy(50)
        w.manager.applyRatings("server", listOf(movie("m1", "R")), emptyMap())
        testScheduler.advanceTimeBy(50)
        job.cancel()
        assertTrue("never listed with it", seen.flatten().none { it.item.officialRating == "R" })
        assertEquals(listOf("m2"), seen.last().map { it.itemId })
    }

    @Test fun theSaveMenuSaysWhenTheOriginalMayNotPlay() = world(profile = grownUp) { w ->
        api.playbackInfoById["m1"] = PlaybackInfoResponse(
            listOf(MediaSourceInfo(id = "src", container = "mkv", size = 1_620_000_000, supportsDirectPlay = false)),
        )
        val note = w.saved.saveOptions(movie("m1").copy(runTimeTicks = 7200L * 10_000_000)).note
        assertEquals(DownloadCopy.ORIGINAL_MAY_NOT_PLAY, note)
    }

    @Test fun openingTheSavedTabAsksAgain() = world(done(movie("m1", "G"))) { w ->
        api.fullItems["m1"] = movie("m1", "R")
        w.model.shellTab.value = ShellTab.SAVED
        w.h.settle()
        assertEquals("R", w.record("m1")?.item?.officialRating)
    }
}
