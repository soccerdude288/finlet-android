package app.finlet.android.ui

import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.android.AppGraph
import app.finlet.android.PlayerChrome
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.TrickplayInfo
import app.finlet.core.playback.ChapterMarker
import app.finlet.core.playback.Chapters
import app.finlet.core.playback.TimeText
import app.finlet.core.playback.Trickplay
import app.finlet.core.playback.TrickplayFetchGate
import app.finlet.core.playback.TrickplayTile
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.Date
import coil.size.Size as CoilSize

/** Title, seek bar and transport row. Draws state; every key decision is [PlayerKeyMachine]'s. */
@Composable
internal fun PlayerControls(
    item: MediaItem,
    player: Player,
    fallbackDurationSec: Double,
    showsPause: Boolean,
    chapters: List<ChapterMarker>,
    trickplay: TrickplayInfo?,
    mediaSourceId: String?,
    firstFrameSeen: Boolean,
    hasTrackOptions: Boolean,
    hasNextEpisode: Boolean,
    hasEpisodes: Boolean,
    focus: Map<ControlsFocus, FocusRequester>,
    /** The position being scrubbed to, not yet sought. */
    scrubSeconds: Double?,
    onSeekFocus: (Boolean) -> Unit,
    onTransportFocus: (Boolean) -> Unit,
    onTogglePlay: () -> Unit,
    onSkip: (Double) -> Unit,
    onNextEpisode: () -> Unit,
    onEpisodes: () -> Unit,
    onChapters: () -> Unit,
    onOptions: () -> Unit,
) {
    val context = LocalContext.current
    var positionSec by remember(player) { mutableDoubleStateOf(player.currentPosition / 1000.0) }
    var durationSec by remember(player) { mutableDoubleStateOf(fallbackDurationSec) }
    var rate by remember(player) { mutableDoubleStateOf(1.0) }
    // Paused, only the clock moves, and "Ends at" with it.
    var clockTick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player) {
        while (isActive) {
            positionSec = player.currentPosition / 1000.0
            durationSec = player.duration.takeIf { it > 0 }?.let { it / 1000.0 } ?: fallbackDurationSec
            rate = player.playbackParameters.speed.toDouble()
            clockTick = System.currentTimeMillis() / 5_000
            delay(250)
        }
    }
    // Focus callbacks do not fire for controls that leave the tree.
    DisposableEffect(Unit) {
        onDispose {
            onSeekFocus(false)
            onTransportFocus(false)
        }
    }

    val shownSec = scrubSeconds ?: positionSec
    val progress = if (durationSec > 0) (shownSec / durationSec).toFloat().coerceIn(0f, 1f) else 0f

    Box(Modifier.fillMaxSize()) {
        // Top: title.
        Column(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent)))
                .padding(horizontal = Dimens.SafeHorizontal, vertical = 28.dp),
        ) {
            val line = PlayerChrome.episodeLine(item)
            if (line.isNotEmpty()) {
                Text(line, style = MaterialTheme.typography.titleSmall, color = Color.White.copy(alpha = 0.8f))
            }
            Text(item.name, style = MaterialTheme.typography.headlineSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        // Bottom: scrubber and transport.
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
                .padding(horizontal = Dimens.SafeHorizontal, vertical = Dimens.SafeVertical),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val seekInteraction = remember { MutableInteractionSource() }
            val seekFocused by seekInteraction.collectIsFocusedAsState()
            BoxWithConstraints(
                Modifier
                    .fillMaxWidth()
                    .height(if (seekFocused) 28.dp else 20.dp)
                    .focusRequester(focus.getValue(ControlsFocus.SEEK))
                    .onFocusChanged { onSeekFocus(it.isFocused) }
                    .focusable(interactionSource = seekInteraction)
                    .semantics { contentDescription = "Seek bar, ${TimeText.compact(shownSec)} of ${TimeText.compact(durationSec)}" },
                contentAlignment = Alignment.CenterStart,
            ) {
                val barHeight = if (seekFocused) 8.dp else 4.dp
                Box(
                    Modifier.fillMaxWidth().height(barHeight).clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = 0.3f)),
                ) {
                    Box(Modifier.fillMaxWidth(progress).height(barHeight).background(MaterialTheme.colorScheme.primary))
                }
                Chapters.tickMarkers(chapters, durationSec).forEach { marker ->
                    val frac = (marker.startSeconds / durationSec).toFloat().coerceIn(0f, 1f)
                    Box(
                        Modifier
                            .offset(x = maxWidth * frac)
                            .size(width = 2.dp, height = barHeight + 4.dp)
                            .background(Color.White.copy(alpha = 0.8f)),
                    )
                }
                if (seekFocused) {
                    Box(
                        Modifier
                            .offset(x = maxWidth * progress - 8.dp)
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(Color.White),
                    )
                }
                TrickplayPreview(
                    item = item,
                    info = trickplay,
                    mediaSourceId = mediaSourceId,
                    seconds = scrubSeconds.takeIf { TrickplayFetchGate.mayFetch(firstFrameSeen) },
                ) { aspect ->
                    val thumbHeight = TrickplayThumbWidth * aspect
                    Modifier
                        .offset(
                            x = (maxWidth * progress - TrickplayThumbWidth / 2).coerceIn(0.dp, maxWidth - TrickplayThumbWidth),
                            // requiredSize centres the thumbnail on the short seek bar; lift it clear.
                            y = -(thumbHeight / 2 + 30.dp),
                        )
                        .requiredSize(TrickplayThumbWidth, thumbHeight)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(TimeText.compact(shownSec), style = MaterialTheme.typography.labelLarge, color = Color.White)
                Chapters.current(at = shownSec, markers = chapters)?.let {
                    Text("  ·  ${it.name}", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.7f))
                }
                Spacer(Modifier.weight(1f))
                val remaining = (durationSec - shownSec).coerceAtLeast(0.0)
                val endsAt = remember(clockTick, remaining, rate) {
                    TimeText.endsAtMillis(System.currentTimeMillis(), remaining, rate)
                        ?.let { android.text.format.DateFormat.getTimeFormat(context).format(Date(it)) }
                }
                Text(
                    "-" + TimeText.compact(remaining) + (endsAt?.let { "  ·  Ends at $it" } ?: ""),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White.copy(alpha = 0.8f),
                )
            }
            Row(
                Modifier.fillMaxWidth().onFocusChanged { onTransportFocus(it.hasFocus) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Spacer(Modifier.weight(1f))
                TransportButton(FinletIcons.Replay10, "Back 10 seconds") { onSkip(-10.0) }
                TransportButton(
                    icon = if (showsPause) FinletIcons.Pause else Icons.Filled.PlayArrow,
                    label = if (showsPause) "Pause" else "Play",
                    large = true,
                    modifier = Modifier.focusRequester(focus.getValue(ControlsFocus.PLAY)),
                    onClick = onTogglePlay,
                )
                TransportButton(FinletIcons.Forward10, "Forward 10 seconds") { onSkip(10.0) }
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End),
                ) {
                    if (hasNextEpisode) {
                        TransportButton(SkipNextIcon, "Next episode", onClick = onNextEpisode)
                    }
                    if (hasEpisodes) {
                        TransportButton(
                            FinletIcons.VideoLibrary,
                            "Episodes",
                            Modifier.focusRequester(focus.getValue(ControlsFocus.EPISODES)),
                            onClick = onEpisodes,
                        )
                    }
                    if (chapters.isNotEmpty()) {
                        TransportButton(
                            Icons.AutoMirrored.Filled.List,
                            "Chapters",
                            Modifier.focusRequester(focus.getValue(ControlsFocus.CHAPTERS)),
                            onClick = onChapters,
                        )
                    }
                    TransportButton(
                        if (hasTrackOptions) FinletIcons.ClosedCaption else FinletIcons.Tune,
                        if (hasTrackOptions) "Subtitles, audio and more" else "Playback options",
                        Modifier.focusRequester(focus.getValue(ControlsFocus.OPTIONS)),
                        onClick = onOptions,
                    )
                }
            }
        }
    }
}

