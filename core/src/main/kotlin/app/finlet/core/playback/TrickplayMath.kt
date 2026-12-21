package app.finlet.core.playback

import app.finlet.core.jellyfin.TrickplayInfo
import kotlin.math.max
import kotlin.math.min

// Trickplay (scrubbing thumbnails, Jellyfin 10.9+)
//
// The item dto carries `Trickplay`: mediaSourceId → tileWidth → manifest
// (the TrickplayInfo DTO lives in app.finlet.core.jellyfin.JellyfinModels).
// Each manifest describes a grid of JPEG "tile sheets" served from
// GET /Videos/{itemId}/Trickplay/{width}/{index}.jpg — one thumbnail every
// `interval` ms, packed row-major into sheets of tileWidth × tileHeight
// thumbnails. All the index math lives here as pure functions so the
// classic off-by-one-on-the-tile-grid bug is unit-testable.

/** A simple pixel rectangle (CGRect stand-in). */
data class Rect(val x: Int, val y: Int, val width: Int, val height: Int)

/** Thumbnails per tile sheet (the grid capacity). */
val TrickplayInfo.thumbnailsPerSheet: Int
    get() = max(1, tileWidth * tileHeight)

/** How many sheet images exist (the last one may be partly empty). */
val TrickplayInfo.sheetCount: Int
    get() {
        if (thumbnailCount <= 0) return 0
        return (thumbnailCount + thumbnailsPerSheet - 1) / thumbnailsPerSheet
    }

/**
 * Where one playback position lives in the trickplay tile grid: which sheet
 * image to fetch and which rect of it to crop.
 */
data class TrickplayTile(
    /** Index of the sheet image — the `{index}` path component of the URL. */
    val sheetIndex: Int,
    /** Crop rect within the sheet image, in pixels. */
    val rect: Rect,
)

object Trickplay {

    /**
     * Picks the manifest to use from the item dto's Trickplay dictionary:
     * prefer the playing media source's entry (fall back to any), then the
     * largest tile width ≤ [maxWidth] (sharp but not wasteful), else the
     * smallest available.
     */
    fun manifest(
        from: Map<String, Map<String, TrickplayInfo>>?,
        mediaSourceID: String?,
        maxWidth: Int = 480,
    ): TrickplayInfo? {
        if (from.isNullOrEmpty()) return null
        val variants = mediaSourceID?.let { from[it] }
            ?: from.entries.sortedBy { it.key }.firstOrNull()?.value
        if (variants.isNullOrEmpty()) return null
        val sorted = variants.values.sortedBy { it.width }
        return sorted.lastOrNull { it.width <= maxWidth } ?: sorted.firstOrNull()
    }

    /** Thumbnail index for a playback position, clamped to the valid range. */
    fun thumbnailIndex(seconds: Double, info: TrickplayInfo): Int {
        if (info.thumbnailCount <= 0 || info.interval <= 0) return 0
        val raw = (max(0.0, seconds) * 1000).toInt() / info.interval
        return min(info.thumbnailCount - 1, raw)
    }

    /**
     * Sheet + crop rect for a playback position. Null when the manifest is
     * degenerate (no thumbnails or a zero-sized grid).
     */
    fun tile(seconds: Double, info: TrickplayInfo): TrickplayTile? {
        if (info.thumbnailCount <= 0 || info.interval <= 0 ||
            info.tileWidth <= 0 || info.tileHeight <= 0 ||
            info.width <= 0 || info.height <= 0
        ) {
            return null
        }
        val thumb = thumbnailIndex(seconds, info)
        val perSheet = info.thumbnailsPerSheet
        val sheet = thumb / perSheet
        val within = thumb % perSheet
        val row = within / info.tileWidth
        val column = within % info.tileWidth
        return TrickplayTile(
            sheetIndex = sheet,
            rect = Rect(
                x = column * info.width,
                y = row * info.height,
                width = info.width,
                height = info.height,
            ),
        )
    }
}
