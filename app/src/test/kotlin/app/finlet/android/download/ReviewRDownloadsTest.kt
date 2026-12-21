package app.finlet.android.download

import androidx.compose.ui.geometry.Rect
import app.finlet.android.Announcer
import app.finlet.android.AppViewModel
import app.finlet.android.FakeJellyfinApi
import app.finlet.android.FakeSecureStore
import app.finlet.android.HomeRow
import app.finlet.android.TestHarness
import app.finlet.android.TestHarness.Companion.episode
import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.TestHarness.Companion.series
import app.finlet.android.seedAnswers
import app.finlet.android.data.JellyfinApi
import app.finlet.android.session.SessionStore
import app.finlet.android.ui.home.HomeFocus
import app.finlet.android.ui.home.HomeMemory
import app.finlet.android.ui.home.HomePresentation
import app.finlet.android.ui.home.HomeSection
import app.finlet.core.connection.AddressType
import app.finlet.core.connection.ServerAddress
import app.finlet.core.connection.ServerDiscovery
import app.finlet.core.connection.ServerRecord
import app.finlet.core.download.DownloadExtras
import app.finlet.core.download.DownloadKey
import app.finlet.core.download.DownloadManager
import app.finlet.core.download.DownloadManifestStore
import app.finlet.core.download.DownloadPhase
import app.finlet.core.download.DownloadPlan
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.DownloadTransfer
import app.finlet.core.download.FetchRequest
import app.finlet.core.download.FetchResult
import app.finlet.core.download.NotReadyException
import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.PublicSystemInfo
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.persistence.PersistenceStore
import app.finlet.core.playback.PlaybackReportContext
import app.finlet.core.playback.ResumeState
import java.io.File
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Review R: each test states what should hold; the ones that fail are findings. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewRDownloadsTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private class FakeTransfer : DownloadTransfer {
        var ready = false
        override fun canRun(record: DownloadRecord) = ready
        override suspend fun plan(record: DownloadRecord) =
            DownloadPlan(url = "http://x", fileExtension = "mp4", isStatic = true)
        override suspend fun extras(
            record: DownloadRecord, plan: DownloadPlan, folder: File, groupFolder: File?, wantsGroup: Boolean,
        ) = DownloadExtras()
        override suspend fun fetch(request: FetchRequest): FetchResult {
            request.partial.writeText("film")
            return FetchResult(4, 4)
        }
    }

    private class World(val h: TestHarness, val manager: DownloadManager, val transfer: FakeTransfer) {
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
        val manager = DownloadManager(store, root, transfer, scope, { null }, { testScheduler.currentTime })
        manager.start()
        // A kid sees only what the server has shown them.
        val state = temp.newFolder().also { seedAnswers(it, kid, records.toList()) }
        val h = TestHarness(api, testScheduler, state, downloads = manager)
        h.enter(profile)
        h.model.localTimeNow = { LocalTime.NOON }
        h.model.elapsedNowMs = { 0 }
        testScheduler.runCurrent()
        block(World(h, manager, transfer))
        scope.cancel()
    }

    private fun done(
        item: MediaItem,
        groupId: String? = null,
        seriesRating: String? = null,
        phase: DownloadPhase = DownloadPhase.DONE,
        requestedBy: String? = null,
    ) = DownloadRecord(
        serverId = "server", itemId = item.id, phase = phase, item = item, groupId = groupId ?: item.seriesId,
        seriesRating = seriesRating, folder = "vserver${item.id}-1", fileName = "video.mp4".takeIf { phase == DownloadPhase.DONE },
        totalBytes = 4, requestedBy = requestedBy,
    )

    private suspend fun World.visible() = saved.visibleRecords.first().map { it.itemId }.toSet()

    // 1. Kids

    /** Re-rated to R, or given a BlockedTag: Jellyfin no longer answers for it to this kid at all. */
    @Test fun aSavedTitleTheServerRefusesThisKidIsNotListed() = world(done(movie("m1", "PG")), done(movie("ok", "PG"))) { w ->
        api.fullItems["ok"] = movie("ok", "PG")
        w.saved.refreshFromServer()
        assertEquals("online", setOf("ok"), w.visible())
        w.goOffline()
        assertEquals("offline", setOf("ok"), w.visible())
    }

    @Test fun aSavedTitleTheServerRefusesThisKidDoesNotPlay() = world(done(movie("m1", "PG"))) { w ->
        w.saved.refreshFromServer()
        w.model.play(movie("m1", "PG"))
        w.h.settle()
        assertNull("online, with the server saying no", w.model.playing.value)
    }

    @Test fun aSavedExtraIsJudgedByItsTitlesNewRating() = world(
        done(MediaItem(id = "x", name = "Behind the scenes", type = app.finlet.core.jellyfin.JellyfinItemType.VIDEO, officialRating = "PG")),
    ) { w ->
        api.fullItems["x"] = MediaItem(id = "x", name = "Behind the scenes", type = app.finlet.core.jellyfin.JellyfinItemType.VIDEO)
        api.fullItems["m1"] = movie("m1", "R")
        w.saved.refreshFromServer()
        w.goOffline()
        assertTrue("unrated on the server: ${w.visible()}", w.visible().isEmpty())
    }

    @Test fun nothingIsAnnouncedOverTheProfilePicker() = world(
        done(movie("r", "R"), phase = DownloadPhase.QUEUED), profile = grownUp,
    ) { w ->
        val heard = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { Announcer.events.collect { heard += it } }
        w.h.session.switchProfile()
        assertTrue(w.h.session.showProfilePicker.value)
        w.transfer.ready = true
        w.manager.wake()
        w.h.settle()
        assertEquals(DownloadPhase.DONE, w.record("r")?.phase)
        assertEquals(emptyList<String>(), heard)
    }

    // 1/2. Whose sign-in, and where it goes

    /** Stay Signed In is off by default: leaving the grown-up drops their token, and their queue goes on as the kid. */
    @Test fun aGrownUpsQueueWaitsRatherThanAskingAsTheKid() = world { w ->
        val credentials = DownloadCredentials(w.h.session, FakeSecureStore(), PersistenceStore(temp.newFolder()))
        assertNull(credentials.of(done(movie("r", "R"), phase = DownloadPhase.QUEUED, requestedBy = "dad"))?.userId)
    }

    /** During `connect()` to B: the active server is B already, the address still A's. */
    @Test fun whileServersSwitchNoTokenGoesToTheWrongHost() = runTest {
        val vault = FakeSecureStore().apply { setToken("token-of-B", "B", "kidB") }
        val persistence = PersistenceStore(temp.newFolder())
        val seen = mutableListOf<String>()
        var h: TestHarness? = null
        val record = done(movie("m1"), phase = DownloadPhase.QUEUED, requestedBy = "kidB").copy(serverId = "B")
        var credentials: DownloadCredentials? = null
        fun look(at: String) {
            val access = credentials?.of(record) ?: return
            seen += "$at: ${access.token} -> ${access.baseUrl.host}"
        }
        h = TestHarness(api, testScheduler, temp.newFolder(), vault = vault, reachable = { look("probing"); true })
        h.enter(grownUp)
        credentials = DownloadCredentials(h.session, vault, persistence)
        api.accessToken = "token-of-A"
        api.publicInfoHandler = { _, _ -> PublicSystemInfo(id = "B", serverName = "B") }
        h.session.connect("http://b.test".toHttpUrl())
        assertEquals("only ever to B", emptyList<String>(), seen.filterNot { it.endsWith("b.test") })
    }

    /** The same switch a moment later: address and active server are B's, the profile and its token still A's. */
    @Test fun whileServersSwitchAsTokenIsNotSentToB() = runTest {
        val vault = FakeSecureStore()
        val h = TestHarness(api, testScheduler, temp.newFolder(), vault = vault)
        h.enter(grownUp)
        api.accessToken = "token-of-A"
        val credentials = DownloadCredentials(h.session, vault, PersistenceStore(temp.newFolder()))
        val record = done(movie("m1"), phase = DownloadPhase.QUEUED, requestedBy = "gone").copy(serverId = "B")
        api.publicInfoHandler = { _, _ -> PublicSystemInfo(id = "B", serverName = "B") }
        val sent = mutableListOf<String>()
        val watch = launch(UnconfinedTestDispatcher(testScheduler)) {
            h.session.effectiveAddress.collect { credentials.of(record)?.let { a -> sent += "${a.token} -> ${a.baseUrl.host}" } }
        }
        h.session.connect("http://b.test".toHttpUrl())
        watch.cancel()
        assertEquals(emptyList<String>(), sent)
    }

    // 1/3. The offline queue

    /** Reports take a moment; the profile changes while the queue is being sent. */
    @Test fun oneProfilesOfflineProgressIsNeverReportedAsAnother() = runTest {
        val sent = mutableListOf<String>()
        val inner = FakeJellyfinApi()
        val slow = object : JellyfinApi by inner {
            override suspend fun reportPlaybackStopped(
                itemId: String, positionSeconds: Double, context: PlaybackReportContext?,
            ): Boolean {
                sent += "$itemId as ${inner.userId}"
                delay(500)
                return true
            }
        }
        val persistence = PersistenceStore(temp.newFolder())
        val vault = FakeSecureStore().apply { setToken("t1", "server", "k1"); setToken("t2", "server", "k2") }
        val session = SessionStore(
            client = slow, vault = vault, persistence = persistence, prober = { _, _ -> true }, discovery = ServerDiscovery(),
            scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
        )
        val model = AppViewModel(
            session = session, client = slow, persistence = persistence, ioDispatcher = StandardTestDispatcher(testScheduler),
            downloadManager = AppViewModel.defaultDownloads(),
        ).also { it.deviceProfileFactory = { bitrate -> DeviceProfile.finlet(maxStreamingBitrate = bitrate) } }
        testScheduler.advanceUntilIdle()
        val address = ServerAddress("addr", "Local", "http://server.test".toHttpUrl(), AddressType.LAN)
        session.servers.value = listOf(ServerRecord("server", "Server", listOf(address), "addr"))
        session.activeServerId.value = "server"
        session.effectiveAddress.value = address
        session.users.value = listOf(kid, kid.copy(id = "k2", name = "Ivy"))
        inner.userId = "k1"
        session.profile.value = kid
        session.showProfilePicker.value = false
        session.showServerSetup.value = false
        session.effectiveAddress.value = null
        model.reportPlaybackStopped(movie("a"), 100.0, 1000.0, null)
        model.reportPlaybackStopped(movie("b"), 990.0, 1000.0, null)
        session.effectiveAddress.value = address
        model.refreshHome()
        testScheduler.advanceTimeBy(100)
        session.selectProfileWithStoredToken(kid.copy(id = "k2", name = "Ivy"))
        testScheduler.advanceUntilIdle()
        assertEquals(emptyList<String>(), sent.filter { it.endsWith("k2") })
        assertEquals("b's watched mark", emptyList<Pair<String, Boolean>>(), inner.markPlayedCalls.filter { inner.userId == "k2" })
    }

    private val film = movie("m1", "G").copy(runTimeTicks = JellyfinTicks.ticks(1000.0))

    @Test fun finishingOfflineSurvivesStartingItAgainOffline() = world(done(film)) { w ->
        w.goOffline()
        w.model.reportPlaybackStopped(film, 990.0, 1000.0, null)
        w.model.reportPlaybackProgress(film, 12.0, 1000.0, false, null)
        w.h.goOnline()
        w.model.refreshHomeNow()
        assertEquals(listOf("m1" to true), api.markPlayedCalls)
    }

    @Test fun anOldOfflinePositionDoesNotRewindTheServer() = world(done(film)) { w ->
        w.goOffline()
        w.model.pendingProgressSync = mapOf(
            "m1" to ResumeState(100.0, 1000.0, updatedAtEpochMillis = java.time.Instant.parse("2026-11-01T00:00:00Z").toEpochMilli()),
        )
        // Since then it went on, on the iPad.
        api.fullItems["m1"] = film.copy(
            userData = UserItemData(playbackPositionTicks = JellyfinTicks.ticks(800.0), lastPlayedDate = "2026-11-20T00:00:00Z"),
        )
        w.h.goOnline()
        w.model.refreshHomeNow()
        assertEquals(emptyList<Pair<String, Double>>(), api.reportStoppedCalls)
    }

    @Test fun upNextOfflineDoesNotJumpOverEpisodesThatAreNotSaved() = world(
        done(episode("e1", "s1", 1, "TV-Y")), done(episode("e9", "s1", 9, "TV-Y")),
    ) { w ->
        // Online, and only this one request failed.
        api.episodesFailure = java.io.IOException("reset")
        assertNull("e2 is next, not e9", w.model.nextEpisodeAfter(episode("e1", "s1", 1, "TV-Y"))?.id)
    }

    // 6.

    @Test fun aSavedCopyKeepsItsRuntimeWhenTheCardHasNone() = world(done(film)) { w ->
        w.goOffline()
        w.model.play(movie("m1", "G"))
        w.h.settle()
        assertEquals(film.runTimeTicks, w.model.playing.value?.item?.runTimeTicks)
    }

    // Down from the Home tab

    /**
     * Compose's own rule, with the shell's geometry in dp: is the list below
     * the focused tab? On Home it is not, and no app code changes that, so the
     * bar sends Down to a place of Home's own.
     */
    @Test fun downFromATabFindsTheHomeList() {
        val search = Class.forName("androidx.compose.ui.focus.TwoDimensionalFocusSearchKt")
            .methods.first { it.name.startsWith("isBetterCandidate") }
        val tab = Rect(200f, 14f, 280f, 50f)
        val nothing = Rect(200f, -100f, 280f, -60f)
        fun below(list: Rect) = search.invoke(null, list, nothing, tab, 6) as Boolean
        assertTrue("Browse, Search, Saved: the list starts under the bar", below(Rect(0f, 64f, 960f, 540f)))
        assertFalse("Home: the list starts at the top of the screen", below(Rect(0f, 0f, 960f, 540f)))

        val section = HomeSection.list(listOf(HomeRow("New", listOf(movie("m1")))), emptyList(), grownUp = true)
        fun scene(presentation: HomePresentation, hero: Boolean = false, banner: Boolean = false) =
            HomeFocus.Scene(presentation, section, hasHero = hero, hasBanner = banner)
        assertEquals(HomeFocus.PLAY, scene(HomePresentation.CONTENT, hero = true).belowBar)
        assertEquals(HomeFocus.PLAY, scene(HomePresentation.CONTENT, hero = true, banner = true).belowBar)
        assertEquals(HomeFocus.BANNER, scene(HomePresentation.CONTENT, banner = true).belowBar)
        assertEquals(HomeFocus.card(section.single().key, "m1"), scene(HomePresentation.CONTENT).belowBar)
        assertEquals(HomeFocus.TRY_AGAIN, scene(HomePresentation.UNREACHABLE).belowBar)
        assertEquals(HomeFocus.TRY_AGAIN, scene(HomePresentation.EMPTY).belowBar)
        assertNull(scene(HomePresentation.LOADING).belowBar)

        val home = HomeMemory()
        assertFalse("nothing there: the key goes on", home.enterFromBar())
        var entered = 0
        home.fromBar = { entered++ }
        assertTrue(home.enterFromBar())
        assertEquals(1, entered)
    }
}
