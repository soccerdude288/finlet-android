package app.finlet.android.library

import app.finlet.android.data.JellyfinApi
import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Box-set members, unfiltered and memoised per session: the kid gate, the
 * collections row and Detail's "Part of" rows all read the same answer.
 * Callers filter what they show.
 */
class CollectionLibrary(private val client: JellyfinApi) {
    private val cache = MemoCache<List<MediaItem>>()

    /** Bumped by [clear]: an answer asked for before it is not kept. */
    private val generation = AtomicInteger()

    /** [boxSet]'s members, or null when the server didn't answer. */
    suspend fun members(boxSet: MediaItem, reload: Boolean = false): List<MediaItem>? =
        try {
            fetchMembers(boxSet, reload)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    suspend fun fetchMembers(boxSet: MediaItem, reload: Boolean = true): List<MediaItem> {
        if (!reload) cache.get(boxSet.id)?.let { return it }
        val started = generation.get()
        return client.items(
            ItemQuery(
                parentId = boxSet.id,
                recursive = false,
                includeItemTypes = listOf(
                    JellyfinItemType.MOVIE,
                    JellyfinItemType.SERIES,
                    JellyfinItemType.VIDEO,
                ),
            )
        ).also {
            synchronized(cache) { if (generation.get() == started) cache.put(boxSet.id, it) }
        }
    }

    /** Members of each of [boxSets], a few at a time, in the same order. */
    suspend fun members(boxSets: List<MediaItem>): List<Pair<MediaItem, List<MediaItem>?>> = coroutineScope {
        val permits = Semaphore(CONCURRENCY)
        boxSets.map { boxSet -> async { permits.withPermit { boxSet to members(boxSet) } } }.awaitAll()
    }

    fun clear() = synchronized(cache) {
        generation.incrementAndGet()
        cache.clear()
    }

    private companion object {
        /** 50 box sets took about 1.1 s at 8 at a time on a home server. */
        const val CONCURRENCY = 8
    }
}
