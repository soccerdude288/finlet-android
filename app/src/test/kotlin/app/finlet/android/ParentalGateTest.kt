package app.finlet.android

import app.finlet.android.TestHarness.Companion.boxSet
import app.finlet.android.TestHarness.Companion.episode
import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.TestHarness.Companion.series
import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.parental.KidRating
import app.finlet.core.persistence.PersistenceKeys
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

/** PR-01 and review H1/H3/L1: the kid gate on every surface. */
@OptIn(ExperimentalCoroutinesApi::class)
class ParentalGateTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.harness(api: FakeJellyfinApi = FakeJellyfinApi()) =
        TestHarness(api, testScheduler, temp.newFolder())

    private val ratings = MapSerializer(String.serializer(), String.serializer())

    @Test fun unratedIsHiddenAndEpisodesBorrowTheirSeries() = runTest {
        val h = harness()
        val model = h.enter(kid)
        val unrated = episode("e1", "s1", 1)
        val season = MediaItem(id = "se", name = "S1", type = JellyfinItemType.SEASON, seriesId = "s1")
        assertTrue(model.isBlocked(movie("m", null)))
        assertTrue(model.isBlocked(movie("m", "NR")))
        assertTrue("series not known yet: fail closed", model.isBlocked(unrated))

        model.prepareForGate(listOf(series("s1", "TV-Y"), series("s2", "TV-14"), series("s3", null)))
        assertFalse(model.isBlocked(unrated))
        assertFalse(model.isBlocked(season))
        assertTrue("its own rating wins", model.isBlocked(episode("e2", "s1", 2, "TV-14")))
        assertTrue(model.isBlocked(episode("e3", "s2", 1)))
        assertTrue("neither is rated", model.isBlocked(episode("e4", "s3", 1)))
        assertFalse(model.isShowBlocked("s1"))
        assertTrue(model.isShowBlocked("s2"))
        assertTrue("unknown show", model.isShowBlocked("s9"))
        assertFalse(model.isBlocked(MediaItem(id = "p", name = "List", type = JellyfinItemType.PLAYLIST)))
        assertEquals(
            mapOf("s1" to "TV-Y", "s2" to "TV-14", "s3" to ""),
            h.persistence.load("${PersistenceKeys.SERIES_RATINGS}.server", ratings),
        )

        h.enter(grownUp)
        assertFalse(model.isBlocked(movie("m", null)))
        assertFalse(model.isBlocked(episode("e5", "unknown", 1)))
    }

    @Test fun onlyMissingSeriesAreFetchedOnceAndMissesAreRemembered() = runTest {
        val api = FakeJellyfinApi().apply { fullItems["s1"] = series("s1", "TV-Y7") }
        val model = harness(api).enter(kid)
        val episodes = listOf(episode("e1", "s1", 1), episode("e2", "gone", 1), episode("e3", "rated", 1, "TV-Y"))

        model.prepareForGate(episodes)
        model.prepareForGate(episodes)

        assertEquals(listOf(listOf("s1", "gone")), api.itemsQueries.map { it.ids }.filter { it.isNotEmpty() })
        assertEquals(listOf("e1", "e3"), model.visibleItems(episodes).map { it.id })
    }

    @Test fun aFailedSeriesLookupStaysHiddenAndIsAskedAgain() = runTest {
        val api = FakeJellyfinApi().apply { itemsFailure = IllegalStateException("down") }
        val model = harness(api).enter(kid)
        val unrated = episode("e1", "s1", 1)
        model.prepareForGate(listOf(unrated))
        assertTrue(model.isBlocked(unrated))

        api.itemsFailure = null
        api.fullItems["s1"] = series("s1", "TV-Y")
        model.prepareForGate(listOf(unrated))
        assertFalse(model.isBlocked(unrated))
    }

    @Test fun homeLearnsTheSeriesRatingBeforeItPaints() = runTest {
        val api = FakeJellyfinApi().apply {
            nextUpItems = listOf(episode("e1", "s1", 1), episode("e2", "s2", 1))
            fullItems["s1"] = series("s1", "TV-Y")
            fullItems["s2"] = series("s2", "TV-14")
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.refreshHome()
        h.settle()
        assertEquals(listOf("e1"), model.rows.value.single { it.kind == HomeRowKind.NEXT_UP }.items.map { it.id })
    }

    @Test fun anUnratedBoxSetShowsOnlyWithAVisibleMember() = runTest {
        val api = FakeJellyfinApi().apply {
            itemsByParent["v-box"] = listOf(boxSet("b1"), boxSet("b2"), boxSet("b3"), boxSet("b4", "G"), boxSet("b5", "R"))
            itemsByParent["b1"] = listOf(movie("m1", "G"), movie("m2", "R"))
            itemsByParent["b2"] = listOf(movie("m3", "R"), movie("m4", null))
            itemsByParent["b4"] = listOf(movie("m5", "R"))
        }
        val h = harness(api)
        val model = h.enter(kid)
        assertTrue("members unknown: fail closed", model.isBlocked(boxSet("b1")))

        val spec = GridSpec("Collections", GridKind.Library("v-box", "boxsets"))
        model.openGrid(spec)
        h.settle()
        assertEquals(listOf("b1", "b4"), model.grid.value?.items?.map { it.id })

        model.openGrid(spec)
        h.settle()
        assertEquals("asked once", 1, api.itemsQueries.count { it.parentId == "b1" })

        // Another kid, and a stricter cap, are different questions.
        h.session.profile.value = kid.copy(id = "k2")
        assertTrue(model.isBlocked(boxSet("b1")))
        h.session.profile.value = kid
        model.kidRatings.value = mapOf(kid.id to KidRating.TV_Y)
        assertTrue(model.isBlocked(boxSet("b1")))

        h.enter(grownUp)
        assertFalse(model.isBlocked(boxSet("b2")))
    }

    @Test fun aFailedMemberFetchLeavesTheBoxSetHidden() = runTest {
        val api = FakeJellyfinApi().apply { itemsHandler = { throw IllegalStateException("down") } }
        val model = harness(api).enter(kid)
        model.prepareForGate(listOf(boxSet("b1")))
        assertTrue(model.isBlocked(boxSet("b1")))
        api.itemsHandler = { listOf(movie("m1", "G")) }
        model.prepareForGate(listOf(boxSet("b1")))
        assertFalse(model.isBlocked(boxSet("b1")))
    }

    @Test fun boxSetDetailIsUnavailableToAKidWithNothingVisibleInside() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["grown"] = boxSet("grown")
            fullItems["kids"] = boxSet("kids")
            itemsByParent["grown"] = listOf(movie("r", "R"))
            itemsByParent["kids"] = listOf(movie("g", "G"), movie("r2", "R"))
        }
        val h = harness(api)
        val model = h.enter(kid)

        model.openDetail(boxSet("grown"))
        assertNull("nothing paints before the gate", model.detail.value?.item)
        h.settle()
        assertTrue(model.detail.value!!.unavailable)

        model.openDetail(boxSet("kids"))
        h.settle()
        assertEquals("kids", model.detail.value?.item?.name)
        assertEquals(listOf("g"), model.detail.value?.members?.map { it.id })
    }

    @Test fun liveTvIsBlockedByIdentityWhateverTheRating() = runTest {
        val h = harness()
        val model = h.enter(kid)
        val live = listOf(
            JellyfinItemType.TV_CHANNEL, JellyfinItemType.LIVE_TV_CHANNEL, JellyfinItemType.PROGRAM,
            JellyfinItemType.LIVE_TV_PROGRAM, JellyfinItemType.RECORDING,
        ).map { MediaItem(id = it.wire, name = it.wire, type = it, officialRating = "TV-Y") }
        assertTrue(model.visibleItems(live).isEmpty())

        h.session.profile.value = null
        assertTrue("no profile is not a grown-up", model.visibleItems(live).isEmpty())

        h.enter(grownUp)
        assertEquals(live, model.visibleItems(live))
        assertTrue("never on the shared shelf", model.topShelfItems(live).isEmpty())
    }

    @Test fun theSharedShelfJudgesAGrownUpsRowsByTheKidCap() = runTest {
        val h = harness()
        val model = h.enter(grownUp)
        model.prepareForGate(listOf(series("s1", "TV-Y"), series("s2", "TV-MA")))
        val items = listOf(
            movie("g", "G"), movie("u", null), movie("r", "R"), boxSet("set"),
            episode("e1", "s1", 1), episode("e2", "s2", 1),
        )
        assertEquals(listOf("g", "e1"), model.topShelfItems(items).map { it.id })
    }

    @Test fun playResolvesAnEpisodesSeriesAndRefusesTheRest() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["s1"] = series("s1", "TV-Y")
            fullItems["s2"] = series("s2", "TV-MA")
        }
        val h = harness(api)
        val model = h.enter(kid)

        model.play(episode("ok", "s1", 1))
        h.settle()
        assertEquals("ok", model.playing.value?.item?.id)
        model.exitPlayer()

        for (blocked in listOf(episode("no", "s2", 1), movie("u", null), series("s2", "TV-MA"))) {
            model.error.value = null
            model.play(blocked)
            h.settle()
            assertNull("${blocked.id} must not play", model.playing.value)
            assertNotNull(model.error.value)
        }
    }

    @Test fun aSeriesNeverPlaysItsBlockedEpisode() = runTest {
        val api = FakeJellyfinApi().apply {
            episodesBySeries["s1"] = listOf(episode("e1", "s1", 1, "TV-MA"), episode("e2", "s1", 2))
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.play(series("s1", "TV-Y"))
        h.settle()
        assertEquals("e2", model.playing.value?.item?.id)
    }

    @Test fun nextEpisodeSkipsABlockedOne() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["s1"] = series("s1", "TV-Y")
            episodesBySeries["s1"] = listOf(
                episode("e1", "s1", 1), episode("e2", "s1", 2, "TV-MA"), episode("e3", "s1", 3),
            )
        }
        val model = harness(api).enter(kid)
        assertEquals("e3", model.nextEpisodeAfter(episode("e1", "s1", 1))?.id)
        assertNull(model.nextEpisodeAfter(episode("e3", "s1", 3)))
    }

    @Test fun deepLinksGoThroughTheGate() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["u"] = movie("u", null)
            fullItems["e1"] = episode("e1", "s1", 1)
            fullItems["s1"] = series("s1", "TV-Y")
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.openDeepLinkNow("finlet://play/u")
        h.settle()
        assertNull(model.detail.value)
        assertNull(model.playing.value)
        assertNotNull(model.error.value)

        model.openDeepLinkNow("finlet://play/e1")
        h.settle()
        assertEquals("e1", model.playing.value?.item?.id)
    }

    @Test fun extrasAndTrailersComeBackStampedSoTheyPlay() = runTest {
        val api = FakeJellyfinApi().apply {
            fullItems["m1"] = movie("m1", "TV-Y")
            fullItems["r1"] = movie("r1", "R")
            extras["m1"] = listOf(MediaItem(id = "x1", name = "Sing-Along", type = JellyfinItemType.VIDEO))
            localTrailersById["m1"] = listOf(MediaItem(id = "t1", name = "Trailer", type = JellyfinItemType.UNKNOWN))
            localTrailersById["r1"] = listOf(MediaItem(id = "t2", name = "Trailer", type = JellyfinItemType.UNKNOWN))
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.openDetail(movie("m1", "TV-Y"))
        h.settle()
        val extra = model.detail.value!!.extras.single()
        assertEquals("TV-Y", extra.officialRating)
        assertEquals(listOf(extra), model.visibleItems(listOf(extra)))
        model.play(extra)
        h.settle()
        assertEquals("x1", model.playing.value?.item?.id)

        assertEquals(listOf("TV-Y"), model.localTrailers(movie("m1", "TV-Y")).map { it.officialRating })
        assertTrue("a blocked title's trailer", model.localTrailers(movie("r1", "R")).isEmpty())
        val calls = api.localTrailersCalls
        assertTrue(model.localTrailers(movie("m1", "TV-Y").copy(localTrailerCount = 0)).isEmpty())
        assertEquals("no request when the dto says none", calls, api.localTrailersCalls)
    }

    @Test fun personAndStudioPagesAreFiltered() = runTest {
        val all = listOf(movie("g", "G"), movie("r", "R"), movie("u", null))
        val api = FakeJellyfinApi().apply {
            itemsByPerson["p1"] = all
            itemsByStudio["st1"] = all
        }
        val h = harness(api)
        val model = h.enter(kid)
        assertEquals(listOf("g"), model.fetchPersonItems("p1").getOrThrow().map { it.id })
        assertEquals(listOf("g"), model.fetchStudioItems("st1").getOrThrow().map { it.id })
        assertEquals("PremiereDate,SortName", api.itemsQueries.last().sortBy)

        h.enter(grownUp)
        assertEquals(3, model.fetchPersonItems("p1").getOrThrow().size)
        api.itemsFailure = IllegalStateException("down")
        assertTrue(model.fetchPersonItems("p1").isFailure)
    }

    @Test fun searchJudgesEpisodesAndBoxSetsBeforeShowingThem() = runTest {
        val api = FakeJellyfinApi().apply {
            searchItems = listOf(movie("u", null), boxSet("b1"), movie("g", "G"))
            itemsByParent["b1"] = listOf(movie("g2", "G"))
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.search("x")
        h.settle()
        assertEquals(listOf("b1", "g"), model.searchResults.value.map { it.id })
    }

    @Test fun surpriseMeNeverPicksAnUnratedTitle() = runTest {
        val model = harness().enter(kid)
        model.rows.value = listOf(HomeRow("New", listOf(movie("u", null))))
        assertFalse(model.surpriseMe(nowMs = 10_000L))
    }

    @Test fun theSeriesLookupIsABoundedIdsQuery() = runTest {
        val api = FakeJellyfinApi()
        val model = harness(api).enter(kid)
        model.prepareForGate((1..120).map { episode("e$it", "s$it", 1) })
        val sizes = api.itemsQueries.map(ItemQuery::ids).map { it.size }
        assertEquals(listOf(50, 50, 20), sizes)
    }
}
