package app.finlet.android

import app.finlet.android.data.JellyfinApi
import app.finlet.android.session.NoParentGate
import app.finlet.android.session.SessionStore
import app.finlet.core.connection.AddressType
import app.finlet.core.connection.ServerAddress
import app.finlet.core.connection.ServerDiscovery
import app.finlet.core.connection.ServerRecord
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSourceInfo
import app.finlet.core.jellyfin.PersonInfo
import app.finlet.core.jellyfin.PlaybackInfoResponse
import app.finlet.core.jellyfin.PublicSystemInfo
import app.finlet.core.jellyfin.QueryFilters
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.library.HomeRowCuration
import app.finlet.core.parental.KidRating
import app.finlet.core.parental.CurfewWindow
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import app.finlet.android.ui.ShellTab
import java.io.File
import java.time.Instant
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelParityTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var dispatcher: TestDispatcher

    @Before fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test fun canceledServerResponseCannotAdvanceOrClearNewAttempt() = runTest {
        val firstResponse = CompletableDeferred<Unit>()
        val secondResponse = CompletableDeferred<Unit>()
        val fake = FakeJellyfinApi().apply {
            publicInfoHandler = { url, _ ->
                if (url.host == "first.test") {
                    // Model a response that arrives after the caller cancels.
                    withContext(NonCancellable) { firstResponse.await() }
                } else {
                    secondResponse.await()
                }
                PublicSystemInfo(id = url.host, serverName = url.host)
            }
        }
        val harness = harness(fake, testScheduler)
        val model = harness.model

        model.connectTo("first.test")
        testScheduler.runCurrent()
        assertTrue(model.busy.value)
        harness.session.connectError.value = "old error"
        model.cancelConnect()
        assertFalse(model.busy.value)
        assertNull(harness.session.connectError.value)
        assertTrue(harness.session.showServerSetup.value)

        model.connectTo("second.test")
        testScheduler.runCurrent()
        assertTrue(model.busy.value)
        firstResponse.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(model.busy.value)
        assertNull(harness.session.activeServerId.value)
        assertFalse(harness.session.showProfilePicker.value)

        secondResponse.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertFalse(model.busy.value)
        assertEquals("second.test", harness.session.activeServerId.value)
        assertTrue(harness.session.showProfilePicker.value)
    }

    @Test fun kidWithNoRatingEntrySeesPgOnlyAcrossRowsSearchDetailAndPlay() = runTest {
        val fake = FakeJellyfinApi()
        val kid = user("kid", grownUp = false)
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(kid)

        val pg = item("pg", "PG movie", "PG")
        val tv14 = item("tv14", "TV-14 movie", "TV-14")
        fake.latestItems = listOf(pg, tv14)
        fake.searchItems = listOf(pg, tv14)
        fake.fullItems[pg.id] = pg
        fake.similar[pg.id] = listOf(pg.copy(id = "similar-pg"), tv14.copy(id = "similar-tv14"))

        model.refreshHome()
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("PG movie"), model.rows.value.flatMap { it.items }.map { it.name })

        model.search("movie")
        testScheduler.advanceTimeBy(301)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("PG movie"), model.searchResults.value.map { it.name })

        model.openDetail(pg)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("PG movie"), model.detail.value?.similar?.map { it.name })

        model.play(tv14)
        assertTrue(model.error.value?.contains("isn't available") == true)
        assertNull(model.playing.value)
    }

    @Test fun browseMovieCountMatchesRecursiveGridInsteadOfLibraryChildCount() = runTest {
        val fake = FakeJellyfinApi()
        fake.views = listOf(item("movies", "Movies", null, collectionType = "movies")
            .copy(childCount = 1))
        val movies = (1..8).map { item("movie-$it", "Movie $it", "PG") }
        fake.itemsByParent["movies"] = movies
        fake.itemCountHandler = { if (it.parentId == "movies") movies.size else null }
        val harness = harness(fake, testScheduler)
        harness.enter(user("adult", grownUp = true))

        harness.model.refreshHome()
        testScheduler.advanceUntilIdle()
        harness.model.openGrid(GridSpec("Movies", GridKind.Library("movies", "movies")))
        testScheduler.advanceUntilIdle()

        assertEquals(movies.size, harness.model.libraryCounts.value["movies"])
        assertEquals(movies.size, harness.model.grid.value?.items?.size)
        val countQuery = fake.itemCountQueries.single { it.parentId == "movies" }
        val gridQuery = fake.itemsQueries.last { it.parentId == "movies" }
        assertEquals(gridQuery, countQuery)
    }

    @Test fun explicitKidCapStillOverridesDefaultPg() = runTest {
        val fake = FakeJellyfinApi()
        val kid = user("kid", grownUp = false)
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(kid)
        model.setKidRating(kid.id, KidRating.TV_Y7)

        fake.latestItems = listOf(item("y7", "Y7 show", "TV-Y7"), item("pg", "PG movie", "PG"))

        model.refreshHome()
        testScheduler.advanceUntilIdle()

        assertEquals(listOf("Y7 show"), model.rows.value.flatMap { it.items }.map { it.name })
    }

    @Test fun unratedExtraInheritsParentRatingForKid() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("kid", grownUp = false))

        val parent = item("parent", "PG parent", "PG")
        val unrated = item("unrated", "Unrated extra", null)
        val ratedPg = item("rated-pg", "Rated PG extra", "PG")
        val ratedR = item("rated-r", "Rated R extra", "R")
        fake.fullItems[parent.id] = parent
        fake.extras[parent.id] = listOf(unrated, ratedPg, ratedR)

        model.openDetail(parent)
        testScheduler.advanceUntilIdle()

        assertEquals(
            listOf("Unrated extra", "Rated PG extra"),
            model.detail.value?.extras?.map { it.name },
        )
    }

    @Test fun grownUpSeesUnratedExtraAndRatedExtraUsesOwnRating() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))

        val parent = item("parent", "R parent", "R")
        fake.fullItems[parent.id] = parent
        fake.extras[parent.id] = listOf(
            item("unrated", "Unrated extra", null),
            item("rated-pg", "Rated PG extra", "PG"),
            item("rated-r", "Rated R extra", "R"),
        )

        model.openDetail(parent)
        testScheduler.advanceUntilIdle()

        assertEquals(
            listOf("Unrated extra", "Rated PG extra", "Rated R extra"),
            model.detail.value?.extras?.map { it.name },
        )
    }

    @Test fun playChokeInheritsSeriesRatingForRawUnratedEpisode() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("kid", grownUp = false))
        fake.fullItems["series"] = item(
            id = "series",
            name = "Blocked series",
            rating = "TV-MA",
            type = JellyfinItemType.SERIES,
        )
        val episode = item(
            id = "episode",
            name = "Raw unrated episode",
            rating = null,
            type = JellyfinItemType.EPISODE,
            seriesId = "series",
        )

        model.play(episode)
        testScheduler.advanceUntilIdle()

        assertTrue(model.error.value?.contains("isn't available") == true)
        assertNull(model.playing.value)
    }

    @Test fun playChokeInheritsDetailParentRatingForRawUnratedExtra() = runTest {
        val fake = FakeJellyfinApi()
        val kid = user("kid", grownUp = false)
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(kid)
        val parent = item("parent", "PG parent", "PG")
        val rawExtra = item("extra", "Raw unrated extra", null)
        fake.fullItems[parent.id] = parent
        fake.extras[parent.id] = listOf(rawExtra)
        model.openDetail(parent)
        testScheduler.advanceUntilIdle()

        // Tighten the cap after detail inherited PG onto the unrated extra.
        model.setKidRating(kid.id, KidRating.TV_Y)
        model.play(rawExtra)
        testScheduler.advanceUntilIdle()

        assertTrue(model.error.value?.contains("isn't available") == true)
        assertNull(model.playing.value)
    }

    @Test fun curfewBlockedPlaySetsPanelAndOverridePlaysBlockedItem() = runTest {
        val fake = FakeJellyfinApi()
        val kid = user("kid", grownUp = false)
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(kid)
        model.localTimeNow = { LocalTime.of(21, 0) }
        model.elapsedNowMs = { 1_000L }
        model.setKidCurfew(kid.id, CurfewWindow(enabled = true, startMinute = 7 * 60, endMinute = 19 * 60))

        val blocked = item("pg", "Late movie", "PG")
        model.play(blocked)
        testScheduler.advanceUntilIdle()

        assertEquals(blocked, model.curfewBlocked.value)
        assertNull(model.playing.value)

        model.grantCurfewExemption()
        testScheduler.advanceUntilIdle()

        assertNull(model.curfewBlocked.value)
        assertEquals("Late movie", model.playing.value?.item?.name)
    }

    @Test fun homeHeroPrefersKeepWatchingThenNextUpAndSurpriseUsesVisibleItems() = runTest {
        val fake = FakeJellyfinApi()
        val kid = user("kid", grownUp = false)
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(kid)
        model.rows.value = listOf(
            HomeRow("Keep Watching", listOf(item("r", "Blocked", "R")), HomeRowKind.KEEP_WATCHING),
            HomeRow("Next Up", listOf(item("pg", "Allowed", "PG")), HomeRowKind.NEXT_UP),
        )

        assertEquals("Allowed", model.continueWatchingTarget()?.name)
        assertTrue(model.surpriseMe(nowMs = 3_000L))
        testScheduler.advanceUntilIdle()

        assertEquals("Allowed", model.playing.value?.item?.name)
    }

    @Test fun serverHomeRowCurationReordersGenreLibraryAndTagRows() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("kid", grownUp = false))
        val movies = item("movies", "Movies", null, collectionType = "movies")
        fake.views = listOf(movies, item("tv", "TV Shows", null, collectionType = "tvshows"))
        fake.filters = QueryFilters(genres = listOf("Comedy"), tags = listOf("Space"))
        fake.itemsByGenre["Comedy"] = listOf(item("comedy", "Comedy Pick", "PG"))
        fake.itemsByParent[movies.id] = listOf(item("movie", "Movie Pick", "PG"))
        fake.itemsByTag["Space"] = listOf(item("space", "Space Pick", "PG"))
        fake.customPrefs[HomeRowCuration.CUSTOM_PREF_KEY] = HomeRowCuration(
            entries = listOf(
                HomeRowCuration.Entry(HomeRowCuration.Kind.GENRE, "Comedy"),
                HomeRowCuration.Entry(HomeRowCuration.Kind.LIBRARY, "movies"),
                HomeRowCuration.Entry(HomeRowCuration.Kind.TAG, "Space"),
            ),
            updatedAt = Instant.parse("2026-09-20T12:00:00Z"),
        ).encodedString()

        model.refreshHome()
        testScheduler.advanceUntilIdle()

        assertEquals(listOf("Comedy", "New in Movies", "Space"), model.rows.value.map { it.title })
    }

    @Test fun cachedHomeRowsRenderBeforeFirstFetchReturns() = runTest {
        val fake = FakeJellyfinApi().apply { viewsDelayMillis = 60_000L }
        val harness = harness(fake, testScheduler)
        val model = harness.model
        val kid = user("kid", grownUp = false)
        harness.enter(kid)
        val cacheKey = PersistenceKeys.userKey(
            PersistenceKeys.CACHED_HOME_ROWS,
            "server",
            kid.id,
        )
        harness.persistence.save(
            cacheKey,
            ListSerializer(HomeRow.serializer()),
            listOf(HomeRow("Cached", listOf(item("cached", "Cached Movie", "PG")))),
        )

        model.refreshHome()
        runCurrent()

        assertEquals(listOf("Cached"), model.rows.value.map { it.title })
        assertTrue(model.busy.value)
    }

    @Test fun tabOrderAndRouteStacksMatchFinletTVShape() = runTest {
        assertEquals(
            listOf(ShellTab.HOME, ShellTab.BROWSE, ShellTab.LIVE_TV, ShellTab.SEARCH, ShellTab.SAVED, ShellTab.SETTINGS),
            ShellTab.entries,
        )
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val first = item("first", "First", "PG")
        val second = item("second", "Second", "PG")
        fake.fullItems[first.id] = first
        fake.fullItems[second.id] = second

        model.openDetail(first)
        testScheduler.advanceUntilIdle()
        model.openDetail(second)
        testScheduler.advanceUntilIdle()
        assertEquals("Second", model.detail.value?.item?.name)

        model.closeDetail()
        assertEquals("First", model.detail.value?.item?.name)
        model.closeDetail()
        assertNull(model.detail.value)
    }

    @Test fun searchFailureKeepsStaleResultsAndSetsError() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))

        val found = item("m1", "Moana", "PG")
        fake.searchItems = listOf(found)
        model.search("moa")
        testScheduler.advanceTimeBy(301)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("Moana"), model.searchResults.value.map { it.name })
        assertNull(model.searchError.value)

        fake.searchFailure = IllegalStateException("down")
        model.search("frozen")
        testScheduler.advanceTimeBy(301)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("Moana"), model.searchResults.value.map { it.name })
        assertEquals("Couldn't search", model.searchError.value)

        fake.searchFailure = null
        fake.searchItems = emptyList()
        model.search("xyzzy")
        testScheduler.advanceTimeBy(301)
        testScheduler.advanceUntilIdle()
        assertTrue(model.searchResults.value.isEmpty())
        assertNull(model.searchError.value)
    }

    @Test fun retryingFailedSearchWithSameQueryReplacesStaleResults() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))

        fake.searchItems = listOf(item("old", "Old hit", "PG"))
        model.search("old")
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("Old hit"), model.searchResults.value.map { it.name })

        fake.searchFailure = IllegalStateException("down")
        model.search("frozen")
        testScheduler.advanceUntilIdle()
        assertEquals("frozen", model.searchQuery.value)
        assertEquals(listOf("Old hit"), model.searchResults.value.map { it.name })
        assertEquals("Couldn't search", model.searchError.value)
        assertFalse(model.searchBusy.value)

        fake.searchFailure = null
        fake.searchItems = listOf(item("new", "New hit", "PG"))
        fake.searchDelayMillis = 1_000L
        model.search(model.searchQuery.value) // Same query used by the Retry action.
        assertEquals("frozen", model.searchQuery.value)
        assertNull(model.searchError.value)
        assertTrue(model.searchBusy.value)
        assertEquals(listOf("Old hit"), model.searchResults.value.map { it.name })

        testScheduler.advanceTimeBy(300)
        testScheduler.runCurrent()
        assertEquals(
            listOf("old", "frozen", "frozen"),
            fake.itemsQueries
                .filter { it.includeItemTypes != listOf(JellyfinItemType.PERSON) }
                .mapNotNull { it.searchTerm },
        )
        assertTrue(model.searchBusy.value)
        assertEquals(listOf("Old hit"), model.searchResults.value.map { it.name })
        testScheduler.advanceTimeBy(999)
        testScheduler.runCurrent()
        assertTrue(model.searchBusy.value)
        assertNull(model.searchError.value)
        assertEquals(listOf("Old hit"), model.searchResults.value.map { it.name })

        testScheduler.advanceTimeBy(1)
        testScheduler.runCurrent()
        assertFalse(model.searchBusy.value)
        assertNull(model.searchError.value)
        assertEquals(listOf("New hit"), model.searchResults.value.map { it.name })
    }

    @Test fun searchStaysBusyThroughDebounceAndRequestThenSettlesEmpty() = runTest {
        val fake = FakeJellyfinApi().apply { searchDelayMillis = 1_000L }
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))

        model.search("missing")
        assertTrue(model.searchBusy.value)
        assertTrue(model.searchResults.value.isEmpty())
        testScheduler.advanceTimeBy(300)
        testScheduler.runCurrent()
        assertTrue(model.searchBusy.value)
        testScheduler.advanceTimeBy(999)
        testScheduler.runCurrent()
        assertTrue(model.searchBusy.value)

        testScheduler.advanceTimeBy(1)
        testScheduler.runCurrent()
        assertFalse(model.searchBusy.value)
        assertTrue(model.searchResults.value.isEmpty())
        assertNull(model.searchError.value)
    }

    @Test fun searchFailureWithNoResultsStopsLoadingAndShowsError() = runTest {
        val fake = FakeJellyfinApi().apply { searchFailure = IllegalStateException("down") }
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))

        model.search("missing")
        assertTrue(model.searchBusy.value)
        testScheduler.advanceUntilIdle()

        assertFalse(model.searchBusy.value)
        assertTrue(model.searchResults.value.isEmpty())
        assertEquals("Couldn't search", model.searchError.value)
    }

    @Test fun supersededSearchCannotClearNewQueryLoading() = runTest {
        val fake = FakeJellyfinApi().apply { searchDelayMillis = 10_000L }
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))

        model.search("first")
        testScheduler.advanceTimeBy(300)
        testScheduler.runCurrent()
        model.search("second")
        testScheduler.runCurrent() // Run the cancelled first request's finally block.
        assertEquals("second", model.searchQuery.value)
        assertTrue(model.searchBusy.value)
        assertNull(model.searchError.value)

        fake.searchDelayMillis = 0L
        testScheduler.advanceUntilIdle()
        assertFalse(model.searchBusy.value)
    }

    @Test fun gridArrangementSortAndFacetsAfterRatingFilter() = runTest {
        val fake = FakeJellyfinApi()
        val kid = user("kid", grownUp = false)
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(kid)

        val pg = item("pg", "PG Adventure", "PG").copy(genres = listOf("Adventure"))
        val tv14 = item("tv14", "TV-14 Action", "TV-14").copy(genres = listOf("Action"))
        val newer = item("new", "Newer PG", "PG").copy(
            genres = listOf("Comedy"),
            dateCreated = "2024-01-01T00:00:00Z",
            productionYear = 2024,
        )
        val older = item("old", "Older PG", "PG").copy(
            genres = listOf("Comedy"),
            dateCreated = "2010-01-01T00:00:00Z",
            productionYear = 2010,
        )
        fake.gridItems = listOf(pg, tv14, newer, older)

        model.openGrid(GridSpec("All", GridKind.Everything))
        testScheduler.advanceUntilIdle()
        val state = model.grid.value!!
        assertEquals(listOf("pg", "new", "old"), state.items.map { it.id })
        assertEquals(listOf("Adventure", "Comedy"), state.genreFacets)
        assertFalse(state.genreFacets.contains("Action"))

        model.setGridArrangement(
            app.finlet.core.library.GridArrangement(
                sort = app.finlet.core.library.GridSort.RECENTLY_ADDED,
            )
        )
        assertEquals(listOf("new", "old", "pg"), model.grid.value!!.arrangedItems.map { it.id })
    }

    @Test fun reopenedGridIgnoresOldSuccessWhileNewRequestLoads() = runTest {
        val first = CompletableDeferred<List<MediaItem>>()
        val second = CompletableDeferred<List<MediaItem>>()
        var calls = 0
        val fake = FakeJellyfinApi().apply {
            itemsHandler = { query ->
                if (query.sortBy == "SortName") {
                    calls++
                    withContext(NonCancellable) {
                        if (calls == 1) first.await() else second.await()
                    }
                } else emptyList()
            }
        }
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val spec = GridSpec("All", GridKind.Everything)

        model.openGrid(spec)
        testScheduler.runCurrent()
        model.closeGrid()
        model.openGrid(spec)
        testScheduler.runCurrent()
        assertEquals(2, calls)

        first.complete(listOf(item("old", "Old", "PG")))
        testScheduler.runCurrent()
        assertTrue(model.grid.value!!.busy)
        assertTrue(model.grid.value!!.items.isEmpty())
        assertNull(model.grid.value!!.error)

        second.complete(listOf(item("new", "New", "PG")))
        testScheduler.advanceUntilIdle()
        assertFalse(model.grid.value!!.busy)
        assertEquals(listOf("new"), model.grid.value!!.items.map { it.id })
        assertNull(model.grid.value!!.error)
    }

    @Test fun failedGridRetryKeepsCardsAndArrangementWithoutPushingAnotherGrid() = runTest {
        var calls = 0
        val old = item("old", "Old comedy", "PG").copy(genres = listOf("Comedy"))
        val fresh = item("fresh", "Fresh comedy", "PG").copy(genres = listOf("Comedy"))
        val fake = FakeJellyfinApi().apply {
            itemsHandler = { query ->
                if (query.sortBy == "SortName") {
                    calls++
                    when (calls) {
                        1 -> listOf(old)
                        2 -> error("temporarily unavailable")
                        else -> listOf(fresh)
                    }
                } else emptyList()
            }
        }
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val spec = GridSpec("All", GridKind.Everything)
        val arrangement = app.finlet.core.library.GridArrangement(
            sort = app.finlet.core.library.GridSort.RELEASE_YEAR,
            genre = "Comedy",
        )

        model.openGrid(spec)
        testScheduler.advanceUntilIdle()
        model.setGridArrangement(arrangement)
        model.retryGrid()
        testScheduler.advanceUntilIdle()
        assertEquals(2, calls)
        assertEquals(spec, model.grid.value!!.spec)
        assertEquals(arrangement, model.grid.value!!.arrangement)
        assertEquals(listOf("old"), model.grid.value!!.items.map { it.id })
        assertFalse(model.grid.value!!.busy)
        assertTrue(model.grid.value!!.error != null)

        model.retryGrid()
        assertTrue(model.grid.value!!.busy)
        assertNull(model.grid.value!!.error)
        assertEquals(listOf("old"), model.grid.value!!.arrangedItems.map { it.id })
        testScheduler.advanceUntilIdle()
        assertEquals(3, calls)
        assertEquals(spec, model.grid.value!!.spec)
        assertEquals(arrangement, model.grid.value!!.arrangement)
        assertEquals(listOf("fresh"), model.grid.value!!.arrangedItems.map { it.id })
        assertFalse(model.grid.value!!.busy)
        assertNull(model.grid.value!!.error)

        model.closeGrid()
        assertNull(model.grid.value)
    }

    @Test fun reopenedGridAfterProfileSwitchIgnoresOldFailure() = runTest {
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<List<MediaItem>>()
        var calls = 0
        val fake = FakeJellyfinApi().apply {
            itemsHandler = { query ->
                if (query.sortBy == "SortName") {
                    calls++
                    if (calls == 1) {
                        withContext(NonCancellable) { first.await() }
                        error("old request failed")
                    }
                    second.await()
                } else emptyList()
            }
        }
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val spec = GridSpec("All", GridKind.Everything)

        model.openGrid(spec)
        testScheduler.runCurrent()
        model.closeGrid()
        harness.enter(user("kid", grownUp = false))
        val entered = launch { harness.session.onSessionEntered() }
        testScheduler.runCurrent()
        model.openGrid(spec)
        testScheduler.runCurrent()
        assertEquals(2, calls)

        first.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(model.grid.value!!.busy)
        assertTrue(model.grid.value!!.items.isEmpty())
        assertNull(model.grid.value!!.error)

        second.complete(listOf(item("kid", "Kid movie", "PG")))
        testScheduler.advanceUntilIdle()
        assertFalse(model.grid.value!!.busy)
        assertEquals(listOf("kid"), model.grid.value!!.items.map { it.id })
        assertNull(model.grid.value!!.error)
        entered.cancel()
    }

    @Test fun openDetailFromGridRemembersFocusRestoreId() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val a = item("a", "A", "PG")
        val b = item("b", "B", "PG")
        fake.gridItems = listOf(a, b)
        fake.fullItems[a.id] = a
        fake.fullItems[b.id] = b

        model.openGrid(GridSpec("All", GridKind.Everything))
        testScheduler.advanceUntilIdle()
        model.openDetail(b)
        testScheduler.advanceUntilIdle()
        assertEquals("b", model.grid.value?.focusRestoreItemId)

        // Similar → Detail(A) must not overwrite the grid's restore id.
        model.openDetail(a)
        testScheduler.advanceUntilIdle()
        assertEquals("b", model.grid.value?.focusRestoreItemId)

        model.closeDetail()
        model.closeDetail()
        assertEquals("b", model.grid.value?.focusRestoreItemId)
        model.clearGridFocusRestore()
        assertNull(model.grid.value?.focusRestoreItemId)
    }

    @Test fun kidBrowseSeesLibrariesIncludingBoxsets() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("kid", grownUp = false))

        fake.views = listOf(
            item("m", "Movies", null, collectionType = "movies"),
            item("t", "TV", null, collectionType = "tvshows"),
            item("c", "Collections", null, collectionType = "boxsets"),
            item("other", "Other", null, collectionType = "music"),
        )
        model.refreshHome()
        testScheduler.advanceUntilIdle()

        val libraries = app.finlet.android.ui.browseLibraries(model.views.value)
        assertEquals(listOf("Movies", "TV", "Collections"), libraries.map { it.name })
    }

    @Test fun seriesAndCollectionPlayTargetsMatchForkRules() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(user("adult", grownUp = true))

        val series = item("series", "Show", "PG", type = JellyfinItemType.SERIES)
        val e1 = item("e1", "Ep1", "PG", type = JellyfinItemType.EPISODE, seriesId = "series")
            .copy(indexNumber = 1, userData = UserItemData(played = true))
        val e2 = item("e2", "Ep2", "PG", type = JellyfinItemType.EPISODE, seriesId = "series")
            .copy(
                indexNumber = 2,
                runTimeTicks = 10_000_000L * 100,
                userData = UserItemData(playbackPositionTicks = 10_000_000L * 40),
            )
        val e3 = item("e3", "Ep3", "PG", type = JellyfinItemType.EPISODE, seriesId = "series")
            .copy(indexNumber = 3)
        fake.fullItems[series.id] = series
        fake.episodesBySeries[series.id] = listOf(e1, e2, e3)

        model.play(series)
        testScheduler.advanceUntilIdle()
        assertEquals("e2", model.playing.value?.item?.id)

        val box = item("box", "Collection", "PG", type = JellyfinItemType.BOX_SET)
        val m1 = item("m1", "One", "PG").copy(userData = UserItemData(played = true))
        val m2 = item("m2", "Two", "PG")
        fake.fullItems[box.id] = box
        fake.itemsByParent[box.id] = listOf(m1, m2)
        model.play(box)
        testScheduler.advanceUntilIdle()
        assertEquals("m2", model.playing.value?.item?.id)

        fake.itemsByParent[box.id] = listOf(m1, m2.copy(userData = UserItemData(played = true)))
        model.play(box)
        testScheduler.advanceUntilIdle()
        assertEquals("m1", model.playing.value?.item?.id)
    }

    @Test fun unknownOrBlockedDetailRendersUnavailable() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("kid", grownUp = false))

        model.openDetailById("missing")
        testScheduler.advanceUntilIdle()
        assertTrue(model.detail.value?.unavailable == true)

        val blocked = item("r", "R movie", "R")
        fake.fullItems[blocked.id] = blocked
        model.openDetail(blocked)
        testScheduler.advanceUntilIdle()
        assertTrue(model.detail.value?.unavailable == true)
    }

    @Test fun boxSetDetailLoadsMemberRow() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val box = item("box", "Collection", "PG", type = JellyfinItemType.BOX_SET)
        fake.fullItems[box.id] = box
        fake.itemsByParent[box.id] = listOf(
            item("m1", "One", "PG"),
            item("m2", "Two", "PG"),
        )

        model.openDetail(box)
        testScheduler.advanceUntilIdle()

        assertEquals(listOf("One", "Two"), model.detail.value?.members?.map { it.name })
    }

    @Test fun failedCollectionMembersRetryInPlaceAndClearError() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val parent = item("parent", "Parent", "PG")
        val box = item("box", "Collection", "PG", type = JellyfinItemType.BOX_SET)
        val member = item("m1", "One", "PG")
        fake.fullItems[parent.id] = parent
        fake.fullItems[box.id] = box
        fake.itemsFailure = IllegalStateException("members unavailable")

        model.openDetail(parent)
        testScheduler.advanceUntilIdle()
        model.openDetail(box)
        testScheduler.advanceUntilIdle()
        assertTrue(model.detail.value?.membersFailed == true)
        assertTrue(model.detail.value?.members?.isEmpty() == true)
        val before = model.detail.value!!
        val queriesBeforeRetry = fake.itemsQueries.size

        fake.itemsFailure = null
        fake.itemsByParent[box.id] = listOf(member)
        model.retryCollectionMembers()
        testScheduler.advanceUntilIdle()

        assertEquals("box", model.detail.value?.item?.id)
        assertEquals(before.copy(members = listOf(member), membersFailed = false), model.detail.value)
        assertEquals(listOf(member), model.detail.value?.members)
        assertFalse(model.detail.value!!.membersFailed)
        assertEquals(queriesBeforeRetry + 1, fake.itemsQueries.size)
        val retryQuery = fake.itemsQueries.last()
        assertEquals(box.id, retryQuery.parentId)
        assertFalse(retryQuery.recursive)
        model.closeDetail()
        assertEquals(parent, model.detail.value?.item)
        model.closeDetail()
        assertNull(model.detail.value)
    }

    @Test fun failedSeriesEpisodesRetryInPlaceAndKeepSeriesAvailable() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val parent = item("parent", "Parent", "PG")
        val series = item("series", "Series", "PG", type = JellyfinItemType.SERIES)
        val episode = item("episode", "Pilot", "PG", type = JellyfinItemType.EPISODE,
            seriesId = series.id)
        fake.fullItems[parent.id] = parent
        fake.fullItems[series.id] = series
        fake.episodesFailure = IllegalStateException("episodes unavailable")

        model.openDetail(parent)
        testScheduler.advanceUntilIdle()
        model.openDetail(series)
        testScheduler.advanceUntilIdle()
        assertEquals(series, model.detail.value?.item)
        assertTrue(model.detail.value!!.episodesFailed)
        assertTrue(model.detail.value!!.episodes.isEmpty())
        assertEquals(1, fake.episodesCalls)

        fake.episodesFailure = null
        fake.episodesBySeries[series.id] = listOf(episode)
        model.retryEpisodes()
        testScheduler.advanceUntilIdle()

        assertEquals(series, model.detail.value?.item)
        assertEquals(listOf(episode), model.detail.value?.episodes)
        assertFalse(model.detail.value!!.episodesFailed)
        assertFalse(model.detail.value!!.episodesLoading)
        assertEquals(2, fake.episodesCalls)
        model.closeDetail()
        assertEquals(parent, model.detail.value?.item)
        model.closeDetail()
        assertNull(model.detail.value)
    }

    @Test fun markSeriesWatchedCascadesLocallyAndCallsMarkPlayed() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val series = item("series", "Show", "PG", type = JellyfinItemType.SERIES)
        val e1 = item("e1", "Ep1", "PG", type = JellyfinItemType.EPISODE, seriesId = "series")
            .copy(indexNumber = 1)
        val e2 = item("e2", "Ep2", "PG", type = JellyfinItemType.EPISODE, seriesId = "series")
            .copy(indexNumber = 2)
        fake.fullItems[series.id] = series
        fake.episodesBySeries[series.id] = listOf(e1, e2)
        model.rows.value = listOf(
            HomeRow("Keep Watching", listOf(e1), HomeRowKind.KEEP_WATCHING),
        )

        model.openDetail(series)
        testScheduler.advanceUntilIdle()
        model.setPlayed(true)
        testScheduler.advanceUntilIdle()

        assertTrue(model.detail.value?.isPlayed == true)
        assertTrue(model.detail.value?.episodes?.all { it.userData?.played == true } == true)
        assertEquals(listOf("series" to true), fake.markPlayedCalls)
        assertTrue(model.rows.value.none { it.kind == HomeRowKind.KEEP_WATCHING })
    }

    @Test fun offlineDetailEditsLeaveStateAndApiCallsUntouched() = runTest {
        val fake = FakeJellyfinApi()
        val favoriteCalls = mutableListOf<Pair<String, Boolean>>()
        val client = object : JellyfinApi by fake {
            override suspend fun setFavorite(itemId: String, isFavorite: Boolean) {
                favoriteCalls += itemId to isFavorite
            }
        }
        val harness = harness(client, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val series = item("series", "Show", "PG", type = JellyfinItemType.SERIES)
        val episode = item("episode", "Episode", "PG", type = JellyfinItemType.EPISODE, seriesId = series.id)
        fake.fullItems[series.id] = series
        fake.episodesBySeries[series.id] = listOf(episode)
        model.rows.value = listOf(HomeRow("Keep Watching", listOf(episode), HomeRowKind.KEEP_WATCHING))
        model.openDetail(series)
        testScheduler.advanceUntilIdle()
        val beforeDetail = model.detail.value
        val beforeRows = model.rows.value

        harness.session.effectiveAddress.value = null
        model.toggleFavorite()
        model.setPlayed(true)
        model.setPlayed(true, episode)
        testScheduler.advanceUntilIdle()

        assertEquals(beforeDetail, model.detail.value)
        assertEquals(beforeRows, model.rows.value)
        assertTrue(model.favorites.value.isEmpty())
        assertTrue(favoriteCalls.isEmpty())
        assertTrue(fake.markPlayedCalls.isEmpty())
        assertTrue(model.error.value?.contains("Connect to the internet") == true)
    }

    @Test fun detailEditsWorkAfterConnectionReturns() = runTest {
        val fake = FakeJellyfinApi()
        val favoriteCalls = mutableListOf<Pair<String, Boolean>>()
        val client = object : JellyfinApi by fake {
            override suspend fun setFavorite(itemId: String, isFavorite: Boolean) {
                favoriteCalls += itemId to isFavorite
            }
        }
        val harness = harness(client, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val movie = item("movie", "Movie", "PG")
        fake.fullItems[movie.id] = movie
        model.openDetail(movie)
        testScheduler.advanceUntilIdle()
        val address = harness.session.effectiveAddress.value
        harness.session.effectiveAddress.value = null
        model.toggleFavorite()
        model.setPlayed(true)

        harness.session.effectiveAddress.value = address
        model.toggleFavorite()
        model.setPlayed(true)
        testScheduler.advanceUntilIdle()

        assertTrue(model.detail.value?.isFavorite == true)
        assertTrue(model.detail.value?.isPlayed == true)
        assertEquals(setOf(movie.id), model.favorites.value)
        assertEquals(listOf(movie.id to true), favoriteCalls)
        assertEquals(listOf(movie.id to true), fake.markPlayedCalls)
    }

    @Test fun kidsNeverReceiveMediaInfoOnDetail() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("kid", grownUp = false))
        val movie = item("m", "Movie", "PG")
        fake.fullItems[movie.id] = movie
        fake.playbackInfoById[movie.id] = PlaybackInfoResponse(
            mediaSources = listOf(
                MediaSourceInfo(
                    id = "src",
                    container = "mp4",
                    size = 2_000_000_000,
                    mediaStreams = listOf(
                        MediaSourceInfo.MediaStream(
                            type = "Video",
                            codec = "hevc",
                            width = 3840,
                            height = 2160,
                        ),
                        MediaSourceInfo.MediaStream(
                            type = "Audio",
                            codec = "eac3",
                            channels = 6,
                            isDefault = true,
                        ),
                    ),
                )
            )
        )

        model.openDetail(movie)
        testScheduler.advanceUntilIdle()
        assertNull(model.detail.value?.mediaInfo)

        harness.enter(user("adult", grownUp = true))
        model.openDetail(movie)
        testScheduler.advanceUntilIdle()
        assertEquals(
            listOf("MP4", "2 GB", "4K", "HEVC", "Dolby+ 5.1"),
            model.detail.value?.mediaInfo?.chips,
        )
    }

    @Test fun genreChipFromDetailPushesGridOverDetail() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val movie = item("m", "Movie", "PG").copy(genres = listOf("Comedy"))
        fake.fullItems[movie.id] = movie
        fake.itemsByGenre["Comedy"] = listOf(movie)

        model.openDetail(movie)
        testScheduler.advanceUntilIdle()
        model.openGenreGrid("Comedy")
        testScheduler.advanceUntilIdle()

        assertTrue(model.gridOverDetail.value)
        assertEquals("Comedy", model.grid.value?.spec?.title)
        assertEquals("Movie", model.detail.value?.item?.name)

        model.closeGrid()
        assertFalse(model.gridOverDetail.value)
        assertEquals("Movie", model.detail.value?.item?.name)
    }

    @Test fun profileSwitchClearsRowsViewsSearchBeforeFetch() = runTest {
        val fake = FakeJellyfinApi().apply { viewsDelayMillis = 60_000L }
        val harness = harness(fake, testScheduler)
        val model = harness.model
        val adult = user("adult", grownUp = true)
        val kid = user("kid", grownUp = false)
        harness.enter(adult)
        model.rows.value = listOf(
            HomeRow("R row", listOf(item("r", "R movie", "R")), HomeRowKind.RECENTLY_ADDED),
        )
        model.views.value = listOf(item("v", "Movies", null, collectionType = "movies"))
        model.playlists.value = listOf(item("p", "Date night", null, type = JellyfinItemType.PLAYLIST))
        model.searchQuery.value = "r movies"
        model.searchResults.value = listOf(item("r", "R movie", "R"))
        model.openDetail(item("r", "R movie", "R"))
        testScheduler.advanceUntilIdle()

        harness.enter(kid)
        val entered = launch { harness.session.onSessionEntered() }
        testScheduler.runCurrent()

        assertTrue(model.rows.value.isEmpty())
        assertTrue(model.views.value.isEmpty())
        assertTrue(model.playlists.value.isEmpty())
        assertEquals("", model.searchQuery.value)
        assertTrue(model.searchResults.value.isEmpty())
        assertNull(model.detail.value)
        entered.cancel()
    }

    @Test fun cachedHomeRowsReFilteredUnderCurrentCap() = runTest {
        val fake = FakeJellyfinApi().apply { viewsDelayMillis = 60_000L }
        val harness = harness(fake, testScheduler)
        val model = harness.model
        val kid = user("kid", grownUp = false)
        harness.enter(kid)
        model.setKidRating(kid.id, KidRating.TV_Y)
        val cacheKey = PersistenceKeys.userKey(
            PersistenceKeys.CACHED_HOME_ROWS,
            "server",
            kid.id,
        )
        harness.persistence.save(
            cacheKey,
            ListSerializer(HomeRow.serializer()),
            listOf(
                HomeRow(
                    "Cached",
                    listOf(
                        item("y", "TV-Y show", "TV-Y"),
                        item("pg", "PG movie", "PG"),
                    ),
                ),
            ),
        )

        model.refreshHome()
        testScheduler.runCurrent()

        assertEquals(listOf("TV-Y show"), model.rows.value.flatMap { it.items }.map { it.name })
    }

    @Test fun offlineHomeFetchKeepsGoodCache() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        val kid = user("kid", grownUp = false)
        harness.enter(kid)
        fake.latestItems = listOf(item("pg", "Cached Movie", "PG"))
        model.refreshHome()
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("Cached Movie"), model.rows.value.flatMap { it.items }.map { it.name })

        val cacheKey = PersistenceKeys.userKey(
            PersistenceKeys.CACHED_HOME_ROWS,
            "server",
            kid.id,
        )
        fake.homeOffline = true
        fake.latestItems = emptyList()
        model.refreshHome()
        testScheduler.advanceUntilIdle()

        assertEquals(listOf("Cached Movie"), model.rows.value.flatMap { it.items }.map { it.name })
        val persisted = harness.persistence.load(
            cacheKey,
            ListSerializer(HomeRow.serializer()),
        )
        assertEquals(listOf("Cached Movie"), persisted!!.flatMap { it.items }.map { it.name })
    }

    @Test fun totalHomeOutageKeepsCacheAndRetryRecoversWhileAnsweredEmptyClearsRows() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        val kid = user("kid", grownUp = false)
        harness.enter(kid)
        val cacheKey = PersistenceKeys.userKey(PersistenceKeys.CACHED_HOME_ROWS, "server", kid.id)
        val cached = item("cached", "Cached Movie", "PG")
        harness.persistence.save(
            cacheKey,
            ListSerializer(HomeRow.serializer()),
            listOf(HomeRow("Cached", listOf(cached))),
        )

        fake.homeOffline = true
        fake.itemsFailure = IllegalStateException("offline")
        fake.customPrefFailure = IllegalStateException("offline")
        model.refreshHome()
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("Cached Movie"), model.rows.value.flatMap { it.items }.map { it.name })
        assertTrue(model.error.value?.contains("Couldn't load the library") == true)
        assertFalse(model.busy.value)
        assertEquals(
            listOf(cached.id),
            harness.persistence.load(cacheKey, ListSerializer(HomeRow.serializer()))!!
                .flatMap { it.items }.map { it.id },
        )

        fake.homeOffline = false
        fake.itemsFailure = null
        fake.customPrefFailure = null
        fake.latestItems = listOf(item("new", "New Movie", "PG"))
        model.refreshHome()
        testScheduler.advanceUntilIdle()
        assertNull(model.error.value)
        assertEquals(listOf("New Movie"), model.rows.value.flatMap { it.items }.map { it.name })

        fake.latestItems = emptyList()
        model.refreshHome()
        testScheduler.advanceUntilIdle()
        assertNull(model.error.value)
        assertTrue(model.rows.value.isEmpty())
    }

    @Test fun searchCancellationDoesNotSetError() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        fake.searchItems = listOf(item("m1", "Moana", "PG"))
        fake.searchDelayMillis = 10_000L

        model.search("moa")
        testScheduler.advanceTimeBy(301)
        testScheduler.runCurrent()
        model.search("")
        testScheduler.advanceUntilIdle()

        assertTrue(model.searchResults.value.isEmpty())
        assertNull(model.searchError.value)
        assertFalse(model.searchBusy.value)
    }

    @Test fun homeRowKeysUniqueAcrossLibraryGenreAndTag() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("kid", grownUp = false))
        val moviesA = item("movies-a", "Kids", null, collectionType = "movies")
        val moviesB = item("movies-b", "Kids", null, collectionType = "movies")
        fake.views = listOf(moviesA, moviesB)
        fake.filters = QueryFilters(genres = listOf("Kids"), tags = listOf("Kids"))
        fake.itemsByParent[moviesA.id] = listOf(item("a", "A", "PG"))
        fake.itemsByParent[moviesB.id] = listOf(item("b", "B", "PG"))
        fake.itemsByGenre["Kids"] = listOf(item("g", "Genre", "PG"))
        fake.itemsByTag["Kids"] = listOf(item("t", "Tag", "PG"))
        fake.customPrefs[HomeRowCuration.CUSTOM_PREF_KEY] = HomeRowCuration(
            entries = listOf(
                HomeRowCuration.Entry(HomeRowCuration.Kind.LIBRARY, "movies"),
                HomeRowCuration.Entry(HomeRowCuration.Kind.GENRE, "Kids"),
                HomeRowCuration.Entry(HomeRowCuration.Kind.TAG, "Kids"),
            ),
            updatedAt = Instant.parse("2026-09-20T12:00:00Z"),
        ).encodedString()

        model.refreshHome()
        testScheduler.advanceUntilIdle()

        val curatedKeys = model.rows.value.map { it.key }
        assertEquals(curatedKeys.size, curatedKeys.toSet().size)
        assertTrue(curatedKeys.contains("library:movies-a"))
        assertTrue(curatedKeys.contains("genre:Kids"))
        assertTrue(curatedKeys.contains("tag:Kids"))

        // Default plan includes every movies library — keys must stay unique.
        fake.customPrefs.clear()
        harness.persistence.save(
            PersistenceKeys.HOME_ROW_CURATIONS,
            MapSerializer(String.serializer(), String.serializer()),
            emptyMap(),
        )
        model.refreshHome()
        testScheduler.advanceUntilIdle()
        val defaultKeys = model.rows.value.map { it.key }
        assertEquals(defaultKeys.size, defaultKeys.toSet().size)
        assertTrue(defaultKeys.containsAll(listOf("library:movies-a", "library:movies-b")))
    }

    @Test fun toggleFavoriteSurvivesDetailStackPop() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val a = item("a", "A", "PG")
        val b = item("b", "B", "PG")
        fake.fullItems[a.id] = a
        fake.fullItems[b.id] = b

        model.openDetail(a)
        testScheduler.advanceUntilIdle()
        model.toggleFavorite()
        assertTrue(model.detail.value?.isFavorite == true)

        model.openDetail(b)
        testScheduler.advanceUntilIdle()
        model.closeDetail()

        assertEquals("A", model.detail.value?.item?.name)
        assertTrue(model.detail.value?.isFavorite == true)
    }

    @Test fun slowDetailFetchLandsIntoMatchingStackEntry() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val a = item("a", "A", "PG")
        val b = item("b", "B", "PG")
        fake.fullItems[a.id] = a
        fake.fullItems[b.id] = b
        fake.similar[a.id] = listOf(item("sim", "Similar", "PG"))
        fake.itemDelayMillis["a"] = 5_000L

        model.openDetail(a)
        testScheduler.runCurrent()
        model.openDetail(b)
        testScheduler.advanceUntilIdle()
        assertEquals("B", model.detail.value?.item?.name)

        model.closeDetail()
        assertEquals("A", model.detail.value?.item?.name)
        assertEquals(listOf("Similar"), model.detail.value?.similar?.map { it.name })
    }

    @Test fun oldProfileDetailResponseCannotReplaceSameTitleInKidSession() = runTest {
        val fake = FakeJellyfinApi()
        var delayAdultSimilar = true
        val client = object : JellyfinApi by fake {
            override suspend fun similar(itemId: String, limit: Int): List<MediaItem> {
                val result = fake.similar(itemId, limit)
                if (delayAdultSimilar) {
                    delayAdultSimilar = false
                    delay(5_000)
                }
                return result
            }
        }
        val harness = harness(client, testScheduler)
        val model = harness.model
        val movie = item("same", "Shared movie", "PG").copy(
            people = listOf(PersonInfo(id = "actor", name = "Adult cast")),
        )
        fake.fullItems[movie.id] = movie
        fake.playbackInfoById[movie.id] = PlaybackInfoResponse(
            mediaSources = listOf(MediaSourceInfo(id = "source", container = "mp4")),
        )
        fake.similar[movie.id] = listOf(item("adult-similar", "Adult suggestion", "PG"))

        harness.enter(user("adult", grownUp = true))
        model.openDetail(movie)
        testScheduler.runCurrent() // Adult media info and cast are ready; similar is still delayed.

        harness.enter(user("kid", grownUp = false))
        val entered = launch { harness.session.onSessionEntered() }
        testScheduler.runCurrent()
        fake.similar[movie.id] = listOf(item("kid-similar", "Kid suggestion", "PG"))
        model.openDetail(movie)
        testScheduler.runCurrent()

        assertEquals(listOf("Kid suggestion"), model.detail.value?.similar?.map { it.name })
        assertNull(model.detail.value?.mediaInfo)
        assertTrue(model.detail.value?.people?.isEmpty() == true)

        testScheduler.advanceUntilIdle()
        assertEquals("Shared movie", model.detail.value?.item?.name)
        assertEquals(listOf("Kid suggestion"), model.detail.value?.similar?.map { it.name })
        assertNull(model.detail.value?.mediaInfo)
        assertTrue(model.detail.value?.people?.isEmpty() == true)
        entered.cancel()
    }

    @Test fun failedCurationReadDoesNotPushLocal() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        val kid = user("kid", grownUp = false)
        harness.enter(kid)
        val local = HomeRowCuration(
            entries = listOf(HomeRowCuration.Entry(HomeRowCuration.Kind.GENRE, "Comedy")),
            updatedAt = Instant.parse("2026-09-20T12:00:00Z"),
        )
        harness.persistence.save(
            PersistenceKeys.HOME_ROW_CURATIONS,
            MapSerializer(String.serializer(), String.serializer()),
            mapOf(kid.id to local.encodedString()),
        )
        fake.customPrefFailure = IllegalStateException("5xx")
        fake.filters = QueryFilters(genres = listOf("Comedy"))
        fake.itemsByGenre["Comedy"] = listOf(item("c", "Comedy", "PG"))

        model.refreshHome()
        testScheduler.advanceUntilIdle()

        assertEquals(0, fake.setCustomPrefCalls)
        assertEquals(listOf("Comedy"), model.rows.value.map { it.title })
    }

    @Test fun overlappingRefreshDropsStaleProfileResult() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        val adult = user("adult", grownUp = true)
        val kid = user("kid", grownUp = false)
        harness.enter(adult)
        fake.latestItems = listOf(item("r", "R movie", "R"))
        fake.viewsDelayMillis = 5_000L
        model.refreshHome()
        testScheduler.runCurrent()

        harness.enter(kid)
        fake.latestItems = listOf(item("pg", "PG movie", "PG"))
        fake.viewsDelayMillis = 0L
        model.refreshHome()
        testScheduler.advanceUntilIdle()

        assertEquals(listOf("PG movie"), model.rows.value.flatMap { it.items }.map { it.name })
        val kidCache = harness.persistence.load(
            PersistenceKeys.userKey(PersistenceKeys.CACHED_HOME_ROWS, "server", kid.id),
            ListSerializer(HomeRow.serializer()),
        )
        assertEquals(listOf("PG movie"), kidCache!!.flatMap { it.items }.map { it.name })
    }

    @Test fun olderBrowseCompletionCannotClearNewRefreshOrPublishAcrossProfiles() = runTest {
        val oldPlaylist = CompletableDeferred<Unit>()
        val newPlaylist = CompletableDeferred<Unit>()
        var playlistRequests = 0
        val fake = FakeJellyfinApi().apply {
            itemsHandler = { query ->
                if (query.includeItemTypes.contains(JellyfinItemType.PLAYLIST)) {
                    playlistRequests++
                    if (playlistRequests == 1) {
                        withContext(NonCancellable) { oldPlaylist.await() }
                        listOf(item("adult-list", "Adult playlist", null, JellyfinItemType.PLAYLIST))
                    } else {
                        newPlaylist.await()
                        listOf(item("kid-list", "Kid playlist", null, JellyfinItemType.PLAYLIST))
                    }
                } else if (query.parentId == "kid-list") {
                    listOf(item("kid-title", "Kid title", "PG"))
                } else emptyList()
            }
            latestItems = listOf(item("adult-title", "Adult title", "R"))
        }
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        model.refreshHome()
        testScheduler.runCurrent()
        assertEquals(1, playlistRequests)

        harness.enter(user("kid", grownUp = false))
        fake.latestItems = listOf(item("kid-title", "Kid title", "PG"))
        model.refreshHome()
        testScheduler.runCurrent()
        assertEquals(2, playlistRequests)
        assertTrue(model.busy.value)

        oldPlaylist.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(model.busy.value)
        assertNull(model.error.value)
        assertTrue(model.playlists.value.isEmpty())

        newPlaylist.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertFalse(model.busy.value)
        assertEquals(listOf("Kid playlist"), model.playlists.value.map { it.name })
        assertEquals(listOf("Kid title"), model.rows.value.flatMap { it.items }.map { it.name })
    }

    @Test fun oldCacheReadCannotPaintAfterProfileChanges() = runTest {
        val ioScheduler = TestCoroutineScheduler()
        val harness = harness(FakeJellyfinApi(), testScheduler, StandardTestDispatcher(ioScheduler))
        val adult = user("adult", grownUp = true)
        val kid = user("kid", grownUp = false)
        val oldRow = HomeRow("Recently Added", listOf(item("old", "Adult title", "R")))
        harness.persistence.save(
            PersistenceKeys.userKey(PersistenceKeys.CACHED_HOME_ROWS, "server", adult.id),
            ListSerializer(HomeRow.serializer()),
            listOf(oldRow),
        )
        harness.enter(adult)
        harness.model.refreshHome()
        testScheduler.runCurrent() // Old refresh waits on the cache IO dispatcher.
        ioScheduler.runCurrent() // Cache read completes; continuation still waits on Main.

        harness.enter(kid)
        harness.model.refreshHome()
        testScheduler.runCurrent()
        assertTrue(harness.model.rows.value.isEmpty())
        assertTrue(harness.model.busy.value)

        repeat(10) {
            ioScheduler.runCurrent()
            testScheduler.runCurrent()
        }
        assertFalse(harness.model.busy.value)
        assertTrue(harness.model.rows.value.isEmpty())
    }

    @Test fun signOutClearsDetailAndGridStacks() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))
        val movie = item("m", "Movie", "PG")
        fake.fullItems[movie.id] = movie
        fake.gridItems = listOf(movie)
        model.openGrid(GridSpec("All", GridKind.Everything))
        testScheduler.advanceUntilIdle()
        model.openDetail(movie)
        testScheduler.advanceUntilIdle()

        harness.session.signOut()
        assertNull(model.detail.value)
        assertNull(model.grid.value)
        assertTrue(model.rows.value.isEmpty())
    }

    private fun harness(
        client: JellyfinApi,
        scheduler: TestCoroutineScheduler,
        ioDispatcher: CoroutineDispatcher = StandardTestDispatcher(scheduler),
    ): Harness {
        val persistence = PersistenceStore(File(temp.newFolder(), "state"))
        val session = SessionStore(
            client = client,
            vault = FakeSecureStore(),
            persistence = persistence,
            prober = { _, _ -> true },
            discovery = ServerDiscovery(),
            scope = CoroutineScope(StandardTestDispatcher(scheduler)),
            parentGate = NoParentGate,
        )
        val model = AppViewModel(
            session = session,
            client = client,
            persistence = persistence,
            ioDispatcher = ioDispatcher,
        )
        scheduler.advanceUntilIdle()
        return Harness(session, model, persistence)
    }

    private data class Harness(
        val session: SessionStore,
        val model: AppViewModel,
        val persistence: PersistenceStore,
    ) {
        fun enter(profile: JellyfinUser) {
            val address = ServerAddress(
                id = "addr",
                label = "Local",
                url = "http://server.test".toHttpUrl(),
                type = AddressType.LAN,
            )
            session.servers.value = listOf(ServerRecord("server", "Server", listOf(address), "addr"))
            session.activeServerId.value = "server"
            session.effectiveAddress.value = address
            session.profile.value = profile
        }
    }
}

private fun user(id: String, grownUp: Boolean): JellyfinUser =
    JellyfinUser(
        id = id,
        name = id.replaceFirstChar { it.uppercase() },
        hasPassword = grownUp,
    )

private fun item(
    id: String,
    name: String,
    rating: String?,
    type: JellyfinItemType = JellyfinItemType.MOVIE,
    seriesId: String? = null,
    collectionType: String? = null,
): MediaItem =
    MediaItem(
        id = id,
        name = name,
        type = type,
        officialRating = rating,
        seriesId = seriesId,
        collectionType = collectionType,
    )
