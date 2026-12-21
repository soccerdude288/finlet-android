package app.finlet.core.library

import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.playback.ResumeState

/**
 * Pure series / box-set play-target rules from `AppStore.seriesPlayTarget` /
 * `collectionPlayTarget`.
 */
object DetailPlayTargets {
    /**
     * Resume fractions at/above this are "parked in the credits" and must
     * not beat the next episode (parity with the ≥95 % finish gate).
     */
    const val SERIES_RESUME_IGNORE_FRACTION = 0.9

    /** Season, then episode: by episode number alone S5 E2 sorts ahead of S2 E4. */
    private val seasonOrder: Comparator<MediaItem> = compareBy(
        // Specials (season 0) go last, unknown seasons after them.
        { item: MediaItem -> item.parentIndexNumber?.let { if (it == 0) Int.MAX_VALUE - 1 else it } ?: Int.MAX_VALUE },
        { item: MediaItem -> item.indexNumber ?: Int.MAX_VALUE },
    )

    /**
     * First episode with a meaningful resume (past 1 %, below the credits
     * park), else first unplayed, else first — in season order.
     *
     * Screens want [seriesTarget], which prefers the episode played last.
     */
    fun seriesPlayTarget(
        episodes: List<MediaItem>,
        resumeFraction: (String) -> Double?,
    ): MediaItem? {
        val sorted = episodes.sortedWith(seasonOrder)
        sorted.firstOrNull { episode ->
            val fraction = resumeFraction(episode.id) ?: 0.0
            fraction > 0.01 && fraction < SERIES_RESUME_IGNORE_FRACTION
        }?.let { return it }
        sorted.firstOrNull { it.userData?.played != true }?.let { return it }
        return sorted.firstOrNull()
    }

    /**
     * The episode a series' Play starts: the in-progress episode played most
     * recently, else [seriesPlayTarget]. The shared rule alone picks the
     * FIRST in-progress episode, so a show resumed at S1 E38 in August kept
     * offering the S1 E2 abandoned in May.
     */
    fun seriesTarget(
        episodes: List<MediaItem>,
        resume: (String) -> ResumeState?,
    ): MediaItem? {
        val latest = episodes
            .mapNotNull { episode ->
                val state = resume(episode.id)
                    ?.takeIf { it.fraction > 0.01 && it.fraction < SERIES_RESUME_IGNORE_FRACTION }
                state?.let { episode to it.updatedAtEpochMillis }
            }
            .maxByOrNull { it.second }
        return latest?.first ?: seriesPlayTarget(episodes) { resume(it)?.fraction }
    }

    /**
     * The first eligible episode strictly after [current], ordered by
     * (season, episode). Episodes without an index can't be ordered and are
     * skipped; a missing season counts as season 1.
     */
    fun nextEpisode(
        current: MediaItem,
        episodes: List<MediaItem>,
        isEligible: (MediaItem) -> Boolean,
    ): MediaItem? {
        fun season(item: MediaItem) = item.parentIndexNumber ?: 1
        val currentIndex = current.indexNumber ?: return null
        return episodes
            .filter { it.id != current.id && it.indexNumber != null }
            .filter {
                season(it) > season(current) ||
                    (season(it) == season(current) && it.indexNumber!! > currentIndex)
            }
            .sortedWith(compareBy({ season(it) }, { it.indexNumber }))
            .firstOrNull(isEligible)
    }

    /** First unwatched member in collection order, else the first member. */
    fun collectionPlayTarget(members: List<MediaItem>): MediaItem? =
        members.firstOrNull { it.userData?.played != true } ?: members.firstOrNull()
}
