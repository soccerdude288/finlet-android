package app.finlet.android.ui.livetv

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import app.finlet.android.AppGraph
import app.finlet.android.ui.Artwork
import app.finlet.android.ui.DialogPanel
import app.finlet.android.ui.FocusMemory
import app.finlet.core.livetv.LiveTvChannel
import app.finlet.core.livetv.LiveTvFormat
import app.finlet.core.livetv.LiveTvGuideCursor
import app.finlet.core.livetv.LiveTvProgram
import coil.compose.AsyncImage
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

internal enum class LiveTvMode(val label: String) { GUIDE("Guide"), CHANNELS("Channels") }

/** The tab's place, kept while the player covers it. */
@Stable
class LiveTvMemory {
    internal var mode by mutableStateOf(LiveTvMode.GUIDE)
    internal var cursor by mutableStateOf<LiveTvGuideCursor?>(null)
    internal val channelList = LazyListState()
    internal val channelFocus = FocusMemory()

    fun reset() {
        mode = LiveTvMode.GUIDE
        cursor = null
        channelFocus.forget()
    }
}

/** The time now, refreshed every half minute: progress bars and the now line. */
@Composable
internal fun rememberNow(): State<Instant> = produceState(Instant.now()) {
    while (true) {
        delay(30_000)
        value = Instant.now()
    }
}

/** Clock times in the device's own 12/24-hour format. */
@Composable
internal fun rememberClockTime(): (Instant) -> String {
    val context = LocalContext.current
    return remember(context) {
        val format = android.text.format.DateFormat.getTimeFormat(context)
        val time: (Instant) -> String = { format.format(Date(it.toEpochMilli())) }
        time
    }
}

/**
 * OK as one whole press. Acting on key-down would move focus before the
 * key-up, which would then click whatever took it.
 */
internal class ConfirmKey(private val onConfirm: () -> Unit) {
    private var armed = false

    fun handle(event: KeyEvent): Boolean {
        if (event.key != Key.DirectionCenter && event.key != Key.Enter && event.key != Key.NumPadEnter) return false
        when (event.type) {
            KeyEventType.KeyDown -> armed = true
            KeyEventType.KeyUp -> if (armed) {
                armed = false
                onConfirm()
            }
        }
        return true
    }
}

/** Keeps asking for focus while the target is still being laid out. */
internal suspend fun FocusRequester.requestWhenReady() {
    repeat(20) {
        if (runCatching { requestFocus() }.getOrDefault(false)) return
        delay(40)
    }
}

/** A channel's logo, or its number where the server has no logo. */
@Composable
internal fun ChannelLogo(channel: LiveTvChannel, width: Dp, height: Dp) {
    val url = AppGraph.liveTv.api.imageUrl(channel.id, channel.imageTag, maxWidth = 240)
    Box(
        // Decoration: every place that draws it names the channel too.
        Modifier.size(width, height).clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        if (url != null) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                channel.number ?: channel.name.take(4),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun LiveTvBadge(text: String) {
    val live = text == "Live"
    Text(
        text.uppercase(Locale.ROOT),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = if (live) Color.White else MaterialTheme.colorScheme.onPrimary,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (live) LiveRed else MaterialTheme.colorScheme.primary)
            .padding(horizontal = 5.dp),
    )
}

internal val LiveRed = Color(0xFFD93025)

@Composable
internal fun ProgramProgress(fraction: Double, modifier: Modifier = Modifier, track: Color = Color.White.copy(alpha = 0.25f)) {
    Box(modifier.height(3.dp).clip(RoundedCornerShape(50)).background(track)) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.toFloat().coerceIn(0f, 1f))
                .background(LiveRed)
        )
    }
}

/** A later programme's details. Nothing here records: that would write to the server. */
@Composable
internal fun ProgramDetailsDialog(
    channel: LiveTvChannel,
    program: LiveTvProgram,
    now: Instant,
    onWatch: () -> Unit,
    onDismiss: () -> Unit,
) {
    val watch = remember { FocusRequester() }
    val time = rememberClockTime()
    DialogPanel(onDismissRequest = onDismiss, initialFocus = watch, width = 720.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            val image = AppGraph.liveTv.api.imageUrl(program.id, program.imageTag, maxWidth = 560)
            Box(
                Modifier
                    .size(256.dp, 144.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center,
            ) {
                if (image != null) {
                    Artwork(url = image, blurHash = null, modifier = Modifier.fillMaxSize())
                } else {
                    ChannelLogo(channel, 120.dp, 80.dp)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(program.name, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                program.episodeTitle?.takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    LiveTvFormat.whenLine(program, channel, now, ZoneId.systemDefault(), Locale.getDefault(), time),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    program.badge?.let { LiveTvBadge(it) }
                    val tags = listOfNotNull("Repeat".takeIf { program.isRepeat }) + program.genres.take(3)
                    if (tags.isNotEmpty()) {
                        Text(
                            tags.joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                program.overview?.takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 6, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onWatch, modifier = Modifier.focusRequester(watch)) { Text("Watch ${channel.name} now") }
            OutlinedButton(onClick = onDismiss) { Text("Close") }
        }
    }
}
