package app.finlet.android.ui.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.android.ui.Dimens
import app.finlet.core.livetv.LiveTvChannel
import app.finlet.core.livetv.LiveTvFormat
import app.finlet.core.livetv.LiveTvGuideCell
import app.finlet.core.livetv.LiveTvGuideCursor
import app.finlet.core.livetv.LiveTvGuideGrid
import app.finlet.core.livetv.LiveTvGuideLayout
import app.finlet.core.livetv.LiveTvGuideMove
import app.finlet.core.livetv.LiveTvGuideNavigator
import app.finlet.core.livetv.LiveTvGuideState
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

private val RowHeight = 60.dp
private val ChannelColumnWidth = 150.dp
private val HeaderHeight = 32.dp

/** Half an hour is 168 dp, so about two hours fit. */
private const val DpPerMinute = 5.6f

private fun widthOf(duration: Duration): Dp = (duration.seconds / 60f * DpPerMinute).dp

/**
 * Channels × time. The grid is one focus target with its own cursor rather
 * than a focusable per programme: cells are clipped, long and often off
 * screen, which is what focus search handles worst, and 137 rows of them
 * are too much for the Chromecast. The channel column and the time header
 * stay put; the rows scroll in half hours.
 */
@Composable
internal fun LiveTvGuideGrid(
    guide: LiveTvGuideState,
    now: Instant,
    memory: LiveTvMemory,
    gridFocus: FocusRequester,
    onSelect: (LiveTvChannel, LiveTvGuideCell) -> Unit,
    onFocusedThrough: (Instant) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val span = Duration.ofSeconds(
            ((maxWidth - Dimens.SafeHorizontal - ChannelColumnWidth).value / DpPerMinute * 60).toLong()
        )
        val channelIds = remember(guide.channels) { guide.channels.map { it.id } }
        val grid = LiveTvGuideGrid(channelIds, guide.windowStart, guide.windowEnd, now, span, guide::cells)
        val cursor = LiveTvGuideNavigator.settle(memory.cursor, grid) ?: return@BoxWithConstraints
        val cell = LiveTvGuideNavigator.cell(cursor, grid)
        val row = channelIds.indexOf(cursor.channelId)
        val channel = guide.channels[row]
        val time = rememberClockTime()
        var focused by remember { mutableStateOf(false) }

        // Key handlers live across recompositions; they must see today's guide.
        val latestGrid by rememberUpdatedState(grid)
        val latestCursor by rememberUpdatedState(cursor)
        val latestSelect by rememberUpdatedState(onSelect)
        val latestThrough by rememberUpdatedState(onFocusedThrough)
        val latestChannels by rememberUpdatedState(guide.channels)
        val select = {
            val on = latestCursor
            val target = latestChannels.firstOrNull { it.id == on.channelId }
            val targetCell = LiveTvGuideNavigator.cell(on, latestGrid)
            if (target != null && targetCell != null) latestSelect(target, targetCell)
        }
        val confirm = remember { ConfirmKey { select() } }

        fun move(direction: LiveTvGuideMove): Boolean {
            val next = LiveTvGuideNavigator.move(latestCursor, direction, latestGrid) ?: return false
            memory.cursor = next
            LiveTvGuideNavigator.cell(next, latestGrid)?.let { latestThrough(maxOf(it.end, next.viewStart + span)) }
            return true
        }

        val listState = rememberLazyListState(initialFirstVisibleItemIndex = (row - 2).coerceAtLeast(0))
        // The focused row sits third, so what is coming shows below it.
        LaunchedEffect(row) { listState.animateScrollToItem((row - 2).coerceAtLeast(0)) }

        Column(Modifier.fillMaxSize()) {
            TimeHeader(cursor.viewStart, span, guide.windowEnd, now, time)
            Box(
                Modifier
                    .fillMaxSize()
                    .focusRequester(gridFocus)
                    .onFocusChanged { focused = it.isFocused }
                    .onKeyEvent { event ->
                        if (confirm.handle(event)) return@onKeyEvent true
                        val direction = when (event.key) {
                            Key.DirectionUp -> LiveTvGuideMove.UP
                            Key.DirectionDown -> LiveTvGuideMove.DOWN
                            Key.DirectionLeft -> LiveTvGuideMove.LEFT
                            Key.DirectionRight -> LiveTvGuideMove.RIGHT
                            else -> return@onKeyEvent false
                        }
                        event.type == KeyEventType.KeyDown && move(direction)
                    }
                    .semantics {
                        contentDescription = announcement(channel, cell, now, time)
                        liveRegion = LiveRegionMode.Polite
                        onClick { select(); true }
                    }
                    .focusable(),
            ) {
                LazyColumn(
                    state = listState,
                    userScrollEnabled = false,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = Dimens.SafeVertical),
                ) {
                    items(guide.channels, key = { it.id }) { item ->
                        GuideRow(
                            channel = item,
                            cells = remember(guide.programs(item.id), guide.windowStart, guide.windowEnd) { guide.cells(item.id) },
                            viewStart = cursor.viewStart,
                            span = span,
                            now = now,
                            selectedCellId = cell?.id?.takeIf { focused && item.id == cursor.channelId },
                            time = time,
                        )
                    }
                }
                NowLine(cursor.viewStart, span, now)
            }
        }
    }
}

