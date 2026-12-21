package app.finlet.android

import app.finlet.android.TestHarness.Companion.boxSet
import app.finlet.android.TestHarness.Companion.episode
import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.TestHarness.Companion.series
import app.finlet.android.data.FakeWatchNextChannel
import app.finlet.android.data.WatchNextPublisher
import app.finlet.android.library.CollectionLibrary
import app.finlet.android.session.TestParentGate
import app.finlet.android.ui.ShellTab
import app.finlet.android.ui.browseLibraries
import app.finlet.core.jellyfin.AuthenticationResult
import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.PublicSystemInfo
import app.finlet.core.parental.CurfewWindow
import app.finlet.core.parental.KidRating
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import java.io.File
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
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

/** Review R1 (2026-11-23): one block of tests per finding, F1 to F9. */
@OptIn(ExperimentalCoroutinesApi::class)
class ParentalReviewR1Test {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val pinGate = TestParentGate().apply { setPin("server", "1234") }
    private val ratings = MapSerializer(String.serializer(), String.serializer())

    /** What a build from before the policy field left on disk for a capped kid on Jellyfin 12.4. */
    private val unknownKid = kid.copy(policy = null)
    private val liveView = MediaItem(
        id = "lv", name = "Live TV", type = JellyfinItemType.COLLECTION_FOLDER, collectionType = "livetv",
    )

    private fun TestScope.harness(
        api: FakeJellyfinApi = FakeJellyfinApi(),
        gate: app.finlet.android.session.ParentGate = TestParentGate(),
        dir: File = temp.newFolder(),
        vault: FakeSecureStore = FakeSecureStore(),
        reachable: () -> Boolean = { true },
    ) = TestHarness(api, testScheduler, dir, gate, vault, reachable)

    private fun kidApi() = FakeJellyfinApi().apply {
        authResults[kid.name] = AuthenticationResult("kid-token", kid)
        authResults[grownUp.name] = AuthenticationResult("dad-token", grownUp)
        currentUser = kid
    }

    /** True when a fresh request for proof runs at once, with nothing asked. */
    private fun TestHarness.proofWindowOpen(): Boolean {
        var ran = false
        session.requestParentProof("test") { ran = true }
        session.parentProofRequest.value = null
        return ran
    }

    private fun TestHarness.prove() {
        session.requestParentProof("see the viewing report") {}
        session.completeParentProof()
        assertTrue(proofWindowOpen())
    }

    // F1: unlock windows die with the session

    @Test fun f1_provingAKidsLockOpensNothingForTheKid() = runTest {
        val h = harness(kidApi())
        h.goOnline()
        h.session.setProfileLocked(kid.id, true)
        h.model.shellTab.value = ShellTab.SETTINGS
        h.session.selectProfile(kid)
        assertEquals(kid, h.session.pendingKidGateUser.value)

        h.session.proveKidGateAndSelect(kid)
        h.settle()
        assertEquals(kid, h.session.profile.value)
        assertFalse(h.session.settingsUnlocked)
        assertFalse(h.session.settingsAccessGranted)
        assertFalse("no curfew exemption without proof", h.proofWindowOpen())
        assertEquals("a new profile starts on Home", ShellTab.HOME, h.model.shellTab.value)
    }

    @Test fun f1_aGrownUpsProofEndsWithTheirSession() = runTest {
        val ends = mapOf<String, suspend (TestHarness) -> Unit>(
            "lockSettings" to { it.session.lockSettings() },
            "selectProfile" to { it.session.selectProfile(kid) },
            "signIn" to { it.session.signIn(kid.name, "") },
            "switchProfile" to { it.session.switchProfile() },
            "backgrounded" to { it.session.noteBackgrounded() },
            "401" to { it.session.handleAuthFailure() },
            "connect" to { it.session.connect("http://server.test".toHttpUrl()) },
            "sign out" to { it.session.signOut() },
        )
        for ((name, end) in ends) {
            val h = harness(kidApi(), pinGate)
            h.enter(grownUp)
            h.prove()
            end(h)
            h.settle()
            assertFalse("$name must end the proof", h.proofWindowOpen())
            assertFalse("$name must end the unlock", h.session.settingsUnlocked)
        }
    }

