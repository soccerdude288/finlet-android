package app.finlet.android.ui.store

import app.finlet.android.FakeJellyfinApi
import app.finlet.android.TestHarness
import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.core.jellyfin.AuthenticationResult
import app.finlet.core.jellyfin.JellyfinException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Review R2: each test says what should happen; a red one is a finding. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewR2StoreDoorTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val shelf = listOf(movie("g", "G"), movie("pg", "PG"), movie("r", "R"))

    private fun api() = FakeJellyfinApi().apply {
        gridItems = shelf
        shelf.forEach { fullItems[it.id] = it }
        authResults[kid.name] = AuthenticationResult("kid-token", kid)
        authResults[grownUp.name] = AuthenticationResult("dad-token", grownUp)
        currentUser = kid
    }

    private fun TestScope.inStore(api: FakeJellyfinApi): TestHarness =
        TestHarness(api, testScheduler, temp.newFolder()).also {
            it.model.videoStore.availability = { StoreAvailability.AVAILABLE }
            it.model.videoStore.background = StandardTestDispatcher(testScheduler)
            it.enter(kid)
            it.model.videoStore.setEnabled(true)
            it.model.videoStore.enter()
            it.settle()
        }

    private fun TestHarness.shelved(): Set<String> =
        (model.videoStore.stock.value as? StoreStock.Ready)?.content?.items?.keys.orEmpty()

    /** A grid is fetched again when it comes back after five minutes or a film (refreshGridIfStale). The store never is. */
    @Test fun aTitleReRatedOnTheServerLeavesTheShelfOnTheWayBackFromItsPage() = runTest {
        val api = api()
        val h = inStore(api)
        assertEquals(setOf("g", "pg"), h.shelved())
        val content = (h.model.videoStore.stock.value as StoreStock.Ready).content
        api.gridItems = listOf(movie("g", "R"), movie("pg", "PG"))
        api.fullItems["g"] = movie("g", "R")
        h.model.videoStore.details(content, "g")
        h.settle()
        assertTrue("the page knows", h.model.detail.value!!.unavailable)
        h.model.closeDetail()
        h.model.videoStore.recheck()
        h.settle()
        assertEquals("the case, its title and its printed back are gone", setOf("pg"), h.shelved())
    }

    /** The server refuses the kid a title outright when Play asks. */
    @Test fun aTitleTheServerRefusesLeavesTheShelf() = runTest {
        val api = api()
        val h = inStore(api)
        val content = (h.model.videoStore.stock.value as StoreStock.Ready).content
        api.fullItems["g"] = movie("g", "R")
        h.model.videoStore.play(content, "g")
        h.settle()
        assertNull(h.model.playing.value)
        h.model.videoStore.recheck()
        h.settle()
        assertEquals(setOf("pg"), h.shelved())
    }

    /** The same refusal while the first one's message is still up: no change, so the wait lasts its full 20 s. */
    @Test fun playIsAButtonAgainAfterTheSameRefusalTwice() = runTest {
        val api = api()
        val h = inStore(api)
        val door = h.model.videoStore
        val content = (door.stock.value as StoreStock.Ready).content
        h.session.effectiveAddress.value = null
        door.play(content, "g")
        testScheduler.advanceTimeBy(200)
        assertEquals("Connect to the internet to play.", h.model.error.value)
        assertNull(door.starting.value)
        door.play(content, "g")
        testScheduler.advanceTimeBy(2_000)
        assertNull("still says Starting… and takes no press", door.starting.value)
    }

    /** Leaving drops the press's button, not the press. */
    @Test fun aPressLeftBehindDoesNotPlayOverHome() = runTest {
        val api = api()
        val h = inStore(api)
        val door = h.model.videoStore
        val content = (door.stock.value as StoreStock.Ready).content
        door.play(content, "g")
        door.leave()
        assertFalse(door.open.value)
        h.settle()
        assertNull("the film starts on Home after the visitor walked out", h.model.playing.value)
    }

    @Test fun aStoreBeingStockedWhenTheAppAsksWhoIsThereNeverLands() = runTest {
        val api = api()
        val h = inStore(api)
        val door = h.model.videoStore
        door.leave()
        api.itemsHandler = { delay(3_000); shelf }
        door.enter()
        testScheduler.advanceTimeBy(500)
        h.session.switchProfile()
        // What FinletRoot's effect does on the picker.
        door.reset()
        h.settle()
        assertEquals(StoreStock.Closed, door.stock.value)
        assertFalse(door.open.value)
    }
}
