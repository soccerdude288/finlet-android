package app.finlet.android.search

import app.finlet.android.HomeRow
import app.finlet.android.HomeRowKind
import app.finlet.android.data.JellyfinApi
import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.parental.KidRating
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import app.finlet.core.search.RecentSearches
import app.finlet.core.search.SearchMatcher
import app.finlet.core.search.SearchSessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

/**
 * Whose search this is. Everything [SearchStore] holds was filtered for one of
 * these, so it is neither published nor drawn for another: a session is
 * entered a moment before the old one's content is cleared.
 */
data class SearchOwner(
    val serverId: String,
    val profileId: String,
    val grownUp: Boolean,
    /** A kid's cap; null for a grown-up, and for a kid on the default one. */
    val rating: KidRating?,
) {
    /** The same person, perhaps under another cap. */
    fun samePerson(other: SearchOwner): Boolean =
        serverId == other.serverId && profileId == other.profileId && grownUp == other.grownUp
}

/**
 * Search's state and requests, kept out of the view model. Every list
 * published here has been through `prepareForGate` and `visibleItems`; the
 * screen filters again where it draws.
 */
class SearchStore(
    private val scope: CoroutineScope,
    private val client: JellyfinApi,
    private val persistence: PersistenceStore,
    private val background: CoroutineDispatcher,
    private val currentOwner: () -> SearchOwner?,
    private val isOffline: () -> Boolean,
    private val isAuthFailure: (Throwable) -> Boolean,
    private val handleAuthFailure: () -> Unit,
    private val prepareForGate: suspend (List<MediaItem>) -> Unit,
    private val visibleItems: (List<MediaItem>) -> List<MediaItem>,
    /** Everything saved on this TV, for a kid's suggestions and matcher with no server. */
    private val savedLibrary: suspend () -> List<MediaItem> = { emptyList() },
    /** Saved titles and episodes matching a term. */
    private val savedMatches: suspend (String) -> List<MediaItem> = { emptyList() },
) {
    /** Who the rest of this belongs to; draw none of it for anyone else. */
    val owner = MutableStateFlow<SearchOwner?>(null)
    val query = MutableStateFlow("")
    val results = MutableStateFlow<List<MediaItem>>(emptyList())
    val error = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)

    /** A kid's visible library: what the local matcher and the suggestions run over. */
    val kidLibrary = MutableStateFlow<List<MediaItem>>(emptyList())
    val kidLibraryLoaded = MutableStateFlow(false)

    /** A grown-up's, newest first. */
    val recentSearches = MutableStateFlow<List<String>>(emptyList())

    /** Bumped when everything is dropped, so an open Search screen loads again. */
    val resets = MutableStateFlow(0)

    /** The term [results] answer; null while only local matches are up. */
    val answeredTerm: String? get() = state.answeredTerm

    private val recentSerializer = ListSerializer(String.serializer())
    private var state = SearchSessionState()
    private var searchJob: Job? = null
    private var searchingFor: String? = null

    private var libraryJob: Job? = null
    private var libraryOwner: SearchOwner? = null

    /** The index holds only saved titles, for this owner. */
    private var savedLibraryOwner: SearchOwner? = null

    /** Whether the last search ran with no server; null before one did. */
    private var searchedOffline: Boolean? = null
    private var libraryIndex: List<SearchMatcher.Entry> = emptyList()

    /** The Search screen is up: take over for whoever is signed in, and load what it needs. */
    fun activate() {
        adopt(rerun = true)
        ensureKidLibrary()
        // Results from this TV alone, or from a server that has gone, are asked for again.
        val offline = isOffline()
        if (offline != searchedOffline && searchedOffline != null && query.value.isNotBlank()) {
            search(query.value, force = true)
        }
    }

    /**
     * Makes everything here the current profile's. Another person starts from
     * nothing; another cap on the same kid keeps only what they typed.
     */
    private fun adopt(rerun: Boolean = false) {
        val now = currentOwner()
        val before = owner.value
        if (now == before) return
        if (now == null || before == null || !before.samePerson(now)) {
            reset()
            return
        }
        cancelSearch()
        dropLibrary()
        owner.value = now
        publish(state.activate(now.profileId))
        error.value = null
        if (rerun && query.value.isNotBlank()) search(query.value, force = true)
    }

    private fun isCurrent(expected: SearchOwner): Boolean = owner.value == expected && currentOwner() == expected

    /**
     * Loads the kid's visible library, once per owner; a load that failed, or
     * couldn't run offline, is tried again the next time Search comes up.
     */
    private fun ensureKidLibrary() {
        val owner = owner.value
        if (owner == null || owner.grownUp) {
            dropLibrary()
            return
        }
        if (libraryOwner == owner || libraryJob?.isActive == true) return
        if (isOffline()) {
            loadSavedLibrary(owner)
            return
        }
        kidLibraryLoaded.value = false
        libraryJob = scope.launch {
            try {
                // The same request as Browse's "All shows & movies".
                val fetched = client.items(KID_LIBRARY_QUERY)
                prepareForGate(fetched)
                ensureActive()
                if (!isCurrent(owner)) return@launch
                val visible = visibleItems(fetched).distinctBy { it.id }
                val index = withContext(background) { SearchMatcher.index(visible) }
                if (!isCurrent(owner)) return@launch
                kidLibrary.value = visible
                libraryIndex = index
                libraryOwner = owner
                savedLibraryOwner = null
                kidLibraryLoaded.value = true
                // A query typed before the index arrived gets its local matches now.
                if (query.value.isNotBlank()) search(query.value, force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isCurrent(owner)) return@launch
                when {
                    isAuthFailure(e) -> handleAuthFailure()
                    isOffline() -> loadSavedLibrary(owner)
                    else -> kidLibraryLoaded.value = true
                }
            }
        }
    }

    /** What is saved stands in for a library that can't be asked for; the real one replaces it later. */
    private fun loadSavedLibrary(owner: SearchOwner) {
        libraryJob = scope.launch {
            val saved = visibleItems(savedLibrary()).distinctBy { it.id }
            if (!isCurrent(owner) || !isOffline()) return@launch
            kidLibrary.value = saved
            libraryIndex = SearchMatcher.index(saved)
            savedLibraryOwner = owner
            kidLibraryLoaded.value = true
        }
    }

    private fun localMatches(term: String, owner: SearchOwner): List<MediaItem> =
        if (libraryOwner == owner || savedLibraryOwner == owner) SearchMatcher.search(term, libraryIndex) else emptyList()

    fun search(rawQuery: String, force: Boolean = false) {
        adopt()
        val owner = owner.value ?: return
        val term = rawQuery.trim()
        query.value = rawQuery
        if (!force && term.isNotEmpty()) {
            if (term == searchingFor) return
            if (error.value == null && state.answers(term)) {
                // Typed on and back again: what was typed meanwhile must not land.
                cancelSearch()
                return
            }
        }
        cancelSearch()
        error.value = null

        val (started, requestId) = state.begin(term, owner.profileId)
        publish(started)
        if (requestId == null) return
        busy.value = true
        searchingFor = term

        // Local matches paint at once; the server's answer merges in.
        if (!owner.grownUp) {
            val local = visibleItems(localMatches(term, owner))
            if (local.isNotEmpty()) finish(Result.success(local), owner, requestId)
        }

        searchJob = scope.launch {
            try {
                delay(DEBOUNCE_MS)
                val offline = isOffline()
                searchedOffline = offline
                val found = when {
                    offline -> savedMatches(term)
                    owner.grownUp -> fetchEverything(term)
                    else -> fetchTitles(term)
                }
                prepareForGate(found)
                ensureActive()
                if (!isCurrent(owner)) return@launch
                val merged = SearchMatcher.merge(
                    local = if (owner.grownUp) emptyList() else localMatches(term, owner),
                    server = found,
                )
                finish(Result.success(visibleItems(merged)), owner, requestId, term)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Nor may the last profile's 401 sign this one out.
                if (!isCurrent(owner) || state.requestId != requestId) return@launch
                if (isAuthFailure(e)) {
                    handleAuthFailure()
                    return@launch
                }
                val local = if (owner.grownUp) emptyList() else visibleItems(localMatches(term, owner))
                if (local.isNotEmpty()) {
                    // The library answers even when the search call fails.
                    finish(Result.success(local), owner, requestId, term)
                } else {
                    finish(Result.failure(e), owner, requestId)
                    error.value = "Couldn't search"
                }
            } finally {
                if (state.requestId == requestId) {
                    busy.value = false
                    searchingFor = null
                }
            }
        }
    }

    private fun finish(result: Result<List<MediaItem>>, owner: SearchOwner, requestId: Long, term: String? = null) {
        publish(
            state.finish(
                result = result,
                visibleResults = result.getOrDefault(emptyList()),
                profileId = owner.profileId,
                requestId = requestId,
                currentProfileId = currentOwner()?.profileId,
                term = term,
            ),
        )
    }

    private fun publish(next: SearchSessionState) {
        state = next
        results.value = next.results
    }

    private fun cancelSearch() {
        searchJob?.cancel()
        searchJob = null
        searchingFor = null
        busy.value = false
    }

    private suspend fun fetchTitles(term: String): List<MediaItem> = client.items(
        ItemQuery(recursive = true, includeItemTypes = TITLE_TYPES, searchTerm = term, limit = TITLES_LIMIT),
    )

    /**
     * A grown-up's search: titles, episodes, collections and people, asked for
     * concurrently. The people query failing does not fail the search.
     */
    private suspend fun fetchEverything(term: String): List<MediaItem> = coroutineScope {
        val titles = async {
            client.items(
                ItemQuery(recursive = true, includeItemTypes = GROWN_UP_TYPES, searchTerm = term, limit = TITLES_LIMIT),
            )
        }
        val people = async {
            try {
                client.items(
                    ItemQuery(
                        recursive = true,
                        includeItemTypes = listOf(JellyfinItemType.PERSON),
                        searchTerm = term,
                        limit = PEOPLE_LIMIT,
                    ),
                ).filter { it.type == JellyfinItemType.PERSON }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
        titles.await() + people.await()
    }

    /** Reads the current profile's recent searches; a kid has none. */
    fun loadRecentSearches() {
        adopt()
        recentSearches.value = storedRecentSearches()
    }

    private fun recentKey(): String? = owner.value?.takeIf { it.grownUp }
        ?.let { PersistenceKeys.userKey(PersistenceKeys.RECENT_SEARCHES, it.serverId, it.profileId) }

    private fun storedRecentSearches(): List<String> =
        recentKey()?.let { persistence.load(it, recentSerializer) }.orEmpty().take(RecentSearches.LIMIT)

    /** Remembers a search that led somewhere: a result or a person was opened. */
    fun recordRecentSearch(term: String) {
        adopt()
        val key = recentKey() ?: return
        val updated = RecentSearches.record(storedRecentSearches(), term)
        recentSearches.value = updated
        persistence.save(key, recentSerializer, updated)
    }

    fun clearRecentSearches() {
        adopt()
        recentSearches.value = emptyList()
        recentKey()?.let(persistence::remove)
    }

    /** Recently watched, newest first, as Home already holds it. */
    fun recentActivity(rows: List<HomeRow>): List<MediaItem> = visibleItems(
        rows.filter { it.kind == HomeRowKind.KEEP_WATCHING || it.kind == HomeRowKind.NEXT_UP }.flatMap { it.items },
    )

    /** Results follow a watched mark, wherever it was made. */
    fun update(ids: Set<String>, change: (MediaItem) -> MediaItem) {
        if (state.results.none { it.id in ids }) return
        publish(state.copy(results = state.results.map { if (it.id in ids) change(it) else it }))
    }

    private fun dropLibrary() {
        libraryJob?.cancel()
        libraryJob = null
        libraryOwner = null
        savedLibraryOwner = null
        libraryIndex = emptyList()
        kidLibrary.value = emptyList()
        kidLibraryLoaded.value = false
    }

    /** Synchronous: nothing of the last profile's is left when this returns. */
    fun reset() {
        cancelSearch()
        dropLibrary()
        owner.value = currentOwner()
        query.value = ""
        error.value = null
        // Request ids carry on, so a late answer never matches a new search.
        publish(state.activate(owner.value?.profileId))
        recentSearches.value = storedRecentSearches()
        resets.value++
    }

    private companion object {
        const val DEBOUNCE_MS = 300L
        const val TITLES_LIMIT = 120
        const val PEOPLE_LIMIT = 24

        val TITLE_TYPES = listOf(JellyfinItemType.MOVIE, JellyfinItemType.SERIES, JellyfinItemType.VIDEO)
        val GROWN_UP_TYPES = TITLE_TYPES + listOf(JellyfinItemType.EPISODE, JellyfinItemType.BOX_SET)
        val KID_LIBRARY_QUERY = ItemQuery(recursive = true, includeItemTypes = TITLE_TYPES, sortBy = "SortName")
    }
}
