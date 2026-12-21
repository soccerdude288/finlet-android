package app.finlet.android.library

import app.finlet.android.data.JellyfinApi
import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.library.CollectionMembership
import app.finlet.core.library.CollectionRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Which box sets each title belongs to, built once per session
 * (`FinletTVCollectionIndex`): Jellyfin has no reverse lookup. Unfiltered;
 * [CollectionMembership.rows] applies the kid gate to every row.
 */
class CollectionIndex(private val collections: CollectionLibrary) {
    private val building = Mutex()
    private val lock = Any()
    private var key: String? = null
    private var index: Map<String, List<CollectionRow>> = emptyMap()

    /** Bumped by [clear]: an index begun before it belongs to the last session. */
    private var generation = 0

    /** The index for [sessionKey]; empty when the server didn't answer. */
    suspend fun get(client: JellyfinApi, sessionKey: String): Map<String, List<CollectionRow>> =
        building.withLock {
            val started = synchronized(lock) {
                if (key == sessionKey) return@withLock index
                generation
            }
            val boxSets = try {
                client.items(
                    ItemQuery(
                        recursive = true,
                        includeItemTypes = listOf(JellyfinItemType.BOX_SET),
                        sortBy = "SortName",
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Asked again on the next Detail rather than cached.
                return@withLock emptyMap()
            }
            val rows = collections.members(boxSets).map { (set, members) -> CollectionRow(set, members.orEmpty()) }
            val built = CollectionMembership.index(rows)
            synchronized(lock) {
                if (generation != started) return@withLock emptyMap()
                index = built
                key = sessionKey
            }
            built
        }

    /** The next [get] rebuilds. */
    fun clear() = synchronized(lock) {
        generation++
        key = null
        index = emptyMap()
    }
}
