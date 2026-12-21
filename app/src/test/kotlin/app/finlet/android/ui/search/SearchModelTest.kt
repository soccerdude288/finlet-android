package app.finlet.android.ui.search

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.search.KidSuggestions
import app.finlet.core.search.SearchGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchModelTest {
    private fun movie(id: String, genres: List<String>? = null) = MediaItem(
        id = id, name = id, type = JellyfinItemType.MOVIE, genres = genres, imageTags = mapOf("Primary" to "t"),
    )

    private fun show(id: String) = MediaItem(id = id, name = id, type = JellyfinItemType.SERIES)

    private fun results(vararg items: MediaItem) = searchRows(
        query = "x",
        isKid = false,
        sections = SearchGroup.grouped(items.toList(), kid = false),
        suggestions = KidSuggestions(),
        recentSearches = listOf("typed before"),
    )

    private fun kidRows(suggestions: KidSuggestions) = searchRows("", true, emptyList(), suggestions, emptyList())

    // Notices

    @Test fun nothingTypedSaysNothing() {
        assertEquals(SearchNotice.None, searchNotice("  ", hasResults = false, error = "Couldn't search", busy = false))
    }

    @Test fun lookingIsSaidOnlyWhileThereIsNothingToShow() {
        assertEquals(SearchNotice.Searching, searchNotice("movie", hasResults = false, error = null, busy = true))
        assertEquals(SearchNotice.None, searchNotice("movie", hasResults = true, error = null, busy = true))
    }

    @Test fun aRetryInFlightTakesTheFailureDown() {
        assertEquals(SearchNotice.Searching, searchNotice("movie", hasResults = false, error = "Couldn't search", busy = true))
    }

    @Test fun aFailureIsSaidWithOrWithoutOldResults() {
        val failed = SearchNotice.Failed("Couldn't search")
        assertEquals(failed, searchNotice("movie", hasResults = false, error = "Couldn't search", busy = false))
        assertEquals(failed, searchNotice("movie", hasResults = true, error = "Couldn't search", busy = false))
    }

    @Test fun anEmptyAnswerNamesTheQuery() {
        assertEquals(SearchNotice.Empty("movie"), searchNotice(" movie ", hasResults = false, error = null, busy = false))
        assertEquals(SearchNotice.None, searchNotice("movie", hasResults = true, error = null, busy = false))
    }

    // Rows

    @Test fun recentSearchesAreForGrownUpsBeforeTyping() {
        assertEquals(
            listOf("recent"),
            searchRows("", false, emptyList(), KidSuggestions(), listOf("frozen")).map { it.key },
        )
        assertEquals(emptyList<SearchRow>(), searchRows("", true, emptyList(), KidSuggestions(), listOf("frozen")))
        assertEquals(listOf("search-movies"), results(movie("m")).map { it.key })
    }

    @Test fun aKidsEmptyRowsAreLeftOut() {
        val rows = kidRows(
            KidSuggestions(
                yourShows = listOf(show("bluey")),
                genres = listOf(KidSuggestions.GenreTile("Family", movie("ts"))),
            ),
        )
        assertEquals(listOf("kid-shows", "kid-genre"), rows.map { it.key })
        assertEquals(listOf("Your Shows", "Kinds of Stories"), rows.map { it.title })
    }

    // Focus

    @Test fun aCardThatIsStillThereKeepsFocus() {
        val rows = results(movie("m1"), movie("m2"), show("s1"))
        assertEquals("search-movies/m2", SearchFocus.resolve("search-movies/m2", rows, rows))
        assertEquals(SearchFocus.Place(0, 1), SearchFocus.place("search-movies/m2", rows))
        assertEquals(SearchFocus.Place(1, 0), SearchFocus.place("search-shows/s1", rows))
    }

    @Test fun theSameTitleInAnotherRowIsAnotherCard() {
        val rows = kidRows(KidSuggestions(recentlyWatched = listOf(show("b")), yourShows = listOf(show("a"), show("b"))))
        assertEquals(SearchFocus.Place(0, 0), SearchFocus.place("kid-recent/b", rows))
        assertEquals(SearchFocus.Place(1, 1), SearchFocus.place("kid-shows/b", rows))
    }

    @Test fun aGenreWithASlashInItsNameIsFound() {
        val rows = kidRows(KidSuggestions(genres = listOf(KidSuggestions.GenreTile("Action/Adventure", movie("m")))))
        assertEquals(SearchFocus.Place(0, 0), SearchFocus.place("kid-genre/Action/Adventure", rows))
    }

    @Test fun focusGoesToTheNeighbourOfAnUnheartedCard() {
        val before = kidRows(KidSuggestions(favorites = listOf(movie("a"), movie("b"), movie("c"))))
        val middle = kidRows(KidSuggestions(favorites = listOf(movie("a"), movie("c"))))
        assertEquals("kid-favorites/c", SearchFocus.resolve("kid-favorites/b", middle, before))
        val last = kidRows(KidSuggestions(favorites = listOf(movie("a"), movie("b"))))
        assertEquals("kid-favorites/b", SearchFocus.resolve("kid-favorites/c", last, before))
    }

    @Test fun theLastCardOfARowHandsFocusToTheNextRow() {
        val before = kidRows(
            KidSuggestions(
                favorites = listOf(movie("a")),
                genres = listOf(KidSuggestions.GenreTile("Family", movie("ts"))),
            ),
        )
        val after = kidRows(KidSuggestions(genres = listOf(KidSuggestions.GenreTile("Family", movie("ts")))))
        assertEquals("kid-genre/Family", SearchFocus.resolve("kid-favorites/a", after, before))
        assertEquals(SearchFocus.FIELD, SearchFocus.resolve("kid-favorites/a", emptyList(), before))
    }

    @Test fun anythingElseGoesBackToTheBox() {
        val rows = results(movie("m1"))
        assertEquals(SearchFocus.FIELD, SearchFocus.resolve(null, rows, rows))
        assertEquals(SearchFocus.FIELD, SearchFocus.resolve(SearchFocus.CLEAR, rows, rows))
        assertEquals(SearchFocus.VOICE, SearchFocus.resolve(SearchFocus.VOICE, rows, rows))
        assertEquals(SearchFocus.FIELD, SearchFocus.resolve("search-shows/gone", rows, rows))
        assertNull(SearchFocus.place(SearchFocus.FIELD, rows))
    }
}
