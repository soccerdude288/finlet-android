package app.finlet.android

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.GridArrangement
import app.finlet.core.library.GridSort
import app.finlet.core.library.GridTypeFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class GridBrowseTest {
    @get:Rule val temp = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private val everything = GridSpec("All shows & movies", GridKind.Everything)

    private fun TestScope.harness(api: FakeJellyfinApi = FakeJellyfinApi()) =
        TestHarness(api, testScheduler, temp.newFolder())

    private fun movie(id: String, rating: String? = "G", genres: List<String>? = null, played: Boolean = false) =
        TestHarness.movie(
            id,
            rating,
            userData = if (played) app.finlet.core.jellyfin.UserItemData(played = true) else null,
        ).copy(genres = genres)

    // Arrangement

    @Test fun aGridRemembersItsArrangementPerProfileAndLibrary() = runTest(dispatcher) {
        val harness = harness(FakeJellyfinApi().apply { gridItems = listOf(movie("a")) })
        val model = harness.enter(TestHarness.grownUp)
        val chosen = GridArrangement(GridSort.RELEASE_YEAR, reversed = true, type = GridTypeFilter.MOVIES, unwatchedOnly = true)

        model.openGrid(everything)
        harness.settle()
        model.setGridArrangement(chosen)
        model.closeGrid()
        model.openGrid(everything)
        assertEquals(chosen, model.grid.value!!.arrangement)
        model.closeGrid()

        model.openGrid(GridSpec("Comedy", GridKind.Genre("Comedy")))
        assertEquals("another grid keeps its own", GridArrangement(), model.grid.value!!.arrangement)
        model.closeGrid()

        harness.enter(TestHarness.kid)
        model.openGrid(everything)
        assertEquals("a kid never inherits it", GridArrangement(), model.grid.value!!.arrangement)
        harness.settle()
    }

    @Test fun aChangeAfterTheProfileSwitchedIsNotSavedForEitherProfile() = runTest(dispatcher) {
        val harness = harness(FakeJellyfinApi().apply { gridItems = listOf(movie("a")) })
        val model = harness.enter(TestHarness.grownUp)
        model.openGrid(everything)
        harness.settle()
        harness.session.profile.value = TestHarness.kid
        model.setGridArrangement(GridArrangement(genre = "Horror"))
        model.closeGrid()

        model.openGrid(everything)
        assertEquals(GridArrangement(), model.grid.value!!.arrangement)
        harness.session.profile.value = TestHarness.grownUp
        model.openGrid(everything)
        assertEquals(GridArrangement(), model.grid.value!!.arrangement)
        harness.settle()
    }

    @Test fun anArrangementNeverBringsBackWhatTheKidGateHid() = runTest(dispatcher) {
        val harness = harness(
            FakeJellyfinApi().apply {
                gridItems = listOf(movie("ok", genres = listOf("Family")), movie("no", "R", listOf("Family")))
            }
        )
        val model = harness.enter(TestHarness.kid)
        model.openGrid(everything)
        harness.settle()
        for (sort in GridSort.entries) {
            model.setGridArrangement(GridArrangement(sort, reversed = true, genre = "Family"))
            assertEquals(listOf("ok"), model.grid.value!!.arrangedItems.map { it.id })
        }
    }

    @Test fun favoritesReallyAreInNameOrder() = runTest(dispatcher) {
        val api = FakeJellyfinApi()
        for (name in listOf("Zootopia", "The Aristocats", "Bambi")) {
            api.fullItems[name] = movie(name)
        }
        val harness = harness(api)
        val model = harness.enter(TestHarness.kid)
        api.fullItems.values.toList().forEach { model.setFavorite(it, true) }
        harness.settle()
        model.openGrid(GridSpec("My favorites", GridKind.Favorites))
        harness.settle()
        assertEquals(listOf("The Aristocats", "Bambi", "Zootopia"), model.grid.value!!.items.map { it.id })
    }

    // Coming back to a grid

    @Test fun aGridRefreshesBehindItsTitlesOnlyWhenItHasGoneStale() = runTest(dispatcher) {
        var now = 1_000L
        val api = FakeJellyfinApi().apply { gridItems = listOf(movie("a")) }
        val harness = harness(api)
        val model = harness.enter(TestHarness.grownUp)
        model.gridClock = { now }
        // Detail lists box sets by name too, for its collection rows.
        fun gridFetches() = api.itemsQueries.count {
            it.sortBy == "SortName" && it.parentId == null && JellyfinItemType.MOVIE in it.includeItemTypes
        }

        model.openGrid(everything)
        harness.settle()
        model.openDetail(movie("a"))
        model.closeDetail()
        harness.settle()
        assertEquals("still fresh", 1, gridFetches())

        now += 400_000
        api.gridItems = listOf(movie("a"), movie("b"))
        model.openDetail(movie("a"))
        model.closeDetail()
        assertEquals("the old titles stay up meanwhile", listOf("a"), model.grid.value!!.items.map { it.id })
        harness.settle()
        assertEquals(2, gridFetches())
        assertEquals(listOf("a", "b"), model.grid.value!!.items.map { it.id })
    }

    @Test fun aFailedRefreshKeepsTheTitlesAndSaysSo() = runTest(dispatcher) {
        var now = 1_000L
        val api = FakeJellyfinApi().apply { gridItems = listOf(movie("a")) }
        val harness = harness(api)
        val model = harness.enter(TestHarness.kid)
        model.gridClock = { now }
        model.openGrid(everything)
        harness.settle()

        now += 400_000
        api.itemsFailure = IllegalStateException("gone")
        model.openDetail(movie("a"))
        model.closeDetail()
        harness.settle()
        assertEquals(listOf("a"), model.grid.value!!.items.map { it.id })
        assertTrue(model.grid.value!!.error != null)
        assertFalse(model.grid.value!!.busy)
    }

    // Card menu

    @Test fun aGrownUpGetsWatchedAndFavoriteAKidOnlyFavorite() = runTest(dispatcher) {
        val harness = harness()
        val model = harness.enter(TestHarness.grownUp)
        val film = movie("m1")
        assertEquals(listOf(CardAction.MARK_WATCHED, CardAction.ADD_FAVORITE), model.cardActions(film))
        assertEquals(
            listOf(CardAction.MARK_UNWATCHED, CardAction.ADD_FAVORITE),
            model.cardActions(movie("seen", played = true)),
        )

        harness.enter(TestHarness.kid)
        assertEquals(listOf(CardAction.ADD_FAVORITE), model.cardActions(film))
        model.performCardAction(CardAction.MARK_WATCHED, film)
        harness.settle()
        assertEquals("a kid cannot change watched state", emptyList<Any>(), harness.api.markPlayedCalls)
    }

    @Test fun peopleAndBlockedTitlesHaveNoMenu() = runTest(dispatcher) {
        val harness = harness()
        val model = harness.enter(TestHarness.grownUp)
        val person = MediaItem(id = "p", name = "Tom Hanks", type = JellyfinItemType.PERSON)
        assertEquals(emptyList<CardAction>(), model.cardActions(person))

        harness.enter(TestHarness.kid)
        val blocked = movie("no", "R")
        assertEquals(emptyList<CardAction>(), model.cardActions(blocked))
        model.performCardAction(CardAction.ADD_FAVORITE, blocked)
        harness.settle()
        assertFalse(model.isFavorite(blocked))
    }

    @Test fun markWatchedWritesOnceAndFlipsTheGridsCopyAndMenu() = runTest(dispatcher) {
        val film = movie("m1")
        val harness = harness(FakeJellyfinApi().apply { gridItems = listOf(film, movie("m2")) })
        val model = harness.enter(TestHarness.grownUp)
        model.openGrid(everything)
        harness.settle()

        model.performCardAction(CardAction.MARK_WATCHED, film)
        model.performCardAction(CardAction.MARK_WATCHED, film)
        harness.settle()
        assertEquals(listOf("m1" to true), harness.api.markPlayedCalls)
        assertEquals(CardAction.MARK_UNWATCHED, model.cardActions(film).first())
        model.setGridArrangement(GridArrangement(unwatchedOnly = true))
        assertEquals(listOf("m2"), model.grid.value!!.arrangedItems.map { it.id })

        model.performCardAction(CardAction.MARK_UNWATCHED, film)
        harness.settle()
        assertEquals(listOf("m1" to true, "m1" to false), harness.api.markPlayedCalls)
        assertEquals(listOf("m1", "m2"), model.grid.value!!.arrangedItems.map { it.id })
    }

    @Test fun aRefusedWatchedMarkIsPutBackOnTheGridToo() = runTest(dispatcher) {
        val api = FakeJellyfinApi().apply {
            gridItems = listOf(movie("a"))
            markPlayedFailure = IllegalStateException("refused")
        }
        val harness = harness(api)
        val model = harness.enter(TestHarness.grownUp)
        model.openGrid(everything)
        harness.settle()
        val before = model.grid.value!!.items.single().userData

        model.setPlayed(played = true, item = model.grid.value!!.items.single())
        assertEquals(true, model.grid.value!!.items.single().userData?.played)
        harness.settle()
        assertEquals(before, model.grid.value!!.items.single().userData)
        assertTrue(model.error.value != null)
    }

    @Test fun settingTheSameFavoriteTwiceWritesOnce() = runTest(dispatcher) {
        val harness = harness()
        val model = harness.enter(TestHarness.kid)
        val film = movie("m1")
        model.performCardAction(CardAction.ADD_FAVORITE, film)
        model.performCardAction(CardAction.ADD_FAVORITE, film)
        harness.settle()
        assertTrue(model.isFavorite(film))
        assertEquals(listOf("m1" to true), harness.api.favoriteWrites)
        assertEquals(listOf(CardAction.REMOVE_FAVORITE), model.cardActions(film))

        model.performCardAction(CardAction.REMOVE_FAVORITE, film)
        harness.settle()
        assertFalse(model.isFavorite(film))
        assertEquals(listOf("m1" to true, "m1" to false), harness.api.favoriteWrites)
    }

    // Person and studio pages

    private val person = DiscoveryTarget(DiscoveryTarget.Kind.PERSON, "p1", "Ada Reyes")
    private val studio = DiscoveryTarget(DiscoveryTarget.Kind.STUDIO, "s1", "Big Pine Pictures")

    @Test fun aPersonPageListsOnlyWhatTheProfileMaySee() = runTest(dispatcher) {
        val harness = harness(
            FakeJellyfinApi().apply { itemsByPerson["p1"] = listOf(movie("ok"), movie("no", "R"), movie("unrated", null)) }
        )
        val model = harness.enter(TestHarness.kid)
        model.discovery.open(person)
        assertTrue(model.discovery.top(0)!!.busy)
        harness.settle()
        val page = model.discovery.top(0)!!
        assertEquals(listOf("ok"), page.items.map { it.id })
        assertFalse(page.busy || page.failed)
    }

    @Test fun pagesInterleaveWithDetail() = runTest(dispatcher) {
        val harness = harness(
            FakeJellyfinApi().apply {
                itemsByPerson["p1"] = listOf(movie("b"))
                itemsByStudio["s1"] = listOf(movie("c"))
            }
        )
        val model = harness.enter(TestHarness.grownUp)
        fun top() = model.discovery.top(model.detailDepth)?.target

        model.openDetail(movie("a"))
        model.discovery.open(person)
        assertEquals(person, top())
        model.openDetail(movie("b"))
        assertEquals("the opened title covers the page", null, top())
        model.discovery.open(studio)
        assertEquals(studio, top())

        model.discovery.close()
        assertEquals(null, top())
        assertEquals("b", model.detail.value!!.item!!.id)
        model.closeDetail()
        assertEquals(person, top())
        model.discovery.close()
        assertEquals("a", model.detail.value!!.item!!.id)
        harness.settle()
    }

    @Test fun askingForTheOpenPageAgainDoesNotStackIt() = runTest(dispatcher) {
        val harness = harness()
        val model = harness.enter(TestHarness.grownUp)
        model.discovery.open(person)
        model.discovery.open(person)
        assertEquals(1, model.discovery.stack.value.size)
        harness.settle()
    }

    @Test fun aFailedPageCanBeTriedAgain() = runTest(dispatcher) {
        val api = FakeJellyfinApi().apply {
            itemsByStudio["s1"] = listOf(movie("c"))
            itemsFailure = IllegalStateException("gone")
        }
        val harness = harness(api)
        val model = harness.enter(TestHarness.grownUp)
        model.discovery.open(studio)
        harness.settle()
        assertTrue(model.discovery.top(0)!!.failed)

        api.itemsFailure = null
        model.discovery.retry()
        harness.settle()
        assertFalse(model.discovery.top(0)!!.failed)
        assertEquals(listOf("c"), model.discovery.top(0)!!.items.map { it.id })
    }

    @Test fun switchingProfileClosesThePageAndDropsItsAnswer() = runTest(dispatcher) {
        val harness = harness(FakeJellyfinApi().apply { itemsByPerson["p1"] = listOf(movie("no", "R")) })
        val model = harness.enter(TestHarness.grownUp)
        model.discovery.open(person)
        harness.session.profile.value = TestHarness.kid
        harness.session.onSessionCleared()
        harness.settle()
        assertEquals(emptyList<DiscoveryPage>(), model.discovery.stack.value)
        assertEquals(null, DiscoveryNav.target.value)
    }

    @Test fun nobodySignedInOpensNothing() = runTest(dispatcher) {
        val harness = harness()
        harness.model.discovery.open(person)
        assertEquals(emptyList<DiscoveryPage>(), harness.model.discovery.stack.value)
    }

    @Test fun aWatchedMarkReachesAnOpenPersonPage() = runTest(dispatcher) {
        val film = movie("m1")
        val harness = harness(FakeJellyfinApi().apply { itemsByPerson["p1"] = listOf(film) })
        val model = harness.enter(TestHarness.grownUp)
        model.discovery.open(person)
        harness.settle()
        model.performCardAction(CardAction.MARK_WATCHED, film)
        assertTrue(model.discovery.top(0)!!.items.single().userData?.played == true)
        assertEquals(CardAction.MARK_UNWATCHED, model.cardActions(film).first())
        harness.settle()
    }

    // A kid's genre pictures

    private fun AppViewModel.putOnHome(vararg items: MediaItem) {
        rows.value = listOf(HomeRow("Row", items.toList()))
    }

    private fun AppViewModel.tiles(vararg genres: String) =
        genreArt.representatives(genres.toList()).mapValues { it.value.id }

    @Test fun onlyGenresWithAVisibleTitleGetATile() = runTest(dispatcher) {
        val api = FakeJellyfinApi().apply {
            itemsByGenre["Musical"] = listOf(movie("r", "R"), movie("unrated", null), movie("g"))
            itemsByGenre["Horror"] = listOf(movie("scary", "R"))
        }
        val model = harness(api).enter(TestHarness.kid)
        model.putOnHome(movie("home", genres = listOf("Family")), movie("hidden", "R", listOf("Horror")))
        assertEquals("Home alone", mapOf("Family" to "home"), model.tiles("Family", "Horror", "Musical"))

        model.genreArt.sample(listOf("Family", "Horror", "Musical"))
        assertEquals(mapOf("Family" to "home", "Musical" to "g"), model.tiles("Family", "Horror", "Musical"))
        assertEquals("a genre seen on Home costs nothing", listOf("Horror", "Musical"), api.itemsQueries.flatMap { it.genres })
        assertTrue(api.itemsQueries.all { it.limit == 20 })

        model.genreArt.sample(listOf("Family", "Horror", "Musical"))
        assertEquals("answered genres aren't asked again", 2, api.itemsQueries.size)
    }

    @Test fun aFullPageOfHiddenTitlesIsAskedAgain() = runTest(dispatcher) {
        val api = FakeJellyfinApi().apply { itemsByGenre["Horror"] = List(20) { movie("r$it", "R") } }
        val model = harness(api).enter(TestHarness.kid)
        repeat(2) { model.genreArt.sample(listOf("Horror")) }
        assertEquals(emptyMap<String, String>(), model.tiles("Horror"))
        assertEquals(2, api.itemsQueries.size)
    }

    @Test fun aLoweredRatingTakesItsTileAwayAtOnce() = runTest(dispatcher) {
        val api = FakeJellyfinApi().apply { itemsByGenre["Adventure"] = listOf(movie("pg", "PG")) }
        val harness = harness(api)
        val model = harness.enter(TestHarness.kid)
        model.genreArt.sample(listOf("Adventure"))
        assertEquals(mapOf("Adventure" to "pg"), model.tiles("Adventure"))
        model.setKidRating(TestHarness.kid.id, app.finlet.core.parental.KidRating.TV_Y)
        assertEquals(emptyMap<String, String>(), model.tiles("Adventure"))
        harness.settle()
    }

    @Test fun grownUpsAndOfflineNeverSample() = runTest(dispatcher) {
        val api = FakeJellyfinApi()
        val harness = harness(api)
        val model = harness.enter(TestHarness.grownUp)
        model.genreArt.sample(listOf("Family"))
        harness.enter(TestHarness.kid)
        harness.session.effectiveAddress.value = null
        model.genreArt.sample(listOf("Family"))
        assertEquals(0, api.itemsQueries.size)
    }

    @Test fun aSampleThatComesBackForAnotherProfileIsDropped() = runTest(dispatcher) {
        val api = FakeJellyfinApi()
        val harness = harness(api)
        val model = harness.enter(TestHarness.kid)
        api.itemsHandler = {
            harness.session.profile.value = TestHarness.kid.copy(id = "k2")
            listOf(movie("g"))
        }
        model.genreArt.sample(listOf("Family"))
        assertEquals(emptyMap<String, String>(), model.tiles("Family"))
        harness.session.profile.value = TestHarness.kid
        assertEquals(emptyMap<String, String>(), model.tiles("Family"))
    }

    @Test fun browseKnowsWhetherTheServerAnswered() = runTest(dispatcher) {
        val api = FakeJellyfinApi().apply {
            homeOffline = true
            itemsFailure = IllegalStateException("gone")
        }
        val harness = harness(api)
        val model = harness.enter(TestHarness.grownUp)
        model.refreshHome()
        harness.settle()
        assertFalse(model.serverAnswered.value)

        api.homeOffline = false
        api.itemsFailure = null
        model.refreshHome()
        harness.settle()
        assertTrue(model.serverAnswered.value)
    }
}
