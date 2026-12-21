package app.finlet.android.ui.livetv

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.FilterChip
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.finlet.android.AppGraph
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.MessageState
import app.finlet.android.ui.restorableFocus
import app.finlet.core.livetv.LiveTvChannel
import app.finlet.core.livetv.LiveTvFormat
import app.finlet.core.livetv.LiveTvGuideState
import app.finlet.core.livetv.LiveTvProgram
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * The Live TV tab: the time grid, or a channel list with what's on and next.
 * OK on something airing tunes it; on a later programme it opens its details.
 *
 * Grown-ups only, by identity. The shell builds this tab only for one, and
 * [allowed] is checked again here so nothing loads if it is reached any other
 * way.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun LiveTvScreen(
    allowed: Boolean,
    sessionKey: String,
    memory: LiveTvMemory,
    /** True when the player or another screen just closed over this one. */
    consumeReturn: () -> Boolean,
    onTune: (LiveTvChannel) -> Unit,
) {
    if (!allowed) {
        Box(Modifier.fillMaxSize())
        return
    }
    val model = AppGraph.liveTv.guide
    // Read whoever it belongs to: the model's key isn't observable, so skipping
    // the read would leave the first visit waiting for the next clock tick.
    val loaded = model.state.collectAsStateWithLifecycle().value
    // Never draw one profile's guide for another, not even for a frame.
    val guide = if (model.sessionKey == sessionKey) loaded else LiveTvGuideState(loading = true)
    val now by rememberNow()
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val gridFocus = remember { FocusRequester() }
    var detail by remember { mutableStateOf<Pair<LiveTvChannel, LiveTvProgram>?>(null) }

    // Also on coming back to the app: the window may have moved on.
    LaunchedEffect(sessionKey, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.load(sessionKey) }
    }
    // Try again keeps its button up while it loads (nothing else here could
    // hold focus), then hands focus to the guide.
    var retrying by remember { mutableStateOf(false) }
    LaunchedEffect(retrying, guide.loading, guide.channels.isEmpty()) {
        if (!retrying || guide.loading) return@LaunchedEffect
        retrying = false
        if (guide.channels.isNotEmpty() && memory.mode == LiveTvMode.GUIDE) gridFocus.requestWhenReady()
        if (guide.channels.isNotEmpty() && memory.mode == LiveTvMode.CHANNELS) memory.channelFocus.restore(guide.channels.first().id)
    }
    LaunchedEffect(Unit) {
        if (!consumeReturn()) return@LaunchedEffect
        if (memory.mode == LiveTvMode.GUIDE) {
            gridFocus.requestWhenReady()
        } else {
            memory.channelFocus.restore(fallback = guide.channels.firstOrNull()?.id)
        }
    }

    val hasChannels = guide.channels.isNotEmpty()
    Column(
        Modifier
            .fillMaxSize()
            // Down from the tab bar goes straight to the guide; Up from its
            // first row reaches the Guide/Channels switch.
            .focusProperties {
                onEnter = {
                    if (requestedFocusDirection == FocusDirection.Down && hasChannels && memory.mode == LiveTvMode.GUIDE) {
                        runCatching { gridFocus.requestFocus() }
                    }
                }
            }
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Dimens.SafeHorizontal),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LiveTvMode.entries.forEach { mode ->
                FilterChip(selected = memory.mode == mode, onClick = { memory.mode = mode }) { Text(mode.label) }
            }
            Spacer(Modifier.weight(1f))
            val clock = rememberClockTime()
            val weekday = now.atZone(ZoneId.systemDefault()).dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
            Text(
                "$weekday ${clock(now)}",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val error = guide.error
        when {
            hasChannels && memory.mode == LiveTvMode.GUIDE -> LiveTvGuideGrid(
                guide = guide,
                now = now,
                memory = memory,
                gridFocus = gridFocus,
                onSelect = { channel, cell ->
                    val program = cell.program
                    if (program != null && program.start > Instant.now()) detail = channel to program else onTune(channel)
                },
                onFocusedThrough = { through ->
                    if (model.needsExtending(through)) scope.launch { model.extend() }
                },
            )
            hasChannels -> ChannelList(guide, now, memory, onTune)
            error != null || retrying -> MessageState(
                title = error ?: "Loading channels…",
                actionLabel = "Try again",
                onAction = {
                    if (!retrying) scope.launch {
                        retrying = true
                        model.load(sessionKey, force = true)
                    }
                },
            )
            guide.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            else -> MessageState(
                "No channels",
                "The server has Live TV set up, but no channels are mapped yet.",
            )
        }
    }

    detail?.let { (channel, program) ->
        ProgramDetailsDialog(
            channel = channel,
            program = program,
            now = now,
            onWatch = {
                detail = null
                onTune(channel)
            },
            onDismiss = { detail = null },
        )
    }
}

@Composable
private fun ChannelList(guide: LiveTvGuideState, now: Instant, memory: LiveTvMemory, onTune: (LiveTvChannel) -> Unit) {
    val time = rememberClockTime()
    LazyColumn(
        state = memory.channelList,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = Dimens.SafeHorizontal, end = Dimens.SafeHorizontal, top = 4.dp, bottom = Dimens.SafeVertical + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(guide.channels, key = { it.id }) { channel ->
            val schedule = guide.nowAndNext(channel.id, now)
            Surface(
                onClick = { onTune(channel) },
                shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
                colors = ClickableSurfaceDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    focusedContainerColor = MaterialTheme.colorScheme.inverseSurface,
                    focusedContentColor = MaterialTheme.colorScheme.inverseOnSurface,
                ),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
                modifier = Modifier
                    .fillMaxWidth()
                    .restorableFocus(memory.channelFocus, channel.id)
                    .semantics {
                        contentDescription =
                            listOfNotNull(channel.number, channel.name, schedule.now?.name).joinToString(", ")
                    },
            ) {
                ChannelRow(channel, schedule.now, schedule.next, now, time)
            }
        }
    }
}

@Composable
private fun ChannelRow(
    channel: LiveTvChannel,
    current: LiveTvProgram?,
    next: LiveTvProgram?,
    now: Instant,
    time: (Instant) -> String,
) {
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ChannelLogo(channel, 72.dp, 46.dp)
        Column(Modifier.width(110.dp)) {
            Text(channel.number.orEmpty(), style = MaterialTheme.typography.titleSmall)
            Text(channel.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (current == null) {
                Text("No listing", style = MaterialTheme.typography.titleSmall)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        current.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    current.badge?.let { LiveTvBadge(it) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ProgramProgress(
                        current.progress(now),
                        Modifier.width(140.dp),
                        track = androidx.tv.material3.LocalContentColor.current.copy(alpha = 0.25f),
                    )
                    Text(LiveTvFormat.remaining(current, now), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Column(Modifier.width(220.dp)) {
            if (next != null) {
                Text("Next · ${time(next.start)}", style = MaterialTheme.typography.labelSmall)
                Text(next.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
