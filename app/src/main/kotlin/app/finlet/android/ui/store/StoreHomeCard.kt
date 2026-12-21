package app.finlet.android.ui.store

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.posterImageUrl
import app.finlet.android.ui.restorableFocus
import app.finlet.android.ui.UiMemory
import app.finlet.android.ui.home.HomeFocus
import app.finlet.core.jellyfin.MediaItem
import coil.compose.AsyncImage

/** How many covers stand on the card's shelf. */
private const val COVERS = 6

/** Covers for the card's shelf, from what Home already shows this profile. */
internal fun storeCardCovers(shelves: List<List<MediaItem>>): List<MediaItem> =
    shelves.asSequence().flatten()
        .filter { it.imageTags?.get("Primary") != null && (it.primaryImageAspectRatio ?: 0.67) < 0.9 }
        .distinctBy { it.id }
        .take(COVERS)
        .toList()

/** Home's way into the Video Store: a lit shelf of this profile's own covers. */
@Composable
internal fun StoreHomeCard(covers: List<MediaItem>, memory: UiMemory, onOpen: () -> Unit) {
    Card(
        onClick = onOpen,
        scale = CardDefaults.scale(focusedScale = 1.02f),
        shape = CardDefaults.shape(RoundedCornerShape(18.dp)),
        colors = CardDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.Transparent),
        modifier = Modifier
            .padding(start = Dimens.SafeHorizontal, end = Dimens.SafeHorizontal, top = 24.dp)
            .fillMaxWidth()
            .height(132.dp)
            .restorableFocus(memory.homeFocus, HomeFocus.STORE)
            .semantics(mergeDescendants = true) { contentDescription = "Video Store. Walk the aisles of your own little shop" },
    ) {
        Row(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(listOf(Color(0xFF241528), Color(0xFF33203A), Color(0xFF2A1A2E))),
                )
                .drawBehind {
                    // The lamp over the shelf.
                    drawRect(
                        Brush.radialGradient(
                            listOf(Color(0x80FFC46B), Color.Transparent),
                            center = Offset(size.width - 215.dp.toPx(), -12.dp.toPx()),
                            radius = 300.dp.toPx(),
                        ),
                    )
                }
                .clearAndSetSemantics { },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier.weight(1f).padding(start = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StoreLightbox("Video Store")
                Text(
                    "Walk the aisles of your own little shop",
                    style = MaterialTheme.typography.bodyLarge,
                    color = StoreInk.Cream,
                )
            }
            CoverShelf(covers)
        }
    }
}

@Composable
private fun CoverShelf(covers: List<MediaItem>) {
    Box(
        Modifier
            .width(430.dp)
            .fillMaxHeight()
            .drawBehind {
                val top = size.height - 22.dp.toPx()
                val end = size.width - 24.dp.toPx()
                drawRoundRect(
                    Brush.verticalGradient(listOf(Color(0xFFD9AE74), Color(0xFF8A6236)), startY = top, endY = top + 9.dp.toPx()),
                    topLeft = Offset(0f, top),
                    size = Size(end, 9.dp.toPx()),
                    cornerRadius = CornerRadius(2.dp.toPx()),
                )
                drawRect(
                    Brush.verticalGradient(listOf(Color(0x80000000), Color.Transparent), startY = top + 9.dp.toPx(), endY = top + 18.dp.toPx()),
                    topLeft = Offset(0f, top + 9.dp.toPx()),
                    size = Size(end, 9.dp.toPx()),
                )
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Row(
            Modifier.padding(bottom = 22.dp, end = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            for (item in covers) {
                AsyncImage(
                    model = posterImageUrl(item),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .width(58.dp)
                        .height(86.dp)
                        .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp, bottomEnd = 1.dp, bottomStart = 1.dp))
                        .background(Color(0xFF5A4660)),
                )
            }
        }
    }
}
