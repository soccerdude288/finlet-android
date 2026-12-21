package app.finlet.android

import androidx.lifecycle.viewModelScope
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.CollectionRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** What Home knows about itself besides its rows. */
class HomeStatus {
    /** Did the server answer the last refresh? Null until the first one ends. */
    val answered = MutableStateFlow<Boolean?>(null)

    /** Try Again is re-probing the server. */
    val checking = MutableStateFlow(false)

    /** The grown-up Collections shelf; empty until fetched. */
    val collections = MutableStateFlow<List<CollectionRow>>(emptyList())
    internal var collectionsFor: String? = null

    fun reset() {
        answered.value = null
        collections.value = emptyList()
        collectionsFor = null
    }

    companion object {
        /** The banner and the unreachable screen say this one themselves. */
        const val LOAD_FAILED = "Couldn't load the library"
    }
}

/**
 * Home's Try Again: a plain refresh only re-reads the cache while offline, so
 * the server's addresses are probed first.
 */
fun AppViewModel.retryHome() {
    if (homeStatus.checking.value) return
    homeStatus.checking.value = true
    viewModelScope.launch {
        try {
            if (session.offline) session.resolveConnection()
            refreshHomeNow()
            replayPendingDeepLink()
        } finally {
            homeStatus.checking.value = false
        }
    }
}

/** A grown-up goes straight to server setup; a kid proves a parent first. */
fun AppViewModel.changeServerFromHome() {
    if (session.profile.value?.isGrownUp == true) session.beginAddServer() else session.requestChangeServer()
}

/**
 * Fills the Collections shelf: grown-ups only, online, and once per profile,
 * since the shelf sits below the fold and must never hold up the others.
 */
suspend fun AppViewModel.loadHomeCollections() {
    val key = homeCollectionsKey()
    if (key == null || key == homeStatus.collectionsFor) return
    val fetched = fetchHomeCollections() ?: return
    // Another profile, or other rights, took over while that ran.
    if (homeCollectionsKey() != key) return
    homeStatus.collectionsFor = key
    homeStatus.collections.value = fetched
}

private fun AppViewModel.homeCollectionsKey(): String? {
    val profile = session.profile.value?.takeIf { it.isGrownUp } ?: return null
    return if (session.offline) null else "${session.activeServerId.value}|${profile.id}"
}

/** Opens an episode's show, unless the kid gate blocks the show. */
fun AppViewModel.openShow(episode: MediaItem) {
    val seriesId = episode.seriesId?.takeIf { it.isNotEmpty() } ?: return
    if (isShowBlocked(seriesId)) return
    openDetail(MediaItem(id = seriesId, name = episode.seriesName.orEmpty(), type = JellyfinItemType.SERIES))
}
