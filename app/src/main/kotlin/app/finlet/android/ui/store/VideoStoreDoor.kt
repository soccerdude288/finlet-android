package app.finlet.android.ui.store

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import app.finlet.android.AppGraph
import app.finlet.android.AppViewModel
import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.parental.KidRating
import app.finlet.core.store.SectionMapping
import app.finlet.core.store.StoreCatalog
import app.finlet.core.store.StoreDensity
import app.finlet.core.store.StoreParked
import app.finlet.core.store.VideoStore
import app.finlet.core.store.movedTo
import app.finlet.store3d.StoreBake
import app.finlet.store3d.StoreResolution
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Whose store it is, and under what limit. Any difference is another store. */
internal data class StoreOwner(
    val serverId: String,
    val profileId: String,
    val grownUp: Boolean,
    val cap: KidRating?,
)

/** A stocked store. Everything in it has passed [owner]'s gate. */
internal class StoreContent(
    val owner: StoreOwner,
    val store: VideoStore,
    val scene: app.finlet.store3d.StoreScene,
    items: Map<String, MediaItem>,
) {
    /** What the server said of each title last. Which titles there are never changes: that would be another shop. */
    var items: Map<String, MediaItem> by mutableStateOf(items)

    /** The renderer's work on [scene], once done: the way back in is quicker with it. */
    @Volatile var bake: StoreBake? = null

    /** When the server was last asked what is on these shelves. */
    var stockedAtMillis = 0L

    /** The same cases in the same places under the same names. */
    fun looksLike(other: StoreContent): Boolean =
        store.blueprint.contentHash == other.store.blueprint.contentHash &&
            store.world.layoutKey == other.store.world.layoutKey &&
            scene.boxes.map { it.title } == other.scene.boxes.map { it.title }

    fun item(slot: Int): MediaItem? = store.blueprint.layout.slots.getOrNull(slot)?.let { items[it.itemId] }
}

internal enum class StoreIssue { OFFLINE, FAILED, EMPTY }

internal sealed interface StoreStock {
    data object Closed : StoreStock
    data object Loading : StoreStock
    class Ready(val content: StoreContent) : StoreStock
    data class Trouble(val issue: StoreIssue) : StoreStock
}

/**
 * Whether the Video Store is open, what is on its shelves and where the visitor
 * stood (the store half of the tvOS `AppStore`: `showRentalStore`,
 * `storeParkedWalker`).
 *
 * The store is a layer over the shell and under Detail, so a title opened from
 * it covers it and Back uncovers it again. Everything here belongs to one
 * session; [reset] drops it with the session.
 */
class VideoStoreDoor(private val vm: AppViewModel) {
    /** Settings > Experiments. Per TV, like the other switches. */
    val enabled = MutableStateFlow(false)

    /** The visitor is in the store (perhaps under a Detail page or the player). */
    val open = MutableStateFlow(false)

    internal val stock = MutableStateFlow<StoreStock>(StoreStock.Closed)

    /** Where the visitor stood, in this session only. */
    internal var parked: StoreParked? = null
        private set

    /** The list form's place. */
    internal var listedId: String? = null

    /** How large this TV draws the shop, from one look at it to the next. */
    internal val resolution = StoreResolution()

    /** The title a Play press is starting, until something comes of it. */
    internal val starting = MutableStateFlow<String?>(null)

    /** This TV failed to draw the shop after all: the list, for the rest of the visit. */
    internal val undrawable = MutableStateFlow(false)

    /** Test hook: the list form, as with a screen reader. */
    var listOnly = false

    /** Test hook: lays the store out from this seed. */
    var seedOverride: ULong? = null

    internal var availability: () -> StoreAvailability = { AppGraph.videoStoreAvailability }
    internal var background: CoroutineDispatcher = Dispatchers.Default
    internal var prebake: (app.finlet.store3d.StoreScene) -> StoreBake? = StoreBake::of
    private var job: Job? = null
    private var playJob: Job? = null
    private var startJob: Job? = null

    /** Whoever is looking at the shelves now. */
    private var visitor: Visitor? = null

    /** Newer shelves, for when nobody is looking: these only gained or moved titles. */
    private var pending: StoreContent? = null

    /** Titles the server has refused this visit, or rated past the limit, whatever a list of it says. */
    private val refused = HashSet<String>()

    internal class Visitor(val place: () -> StoreParked?)

    val available: Boolean get() = availability() == StoreAvailability.AVAILABLE

    internal fun load(settings: Map<String, String>) {
        enabled.value = settings[ENABLED] == "true"
        hints = StoreHints.parse(settings[HINTS])
    }

