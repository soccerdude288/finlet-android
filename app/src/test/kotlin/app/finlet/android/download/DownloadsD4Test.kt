package app.finlet.android.download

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
import app.finlet.android.data.JellyfinApi
import app.finlet.android.playback.TroubleCopy
import app.finlet.android.playback.TroubleKind
import app.finlet.android.seedAnswers
import app.finlet.android.session.SessionStore
import app.finlet.android.ui.saved.SaveChoice
import app.finlet.android.ui.saved.SaveLogic
import app.finlet.core.connection.ServerDiscovery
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
import app.finlet.core.download.GroupDownloadSummary
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.PublicSystemInfo
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import app.finlet.core.playback.ResumeState
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalTime
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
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

/** What the second look at the downloads found, beyond its own tests. */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadsD4Test {
    @get:Rule val temp = TemporaryFolder()

    private val main: TestDispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(main)

    @After fun tearDown() = Dispatchers.resetMain()

    private class FakeTransfer : DownloadTransfer {
        var ready: (DownloadRecord) -> Boolean = { false }
        override fun canRun(record: DownloadRecord) = ready(record)
        override suspend fun plan(record: DownloadRecord) = DownloadPlan(url = "http://x", fileExtension = "mp4", isStatic = true)
        override suspend fun extras(
            record: DownloadRecord, plan: DownloadPlan, folder: File, groupFolder: File?, wantsGroup: Boolean,
        ) = DownloadExtras()
        override suspend fun fetch(request: FetchRequest): FetchResult {
            request.partial.writeText("film")
            return FetchResult(4, 4)
        }
    }

    private val api = FakeJellyfinApi()
    private val state by lazy { temp.newFolder("state") }
    private val mum = JellyfinUser(id = "mum", name = "Mum", hasPassword = true, policy = JellyfinUser.Policy(isAdministrator = true))
    private val ivy = kid.copy(id = "k2", name = "Ivy")

    private class World(val h: TestHarness, val model: AppViewModel, val manager: DownloadManager, val transfer: FakeTransfer) {
        val saved get() = model.downloads
        fun goOffline() { h.session.effectiveAddress.value = null; h.api.baseUrl = null }
        suspend fun visible() = saved.visibleRecords.first().map { it.itemId }.toSet()
        fun record(id: String) = manager.records.value[DownloadKey("server", id)]
    }

    private fun world(
        vararg records: DownloadRecord,
        profile: JellyfinUser = kid,
        seeded: Boolean = true,
        wrap: (JellyfinApi) -> JellyfinApi = { it },
        block: suspend TestScope.(World) -> Unit,
    ) = runTest {
        val root = temp.newFolder()
        val store = DownloadManifestStore(root)
        store.save(records.toList(), emptyList())
        records.filter { it.phase == DownloadPhase.DONE }
            .forEach { File(root, it.folder).apply { mkdirs() }.resolve("video.mp4").writeText("film") }
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
        val transfer = FakeTransfer()
        val manager = DownloadManager(store, root, transfer, scope, { null }, { testScheduler.currentTime })
        manager.start()
        if (seeded) seedAnswers(state, kid, records.toList())
        val h = TestHarness(api, testScheduler, state, downloads = manager)
        val model = AppViewModel(
            session = h.session, client = wrap(api), persistence = h.persistence,
            ioDispatcher = StandardTestDispatcher(testScheduler), downloadManager = manager,
        )
        model.deviceProfileFactory = h.model.deviceProfileFactory
        model.localTimeNow = { LocalTime.NOON }
        model.elapsedNowMs = { 0 }
        // Asked at once about what is saved, and the server has it all unless a test says otherwise.
        api.gridItems = records.map { it.item }
        h.session.users.value = listOf(kid, ivy, grownUp, mum)
        h.enter(profile)
        testScheduler.runCurrent()
        block(World(h, model, manager, transfer))
        scope.cancel()
    }

    private fun done(
        item: MediaItem, phase: DownloadPhase = DownloadPhase.DONE, by: String? = null, groupId: String? = null,
    ) = DownloadRecord(
        serverId = "server", itemId = item.id, phase = phase, item = item, groupId = groupId ?: item.seriesId, folder = "vserver${item.id}-1",
        fileName = "video.mp4".takeIf { phase == DownloadPhase.DONE }, totalBytes = 4, requestedBy = by,
    )

    private val answers = MapSerializer(String.serializer(), Boolean.serializer())

    private fun answersOf(id: String): Map<String, Boolean>? =
        PersistenceStore(state).load(PersistenceKeys.userKey(PersistenceKeys.SAVED_ANSWERS, "server", id), answers)

    // N1, N9, N10

    /** Only the series' own library is closed to the kid; the list gives everything. */
    @Test fun aListNeverOverturnsARefusalNorStandsInForAnAnswer() {
        val e1 = episode("e1", "s1", 1, "TV-Y")
        val refused = mutableSetOf<String>()
        world(
            done(e1), done(movie("m1")),
            wrap = { inner ->
                object : JellyfinApi by inner {
                    override suspend fun item(id: String) = if (id in refused) throw JellyfinException.Http(403) else inner.item(id)
                }
            },
        ) { w ->
            api.itemsHandler = { q -> listOf(e1, series("s1", "TV-Y"), movie("m1")).filter { it.id in q.ids } }
            w.saved.refreshFromServer()
            assertEquals(setOf("e1", "m1"), w.visible())
            refused += "s1"
            w.saved.refreshFromServer()
            assertEquals(setOf("m1"), w.visible())
            w.goOffline()
            assertEquals(setOf("m1"), w.visible())
            w.h.goOnline()
            refused.clear()
            w.saved.refreshFromServer()
            assertEquals("allowed again", setOf("e1", "m1"), w.visible())
        }
    }

    @Test fun onlyA403Or404IsARefusal() {
        for (error in listOf(JellyfinException.Http(500), JellyfinException.Http(401), JellyfinException.Http(503), JellyfinException.Decoding("x"), IOException("x"))) {
            world(
                done(movie("m1")),
                wrap = { inner -> object : JellyfinApi by inner { override suspend fun item(id: String): MediaItem = throw error } },
            ) { w ->
                w.saved.refreshFromServer()
                assertEquals("$error", setOf("m1"), w.visible())
            }
        }
    }

    @Test fun kidsTitlesAreAskedForAFewAtATimeAndNotPastAServerThatIsGone() {
        var running = 0
        var most = 0
        var calls = 0
        world(
            *(1..20).map { done(movie("m$it")) }.toTypedArray(),
            wrap = { inner ->
                object : JellyfinApi by inner {
                    override suspend fun item(id: String): MediaItem {
                        calls++
                        running++
                        most = maxOf(most, running)
                        kotlinx.coroutines.delay(1_000)
                        running--
                        if (calls >= 8) throw IOException("gone")
                        return inner.item(id)
                    }
                }
            },
        ) { w ->
            api.gridItems = (1..20).map { movie("m$it") }
            w.saved.refreshFromServer()
            assertEquals(4, most)
            assertTrue("$calls", calls <= 12)
            assertEquals(20, w.visible().size)
        }
    }

    @Test fun aGrownUpIsStillAskedAboutInOneList() = world(done(movie("m1")), done(movie("m2")), profile = grownUp) { w ->
        api.gridItems = listOf(movie("m1"), movie("m2"))
        api.itemsQueries.clear()
        w.saved.refreshFromServer()
        assertEquals(1, api.itemsQueries.size)
        assertNull("and nothing is kept that would gate them as a kid", answersOf("dad"))
    }

    @Test fun savingAWholeSeriesShowsAKidOnlyWhatTheyWereEachAnswered() = world { w ->
        api.episodesBySeries["s1"] = (1..3).map { episode("e$it", "s1", it, "TV-Y") }
        api.fullItems["s1"] = series("s1", "TV-Y")
        w.saved.requestNow(series("s1", "TV-Y"))
        assertEquals(setOf("e1", "e2", "e3"), w.visible())
        // Listed for a box set, and in a library this kid may not open.
        api.itemsHandler = { q -> if (q.parentId == "c1") listOf(movie("in"), movie("out")) else emptyList() }
        api.fullItems["c1"] = boxSet("c1", "G")
        api.fullItems["in"] = movie("in")
        w.saved.requestNow(boxSet("c1", "G"))
        assertNotNull(w.record("in"))
        assertNull("not even queued", w.record("out"))
        assertFalse("out" in w.visible())
    }

    // N2, N11

    @Test fun theSessionsOwnSignInGoesNowhereElse() = world(profile = grownUp) { w ->
        api.userId = "dad"
        api.accessToken = "dads"
        val credentials = DownloadCredentials(w.h.session, w.h.vault, PersistenceStore(temp.newFolder()))
        val record = done(movie("m1"), DownloadPhase.QUEUED, by = "dad")
        assertEquals("dads", credentials.of(record)?.token)
        assertNull("another server's", credentials.of(record.copy(serverId = "B")))
        assertNull("another profile's", credentials.of(record.copy(requestedBy = "mum")))
        api.userId = null
        assertNull("half-way between two sign-ins", credentials.of(record))
        api.userId = "dad"
        w.h.session.effectiveAddress.value = null
        assertNull(credentials.of(record))
    }

    @Test fun aWaitingSaveSaysWhoseSignInItWaitsForAndOnlyToThoseWhoMaySeeIt() = world(
        done(movie("g"), DownloadPhase.QUEUED, by = "dad"), done(movie("r", "R"), DownloadPhase.QUEUED, by = "dad"),
        done(movie("orphan"), DownloadPhase.QUEUED, by = null), done(movie("mine"), DownloadPhase.QUEUED, by = kid.id),
    ) { w ->
        w.h.vault.setToken("t", "server", kid.id)
        fun said(id: String) = w.saved.waitingFor(w.record(id)!!)
        assertEquals("Waiting for Dad to sign in", said("g"))
        assertNull("hidden", said("r"))
        assertEquals("Waiting for a grown-up to sign in", said("orphan"))
        assertNull("their own, signed in", said("mine"))
        val layout = w.model.savedShelf.layout.first()
        assertEquals("Waiting for Dad to sign in", layout.saving.first { it.id == "g" }.waitingFor)
        assertNull(layout.saving.first { it.id == "mine" }.waitingFor)
        assertFalse("a kid doesn't take it over", w.saved.canTakeOver(movie("g")))
        w.h.vault.setToken("dads", "server", "dad")
        assertNull("signed in now", said("g"))
    }

    @Test fun anotherGrownUpTakesAWaitingSaveOver() = world(
        done(movie("m1"), DownloadPhase.QUEUED, by = "dad"), profile = mum,
    ) { w ->
        w.transfer.ready = { it.requestedBy == "mum" }
        assertTrue(w.saved.canTakeOver(movie("m1")))
        assertEquals("Waiting for Dad to sign in", w.saved.waitingFor(movie("m1")))
        val none = GroupDownloadSummary()
        assertEquals(
            listOf(SaveChoice.TAKE_OVER, SaveChoice.PAUSE, SaveChoice.STOP),
            SaveLogic.choices(DownloadPhase.QUEUED, false, none, canTakeOver = true),
        )
        w.saved.takeOver(movie("m1"))
        w.h.settle()
        assertEquals(DownloadPhase.DONE, w.record("m1")?.phase)
    }

    @Test fun savingAWholeSeriesTakesOverItsWaitingEpisodes() = world(
        done(episode("e1", "s1", 1, "TV-Y"), DownloadPhase.QUEUED, by = "dad"), profile = mum,
    ) { w ->
        w.transfer.ready = { it.requestedBy == "mum" }
        api.episodesBySeries["s1"] = (1..2).map { episode("e$it", "s1", it, "TV-Y") }
        w.saved.requestNow(series("s1", "TV-Y"))
        w.h.settle()
        assertEquals(listOf(DownloadPhase.DONE, DownloadPhase.DONE), listOf("e1", "e2").map { w.record(it)?.phase })
    }

    @Test fun aDeletedProfilesQueueGoesOnAsTheGrownUpWhoIsInAndNeverAsAKid() = world(
        done(movie("m1"), DownloadPhase.QUEUED, by = "dad"), profile = kid,
    ) { w ->
        api.allUsers = listOf(kid, ivy, mum)
        w.h.session.refreshUsers()
        w.h.settle()
        assertEquals("no one's", null, w.record("m1")?.requestedBy)
        w.h.enter(mum)
        w.h.settle()
        assertEquals("mum", w.record("m1")?.requestedBy)
    }

    @Test fun aProfileWithNoAnswerAboutItKeepsItsQueue() = world(
        done(movie("m1"), DownloadPhase.QUEUED, by = "dad"), profile = mum,
    ) { w ->
        // The server hides its users and won't list them: nothing is known.
        w.h.session.refreshUsers()
        w.h.settle()
        assertEquals("dad", w.record("m1")?.requestedBy)
    }

    // N5, N7

    private val film = movie("m1").copy(runTimeTicks = JellyfinTicks.ticks(1000.0))

    private fun elsewhere(played: Boolean, position: Double = 60.0, last: String = "2026-11-02T00:00:00Z") = film.copy(
        userData = UserItemData(played = played, playbackPositionTicks = JellyfinTicks.ticks(position), lastPlayedDate = last),
    )

    private val finishedFirst = ResumeState(990.0, 1000.0, Instant.parse("2026-11-01T00:00:00Z").toEpochMilli())

    @Test fun aFinishToldLateLeavesTheServersOwnPositionWhereItWas() = world(done(film)) { w ->
        w.goOffline()
        w.model.pendingProgressSync = mapOf("m1" to finishedFirst)
        api.fullItems["m1"] = elsewhere(played = false)
        w.h.goOnline()
        w.model.refreshHomeNow()
        w.h.settle()
        assertEquals(listOf("m1" to true), api.markPlayedCalls)
        assertEquals("not where this TV stopped", listOf("m1" to 60.0), api.reportStoppedCalls)
        assertTrue(w.model.pendingProgressSync.isEmpty())
    }

    @Test fun aPositionThatCouldNotBePutBackStaysQueued() = world(done(film)) { w ->
        w.goOffline()
        w.model.pendingProgressSync = mapOf("m1" to finishedFirst)
        api.fullItems["m1"] = elsewhere(played = false)
        api.reportFailure = true
        w.h.goOnline()
        w.model.refreshHomeNow()
        w.h.settle()
        val waiting = w.model.pendingProgressSync.getValue("m1")
        assertEquals(60.0, waiting.positionSeconds, 0.0)
        assertFalse("the mark was taken", waiting.isFinished)
        api.reportFailure = false
        api.fullItems["m1"] = elsewhere(played = true, position = 0.0)
        w.model.refreshHomeNow()
        w.h.settle()
        assertEquals(listOf("m1" to 60.0), api.reportStoppedCalls)
        assertEquals("once", 1, api.markPlayedCalls.size)
    }

    @Test fun aFinishTheServerShowsIsNotToldTwice() = world(done(film)) { w ->
        w.goOffline()
        w.model.pendingProgressSync = mapOf("m1" to finishedFirst)
        api.fullItems["m1"] = elsewhere(played = true)
        w.h.goOnline()
        w.model.refreshHomeNow()
        w.h.settle()
        assertTrue(api.markPlayedCalls.isEmpty() && api.reportStoppedCalls.isEmpty())
        assertTrue(w.model.pendingProgressSync.isEmpty())
    }

    /** A TV whose clock is a year behind, or ahead: what it stamps is the server's time. */
    @Test fun aWrongClockOnTheTvDecidesNothing() {
        for (server in listOf("2025-11-10T00:00:00Z", "2027-11-10T00:00:00Z")) world(done(film)) { w ->
            api.markPlayedCalls.clear()
            api.reportStoppedCalls.clear()
            val now = Instant.parse(server)
            api.serverNow = { now.toEpochMilli() }
            // Started on the iPad an hour before it was played here, or an hour after.
            w.goOffline()
            w.model.reportPlaybackStopped(film, 500.0, 1000.0, null)
            api.fullItems["m1"] = elsewhere(played = false, last = now.minusSeconds(3_600).toString())
            w.h.goOnline()
            w.model.refreshHomeNow()
            w.h.settle()
            assertEquals("ours is newer", listOf("m1" to 500.0), api.reportStoppedCalls)
            w.goOffline()
            w.model.reportPlaybackStopped(film, 700.0, 1000.0, null)
            api.fullItems["m1"] = elsewhere(played = false, last = now.plusSeconds(3_600).toString())
            w.h.goOnline()
            w.model.refreshHomeNow()
            w.h.settle()
            assertEquals("theirs is", 1, api.reportStoppedCalls.size)
        }
    }

    @Test fun aPositionIsKeptWithTheDateItWasMadeAfter() = world(done(film)) { w ->
        w.goOffline()
        api.serverNow = { 0 }
        w.model.reportPlaybackProgress(elsewhere(played = false), 500.0, 1000.0, false, null)
        val state = w.model.pendingProgressSync.getValue("m1")
        assertEquals(Instant.parse("2026-11-02T00:00:00Z").toEpochMilli(), state.basedOnEpochMillis)
        // Nothing happened elsewhere, so a clock in 1970 doesn't lose it.
        api.fullItems["m1"] = elsewhere(played = false)
        w.h.goOnline()
        w.model.refreshHomeNow()
        w.h.settle()
        assertEquals(listOf("m1" to 500.0), api.reportStoppedCalls)
    }

    @Test fun theQueueStopsAtTheFirstTitleNothingAnsweredAbout() {
        val asked = mutableListOf<String>()
        world(
            profile = grownUp,
            wrap = { inner ->
                object : JellyfinApi by inner {
                    override suspend fun item(id: String): MediaItem {
                        asked += id
                        if (id == "q3") throw JellyfinException.Http(502)
                        return inner.item(id)
                    }
                }
            },
        ) { w ->
            w.goOffline()
            w.model.pendingProgressSync = (1..9).associate { "q$it" to ResumeState(100.0, 1000.0) }
            w.h.goOnline()
            w.model.refreshHome()
            testScheduler.advanceTimeBy(500)
            assertEquals(listOf("q1", "q2", "q3"), asked.take(3))
            assertFalse("q4" in asked)
            assertEquals((3..9).map { "q$it" }.toSet(), w.model.pendingProgressSync.keys)
        }
    }

    @Test fun aRefusedSignInDoesNotLoseAFinish() = world(done(film)) { w ->
        w.goOffline()
        w.model.pendingProgressSync = mapOf("m1" to finishedFirst)
        api.markPlayedFailure = JellyfinException.Http(401)
        api.fullItems["m1"] = film
        w.h.goOnline()
        w.model.refreshHomeNow()
        w.h.settle()
        assertTrue("m1" in w.model.pendingProgressSync)
    }

    // N6 and the session

    @Test fun whileServersSwitchNothingIsAskedWithTheOldToken() = runTest {
        val seen = mutableListOf<String?>()
        val h = TestHarness(api, testScheduler, temp.newFolder(), reachable = { seen += api.accessToken; true })
        h.enter(grownUp)
        api.accessToken = "token-of-A"
        api.publicInfoHandler = { _, _ -> PublicSystemInfo(id = "B", serverName = "B") }
        seen.clear()
        h.session.connect("http://b.test".toHttpUrl())
        assertEquals(listOf(null), seen.distinct())
        assertNull(api.accessToken)
    }

    @Test fun aSwitchThatIsCancelledPutsTheSignInAndTheServerBack() = runTest {
        val h = TestHarness(api, testScheduler, temp.newFolder())
        h.enter(grownUp)
        api.accessToken = "token-of-A"
        api.userId = "dad"
        val a = "http://server.test".toHttpUrl()
        api.baseUrl = a
        val stuck = CompletableDeferred<Unit>()
        val slow = object : JellyfinApi by api {
            override suspend fun publicInfo(url: HttpUrl, timeoutMillis: Long) = PublicSystemInfo(id = "B", serverName = "B")
            override suspend fun publicUsers(): List<JellyfinUser> {
                stuck.complete(Unit)
                awaitCancellation()
            }
        }
        val session = SessionStore(
            client = slow, vault = FakeSecureStore(), persistence = PersistenceStore(temp.newFolder()), prober = { _, _ -> true },
            discovery = ServerDiscovery(), scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
        )
        session.servers.value = h.session.servers.value
        session.activeServerId.value = "server"
        session.effectiveAddress.value = h.session.effectiveAddress.value
        session.profile.value = grownUp
        val connecting = launch { session.connect("http://b.test".toHttpUrl()) }
        stuck.await()
        assertNull(api.accessToken)
        connecting.cancel()
        testScheduler.advanceUntilIdle()
        assertEquals("server" to a, session.activeServerId.value to api.baseUrl)
        assertEquals("token-of-A", api.accessToken)
        assertEquals("dad", session.profile.value?.id)
    }

    /** Whoever looks in between sees nobody's sign-in, never one profile's with another's name. */
    @Test fun aSignInIsNeverSeenWithAnotherProfile() = runTest {
        val seen = mutableListOf<Triple<String?, String?, String?>>()
        var session: SessionStore? = null
        val spying = object : JellyfinApi by api {
            override var accessToken: String? = "t1"
                set(value) { field = value; look() }
            override var userId: String? = "k1"
                set(value) { field = value; look() }
            private fun look() { seen += Triple(session?.profile?.value?.id, userId, accessToken) }
        }
        val vault = FakeSecureStore().apply { setToken("t2", "server", "k2") }
        session = SessionStore(
            client = spying, vault = vault, persistence = PersistenceStore(temp.newFolder()), prober = { _, _ -> true },
            discovery = ServerDiscovery(), scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
        )
        session.activeServerId.value = "server"
        session.profile.value = kid
        session.selectProfileWithStoredToken(ivy)
        val right = setOf("k1" to "t1", "k2" to "t2")
        assertTrue("$seen", seen.all { (profile, user, token) ->
            (user == null || user == profile) && (token == null || profile to token in right)
        })
        assertEquals(Triple("k2", "k2", "t2"), seen.last())
    }

    @Test fun whatASignInStartsRunsOnMainWhereverItCameFrom() = runTest(main) {
        val threads = mutableListOf<Any?>()
        val watching = object : JellyfinApi by api {
            override suspend fun resumeItems(): List<MediaItem> {
                threads += currentCoroutineContext()[ContinuationInterceptor]
                return emptyList()
            }
        }
        val elsewhere = StandardTestDispatcher(testScheduler)
        val session = SessionStore(
            client = api, vault = FakeSecureStore().apply { setToken("t", "server", "k1") }, persistence = PersistenceStore(temp.newFolder()),
            prober = { _, _ -> true }, discovery = ServerDiscovery(), scope = CoroutineScope(elsewhere),
        )
        AppViewModel(
            session = session, client = watching, persistence = PersistenceStore(temp.newFolder()), ioDispatcher = elsewhere,
            downloadManager = AppViewModel.defaultDownloads(),
        )
        session.activeServerId.value = "server"
        testScheduler.advanceUntilIdle()
        CoroutineScope(elsewhere).launch { session.selectProfileWithStoredToken(kid) }
        testScheduler.advanceUntilIdle()
        CoroutineScope(elsewhere).launch { session.onGrownUpChanged() }
        testScheduler.advanceUntilIdle()
        assertTrue("$threads", threads.size >= 2 && threads.none { it === elsewhere })
    }

    @Test fun aDeletedProfileLeavesNothingOfWhatItWatched() = world(profile = mum) { w ->
        val store = w.h.persistence
        val bases = listOf(
            PersistenceKeys.CONTINUE_STATES, PersistenceKeys.PENDING_PROGRESS_SYNC,
            PersistenceKeys.SAVED_WATCH_STATE, PersistenceKeys.SAVED_ANSWERS,
        )
        fun keys(id: String) = bases.map { PersistenceKeys.userKey(it, "server", id) }
        (keys("dad") + keys(kid.id)).forEach { store.save(it, String.serializer(), "x") }
        api.allUsers = listOf(kid, ivy, mum)
        w.h.session.refreshUsers()
        assertTrue(keys("dad").none(store::exists))
        assertTrue("the others' stay", keys(kid.id).all(store::exists))
    }

    // Read off the main thread

    @Test fun whatAKidWasAnsweredIsNotReadWhereItIsAskedFor() = runTest {
        seedAnswers(state, kid, listOf(done(movie("m1"))))
        val reads = ArrayDeque<Runnable>()
        val io = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { reads += block }
        }
        val h = TestHarness(api, testScheduler, temp.newFolder())
        h.enter(kid)
        val answers = SavedAnswers(PersistenceStore(state), h.session, backgroundScope, io)
        val record = done(movie("m1"))
        assertFalse("not yet read: hidden", answers.shows(record))
        testScheduler.runCurrent()
        assertFalse(answers.shows(record))
        val before = answers.revision.value
        while (reads.isNotEmpty()) reads.removeFirst().run()
        testScheduler.runCurrent()
        assertTrue(answers.shows(record))
        assertTrue("and whoever listed it is told", answers.revision.value > before)
        // Dropped while it is being read again: what was read is not kept.
        answers.drop()
        assertFalse(answers.shows(record))
        testScheduler.runCurrent()
        answers.forget()
        while (reads.isNotEmpty()) reads.removeFirst().run()
        testScheduler.runCurrent()
        assertFalse(answers.shows(record))
    }

    // Kids who were never asked

    @Test fun kidsWithASignInHereAreAskedOnceASaveIsDone() = world(profile = grownUp, seeded = false) { w ->
        w.h.vault.setToken("kidtoken", "server", kid.id)
        api.itemsAs["kidtoken"] = mapOf("ok" to movie("ok"), "no" to null)
        w.transfer.ready = { true }
        listOf("ok", "no", "broken").forEach {
            api.fullItems[it] = movie(it)
            w.saved.requestNow(movie(it))
        }
        w.h.settle()
        assertEquals(mapOf("ok" to true, "no" to false), answersOf(kid.id))
        assertNull("nothing under anyone else's", answersOf("dad") ?: answersOf(ivy.id))
        assertEquals(setOf("kidtoken" to "http://server.test/"), api.itemAsCalls.map { it.second to it.third.toString() }.toSet())
        assertTrue("the kid's own token only, so nothing played or marked", api.markPlayedCalls.isEmpty())
        w.h.enter(kid)
        w.goOffline()
        w.h.settle()
        assertEquals(setOf("ok"), w.visible())
        assertFalse("the cap still judges", w.model.isBlocked(movie("ok")))
    }

    @Test fun whatAKidWasAnsweredThemselvesIsNotAskedForThemAgain() = world(
        done(movie("m1")), profile = grownUp, seeded = false,
    ) { w ->
        w.h.vault.setToken("kidtoken", "server", kid.id)
        PersistenceStore(state).save(
            PersistenceKeys.userKey(PersistenceKeys.SAVED_ANSWERS, "server", kid.id), answers, mapOf("m1" to false),
        )
        api.itemsAs["kidtoken"] = mapOf("m1" to movie("m1"))
        api.gridItems = listOf(movie("m1"))
        w.saved.refreshFromServer()
        w.h.settle()
        assertTrue(api.itemAsCalls.isEmpty())
        assertEquals(mapOf("m1" to false), answersOf(kid.id))
    }

    /** They came in while they were being asked about, and have been answered since. */
    @Test fun anAnswerOnTheirBehalfNeverReplacesTheirOwn() = world { w ->
        val store = SavedAnswers(w.h.persistence, w.h.session, backgroundScope, StandardTestDispatcher(testScheduler))
        store.ready()
        store.note(mapOf("m1" to false))
        store.fillIn("server", kid.id, mapOf("m1" to true, "m2" to true))
        assertEquals(listOf(false, true), listOf(store.of("m1"), store.of("m2")))
        store.fillIn("server", ivy.id, mapOf("m1" to true))
        assertEquals("hers alone", false, store.of("m1"))
        assertEquals(mapOf("m1" to true), answersOf(ivy.id))
        assertEquals(mapOf("m1" to false, "m2" to true), answersOf(kid.id))
    }

    @Test fun nobodyIsAskedForWithoutTheirOwnSignInOrOffline() = world(done(movie("m1")), profile = grownUp, seeded = false) { w ->
        api.gridItems = listOf(movie("m1"))
        w.saved.refreshFromServer()
        w.h.settle()
        assertTrue(api.itemAsCalls.isEmpty())
        w.h.vault.setToken("kidtoken", "server", kid.id)
        w.goOffline()
        w.saved.refreshFromServer()
        w.h.settle()
        assertTrue(api.itemAsCalls.isEmpty())
        // The address in use is another server's: the kid's token doesn't go there.
        w.h.goOnline()
        w.h.session.servers.value = emptyList()
        w.saved.refreshFromServer()
        w.h.settle()
        assertTrue(api.itemAsCalls.isEmpty())
    }

    @Test fun aRestrictedTitleAnsweredYesStaysBehindTheCap() = world(profile = grownUp, seeded = false) { w ->
        w.h.vault.setToken("kidtoken", "server", kid.id)
        api.itemsAs["kidtoken"] = mapOf("pg13" to movie("pg13", "PG-13"))
        api.fullItems["pg13"] = movie("pg13", "PG-13")
        w.transfer.ready = { true }
        w.saved.requestNow(movie("pg13", "PG-13"))
        w.h.settle()
        assertEquals(mapOf("pg13" to true), answersOf(kid.id))
        w.h.enter(kid)
        w.goOffline()
        w.h.settle()
        assertTrue(w.visible().isEmpty())
        w.model.play(movie("pg13", "PG-13"))
        w.h.settle()
        assertNull(w.model.playing.value)
    }

    // S9

    @Test fun aFileWithHalfOfItMissingMayBePlayedAsItIs() {
        assertEquals("Watch without sound", TroubleCopy.carryOn(TroubleKind.NO_SOUND))
        assertEquals("Listen without picture", TroubleCopy.carryOn(TroubleKind.NO_PICTURE))
        for (kind in TroubleKind.entries) {
            assertEquals(kind.canCarryOn, TroubleCopy.carryOn(kind) != null)
        }
        fun of(canVideo: Boolean, canAudio: Boolean) =
            TroubleKind.ofTracks(hasVideo = true, canVideo = canVideo, hasAudio = true, canAudio = canAudio)
        assertEquals(TroubleKind.NO_SOUND, of(canVideo = true, canAudio = false))
        assertEquals(TroubleKind.NO_PICTURE, of(canVideo = false, canAudio = true))
        assertEquals("nothing left to carry on with", TroubleKind.FORMAT, of(canVideo = false, canAudio = false))
    }
}