    @Test fun f1_aPendingActionDoesNotReachTheNextProfile() = runTest {
        val ends = mapOf<String, suspend (TestHarness) -> Unit>(
            "signIn" to { it.session.signIn(kid.name, "") },
            "switchProfile" to { it.session.switchProfile() },
            "401" to { it.session.handleAuthFailure() },
            "backgrounded" to { it.session.noteBackgrounded() },
        )
        for ((name, end) in ends) {
            val h = harness(kidApi(), pinGate)
            h.enter(grownUp)
            var ran = false
            h.session.requestParentProof("change the parent PIN") { ran = true }
            end(h)
            h.settle()
            assertNull(name, h.session.parentProofRequest.value)
            h.session.completeParentProof()
            assertFalse(name, ran)
        }
    }

    @Test fun f1_theNextProfileNeverRendersTheLastOnesHomeWhileTheServerAnswers() = runTest {
        val api = kidApi().apply { currentUser = grownUp; currentUserDelayMillis = 5_000 }
        val vault = FakeSecureStore().apply { setToken("t", "server", grownUp.id) }
        val h = harness(api, pinGate, vault = vault)
        val model = h.enter(kid)
        model.rows.value = listOf(HomeRow("New", listOf(movie("g"))))
        model.shellTab.value = ShellTab.SETTINGS
        val entry = launch { h.session.selectProfileWithStoredToken(grownUp) }
        testScheduler.runCurrent()
        assertEquals(grownUp.id, h.session.profile.value?.id)
        assertTrue(model.rows.value.isEmpty())
        assertEquals(ShellTab.HOME, model.shellTab.value)
        entry.join()
    }

    @Test fun f1_aCurfewExemptionIsForTheKidItWasGrantedTo() = runTest {
        val h = harness(kidApi())
        val model = h.enter(kid)
        var now = 10_000L
        model.elapsedNowMs = { now }
        model.localTimeNow = { LocalTime.of(22, 0) }
        val window = CurfewWindow(enabled = true, startMinute = 7 * 60, endMinute = 19 * 60)
        val brother = kid.copy(id = "k2", name = "Leo")
        model.setKidCurfew(kid.id, window)
        model.setKidCurfew(brother.id, window)
        model.grantCurfewExemption()
        model.play(movie("m1"))
        h.settle()
        assertEquals("m1", model.playing.value?.item?.id)
        model.exitPlayer()

        h.enter(brother)
        model.play(movie("m1"))
        h.settle()
        assertNull(model.playing.value)
        assertNotNull(model.curfewBlocked.value)
        model.dismissCurfewPanel()

        h.enter(kid)
        h.session.handleAuthFailure()
        h.enter(kid)
        model.play(movie("m1"))
        h.settle()
        assertNull("ends with the session it was granted in", model.playing.value)
    }

    @Test fun f1_theViewingReportClosesWithItsSession() = runTest {
        val h = harness(kidApi())
        val model = h.enter(grownUp)
        model.viewingReport.value = ViewingReport("Dad", emptyList(), emptyList())
        h.session.handleAuthFailure()
        assertNull(model.viewingReport.value)
    }

    // F2: nobody is a grown-up on a missing policy

    private fun TestScope.bootUnknownKid(
        api: FakeJellyfinApi,
        reachable: () -> Boolean = { true },
        gate: TestParentGate = TestParentGate(),
    ): TestHarness {
        val dir = temp.newFolder()
        seedSession(PersistenceStore(dir), unknownKid, rememberGrownUps = true)
        return harness(
            api, gate, dir, FakeSecureStore().apply { setToken("t", "server", kid.id) }, reachable,
        )
    }

    private fun TestHarness.assertNoGrownUpRights(why: String) {
        assertEquals(why, kid.id, session.profile.value?.id)
        assertFalse(why, session.profile.value!!.isGrownUp)
        assertFalse(why, session.settingsAccessGranted)
        assertFalse(why, session.showPinSetup.value)
        assertFalse(why, model.liveTvAllowed(views = listOf(liveView)))
        assertTrue(why, model.isBlocked(movie("pg13", "PG-13")))
        assertTrue(why, model.isBlocked(movie("unrated", null)))
        assertTrue(why, model.isBlocked(MediaItem("c", "Channel", type = JellyfinItemType.TV_CHANNEL)))
    }

