package app.finlet.core.search

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.util.LoadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchGroupingTest {
    private fun item(
        id: String,
        name: String,
        type: JellyfinItemType = JellyfinItemType.MOVIE,
        rating: String? = "G",
        genres: List<String>? = null,
        seriesId: String? = null,
        userData: UserItemData? = null,
        imageTags: Map<String, String>? = null,
        backdropImageTags: List<String>? = null,
    ) = MediaItem(
        id = id,
        name = name,
        type = type,
        officialRating = rating,
        genres = genres,
        seriesId = seriesId,
        userData = userData,
        imageTags = imageTags,
        backdropImageTags = backdropImageTags,
    )

    @Test
    fun grownUpGroupsInOrder() {
        val results = listOf(
            item("e1", "Pilot", type = JellyfinItemType.EPISODE),
            item("p1", "Tom Hanks", type = JellyfinItemType.PERSON, rating = null),
            item("m1", "Big"),
            item("s1", "Bluey", type = JellyfinItemType.SERIES),
            item("c1", "Toy Story Collection", type = JellyfinItemType.BOX_SET),
            item("v1", "Birthday", type = JellyfinItemType.VIDEO),
        )
        val groups = SearchGroup.grouped(results, kid = false)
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
        assertEquals(listOf("m1", "v1"), groups[0].items.map { it.id })
    }

    @Test
    fun kidGroupsAreShowsThenMoviesOnly() {
        val results = listOf(
            item("m1", "Big"),
            item("p1", "Tom Hanks", type = JellyfinItemType.PERSON, rating = null),
            item("e1", "Pilot", type = JellyfinItemType.EPISODE),
            item("c1", "Collection", type = JellyfinItemType.BOX_SET),
            item("s1", "Bluey", type = JellyfinItemType.SERIES),
        )
        val groups = SearchGroup.grouped(results, kid = true)
        assertEquals(listOf(SearchGroup.SHOWS, SearchGroup.MOVIES), groups.map { it.group })
        assertEquals(listOf("s1", "m1"), groups.flatMap { it.items }.map { it.id })
    }

    @Test
    fun suggestionsStayInsideTheLibrary() {
        val show = item("bluey", "Bluey", type = JellyfinItemType.SERIES, rating = "TV-Y")
        val otherShow = item("peppa", "Peppa Pig", type = JellyfinItemType.SERIES, rating = "TV-Y")
        val library = listOf(
            otherShow,
            show,
            item("fz", "Frozen"),
            item("fz2", "Frozen II"),
            item("ts", "Toy Story", genres = listOf("Family"), imageTags = mapOf("Primary" to "t1")),
            item("ts2", "Toy Story 2", genres = listOf("Family")),
        )
        val recent = listOf(
            item("ep1", "Episode", type = JellyfinItemType.EPISODE, rating = null, seriesId = "bluey"),
            item("outside", "Not In Library"),
            item("ep2", "Other show episode", type = JellyfinItemType.EPISODE, rating = null, seriesId = "hidden-series"),
        )
        val picks = KidSuggestions.build(library = library, recent = recent, favoriteIds = setOf("fz", "elsewhere"))
        assertEquals(listOf("bluey"), picks.recentlyWatched.map { it.id })
        assertEquals(listOf("bluey", "peppa"), picks.yourShows.map { it.id })
        assertEquals(listOf("fz"), picks.favorites.map { it.id })
        assertEquals(setOf("Frozen", "Toy Story"), picks.franchises.map { it.name }.toSet())
        assertEquals(listOf("Family"), picks.genres.map { it.name })
        assertEquals("ts", picks.genres.first().artwork.id)
        val libraryIds = library.map { it.id }.toSet()
        val everything = picks.recentlyWatched + picks.yourShows + picks.favorites +
            picks.franchises.flatMap { it.items } + picks.genres.map { it.artwork }
        assertTrue(everything.all { it.id in libraryIds })
    }

    @Test
    fun yourShowsOrdersStartedFirst() {
        val unstarted = item("a", "Arthur", type = JellyfinItemType.SERIES)
        val startedByPct = item("b", "Bluey", type = JellyfinItemType.SERIES, userData = UserItemData(playedPercentage = 25.0))
        val startedByPlayed = item("c", "Curious George", type = JellyfinItemType.SERIES, userData = UserItemData(played = true))
        val picks = KidSuggestions.build(
            library = listOf(unstarted, startedByPct, startedByPlayed),
            recent = emptyList(),
            favoriteIds = emptySet(),
        )
        assertEquals(listOf("b", "c", "a"), picks.yourShows.map { it.id })
    }

    @Test
    fun franchiseKeys() {
        assertEquals("Toy Story", KidSuggestions.franchiseKey("Toy Story 3").second)
        assertEquals("Frozen", KidSuggestions.franchiseKey("Frozen II").second)
        assertEquals("Cars", KidSuggestions.franchiseKey("Cars 3: Driven to Win").second)
        assertEquals("Lego", KidSuggestions.franchiseKey("The Lego Movie").second)
    }

    @Test
    fun recentSearchesNewestFirstDedupedAndCapped() {
        var list = emptyList<String>()
        list = RecentSearches.record(list, "frozen")
        list = RecentSearches.record(list, "cars")
        list = RecentSearches.record(list, "Frozen")
        assertEquals(listOf("Frozen", "cars"), list)
        list = RecentSearches.record(list, "   ")
        assertEquals(listOf("Frozen", "cars"), list)
        for (n in 0 until 20) {
            list = RecentSearches.record(list, "term $n")
        }
        assertEquals(RecentSearches.LIMIT, list.size)
        assertEquals("term 19", list.first())
    }

    @Test
    fun searchStateKeepsAnsweredTerm() {
        val frozen = item("g", "Frozen")
        val (started, id) = SearchSessionState().begin("frozen", profileId = "p")
        val requestId = id!!
        // Local first pass leaves answeredTerm null so the server merge still runs.
        val localPass = started.finish(
            result = Result.success(listOf(frozen)),
            visibleResults = listOf(frozen),
            profileId = "p",
            requestId = requestId,
            currentProfileId = "p",
        )
        assertNull(localPass.answeredTerm)
        // Server answer sets answeredTerm.
        val answered = localPass.finish(
            result = Result.success(listOf(frozen)),
            visibleResults = listOf(frozen),
            profileId = "p",
            requestId = requestId,
            currentProfileId = "p",
            term = "frozen",
        )
        assertEquals("frozen", answered.answeredTerm)
        assertEquals(LoadState.Loaded, answered.phase)
        // Clearing the query resets answeredTerm.
        val (cleared, clearedId) = answered.begin("", profileId = "p")
        assertNull(clearedId)
        assertNull(cleared.answeredTerm)
        assertEquals(LoadState.Empty, cleared.phase)
    }
}
