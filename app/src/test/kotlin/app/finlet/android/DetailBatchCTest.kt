package app.finlet.android

import app.finlet.android.TestHarness.Companion.boxSet
import app.finlet.android.TestHarness.Companion.episode
import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.TestHarness.Companion.series
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSourceInfo
import app.finlet.core.jellyfin.NameIdPair
import app.finlet.core.jellyfin.PersonInfo
import app.finlet.core.jellyfin.PlaybackInfoResponse
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.library.DetailLogic
import app.finlet.core.library.PlayPress
import app.finlet.core.playback.ResumeState
import java.nio.file.Files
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Batch C (05c6b8a): Detail's view-model half. */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailBatchCTest {
    private val scheduler = TestCoroutineScheduler()
    private val dir = Files.createTempDirectory("detail-c").toFile()

    @Before fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        DiscoveryNav.target.value = null
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
        dir.deleteRecursively()
        DiscoveryNav.target.value = null
    }

    private fun harness(api: FakeJellyfinApi) = TestHarness(api, scheduler, dir)

    private fun long(item: MediaItem, position: Double? = null, played: Boolean = false) = item.copy(
        runTimeTicks = 1200L * 10_000_000,
        userData = UserItemData(
            playbackPositionTicks = position?.let { (it * 10_000_000).toLong() },
            played = played,
        ),
    )

    private fun press(data: DetailData, model: AppViewModel): PlayPress = DetailLogic.playPress(
        item = data.item!!,
        known = !data.isShell,
        target = model.seriesTarget(data.episodes),
        loading = data.episodesLoading || data.membersLoading,
    )

    // Play from the first frame

    @Test fun aSeriesHoldsPlayUntilItsEpisodesLand() = runTest(scheduler) {
        val show = series("show", "TV-Y")
        val api = FakeJellyfinApi().apply {
            fullItems["show"] = show
            episodesBySeries["show"] = listOf(episode("e1", "show", 1, "TV-Y"), episode("e2", "show", 2, "TV-Y"))
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.openDetail(show)
        assertEquals(PlayPress.Hold, press(model.detail.value!!, model))
        h.settle()
        assertEquals("e1", (press(model.detail.value!!, model) as PlayPress.Start).item.id)
        assertEquals("s1", model.detail.value?.selectedSeasonId)
    }

    @Test fun aBoxSetHoldsPlayUntilItsMembersLand() = runTest(scheduler) {
        val box = boxSet("box", "G")
        val api = FakeJellyfinApi().apply {
            fullItems["box"] = box
            itemsByParent["box"] = listOf(movie("m1"), movie("m2"))
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.openDetail(box)
        assertTrue(model.detail.value!!.membersLoading)
        h.settle()
        assertFalse(model.detail.value!!.membersLoading)
        assertEquals(listOf("m1", "m2"), model.detail.value?.members?.map { it.id })
    }

    @Test fun aDeepLinkedTitleIsNotPlayableUntilItIsKnown() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply { fullItems["m"] = movie("m") }
        val h = harness(api)
        val model = h.enter(kid)
        model.openDetailById("m")
        // Nothing to draw or play until the gate has judged it.
        assertTrue(model.detail.value!!.isShell)
        assertNull(model.detail.value!!.item)
        h.settle()
        assertEquals(PlayPress.Start(model.detail.value!!.item!!), press(model.detail.value!!, model))
    }

    @Test fun aBlockedTitleNeverLeavesItsShell() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply { fullItems["r"] = movie("r", "R") }
        val h = harness(api)
        val model = h.enter(kid)
        model.openDetail(movie("r", "R"))
        assertTrue(model.detail.value!!.isShell)
        h.settle()
        assertTrue(model.detail.value!!.unavailable)
        assertNull(model.detail.value!!.item)
    }

    @Test fun theLabelKnowsThePositionOnTheFirstFrame() = runTest(scheduler) {
        val h = harness(FakeJellyfinApi())
        val model = h.enter(grownUp)
        val card = long(movie("m"), position = 754.0)
        model.openDetail(card)
        assertEquals("Resume 12:34", DetailLogic.playLabel(card, null, model::resumeState))
        assertEquals("m", DetailLogic.startOverTarget(card, null, model::resumeState)?.id)
    }

    @Test fun startOverLeavesNoResumeForThePlayer() = runTest(scheduler) {
        val card = long(movie("m"), position = 754.0)
        val api = FakeJellyfinApi().apply { fullItems["m"] = card }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.openDetail(card)
        h.settle()
        model.playFromBeginning(model.detail.value!!.item!!)
        h.settle()
        assertEquals(0L, model.playing.value?.startPositionMs)
        assertNull(model.resumeState("m"))
    }

    @Test fun episodesDoNotWaitForSlowerSections() = runTest(scheduler) {
        val show = series("show", "TV-Y")
        val api = FakeJellyfinApi().apply {
            fullItems["show"] = show
            episodesBySeries["show"] = listOf(episode("e1", "show", 1, "TV-Y"))
            // The versions / file-facts request of a movie opened meanwhile.
            fullItems["slow"] = movie("slow")
            itemDelayMillis["slow"] = 60_000
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.openDetail(show)
        val showRoute = model.detail.value!!.routeId
        model.openDetail(movie("slow"))
        scheduler.advanceTimeBy(1_000)
        model.closeDetail()
        assertEquals(showRoute, model.detail.value?.routeId)
        assertEquals(listOf("e1"), model.detail.value?.episodes?.map { it.id })
        h.settle()
        assertEquals("a closed page's answer lands nowhere", "show", model.detail.value?.item?.id)
    }

    @Test fun everyOpenIsItsOwnPage() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply { fullItems["m"] = movie("m") }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.openDetail(movie("m"))
        val first = model.detail.value!!.routeId
        model.openDetail(movie("m"))
        assertNotEquals(first, model.detail.value!!.routeId)
        h.settle()
        model.closeDetail()
        assertEquals(first, model.detail.value!!.routeId)
    }

    // After playback

    @Test fun finishingAnEpisodeMovesThePageUnderThePlayer() = runTest(scheduler) {
        val show = series("show", "TV-Y")
        val first = long(episode("e1", "show", 1, "TV-Y"))
        val second = long(episode("e2", "show", 2, "TV-Y"))
        val api = FakeJellyfinApi().apply {
            fullItems["show"] = show
            episodesBySeries["show"] = listOf(first, second)
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.openDetail(show)
        h.settle()
        assertEquals("e1", model.seriesTarget(model.detail.value!!.episodes)?.id)

        api.episodesBySeries["show"] = listOf(long(first, played = true), second)
        model.reportPlaybackStopped(first, 1190.0, 1200.0, null)
        h.settle()
        val data = model.detail.value!!
        assertTrue(data.episodes.first().userData?.played == true)
        assertEquals("e2", model.seriesTarget(data.episodes)?.id)
    }

    @Test fun stoppingSomethingElseAsksNothingOfThePage() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply { fullItems["show"] = series("show", "TV-Y") }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.openDetail(series("show", "TV-Y"))
        h.settle()
        val calls = api.episodesCalls
        model.reportPlaybackStopped(movie("other"), 100.0, 1200.0, null)
        h.settle()
        assertEquals(calls, api.episodesCalls)
    }

    // Mark watched

    @Test fun aRefusedWatchedMarkIsPutBackAndSaid() = runTest(scheduler) {
        val show = series("show", "TV-Y")
        val started = long(episode("e1", "show", 1, "TV-Y"), position = 300.0)
        val fake = FakeJellyfinApi().apply {
            fullItems["show"] = show
            episodesBySeries["show"] = listOf(started)
            markPlayedFailure = IllegalStateException("refused")
        }
        val h = harness(fake)
        val model = h.enter(grownUp)
        model.rows.value = listOf(HomeRow("Keep Watching", listOf(started), HomeRowKind.KEEP_WATCHING))
        model.openDetail(show)
        h.settle()
        val before = model.detail.value!!
        val rows = model.rows.value

        model.setPlayed(true)
        assertTrue("optimistic", model.detail.value!!.isPlayed)
        assertTrue(model.rows.value.isEmpty())
        h.settle()

        assertEquals(before, model.detail.value)
        assertEquals(rows, model.rows.value)
        assertEquals(300.0, model.resumeState("e1")!!.positionSeconds, 0.0)
        assertEquals(DetailCopy.WATCHED_SYNC_FAILED, model.error.value)

        model.messageShown(DetailCopy.WATCHED_SYNC_FAILED)
        assertNull("so the next failure is news again", model.error.value)
    }

    @Test fun anEmptyHomeKeepsItsOwnExplanation() = runTest(scheduler) {
        val h = harness(FakeJellyfinApi())
        val model = h.enter(grownUp)
        model.rows.value = emptyList()
        model.error.value = "Couldn't load the library. Try again."
        model.messageShown("Couldn't load the library. Try again.")
        assertEquals("Couldn't load the library. Try again.", model.error.value)
    }

    // Sections

    @Test fun sectionsLandFilteredForAKid() = runTest(scheduler) {
        val aladdin = movie("a").copy(
            localTrailerCount = 1, people = listOf(PersonInfo(id = "p", name = "Robin Williams")),
        )
        val set = boxSet("set").copy(name = "Aladdin Collection")
        val api = FakeJellyfinApi().apply {
            fullItems["a"] = aladdin
            localTrailersById["a"] = listOf(MediaItem(id = "t", name = "Trailer", type = JellyfinItemType.VIDEO))
            boxSets = listOf(set)
            itemsByParent["set"] = listOf(aladdin, movie("b"), movie("r", "R"))
            similar["a"] = listOf(movie("s"), movie("sr", "R"), movie("unrated", null))
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.openDetail(movie("a"))
        h.settle()
        val data = model.detail.value!!
        assertEquals(listOf("t"), data.localTrailers.map { it.id })
        assertFalse("plays under its title's rating", model.isBlocked(data.localTrailers.single()))
        assertEquals(listOf("Part of the Aladdin Collection"), data.collectionRows.map { it.title })
        assertEquals(listOf("b"), data.collectionRows.single().members.map { it.id })
        assertEquals(listOf("s"), data.similar.map { it.id })
        assertTrue("cast is a grown-up row", data.people.isEmpty())
        assertNull("so are file facts", data.mediaInfo)
    }

    @Test fun goToSeriesIsOfferedOnlyForASeriesTheProfileMayOpen() = runTest(scheduler) {
        for ((rating, allowed) in listOf("TV-Y" to true, "TV-MA" to false, null to false)) {
            val api = FakeJellyfinApi().apply {
                fullItems["show"] = series("show", rating)
                // Rated on its own, so nothing has looked its series up yet.
                fullItems["e"] = episode("e", "show", 1, "TV-Y")
            }
            val h = harness(api)
            val model = h.enter(kid)
            model.openDetail(episode("e", "show", 1, "TV-Y"))
            h.settle()
            assertEquals("series rated $rating", allowed, model.detail.value!!.canOpenSeries)
            dir.listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    @Test fun goToSeriesStillGoesThroughTheGate() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply {
            fullItems["show"] = series("show", "TV-MA")
            episodesBySeries["show"] = listOf(episode("e", "show", 1, "TV-MA"))
        }
        val h = harness(api)
        val model = h.enter(kid)
        model.openSeries(episode("e", "show", 1, "TV-Y").copy(seriesName = "Show"))
        assertTrue("not even its name", model.detail.value!!.isShell)
        h.settle()
        assertTrue(model.detail.value!!.unavailable)
    }

    @Test fun versionsAreForEveryoneAndFileFactsForGrownUps() = runTest(scheduler) {
        val sources = PlaybackInfoResponse(
            mediaSources = listOf(
                MediaSourceInfo(id = "m", name = "2D", container = "mp4", supportsDirectPlay = true),
                MediaSourceInfo(id = "m3d", name = "3D", container = "mkv", supportsDirectPlay = true),
            ),
            playSessionId = "p",
        )
        for (profile in listOf(kid, grownUp)) {
            val api = FakeJellyfinApi().apply {
                fullItems["m"] = movie("m")
                playbackInfoById["m"] = sources
            }
            val h = harness(api)
            val model = h.enter(profile)
            model.openDetail(movie("m"))
            h.settle()
            assertEquals(listOf("2D", "3D"), model.detail.value!!.versions.map { it.label })
            assertEquals(profile.isGrownUp, model.detail.value!!.mediaInfo != null)
            val facts = model.detail.value!!.mediaInfo
            model.chooseVersion(model.detail.value!!, "m3d")
            h.settle()
            assertEquals("m3d", model.chosenVersion(movie("m")))
            if (profile.isGrownUp) {
                assertNotEquals("the facts follow the version", facts, model.detail.value!!.mediaInfo)
            } else {
                assertNull(model.detail.value!!.mediaInfo)
            }
        }
    }

    // Discovery

    @Test fun onlyGrownUpsReachPersonPages() = runTest(scheduler) {
        val h = harness(FakeJellyfinApi())
        val model = h.enter(kid)
        model.openPerson(PersonInfo(id = "p", name = "Robin Williams"))
        assertNull(DiscoveryNav.target.value)
        model.openStudio(NameIdPair(id = "s", name = "Disney"))
        assertEquals(DiscoveryTarget(DiscoveryTarget.Kind.STUDIO, "s", "Disney"), DiscoveryNav.target.value)

        h.enter(grownUp)
        model.openPerson(PersonInfo(id = "p", name = "Robin Williams"))
        assertEquals(DiscoveryTarget(DiscoveryTarget.Kind.PERSON, "p", "Robin Williams"), DiscoveryNav.target.value)
    }

    @Test fun aPersonPageDoesNotOutliveItsProfile() = runTest(scheduler) {
        val h = harness(FakeJellyfinApi())
        val model = h.enter(grownUp)
        model.openPerson(PersonInfo(id = "p", name = "Robin Williams"))
        h.session.onSessionCleared?.invoke()
        assertNull(DiscoveryNav.target.value)
    }

    @Test fun aWatchedMarkKeepsAPositionSavedMeanwhile() = runTest(scheduler) {
        val api = FakeJellyfinApi().apply {
            fullItems["m"] = long(movie("m"))
            markPlayedFailure = IllegalStateException("refused")
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.continueStates = mapOf("m" to ResumeState.of(300.0, 1200.0))
        model.setPlayed(true, long(movie("m")))
        model.continueStates = mapOf("m" to ResumeState.of(900.0, 1200.0))
        h.settle()
        assertEquals(900.0, model.resumeState("m")!!.positionSeconds, 0.0)
    }
}
