package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinDate
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.UserItemData
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports `testNewBadgeNeedsRecentUnwatchedTitle` and `testNewArrival…` (Swift repo, 71bd3a4). */
class NewArrivalAndFacetsTest {
    private val now = Instant.ofEpochSecond(1_800_000_000)

    private fun movie(
        id: String,
        ageDays: Double,
        type: JellyfinItemType = JellyfinItemType.MOVIE,
        userData: UserItemData? = null,
    ) = MediaItem(
        id = id,
        name = id,
        type = type,
        dateCreated = now.minus(Duration.ofSeconds((ageDays * 86_400).toLong())).toString(),
        userData = userData,
    )

    @Test
    fun newBadgeNeedsRecentUnwatchedTitle() {
        assertTrue(GridCardState.showsNewBadge(movie("fresh", 2.0), now))
        assertTrue(GridCardState.showsNewBadge(movie("edge", 13.9), now))
        assertFalse("past the window", GridCardState.showsNewBadge(movie("old", 15.0), now))
        assertFalse(
            "a title the viewer has watched is not new to them",
            GridCardState.showsNewBadge(movie("seen", 2.0, userData = UserItemData(played = true)), now),
        )
        assertFalse(
            "a title halfway through is Keep Watching, not new",
            GridCardState.showsNewBadge(
                movie("started", 2.0, userData = UserItemData(playbackPositionTicks = 600L * 10_000_000)),
                now,
            ),
        )
        assertFalse(
            "a series with some episodes seen is not new either",
            GridCardState.showsNewBadge(
                movie("partly", 2.0, JellyfinItemType.SERIES, UserItemData(playedPercentage = 30.0)),
                now,
            ),
        )
    }

    @Test
    fun newArrivalIgnoresEpisodesFutureDatesAndMissingDates() {
        assertFalse(
            "a new episode of an old show is Next Up, not a new title",
            movie("e", 1.0, JellyfinItemType.EPISODE).isNewArrival(now),
        )
        assertFalse("no date, no badge", MediaItem(id = "n", name = "n", type = JellyfinItemType.MOVIE).isNewArrival(now))
        assertFalse("a date well in the future is bad metadata", movie("f", -10.0).isNewArrival(now))
        assertTrue("a few hours of clock skew is fine", movie("skew", -0.2).isNewArrival(now))
        assertTrue(movie("s", 1.0, JellyfinItemType.SERIES).isNewArrival(now))
        assertTrue(movie("b", 1.0, JellyfinItemType.BOX_SET).isNewArrival(now))
        // .NET writes a 7-digit fraction; the parser clamps it.
        assertTrue(
            MediaItem(id = "d", name = "d", type = JellyfinItemType.MOVIE, dateCreated = "2027-01-14T07:20:00.1234567Z")
                .isNewArrival(JellyfinDate.parse("2027-01-15T00:00:00Z")!!),
        )
    }

    @Test
    fun kidsSeeOnlyGenresOnTitlesTheyCanWatchAndNoTopics() {
        val server = listOf("Action", "Animation", "Horror", "Family")
        val visible = listOf(
            MediaItem(id = "1", name = "1", type = JellyfinItemType.MOVIE, genres = listOf("Family", "Animation")),
            MediaItem(id = "2", name = "2", type = JellyfinItemType.MOVIE, genres = null),
        )
        assertEquals(listOf("Animation", "Family"), BrowseFacets.genres(server, visible, grownUp = false))
        assertEquals(server, BrowseFacets.genres(server, visible, grownUp = true))
        assertEquals(emptyList<String>(), BrowseFacets.tags(listOf("1600s"), grownUp = false))
        assertEquals(listOf("1600s"), BrowseFacets.tags(listOf("1600s"), grownUp = true))
    }
}
