package app.finlet.core.library

import app.finlet.core.persistence.PersistenceStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * A grid's sort and filters, remembered per profile AND grid so a kid never
 * inherits a grown-up's filter. Holds only the arrangement, never items: it
 * runs after the visibility filter, so restoring it cannot widen what a
 * profile sees. A null user key (nobody signed in) persists nothing.
 *
 * One file per user maps grid key -> arrangement, because a grid key can hold
 * a genre's name ("Sci-Fi/Fantasy"), which is no file name.
 */
class GridArrangementStore(private val persistence: PersistenceStore) {

    /** Everything but the sort is optional, so entries saved before it still load. */
    @Serializable
    private data class Stored(
        val sort: String,
        val genre: String? = null,
        val reversed: Boolean? = null,
        val type: String? = null,
        val unwatchedOnly: Boolean? = null,
    )

    private val serializer = MapSerializer(String.serializer(), Stored.serializer())

    fun load(userKey: String?, gridKey: String): GridArrangement {
        val stored = userKey?.let { persistence.load(it, serializer) }?.get(gridKey)
        val sort = GridSort.entries.firstOrNull { it.wire == stored?.sort }
        if (stored == null || sort == null) return GridArrangement()
        return GridArrangement(
            sort = sort,
            reversed = stored.reversed ?: false,
            genre = stored.genre,
            type = GridTypeFilter.entries.firstOrNull { it.wire == stored.type } ?: GridTypeFilter.ALL,
            unwatchedOnly = stored.unwatchedOnly ?: false,
        )
    }

    /** Saving the default removes the entry. */
    fun save(arrangement: GridArrangement, userKey: String?, gridKey: String) {
        userKey ?: return
        val all = persistence.load(userKey, serializer).orEmpty()
        val next = if (arrangement.isDefault) {
            all - gridKey
        } else {
            all + (
                gridKey to Stored(
                    sort = arrangement.sort.wire,
                    genre = arrangement.genre,
                    reversed = arrangement.reversed,
                    type = arrangement.type.wire,
                    unwatchedOnly = arrangement.unwatchedOnly,
                )
                )
        }
        if (next.isEmpty()) persistence.remove(userKey) else persistence.save(userKey, serializer, next)
    }
}
