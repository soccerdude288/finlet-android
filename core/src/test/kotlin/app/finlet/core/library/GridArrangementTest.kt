package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.UserItemData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GridArrangementTest {

    @Test
    fun serverOrderKeepsInputOrder() {
        val items = listOf(item("b", "Bravo"), item("a", "Alpha"), item("c", "Charlie"))
        assertEquals(
            listOf("b", "a", "c"),
            GridArrangement(sort = GridSort.SERVER_ORDER).apply(items).map { it.id },
        )
    }

    private val mixed = listOf(
        item("a", "Aladdin", year = 1992),
        item("b", "Bluey", year = 2018, played = true, type = JellyfinItemType.SERIES),
        item("c", "Cars", year = 2006),
        item("v", "Birthday", year = 2020, type = JellyfinItemType.VIDEO),
    )

    private fun GridArrangement.ids(items: List<MediaItem> = mixed) = apply(items).map { it.id }

    @Test
    fun directionReversesNameOrder() {
        assertEquals(listOf("v", "c", "b", "a"), GridArrangement(reversed = true).ids())
    }

    @Test
    fun directionOnYearIsOldestFirst() {
        val byYear = GridArrangement(sort = GridSort.RELEASE_YEAR)
        assertEquals(listOf("v", "b", "c", "a"), byYear.ids())
        assertEquals(listOf("a", "c", "b", "v"), byYear.copy(reversed = true).ids())
    }

    @Test
    fun typeFilterCountsHomeVideosAsMovies() {
        assertEquals(listOf("a", "c", "v"), GridArrangement(type = GridTypeFilter.MOVIES).ids())
        assertEquals(listOf("b"), GridArrangement(type = GridTypeFilter.SHOWS).ids())
        assertTrue(GridArrangement.offersTypeFilter(mixed))
        assertFalse(GridArrangement.offersTypeFilter(mixed.filter { it.id != "b" }))
    }

    @Test
    fun unwatchedUsesTheGivenRule() {
        val unwatched = GridArrangement(unwatchedOnly = true)
        assertEquals(listOf("a", "c", "v"), unwatched.ids())
        assertEquals(listOf("b", "c", "v"), unwatched.apply(mixed) { it.id == "a" }.map { it.id })
    }

    @Test
    fun summaryNamesWhatIsActive() {
        assertEquals(listOf("A to Z"), GridArrangement().summary(isPlaylist = false))
        val busy = GridArrangement(
            sort = GridSort.RECENTLY_ADDED,
            reversed = true,
            genre = "Comedy",
            type = GridTypeFilter.SHOWS,
            unwatchedOnly = true,
        )
        assertEquals(
            listOf("Recently Added, Oldest First", "Shows", "Unwatched", "Comedy"),
            busy.summary(isPlaylist = false),
        )
        assertEquals(listOf("Playlist Order"), GridArrangement().summary(isPlaylist = true))
        assertTrue(busy.isFiltered)
        // A direction alone is not a filter, but Clear Filters still resets it.
        assertFalse(GridArrangement(reversed = true).isFiltered)
        assertFalse(GridArrangement(reversed = true).isDefault)
    }

    @Test
    fun countSaysHowManyAreFilteredOut() {
        assertEquals("12 titles", GridArrangement.countLabel(12, 12))
        assertEquals("1 title", GridArrangement.countLabel(1, 1))
        assertEquals("3 of 12 titles", GridArrangement.countLabel(3, 12))
    }

    @Test
    fun letterRailOnlyInNameOrder() {
        assertTrue(GridArrangement().showsLetterIndex(isPlaylist = false))
        assertFalse(GridArrangement(sort = GridSort.RELEASE_YEAR).showsLetterIndex(isPlaylist = false))
        assertFalse(GridArrangement().showsLetterIndex(isPlaylist = true))
    }

    @Test
    fun releaseYearSortsDescendingWithNullsLast() {
        val items = listOf(
            item("old", "Old", year = 1999),
            item("new", "New", year = 2024),
            item("mid", "Mid", year = 2010),
            item("none", "None", year = null),
        )
        assertEquals(
            listOf("new", "mid", "old", "none"),
            GridArrangement(sort = GridSort.RELEASE_YEAR).apply(items).map { it.id },
        )
    }

    @Test
    fun recentlyAddedSortsByDateCreatedDescending() {
        val items = listOf(
            item("a", "A", created = "2020-01-01T00:00:00Z"),
            item("c", "C", created = "2024-06-01T00:00:00Z"),
            item("b", "B", created = "2022-03-01T00:00:00Z"),
            item("none", "None", created = null),
        )
        assertEquals(
            listOf("c", "b", "a", "none"),
            GridArrangement(sort = GridSort.RECENTLY_ADDED).apply(items).map { it.id },
        )
    }

    @Test
    fun genreFilterAndFacetsUseOnlyPassedItems() {
        val visible = listOf(
            item("pg", "PG Adventure", genres = listOf("Adventure", "Kids")),
            item("g", "G Comedy", genres = listOf("Comedy")),
        )
        // Facets are derived after the rating filter: only what the caller
        // already made visible contributes, so a kid-hidden TV-14 Action title
        // never appears here.
        assertEquals(listOf("Adventure", "Comedy", "Kids"), GridArrangement.genreFacets(visible))

        val filtered = GridArrangement(genre = "Adventure").apply(visible)
        assertEquals(listOf("pg"), filtered.map { it.id })
        assertFalse(GridArrangement.genreFacets(visible).contains("Action"))
    }

    @Test
    fun resumeFractionFromUserDataTicks() {
        val half = item(
            "half",
            "Half",
            runtimeTicks = JellyfinTicks.PER_SECOND * 100,
            positionTicks = JellyfinTicks.PER_SECOND * 50,
        )
        assertEquals(0.5, GridCardState.resumeFraction(half)!!, 0.0001)

        val played = item(
            "done",
            "Done",
            runtimeTicks = JellyfinTicks.PER_SECOND * 100,
            positionTicks = 0,
            played = true,
        )
        assertNull(GridCardState.resumeFraction(played))
        assertTrue(GridCardState.isPlayed(played))

        assertNull(GridCardState.resumeFraction(item("fresh", "Fresh")))
        assertFalse(GridCardState.isPlayed(item("fresh", "Fresh")))
    }

    @Test
    fun newBadgeNeedsARecentUnwatchedTitle() {
        val now = java.time.Instant.parse("2027-01-15T00:00:00Z")
        fun at(daysAgo: Double) = now.minusSeconds((daysAgo * 86_400).toLong()).toString()
        assertTrue(GridCardState.showsNewBadge(item("fresh", "Fresh", created = at(2.0)), now))
        assertTrue(GridCardState.showsNewBadge(item("edge", "Edge", created = at(13.9)), now))
        assertFalse(GridCardState.showsNewBadge(item("old", "Old", created = at(15.0)), now))
        // A watched title is not new to the viewer.
        assertFalse(GridCardState.showsNewBadge(item("seen", "Seen", created = at(2.0), played = true), now))
        // A title halfway through is Keep Watching, not new.
        assertFalse(
            GridCardState.showsNewBadge(item("mid", "Mid", created = at(2.0), positionTicks = 6_000_000_000L), now),
        )
        // No date, no badge.
        assertFalse(GridCardState.showsNewBadge(item("none", "None"), now))
        // A date well in the future is bad metadata, not news.
        assertFalse(GridCardState.showsNewBadge(item("future", "Future", created = at(-10.0)), now))
    }

    @Test
    fun newBadgeSkipsEpisodesAndParsesDotNetFractions() {
        val now = java.time.Instant.parse("2027-01-15T00:00:00Z")
        val episode = MediaItem(
            id = "e", name = "e", type = JellyfinItemType.EPISODE,
            dateCreated = "2027-01-14T07:20:00Z",
        )
        // A new episode of an old show is Next Up, not a new title.
        assertFalse(episode.isNewArrival(now))
        assertTrue(
            item("net", "Net", created = "2027-01-14T07:20:00.1234567Z").isNewArrival(now),
        )
    }

    private fun item(
        id: String,
        name: String,
        year: Int? = null,
        created: String? = null,
        genres: List<String>? = null,
        runtimeTicks: Long? = null,
        positionTicks: Long? = null,
        played: Boolean? = null,
        type: JellyfinItemType = JellyfinItemType.MOVIE,
    ): MediaItem =
        MediaItem(
            id = id,
            name = name,
            type = type,
            productionYear = year,
            dateCreated = created,
            genres = genres,
            runTimeTicks = runtimeTicks,
            userData = if (positionTicks != null || played != null) {
                UserItemData(
                    playbackPositionTicks = positionTicks,
                    played = played,
                )
            } else {
                null
            },
        )
}