private fun announcement(channel: LiveTvChannel, cell: LiveTvGuideCell?, now: Instant, time: (Instant) -> String): String {
    val program = cell?.program
    return listOfNotNull(
        LiveTvFormat.channelLine(channel),
        program?.name ?: "No listing",
        when {
            program == null -> null
            program.isAiring(now) -> "On now"
            else -> LiveTvFormat.timeRange(program, time)
        },
    ).joinToString(", ")
}

@Composable
private fun TimeHeader(viewStart: Instant, span: Duration, end: Instant, now: Instant, time: (Instant) -> String) {
    Row(
        Modifier.fillMaxWidth().height(HeaderHeight).padding(start = Dimens.SafeHorizontal),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            LiveTvFormat.day(viewStart, now, ZoneId.systemDefault(), Locale.getDefault()),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.width(ChannelColumnWidth),
        )
        Box(Modifier.fillMaxSize().clipToBounds()) {
            LiveTvGuideLayout.ticks(viewStart, minOf(end, viewStart + span)).forEach { tick ->
                Text(
                    time(tick),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset(x = widthOf(Duration.between(viewStart, tick)) + 10.dp),
                )
            }
            if (now >= viewStart && now < viewStart + span) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .offset(x = widthOf(Duration.between(viewStart, now)) - 4.dp)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(LiveRed)
                )
            }
        }
    }
}

@Composable
private fun NowLine(viewStart: Instant, span: Duration, now: Instant) {
    if (now < viewStart || now >= viewStart + span) return
    Box(
        Modifier
            .offset(x = Dimens.SafeHorizontal + ChannelColumnWidth + widthOf(Duration.between(viewStart, now)) - 1.dp)
            .width(2.dp)
            .fillMaxHeight()
            .background(LiveRed)
    )
}

@Composable
private fun GuideRow(
    channel: LiveTvChannel,
    cells: List<LiveTvGuideCell>,
    viewStart: Instant,
    span: Duration,
    now: Instant,
    selectedCellId: String?,
    time: (Instant) -> String,
) {
    Row(Modifier.fillMaxWidth().height(RowHeight).padding(start = Dimens.SafeHorizontal)) {
        Row(
            Modifier.width(ChannelColumnWidth).fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ChannelLogo(channel, 52.dp, 36.dp)
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(channel.number.orEmpty(), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                    if (channel.isFavorite) {
                        Icon(Icons.Filled.Star, contentDescription = "Favorite", tint = Color(0xFFFDD663), modifier = Modifier.size(12.dp))
                    }
                }
                Text(
                    channel.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(Modifier.fillMaxSize().clipToBounds()) {
            val viewEnd = viewStart + span
            cells.forEach { cell ->
                if (cell.end <= viewStart || cell.start >= viewEnd) return@forEach
                // Drawn from the left edge, so a long programme's title stays in view.
                val from = maxOf(cell.start, viewStart)
                GuideCell(
                    cell = cell,
                    startsEarlier = cell.program?.let { it.start < from } == true,
                    airing = cell.contains(now),
                    selected = cell.id == selectedCellId,
                    now = now,
                    time = time,
                    modifier = Modifier
                        .offset(x = widthOf(Duration.between(viewStart, from)))
                        .width(widthOf(Duration.between(from, cell.end)))
                        .fillMaxHeight()
                        .padding(2.dp),
                )
            }
        }
    }
}

@Composable
private fun GuideCell(
    cell: LiveTvGuideCell,
    startsEarlier: Boolean,
    airing: Boolean,
    selected: Boolean,
    now: Instant,
    time: (Instant) -> String,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val background = when {
        selected -> colors.inverseSurface
        airing -> colors.surfaceVariant
        else -> colors.surfaceVariant.copy(alpha = 0.5f)
    }
    val text = if (selected) colors.inverseOnSurface else colors.onSurface
    val program = cell.program
    Column(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (startsEarlier) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = null,
                    tint = text,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                program?.name ?: "No listing",
                style = MaterialTheme.typography.labelLarge,
                color = if (program == null) text.copy(alpha = 0.6f) else text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            program?.badge?.let { LiveTvBadge(it) }
        }
        if (program != null) {
            Text(
                if (airing) LiveTvFormat.remaining(program, now) else LiveTvFormat.timeRange(program, time),
                style = MaterialTheme.typography.labelSmall,
                color = text.copy(alpha = 0.7f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (airing) {
                ProgramProgress(program.progress(now), Modifier.width(120.dp), track = text.copy(alpha = 0.25f))
            }
        }
    }
}
