package app.finlet.core.search

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import java.util.Locale

/**
 * Search result grouping (port of FinletTVSearchGroup in AppStore+FinletTVSearch.swift).
 */
enum class SearchGroup(val key: String, val title: String) {
    MOVIES("movies", "Movies"),
    SHOWS("shows", "Shows"),
    EPISODES("episodes", "Episodes"),
    PEOPLE("people", "People"),
    COLLECTIONS("collections", "Collections"),
    ;

    companion object {
        fun groupFor(item: MediaItem): SearchGroup? = when (item.type) {
            JellyfinItemType.MOVIE, JellyfinItemType.VIDEO -> MOVIES
            JellyfinItemType.SERIES -> SHOWS
            JellyfinItemType.EPISODE -> EPISODES
            JellyfinItemType.PERSON -> PEOPLE
            JellyfinItemType.BOX_SET -> COLLECTIONS
            else -> null
        }

        /**
         * Non-empty groups in display order, each keeping the input order.
         * [kid] keeps only Shows and Movies, shows first: no people, no
         * episodes, no collections.
         */
        fun grouped(items: List<MediaItem>, kid: Boolean): List<SearchSection> {
            val order = if (kid) {
                listOf(SHOWS, MOVIES)
            } else {
                listOf(MOVIES, SHOWS, EPISODES, PEOPLE, COLLECTIONS)
            }
            val allowed = order.toSet()
            val buckets = HashMap<SearchGroup, MutableList<MediaItem>>()
            for (item in items) {
                val group = groupFor(item) ?: continue
                if (group !in allowed) continue
                buckets.getOrPut(group) { mutableListOf() }.add(item)
            }
            return order.mapNotNull { group ->
                val list = buckets[group]
                if (list.isNullOrEmpty()) null else SearchSection(group, list)
            }
        }
    }
}

data class SearchSection(
    val group: SearchGroup,
    val items: List<MediaItem>,
)

/**
 * Picture-first things to pick before a kid types anything (port of
 * FinletTVKidSuggestions). Built only from [library] (the kid's visible
 * items) and [recent] (filtered recent activity), so nothing here can be
 * wider than what the kid already sees.
 */