    @Test fun f2_anOfflineBootDoesNotMakeAKidAGrownUpWhenTheServerComesBack() = runTest {
        var reachable = false
        val api = FakeJellyfinApi().apply { homeOffline = true }
        val h = bootUnknownKid(api, { reachable })
        // Before the assertion: a failed test is drained to idle, and recovery
        // never idles while the server is away.
        reachable = true
        h.assertNoGrownUpRights("offline, not known")

        api.homeOffline = false
        api.currentUser = kid
        api.views = listOf(liveView)
        api.latestItems = listOf(movie("pg13", "PG-13"), movie("g", "G"))
        h.session.networkBecameReachable()
        h.settle()
        h.assertNoGrownUpRights("back online")
        assertEquals(kid, h.session.profile.value)
        assertEquals(listOf("g"), h.model.rows.value.flatMap { it.items }.map { it.id })
    }

    @Test fun f2_backOnlineAsksWhoThisIsBeforeHomeLoads() = runTest {
        var reachable = false
        val api = FakeJellyfinApi()
        // Known uncapped when cached; the server capped the account since.
        val dir = temp.newFolder()
        val uncapped = kid.copy(policy = JellyfinUser.Policy(isAdministrator = false))
        seedSession(PersistenceStore(dir), uncapped, rememberGrownUps = true)
        val h = harness(
            api, dir = dir, vault = FakeSecureStore().apply { setToken("t", "server", kid.id) },
            reachable = { reachable },
        )
        assertTrue("an offline grown-up with a confirmed record gets in", h.session.profile.value!!.isGrownUp)

        reachable = true
        api.currentUser = kid
        api.latestItems = listOf(movie("pg13", "PG-13"), movie("g", "G"))
        h.session.networkBecameReachable()
        h.settle()
        assertEquals(kid, h.session.profile.value)
        assertEquals(listOf("g"), h.model.rows.value.flatMap { it.items }.map { it.id })
    }

    @Test fun f2_aReachableServerThatWontSayLeavesTheProfileAKid() = runTest {
        val api = FakeJellyfinApi().apply { latestItems = listOf(movie("pg13", "PG-13"), movie("g", "G")) }
        val h = bootUnknownKid(api)
        h.assertNoGrownUpRights("no answer")
        assertEquals(listOf("g"), h.model.rows.value.flatMap { it.items }.map { it.id })
        // Not even the user list, whose records carry no policy, decides it.
        api.publicUsers = listOf(unknownKid)
        h.session.refreshUsers()
        h.assertNoGrownUpRights("a bare record is no answer")
    }

    @Test fun f2_restoreShowsNoGrownUpBeforeTheFirstProbe() = runTest {
        val h = bootUnknownKid(FakeJellyfinApi().apply { currentUser = kid })
        h.session.profile.value = null
        seedSession(h.persistence, unknownKid, rememberGrownUps = true)
        h.session.restore()
        h.assertNoGrownUpRights("at restore")
    }

    @Test fun f2_noPinSetupBeforeTheServerSaidWhoThisIs() = runTest {
        val vault = FakeSecureStore().apply { setToken("t", "server", kid.id) }
        val silent = harness(FakeJellyfinApi(), vault = vault).also { it.goOnline() }
        silent.session.selectProfileWithStoredToken(unknownKid)
        silent.settle()
        silent.assertNoGrownUpRights("no answer")

        val slow = harness(
            FakeJellyfinApi().apply { currentUser = kid; currentUserDelayMillis = 1_000 }, vault = vault,
        ).also { it.goOnline() }
        val entry = launch { slow.session.selectProfileWithStoredToken(unknownKid) }
        testScheduler.runCurrent()
        slow.assertNoGrownUpRights("answer on its way")
        entry.join()
        slow.assertNoGrownUpRights("answered")
    }

    @Test fun f2_anOldServerThatSendsNoPolicyStillHasGrownUps() = runTest {
        val old = JellyfinUser("d1", "Dad", hasPassword = true)
        val dir = temp.newFolder()
        seedSession(PersistenceStore(dir), old, rememberGrownUps = true)
        val api = FakeJellyfinApi().apply {
            currentUser = old
            latestItems = listOf(movie("r", "R"))
        }
        val vault = FakeSecureStore().apply { setToken("t", "server", old.id) }
        val h = harness(api, dir = dir, vault = vault)
        assertTrue(h.session.profile.value!!.isGrownUp)
        assertTrue(h.session.settingsAccessGranted)
        assertEquals(listOf("r"), h.model.rows.value.flatMap { it.items }.map { it.id })

        // Through the picker, the same, and the PIN is offered after the answer.
        h.session.signOut()
        vault.setToken("t", "server", old.id)
        h.session.selectProfileWithStoredToken(old)
        assertTrue(h.session.profile.value!!.isGrownUp)
        assertTrue(h.session.showPinSetup.value)
    }