/** Scrub preview width: about a third of the 960dp TV canvas. */
private val TrickplayThumbWidth = 320.dp

/** The server's still for the scrubbed position. Draws nothing without one. */
@Composable
private fun TrickplayPreview(
    item: MediaItem,
    info: TrickplayInfo?,
    mediaSourceId: String?,
    seconds: Double?,
    place: (aspect: Float) -> Modifier,
) {
    val context = LocalContext.current
    val tile: TrickplayTile? = if (info != null && seconds != null) Trickplay.tile(seconds, info) else null
    val url = if (info != null && tile != null) {
        AppGraph.client.trickplayUrl(item.id, info.width, tile.sheetIndex, mediaSourceId)
    } else {
        null
    }
    // The URL is a whole tile sheet (typically 10×10 thumbnails), so decode it
    // once at full size and crop the current tile out of it when drawing.
    val sheet by produceState<ImageBitmap?>(null, url) {
        if (url == null) {
            value = null
            return@produceState
        }
        val request = ImageRequest.Builder(context).data(url).size(CoilSize.ORIGINAL).build()
        val drawable = (AppGraph.imageLoader.execute(request) as? SuccessResult)?.drawable
        value = (drawable as? BitmapDrawable)?.bitmap?.asImageBitmap()
    }
    val bitmap = sheet
    if (bitmap == null || tile == null || info == null) return
    Canvas(
        place(info.height.toFloat() / info.width)
            .clip(RoundedCornerShape(8.dp))
            .border(2.dp, Color.White, RoundedCornerShape(8.dp)),
    ) {
        // The server may scale the sheet; map the manifest's pixel grid onto the real bitmap.
        val scale = bitmap.width.toFloat() / (info.width * info.tileWidth)
        drawImage(
            image = bitmap,
            srcOffset = IntOffset((tile.rect.x * scale).toInt(), (tile.rect.y * scale).toInt()),
            srcSize = IntSize((tile.rect.width * scale).toInt(), (tile.rect.height * scale).toInt()),
            dstSize = IntSize(size.width.toInt(), size.height.toInt()),
            filterQuality = FilterQuality.Medium,
        )
    }
}

@Composable
private fun TransportButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    large: Boolean = false,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = modifier
            .size(if (large) 64.dp else 48.dp)
            .semantics { contentDescription = label },
        colors = IconButtonDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.12f),
            contentColor = Color.White,
        ),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(if (large) 36.dp else 26.dp))
    }
}

/** Material "skip next"; the core icon set doesn't carry it. */
private val SkipNextIcon: ImageVector by lazy {
    ImageVector.Builder("SkipNext", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            moveTo(6f, 18f)
            lineTo(14.5f, 12f)
            lineTo(6f, 6f)
            close()
            moveTo(16f, 6f)
            verticalLineTo(18f)
            horizontalLineTo(18f)
            verticalLineTo(6f)
            close()
        }
    }.build()
}