    fun setEnabled(on: Boolean) {
        if (on && !available) return
        enabled.value = on
        vm.persistSetting(ENABLED, on.toString())
        if (!on) reset()
    }

    /** The Home card shows, and the store may be entered. */
    fun mayEnter(offline: Boolean = vm.session.offline): Boolean = showsEntry(enabled.value, available, offline)

    fun enter() {
        if (!mayEnter() || !vm.session.sessionOnScreen || open.value) return
        open.value = true
        fetch()
    }

    /** The test hook: opts in and enters in one step. */
    fun start() {
        if (!available || !vm.session.sessionOnScreen) return
        vm.shellTab.value = app.finlet.android.ui.ShellTab.HOME
        setEnabled(true)
        enter()
    }

    /** Out of the door. The spot is kept for the next visit of this session. */
    internal fun leave(at: StoreParked? = null) {
        if (at != null && stock.value is StoreStock.Ready) parked = at
        close()
    }

    private fun close() {
        job?.cancel()
        job = null
        cancelStart()
        pending = null
        visitor = null
        refused.clear()
        undrawable.value = false
        open.value = false
        stock.value = StoreStock.Closed
    }

    /** The session ended, or the app is asking who is there: nothing of it stays. */
    fun reset() {
        close()
        parked = null
        listedId = null
    }

    /** The shop can't be drawn. The list opens where the visitor stood. */
    internal fun cannotDraw(content: StoreContent, at: String?) {
        if (!isCurrent(content)) return
        at?.let { listedId = it }
        undrawable.value = true
    }

    /** Keeps the visitor's place. From a screen of another [content], nothing: it may be a session's that ended. */
    internal fun park(content: StoreContent, at: StoreParked) {
        if (isCurrent(content)) parked = at
    }

    private fun isCurrent(content: StoreContent): Boolean = (stock.value as? StoreStock.Ready)?.content === content

    internal fun retry() {
        if (open.value && stock.value is StoreStock.Trouble) fetch()
    }

    /** The shelves of [content] are on screen. [place] says where the visitor stands, if they stand anywhere. */
    internal fun arrive(content: StoreContent, place: () -> StoreParked?): Visitor =
        Visitor(place).also { if (isCurrent(content)) visitor = it }

    /** They are covered by something, or gone: newer ones can take their place now. */
    internal fun depart(content: StoreContent, who: Visitor) {
        if (visitor !== who) return
        visitor = null
        if (!isCurrent(content)) return
        who.place()?.let { parked = it }
        swapPending()
    }

    /** The app is off the screen. The visitor is still where they were. */
    internal fun unseen() = swapPending()

    private fun swapPending() {
        val now = (stock.value as? StoreStock.Ready)?.content ?: return
        pending?.let { swap(now, it) }
    }

    /**
     * Called when the screen comes (back) up, and when a limit or the connection
     * may have changed. A store stocked for anyone else is taken down at once
     * and stocked again; a title the gate no longer passes is taken off at
     * once; and shelves the server has not been asked about for a while are
     * checked with it while they stand.
     */
    internal fun recheck() {
        if (!open.value) return
        when (val now = stock.value) {
            is StoreStock.Ready -> {
                val content = now.content
                val blocked = content.items.values.filter(vm::isBlocked).mapTo(HashSet()) { it.id }
                when {
                    content.owner != owner() -> fetch()
                    blocked.isNotEmpty() -> drop(content, blocked)
                    else -> restockIfStale(content)
                }
            }
            StoreStock.Closed -> fetch()
            // A fetch under way asks again before it lands.
            StoreStock.Loading, is StoreStock.Trouble -> Unit
        }
    }

    /**
     * The server was asked about one title, by Detail or by Play. [fresh] is
     * what it gave; [refusal] says it would not show it to this kid.
     */
    internal fun noteAnswer(id: String, fresh: MediaItem?, refusal: Boolean) {
        if (!open.value) return
        val content = (stock.value as? StoreStock.Ready)?.content?.takeIf { it.owner == owner() }
        if (!refusal && (fresh == null || !vm.isBlocked(fresh))) {
            if (fresh == null) return
            refused.remove(id)
            if (content != null && id in content.items) content.items += (id to fresh)
            return
        }
        refused.add(id)
        if (pending?.items?.containsKey(id) == true) pending = null
        if (content != null && id in content.items) drop(content, setOf(id))
    }

    /** A watched mark was made somewhere. */
    internal fun update(ids: Set<String>, change: (MediaItem) -> MediaItem) {
        for (content in listOfNotNull((stock.value as? StoreStock.Ready)?.content, pending)) {
            if (ids.any(content.items::containsKey)) {
                content.items = content.items.mapValues { (id, item) -> if (id in ids) change(item) else item }
            }
        }
    }

