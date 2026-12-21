package app.finlet.android

import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.GenreTiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Finds a visible title for each of a kid's Browse genres
 * (`AppStore.sampleBrowseFacets`). Titles already on Home cost nothing; each
 * remaining genre is asked for a short page, two requests at a time, and only
 * while the caller's coroutine lives, so Browse never keeps loading behind a
 * grid or the player.
 */
class KidGenreArt(private val vm: AppViewModel) {
    /**
     * Raw samples by [key]. Kept unfiltered and judged again on every read,
     * so a lowered rating takes a tile away at once.
     */
    val samples = MutableStateFlow<Map<String, MediaItem>>(emptyMap())
    private val done = HashSet<String>()
    private val running = Mutex()

    /** Genre -> the title on its tile, for the active profile. Empty for a grown-up. */
    fun representatives(genres: List<String>): Map<String, MediaItem> {
        vm.gate.activeCap ?: return emptyMap()
        val home = vm.visibleItems(vm.rows.value.flatMap { it.items })
        val sampled = genres.mapNotNull { genre ->
            samples.value[key(genre)]?.takeUnless(vm::isBlocked)?.let { genre to it }
        }.toMap()
        return GenreTiles.representatives(genres, home, sampled)
    }

    /** A replaced call finishes stopping before the next one starts. */
    suspend fun sample(genres: List<String>) = running.withLock {
        if (vm.gate.activeCap == null || vm.session.offline) return@withLock
        val known = representatives(genres)
        // Home changes on every refresh; what it taught stays learned.
        publish(known.entries.associate { key(it.key) to it.value })
        val pending = ArrayDeque(genres.filter { it !in known && key(it) !in done })
        val found = HashMap<String, MediaItem>()
        // Two tiles with one picture look like one choice; avoid it where possible.
        val taken = known.values.mapTo(HashSet()) { it.id }
        coroutineScope {
            repeat(minOf(WORKERS, pending.size)) {
                launch {
                    while (true) {
                        val genre = pending.removeFirstOrNull() ?: break
                        val key = key(genre)
                        sampleOne(genre, key, taken)?.let {
                            taken += it.id
                            found[key] = it
                        }
                        // A few at a time: each publish redraws Browse.
                        if (found.size >= BATCH) publish(found.toMap().also { found.clear() })
                    }
                }
            }
        }
        publish(found)
    }

    fun clear() {
        samples.value = emptyMap()
        done.clear()
    }

    private suspend fun sampleOne(genre: String, key: String, taken: Set<String>): MediaItem? {
        val items = try {
            vm.client.items(
                ItemQuery(
                    recursive = true,
                    includeItemTypes = TITLE_TYPES,
                    genres = listOf(genre),
                    sortBy = "SortName",
                    limit = PAGE,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null // Asked again on the next visit.
        }
        vm.prepareForGate(items)
        // The profile, server or cap changed while it was away.
        if (key != key(genre)) return null
        val candidates = vm.visibleItems(items)
        val visible = candidates.firstOrNull { it.id !in taken } ?: candidates.firstOrNull()
        // A full page of hidden titles proves nothing about the next page.
        if (visible != null || items.size < PAGE) done += key
        return visible
    }

    private fun publish(found: Map<String, MediaItem>) {
        if (found.any { samples.value[it.key]?.id != it.value.id }) samples.value = samples.value + found
    }

    private fun key(genre: String): String =
        "${vm.session.activeServerId.value}|${vm.session.profile.value?.id}|${vm.gate.activeCap}|$genre"

    private companion object {
        val TITLE_TYPES = listOf(JellyfinItemType.MOVIE, JellyfinItemType.SERIES, JellyfinItemType.VIDEO)
        const val PAGE = 20
        const val WORKERS = 2
        const val BATCH = 4
    }
}
