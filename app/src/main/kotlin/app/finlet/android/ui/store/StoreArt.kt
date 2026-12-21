package app.finlet.android.ui.store

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import app.finlet.android.AppGraph
import app.finlet.android.ui.heroImageUrl
import app.finlet.android.ui.posterImageUrl
import app.finlet.core.jellyfin.MediaItem
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Scale

/**
 * Covers through the app's own image loader, at the size wanted. Shelf covers
 * stay out of its memory cache: the store keeps them on the GPU, and Home's
 * posters should still be there on the way out.
 */
internal class StoreArt(private val context: Context) {
    /** About [width] pixels wide; null when the title has none or it wouldn't load. */
    suspend fun cover(item: MediaItem, width: Int): Bitmap? {
        if (item.imageTags?.get("Primary") == null) return null
        // One size to fetch, so a nearer look comes from disk; the width only sets the decode.
        val url = posterImageUrl(item, if (width > SHELF) HELD else SHELF) ?: return null
        return bitmap(url, width)
    }

    /** A still for the back of a held case. */
    suspend fun still(item: MediaItem): Bitmap? {
        if (item.backdropImageTags.isNullOrEmpty()) return null
        return heroImageUrl(item, STILL)?.let { bitmap(it, STILL) }
    }

    private suspend fun bitmap(url: String, width: Int): Bitmap? {
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(width, width * 3 / 2)
            .scale(Scale.FIT)
            .precision(Precision.INEXACT)
            // The renderer reads the pixels; a hardware bitmap would have to be copied back first.
            .allowHardware(false)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .build()
        return ((AppGraph.imageLoader.execute(request) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
    }

    companion object {
        /** The width Home's poster cards ask the server for. */
        const val SHELF = 300
        const val HELD = 640
        private const val STILL = 640
    }
}
