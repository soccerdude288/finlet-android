package app.finlet.android.ui.avatar

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.core.avatar.AvatarArt
import coil.compose.AsyncImage

/**
 * Draws a resolved [AvatarArt] (bundled image icon or emoji), matching Swift's
 * `AvatarArtView`. Image icons keep their subject inside the middle 80% safe
 * circle so they survive both circle and rounded-square crops cleanly.
 *
 * Decorative: whatever holds it carries the name.
 */
@Composable
fun AvatarArtView(art: AvatarArt, side: Dp, glyphSize: Dp = side * 0.48f, modifier: Modifier = Modifier) {
    when (art) {
        is AvatarArt.Image -> AsyncImage(
            // Through Coil, not painterResource: the art is 512 px and a resource
            // painter would decode 1 MB per tile on the main thread and keep it.
            // This decodes off it, at the size drawn, into the shared cache.
            model = AvatarAssets.drawableFor(art.assetName),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = modifier.size(side),
        )
        is AvatarArt.Emoji -> Text(
            text = art.emoji,
            style = MaterialTheme.typography.displaySmall.copy(
                // A picture, not text: the font-size setting must not burst its tile.
                fontSize = with(LocalDensity.current) { glyphSize.toSp() },
            ),
            modifier = modifier,
        )
    }
}
