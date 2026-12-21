package app.finlet.core.library

import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.JellyfinItemType

/**
 * Three-way favorites merge — port of `AppStore.mergedFavorites`, so hearts
 * set in other clients show up here and hearts removed there go away.
 */
object FavoritesMerge {
    /** Every hearted title, episode or box set the server knows. */
    val serverQuery = ItemQuery(
        recursive = true,
        includeItemTypes = listOf(
            JellyfinItemType.MOVIE,
            JellyfinItemType.SERIES,
            JellyfinItemType.EPISODE,
            JellyfinItemType.VIDEO,
            JellyfinItemType.BOX_SET,
        ),
        sortBy = "SortName",
        isFavorite = true,
    )

    /**
     * - [local]: the hearts on this device.
     * - [server]: the server's hearts now.
     * - [baseline]: the server's hearts at the last sync (null = never).
     * - [protectedIds]: ids toggled here whose state the server answer can't
     *   be trusted for (a write in flight, or toggled after the fetch began).
     *
     * A server heart is added. A heart the server HAD at the last sync and no
     * longer has was removed elsewhere, so it goes. A local heart the server
     * never had (a failed write) stays.
     */
    fun merged(
        local: Set<String>,
        server: Set<String>,
        baseline: Set<String>?,
        protectedIds: Set<String>,
    ): Set<String> {
        val merged = (local + server - (baseline.orEmpty() - server)).toMutableSet()
        for (id in protectedIds) {
            if (id in local) merged += id else merged -= id
        }
        return merged
    }
}
