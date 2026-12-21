package app.finlet.android.ui.detail

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.android.AppGraph
import app.finlet.android.DetailData
import app.finlet.android.ui.Artwork
import app.finlet.android.ui.LogoArt
import app.finlet.android.ui.rememberSavedArt
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.DetailLogic
import app.finlet.core.playback.ResumeState
import coil.compose.AsyncImage
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.delay

/**
 * Text stays left of this, on the part of the art that is faded to at least
 * 85 % of the page colour.
 */
internal val HeroTextWidth = 456.dp

/**
 * The art, in the top right: 3/4 of the width, so it is drawn at 1440 px on a
 * 1080p UI. A series' is shorter, so its episodes sit on the plain page.
 */
@Composable
internal fun HeroBackdrop(url: Any?, blurHash: String?, isSeries: Boolean, modifier: Modifier = Modifier) {
    val surface = MaterialTheme.colorScheme.surface
    val scrims = remember(surface) {
        Brush.horizontalGradient(
            0f to surface,
            0.38f to surface.copy(alpha = 0.86f),
            0.62f to surface.copy(alpha = 0.3f),
            0.85f to Color.Transparent,
        ) to Brush.verticalGradient(
            0.3f to Color.Transparent,
            0.72f to surface.copy(alpha = 0.72f),
            1f to surface,
        )
    }
    Box(modifier.fillMaxWidth(0.75f).fillMaxHeight(if (isSeries) 0.6f else 0.82f)) {
        Artwork(url = url, blurHash = blurHash, modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(scrims.first).background(scrims.second))
    }
}

/** Logo or name, tagline, the fact line, scores and "Ends at". */
@Composable
internal fun HeroTitle(item: MediaItem, data: DetailData, resume: ResumeState?, offline: Boolean) {
    val savedLogo = rememberSavedArt(item, LogoArt)
    val logoUrl: Any? = savedLogo ?: remember(item, offline) {
        item.logoImageSource?.takeUnless { offline }
            ?.let { AppGraph.client.imageUrl(it.itemId, ImageKind.LOGO, it.tag, 720) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (item.type == JellyfinItemType.EPISODE) {
            // The series' logo over the episode's own name.
            item.seriesName?.takeIf { it.isNotEmpty() }?.let {
                LogoTitle(logoUrl, it, 56.dp, MaterialTheme.typography.titleMedium, isHeading = false)
            }
            Text(
                item.name,
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
        } else {
            LogoTitle(
                logoUrl, item.name, if (item.isSeries) 72.dp else 96.dp,
                MaterialTheme.typography.displaySmall, isHeading = true,
            )
        }
        item.tagline?.let {
            Text(
                it,
                style = MaterialTheme.typography.titleSmall.copy(fontStyle = FontStyle.Italic),
                maxLines = if (item.isSeries) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FactLine(item, data)
        ScoreLine(item, resume)
    }
}

/**
 * Logo art in place of the title. The slot keeps its height while the logo
 * loads, so the page doesn't jump; a failed load falls back to the text.
 */
@Composable
private fun LogoTitle(url: Any?, title: String, height: Dp, style: TextStyle, isHeading: Boolean) {
    var failed by remember(url) { mutableStateOf(false) }
    val heading = if (isHeading) Modifier.semantics { heading() } else Modifier
    if (url == null || failed) {
        Text(title, style = style, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = heading)
    } else {
        AsyncImage(
            model = url,
            contentDescription = title,
            contentScale = ContentScale.Fit,
            alignment = Alignment.CenterStart,
            onError = { failed = true },
            modifier = heading.height(height).widthIn(max = 360.dp).fillMaxWidth(),
        )
    }
}

@Composable
private fun FactLine(item: MediaItem, data: DetailData) {
    val parts = DetailLogic.factParts(item, data.episodes.size, data.members.size)
    if (parts.isEmpty() && item.officialRating.isNullOrEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        item.officialRating?.takeIf { it.isNotEmpty() }?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .border(1.dp, MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
        Text(
            parts.joinToString("  ·  "),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ScoreLine(item: MediaItem, resume: ResumeState?) {
    val score = DetailLogic.communityScore(item)
    val critics = DetailLogic.criticScore(item)
    val hasEnd = !item.isGroup && (item.runTimeTicks ?: 0) > 0
    if (score == null && critics == null && !hasEnd) return
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        score?.let { Fact("★ $it", "Community score $it") }
        critics?.let { Fact("$it critics", "Critics $it") }
        if (hasEnd) EndsAt(item, resume)
    }
}

@Composable
private fun Fact(text: String, spoken: String = text) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier.semantics { contentDescription = spoken },
    )
}

/** Ticks once a minute, on the minute, and recomposes only itself. */
@Composable
private fun EndsAt(item: MediaItem, resume: ResumeState?) {
    val context = LocalContext.current
    val now by produceState(Instant.now()) {
        while (true) {
            delay(60_000L - System.currentTimeMillis() % 60_000L)
            value = Instant.now()
        }
    }
    val end = DetailLogic.endsAt(item, resume, now) ?: return
    Fact("Ends at " + DateFormat.getTimeFormat(context).format(Date(end.toEpochMilli())))
}
