package app.finlet.core.playback

import app.finlet.core.jellyfin.MediaSourceInfo
import java.util.Locale

/** One selectable version of a title (2D / 3D, Director's Cut, ...). */
data class MediaVersion(
    /** The media source id (`MediaSourceId`). */
    val id: String,
    /** The server's name, or a description built from the file. */
    val label: String,
    /** "720p · MP4 · 744 MB": what tells two same-named versions apart. */
    val detail: String,
)

/**
 * Choosing between versions — port of MovieTime/Core/MediaVersions.swift.
 * Jellyfin merges several files of one movie into ONE item with several media
 * sources. The item id is the first source's id; the others' ids exist only
 * as `MediaSourceId`.
 */
object MediaVersions {
    /**
     * The source [id] names, else the first (the primary version). A stale
     * choice (the file was removed) degrades to the default, never to nothing.
     */
    fun select(sources: List<MediaSourceInfo>, id: String?): MediaSourceInfo? =
        id?.let { wanted -> sources.firstOrNull { it.id == wanted } } ?: sources.firstOrNull()

    /**
     * Versions to offer, in server order. Fewer than two usable sources is
     * not a choice, and a source without an id can't be requested. Versions
     * with the same name get their detail appended.
     */
    fun offered(sources: List<MediaSourceInfo>): List<MediaVersion> {
        val usable = sources.filter { it.id != null }
        if (usable.size < 2) return emptyList()
        val labels = usable.mapIndexed { index, source ->
            source.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: detail(source).takeIf { it.isNotEmpty() }
                ?: "Version ${index + 1}"
        }
        return usable.mapIndexed { index, source ->
            val detail = detail(source)
            val duplicated = labels.count { it == labels[index] } > 1
            MediaVersion(
                id = source.id.orEmpty(),
                label = if (duplicated && detail.isNotEmpty() && labels[index] != detail) {
                    "${labels[index]} ($detail)"
                } else {
                    labels[index]
                },
                detail = detail,
            )
        }
    }

    /**
     * May the saved copy stand in for the version asked for? Null on either
     * side is the primary version, whose source id is the item's own.
     */
    fun savedCopyMatches(savedSourceId: String?, requestedSourceId: String?, itemId: String): Boolean =
        (savedSourceId ?: itemId) == (requestedSourceId ?: itemId)

    /** Detail's line when the saved copy is another version than the one chosen. */
    fun savedCopyNote(
        hasSavedCopy: Boolean,
        savedSourceId: String?,
        selectedSourceId: String,
        itemId: String,
        versions: List<MediaVersion>,
    ): String? {
        if (!hasSavedCopy || savedCopyMatches(savedSourceId, selectedSourceId, itemId)) return null
        val saved = versions.firstOrNull { savedCopyMatches(savedSourceId, it.id, itemId) } ?: return null
        return "The saved copy is ${saved.label}. Remove it to save this version instead."
    }

    /** "720p · MP4 · 744 MB", from whatever the source reports. */
    fun detail(source: MediaSourceInfo): String {
        val height = source.mediaStreams.orEmpty()
            .firstOrNull { it.type.equals("Video", ignoreCase = true) }?.height
        val info = VideoMediaInfo(container = source.container, sizeBytes = source.size)
        return listOfNotNull(
            height?.let { String.format(Locale.ROOT, "%dp", it) },
            info.fileTypeText,
            info.sizeText?.takeIf { (source.size ?: 0) > 0 },
        ).joinToString(" · ")
    }
}
