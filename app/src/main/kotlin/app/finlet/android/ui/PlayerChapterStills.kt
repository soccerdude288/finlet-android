package app.finlet.android.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.finlet.android.AppGraph
import app.finlet.core.jellyfin.TrickplayInfo
import app.finlet.core.playback.ChapterStill
import app.finlet.core.playback.Trickplay
import app.finlet.core.playback.TrickplayTile
import coil.decode.DecodeResult
import coil.decode.Decoder
import coil.decode.ImageSource
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Size
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The server's stills for one title's chapters. A tile sheet decodes to about
 * 23 MB, so only the tile is ever decoded, straight from the sheet's file in
 * the disk cache, one at a time. Kept small: about 110 KB each, 4 MB in all.
 */
internal class ChapterStills(
    private val itemId: String,
    private val info: TrickplayInfo,
    private val mediaSourceId: String?,
) {
    private val kept = object : LruCache<Int, ImageBitmap>(MAX_BYTES) {
        override fun sizeOf(key: Int, value: ImageBitmap) = value.width * value.height * BYTES_PER_PIXEL
    }
    private val oneAtATime = Mutex()

    fun ready(seconds: Double): ImageBitmap? = kept.get(Trickplay.thumbnailIndex(seconds, info))

    suspend fun load(seconds: Double, context: Context): ImageBitmap? {
        ready(seconds)?.let { return it }
        val tile = Trickplay.tile(seconds, info) ?: return null
        val url = AppGraph.client.trickplayUrl(itemId, info.width, tile.sheetIndex, mediaSourceId) ?: return null
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(Size.ORIGINAL)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .decoderFactory { result, _, _ -> TileDecoder(result.source, tile) }
            .build()
        val result = oneAtATime.withLock { AppGraph.imageLoader.execute(request) }
        val bitmap = ((result as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap ?: return null
        return bitmap.asImageBitmap().also { kept.put(Trickplay.thumbnailIndex(seconds, info), it) }
    }

    private inner class TileDecoder(private val source: ImageSource, private val tile: TrickplayTile) : Decoder {
        override suspend fun decode(): DecodeResult? {
            val path = source.file().toString()
            @Suppress("DEPRECATION")
            val sheet = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BitmapRegionDecoder.newInstance(path)
            } else {
                BitmapRegionDecoder.newInstance(path, false)
            } ?: return null
            try {
                val region = ChapterStill.region(tile, info, sheet.width, sheet.height) ?: return null
                val options = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                    inSampleSize = ChapterStill.sampleSize(region.width, TARGET_PX)
                }
                val rect = android.graphics.Rect(region.x, region.y, region.x + region.width, region.y + region.height)
                val bitmap = sheet.decodeRegion(rect, options) ?: return null
                return DecodeResult(BitmapDrawable(null, bitmap), isSampled = true)
            } finally {
                sheet.recycle()
            }
        }
    }

    private companion object {
        const val MAX_BYTES = 4 * 1024 * 1024
        const val BYTES_PER_PIXEL = 2

        /** [ChapterStillWidth] on the 1080p UI. */
        const val TARGET_PX = 192
    }
}

private val ChapterStillWidth = 96.dp
private val ChapterStillHeight = 54.dp

/** Holds its place while the still is on the way, or if there is none. */
@Composable
internal fun ChapterStillImage(stills: ChapterStills, seconds: Double) {
    val context = LocalContext.current
    val still by produceState(stills.ready(seconds), stills, seconds) {
        if (value == null) value = stills.load(seconds, context)
    }
    val shape = RoundedCornerShape(6.dp)
    val modifier = Modifier.size(ChapterStillWidth, ChapterStillHeight).clip(shape)
    val bitmap = still
    if (bitmap == null) {
        Box(modifier.background(Color.White.copy(alpha = 0.08f)))
    } else {
        Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
    }
}
