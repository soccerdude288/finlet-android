package app.finlet.android

import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.CollectionMembership
import app.finlet.core.library.CollectionRow
import kotlinx.coroutines.CancellationException

// Detail's outward links: people, studios, trailers, collections. Everything
// returned is already filtered for the active profile — show it as is, don't
// refetch around it.

private val TITLE_TYPES = listOf(JellyfinItemType.MOVIE, JellyfinItemType.SERIES, JellyfinItemType.VIDEO)

/** Everything a person is credited on, newest first. Offline: empty success. */
suspend fun AppViewModel.fetchPersonItems(personId: String): Result<List<MediaItem>> =
    fetchVisible(discoveryQuery().copy(personIds = listOf(personId)))

/** Everything from one studio (ids from `MediaItem.studios`), newest first. */
suspend fun AppViewModel.fetchStudioItems(studioId: String): Result<List<MediaItem>> =
    fetchVisible(discoveryQuery().copy(studioIds = listOf(studioId)))

/**
 * Trailers stored on the server next to [item], stamped with its rating so
 * `play` judges them as the title. No request when the full dto says there
 * are none; empty offline, on failure, or when [item] itself is blocked.
 * Remote (YouTube) trailers are `item.remoteTrailers`; the player can't open
 * those, and they leave the app, so they are for grown-ups only.
 */
suspend fun AppViewModel.localTrailers(item: MediaItem): List<MediaItem> {
    if (session.offline || item.localTrailerCount == 0) return emptyList()
    prepareForGate(listOf(item))
    if (isBlocked(item)) return emptyList()
    val trailers = try {
        client.localTrailers(item.id)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }
    return visibleItems(trailers.map { gate.playableExtra(it, parent = item) })
}

/**
 * One row per franchise [item] belongs to ("Part of the Aladdin Collection"),
 * with its other visible members. Empty for series, episodes and groups. The
 * first call in a session builds the index (about a second).
 */
suspend fun AppViewModel.collectionRows(item: MediaItem): List<CollectionRow> {
    if (item.type != JellyfinItemType.MOVIE && item.type != JellyfinItemType.VIDEO) return emptyList()
    if (session.offline || isBlocked(item)) return emptyList()
    val key = "${session.activeServerId.value}|${session.profile.value?.id}"
    val index = collectionIndex.get(client, key)
    val containing = index[item.id].orEmpty()
    prepareForGate(containing.map { it.boxSet } + containing.flatMap { it.members })
    return CollectionMembership.rows(item.id, index, ::isBlocked, ::visibleItems)
}

private fun discoveryQuery() = ItemQuery(
    recursive = true,
    includeItemTypes = TITLE_TYPES,
    sortBy = "PremiereDate,SortName",
    sortOrder = "Descending,Ascending",
)

private suspend fun AppViewModel.fetchVisible(query: ItemQuery): Result<List<MediaItem>> {
    if (session.offline) return Result.success(emptyList())
    return try {
        val fetched = client.items(query)
        prepareForGate(fetched)
        Result.success(visibleItems(fetched))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
