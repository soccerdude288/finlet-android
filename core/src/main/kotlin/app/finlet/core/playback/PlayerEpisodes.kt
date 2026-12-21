package app.finlet.core.playback

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem

/**
 * The order the player lists and chains a series in. Callers filter by
 * rating BEFORE this: ordering never decides who sees what.
 */
object PlayerEpisodes {

    /**
     * Season, then episode number, Specials (season 0) last. Episodes without
     * a number cannot be placed, and virtual ones (announced but not on the
     * server) cannot be played; both are left out.
     */
    fun ordered(items: List<MediaItem>): List<MediaItem> =
        items.filter(::isListable).sortedWith(
            compareBy<MediaItem> { episode ->
                episode.seasonKey.let { if (it == 0) Int.MAX_VALUE else it }
            }.thenBy { it.indexNumber },
        )

    /**
     * Every playable episode strictly after [current] by (season, episode),
     * nearest first; the caller takes the first one its profile may watch.
     */
    fun following(current: MediaItem, episodes: List<MediaItem>): List<MediaItem> {
        val index = current.indexNumber ?: return emptyList()
        val season = current.seasonKey
        return episodes
            .filter { episode ->
                isListable(episode) && episode.id != current.id &&
                    (
                        episode.seasonKey > season ||
                            (episode.seasonKey == season && episode.indexNumber!! > index)
                        )
            }
            .sortedWith(compareBy<MediaItem> { it.seasonKey }.thenBy { it.indexNumber })
    }

    /** [next] is the very next number in [current]'s season: nothing can lie between them. */
    fun isNextNumber(current: MediaItem, next: MediaItem): Boolean =
        next.seasonKey == current.seasonKey && next.indexNumber == current.indexNumber?.plus(1)

    /** "S1 · E2" on a card, "Specials · E1" for season 0. */
    fun cardLine(item: MediaItem): String {
        val episode = item.indexNumber?.let { "E$it" }.orEmpty()
        val season = item.parentIndexNumber ?: return episode
        return (if (season == 0) "Specials" else "S$season") + " · " + episode
    }

    private val MediaItem.seasonKey: Int get() = parentIndexNumber ?: 1

    private fun isListable(item: MediaItem): Boolean =
        item.type == JellyfinItemType.EPISODE && item.indexNumber != null && !item.isVirtual
}
