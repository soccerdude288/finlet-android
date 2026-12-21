package app.finlet.android.ui.store

import app.finlet.android.FakeJellyfinApi
import app.finlet.android.TestHarness
import app.finlet.android.TestHarness.Companion.boxSet
import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.TestHarness.Companion.series
import app.finlet.android.rootLayer
import app.finlet.android.RootLayer
import app.finlet.android.ui.ShellTab
import app.finlet.android.ui.home.HomeFocus
import app.finlet.android.ui.home.HomePresentation
import app.finlet.core.jellyfin.AuthenticationResult
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.parental.CurfewWindow
import app.finlet.core.parental.KidRating
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.store.StoreController
import app.finlet.core.store.StoreMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import java.io.File
import java.time.LocalTime

@OptIn(ExperimentalCoroutinesApi::class)
class VideoStoreDoorTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val shelf = listOf(
        movie("g", "G"), movie("pg", "PG"), movie("pg13", "PG-13"), movie("r", "R"), movie("unrated", null),
        series("tvy", "TV-Y"), series("tv14", "TV-14"), series("noshow", null), boxSet("box", "G"),
    )

    private fun TestScope.harness(api: FakeJellyfinApi = api(), dir: File = temp.newFolder()) =
        TestHarness(api, testScheduler, dir).also {
            it.model.videoStore.availability = { StoreAvailability.AVAILABLE }
            it.model.videoStore.background = StandardTestDispatcher(testScheduler)
        }

    private fun api() = FakeJellyfinApi().apply {
        gridItems = shelf
        authResults[kid.name] = AuthenticationResult("kid-token", kid)
        authResults[grownUp.name] = AuthenticationResult("dad-token", grownUp)
        currentUser = kid
    }

    private fun TestHarness.door() = model.videoStore

    private fun TestHarness.content(): StoreContent = (door().stock.value as StoreStock.Ready).content

    private fun TestHarness.shelved(): Set<String> = content().items.keys

    /** In the store, with everything fetched. */
    private fun TestHarness.inside(profile: app.finlet.core.jellyfin.JellyfinUser = kid): VideoStoreDoor {
        enter(profile)
        door().setEnabled(true)
        door().enter()
        settle()
        return door()
    }

    private fun TestHarness.park(): StoreController {
        val c = StoreController(content().store)
        c.jumpTo("g")
        c.ok()
        door().park(content(), c.park())
        return c
    }

    // The switch and the card

    @Test fun itIsOffUntilSwitchedOnAndStaysOn() = runTest {
        val dir = temp.newFolder()
        val h = harness(dir = dir)
        h.enter(kid)
        assertFalse(h.door().enabled.value)
        h.door().enter()
        assertFalse("off: no way in", h.door().open.value)
        h.door().setEnabled(true)
        val saved = h.persistence.load(PersistenceKeys.SETTINGS, MapSerializer(String.serializer(), String.serializer()))
        assertEquals("true", saved?.get(VideoStoreDoor.ENABLED))
        assertTrue(harness(dir = dir).door().enabled.value)
    }

    @Test fun aTvThatCannotDrawItCannotSwitchItOn() = runTest {
        val h = harness()
        h.enter(grownUp)
        h.door().availability = { StoreAvailability.NO_GRAPHICS }
        h.door().setEnabled(true)
        assertFalse(h.door().enabled.value)
        h.door().start()
        assertFalse(h.door().open.value)
        assertFalse(VideoStoreSetting(false, StoreAvailability.NO_GRAPHICS) {}.available)
    }

    /** FinletTVRentalStoreTests.testHomeStoreEntryHiddenWhenToggleOffOrOffline. */
    @Test fun theCardNeedsTheSwitchTheDeviceAndTheServer() {
        assertFalse(VideoStoreDoor.showsEntry(enabled = false, available = true, offline = false))
        assertFalse(VideoStoreDoor.showsEntry(enabled = true, available = true, offline = true))
        assertFalse(VideoStoreDoor.showsEntry(enabled = true, available = false, offline = false))
        assertTrue(VideoStoreDoor.showsEntry(enabled = true, available = true, offline = false))
    }

    @Test fun switchingOffCloses() = runTest {
        val h = harness()
        h.inside()
        h.park()
        h.door().setEnabled(false)
        assertFalse(h.door().open.value)
        assertNull(h.door().parked)
    }

    @Test fun homeCanPutFocusBackOnTheCard() {
        val section = app.finlet.android.ui.home.HomeSection(
            app.finlet.android.HomeRow("Row", listOf(movie("m"))), "Row", wide = false,
        )
        fun scene(hasStore: Boolean) = HomeFocus.Scene(HomePresentation.CONTENT, listOf(section), hasHero = true, hasBanner = false, hasStore = hasStore)
        assertEquals(HomeFocus.STORE, HomeFocus.resolve(HomeFocus.STORE, scene(true), 0, 0))
        assertEquals("switched off meanwhile", HomeFocus.PLAY, HomeFocus.resolve(HomeFocus.STORE, scene(false), 0, 0))
    }

    // Gating

    @Test fun aKidsShelvesHoldWhatTheKidMaySee() = runTest {
        val h = harness()
        h.inside(kid)
        assertEquals(setOf("g", "pg", "tvy"), h.shelved())
        assertEquals("nothing else in the layout either", h.shelved(), h.content().scene.boxes.map { it.id }.toSet())
    }

    @Test fun aGrownUpGetsEverythingTheStoreStocks() = runTest {
        val h = harness()
        h.inside(grownUp)
        assertEquals(shelf.map { it.id }.toSet() - "box", h.shelved())
    }

    @Test fun aLoweredLimitTakesTheStoreDownAtOnce() = runTest {
        val h = harness()
        h.inside(kid)
        val before = h.content()
        h.model.setKidRating(kid.id, KidRating.TV_Y)
        assertEquals("not after a fetch", StoreStock.Loading, h.door().stock.value)
        h.settle()
        assertEquals(setOf("tvy"), h.shelved())
        assertFalse(before === h.content())
    }

    @Test fun theLimitThatCountsIsTheOneInForceWhenItLands() = runTest {
        val api = api()
        api.itemsHandler = { delay(5_000); shelf }
        val h = harness(api)
        h.enter(kid)
        h.door().setEnabled(true)
        h.door().enter()
        testScheduler.advanceTimeBy(1_000)
        h.model.kidRatings.value = mapOf(kid.id to KidRating.TV_Y)
        h.settle()
        assertEquals(setOf("tvy"), h.shelved())
    }

    @Test fun aStoreMadeForSomeoneElseIsNeverShown() = runTest {
        val api = api()
        api.itemsHandler = { delay(5_000); shelf }
        val h = harness(api)
        h.enter(grownUp)
        h.door().setEnabled(true)
        h.door().enter()
        testScheduler.advanceTimeBy(1_000)
        h.session.profile.value = kid
        h.settle()
        assertEquals(setOf("g", "pg", "tvy"), h.shelved())
    }

    @Test fun comingBackAsksWhoseStoreItIs() = runTest {
        val h = harness()
        h.inside(grownUp)
        val before = h.content()
        h.door().recheck()
        assertTrue("the same", before === h.content())
        // A server that changed its mind about who this is.
        h.session.profile.value = kid.copy(id = grownUp.id)
        h.door().recheck()
        assertEquals(StoreStock.Loading, h.door().stock.value)
        h.settle()
        assertEquals(setOf("g", "pg", "tvy"), h.shelved())
    }

    @Test fun playAndDetailsRefuseAnotherStoresTitle() = runTest {
        val api = api()
        shelf.forEach { api.fullItems[it.id] = it }
        val h = harness(api)
        h.inside(grownUp)
        val old = h.content()
        h.session.profile.value = kid
        h.door().play(old, "r")
        h.door().details(old, "r")
        h.settle()
        assertNull(h.model.playing.value)
        assertNull(h.model.detail.value)
    }

    @Test fun playGoesThroughTheGateAndTheCurfew() = runTest {
        val h = harness()
        h.inside(kid)
        h.model.localTimeNow = { LocalTime.of(23, 0) }
        h.model.elapsedNowMs = { 1_000L }
        h.model.setKidCurfew(kid.id, CurfewWindow(enabled = true, startMinute = 8 * 60, endMinute = 20 * 60))
        h.door().play(h.content(), "g")
        assertEquals("g", h.door().starting.value)
        h.settle()
        assertEquals("g", h.model.curfewBlocked.value?.id)
        assertNull("and the button is a button again", h.door().starting.value)
        // Re-rated since the shelves were filled.
        h.model.curfewBlocked.value = null
        val content = h.content()
        val rerated = StoreContent(content.owner, content.store, content.scene, content.items + ("g" to movie("g", "R")))
        h.door().stock.value = StoreStock.Ready(rerated)
        h.door().play(rerated, "g")
        h.settle()
        assertNull(h.model.playing.value)
        assertNotNull(h.model.error.value)
    }

    // States

    @Test fun offlineFailedAndEmptySaySo() = runTest {
        val api = api()
        val h = harness(api)
        h.enter(kid)
        h.door().setEnabled(true)
        api.itemsFailure = IllegalStateException("down")
        h.door().enter()
        h.settle()
        assertEquals(StoreStock.Trouble(StoreIssue.FAILED), h.door().stock.value)

        api.itemsFailure = null
        api.gridItems = listOf(movie("r", "R"))
        h.door().retry()
        h.settle()
        assertEquals("nothing this kid may see", StoreStock.Trouble(StoreIssue.EMPTY), h.door().stock.value)

        h.session.effectiveAddress.value = null
        h.door().retry()
        assertEquals(StoreStock.Trouble(StoreIssue.OFFLINE), h.door().stock.value)
        h.goOnline()
        api.gridItems = shelf
        h.door().retry()
        h.settle()
        assertTrue(h.door().stock.value is StoreStock.Ready)
    }

    @Test fun anExpiredSignInLeavesTheStore() = runTest {
        val api = api()
        val h = harness(api)
        h.enter(kid)
        h.door().setEnabled(true)
        api.itemsFailure = JellyfinException.Http(401)
        h.door().enter()
        testScheduler.advanceTimeBy(5_000)
        assertTrue(h.session.showProfilePicker.value)
        assertFalse(h.door().open.value)
    }

    // Navigation and parking

    @Test fun detailsCoversTheStoreAndBackUncoversIt() = runTest {
        val h = harness()
        h.inside()
        val parked = h.park().park()
        h.door().details(h.content(), "g")
        assertEquals("g", h.model.detail.value?.item?.id)
        assertTrue("still in it", h.door().open.value)
        h.model.closeDetail()
        h.door().recheck()
        assertTrue(h.door().stock.value is StoreStock.Ready)
        val back = StoreController(h.content().store).also { it.restore(h.door().parked!!) }
        assertEquals(StoreMode.INSPECT, back.mode)
        assertEquals("g", back.selectedItemId)
        assertEquals(parked.copy(clock = 0.0), h.door().parked?.copy(clock = 0.0))
    }

    @Test fun leavingKeepsTheSpotForTheNextVisit() = runTest {
        val h = harness()
        h.inside()
        val c = StoreController(h.content().store)
        c.jumpTo("pg")
        h.door().leave(c.park())
        assertFalse(h.door().open.value)
        assertEquals(StoreStock.Closed, h.door().stock.value)
        h.door().enter()
        h.settle()
        val back = StoreController(h.content().store).also { it.restore(h.door().parked!!) }
        assertEquals("pg", back.selectedItemId)
    }

    @Test fun nothingOfItOutlivesTheSession() = runTest {
        val h = harness()
        h.inside(kid)
        val old = h.content()
        val at = h.park().park()
        h.door().listedId = "g"
        h.session.signOut()
        assertFalse(h.door().open.value)
        assertEquals(StoreStock.Closed, h.door().stock.value)
        assertNull(h.door().parked)
        assertNull(h.door().listedId)
        // The screen goes after the session did, and parks on its way out.
        h.door().park(old, at)
        assertNull(h.door().parked)
    }

    @Test fun anotherProfileStartsAtTheDoor() = runTest {
        val h = harness()
        h.inside(grownUp)
        h.park()
        h.session.signIn(kid.name, "")
        h.settle()
        assertEquals(kid.id, h.session.profile.value?.id)
        assertFalse(h.door().open.value)
        assertNull(h.door().parked)
    }

    @Test fun anIdleGrownUpSessionTakesItsStoreAlong() = runTest {
        val h = harness()
        h.inside(grownUp)
        h.park()
        h.session.noteBackgrounded(0)
        h.session.noteForegrounded(h.session.grownUpBackgroundGraceMillis + 1)
        testScheduler.advanceTimeBy(1_000)
        assertNull(h.session.profile.value)
        assertFalse(h.door().open.value)
        assertNull(h.door().parked)
    }

    /** Over the shell only: every layer the root puts above content is above the store. */
    @Test fun thePickerAndThePlayerAreAboveIt() {
        assertEquals(RootLayer.PLAYER, rootLayer(true, false, false, false, false, kid))
        assertEquals(RootLayer.PICKER, rootLayer(false, false, false, false, true, kid))
        assertEquals(RootLayer.CONTENT, rootLayer(false, false, false, false, false, kid))
    }

    @Test fun aDeepLinkOpensOverTheStore() = runTest {
        val api = api()
        api.fullItems["pg"] = movie("pg", "PG")
        val h = harness(api)
        h.inside(kid)
        h.model.openDeepLink("finlet://item/pg")
        h.settle()
        assertEquals("pg", h.model.detail.value?.item?.id)
        assertTrue("Back comes back to it", h.door().open.value)
    }

    // The launch hook

    /** FinletTVRentalStoreTests.testApplyStoreStartOptsInAndRaisesOverlay. */
    @Test fun theHookSwitchesItOnAndOpensItOnHome() = runTest {
        val h = harness()
        h.enter(kid)
        h.model.shellTab.value = ShellTab.BROWSE
        h.door().start()
        h.settle()
        assertEquals(ShellTab.HOME, h.model.shellTab.value)
        assertTrue(h.door().enabled.value)
        assertTrue(h.door().open.value)
    }

    @Test fun theSeedIsTheProfilesUnlessTheHookSetsOne() = runTest {
        val h = harness()
        h.inside()
        val own = h.content().store.blueprint.contentHash
        h.door().leave()
        h.door().enter()
        h.settle()
        assertEquals("the same shop every time", own, h.content().store.blueprint.contentHash)
        h.door().leave()
        h.door().seedOverride = 42uL
        h.door().enter()
        h.settle()
        assertFalse(own == h.content().store.blueprint.contentHash)
    }

    @Test fun aMostlyKidsLibraryStillHasAisles() {
        val items = (0 until 60).map { i ->
            MediaItem(
                id = "m$i", name = "Film $i", type = app.finlet.core.jellyfin.JellyfinItemType.MOVIE,
                officialRating = if (i % 4 == 0) "TV-Y" else "G", genres = listOf("Family", if (i % 2 == 0) "Comedy" else "Adventure"),
            )
        }
        val c = VideoStoreDoor.build(StoreOwner("s", "p", false, KidRating.PG), items, 1uL) { false }!!
        val kids = c.store.directory.firstOrNull { it.section.raw == "kids" }?.count ?: 0
        assertTrue("$kids", kids <= 24)
        assertTrue(c.store.directory.size >= 3)
    }
}