    internal fun copyOf(id: String): MediaItem? = (stock.value as? StoreStock.Ready)?.content?.items?.get(id)

    /** Takes [ids] off the shelves of [content], which are dark until they are off. Asks nobody. */
    private fun drop(content: StoreContent, ids: Set<String>) {
        job?.cancel()
        takeDown()
        stock.value = StoreStock.Loading
        val left = content.items.values.filter { it.id !in ids }
        job = vm.viewModelScope.launch {
            val next = shelve(content.owner, left)
            if (!open.value) return@launch
            if (next is StoreStock.Ready) {
                // Gone because there is no server to vouch for it: asked about again when there is.
                next.content.stockedAtMillis = if (vm.session.offline) 0L else content.stockedAtMillis
                follow(content, next.content)
            }
            land(content.owner, next)
        }
    }

    /** Puts up what was made for [owner], unless that has been overtaken. */
    private fun land(owner: StoreOwner, next: StoreStock) {
        job = null
        if (owner() != owner) return fetch()
        val content = (next as? StoreStock.Ready)?.content
        val blocked = content?.items?.values?.filter { it.id in refused || vm.isBlocked(it) }.orEmpty()
        if (content != null && blocked.isNotEmpty()) return drop(content, blocked.mapTo(HashSet()) { it.id })
        stock.value = next
        if (content != null) restockIfStale(content)
    }

    private fun restockIfStale(content: StoreContent) {
        if (vm.session.offline || job?.isActive == true) return
        // A grid's own rule: it has been a while, or something was played.
        val played = vm.resumeStates.value.values.any { it.updatedAtEpochMillis > content.stockedAtMillis }
        if (!played && vm.gridClock() - content.stockedAtMillis <= FRESH_MILLIS) return
        job = vm.viewModelScope.launch {
            val next = try {
                stockFor(content.owner)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The shelves stand, and are asked about again next time.
                if (owner() == content.owner && vm.session.isAuthFailure(e)) vm.session.handleAuthFailure()
                return@launch
            }
            if (!open.value || !isCurrent(content)) return@launch
            job = null
            if (owner() != content.owner) fetch() else restocked(content, next)
        }
    }

    /** [next] is what [content] would be if it were stocked now. */
    private fun restocked(content: StoreContent, next: StoreStock) {
        val fresh = (next as? StoreStock.Ready)?.content
        if (fresh == null) {
            stock.value = next
            return
        }
        val gone = content.items.keys.any { it !in fresh.items || it in refused } || fresh.items.values.any(vm::isBlocked)
        when {
            gone -> swap(content, fresh)
            !content.looksLike(fresh) && visitor == null -> swap(content, fresh)
            else -> {
                content.items = content.items.mapValues { (id, item) -> fresh.items[id] ?: item }
                content.stockedAtMillis = fresh.stockedAtMillis
                if (!content.looksLike(fresh)) hold(fresh)
            }
        }
    }

    /** Nobody sees cases change places: what was added or moved is there when they next come back to the shop. */
    private fun hold(fresh: StoreContent) {
        pending = fresh
        vm.viewModelScope.launch(background) { runCatching { fresh.bake = prebake(fresh.scene) } }
    }

    private fun swap(content: StoreContent, fresh: StoreContent) {
        takeDown()
        follow(content, fresh)
        land(fresh.owner, StoreStock.Ready(fresh))
    }

    /** The shop on screen goes; where its visitor stood stays known. */
    private fun takeDown() {
        visitor?.place()?.let { parked = it }
        visitor = null
        pending = null
    }

    /** The visitor's place in [content], as it is in [fresh]. */
    private fun follow(content: StoreContent, fresh: StoreContent) {
        parked = parked?.movedTo(content.store, fresh.store)
        val listed = listedId ?: return
        if (listed in fresh.items) return
        val ids = content.store.shelfList.flatMap { s -> s.items.map { it.itemId } }
        val at = ids.indexOf(listed)
        listedId = ids.drop(at + 1).firstOrNull { it in fresh.items } ?: ids.take(maxOf(0, at)).lastOrNull { it in fresh.items }
    }

    /** [content] was stocked for whoever is here now, and the gate still passes all of it. */
    internal fun fits(content: StoreContent): Boolean =
        content.owner == owner() && content.items.values.none(vm::isBlocked)

    /** Plays a title of [content], which the gate is asked about again (and once more in `play`). */
    internal fun play(content: StoreContent, itemId: String) {
        val item = standing(content, itemId) ?: return
        if (starting.value != null) return
        playJob?.cancel()
        val press = vm.play(item)
        playJob = press
        if (press == null) {
            // Refused on the spot, with a message: the shelf is behind.
            recheck()
            return
        }
        starting.value = itemId
        startJob = vm.viewModelScope.launch {
            // Whatever comes of it: the player, the curfew panel or a message.
            withTimeoutOrNull(START_TIMEOUT_MILLIS) { press.join() }
            starting.value = null
        }
    }

