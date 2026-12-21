package app.finlet.android.library

import app.finlet.core.library.FavoritesMerge
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer

/**
 * The active profile's hearts: a local, persisted set kept in step with the
 * server by a three-way merge ([FavoritesMerge]). [userKey] names the current
 * profile's storage, null with no session.
 */
class FavoritesStore(
    private val persistence: PersistenceStore,
    private val userKey: (base: String) -> String?,
    /** Monotonic; only compared with itself. */
    private val clock: () -> Long = System::nanoTime,
) {
    val ids = MutableStateFlow<Set<String>>(emptySet())

    private val serializer = SetSerializer(String.serializer())

    /** The server's hearts at the last sync; null = never synced. */
    private var baseline: Set<String>? = null

    /** Toggles whose server write hasn't finished: id -> that write. */
    private var pendingWrites: Map<String, Write> = emptyMap()
    private var toggledAt: Map<String, Long> = emptyMap()

    /** One server write, compared by identity. */
    class Write internal constructor(val itemId: String, val favorite: Boolean)

    fun load() {
        pendingWrites = emptyMap()
        toggledAt = emptyMap()
        ids.value = read(PersistenceKeys.FAVORITES) ?: emptySet()
        baseline = read(PersistenceKeys.SERVER_FAVORITES_BASELINE)
    }

    fun now(): Long = clock()

    /** Flips [itemId] locally; pass the result to [settle] when the write ends. */
    fun set(itemId: String, favorite: Boolean): Write {
        val write = Write(itemId, favorite)
        pendingWrites = pendingWrites + (itemId to write)
        toggledAt = toggledAt + (itemId to now())
        apply(itemId, favorite)
        return write
    }

    /**
     * A write finished. A refused one puts the heart back the way the server
     * has it, and returns true. A newer toggle of the title, or another
     * profile, owns the state by then: nothing is touched.
     */
    fun settle(write: Write, accepted: Boolean): Boolean {
        if (pendingWrites[write.itemId] !== write) return false
        pendingWrites = pendingWrites - write.itemId
        if (accepted) return false
        apply(write.itemId, !write.favorite)
        return true
    }

    /**
     * Folds in a fresh server answer. A toggle at or after [fetchStartedAt]
     * ([now] when the request began), or still being written, wins over it.
     */
    fun applyServer(server: Set<String>, fetchStartedAt: Long) {
        val protectedIds = pendingWrites.keys + toggledAt.filterValues { it >= fetchStartedAt }.keys
        val merged = FavoritesMerge.merged(ids.value, server, baseline, protectedIds)
        if (merged != ids.value) {
            ids.value = merged
            write(PersistenceKeys.FAVORITES, merged)
        }
        // Exactly what the server said: a heart whose write fails then stays
        // a local-only heart instead of reading as "removed elsewhere".
        if (server != baseline) {
            baseline = server
            write(PersistenceKeys.SERVER_FAVORITES_BASELINE, server)
        }
    }

    private fun apply(itemId: String, favorite: Boolean) {
        ids.value = if (favorite) ids.value + itemId else ids.value - itemId
        write(PersistenceKeys.FAVORITES, ids.value)
    }

    private fun read(base: String): Set<String>? = userKey(base)?.let { persistence.load(it, serializer) }

    private fun write(base: String, value: Set<String>) {
        userKey(base)?.let { persistence.save(it, serializer, value) }
    }
}
