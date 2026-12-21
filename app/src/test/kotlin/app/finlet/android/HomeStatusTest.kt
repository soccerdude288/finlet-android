package app.finlet.android

import app.finlet.android.TestHarness.Companion.boxSet
import app.finlet.android.TestHarness.Companion.episode
import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.TestHarness.Companion.series
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/** Home's server state, its Collections shelf, and the card menu's actions. */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeStatusTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.harness(api: FakeJellyfinApi = FakeJellyfinApi()) =
        TestHarness(api, testScheduler, temp.newFolder())

    private fun AppViewModel.ids(): List<String> = rows.value.flatMap { row -> row.items.map { it.id } }

    // The server's answer

    @Test fun homeKnowsWhetherTheServerAnswered() = runTest {
        val api = FakeJellyfinApi().apply { homeOffline = true }
        val h = harness(api)
        val model = h.enter(kid)
        assertNull(model.homeStatus.answered.value)

        model.refreshHome()
        h.settle()
        assertEquals(false, model.homeStatus.answered.value)
        assertTrue(model.error.value!!.startsWith(HomeStatus.LOAD_FAILED))

        api.homeOffline = false
        model.refreshHome()
        h.settle()
        assertEquals(true, model.homeStatus.answered.value)
        assertNull(model.error.value)
    }

    @Test fun anExpiredSignInAsksWhoIsWatchingInsteadOfLookingLikeAnOutage() = runTest {
        val expired = JellyfinException.Http(401)
        val api = FakeJellyfinApi().apply {
            homeFailure = expired
            itemsFailure = expired
            customPrefFailure = expired
        }
        val vault = FakeSecureStore().apply { setToken("stale", "server", kid.id) }
        val h = TestHarness(api, testScheduler, temp.newFolder(), vault = vault)
        val model = h.enter(kid)

        model.refreshHome()
        h.settle()

        assertNull(h.session.profile.value)
        assertTrue(h.session.showProfilePicker.value)
        assertNull(vault.token("server", kid.id))
        assertEquals(kid.id, h.session.expiredProfileId.value)
        assertEquals("Maya needs to sign in again.", h.session.authError.value)
        assertNull(model.error.value)
    }

    @Test fun oneRefusedRequestDoesNotSignAnyoneOut() = runTest {
        val api = FakeJellyfinApi().apply {
            latestItems = listOf(movie("m1"))
            customPrefFailure = JellyfinException.Http(401)
            itemsFailure = JellyfinException.Http(401)
        }
        val h = harness(api)
        val model = h.enter(kid)

        model.refreshHome()
        h.settle()

        assertEquals(kid.id, h.session.profile.value?.id)
        assertEquals(true, model.homeStatus.answered.value)
    }

    @Test fun aRefusalAlreadyAnsweredByAnotherProfileChangesNothing() = runTest {
        val api = FakeJellyfinApi().apply { homeFailure = JellyfinException.Http(401); viewsDelayMillis = 1_000 }
        val h = harness(api)
        val model = h.enter(kid)
        model.refreshHome()
        testScheduler.advanceTimeBy(100)
        h.enter(grownUp)
        api.homeFailure = null
        h.settle()
        assertEquals(grownUp.id, h.session.profile.value?.id)
    }

    @Test fun tryAgainProbesTheServerBeforeRefreshing() = runTest {
        val api = FakeJellyfinApi().apply { latestItems = listOf(movie("m1")) }
        val h = harness(api)
        val model = h.enter(kid)
        h.session.effectiveAddress.value = null
        assertTrue(h.session.offline)

        model.retryHome()
        assertTrue(model.homeStatus.checking.value)
        h.settle()

        assertFalse(h.session.offline)
        assertFalse(model.homeStatus.checking.value)
        assertEquals(listOf("m1"), model.ids())
    }

    @Test fun signingOutForgetsTheAnswer() = runTest {
        val h = harness(FakeJellyfinApi().apply { boxSets = listOf(boxSet("set")) })
        val model = h.enter(grownUp)
        model.refreshHome()
        h.settle()
        assertNotNull(model.homeStatus.answered.value)

        h.session.onSessionCleared()
        assertNull(model.homeStatus.answered.value)
        assertTrue(model.homeStatus.collections.value.isEmpty())
    }

    // Change Server

    @Test fun aKidProvesAParentBeforeChangingServers() = runTest {
        val h = harness()
        val model = h.enter(kid)
        model.changeServerFromHome()
        assertFalse(h.session.showServerSetup.value)
        assertNotNull(h.session.parentProofRequest.value)

        h.session.completeParentProof()
        assertTrue(h.session.showServerSetup.value)
    }

    @Test fun aGrownUpGoesStraightToServerSetup() = runTest {
        val h = harness()
        val model = h.enter(grownUp)
        model.changeServerFromHome()
        assertNull(h.session.parentProofRequest.value)
        assertTrue(h.session.showServerSetup.value)
    }

    // Collections

    private fun withCollections() = FakeJellyfinApi().apply {
        boxSets = listOf(boxSet("pair"), boxSet("single"))
        itemsByParent["pair"] = listOf(movie("a"), movie("b"))
        itemsByParent["single"] = listOf(movie("c"))
    }

    @Test fun collectionsLoadOncePerGrownUp() = runTest {
        val api = withCollections()
        val h = harness(api)
        val model = h.enter(grownUp)
        model.loadHomeCollections()
        assertEquals(listOf("pair"), model.homeStatus.collections.value.map { it.boxSet.id })

        val asked = api.itemsQueries.size
        model.loadHomeCollections()
        assertEquals("the second visit costs nothing", asked, api.itemsQueries.size)
    }

    @Test fun aKidOrAnOfflineHomeNeverAsksForCollections() = runTest {
        val api = withCollections()
        val h = harness(api)
        val model = h.enter(kid)
        val asked = api.itemsQueries.size
        model.loadHomeCollections()
        h.session.profile.value = grownUp
        h.session.effectiveAddress.value = null
        model.loadHomeCollections()
        assertEquals(asked, api.itemsQueries.size)
        assertTrue(model.homeStatus.collections.value.isEmpty())
    }

    @Test fun aProfileSwitchMidFetchShowsNothing() = runTest {
        val api = withCollections()
        val h = harness(api)
        val model = h.enter(grownUp)
        api.itemsHandler = { query ->
            h.session.profile.value = kid
            if (query.parentId == "pair") listOf(movie("a"), movie("b")) else listOf(boxSet("pair"))
        }
        model.loadHomeCollections()
        assertTrue(model.homeStatus.collections.value.isEmpty())
    }

    // Cards

    @Test fun aRemovedCardDoesNotFlashBackFromTheCache() = runTest {
        val api = FakeJellyfinApi().apply { resumeItems = listOf(movie("m1"), movie("m2")) }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.refreshHome()
        h.settle()
        assertEquals(listOf("m1", "m2"), model.ids())

        val painted = mutableListOf<List<String>>()
        val watcher = launch(UnconfinedTestDispatcher(testScheduler)) {
            model.rows.collect { painted += it.flatMap { row -> row.items.map(MediaItem::id) } }
        }
        api.resumeItems = listOf(movie("m2"))
        assertTrue(model.removeFromContinueWatching(movie("m1")))
        h.settle()
        watcher.cancel()

        assertTrue("$painted", painted.drop(1).none { "m1" in it })
        assertEquals(listOf("m2"), model.ids())
    }

    @Test fun rowsOnScreenAreFilteredAgainAtOnceWhenTheCapDrops() = runTest {
        val h = harness(FakeJellyfinApi().apply { latestItems = listOf(movie("g", "TV-Y"), movie("pg", "PG")) })
        val model = h.enter(kid)
        model.refreshHome()
        h.settle()
        assertEquals(listOf("g", "pg"), model.ids())

        h.api.latestItems = emptyList()
        h.api.viewsDelayMillis = 60_000L
        model.setKidRating(kid.id, app.finlet.core.parental.KidRating.TV_Y)
        testScheduler.runCurrent()
        assertEquals(listOf("g"), model.ids())
        h.settle()
    }

    @Test fun goToShowOpensTheSeriesAndNeverABlockedOne() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["ok"] = series("ok", "TV-Y")
            fullItems["no"] = series("no", "TV-MA")
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.prepareForGate(listOf(series("ok", "TV-Y"), series("no", "TV-MA")))

        model.openShow(episode("e2", "no", 1, rating = "TV-Y"))
        model.openShow(episode("e3", "unknown", 1, rating = "TV-Y"))
        assertNull(model.detail.value)

        model.openShow(episode("e1", "ok", 1))
        h.settle()
        assertEquals("ok", model.detail.value?.item?.id)
        assertFalse(model.detail.value!!.unavailable)
    }
}