    @Test fun f2_anUnansweredGrownUpIsAskedAboutAgainAndComesBack() = runTest {
        val api = FakeJellyfinApi()
        val vault = FakeSecureStore().apply { setToken("t", "server", grownUp.id) }
        val h = harness(api, vault = vault).also { it.goOnline() }
        val entry = async { h.session.selectProfileWithStoredToken(grownUp.copy(policy = null)) }
        testScheduler.runCurrent()
        assertTrue(entry.await())
        assertFalse(h.session.profile.value!!.isGrownUp)
        api.currentUser = grownUp
        h.settle()
        assertEquals(grownUp, h.session.profile.value)
    }

    @Test fun f2_liveTvNeedsAKnownPolicy() = runTest {
        val h = harness()
        val model = h.enter(JellyfinUser("x", "X", hasPassword = true))
        assertFalse(model.liveTvAllowed(views = listOf(liveView)))
        assertTrue(model.isBlocked(MediaItem("c", "Channel", type = JellyfinItemType.TV_CHANNEL)))
        h.enter(grownUp)
        assertTrue(model.liveTvAllowed(views = listOf(liveView)))
        h.enter(grownUp.copy(policy = JellyfinUser.Policy(isAdministrator = false)))
        assertTrue(model.liveTvAllowed(views = listOf(liveView)))
    }

    // F3: a persisted series rating is checked before it counts

    private fun PersistenceStore.seedSeriesRatings(vararg rating: Pair<String, String>) =
        save("${PersistenceKeys.SERIES_RATINGS}.server", ratings, mapOf(*rating))

    private fun FakeJellyfinApi.seriesLookups() =
        itemsQueries.filter { it.ids.isNotEmpty() && it.parentId == null }.map { it.ids }

    @Test fun f3_aSeriesReRatedOnTheServerIsJudgedByItsNewRating() = runTest {
        for (now in listOf(series("s1", "TV-14"), series("s1", null), null)) {
            val api = FakeJellyfinApi().apply { if (now != null) fullItems["s1"] = now }
            val h = harness(api)
            h.persistence.seedSeriesRatings("s1" to "TV-Y")
            val model = h.enter(kid)
            val e = episode("e1", "s1", 1)
            assertTrue("not trusted yet", model.isBlocked(e))
            model.prepareForGate(listOf(e))
            model.prepareForGate(listOf(e))
            assertTrue("${now?.officialRating}", model.isBlocked(e))
            assertEquals("asked once", listOf(listOf("s1")), api.seriesLookups())
            model.play(e)
            h.settle()
            assertNull(model.playing.value)
        }
    }

    @Test fun f3_eachSeriesIsCheckedOncePerSessionInOneBatch() = runTest {
        val api = FakeJellyfinApi().apply {
            for (n in 1..60) fullItems["s$n"] = series("s$n", "TV-Y")
        }
        val h = harness(api)
        h.persistence.seedSeriesRatings(*(1..60).map { "s$it" to "TV-Y" }.toTypedArray())
        val model = h.enter(kid)
        val episodes = (1..60).map { episode("e$it", "s$it", 1) }
        model.prepareForGate(episodes)
        model.prepareForGate(episodes.reversed())
        assertEquals(60, model.visibleItems(episodes).size)
        assertEquals(listOf(50, 10), api.seriesLookups().map { it.size })

        model.gate.resetSession()
        assertTrue("the next session asks for itself", model.isBlocked(episodes[0]))
        model.prepareForGate(episodes.take(1))
        assertFalse(model.isBlocked(episodes[0]))
        assertEquals(3, api.seriesLookups().size)
    }

    @Test fun f3_offlineThePersistedRatingStillDecides() = runTest {
        val h = harness()
        h.persistence.seedSeriesRatings("s1" to "TV-Y", "s2" to "TV-14")
        val model = h.enter(kid)
        h.session.effectiveAddress.value = null
        val both = listOf(episode("e1", "s1", 1), episode("e2", "s2", 1))
        model.prepareForGate(both)
        assertEquals(listOf("e1"), model.visibleItems(both).map { it.id })
    }

