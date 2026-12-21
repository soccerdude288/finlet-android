package app.finlet.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class MessagesTest {
    @get:Rule val tempFolder = TemporaryFolder()
    private val scheduler = TestCoroutineScheduler()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher(scheduler))

    @After fun tearDown() = Dispatchers.resetMain()

    private fun harness(api: FakeJellyfinApi = FakeJellyfinApi()) =
        TestHarness(api = api, scheduler = scheduler, stateDir = tempFolder.newFolder())

    @Test fun aFailedLoadIsHomesOwnToSay() {
        assertNull(messageToShow("${HomeStatus.LOAD_FAILED}. Try again."))
        assertNull(messageToShow(null))
        assertEquals("Couldn't play that", messageToShow("Couldn't play that"))
    }

    @Test fun aShownMessageIsDroppedEvenWithHomeEmpty() = runTest(scheduler) {
        val model = harness().enter(TestHarness.grownUp)
        model.error.value = "Couldn't play that"
        model.messageShown("Couldn't play that")
        assertNull(model.error.value)
    }

    @Test fun aNewerMessageIsNotDroppedForAnOlder() = runTest(scheduler) {
        val model = harness().enter(TestHarness.grownUp)
        model.error.value = "newer"
        model.messageShown("older")
        assertEquals("newer", model.error.value)
    }

    @Test fun aRefreshLeavesAMessageBeingRead() = runTest(scheduler) {
        val h = harness()
        val model = h.enter(TestHarness.grownUp)
        model.error.value = "Couldn't change that"
        model.refreshHome()
        h.settle()
        assertEquals("Couldn't change that", model.error.value)
    }

    @Test fun aRefusedMarkFromAGridIsThereToSay() = runTest(scheduler) {
        val film = TestHarness.movie("m")
        val api = FakeJellyfinApi().apply {
            gridItems = listOf(film)
            markPlayedFailure = IllegalStateException("refused")
        }
        val h = harness(api)
        val model = h.enter(TestHarness.grownUp)
        model.openGrid(GridSpec("All", GridKind.Everything))
        h.settle()
        model.performCardAction(CardAction.MARK_WATCHED, model.grid.value!!.items.single())
        h.settle()
        assertEquals(film.userData, model.grid.value!!.items.single().userData)
        assertEquals(DetailCopy.WATCHED_SYNC_FAILED, messageToShow(model.error.value))
    }
}