    /** A press that has not become a film yet never will. */
    private fun cancelStart() {
        playJob?.cancel()
        playJob = null
        startJob?.cancel()
        startJob = null
        starting.value = null
    }

    internal fun details(content: StoreContent, itemId: String) {
        val item = standing(content, itemId) ?: return
        cancelStart()
        vm.openDetail(item)
    }

    /** The title, unless this store is not the one open any more. */
    private fun standing(content: StoreContent, itemId: String): MediaItem? =
        content.items[itemId]?.takeIf { isCurrent(content) && content.owner == owner() }

    private fun owner(): StoreOwner? {
        val serverId = vm.session.activeServerId.value ?: return null
        val profile = vm.session.profile.value ?: return null
        return StoreOwner(serverId, profile.id, profile.isGrownUp, vm.gate.activeCap)
    }

    private fun fetch() {
        job?.cancel()
        pending = null
        visitor = null
        val owner = owner()
        if (owner == null) {
            close()
            return
        }
        if (vm.session.offline) {
            stock.value = StoreStock.Trouble(StoreIssue.OFFLINE)
            return
        }
        stock.value = StoreStock.Loading
        job = vm.viewModelScope.launch {
            val next = try {
                stockFor(owner)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (owner() != owner) return@launch
                if (vm.session.isAuthFailure(e)) {
                    vm.session.handleAuthFailure()
                    return@launch
                }
                StoreStock.Trouble(if (vm.session.offline) StoreIssue.OFFLINE else StoreIssue.FAILED)
            }
            if (!open.value) return@launch
            // Stocked for who was here when it was asked; a limit may have moved since.
            land(owner, next)
        }
    }

    private suspend fun stockFor(owner: StoreOwner): StoreStock {
        val asked = vm.gridClock()
        // The same request as the Everything grid, and the same gate.
        val fetched = vm.client.items(
            ItemQuery(
                recursive = true,
                includeItemTypes = listOf(JellyfinItemType.MOVIE, JellyfinItemType.SERIES, JellyfinItemType.VIDEO),
                sortBy = "SortName",
            ),
        )
        vm.prepareForGate(fetched)
        val next = shelve(owner, vm.visibleItems(fetched).filter { it.id !in refused })
        if (next is StoreStock.Ready) next.content.stockedAtMillis = asked
        return next
    }

    /** [visible] has been through [owner]'s gate. */
    private suspend fun shelve(owner: StoreOwner, visible: List<MediaItem>): StoreStock {
        val favorites = vm.favorites.value
        val seed = seedOverride ?: StoreCatalog.seed(owner.serverId, owner.profileId)
        val content = withContext(background) { build(owner, visible, seed) { it.id in favorites } }
        return if (content == null) StoreStock.Trouble(StoreIssue.EMPTY) else StoreStock.Ready(content)
    }

    companion object {
        const val ENABLED = "rentalStoreEnabled"
        private const val START_TIMEOUT_MILLIS = 20_000L

        /** As long as a grid is taken to be current. */
        private const val FRESH_MILLIS = 300_000L
        const val HINTS = "rentalStoreHints"

        /** `FinletTVRentalStoreChrome.showHomeEntry`. */
        fun showsEntry(enabled: Boolean, available: Boolean, offline: Boolean): Boolean = enabled && available && !offline

        /** [visible] has been through the gate. Null when there is nothing to shelve. */
        internal fun build(
            owner: StoreOwner,
            visible: List<MediaItem>,
            seed: ULong,
            isFavorite: (MediaItem) -> Boolean,
        ): StoreContent? {
            val entries = StoreCatalog.entries(visible, isFavorite)
            if (entries.isEmpty()) return null
            val store = VideoStore.build(
                entries, seed,
                kidsMaxRank = SectionMapping.kidsRank(entries),
                density = StoreDensity.SHOP,
            )
            store.prepareRoutes()
            val shelved = entries.mapTo(HashSet()) { it.id }
            return StoreContent(
                owner, store, StoreSceneAdapter.adapt(store),
                visible.filter { it.id in shelved }.associateBy { it.id },
            )
        }
    }

    /** What this TV's viewers have shown they know. */
    internal var hints = StoreHints()
        private set

    internal fun learned(next: StoreHints) {
        if (next == hints) return
        val save = next.learned != hints.learned
        hints = next
        if (save) vm.persistSetting(HINTS, next.format())
    }
}
