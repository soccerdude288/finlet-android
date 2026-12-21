package app.finlet.android

import app.finlet.android.TestHarness.Companion.boxSet
import app.finlet.android.TestHarness.Companion.episode
import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.TestHarness.Companion.series
import app.finlet.android.library.FavoritesStore
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSourceInfo
import app.finlet.core.jellyfin.PlaybackInfoResponse
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.parental.CurfewWindow
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import app.finlet.core.playback.ResumeState
import java.time.Instant
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/** Favorites, Home rows, resume and watch state, versions, collections. */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryParityTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.harness(api: FakeJellyfinApi = FakeJellyfinApi()) =
        TestHarness(api, testScheduler, temp.newFolder())

    private val resumeSerializer = MapSerializer(String.serializer(), ResumeState.serializer())

    private fun longMovie(id: String, positionSeconds: Double = 0.0, played: Boolean = false, lastPlayed: String? = null) =
        movie(id).copy(
            runTimeTicks = JellyfinTicks.ticks(7200.0),
            userData = UserItemData(
                playbackPositionTicks = JellyfinTicks.ticks(positionSeconds),
                played = played,
                lastPlayedDate = lastPlayed,
            ),
        )

    // Favorites

    @Test fun refreshMergesServerHeartsAndReusesTheirItems() = runTest {
        val api = FakeJellyfinApi().apply { serverFavorites = listOf(movie("m1")) }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.refreshHome()
        h.settle()
        assertEquals(setOf("m1"), model.favorites.value)
        assertEquals(listOf("m1"), model.rows.value.single { it.kind == HomeRowKind.FAVORITES }.items.map { it.id })
        assertTrue("no by-id refetch", api.itemsQueries.all { it.ids.isEmpty() })

        api.serverFavorites = emptyList()
        model.refreshHome()
        h.settle()
        assertTrue("unhearted on another device", model.favorites.value.isEmpty())
        assertTrue(model.rows.value.none { it.kind == HomeRowKind.FAVORITES })
    }

    @Test fun aFailedFavoritesQueryChangesNoHearts() = runTest {
        val api = FakeJellyfinApi().apply { fullItems["m1"] = movie("m1") }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.setFavorite(movie("m1"), true)
        h.settle()
        api.serverFavorites = listOf(movie("m1"))
        model.refreshHome()
        h.settle()
        api.itemsFailure = IllegalStateException("down")
        model.refreshHome()
        h.settle()
        assertEquals(setOf("m1"), model.favorites.value)
    }

    @Test fun aKidsFavoritesRowDropsABoxSetWithNothingVisible() = runTest {
        val api = FakeJellyfinApi().apply {
            serverFavorites = listOf(movie("m1"), boxSet("grown"), boxSet("kids"))
            itemsByParent["grown"] = listOf(movie("r1", "R"))
            itemsByParent["kids"] = listOf(movie("g1", "G"))
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.refreshHome()
        h.settle()
        assertEquals(
            listOf("m1", "kids"),
            model.rows.value.single { it.kind == HomeRowKind.FAVORITES }.items.map { it.id },
        )
    }

    @Test fun aRefusedFavoriteWriteRestoresTheHeartAndSaysSo() = runTest {
        val api = FakeJellyfinApi().apply {
            favoriteFailure = IllegalStateException("no")
            fullItems["m1"] = movie("m1")
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.openDetail(movie("m1"))
        h.settle()

        model.toggleFavorite()
        assertTrue("optimistic", model.isFavorite(movie("m1")))
        assertTrue(model.detail.value!!.isFavorite)
        h.settle()
        assertFalse(model.isFavorite(movie("m1")))
        assertFalse(model.detail.value!!.isFavorite)
        assertNotNull(model.error.value)

        api.favoriteFailure = null
        model.error.value = null
        model.toggleFavorite()
        h.settle()
        assertTrue(model.isFavorite(movie("m1")))
        assertNull(model.error.value)

        api.favoriteFailure = IllegalStateException("no")
        model.toggleFavorite()
        h.settle()
        assertTrue("the un-heart failed: it comes back", model.isFavorite(movie("m1")))
    }

    private fun favorites(clock: () -> Long): FavoritesStore {
        val store = FavoritesStore(PersistenceStore(temp.newFolder()), { "$it.server|dad" }, clock)
        store.load()
        return store
    }

    @Test fun aToggleDuringARefreshIsNotUndoneByTheStaleAnswer() {
        var now = 1L
        val store = favorites { now }
        val started = store.now()
        now = 2
        store.settle(store.set("m1", true), accepted = true)
        store.applyServer(emptySet(), started)
        assertEquals(setOf("m1"), store.ids.value)

        // Unhearted, write still in flight: the server's old answer loses.
        store.applyServer(setOf("m1"), fetchStartedAt = 3)
        val write = store.set("m1", false)
        store.applyServer(setOf("m1"), fetchStartedAt = 9)
        assertTrue(store.ids.value.isEmpty())
        store.settle(write, accepted = true)
        store.applyServer(emptySet(), fetchStartedAt = 9)
        assertTrue(store.ids.value.isEmpty())
    }

    @Test fun aNewerToggleOrAnotherProfileOwnsTheState() {
        val store = favorites { 1L }
        val first = store.set("m1", true)
        val second = store.set("m1", false)
        assertFalse(store.settle(first, accepted = false))
        assertTrue(store.settle(second, accepted = false))
        assertEquals(setOf("m1"), store.ids.value)

        val stale = store.set("m2", true)
        store.load()
        assertFalse("a write from before the switch", store.settle(stale, accepted = false))
        assertEquals("hearts and baseline persist", setOf("m1", "m2"), store.ids.value)
    }

    // Home rows

    @Test fun libraryRowsAreNewestFirstRetitledAndOverFetchedForKids() = runTest {
        val api = FakeJellyfinApi().apply {
            views = listOf(
                MediaItem(id = "v1", name = "Movies", type = JellyfinItemType.COLLECTION_FOLDER, collectionType = "movies")
            )
            itemsByParent["v1"] = listOf(movie("m1"))
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.refreshHome()
        h.settle()
        fun query() = api.itemsQueries.last { it.parentId == "v1" && it.limit != null }
        assertEquals("DateCreated,SortName", query().sortBy)
        assertEquals("Descending,Ascending", query().sortOrder)
        assertEquals(20, query().limit)
        assertEquals("New in Movies", model.rows.value.single { it.kind == HomeRowKind.LIBRARY }.title)

        h.enter(kid)
        model.refreshHome()
        h.settle()
        assertEquals(40, query().limit)
    }

    @Test fun nextUpDoesNotRepeatKeepWatching() = runTest {
        val api = FakeJellyfinApi().apply {
            resumeItems = listOf(episode("e1", "s1", 1, "TV-Y"))
            nextUpItems = listOf(episode("e1", "s1", 1, "TV-Y"), episode("f1", "s2", 1, "TV-Y"))
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.refreshHome()
        h.settle()
        assertEquals(listOf("f1"), model.rows.value.single { it.kind == HomeRowKind.NEXT_UP }.items.map { it.id })
    }

    // Resume and watch state

    @Test fun aTitleFinishedSinceNoLongerResumesFromItsOldPosition() = runTest {
        val api = FakeJellyfinApi()
        val h = harness(api)
        val model = h.enter(grownUp)
        val stale = longMovie("m1", positionSeconds = 1200.0, lastPlayed = "2026-11-01T10:00:00Z")
        model.continueStates = mapOf("m1" to ResumeState.of(1200.0, 7200.0, Instant.parse("2026-11-01T10:20:00Z")))

        // Finished on the iPad; the card here is old.
        api.fullItems["m1"] = longMovie("m1", played = true, lastPlayed = "2026-11-02T10:00:00Z")
        model.play(stale)
        h.settle()
        assertEquals(0L, model.playing.value?.startPositionMs)
        assertNull(model.resumeState("m1"))
    }

    @Test fun aStopInTheCreditsTheServerCalledPlayedStartsOver() = runTest {
        val api = FakeJellyfinApi()
        val h = harness(api)
        val model = h.enter(grownUp)
        model.continueStates = mapOf("m1" to ResumeState.of(6600.0, 7200.0, Instant.now().minusSeconds(60)))
        // The server dates it from when playback started, before our stop.
        api.fullItems["m1"] = longMovie("m1", played = true, lastPlayed = Instant.now().minusSeconds(7000).toString())
        model.play(longMovie("m1"))
        h.settle()
        assertEquals(0L, model.playing.value?.startPositionMs)
    }

    @Test fun anUnsentOfflinePositionStillWins() = runTest {
        val api = FakeJellyfinApi()
        val h = harness(api)
        val model = h.enter(grownUp)
        val state = ResumeState.of(1200.0, 7200.0, Instant.parse("2026-11-01T10:20:00Z"))
        model.continueStates = mapOf("m1" to state)
        model.pendingProgressSync = mapOf("m1" to state)
        api.fullItems["m1"] = longMovie("m1", played = true, lastPlayed = "2026-10-02T10:00:00Z")
        model.play(longMovie("m1"))
        h.settle()
        assertEquals(1_200_000L, model.playing.value?.startPositionMs)
    }

    @Test fun aPositionFromAnotherDeviceIsHonoured() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["m1"] = longMovie("m1", positionSeconds = 900.0, lastPlayed = "2026-11-02T10:00:00Z")
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.play(longMovie("m1"))
        h.settle()
        assertEquals(900_000L, model.playing.value?.startPositionMs)
        assertEquals(900.0, model.resumeState("m1")!!.positionSeconds, 0.0)
    }

    @Test fun anUnreachableItemDoesNotHoldPlaybackUp() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["m1"] = longMovie("m1")
            itemDelayMillis["m1"] = 60_000
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.continueStates = mapOf("m1" to ResumeState.of(1200.0, 7200.0))
        model.play(longMovie("m1"))
        h.settle()
        assertEquals(1_200_000L, model.playing.value?.startPositionMs)
    }

    @Test fun markingWatchedOrUnwatchedForgetsTheLocalPosition() = runTest {
        for (played in listOf(true, false)) {
            val api = FakeJellyfinApi()
            val h = harness(api)
            val model = h.enter(grownUp)
            val state = ResumeState.of(1200.0, 7200.0)
            model.continueStates = mapOf("m1" to state, "e1" to state, "other" to state)
            model.pendingProgressSync = mapOf("m1" to state)
            model.setPlayed(played, longMovie("m1"), children = listOf(episode("e1", "s1", 1)))
            assertEquals(setOf("other"), model.resumeStates.value.keys)
            assertTrue("a queued position must not come back", model.pendingProgressSync.isEmpty())
            h.settle()
            assertEquals(listOf("m1" to played), api.markPlayedCalls)
        }
    }

    @Test fun playFromBeginningIgnoresEveryPosition() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["m1"] = longMovie("m1", positionSeconds = 900.0, lastPlayed = "2026-11-02T10:00:00Z")
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.continueStates = mapOf("m1" to ResumeState.of(1200.0, 7200.0))
        model.playFromBeginning(longMovie("m1", positionSeconds = 900.0))
        h.settle()
        assertEquals(0L, model.playing.value?.startPositionMs)
        assertNull(model.resumeState("m1"))
        assertTrue("nothing written to the server", api.clearResumeCalls.isEmpty())
    }

    @Test fun playFromBeginningSurvivesTheCurfewPanelAndIsGated() = runTest {
        val api = FakeJellyfinApi()
        val h = harness(api)
        val model = h.enter(kid)
        model.localTimeNow = { LocalTime.of(21, 0) }
        model.elapsedNowMs = { 1_000L }
        model.setKidCurfew(kid.id, CurfewWindow(enabled = true, startMinute = 7 * 60, endMinute = 19 * 60))
        model.continueStates = mapOf("m1" to ResumeState.of(1200.0, 7200.0))
        model.playFromBeginning(longMovie("m1"))
        h.settle()
        assertNotNull(model.curfewBlocked.value)
        assertNotNull("not played yet, not forgotten", model.resumeState("m1"))
        model.grantCurfewExemption()
        h.settle()
        assertEquals(0L, model.playing.value?.startPositionMs)

        model.exitPlayer()
        model.playFromBeginning(movie("r", "R"))
        h.settle()
        assertNull(model.playing.value)
    }

    @Test fun aSeriesResumesItsMostRecentEpisode() = runTest {
        val api = FakeJellyfinApi().apply {
            episodesBySeries["s1"] = (1..38).map { episode("e$it", "s1", it, "TV-Y").copy(runTimeTicks = JellyfinTicks.ticks(600.0)) }
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.continueStates = mapOf(
            "e2" to ResumeState.of(300.0, 600.0, Instant.parse("2026-05-01T00:00:00Z")),
            "e38" to ResumeState.of(200.0, 600.0, Instant.parse("2026-08-01T00:00:00Z")),
        )
        model.play(series("s1", "TV-Y"))
        h.settle()
        assertEquals("e38", model.playing.value?.item?.id)
        assertEquals(200_000L, model.playing.value?.startPositionMs)
    }

    @Test fun aRestoredSessionReadsItsSavedPositions() = runTest {
        val dir = temp.newFolder()
        val persistence = PersistenceStore(dir)
        val states = mapOf("m1" to ResumeState.of(1200.0, 7200.0))
        persistence.save(
            PersistenceKeys.userKey(PersistenceKeys.CONTINUE_STATES, "server", kid.id), resumeSerializer, states,
        )
        persistence.save(
            PersistenceKeys.userKey(PersistenceKeys.PENDING_PROGRESS_SYNC, "server", kid.id), resumeSerializer, states,
        )
        seedSession(persistence, kid)
        val vault = FakeSecureStore().apply { setToken("t", "server", kid.id) }
        val api = FakeJellyfinApi().apply {
            currentUser = kid
            reportFailure = true
        }
        val h = TestHarness(api, testScheduler, dir, vault = vault)
        assertEquals(kid.id, h.session.profile.value?.id)
        assertEquals(1200.0, h.model.resumeState("m1")!!.positionSeconds, 0.0)
        assertEquals(setOf("m1"), h.model.pendingProgressSync.keys)
    }

    // Remove from Continue Watching

    @Test fun removingFromContinueWatchingClearsBothSides() = runTest {
        val api = FakeJellyfinApi()
        val h = harness(api)
        val model = h.enter(grownUp)
        model.rows.value = listOf(HomeRow("Keep Watching", listOf(movie("m1"), movie("m2")), HomeRowKind.KEEP_WATCHING))
        model.continueStates = mapOf("m1" to ResumeState.of(1200.0, 7200.0))
        assertTrue(model.removeFromContinueWatching(movie("m1")))
        assertEquals(listOf("m1"), api.clearResumeCalls)
        assertNull(model.resumeState("m1"))
        assertTrue("played is left alone", api.markPlayedCalls.isEmpty())
    }

    @Test fun aFailedRemoveRestoresTheCardAndThePosition() = runTest {
        val api = FakeJellyfinApi().apply { clearResumeFailure = IllegalStateException("no") }
        val h = harness(api)
        val model = h.enter(grownUp)
        val rows = listOf(HomeRow("Keep Watching", listOf(movie("m1")), HomeRowKind.KEEP_WATCHING))
        val state = ResumeState.of(1200.0, 7200.0)
        model.rows.value = rows
        model.continueStates = mapOf("m1" to state)
        model.pendingProgressSync = mapOf("m1" to state)
        assertFalse(model.removeFromContinueWatching(movie("m1")))
        assertEquals(rows, model.rows.value)
        assertEquals(state, model.resumeState("m1"))
        assertEquals(setOf("m1"), model.pendingProgressSync.keys)
        assertNotNull(model.error.value)
    }

    @Test fun aKidCannotEditWatchState() = runTest {
        val api = FakeJellyfinApi()
        val model = harness(api).enter(kid)
        val rows = listOf(HomeRow("Keep Watching", listOf(movie("m1")), HomeRowKind.KEEP_WATCHING))
        model.rows.value = rows
        assertFalse(model.canEditWatchState)
        assertFalse(model.removeFromContinueWatching(movie("m1")))
        assertEquals(rows, model.rows.value)
        assertTrue(api.clearResumeCalls.isEmpty())
    }

    // Versions

    private fun source(id: String, name: String) =
        MediaSourceInfo(id = id, name = name, container = "mp4", supportsDirectPlay = true)

    @Test fun theChosenVersionPlaysAndIsRememberedPerProfile() = runTest {
        val api = FakeJellyfinApi().apply {
            playbackInfoById["m1"] = PlaybackInfoResponse(listOf(source("m1", "2D"), source("m1-3d", "3D")))
            playbackInfoByVersion["m1" to "m1-3d"] = PlaybackInfoResponse(listOf(source("m1-3d", "3D")))
        }
        val h = harness(api)
        val model = h.enter(kid)
        assertEquals(listOf("2D", "3D"), model.versions(movie("m1")).map { it.label })
        assertTrue(model.versions(movie("r", "R")).isEmpty())
        assertNull(model.chosenVersion(movie("m1")))

        model.setVersion(movie("m1"), "m1-3d")
        model.play(movie("m1"))
        h.settle()
        assertEquals("m1-3d", api.playbackInfoSourceIds.last())
        assertEquals("m1-3d", model.playing.value?.reportContext?.mediaSourceId)

        val saved = h.persistence.load(
            PersistenceKeys.userKey(PersistenceKeys.PREFERRED_VERSIONS, "server", kid.id),
            MapSerializer(String.serializer(), String.serializer()),
        )
        assertEquals(mapOf("m1" to "m1-3d"), saved)
        model.setVersion(movie("m1"), null)
        assertNull(model.chosenVersion(movie("m1")))
    }

    @Test fun aVersionThatIsGoneFallsBackToTheDefaultAndIsForgotten() = runTest {
        val api = FakeJellyfinApi().apply {
            playbackInfoById["m1"] = PlaybackInfoResponse(listOf(source("m1", "2D"), source("new-3d", "3D")))
            // What the real server answers for an id it no longer has.
            playbackInfoByVersion["m1" to "old-3d"] = PlaybackInfoResponse(emptyList())
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.setVersion(movie("m1"), "old-3d")
        model.play(movie("m1"))
        h.settle()
        assertEquals("m1", model.playing.value?.reportContext?.mediaSourceId)
        assertNull(model.chosenVersion(movie("m1")))
        assertEquals(listOf("old-3d", null), api.playbackInfoSourceIds)
    }

    @Test fun mediaInfoFollowsTheChosenVersionAndIsNeverFetchedForAKid() = runTest {
        val api = FakeJellyfinApi().apply {
            playbackInfoById["m1"] = PlaybackInfoResponse(
                listOf(source("m1", "2D").copy(size = 1_000_000_000), source("m1-3d", "3D").copy(size = 2_000_000_000)),
            )
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.setVersion(movie("m1"), "m1-3d")
        assertEquals(2_000_000_000L, model.mediaInfo(movie("m1"))?.sizeBytes)
        val requests = api.playbackInfoSourceIds.size
        h.enter(kid)
        assertNull(model.mediaInfo(movie("m2")))
        assertEquals(requests, api.playbackInfoSourceIds.size)
    }

    // Collections

    @Test fun homeCollectionsNeedTwoVisibleMembers() = runTest {
        val api = FakeJellyfinApi().apply {
            boxSets = listOf(boxSet("one"), boxSet("two"), boxSet("mixed"), boxSet("r", "R"))
            itemsByParent["one"] = listOf(movie("a"))
            itemsByParent["two"] = listOf(movie("a"), movie("b"))
            itemsByParent["mixed"] = listOf(movie("a"), movie("x", "R"))
            itemsByParent["r"] = listOf(movie("a"), movie("b"))
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        assertEquals(listOf("two", "mixed", "r"), model.fetchHomeCollections()!!.map { it.boxSet.id })
        assertEquals("DateCreated,SortName", api.itemsQueries.first { JellyfinItemType.BOX_SET in it.includeItemTypes }.sortBy)
        assertEquals(1, model.fetchHomeCollections(limit = 1)!!.size)

        h.enter(kid)
        val forKid = model.fetchHomeCollections()!!
        assertEquals(listOf("two"), forKid.map { it.boxSet.id })
        assertEquals(listOf("a", "b"), forKid.single().members.map { it.id })

        api.itemsFailure = IllegalStateException("down")
        assertNull(model.fetchHomeCollections())
    }

    @Test fun collectionRowsAreBuiltOncePerSessionAndFiltered() = runTest {
        val api = FakeJellyfinApi().apply {
            boxSets = listOf(boxSet("bs").copy(name = "Aladdin Collection"))
            itemsByParent["bs"] = listOf(movie("a"), movie("b"), movie("x", "R"))
        }
        val h = harness(api)
        val model = h.enter(kid)
        assertEquals(listOf("b"), model.collectionRows(movie("a")).single().members.map { it.id })
        model.collectionRows(movie("b"))
        assertEquals(1, api.itemsQueries.count { JellyfinItemType.BOX_SET in it.includeItemTypes })
        assertTrue(model.collectionRows(series("s", "G")).isEmpty())

        h.enter(grownUp)
        assertEquals(listOf("b", "x"), model.collectionRows(movie("a")).single().members.map { it.id })
    }
}
