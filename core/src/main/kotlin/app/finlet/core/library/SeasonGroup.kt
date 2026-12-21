package app.finlet.core.library

import app.finlet.core.jellyfin.MediaItem

/**
 * Episodes bucketed by season for the Detail season chips.
 * Port of `SeasonGroup` in `MovieTime/UI/AdaptiveLayout.swift`.
 */
data class SeasonGroup(
    val season: Int?,
    val episodes: List<MediaItem>,
) {
    /** Stable id for selection ("s3", "s0", "none"). */
    val id: String get() = season?.let { "s$it" } ?: "none"

    /** Season 0 is Jellyfin's specials bucket. */
    val label: String
        get() {
            val n = season ?: return "Other"
            return if (n == 0) "Specials" else "Season $n"
        }

    companion object {
        /**
         * Bucket by season, preserving server order within each season.
         * Order: numbered seasons ascending, then Specials (0), then unknown.
         */
        fun group(episodes: List<MediaItem>): List<SeasonGroup> {
            val order = mutableListOf<Int?>()
            val buckets = linkedMapOf<Int?, MutableList<MediaItem>>()
            for (episode in episodes) {
                val key = episode.parentIndexNumber
                if (key !in buckets) {
                    order.add(key)
                    buckets[key] = mutableListOf()
                }
                buckets.getValue(key).add(episode)
            }
            return order.sortedBy(::rank).map { SeasonGroup(it, buckets[it].orEmpty()) }
        }

        /** Matching group, else the first (covers nil / vanished selection). */
        fun selected(groups: List<SeasonGroup>, id: String?): SeasonGroup? =
            groups.firstOrNull { it.id == id } ?: groups.firstOrNull()

        private fun rank(season: Int?): Int {
            val n = season ?: return Int.MAX_VALUE
            return if (n == 0) Int.MAX_VALUE - 1 else n
        }
    }
}
