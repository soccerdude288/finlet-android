package app.finlet.android

import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSourceInfo
import app.finlet.core.playback.MediaVersion
import app.finlet.core.playback.MediaVersions
import app.finlet.core.playback.VideoMediaInfo
import kotlinx.coroutines.CancellationException

// Multi-version titles (2D / 3D, Director's Cut): the choice is stored per
// profile and read by the play path, so Keep Watching, deep links and Up Next
// all play it. Port of AppStore's preferredVersions (aa8136b, d6c73d0).

/** The media source id this profile chose for [item]; null = the primary. */
fun AppViewModel.chosenVersion(item: MediaItem): String? = preferredVersions.value[item.id]

/** Chooses a version ([MediaVersion.id]); null goes back to the primary. */
fun AppViewModel.setVersion(item: MediaItem, sourceId: String?) {
    val current = preferredVersions.value
    savePreferredVersions(if (sourceId == null) current - item.id else current + (item.id to sourceId))
}

/**
 * The versions of [item] to choose between; empty when it has one (nearly
 * every title), for groups, offline, and for a title the profile can't see.
 */
suspend fun AppViewModel.versions(item: MediaItem): List<MediaVersion> {
    if (isBlocked(item)) return emptyList()
    return MediaVersions.offered(playbackSources(item).orEmpty())
}

/** File facts of the chosen version. Grown-ups only; never fetched for kids. */
suspend fun AppViewModel.mediaInfo(item: MediaItem): VideoMediaInfo? {
    if (session.profile.value?.isGrownUp != true) return null
    return MediaVersions.select(playbackSources(item).orEmpty(), chosenVersion(item))
        ?.let(VideoMediaInfo::from)
}

internal fun AppViewModel.forgetVersion(itemId: String) =
    savePreferredVersions(preferredVersions.value - itemId)

/** Every media source the server lists for [item]; null when it can't say. */
private suspend fun AppViewModel.playbackSources(item: MediaItem): List<MediaSourceInfo>? {
    if (session.offline || item.isGroup) return null
    mediaSourcesCache.get(item.id)?.let { return it }
    return try {
        client.playbackInfo(item.id).mediaSources
            .takeIf { it.isNotEmpty() }
            ?.also { mediaSourcesCache.put(item.id, it) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
