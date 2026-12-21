package app.finlet.core.library

import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem

/**
 * Detail hero art selection: prefer the item's own backdrop, else primary /
 * thumb, else a season / series ancestor. Port of FinletTVDetailScreen's
 * `heroArt` / `heroArtSource` / `resolveHeroAncestor`.
 */
data class DetailHeroArt(
    val itemId: String,
    val kind: ImageKind,
    val tag: String?,
    val blurHash: String?,
)

object DetailHeroArtResolver {
    fun hasBackdrop(item: MediaItem): Boolean {
        if (!item.backdropImageTags.isNullOrEmpty()) return true
        return item.imageTags?.get("Backdrop") != null
    }

    fun hasPrimaryOrThumb(item: MediaItem): Boolean =
        item.imageTags?.get("Primary") != null || item.imageTags?.get("Thumb") != null

    fun hasUsableArt(item: MediaItem): Boolean =
        hasBackdrop(item) || hasPrimaryOrThumb(item)

    /** Prefer the item's own art; otherwise the season / series ancestor. */
    fun artSource(item: MediaItem, ancestor: MediaItem?): MediaItem =
        if (hasUsableArt(item)) item else ancestor ?: item

    fun resolve(item: MediaItem, ancestor: MediaItem?): DetailHeroArt {
        val source = artSource(item, ancestor)
        if (hasBackdrop(source)) {
            val tag = source.backdropImageTags?.firstOrNull()
                ?: source.imageTags?.get("Backdrop")
            return DetailHeroArt(
                itemId = source.id,
                kind = ImageKind.BACKDROP,
                tag = tag,
                blurHash = source.backdropBlurHash,
            )
        }
        val thumbTag = source.imageTags?.get("Thumb")
        if (thumbTag != null) {
            return DetailHeroArt(
                itemId = source.id,
                kind = ImageKind.THUMB,
                tag = thumbTag,
                blurHash = source.thumbBlurHash,
            )
        }
        return DetailHeroArt(
            itemId = source.id,
            kind = ImageKind.PRIMARY,
            tag = source.imageTags?.get("Primary"),
            blurHash = source.primaryBlurHash ?: source.thumbBlurHash,
        )
    }

    /**
     * Which ancestor id to fetch when the item itself has no usable art.
     * Episode / season → seasonId, then seriesId.
     */
    fun ancestorFetchIds(item: MediaItem): List<String> {
        if (hasUsableArt(item)) return emptyList()
        if (item.type != JellyfinItemType.EPISODE && item.type != JellyfinItemType.SEASON) {
            return emptyList()
        }
        return buildList {
            item.seasonId?.takeIf { it != item.id }?.let(::add)
            val seriesId = item.seriesId ?: if (item.isSeries) item.id else null
            seriesId?.takeIf { it != item.id && it !in this }?.let(::add)
        }
    }
}
