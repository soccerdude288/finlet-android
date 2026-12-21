package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.MediaItem

enum class GridSort(val wire: String) {
    SERVER_ORDER("serverOrder"),
    RELEASE_YEAR("releaseYear"),
    RECENTLY_ADDED("recentlyAdded"),
    ;

    fun title(isPlaylist: Boolean): String = when (this) {
        SERVER_ORDER -> if (isPlaylist) "Playlist Order" else "Name"
        RELEASE_YEAR -> "Release Year"
        RECENTLY_ADDED -> "Recently Added"
    }

    /** This sort's direction in words; natural unless [reversed]. */
    fun directionTitle(isPlaylist: Boolean, reversed: Boolean): String = when (this) {
        SERVER_ORDER -> when {
            isPlaylist -> if (reversed) "Reversed" else "Playlist Order"
            else -> if (reversed) "Z to A" else "A to Z"
        }
        RELEASE_YEAR, RECENTLY_ADDED -> if (reversed) "Oldest First" else "Newest First"
    }
}

/** Movies / Shows narrowing (UX-15). Home videos count as movies. */
enum class GridTypeFilter(val wire: String, val title: String) {
    ALL("all", "Movies & Shows"),
    MOVIES("movies", "Movies"),
    SHOWS("shows", "Shows"),
    ;

    fun includes(item: MediaItem): Boolean = when (this) {
        ALL -> true
        MOVIES -> item.type == JellyfinItemType.MOVIE || item.type == JellyfinItemType.VIDEO
        SHOWS -> item.type == JellyfinItemType.SERIES
    }
}

data class GridArrangement(
    val sort: GridSort = GridSort.SERVER_ORDER,
    /** Against the sort's natural direction: Z to A, or oldest first. */
    val reversed: Boolean = false,
    val genre: String? = null,
    val type: GridTypeFilter = GridTypeFilter.ALL,
    val unwatchedOnly: Boolean = false,
) {
    val isFiltered: Boolean get() = genre != null || type != GridTypeFilter.ALL || unwatchedOnly
    val isDefault: Boolean get() = this == GridArrangement()

    /** The A–Z rail only makes sense while the grid is in name order. */
    fun showsLetterIndex(isPlaylist: Boolean): Boolean = !isPlaylist && sort == GridSort.SERVER_ORDER

    /** Runs after the visibility filter, so it can only narrow what a profile sees. */
    fun apply(
        items: List<MediaItem>,
        isPlayed: (MediaItem) -> Boolean = GridCardState::isPlayed,
    ): List<MediaItem> {
        val kept = items.filter { item ->
            (genre == null || item.genres.orEmpty().contains(genre)) &&
                type.includes(item) &&
                !(unwatchedOnly && isPlayed(item))
        }
        val sorted = when (sort) {
            GridSort.SERVER_ORDER -> kept
            GridSort.RELEASE_YEAR -> kept.stableSortedByDescending { it.productionYear }
            GridSort.RECENTLY_ADDED -> kept.stableSortedByDescending { it.created }
        }
        return if (reversed) sorted.reversed() else sorted
    }

    /** Words for what is active, so a grid says how it is arranged without opening the menu. */
    fun summary(isPlaylist: Boolean): List<String> = buildList {
        val direction = sort.directionTitle(isPlaylist, reversed)
        add(if (sort == GridSort.SERVER_ORDER) direction else "${sort.title(isPlaylist)}, $direction")
        if (type != GridTypeFilter.ALL) add(type.title)
        if (unwatchedOnly) add("Unwatched")
        genre?.let(::add)
    }

    companion object {
        fun genreFacets(items: List<MediaItem>): List<String> =
            items.flatMap { it.genres.orEmpty() }.distinct().sorted()

        /** Movies / Shows is worth offering only when [items] holds both. */
        fun offersTypeFilter(items: List<MediaItem>): Boolean =
            items.any(GridTypeFilter.MOVIES::includes) && items.any(GridTypeFilter.SHOWS::includes)

        /** "12 titles", or "3 of 12 titles" while something is filtered out. */
        fun countLabel(shown: Int, total: Int): String = when {
            shown != total -> "$shown of $total titles"
            total == 1 -> "1 title"
            else -> "$total titles"
        }
    }
}

/**
 * Which Browse chips a profile sees (`FinletTVBrowseFacets` in the Swift
 * repo, 1184bd2). Grown-ups get the server's lists. A kid gets only the
 * genres found on titles they can already see, so no chip opens an empty
 * grid, and no Topics: those are raw keyword tags ("15th century").
 */
object BrowseFacets {
    fun genres(server: List<String>, visibleItems: List<MediaItem>, grownUp: Boolean): List<String> {
        if (grownUp) return server
        val present = visibleItems.flatMapTo(HashSet()) { it.genres.orEmpty() }
        return server.filter { it in present }
    }

    fun tags(server: List<String>, grownUp: Boolean): List<String> =
        if (grownUp) server else emptyList()
}

object GridCardState {
    fun resumeFraction(item: MediaItem): Double? {
        val ticks = item.userData?.playbackPositionTicks?.takeIf { it > 0 } ?: return null
        val runtime = item.runTimeTicks?.takeIf { it > 0 } ?: return null
        return (ticks.toDouble() / runtime.toDouble()).coerceIn(0.0, 1.0)
    }

    fun resumeSeconds(item: MediaItem): Double =
        JellyfinTicks.seconds(item.userData?.playbackPositionTicks ?: 0)

    fun isPlayed(item: MediaItem): Boolean = item.userData?.played == true

    /**
     * The NEW badge rule (`AppStore.showsNewBadge` in the Swift repo,
     * 71bd3a4): added within [MediaItem.NEW_ARRIVAL_WINDOW] and not yet
     * started — not watched, no resume position, and no `PlayedPercentage`
     * (which also covers a series with some episodes seen). A title halfway
     * through is Keep Watching, not new.
     */
    fun showsNewBadge(item: MediaItem, now: java.time.Instant = java.time.Instant.now()): Boolean {
        if (!item.isNewArrival(now) || isPlayed(item)) return false
        val data = item.userData
        return (data?.playbackPositionTicks ?: 0) <= 0 && (data?.playedPercentage ?: 0.0) <= 0.0
    }
}

/** Biggest first, missing values last, ties in their given order. */
private fun <T, R : Comparable<R>> List<T>.stableSortedByDescending(selector: (T) -> R?): List<T> =
    map { it to selector(it) }
        .sortedWith { left, right -> compareValues(right.second, left.second) }
        .map { it.first }
