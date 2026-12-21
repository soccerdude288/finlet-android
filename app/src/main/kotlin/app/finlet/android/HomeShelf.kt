package app.finlet.android

import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.CollectionRow
import kotlinx.coroutines.CancellationException

/** Pure Home rules (`AppStore` and `AppStore+HomeShelf` in the Swift repo). */
object HomeShelf {
    /**
     * Items fetched per Home content row. A kid's rows are filtered after the
     * fetch, so they over-fetch to stay full.
     */
    fun rowFetchLimit(isKid: Boolean): Int = if (isKid) 40 else 20

    /** A library row is its newest additions, not the first 20 of A-Z. */
    fun libraryRowTitle(libraryName: String): String = "New in $libraryName"

    /** An episode already in Keep Watching doesn't repeat one row lower. */
    fun dedupedNextUp(items: List<MediaItem>, keepWatchingIds: Set<String>): List<MediaItem> =
        items.filterNot { it.id in keepWatchingIds }

    /** [rows] with [itemId] dropped from Keep Watching, and the row if that empties it. */
    fun removingFromKeepWatching(rows: List<HomeRow>, itemId: String): List<HomeRow> = rows.mapNotNull { row ->
        if (row.kind != HomeRowKind.KEEP_WATCHING) return@mapNotNull row
        val remaining = row.items.filterNot { it.id == itemId }
        if (remaining.isEmpty()) null else row.copy(items = remaining)
    }

    /** A copy whose server position is cleared. */
    fun withoutResumePosition(item: MediaItem): MediaItem = item.copy(
        userData = item.userData?.copy(playbackPositionTicks = 0, playedPercentage = null),
    )

    fun favoriteSyncFailed(name: String, kid: Boolean): String =
        if (kid) "Couldn't save that. Try again." else "Couldn't update Favorites for $name. Try again."

    /** A "1 title" set reads as broken on a card. */
    const val MIN_VISIBLE_MEMBERS = 2

    /** Each set costs one members request, so the scan stays bounded. */
    const val COLLECTIONS_SCANNED = 20
}

/** Who may change watch state from Home: a grown-up PROFILE, by identity. */
val AppViewModel.canEditWatchState: Boolean
    get() = session.profile.value?.isGrownUp == true

/** Plays [item] from 0:00. Writes nothing; playback reports overwrite the position. */
fun AppViewModel.playFromBeginning(item: MediaItem) =
    play(HomeShelf.withoutResumePosition(item), startOver = true)

/**
 * Takes [item] out of Continue Watching: the card goes at once, the local
 * position is dropped and the server's is reset. The played flag is left
 * alone. Returns false, changing nothing, when the profile may not edit watch
 * state; a failed write puts the card and the position back and says so.
 */
suspend fun AppViewModel.removeFromContinueWatching(item: MediaItem): Boolean {
    if (!canEditWatchState) return false
    val profileId = session.profile.value?.id
    val previousRows = rows.value
    val previousResume = continueStates[item.id]
    val previousPending = pendingProgressSync[item.id]
    val removed = HomeShelf.removingFromKeepWatching(previousRows, item.id)
    clearResume(item.id)
    rows.value = removed
    announce { removedFromContinueWatching(item.name) }
    try {
        client.clearResumePosition(item.id)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        if (session.profile.value?.id != profileId) return false
        if (previousResume != null && item.id !in continueStates) {
            continueStates = continueStates + (item.id to previousResume)
            saveContinueStates()
        }
        if (previousPending != null && item.id !in pendingProgressSync) {
            pendingProgressSync = pendingProgressSync + (item.id to previousPending)
            savePendingProgressSync()
        }
        // Rows a refresh replaced meanwhile are already the server's truth.
        if (rows.value == removed) rows.value = previousRows
        error.value = "Couldn't remove ${item.name} from Continue Watching. Try again."
        return false
    }
    refreshHomeNow()
    return true
}

/**
 * Box sets with at least two members this profile may see, newest first, each
 * with its visible members (the Home Collections row; FinletTV shows it to
 * grown-ups). Empty offline; null when the query fails.
 */
suspend fun AppViewModel.fetchHomeCollections(limit: Int = 12): List<CollectionRow>? {
    if (session.offline) return emptyList()
    val sets = try {
        client.items(
            ItemQuery(
                recursive = true,
                includeItemTypes = listOf(JellyfinItemType.BOX_SET),
                sortBy = ItemQuery.RECENTLY_ADDED_SORT_BY,
                sortOrder = ItemQuery.RECENTLY_ADDED_SORT_ORDER,
                limit = HomeShelf.COLLECTIONS_SCANNED,
            )
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return null
    }
    prepareForGate(sets)
    val fetched = collections.members(visibleItems(sets))
    prepareForGate(fetched.flatMap { it.second.orEmpty() })
    return fetched
        .map { (set, members) -> CollectionRow(set, visibleItems(members.orEmpty())) }
        .filter { it.members.size >= HomeShelf.MIN_VISIBLE_MEMBERS }
        .take(limit)
}
