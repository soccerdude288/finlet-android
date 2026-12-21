package app.finlet.android.ui.search

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import app.finlet.android.ui.FocusMemory
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.search.KidSuggestions
import app.finlet.core.search.SearchSection

/** One row under the search box. [ids] are its cards, in order. */
internal sealed interface SearchRow {
    val key: String
    val title: String
    val ids: List<String>

    data class Results(val section: SearchSection) : SearchRow {
        override val key get() = "search-${section.group.key}"
        override val title get() = section.group.title
        override val ids get() = section.items.map { it.id }
    }

    data class Posters(override val key: String, override val title: String, val items: List<MediaItem>) : SearchRow {
        override val ids get() = items.map { it.id }
    }

    data class Franchises(val tiles: List<KidSuggestions.Franchise>) : SearchRow {
        override val key get() = "kid-franchise"
        override val title get() = "Favorite Friends"
        override val ids get() = tiles.map { it.key }
    }

    data class Genres(val tiles: List<KidSuggestions.GenreTile>) : SearchRow {
        override val key get() = "kid-genre"
        override val title get() = "Kinds of Stories"
        override val ids get() = tiles.map { it.name }
    }

    data class Recents(val terms: List<String>) : SearchRow {
        override val key get() = "recent"
        override val title get() = "Recent Searches"
        override val ids get() = terms
    }
}

/** What goes under the box: results once something is typed, suggestions before. */
internal fun searchRows(
    query: String,
    isKid: Boolean,
    sections: List<SearchSection>,
    suggestions: KidSuggestions,
    recentSearches: List<String>,
): List<SearchRow> = when {
    query.isNotBlank() -> sections.map { SearchRow.Results(it) }
    isKid -> listOf(
        SearchRow.Posters("kid-recent", "Watch Again", suggestions.recentlyWatched),
        SearchRow.Posters("kid-shows", "Your Shows", suggestions.yourShows),
        SearchRow.Posters("kid-favorites", "My favorites", suggestions.favorites),
        SearchRow.Franchises(suggestions.franchises),
        SearchRow.Genres(suggestions.genres),
    ).filter { it.ids.isNotEmpty() }
    recentSearches.isEmpty() -> emptyList()
    else -> listOf(SearchRow.Recents(recentSearches))
}

/** What the screen says besides its rows. */
internal sealed interface SearchNotice {
    data object None : SearchNotice
    data object Searching : SearchNotice

    /** Beside the last results when there are any, else instead of them. */
    data class Failed(val message: String) : SearchNotice
    data class Empty(val query: String) : SearchNotice
}

internal fun searchNotice(query: String, hasResults: Boolean, error: String?, busy: Boolean): SearchNotice = when {
    query.isBlank() -> SearchNotice.None
    busy -> if (hasResults) SearchNotice.None else SearchNotice.Searching
    error != null -> SearchNotice.Failed(error)
    !hasResults -> SearchNotice.Empty(query.trim())
    else -> SearchNotice.None
}

/** Focus keys on Search ("row/card", or a control's own) and where focus goes back to. */
internal object SearchFocus {
    const val FIELD = "field"
    const val VOICE = "voice"
    const val CLEAR = "clear"

    data class Place(val row: Int, val card: Int)

    fun key(row: String, card: String): String = "$row/$card"

    private fun parse(key: String): Pair<String, String>? {
        // Row keys have no slash; a genre or a typed term may.
        val slash = key.indexOf('/')
        return if (slash > 0 && slash < key.lastIndex) key.substring(0, slash) to key.substring(slash + 1) else null
    }

    fun isCard(key: String): Boolean = parse(key) != null

    fun place(key: String?, rows: List<SearchRow>): Place? {
        val (rowKey, card) = key?.let(::parse) ?: return null
        val row = rows.indexOfFirst { it.key == rowKey }
        if (row < 0) return null
        val index = rows[row].ids.indexOf(card)
        return if (index < 0) null else Place(row, index)
    }

    /**
     * Where focus belongs among [rows]: on [key] if it is still there, else on
     * what took its place, else on the search box. [before] is what the rows
     * were when [key] had focus.
     */
    fun resolve(key: String?, rows: List<SearchRow>, before: List<SearchRow>): String {
        if (key == null) return FIELD
        if (!isCard(key)) return if (key == VOICE) VOICE else FIELD
        if (place(key, rows) != null) return key
        val was = place(key, before) ?: return FIELD
        val row = rows.firstOrNull { it.key == before[was.row].key }
        if (row != null) return key(row.key, row.ids[was.card.coerceAtMost(row.ids.lastIndex)])
        val neighbour = rows.getOrNull(was.row.coerceAtMost(rows.lastIndex)) ?: return FIELD
        return key(neighbour.key, neighbour.ids.first())
    }
}

/** Search's place, kept while Detail, a grid or a person's page covers it. */
@Stable
class SearchMemory {
    val focus = FocusMemory()
    val list = LazyListState()
    private val rowStates = mutableMapOf<String, LazyListState>()

    /** The rows last on screen. */
    internal var rows: List<SearchRow> = emptyList()

    /** Focus is on one of Search's own controls. */
    internal var contentFocused = false
    private var scrolledFor: String? = null

    internal fun row(key: String): LazyListState = rowStates.getOrPut(key) { LazyListState() }

    /** Another query's results start at the left; coming back to the same one doesn't. */
    internal fun startRowsFor(query: String) {
        if (scrolledFor == query) return
        scrolledFor = query
        rowStates.filterKeys { it.startsWith("search-") }.values.forEach { it.requestScrollToItem(0) }
    }

    fun reset() {
        focus.forget()
        list.requestScrollToItem(0)
        rowStates.clear()
        rows = emptyList()
        scrolledFor = null
    }
}
