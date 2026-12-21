package app.finlet.android.ui.store

import app.finlet.android.FakeJellyfinApi
import app.finlet.android.TestHarness
import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.TestHarness.Companion.series
import app.finlet.core.download.DownloadExtras
import app.finlet.core.download.DownloadManager
import app.finlet.core.download.DownloadManifestStore
import app.finlet.core.download.DownloadPhase
import app.finlet.core.download.DownloadPlan
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.DownloadTransfer
import app.finlet.core.download.FetchRequest
import app.finlet.core.download.NotReadyException
import app.finlet.core.jellyfin.AuthenticationResult
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.playback.ResumeState
import app.finlet.core.store.StoreController
import app.finlet.core.store.StoreMode
import app.finlet.core.store.StoreParked
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The shelves and the server, over the length of a visit. */
@OptIn(ExperimentalCoroutinesApi::class)
class VideoStoreRestockTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val shelf = listOf(movie("g", "G"), movie("h", "G"), movie("pg", "PG"), movie("r", "R"), series("tvy", "TV-Y"))

    private var now = 1_000_000_000_000L

    private fun api(items: List<MediaItem> = shelf) = FakeJellyfinApi().apply {
        gridItems = items
        items.forEach { fullItems[it.id] = it }
        authResults[kid.name] = AuthenticationResult("kid-token", kid)
        authResults[grownUp.name] = AuthenticationResult("dad-token", grownUp)
        currentUser = kid
    }

    private fun TestScope.inStore(
        api: FakeJellyfinApi, profile: JellyfinUser = kid, downloads: DownloadManager? = null,
    ): TestHarness = TestHarness(api, testScheduler, temp.newFolder(), downloads = downloads).also {
        it.model.gridClock = { now }
        it.door.availability = { StoreAvailability.AVAILABLE }
        it.door.background = StandardTestDispatcher(testScheduler)
        it.door.prebake = { null }
        it.enter(profile)
        it.door.setEnabled(true)
        it.door.enter()
        it.settle()
    }

    private val TestHarness.door get() = model.videoStore
    private val TestHarness.content get() = (door.stock.value as StoreStock.Ready).content
    private val TestHarness.shelved get() = content.items.keys
    private fun TestHarness.back() {
        door.recheck()
        settle()
    }

    private fun laterThanFresh() {
        now += 300_001
    }

    /** A shop on screen with [id] in the visitor's hand. */
    private fun TestHarness.holding(id: String): Pair<StoreContent, VideoStoreDoor.Visitor> {
        val c = StoreController(content.store)
        assertTrue(c.jumpTo(id))
        c.ok()
        assertEquals(StoreMode.INSPECT, c.mode)
        return content to door.arrive(content) { c.park() }
    }

    private fun TestHarness.returned(): StoreController = StoreController(content.store).also { it.restore(door.parked!!) }

    // Stale shelves

    @Test fun shelvesJustStockedAreNotAskedAboutAgain() = runTest {
        val api = api()
        val h = inStore(api)
        val asked = api.itemsQueries.size
        val content = h.content
        now += 299_000
        repeat(5) { h.back() }
        assertEquals(asked, api.itemsQueries.size)
        assertSame(content, h.content)
    }

    @Test fun afterAWhileTheyAreAndWhatWentIsGone() = runTest {
        val api = api()
        val h = inStore(api)
        val (content, _) = h.holding("pg")
        api.gridItems = shelf.filter { it.id != "g" }
        laterThanFresh()
        h.door.recheck()
        assertSame("they stand while the server is asked", content, h.content)
        h.settle()
        assertEquals(setOf("h", "pg", "tvy"), h.shelved)
        val back = h.returned()
        assertEquals("still in hand", StoreMode.INSPECT, back.mode)
        assertEquals("pg", back.selectedItemId)
    }

    @Test fun aTitleGoneWhileInHandLeavesItsNeighbour() = runTest {
        val api = api()
        val h = inStore(api)
        h.holding("g")
        api.gridItems = shelf.filter { it.id != "g" }
        laterThanFresh()
        h.back()
        val back = h.returned()
        assertEquals(StoreMode.BROWSE, back.mode)
        assertTrue(back.selectedItemId in h.shelved)
    }

    @Test fun somethingPlayedIsReasonEnough() = runTest {
        val api = api()
        val h = inStore(api)
        val asked = api.itemsQueries.size
        h.model.resumeStates.value = mapOf("g" to ResumeState(30.0, 100.0, updatedAtEpochMillis = now + 1))
        now += 5_000
        h.back()
        assertEquals(asked + 1, api.itemsQueries.size)
        h.back()
        assertEquals("once", asked + 1, api.itemsQueries.size)
    }

    /** Cases changing place in front of somebody would be a worse shop than one a few minutes old. */
    @Test fun whatWasAddedWaitsUntilNobodyIsLooking() = runTest {
        val api = api()
        val h = inStore(api)
        val (content, visitor) = h.holding("pg")
        api.gridItems = shelf + movie("new", "G")
        laterThanFresh()
        h.back()
        assertSame(content, h.content)
        h.door.park(content, visitor.place()!!)
        h.door.details(content, "pg")
        h.door.depart(content, visitor)
        assertEquals(setOf("g", "h", "pg", "tvy", "new"), h.shelved)
        val back = h.returned()
        assertEquals(StoreMode.INSPECT, back.mode)
        assertEquals("pg", back.selectedItemId)
        h.settle()
        val asked = api.itemsQueries.size
        h.back()
        assertEquals("that was the restock", asked, api.itemsQueries.size)
    }

    @Test fun leavingTheAppIsNotLooking() = runTest {
        val api = api()
        val h = inStore(api)
        h.holding("pg")
        api.gridItems = shelf + movie("new", "G")
        laterThanFresh()
        h.back()
        h.door.unseen()
        assertTrue("new" in h.shelved)
        assertEquals("pg", h.returned().selectedItemId)
    }

    @Test fun withNobodyLookingItIsAtOnce() = runTest {
        val api = api()
        val h = inStore(api)
        api.gridItems = shelf + movie("new", "G")
        laterThanFresh()
        h.back()
        assertTrue("new" in h.shelved)
    }

    @Test fun whatWaitsIsStillGatedWhenItsTurnComes() = runTest {
        val api = api()
        val h = inStore(api)
        val (content, visitor) = h.holding("pg")
        api.gridItems = shelf + movie("new", "G")
        laterThanFresh()
        h.back()
        h.door.noteAnswer("new", null, refusal = true)
        h.door.depart(content, visitor)
        h.settle()
        assertFalse("new" in h.shelved)
    }

    @Test fun theSameTitlesAreTheSameShop() = runTest {
        val api = api()
        val h = inStore(api)
        val content = h.content
        api.gridItems = shelf.map { if (it.id == "g") it.copy(userData = UserItemData(played = true), overview = "New words") else it }
        laterThanFresh()
        h.back()
        assertSame(content, h.content)
        assertEquals("New words", content.items["g"]?.overview)
        assertEquals(true, content.items["g"]?.userData?.played)
    }

    @Test fun aServerThatDoesNotAnswerChangesNothing() = runTest {
        val api = api()
        val h = inStore(api)
        val content = h.content
        laterThanFresh()
        api.itemsFailure = IllegalStateException("down")
        h.back()
        assertSame(content, h.content)
        api.itemsFailure = null
        api.gridItems = shelf.take(1)
        h.back()
        assertEquals("and is asked again next time", setOf("g"), h.shelved)
    }

    @Test fun anExpiredSignInDuringARestockLeaves() = runTest {
        val api = api()
        val h = inStore(api)
        laterThanFresh()
        api.itemsFailure = JellyfinException.Http(401)
        h.door.recheck()
        testScheduler.advanceTimeBy(5_000)
        assertTrue(h.session.showProfilePicker.value)
        assertFalse(h.door.open.value)
    }

    @Test fun aLimitLoweredDuringARestockWins() = runTest {
        val api = api()
        val h = inStore(api)
        laterThanFresh()
        api.itemsHandler = { delay(5_000); shelf }
        h.door.recheck()
        testScheduler.advanceTimeBy(1_000)
        h.model.setKidRating(kid.id, app.finlet.core.parental.KidRating.TV_Y)
        assertEquals(StoreStock.Loading, h.door.stock.value)
        h.settle()
        assertEquals(setOf("tvy"), h.shelved)
    }

    @Test fun leavingForgetsARestockUnderWay() = runTest {
        val api = api()
        val h = inStore(api)
        laterThanFresh()
        api.itemsHandler = { delay(5_000); shelf }
        h.door.recheck()
        testScheduler.advanceTimeBy(1_000)
        h.door.leave()
        h.settle()
        assertEquals(StoreStock.Closed, h.door.stock.value)
    }

    // One title

    @Test fun oneTitleRefusedIsOnlyThatTitle() = runTest {
        val api = api()
        val h = inStore(api)
        val asked = api.itemsQueries.size
        val (old, visitor) = h.holding("g")
        h.door.listedId = "g"
        h.door.noteAnswer("g", null, refusal = true)
        assertEquals("its case goes at once", StoreStock.Loading, h.door.stock.value)
        h.door.depart(old, visitor)
        h.settle()
        assertEquals(setOf("h", "pg", "tvy"), h.shelved)
        assertEquals("and nobody was asked for the rest", asked, api.itemsQueries.size)
        assertTrue(h.door.listedId in h.shelved)
        assertTrue(h.returned().selectedItemId in h.shelved)
        assertNull("no scene holds it", h.content.scene.boxes.firstOrNull { it.id == "g" })
        // A list that still has it does not bring it back this visit.
        laterThanFresh()
        h.back()
        assertFalse("g" in h.shelved)
    }

    @Test fun twoRefusedInARowAreBothGone() = runTest {
        val h = inStore(api())
        h.door.noteAnswer("g", null, refusal = true)
        h.door.noteAnswer("pg", movie("pg", "R"), refusal = false)
        h.settle()
        assertEquals(setOf("h", "tvy"), h.shelved)
    }

    @Test fun theLastTitleRefusedIsAnEmptyShop() = runTest {
        val h = inStore(api(listOf(movie("g", "G"))))
        h.door.noteAnswer("g", null, refusal = true)
        h.settle()
        assertEquals(StoreStock.Trouble(StoreIssue.EMPTY), h.door.stock.value)
    }

    @Test fun aTitleAllowedAgainCanComeBack() = runTest {
        val api = api()
        val h = inStore(api)
        h.door.noteAnswer("g", movie("g", "R"), refusal = false)
        h.settle()
        assertFalse("g" in h.shelved)
        h.door.noteAnswer("g", movie("g", "G"), refusal = false)
        laterThanFresh()
        h.back()
        assertTrue("g" in h.shelved)
    }

    /** A grown-up's 404 is a title that went, not one kept from them; Detail shows what it has. */
    @Test fun aGrownUpIsRefusedNothing() = runTest {
        val api = api()
        val h = inStore(api, grownUp)
        val content = h.content
        api.fullItems["g"] = movie("g", "NC-17")
        h.door.details(content, "g")
        h.settle()
        assertSame(content, h.content)
    }

    @Test fun whatDetailLearnsIsOnTheShelfToo() = runTest {
        val api = api()
        val h = inStore(api)
        val content = h.content
        api.fullItems["g"] = movie("g", "G").copy(overview = "Longer words")
        h.door.details(content, "g")
        h.settle()
        assertEquals("Longer words", content.items["g"]?.overview)
        assertSame(content, h.content)
    }

    @Test fun anAnswerForAnotherProfilesStoreIsNotForThisOne() = runTest {
        val h = inStore(api(), grownUp)
        val content = h.content
        h.session.profile.value = kid
        h.door.noteAnswer("g", null, refusal = true)
        assertSame("not until it is stocked again", content, h.content)
        h.settle()
    }

    @Test fun aWatchedMarkMadeElsewhereShowsHere() = runTest {
        val h = inStore(api(), grownUp)
        h.model.setPlayed(true, movie("g", "G"))
        assertEquals(true, h.content.items["g"]?.userData?.played)
    }

    @Test fun aWatchedMarkTheServerRefusedIsTakenBack() = runTest {
        val api = api()
        val h = inStore(api, grownUp)
        api.markPlayedFailure = IllegalStateException("no")
        h.model.setPlayed(true, movie("g", "G"))
        h.settle()
        assertNotEquals(true, h.content.items["g"]?.userData?.played)
    }

    // Without the server

    private object NoTransfer : DownloadTransfer {
        override fun canRun(record: DownloadRecord) = false
        override suspend fun plan(record: DownloadRecord): DownloadPlan = throw NotReadyException()
        override suspend fun extras(
            record: DownloadRecord, plan: DownloadPlan, folder: File, groupFolder: File?, wantsGroup: Boolean,
        ) = DownloadExtras()
        override suspend fun fetch(request: FetchRequest) = throw NotReadyException()
    }

    /** Saved by a grown-up, and the server was never asked about it for this kid. */
    @Test fun aTitleNobodyCanVouchForGoesAloneAndComesBackWithTheServer() = runTest {
        val root = temp.newFolder("downloads")
        val record = DownloadRecord(
            serverId = "server", itemId = "g", phase = DownloadPhase.DONE, item = movie("g", "G"),
            folder = "vserverg-1", fileName = "video.mp4", totalBytes = 4, progress = 1.0,
        )
        val store = DownloadManifestStore(root)
        store.save(listOf(record), emptyList())
        File(root, record.folder).apply { mkdirs() }.resolve("video.mp4").writeText("film")
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
        val manager = DownloadManager(store, root, NoTransfer, scope, { null }, { testScheduler.currentTime })
        manager.start()
        val h = inStore(api(), downloads = manager)
        assertTrue("g" in h.shelved)
        h.session.effectiveAddress.value = null
        h.door.recheck()
        // Not settle(): the search for the server never ends.
        testScheduler.advanceTimeBy(2_000)
        assertTrue("the shop stays open: ${h.door.stock.value}", h.door.stock.value is StoreStock.Ready)
        assertEquals(setOf("h", "pg", "tvy"), h.shelved)
        h.goOnline()
        h.door.recheck()
        testScheduler.advanceTimeBy(2_000)
        assertTrue("g" in h.shelved)
        scope.cancel()
    }

    @Test fun offlineNothingIsAsked() = runTest {
        val api = api()
        val h = inStore(api)
        val content = h.content
        val asked = api.itemsQueries.size
        h.session.effectiveAddress.value = null
        laterThanFresh()
        h.door.recheck()
        testScheduler.advanceTimeBy(1_000)
        assertSame(content, h.content)
        assertEquals(asked, api.itemsQueries.size)
    }

    // Play

    @Test fun playRefusedOnTheSpotIsAButtonAndTheTitleGoes() = runTest {
        val api = api()
        val h = inStore(api)
        api.gridItems = shelf.map { if (it.id == "g") movie("g", "R") else it }
        val rerated = StoreContent(
            h.content.owner, h.content.store, h.content.scene, h.content.items + ("g" to movie("g", "R")),
        )
        h.door.stock.value = StoreStock.Ready(rerated)
        h.door.play(rerated, "g")
        assertNull(h.door.starting.value)
        h.settle()
        assertEquals("That one isn't available on this profile.", h.model.error.value)
        assertFalse("g" in h.shelved)
    }

    @Test fun anotherPressCancelsNothingThatPlays() = runTest {
        val h = inStore(api())
        h.door.play(h.content, "g")
        h.settle()
        assertEquals("g", h.model.playing.value?.item?.id)
        h.door.leave()
        h.settle()
        assertEquals("a film on screen is not a press", "g", h.model.playing.value?.item?.id)
    }

    @Test fun openingDetailsTakesThePressBack() = runTest {
        val h = inStore(api())
        h.door.play(h.content, "g")
        h.door.details(h.content, "pg")
        assertNull(h.door.starting.value)
        h.settle()
        assertNull(h.model.playing.value)
        assertEquals("pg", h.model.detail.value?.item?.id)
        assertFalse("nothing is left spinning", h.model.busy.value)
    }

    // A TV that can't draw it

    @Test fun theListOpensWhereTheVisitorStood() = runTest {
        val h = inStore(api())
        val content = h.content
        h.door.cannotDraw(content, "pg")
        assertTrue(h.door.undrawable.value)
        assertEquals("pg", h.door.listedId)
        h.door.details(content, "pg")
        h.settle()
        h.model.closeDetail()
        assertTrue("still the list on the way back", h.door.undrawable.value)
        h.door.leave()
        assertFalse("the next visit tries again", h.door.undrawable.value)
        h.door.cannotDraw(content, "g")
        assertFalse("not from a shop that closed", h.door.undrawable.value)
    }

    @Test fun nothingOfAVisitOutlivesTheSession() = runTest {
        val h = inStore(api())
        val (old, visitor) = h.holding("g")
        h.door.noteAnswer("pg", null, refusal = true)
        h.session.signOut()
        h.settle()
        h.door.depart(old, visitor)
        assertNull(h.door.parked)
        assertEquals(StoreStock.Closed, h.door.stock.value)
        h.enter(kid)
        h.door.enter()
        h.settle()
        assertTrue("the next one is told for itself", "pg" in h.shelved)
        assertNotSame(old, h.content)
        assertNull(h.door.parked as StoreParked?)
    }
}
