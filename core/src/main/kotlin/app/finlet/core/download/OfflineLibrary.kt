package app.finlet.core.download

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import java.util.Locale

/**
 * Lists made from what is saved (AppStore's `offlineItems`, `offlineSearch`,
 * `downloadedEpisodes`, `downloadedCollectionMembers`). Nothing here is
 * gated: callers filter for the profile, as they do for a list from the server.
 */
object OfflineLibrary {

    /** Saved episodes of a series, in order. */
    fun episodes(seriesId: String, records: Collection<DownloadRecord>): List<MediaItem> =
        records.filter { it.phase == DownloadPhase.DONE && DownloadsLogic.seriesId(it) == seriesId }
            .sortedWith(DownloadDisplay.episodeOrder)
            .map { it.item }

    /** Saved members of a box set, oldest save first. */
    fun members(boxSetId: String, records: Collection<DownloadRecord>): List<MediaItem> =
        records.filter { it.phase == DownloadPhase.DONE && it.groupId == boxSetId && it.itemId != boxSetId }
            .sortedBy { it.createdAt }
            .map { it.item }

    /** True when opening [item] with no server shows something that plays. */
    fun hasContent(item: MediaItem, records: Collection<DownloadRecord>): Boolean = when {
        item.isSeries -> records.any {
            it.phase == DownloadPhase.DONE && (it.groupId == item.id || DownloadsLogic.seriesId(it) == item.id)
        }
        item.isCollection -> records.any { it.phase == DownloadPhase.DONE && it.groupId == item.id }
        else -> records.any { it.phase == DownloadPhase.DONE && it.itemId == item.id }
    }

    /** Everything saved as a grid shows it: titles, and one tile per series; newest first. */
    fun everything(records: Collection<DownloadRecord>, group: (String) -> MediaItem? = { null }): List<MediaItem> =
        DownloadsLogic.offlineTiles(records.filter { it.phase == DownloadPhase.DONE }, group).map { it.item }

    /** What a library of [collectionType] holds of it. */
    fun library(
        collectionType: String?,
        records: Collection<DownloadRecord>,
        group: (String) -> MediaItem? = { null },
    ): List<MediaItem> {
        val types = when (collectionType) {
            "movies" -> setOf(JellyfinItemType.MOVIE)
            "tvshows" -> setOf(JellyfinItemType.SERIES)
            "homevideos" -> setOf(JellyfinItemType.VIDEO)
            "boxsets" -> setOf(JellyfinItemType.BOX_SET)
            else -> setOf(JellyfinItemType.MOVIE, JellyfinItemType.SERIES, JellyfinItemType.VIDEO)
        }
        return everything(records, group).filter { it.type in types }
    }

    /** Titles, tags and genres matching [term]. */
    fun search(term: String, records: Collection<DownloadRecord>): List<MediaItem> {
        val needle = term.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) return emptyList()
        fun String.matches() = lowercase(Locale.ROOT).contains(needle)
        return records.filter { it.phase == DownloadPhase.DONE }
            .sortedByDescending { it.createdAt }
            .map { it.item }
            .filter { item ->
                item.name.matches() || item.tags.orEmpty().any { it.matches() } || item.genres.orEmpty().any { it.matches() }
            }
    }
}
