package app.finlet.core.playback

import app.finlet.core.jellyfin.TrickplayInfo
import kotlin.math.min

/** Cutting one still out of a tile sheet without decoding the rest of it. */
object ChapterStill {
    /**
     * Where [tile] is in the sheet as served: the server may have scaled it,
     * and the last sheet may be cut short. Null when the tile isn't in it.
     */
    fun region(tile: TrickplayTile, info: TrickplayInfo, sheetWidth: Int, sheetHeight: Int): Rect? {
        val gridWidth = info.width * info.tileWidth
        if (gridWidth <= 0 || sheetWidth <= 0 || sheetHeight <= 0) return null
        val scale = sheetWidth.toDouble() / gridWidth
        val x = (tile.rect.x * scale).toInt()
        val y = (tile.rect.y * scale).toInt()
        val width = min((tile.rect.width * scale).toInt(), sheetWidth - x)
        val height = min((tile.rect.height * scale).toInt(), sheetHeight - y)
        return if (width > 0 && height > 0) Rect(x, y, width, height) else null
    }

    /** The largest power of two that still leaves [width] at [target] or more. */
    fun sampleSize(width: Int, target: Int): Int {
        var sample = 1
        while (target > 0 && width / (sample * 2) >= target) sample *= 2
        return sample
    }
}
