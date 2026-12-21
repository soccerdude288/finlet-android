package app.finlet.android.search

import app.finlet.android.CardAction
import app.finlet.android.DetailCopy
import app.finlet.android.DiscoveryNav
import app.finlet.android.DiscoveryTarget
import app.finlet.android.FakeJellyfinApi
import app.finlet.android.HomeRow
import app.finlet.android.HomeRowKind
import app.finlet.android.TestHarness
import app.finlet.android.cardActions
import app.finlet.android.performCardAction
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.parental.KidRating
import app.finlet.core.search.KidSuggestions
import app.finlet.core.search.SearchGroup
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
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

@OptIn(ExperimentalCoroutinesApi::class)
class SearchStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val scheduler = TestCoroutineScheduler()
    private val mainDispatcher = StandardTestDispatcher(scheduler)

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun harness(api: FakeJellyfinApi = FakeJellyfinApi()): TestHarness {
        val dir: File = tempFolder.newFolder()
        return TestHarness(api = api, scheduler = scheduler, stateDir = dir)
    }

    private fun item(
        id: String,
        name: String,
        type: JellyfinItemType = JellyfinItemType.MOVIE,
        rating: String? = "G",
        seriesId: String? = null,
    ) = MediaItem(
        id = id,
        name = name,
        type = type,
        officialRating = rating,
        seriesId = seriesId,
    )

    @Test
    fun kidLibraryIsOnlyVisibleItems() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply {
            gridItems = listOf(
                item("ok", "SpongeBob SquarePants", type = JellyfinItemType.SERIES, rating = "TV-Y7"),
                item("r", "Sponge Horror", rating = "R"),
                item("nr", "Spongy Unrated", rating = null),
                item("g", "Frozen", rating = "G"),
            )
        }
        val h = harness(api)
        val model = h.enter(TestHarness.kid)

        model.searchStore.activate()
        h.settle()

        assertTrue(model.searchStore.kidLibraryLoaded.value)
        assertEquals(setOf("ok", "g"), model.searchStore.kidLibrary.value.map { it.id }.toSet())
    }

    @Test
    fun kidFuzzySearchPaintsLocallyBeforeDebounceAndFindsMisspellings() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply {
            gridItems = listOf(
                item("sb", "SpongeBob SquarePants", type = JellyfinItemType.SERIES, rating = "TV-Y7"),
                item("fz", "Frozen", rating = "G"),
            )
            // Server substring search misses the typo.
            searchItems = emptyList()
        }
        val h = harness(api)
        val model = h.enter(TestHarness.kid)
        model.searchStore.activate()
        h.settle()

        model.search("spongbob")
        // Local fuzzy match paints immediately before the 300ms debounce fires.
        assertEquals(listOf("sb"), model.searchResults.value.map { it.id })
        assertNull(model.searchStore.answeredTerm)

        h.settle()
        assertEquals(listOf("sb"), model.searchResults.value.map { it.id })
        assertEquals("spongbob", model.searchStore.answeredTerm)
        assertNull(model.searchError.value)
    }

    @Test
    fun kidFuzzyResultsMergeWithServerAndFilterBlockedItems() = runTest(scheduler) {
        val sb = item("ok", "SpongeBob SquarePants", type = JellyfinItemType.SERIES, rating = "TV-Y7")
        val horror = item("r", "Sponge Horror", rating = "R")
        val extra = item("g2", "Sponge Adventure", rating = "G")
        val person = item("p1", "Sponge Actor", type = JellyfinItemType.PERSON, rating = null)
        val api = FakeJellyfinApi().apply {
            gridItems = listOf(sb, horror)
            searchItems = listOf(horror, extra, person)
        }
        val h = harness(api)
        val model = h.enter(TestHarness.kid)
        model.searchStore.activate()
        h.settle()

        model.search("spong")
        h.settle()

        assertEquals(listOf("ok", "g2"), model.searchResults.value.map { it.id })
        val sections = SearchGroup.grouped(model.searchResults.value, kid = true)
        assertEquals(listOf(SearchGroup.SHOWS, SearchGroup.MOVIES), sections.map { it.group })
    }

    @Test
    fun kidSearchFallsBackToLocalMatchesWhenServerFails() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply {
            gridItems = listOf(item("fz", "Frozen", rating = "G"))
            searchFailure = IllegalStateException("network down")
        }
        val h = harness(api)
        val model = h.enter(TestHarness.kid)
        model.searchStore.activate()
        h.settle()

        model.search("forzen")
        h.settle()

        assertEquals(listOf("fz"), model.searchResults.value.map { it.id })
        assertNull(model.searchError.value)
        assertEquals("forzen", model.searchStore.answeredTerm)
    }

    @Test
    fun kidRecentActivityFiltersOutBlockedAndNonActivityRows() = runTest(scheduler) {
        val h = harness()
        val model = h.enter(TestHarness.kid)
        val okShow = item("bluey", "Bluey", type = JellyfinItemType.SERIES, rating = "TV-Y")
        val rMovie = item("r1", "Scary", rating = "R")
        val otherMovie = item("g1", "Cars", rating = "G")
        val rows = listOf(
            HomeRow("Continue Watching", listOf(okShow, rMovie), HomeRowKind.KEEP_WATCHING),
            HomeRow("Library", listOf(otherMovie), HomeRowKind.LIBRARY),
        )

        val recent = model.searchStore.recentActivity(rows)
        assertEquals(listOf("bluey"), recent.map { it.id })

        val suggestions = KidSuggestions.build(
            library = listOf(okShow, otherMovie),
            recent = recent,
            favoriteIds = setOf("g1"),
        )
        assertEquals(listOf("bluey"), suggestions.recentlyWatched.map { it.id })
        assertEquals(listOf("g1"), suggestions.favorites.map { it.id })
    }

    @Test
    fun grownUpSearchQueriesTitlesAndPeopleConcurrently() = runTest(scheduler) {
        val movie = item("m1", "Toy Story", type = JellyfinItemType.MOVIE, rating = "G")
        val show = item("s1", "Bluey", type = JellyfinItemType.SERIES, rating = "TV-Y")
        val ep = item("e1", "Pilot", type = JellyfinItemType.EPISODE, rating = null, seriesId = "s1")
        val box = item("c1", "Toy Story Collection", type = JellyfinItemType.BOX_SET, rating = null)
        val person = item("p1", "Tom Hanks", type = JellyfinItemType.PERSON, rating = null)
        val api = FakeJellyfinApi().apply {
            itemsHandler = { query ->
                if (query.includeItemTypes == listOf(JellyfinItemType.PERSON)) {
                    listOf(person)
                } else {
                    listOf(movie, show, ep, box)
                }
            }
        }
        val h = harness(api)
        val model = h.enter(TestHarness.grownUp)

        model.search("tom")
        h.settle()

        assertEquals(setOf("m1", "s1", "e1", "c1", "p1"), model.searchResults.value.map { it.id }.toSet())
        val titlesQuery = api.itemsQueries.first { JellyfinItemType.MOVIE in it.includeItemTypes }
        assertTrue(JellyfinItemType.EPISODE in titlesQuery.includeItemTypes)
        assertTrue(JellyfinItemType.BOX_SET in titlesQuery.includeItemTypes)
        assertEquals(120, titlesQuery.limit)
        val peopleQuery = api.itemsQueries.first { it.includeItemTypes == listOf(JellyfinItemType.PERSON) }
        assertEquals(24, peopleQuery.limit)
        val groups = SearchGroup.grouped(model.searchResults.value, kid = false)
        assertEquals(
            listOf(
                SearchGroup.MOVIES,
                SearchGroup.SHOWS,
                SearchGroup.EPISODES,
                SearchGroup.PEOPLE,
                SearchGroup.COLLECTIONS,
            ),
            groups.map { it.group },
        )
    }

    @Test
    fun grownUpSearchSucceedsWhenPeopleQueryFails() = runTest(scheduler) {
        val movie = item("m1", "Big", type = JellyfinItemType.MOVIE, rating = "PG")
        val api = FakeJellyfinApi().apply {
            itemsHandler = { query ->
                if (query.includeItemTypes == listOf(JellyfinItemType.PERSON)) {
                    throw IllegalStateException("people endpoint failed")
                }
                listOf(movie)
            }
        }
        val h = harness(api)
        val model = h.enter(TestHarness.grownUp)

        model.search("big")
        h.settle()

        assertEquals(listOf("m1"), model.searchResults.value.map { it.id })
        assertNull(model.searchError.value)
    }

    @Test
    fun grownUpSearchFailsWhenTitlesQueryFails() = runTest(scheduler) {
        val person = item("p1", "Tom Hanks", type = JellyfinItemType.PERSON, rating = null)
        val api = FakeJellyfinApi().apply {
            itemsHandler = { query ->
                if (query.includeItemTypes == listOf(JellyfinItemType.PERSON)) {
                    listOf(person)
                } else {
                    throw IllegalStateException("titles failed")
                }
            }
        }
        val h = harness(api)
        val model = h.enter(TestHarness.grownUp)

        model.search("tom")
        h.settle()

        assertEquals("Couldn't search", model.searchError.value)
    }

    @Test
    fun recentSearchesPersistPerProfileForGrownUpsOnlyAndClear() = runTest(scheduler) {
        val h = harness()
        val model = h.enter(TestHarness.grownUp)

        model.searchStore.recordRecentSearch("frozen")
        model.searchStore.recordRecentSearch("cars")
        model.searchStore.recordRecentSearch("Frozen")
        assertEquals(listOf("Frozen", "cars"), model.searchStore.recentSearches.value)

        // Switching to a second grown-up profile isolates recent searches.
        val mom = TestHarness.grownUp.copy(id = "mom", name = "Mom")
        h.enter(mom)
        model.searchStore.loadRecentSearches()
        assertEquals(emptyList<String>(), model.searchStore.recentSearches.value)

        // Switching to a kid profile never loads or stores recent searches.
        h.enter(TestHarness.kid)
        model.searchStore.loadRecentSearches()
        model.searchStore.recordRecentSearch("bluey")
        assertEquals(emptyList<String>(), model.searchStore.recentSearches.value)

        // Returning to dad restores dad's persisted recent searches, and Clear empties them.
        h.enter(TestHarness.grownUp)
        model.searchStore.loadRecentSearches()
        assertEquals(listOf("Frozen", "cars"), model.searchStore.recentSearches.value)
        model.searchStore.clearRecentSearches()
        assertEquals(emptyList<String>(), model.searchStore.recentSearches.value)
    }

    @Test
    fun episodeSubCaptionFormatsSeasonAndEpisode() {
        val ep = MediaItem(
            id = "e1",
            name = "Keepy Uppy",
            type = JellyfinItemType.EPISODE,
            seriesName = "Bluey",
            parentIndexNumber = 1,
            indexNumber = 3,
        )
        assertEquals("S1, E3 \u00b7 Keepy Uppy", app.finlet.android.ui.search.episodeSearchSubCaption(ep))
        val unnumbered = ep.copy(parentIndexNumber = null, indexNumber = null)
        assertEquals("Keepy Uppy", app.finlet.android.ui.search.episodeSearchSubCaption(unnumbered))
    }

    @Test
    fun returningWithSameAnsweredTermDoesNotRerunSearch() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply {
            searchItems = listOf(item("fz", "Frozen", rating = "G"))
        }
        val h = harness(api)
        val model = h.enter(TestHarness.grownUp)

        model.search("frozen")
        h.settle()
        val queriesAfterFirst = api.itemsQueries.size

        // Simulates returning from Detail and re-presenting the same query.
        model.search("frozen")
        h.settle()
        assertEquals(queriesAfterFirst, api.itemsQueries.size)
        assertEquals(listOf("fz"), model.searchResults.value.map { it.id })

        // Explicit retry (force = true) does re-run the search.
        model.searchStore.search("frozen", force = true)
        h.settle()
        assertTrue(api.itemsQueries.size > queriesAfterFirst)
    }

    @Test
    fun comingBackDoesNotRefetchOrRerunSearchAfterSettled() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply {
            gridItems = listOf(item("fz", "Frozen", rating = "G"))
            searchItems = listOf(item("fz", "Frozen", rating = "G"))
        }
        val h = harness(api)
        val model = h.enter(TestHarness.kid)

        model.searchStore.activate()
        h.settle()
        model.search("frozen")
        h.settle()
        val queriesBeforeReturn = api.itemsQueries.size

        // Returning from Detail re-runs the screen's activate().
        model.searchStore.activate()
        h.settle()
        assertEquals(queriesBeforeReturn, api.itemsQueries.size)
    }

    @Test
    fun voiceSearchSpokenPhraseMatchesKidLibrary() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply {
            gridItems = listOf(item("fz", "Frozen", rating = "G"))
            searchItems = emptyList()
        }
        val h = harness(api)
        val model = h.enter(TestHarness.kid)
        model.searchStore.activate()
        h.settle()

        val heard = app.finlet.android.ui.voiceSearchQuery(listOf("  the frozen movie  "))
        assertEquals("the frozen movie", heard)
        heard?.let(model::search)
        h.settle()

        assertEquals("the frozen movie", model.searchQuery.value)
        assertEquals(listOf("fz"), model.searchResults.value.map { it.id })
    }

    // Whose search it is

    @Test
    fun aProfileTakesOverBeforeItsSessionIsEnteredAndInheritsNothing() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply { searchItems = listOf(item("r", "Saw", rating = "R")) }
        val h = harness(api)
        val model = h.enter(TestHarness.grownUp)
        model.search("saw")
        h.settle()
        model.searchStore.recordRecentSearch("saw")

        // The stored-token path: the profile is live, its session not entered.
        h.enter(TestHarness.grownUp.copy(id = "mom", name = "Mom"))
        assertTrue("the old one's is not drawn", model.searchStore.owner.value != model.searchOwner())
        model.searchStore.activate()
        assertEquals(model.searchOwner(), model.searchStore.owner.value)
        assertEquals("", model.searchQuery.value)
        assertEquals(emptyList<MediaItem>(), model.searchResults.value)
        assertEquals(emptyList<String>(), model.searchStore.recentSearches.value)

        model.searchStore.recordRecentSearch("cars")
        h.enter(TestHarness.grownUp)
        model.searchStore.activate()
        assertEquals("each keeps their own", listOf("saw"), model.searchStore.recentSearches.value)
    }

    @Test
    fun anAnswerForTheLastProfileNeverLands() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply {
            searchItems = listOf(item("g", "Cars"))
            searchDelayMillis = 5_000L
        }
        val h = harness(api)
        val model = h.enter(TestHarness.grownUp)
        model.search("cars")
        scheduler.advanceTimeBy(1_000)

        h.enter(TestHarness.kid)
        h.settle()
        assertEquals(emptyList<MediaItem>(), model.searchResults.value)
        assertNull(model.searchStore.answeredTerm)
    }

    @Test
    fun theLastProfilesRefusedSearchDoesNotSignOutThisOne() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply {
            searchFailure = JellyfinException.Http(401)
            searchDelayMillis = 5_000L
        }
        val h = harness(api)
        val model = h.enter(TestHarness.grownUp)
        model.search("cars")
        scheduler.advanceTimeBy(1_000)

        h.enter(TestHarness.kid)
        h.settle()
        assertEquals(TestHarness.kid, h.session.profile.value)
    }

    @Test
    fun nobodySignedInSearchesNothing() = runTest(scheduler) {
        val api = FakeJellyfinApi()
        val h = harness(api)
        h.goOnline()
        val before = api.itemsQueries.size
        h.model.search("frozen")
        h.settle()
        assertEquals(before, api.itemsQueries.size)
        assertFalse(h.model.searchBusy.value)
    }

    @Test
    fun aKidsSearchAsksForNoPeopleEpisodesOrCollections() = runTest(scheduler) {
        val api = FakeJellyfinApi()
        val h = harness(api)
        val model = h.enter(TestHarness.kid)
        model.searchStore.activate()
        model.search("tom")
        h.settle()
        val allowed = setOf(JellyfinItemType.MOVIE, JellyfinItemType.SERIES, JellyfinItemType.VIDEO)
        val asked = api.itemsQueries.flatMap { it.includeItemTypes }.toSet()
        assertTrue(asked.isNotEmpty() && allowed.containsAll(asked))
    }

    @Test
    fun aPersonResultOpensTheirPageForGrownUpsOnly() = runTest(scheduler) {
        val person = item("p1", "Tom Hanks", type = JellyfinItemType.PERSON, rating = null)
        val h = harness()
        DiscoveryNav.target.value = null
        h.enter(TestHarness.kid).openPersonResult(person)
        assertNull(DiscoveryNav.target.value)

        val model = h.enter(TestHarness.grownUp)
        model.openPersonResult(item("m1", "Big"))
        assertNull("not a person", DiscoveryNav.target.value)
        model.openPersonResult(person)
        assertEquals(DiscoveryTarget(DiscoveryTarget.Kind.PERSON, "p1", "Tom Hanks"), DiscoveryNav.target.value)
        DiscoveryNav.target.value = null
    }

    // The kid's library

    @Test
    fun anotherCapLoadsTheLibraryAndTheSearchAgain() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply {
            gridItems = listOf(item("y", "Cars", rating = "TV-Y"), item("pg", "Cars at War", rating = "PG"))
            searchItems = gridItems
        }
        val h = harness(api)
        val model = h.enter(TestHarness.kid)
        model.setKidRating("k1", KidRating.TV_Y)
        model.searchStore.activate()
        h.settle()
        model.search("cars")
        h.settle()
        assertEquals(listOf("y"), model.searchResults.value.map { it.id })

        model.setKidRating("k1", KidRating.PG)
        assertTrue("nothing of the old cap's is drawn", model.searchStore.owner.value != model.searchOwner())
        model.searchStore.activate()
        h.settle()
        assertEquals(listOf("y", "pg"), model.searchStore.kidLibrary.value.map { it.id })
        assertEquals(listOf("y", "pg"), model.searchResults.value.map { it.id })
        assertEquals("cars", model.searchQuery.value)

        model.setKidRating("k1", KidRating.TV_Y)
        model.searchStore.activate()
        h.settle()
        assertEquals(listOf("y"), model.searchStore.kidLibrary.value.map { it.id })
        assertEquals(listOf("y"), model.searchResults.value.map { it.id })
    }

    @Test
    fun aLibraryThatFailedIsTriedAgainNextTime() = runTest(scheduler) {
        var down = true
        val api = FakeJellyfinApi().apply {
            itemsHandler = { if (down) throw IllegalStateException("down") else listOf(item("g", "Cars")) }
        }
        val h = harness(api)
        val model = h.enter(TestHarness.kid)
        model.searchStore.activate()
        h.settle()
        assertTrue("no longer loading", model.searchStore.kidLibraryLoaded.value)
        assertEquals(emptyList<MediaItem>(), model.searchStore.kidLibrary.value)

        down = false
        model.searchStore.activate()
        h.settle()
        assertEquals(listOf("g"), model.searchStore.kidLibrary.value.map { it.id })
    }

    @Test
    fun aResetUnderAnOpenScreenAsksItToLoadAgain() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply { gridItems = listOf(item("g", "Cars")) }
        val h = harness(api)
        val model = h.enter(TestHarness.kid)
        model.searchStore.activate()
        h.settle()
        val resets = model.searchStore.resets.value

        model.searchStore.reset()
        assertTrue(model.searchStore.resets.value > resets)
        assertFalse(model.searchStore.kidLibraryLoaded.value)
        model.searchStore.activate()
        h.settle()
        assertEquals(listOf("g"), model.searchStore.kidLibrary.value.map { it.id })
    }

    // One answer per query

    @Test
    fun typingOnAndBackKeepsTheAnswerAndDropsTheOther() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply {
            itemsHandler = { query ->
                if (JellyfinItemType.PERSON in query.includeItemTypes) emptyList() else listOf(item(query.searchTerm.orEmpty(), "hit"))
            }
        }
        val h = harness(api)
        val model = h.enter(TestHarness.grownUp)
        model.search("frozen")
        h.settle()

        model.search("frozenx")
        scheduler.advanceTimeBy(100)
        model.search("frozen")
        assertFalse(model.searchBusy.value)
        h.settle()
        assertEquals(listOf("frozen"), model.searchResults.value.map { it.id })
        assertEquals("frozen", model.searchStore.answeredTerm)
    }

    @Test
    fun aTrailingSpaceIsTheSameSearch() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply { searchItems = listOf(item("fz", "Frozen")) }
        val h = harness(api)
        val model = h.enter(TestHarness.grownUp)
        model.search("frozen")
        scheduler.advanceTimeBy(299)
        model.search("frozen ")
        scheduler.advanceTimeBy(2)
        assertEquals("not started over", 2, api.itemsQueries.count { it.searchTerm == "frozen" })
        h.settle()
        assertEquals("frozen ", model.searchQuery.value)
    }

    // Card menus

    @Test
    fun aRefusedWatchedMarkGoesBackAndSaysSo() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply {
            searchItems = listOf(item("fz", "Frozen"))
            markPlayedFailure = IllegalStateException("refused")
        }
        val h = harness(api)
        val model = h.enter(TestHarness.grownUp)
        model.search("frozen")
        h.settle()
        val shown = model.searchResults.value.single()
        assertEquals(listOf(CardAction.MARK_WATCHED, CardAction.ADD_FAVORITE), model.cardActions(shown))

        model.performCardAction(CardAction.MARK_WATCHED, shown)
        assertEquals(true, model.searchResults.value.single().userData?.played)
        assertEquals("a menu opened on the old copy knows", CardAction.MARK_UNWATCHED, model.cardActions(shown).first())
        h.settle()
        assertEquals(shown, model.searchResults.value.single())
        assertEquals(DetailCopy.WATCHED_SYNC_FAILED, model.error.value)
    }
}