data class KidSuggestions(
    val recentlyWatched: List<MediaItem> = emptyList(),
    val yourShows: List<MediaItem> = emptyList(),
    val favorites: List<MediaItem> = emptyList(),
    val franchises: List<Franchise> = emptyList(),
    val genres: List<GenreTile> = emptyList(),
) {
    data class Franchise(
        val key: String,
        val name: String,
        val items: List<MediaItem>,
    )

    data class GenreTile(
        val name: String,
        val artwork: MediaItem,
    )

    val isEmpty: Boolean
        get() = recentlyWatched.isEmpty() &&
            yourShows.isEmpty() &&
            favorites.isEmpty() &&
            franchises.isEmpty() &&
            genres.isEmpty()

    companion object {
        private val sequelWords: Set<String> = setOf(
            "ii", "iii", "iv", "v", "vi", "part", "chapter", "the movie", "movie",
        )
        private val subtitleSeparators = listOf(":", " - ", " \u2013 ", " \u2014 ")

        fun build(
            library: List<MediaItem>,
            recent: List<MediaItem>,
            favoriteIds: Set<String>,
        ): KidSuggestions {
            val byId = LinkedHashMap<String, MediaItem>(library.size)
            for (item in library) {
                byId.putIfAbsent(item.id, item)
            }

            // Recently watched: an episode stands for its show. Only items that
            // are in the visible library survive, so the row cannot leak.
            val seen = HashSet<String>()
            val recentlyWatched = ArrayList<MediaItem>()
            for (item in recent) {
                val target = if (item.type == JellyfinItemType.EPISODE) {
                    item.seriesId?.let { byId[it] }
                } else {
                    byId[item.id]
                }
                if (target != null && seen.add(target.id)) {
                    recentlyWatched.add(target)
                    if (recentlyWatched.size == 10) break
                }
            }

            // Your shows: shows they have started first, then the rest in library order.
            val shows = library.filter { it.type == JellyfinItemType.SERIES }
            val started = shows.filter {
                (it.userData?.playedPercentage ?: 0.0) > 0.0 ||
                    it.userData?.played == true ||
                    it.id in seen
            }
            val startedIds = started.mapTo(HashSet()) { it.id }
            val yourShows = (started + shows.filter { it.id !in startedIds }).take(16)

            val favorites = library.filter { it.id in favoriteIds }.take(16)
            return KidSuggestions(
                recentlyWatched = recentlyWatched,
                yourShows = yourShows,
                favorites = favorites,
                franchises = franchises(library),
                genres = genreTiles(library),
            )
        }

        /**
         * Titles that share a name once sequel numbers and subtitles are
         * dropped ("Toy Story", "Toy Story 2", "Toy Story 3: ..."), two or
         * more to a group, biggest first.
         */
        fun franchises(library: List<MediaItem>, limit: Int = 12): List<Franchise> {
            class Bucket(var name: String, val items: MutableList<MediaItem>)
            val groups = LinkedHashMap<String, Bucket>()
            for (item in library) {
                if (item.type != JellyfinItemType.MOVIE && item.type != JellyfinItemType.SERIES) {
                    continue
                }
                val (key, name) = franchiseKey(item.name)
                if (key.isEmpty()) continue
                val bucket = groups.getOrPut(key) { Bucket(name, mutableListOf()) }
                bucket.items.add(item)
                // The shortest member name reads best ("Frozen", not "Frozen II").
                if (name.length < bucket.name.length) {
                    bucket.name = name
                }
            }
            return groups.entries
                .mapNotNull { (key, bucket) ->
                    if (bucket.items.size >= 2) Franchise(key, bucket.name, bucket.items) else null
                }
                .sortedWith(
                    Comparator { a, b ->
                        val cmp = b.items.size.compareTo(a.items.size)
                        if (cmp != 0) cmp else a.name.compareTo(b.name)
                    },
                )
                .take(limit)
        }

        /** ("toy story", "Toy Story") for "Toy Story 3: The Great Escape". */
        fun franchiseKey(title: String): Pair<String, String> {
            var base = title
            for (separator in subtitleSeparators) {
                val idx = base.indexOf(separator)
                if (idx >= 0) base = base.substring(0, idx)
            }
            val words = base.split(' ').filter { it.isNotEmpty() }.toMutableList()
            while (words.isNotEmpty()) {
                val last = words.last()
                val isNumber = last.all { it.isDigit() }
                if (isNumber || last.lowercase(Locale.ROOT) in sequelWords) {
                    words.removeAt(words.lastIndex)
                } else {
                    break
                }
            }
            if (words.size > 1 && words.first().equals("the", ignoreCase = true)) {
                words.removeAt(0)
            }
            val name = words.joinToString(" ")
            return SearchMatcher.normalize(name) to name
        }

        /** The library's biggest genres, each fronted by a title that has art. */
        fun genreTiles(library: List<MediaItem>, limit: Int = 8): List<GenreTile> {
            val counts = HashMap<String, Int>()
            val artwork = HashMap<String, MediaItem>()
            for (item in library) {
                for (genre in item.genres.orEmpty()) {
                    counts[genre] = (counts[genre] ?: 0) + 1
                    if (genre !in artwork &&
                        (!item.backdropImageTags.isNullOrEmpty() || item.imageTags?.get("Primary") != null)
                    ) {
                        artwork[genre] = item
                    }
                }
            }
            return counts.entries
                .filter { it.value >= 2 }
                .sortedWith(
                    Comparator { a, b ->
                        val cmp = b.value.compareTo(a.value)
                        if (cmp != 0) cmp else a.key.compareTo(b.key)
                    },
                )
                .take(limit)
                .mapNotNull { (name, _) -> artwork[name]?.let { GenreTile(name, it) } }
        }
    }
}

/**
 * Pure list rules for per-profile recent searches (grown-up only; port of
 * FinletTVRecentSearches). Most recent first, case-insensitive dedupe, capped
 * at [LIMIT].
 */
object RecentSearches {
    const val LIMIT = 8

    fun record(existing: List<String>, term: String): List<String> {
        val trimmed = term.trim()
        if (trimmed.isEmpty()) return existing
        val deduped = existing.filterNot { it.equals(trimmed, ignoreCase = true) }
        return (listOf(trimmed) + deduped).take(LIMIT)
    }
}
