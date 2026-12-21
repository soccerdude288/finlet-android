package app.finlet.android.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.StandardCardContainer
import androidx.tv.material3.Text
import app.finlet.android.Announcer
import app.finlet.android.SpokenCopy
import app.finlet.android.ui.Artwork
import app.finlet.android.ui.PosterArt
import app.finlet.android.ui.PosterCardCaption
import app.finlet.android.ui.SaveBadge
import app.finlet.android.ui.WatchedBadge
import app.finlet.android.ui.WideMediaCard
import app.finlet.android.ui.landscapeImageUrl
import app.finlet.android.ui.posterCardAnnouncement
import app.finlet.android.ui.posterImageUrl
import app.finlet.android.ui.rememberSavedArt
import app.finlet.android.ui.saveMarkOf
import app.finlet.android.ui.wideArt
import app.finlet.core.jellyfin.MediaItem

/** Larger 2:3 kid poster (~1.3x grown-up width, matching FinletTV 300pt vs 240pt) with a 1-line title. */
@Composable
internal fun KidSearchPosterCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    /** Results say what was watched; the suggestions don't. */
    watched: Boolean = false,
    dimmed: Boolean = false,
) {
    val width = 160.dp
    val save = saveMarkOf(item.id)
    val state = posterCardAnnouncement(item.name, watched, null, dimmed, save = save).state
    StandardCardContainer(
        modifier = modifier.width(width).then(if (dimmed) Modifier.alpha(0.45f) else Modifier),
        imageCard = { interactionSource ->
            Card(
                onClick = {
                    if (dimmed) Announcer.say(SpokenCopy.NEEDS_INTERNET)
                    onClick()
                },
                onLongClick = onLongClick,
                interactionSource = interactionSource,
                modifier = Modifier
                    .width(width)
                    .height(width * 1.5f)
                    .semantics(mergeDescendants = true) {
                        contentDescription = item.name
                        state?.let { stateDescription = it }
                    },
            ) {
                Box(Modifier.fillMaxSize()) {
                    Artwork(
                        url = rememberSavedArt(item, PosterArt) ?: posterImageUrl(item, maxWidth = 360),
                        blurHash = item.primaryBlurHash,
                        fallbackTitle = item.name,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (watched) WatchedBadge()
                    if (save != null) SaveBadge(item.id, save)
                }
            }
        },
        title = {
            Text(
                item.name,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // Clear of the focused card's lift and border.
                modifier = Modifier.fillMaxWidth().padding(top = 17.dp),
            )
        },
    )
}

/** Formats an episode search sub-caption: `"S1, E2 · Episode Name"` or `"Episode Name"`. */
internal fun episodeSearchSubCaption(item: MediaItem): String {
    val season = item.parentIndexNumber
    val episode = item.indexNumber
    return if (season != null && episode != null) {
        "S$season, E$episode \u00b7 ${item.name}"
    } else {
        item.name
    }
}

/** 16:9 episode still card for grown-up Search results. */
@Composable
internal fun EpisodeSearchCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    dimmed: Boolean = false,
) {
    val series = item.seriesName ?: item.name
    val sub = episodeSearchSubCaption(item)
    val caption = PosterCardCaption(
        title = series,
        subText = sub,
    )
    WideMediaCard(
        item = item,
        onClick = onClick,
        onLongClick = onLongClick,
        caption = caption,
        dimmed = dimmed,
        modifier = modifier,
    )
}

/**
 * Circular person card for grown-up Search results (scaled from FinletTV's
 * 200 pt circle to 108 dp on Android TV's 960x540 dp canvas).
 */
@Composable
internal fun PersonSearchCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val photoSize = 108.dp
    Column(
        modifier = modifier.width(120.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(
            onClick = onClick,
            shape = CardDefaults.shape(CircleShape),
            modifier = Modifier
                .size(photoSize)
                .semantics(mergeDescendants = true) { contentDescription = item.name },
        ) {
            Artwork(
                url = posterImageUrl(item, maxWidth = 240),
                blurHash = item.primaryBlurHash,
                fallbackTitle = item.name.take(1).uppercase(),
                modifier = Modifier.fillMaxSize().clip(CircleShape),
            )
        }
        Text(
            item.name,
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            // The card says it.
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
        )
    }
}

/** 16:9 artwork tile with a bold bottom title for kid franchises and genre rows. */
@Composable
internal fun KidSearchTileCard(
    title: String,
    artwork: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val width = 232.dp
    val height = 130.dp
    Card(
        onClick = onClick,
        modifier = modifier
            .width(width)
            .height(height)
            .semantics(mergeDescendants = true) { contentDescription = title },
    ) {
        Box(Modifier.fillMaxSize()) {
            Artwork(
                url = rememberSavedArt(artwork, wideArt(artwork)) ?: landscapeImageUrl(artwork, maxWidth = 480),
                blurHash = artwork.backdropBlurHash ?: artwork.primaryBlurHash,
                fallbackTitle = title,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.35f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.78f),
                        ),
                    ),
            )
            Text(
                title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            )
        }
    }
}