    @Test fun signingOutForgetsRecentSearchesAndGridChoices() = runTest {
        val h = harness()
        h.enter(grownUp)
        val keys = listOf(PersistenceKeys.RECENT_SEARCHES, PersistenceKeys.GRID_ARRANGEMENTS)
            .map { PersistenceKeys.userKey(it, "server", grownUp.id) }
        keys.forEach { h.persistence.save(it, String.serializer(), "x") }
        h.session.signOut()
        keys.forEach { assertNull(h.persistence.load(it, String.serializer())) }
    }

    @Test fun f3_signingOutForgetsTheRatings() = runTest {
        val h = harness()
        val model = h.enter(kid)
        model.prepareForGate(listOf(series("s1", "TV-Y")))
        assertFalse(model.isBlocked(episode("e1", "s1", 1)))
        h.session.signOut()
        val key = "${PersistenceKeys.SERIES_RATINGS}.server"
        assertNull(h.persistence.load(key, ratings))
        h.enter(kid)
        model.prepareForGate(listOf(series("s2", "TV-Y")))
        assertEquals(mapOf("s2" to "TV-Y"), h.persistence.load(key, ratings))
        h.session.effectiveAddress.value = null
        assertTrue(model.isBlocked(episode("e1", "s1", 1)))
    }

