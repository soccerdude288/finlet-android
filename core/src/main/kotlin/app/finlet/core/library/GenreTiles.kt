package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem

/**
 * The title that stands for each genre on a kid's Browse (590b1b3, 6b2cf0c).
 * A pre-reader picks by picture, and a genre only appears once a title the
 * kid can see is known to be in it.
 */
object GenreTiles {
    private val titleTypes = setOf(JellyfinItemType.MOVIE, JellyfinItemType.SERIES, JellyfinItemType.VIDEO)

    /**
     * Genre -> its title, from [home] first and [samples] (by genre) after.
     * Both must already be filtered for the profile. A film in five genres
     * would front all five, so a title not used yet wins.
     */
    fun representatives(
        genres: List<String>,
        home: List<MediaItem>,
        samples: Map<String, MediaItem>,
    ): Map<String, MediaItem> {
        val byGenre = HashMap<String, MutableList<MediaItem>>()
        for (item in home) {
            if (item.type !in titleTypes) continue
            for (genre in item.genres.orEmpty()) byGenre.getOrPut(genre) { mutableListOf() } += item
        }
        val used = HashSet<String>()
        val out = LinkedHashMap<String, MediaItem>()
        for (genre in genres) {
            val candidates = byGenre[genre].orEmpty() + listOfNotNull(samples[genre])
            val pick = candidates.firstOrNull { it.id !in used } ?: candidates.firstOrNull() ?: continue
            used += pick.id
            out[genre] = pick
        }
        return out
    }
}
