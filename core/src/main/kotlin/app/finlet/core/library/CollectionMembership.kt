package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem

/** A box set and the members of it a surface may show. */
data class CollectionRow(val boxSet: MediaItem, val members: List<MediaItem>) {
    /** "Part of the Aladdin Collection", or "Part of Grown-Ups". */
    val title: String get() = CollectionMembership.rowTitle(boxSet.name)
}

/**
 * Which box sets a title belongs to — the pure half of
 * `FinletTVCollectionIndex`. Jellyfin has no reverse lookup, so the app lists
 * the box sets once, fetches their members and asks this.
 */
object CollectionMembership {
    /**
     * Past this size a box set isn't a franchise but a shelf the owner keeps
     * ("Kids", about 90 titles, series included).
     */
    const val FRANCHISE_MAX_MEMBERS = 24

    /** Movies (or videos) only, and a franchise-sized count. */
    fun isFranchise(members: List<MediaItem>): Boolean =
        members.isNotEmpty() && members.size <= FRANCHISE_MAX_MEMBERS &&
            members.all { it.type == JellyfinItemType.MOVIE || it.type == JellyfinItemType.VIDEO }

    /** Member id -> the box sets containing it, in box-set name order. */
    fun index(boxSets: List<CollectionRow>): Map<String, List<CollectionRow>> {
        val map = LinkedHashMap<String, MutableList<CollectionRow>>()
        for (row in boxSets.sortedBy { it.boxSet.name }) {
            for (id in row.members.map { it.id }.distinct()) {
                map.getOrPut(id) { mutableListOf() } += row
            }
        }
        return map
    }

    /**
     * The rows for one title: each unblocked franchise containing it, the
     * smallest first, with its visible members other than the title itself.
     * A box set with nothing else visible is dropped.
     */
    fun rows(
        itemId: String,
        index: Map<String, List<CollectionRow>>,
        isBlocked: (MediaItem) -> Boolean,
        visible: (List<MediaItem>) -> List<MediaItem>,
    ): List<CollectionRow> =
        index[itemId].orEmpty()
            .filter { !isBlocked(it.boxSet) && isFranchise(it.members) }
            .sortedBy { it.members.size }
            .map { row -> row.copy(members = visible(row.members.filter { it.id != itemId })) }
            .filter { it.members.isNotEmpty() }

    fun rowTitle(boxSetName: String): String {
        val name = boxSetName.trim()
        return when {
            !name.endsWith("collection", ignoreCase = true) -> "Part of $name"
            // "The Trolls Collection" has its article already.
            name.startsWith("the ", ignoreCase = true) -> "Part of the ${name.drop(4).trimStart()}"
            else -> "Part of the $name"
        }
    }
}