    /** A card painted from disk says what its rating was, not what it is. */
    @Test fun f3_aCachedCardIsNoEvidenceOfItsRating() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["s1"] = series("s1", "TV-14")
            episodesBySeries["s1"] = listOf(episode("e1", "s1", 1))
            homeOffline = true
            itemsFailure = IllegalStateException("down")
        }
        val h = harness(api)
        val model = h.enter(kid)
        h.persistence.save(
            PersistenceKeys.userKey(PersistenceKeys.CACHED_HOME_ROWS, "server", kid.id),
            ListSerializer(HomeRow.serializer()),
            listOf(HomeRow("New", listOf(series("s1", "TV-Y")))),
        )
        model.refreshHome()
        h.settle()
        val card = model.rows.value.single().items.single()

        api.itemsFailure = null
        model.play(card)
        h.settle()
        assertNull("its episodes are TV-14 now", model.playing.value)
    }

    @Test fun f3_cachedEpisodesPaintOnceTheirSeriesIsChecked() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["s1"] = series("s1", "TV-Y")
            homeOffline = true
        }
        val h = harness(api)
        val model = h.enter(kid)
        h.persistence.save(
            PersistenceKeys.userKey(PersistenceKeys.CACHED_HOME_ROWS, "server", kid.id),
            ListSerializer(HomeRow.serializer()),
            listOf(HomeRow("Keep Watching", listOf(episode("e1", "s1", 1)), HomeRowKind.KEEP_WATCHING)),
        )
        api.itemsHandler = { q -> if (q.ids == listOf("s1")) listOf(series("s1", "TV-Y")) else error("down") }
        model.refreshHome()
        h.settle()
        assertEquals(listOf("e1"), model.rows.value.flatMap { it.items }.map { it.id })
    }

    /** The same hole one type over: a stale card in hand must not play. */
    @Test fun f3_aTitleReRatedSinceItsCardWasDrawnDoesNotPlay() = runTest {
        val api = FakeJellyfinApi().apply { fullItems["m1"] = movie("m1", "R") }
        val h = harness(api)
        val model = h.enter(kid)
        model.play(movie("m1", "G"))
        h.settle()
        assertNull(model.playing.value)
        assertNotNull(model.error.value)
    }

    // F4: nothing of a title before the gate passed it

    @Test fun f4_aBlockedSeedGivesDetailNoItemToDraw() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["r"] = movie("r", "R")
            itemDelayMillis["r"] = 1_000
            themeMediaById["r"] = listOf(MediaItem("song", "Theme", type = JellyfinItemType.UNKNOWN))
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.openDetail(movie("r", "R"))
        testScheduler.runCurrent()
        assertNotNull(model.detail.value)
        assertNull("an id is enough to load its poster", model.detail.value?.item)
        assertFalse(model.detail.value!!.unavailable)
        h.settle()
        assertTrue(model.detail.value!!.unavailable)
        assertNull(model.themeSongUrl.value)
    }

    @Test fun f4_openingById_waitsForTheGateBeforeArtAndMusic() = runTest {
        val theme = listOf(MediaItem("song", "Theme", type = JellyfinItemType.UNKNOWN))
        val api = FakeJellyfinApi().apply {
            fullItems["r"] = movie("r", "R")
            fullItems["g"] = movie("g", "G")
            itemDelayMillis["r"] = 1_000
            themeMediaById["r"] = theme
            themeMediaById["g"] = theme
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.openDetailById("r")
        testScheduler.advanceTimeBy(500)
        assertNotNull(model.detail.value)
        assertNull(model.detail.value?.item)
        assertNull("no theme song for a title nobody judged", model.themeSongUrl.value)
        h.settle()
        assertTrue(model.detail.value!!.unavailable)
        assertNull(model.themeSongUrl.value)
        model.closeDetail()

        model.openDetailById("g")
        h.settle()
        assertEquals("g", model.detail.value?.item?.id)
        assertNotNull("an allowed title gets its music", model.themeSongUrl.value)
    }

    // F5: PIN setup and proof belong to the session that raised them

    private suspend fun TestHarness.signInDadWithoutAPin() {
        goOnline()
        session.signIn(grownUp.name, "pw")
        settle()
        assertTrue(session.showPinSetup.value)
        session.requestParentProof("x") {}
    }

    @Test fun f5_pinSetupDoesNotOutliveTheSessionThatOfferedIt() = runTest {
        val ends = mapOf<String, (TestHarness) -> Unit>(
            "age-out" to {
                it.session.noteBackgrounded(now = 1)
                it.session.noteForegrounded(now = 2 + it.session.grownUpBackgroundGraceMillis)
            },
            "401" to { it.session.handleAuthFailure() },
            "picker" to { it.session.switchProfile() },
            "sign out" to { it.session.signOut() },
        )
        for ((name, end) in ends) {
            val gate = TestParentGate()
            val h = harness(kidApi(), gate)
            h.signInDadWithoutAPin()
            end(h)
            h.settle()
            assertFalse(name, h.session.showPinSetup.value)
            assertNull(name, h.session.parentProofRequest.value)
            if (name != "picker") assertFalse(name, h.session.completePinSetup("1234"))
            if (name != "picker") assertFalse("$name: no PIN was set", gate.pinIsSet("server"))
        }
    }

    @Test fun f5_aReturningGrownUpIsOfferedThePinAgain() = runTest {
        val h = harness(kidApi())
        h.signInDadWithoutAPin()
        h.session.noteBackgrounded(now = 1)
        h.session.noteForegrounded(now = 2 + h.session.grownUpBackgroundGraceMillis)
        h.session.submitPassword("pw")
        h.settle()
        assertTrue(h.session.showPinSetup.value)
    }

    @Test fun f5_onlyAGrownUpSetsTheParentPin() = runTest {
        val gate = TestParentGate()
        val h = harness(kidApi(), gate)
        h.enter(kid)
        h.session.openSettingsGate()
        h.session.beginPinSetup()
        assertFalse(h.session.showPinSetup.value)
        assertFalse(h.session.completePinSetup("1234"))
        assertFalse(gate.pinIsSet("server"))
        h.enter(grownUp)
        h.session.beginPinSetup()
        assertTrue(h.session.completePinSetup("1234"))
        assertTrue(gate.pinIsSet("server"))
    }

    /** "Forgot PIN" ends in a password; a stored token or another profile must not finish it. */
    @Test fun f5_anAbandonedForgotPinNeverClearsThePin() = runTest {
        val vault = FakeSecureStore().apply { setToken("t", "server", grownUp.id) }
        val api = kidApi().apply { currentUser = grownUp }
        val gate = TestParentGate().apply { setPin("server", "1234") }
        val h = harness(api, gate, vault = vault).also { it.goOnline() }
        h.session.selectProfile(grownUp)
        h.session.forgotParentPin()
        h.session.selectProfileWithStoredToken(grownUp)
        h.settle()
        assertTrue(gate.pinIsSet("server"))

        h.session.switchProfile()
        h.session.profile.value = null
        h.session.selectProfile(grownUp)
        h.session.forgotParentPin()
        h.session.signIn(kid.name, "")
        h.session.signIn(grownUp.name, "pw")
        h.settle()
        assertTrue(gate.pinIsSet("server"))
    }

    // F6: an answer for the last profile never lands in the next one

    @Test fun f6_membersFetchedBeforeTheSwitchAreNotCachedAfterIt() = runTest {
        val api = FakeJellyfinApi().apply {
            itemsByParent["b1"] = listOf(movie("hidden-from-kid"))
        }
        var slow = true
        val plain = api.itemsByParent
        api.itemsHandler = { q ->
            val answer = plain[q.parentId].orEmpty()
            if (slow) delay(1_000)
            answer
        }
        val library = CollectionLibrary(api)
        val old = launch { library.members(boxSet("b1")) }
        testScheduler.runCurrent()
        library.clear()
        old.join()

        slow = false
        plain["b1"] = emptyList()
        assertEquals(emptyList<MediaItem>(), library.members(boxSet("b1")))
    }

    @Test fun f6_aBoxSetJudgedForOneKidIsNotFiledUnderTheNext() = runTest {
        val api = FakeJellyfinApi()
        api.itemsHandler = { q -> delay(1_000); if (q.parentId == "b1") listOf(movie("g")) else emptyList() }
        val h = harness(api)
        val model = h.enter(kid)
        val old = launch { model.prepareForGate(listOf(boxSet("b1"))) }
        testScheduler.runCurrent()
        h.enter(kid.copy(id = "k2"))
        model.gate.resetSession()
        old.join()
        assertTrue(model.isBlocked(boxSet("b1")))
    }

    @Test fun f6_aSeriesLookupForOneProfileIsNotFiledUnderTheNext() = runTest {
        val api = FakeJellyfinApi()
        api.itemsHandler = { delay(1_000); emptyList() }
        val h = harness(api)
        val model = h.enter(kid)
        val old = launch { model.prepareForGate(listOf(episode("e1", "s1", 1))) }
        testScheduler.runCurrent()
        val brother = kid.copy(id = "k2")
        h.enter(brother)
        model.gate.resetSession()
        old.join()
        // The first kid's miss says nothing about the second.
        api.itemsHandler = { q -> if (q.ids == listOf("s1")) listOf(series("s1", "TV-Y")) else emptyList() }
        model.prepareForGate(listOf(episode("e1", "s1", 1)))
        assertFalse(model.isBlocked(episode("e1", "s1", 1)))
    }

    @Test fun f6_aFranchiseIndexBuiltAcrossASwitchIsDropped() = runTest {
        val api = FakeJellyfinApi()
        var slow = true
        api.itemsHandler = { q ->
            if (slow) delay(1_000)
            if (q.parentId == "b1") listOf(movie("m1"), movie("secret")) else listOf(boxSet("b1", "G"))
        }
        val h = harness(api)
        val model = h.enter(kid)
        val old = async { model.collectionIndex.get(api, "server|k1") }
        // The box sets answered; their members are on the way.
        testScheduler.advanceTimeBy(1_500)
        model.collectionIndex.clear()
        model.collections.clear()
        assertTrue(old.await().isEmpty())
        slow = false
        api.itemsHandler = { q: ItemQuery -> if (q.parentId != null) listOf(movie("m1")) else listOf(boxSet("b1", "G")) }
        val fresh = model.collectionIndex.get(api, "server|k1")
        assertEquals(listOf("m1"), fresh["m1"]!!.single().members.map { it.id })
    }

    @Test fun f6_aDeepLinkOpenedByOneProfileDoesNotOpenForTheNext() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["m1"] = movie("m1", "G")
            itemDelayMillis["m1"] = 1_000
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.openDeepLink("finlet://play/m1")
        testScheduler.advanceTimeBy(500)
        h.enter(kid)
        h.settle()
        assertNull(model.detail.value)
        assertNull(model.playing.value)
    }

    // F7: changing servers ends the old session everywhere

    @Test fun f7_changingServersClearsEverythingOfTheOldOne() = runTest {
        val api = kidApi().apply {
            publicInfoHandler = { _, _ -> PublicSystemInfo(id = "server2", serverName = "Other") }
        }
        val h = harness(api)
        val channel = FakeWatchNextChannel()
        h.model.watchNext = WatchNextPublisher(channel)
        val model = h.enter(grownUp)
        model.rows.value = listOf(HomeRow("New", listOf(movie("a"))))
        model.searchResults.value = listOf(movie("a"))
        model.openDetail(movie("a"))
        h.session.showPinSetup.value = true
        model.openDeepLinkNow("finlet://item/a")
        assertNotNull(model.pendingDeepLink)
        h.session.showPinSetup.value = false

        assertTrue(h.session.connect("http://other.test".toHttpUrl()))
        assertNull(h.session.profile.value)
        assertTrue(channel.clearCount > 0)
        assertNull(model.pendingDeepLink)
        assertTrue(model.rows.value.isEmpty())
        assertTrue(model.searchResults.value.isEmpty())
        assertNull(model.detail.value)
        assertEquals("the old token never lists the new server's users", 0, api.allUsersCalls)
    }

    @Test fun f7_reconnectingToTheSameServerKeepsTheSession() = runTest {
        val h = harness(kidApi())
        val model = h.enter(kid)
        model.rows.value = listOf(HomeRow("New", listOf(movie("a"))))
        assertTrue(h.session.connect("http://server.test".toHttpUrl()))
        assertEquals(kid, h.session.profile.value)
        assertEquals(1, model.rows.value.size)
    }

    // F8: a lower cap applies at once

    @Test fun f8_loweringTheCapEmptiesSearchAndHome() = runTest {
        val h = harness(FakeJellyfinApi().apply { homeOffline = true; itemsFailure = IllegalStateException("down") })
        val model = h.enter(kid)
        model.searchQuery.value = "m"
        model.searchResults.value = listOf(movie("pg", "PG"), movie("y", "TV-Y"))
        model.rows.value = listOf(
            HomeRow("New", listOf(movie("pg", "PG"), movie("y", "TV-Y"))),
            HomeRow("Old", listOf(movie("pg2", "PG"))),
        )
        model.playlists.value = listOf(MediaItem("p", "PG night", type = JellyfinItemType.PLAYLIST))
        model.setKidRating(kid.id, KidRating.TV_Y)
        assertEquals(listOf("y"), model.searchResults.value.map { it.id })
        assertEquals(listOf("y"), model.rows.value.flatMap { it.items }.map { it.id })
        assertTrue("a playlist's name is judged by its members", model.playlists.value.isEmpty())
    }

    @Test fun f8_loweringAnyKidsCapTakesTheShelfDownEvenOffline() = runTest {
        val h = harness()
        val channel = FakeWatchNextChannel()
        h.model.watchNext = WatchNextPublisher(channel)
        val model = h.enter(grownUp)
        model.rows.value = listOf(HomeRow("Recently Added", listOf(movie("pg", "PG")), HomeRowKind.RECENTLY_ADDED))
        model.updateWatchNext()
        assertNotNull(channel.lastSnapshot)
        h.session.effectiveAddress.value = null
        model.setKidRating("k1", KidRating.TV_Y)
        assertNull(channel.lastSnapshot)

        val clears = channel.clearCount
        model.setKidRating("k1", KidRating.PG)
        assertEquals("raising it leaves the shelf alone", clears, channel.clearCount)
    }

    // F9

    @Test fun f9a_aPlaylistRatedAboveTheCapIsHidden() = runTest {
        val api = FakeJellyfinApi().apply {
            playlistItems = listOf(
                MediaItem("p1", "R night", type = JellyfinItemType.PLAYLIST, officialRating = "R"),
                MediaItem("p2", "Cartoons", type = JellyfinItemType.PLAYLIST),
            )
            itemsByParent["p1"] = listOf(movie("g"))
            itemsByParent["p2"] = listOf(movie("g"))
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.refreshHome()
        h.settle()
        assertEquals(listOf("p2"), model.playlists.value.map { it.id })
    }

    @Test fun f9c_liveTvIsNeverALibraryTile() {
        assertEquals(emptyList<MediaItem>(), browseLibraries(listOf(liveView)))
        val other = liveView.copy(id = "x", collectionType = null)
        assertEquals(listOf(other), browseLibraries(listOf(liveView, other)))
    }

    @Test fun f9d_noFranchiseWorkForABlockedTitle() = runTest {
        val api = FakeJellyfinApi().apply { boxSets = listOf(boxSet("b1", "G")) }
        val h = harness(api)
        val model = h.enter(kid)
        api.itemsQueries.clear()
        assertTrue(model.collectionRows(movie("r", "R")).isEmpty())
        assertTrue(api.itemsQueries.isEmpty())
    }

    @Test fun f9e_aBoxSetsDetailTeachesTheGateItsMembers() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["b1"] = boxSet("b1", null)
            itemsByParent["b1"] = listOf(movie("g"), movie("r", "R"))
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.openDetail(boxSet("b1"))
        h.settle()
        assertEquals(listOf("g"), model.detail.value?.members?.map { it.id })
        // Its last visible member is re-rated: a reload must hide the set too.
        api.itemsByParent["b1"] = listOf(movie("g", "R"))
        model.openDetail(boxSet("b1"))
        h.settle()
        assertTrue(model.isBlocked(boxSet("b1")))
    }
}
