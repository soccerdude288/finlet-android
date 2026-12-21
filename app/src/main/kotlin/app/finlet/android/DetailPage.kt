package app.finlet.android

import androidx.lifecycle.viewModelScope
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.NameIdPair
import app.finlet.core.jellyfin.PersonInfo
import kotlinx.coroutines.launch

// Detail's own actions, kept out of the view model's body.

/** Detail's words (`AppCopy` in the Swift repo), in the profile's register. */
object DetailCopy {
    const val WATCHED_SYNC_FAILED = "Couldn't sync watched state to the server."

    fun episodesLoading(kid: Boolean) = if (kid) "Getting the episodes…" else "Loading episodes…"
    fun episodesFailed(kid: Boolean) =
        if (kid) "We couldn't get the episodes." else "Couldn't load the episodes."
    fun episodesNotSaved(kid: Boolean) =
        if (kid) "No episodes of this one are saved on this TV." else "None of its episodes are saved on this TV. Connect to see them all."
    fun collectionNotSaved(kid: Boolean) =
        if (kid) "Nothing in here is saved on this TV." else "Nothing in this collection is saved on this TV. Connect to see it all."
    fun collectionLoading(kid: Boolean) = if (kid) "Let's see what's inside…" else "Loading contents…"
    fun collectionFailed(kid: Boolean) =
        if (kid) "Hmm, that didn't load." else "Couldn't load this."
    fun collectionEmpty(kid: Boolean) =
        if (kid) "There's nothing inside this one yet!" else "This collection is empty."
}

/**
 * Whether Detail offers Go to Series from [item]. A kid's answer needs the
 * series' own rating, which a rated episode never made anyone look up.
 */
internal suspend fun AppViewModel.canOpenSeries(item: MediaItem): Boolean {
    val seriesId = item.seriesId?.takeIf { item.type == JellyfinItemType.EPISODE && it.isNotEmpty() } ?: return false
    if (session.profile.value?.isGrownUp != true) prepareForGate(listOf(item.copy(officialRating = null)))
    return !isShowBlocked(seriesId)
}

/** Episode → its series. Detail judges the series like any other title. */
fun AppViewModel.openSeries(episode: MediaItem) {
    val seriesId = episode.seriesId?.takeIf { it.isNotEmpty() } ?: return
    openDetail(MediaItem(id = seriesId, name = episode.seriesName.orEmpty(), type = JellyfinItemType.SERIES))
}

/** Cast is a grown-up row; a kid can't reach a person page from here. */
fun AppViewModel.openPerson(person: PersonInfo) {
    if (session.profile.value?.isGrownUp != true) return
    DiscoveryNav.target.value = DiscoveryTarget(DiscoveryTarget.Kind.PERSON, person.id, person.name)
}

/** Studio pages list only what passed the kid gate, so anyone may open one. */
fun AppViewModel.openStudio(studio: NameIdPair) {
    if (session.profile.value == null) return
    DiscoveryNav.target.value = DiscoveryTarget(DiscoveryTarget.Kind.STUDIO, studio.id, studio.name)
}

/** Picks a version on the open page; the file facts follow it. */
fun AppViewModel.chooseVersion(page: DetailData, versionId: String) {
    val item = page.item ?: return
    setVersion(item, versionId)
    viewModelScope.launch {
        val profileId = session.profile.value?.id
        val info = mediaInfo(item)
        if (session.profile.value?.id == profileId) updateDetail(page.routeId) { it.copy(mediaInfo = info) }
    }
}
