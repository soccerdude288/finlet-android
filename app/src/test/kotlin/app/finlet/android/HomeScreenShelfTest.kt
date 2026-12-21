package app.finlet.android

import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.data.FakeWatchNextChannel
import app.finlet.android.data.WatchNextPublisher
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.TopShelfSnapshot.SectionKind
import app.finlet.core.parental.KidRating
import app.finlet.core.playback.ResumeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the view model puts on the TV's home screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeScreenShelfTest {
    @get:Rule val temp = TemporaryFolder()

    @After fun tearDown() = Dispatchers.resetMain()

    private val channel = FakeWatchNextChannel()

    private fun TestScope.harness(api: FakeJellyfinApi = FakeJellyfinApi()): TestHarness {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return TestHarness(api, testScheduler, temp.newFolder()).also { it.model.watchNext = WatchNextPublisher(channel) }
    }

    private fun rated(id: String, seriesId: String, rating: String?) = MediaItem(
        id = id, name = id, type = JellyfinItemType.EPISODE, officialRating = rating,
        seriesId = seriesId, seriesName = "Show $seriesId", parentIndexNumber = 1, indexNumber = 2,
    )

    private fun ids(kind: SectionKind) =
        channel.lastSnapshot?.sections?.firstOrNull { it.kind == kind }?.items?.map { it.id }.orEmpty()

    @Test fun nextUpIsItsOwnKindAndKeepsTheStrictestKidsCap() = runTest {
        val h = harness()
        h.session.users.value = listOf(kid, grownUp)
        val model = h.enter(grownUp)
        model.kidRatings.value = mapOf(kid.id to KidRating.TV_Y)
        model.rows.value = listOf(
            HomeRow("Keep Watching", listOf(movie("keep", "TV-Y"), movie("pg", "PG")), HomeRowKind.KEEP_WATCHING),
            HomeRow(
                "Next Up",
                listOf(rated("ok", "s1", "TV-Y"), rated("teen", "s2", "TV-14"), rated("unrated", "s3", null)),
                HomeRowKind.NEXT_UP,
            ),
            HomeRow("Recently Added", listOf(movie("new", "G"), movie("r", "R")), HomeRowKind.RECENTLY_ADDED),
        )
        model.updateWatchNext()
        assertEquals(listOf("keep"), ids(SectionKind.CONTINUE))
        assertEquals("an unknown or higher rating never reaches the shared shelf", listOf("ok"), ids(SectionKind.NEXT))
        assertTrue("r" !in ids(SectionKind.RECENT))
    }

    @Test fun keepWatchingCarriesThisDevicesPlaceAndPlays() = runTest {
        val h = harness()
        val model = h.enter(grownUp)
        model.resumeStates.value = mapOf("a" to ResumeState(90.0, 600.0, updatedAtEpochMillis = 77))
        model.rows.value = listOf(HomeRow("Keep Watching", listOf(movie("a")), HomeRowKind.KEEP_WATCHING))
        model.updateWatchNext()
        val item = channel.lastSnapshot!!.sections.single().items.single()
        assertEquals(90_000L, item.positionMillis)
        assertEquals(600_000L, item.durationMillis)
        assertEquals(77L, item.lastEngagementMillis)
        assertEquals("finlet://play/a", item.playURL)

        // Watching on is a change worth writing; the same shelf again isn't.
        model.updateWatchNext()
        assertEquals(1, channel.publishCount)
        model.resumeStates.value = mapOf("a" to ResumeState(120.0, 600.0, updatedAtEpochMillis = 99))
        model.updateWatchNext()
        assertEquals(2, channel.publishCount)
    }

    @Test fun artCarriesTheSavedAddressNotTheOneTheSessionIsOn() = runTest {
        val h = harness()
        val model = h.enter(grownUp)
        // What imageUrl answers with, as a session pinned to a literal would.
        h.api.baseUrl = "http://example.test".toHttpUrl()
        model.rows.value = listOf(HomeRow("Keep Watching", listOf(movie("a")), HomeRowKind.KEEP_WATCHING))
        model.updateWatchNext()
        val art = channel.lastSnapshot!!.sections.single().items.single().imageURL!!
        assertTrue(art, art.startsWith("http://server.test/img/a"))
    }

    @Test fun extrasKeepTheServersPlaceOnThisDevice() = runTest {
        val film = movie("film")
        val extra = MediaItem(
            id = "x", name = "Sing-along", type = JellyfinItemType.VIDEO,
            runTimeTicks = 6_000_000_000,
            userData = app.finlet.core.jellyfin.UserItemData(
                playbackPositionTicks = 900_000_000, lastPlayedDate = "2026-11-01T00:00:00Z",
            ),
        )
        val api = FakeJellyfinApi().apply {
            fullItems["film"] = film
            extras["film"] = listOf(extra)
        }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.openDetail(film)
        h.settle()
        assertEquals(listOf("x"), model.detail.value?.extras?.map { it.id })
        assertEquals(90.0, model.resumeStates.value["x"]?.positionSeconds ?: 0.0, 0.01)
    }
}
