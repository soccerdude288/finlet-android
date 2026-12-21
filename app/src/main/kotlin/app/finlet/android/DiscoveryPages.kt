package app.finlet.android

import androidx.lifecycle.viewModelScope
import app.finlet.core.jellyfin.MediaItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** One person's or studio's open page. [items] already passed the kid gate. */
data class DiscoveryPage(
    val target: DiscoveryTarget,
    /** How many Detail pages were under it: a title opened from it covers it. */
    val depth: Int,
    val requestId: Long,
    val items: List<MediaItem> = emptyList(),
    val busy: Boolean = true,
    val failed: Boolean = false,
    /** Only what is saved on this TV: asked again when the server is back. */
    val loadedOffline: Boolean = false,
)

/**
 * The open person and studio pages (FinletTVDiscoveryScreen). They interleave
 * with Detail (a film, its actor, another film, its studio), so each page
 * remembers how deep the Detail stack was and shows while it is on top.
 */
class DiscoveryPages(private val vm: AppViewModel) {
    val stack = MutableStateFlow<List<DiscoveryPage>>(emptyList())
    private var nextRequestId = 0L

    /** The page on top when [depth] Detail pages are open, if one is. */
    fun top(depth: Int): DiscoveryPage? = stack.value.lastOrNull()?.takeIf { it.depth == depth }

    fun open(target: DiscoveryTarget) {
        vm.session.profile.value ?: return
        val depth = vm.detailDepth
        if (top(depth)?.target == target) return
        val page = DiscoveryPage(target, depth, ++nextRequestId)
        stack.value = stack.value.filter { it.depth <= depth } + page
        load(page)
    }

    fun close() {
        stack.value = stack.value.dropLast(1)
    }

    fun retry() {
        val page = stack.value.lastOrNull()?.takeIf { !it.busy } ?: return
        val retrying = page.copy(requestId = ++nextRequestId, busy = true, failed = false)
        stack.value = stack.value.dropLast(1) + retrying
        load(retrying)
    }

    internal fun reloadOffline() {
        val reloading = stack.value.map { page ->
            if (page.loadedOffline && !page.busy) page.copy(requestId = ++nextRequestId, busy = true) else page
        }
        val changed = reloading.filter { it !in stack.value }
        stack.value = reloading
        changed.forEach(::load)
    }

    /** Another profile or server: nothing on these pages was filtered for it. */
    fun clear() {
        stack.value = emptyList()
        DiscoveryNav.target.value = null
    }

    fun update(ids: Set<String>, change: (MediaItem) -> MediaItem) {
        stack.value = stack.value.map { page ->
            if (page.items.none { it.id in ids }) {
                page
            } else {
                page.copy(items = page.items.map { if (it.id in ids) change(it) else it })
            }
        }
    }

    private fun load(page: DiscoveryPage) {
        val profileId = vm.session.profile.value?.id
        vm.viewModelScope.launch {
            val offline = vm.session.offline
            val result = if (offline) Result.success(vm.savedDiscovery(page.target)) else when (page.target.kind) {
                DiscoveryTarget.Kind.PERSON -> vm.fetchPersonItems(page.target.id)
                DiscoveryTarget.Kind.STUDIO -> vm.fetchStudioItems(page.target.id)
            }
            // Request ids are never reused, so a page that was closed, retried
            // or cleared meanwhile takes nothing from this answer.
            val current = stack.value.firstOrNull { it.requestId == page.requestId }
            if (current == null || vm.session.profile.value?.id != profileId) return@launch
            val failure = result.exceptionOrNull()
            if (failure is Exception && vm.session.isAuthFailure(failure)) {
                vm.session.handleAuthFailure()
                return@launch
            }
            val loaded = current.copy(
                items = vm.visibleItems(result.getOrDefault(emptyList())),
                busy = false,
                failed = failure != null,
                loadedOffline = offline,
            )
            stack.value = stack.value.map { if (it.requestId == page.requestId) loaded else it }
        }
    }
}
