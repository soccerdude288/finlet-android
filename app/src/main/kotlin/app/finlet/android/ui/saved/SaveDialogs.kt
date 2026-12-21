package app.finlet.android.ui.saved

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import app.finlet.android.download.SaveOptions
import app.finlet.android.ui.ActionListItem
import app.finlet.android.ui.DialogPanel
import app.finlet.android.ui.FinletIcons
import app.finlet.android.ui.grid.ignoreHeldSelect
import app.finlet.core.download.DownloadQuality
import app.finlet.core.download.sizeText
import app.finlet.core.playback.ByteFormat
import kotlinx.coroutines.delay

/** Asks before anything is lost, or before a whole show is queued. The safe answer has the focus. */
@Composable
internal fun SaveQuestionDialog(question: SaveQuestion, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val cancel = remember { FocusRequester() }
    DialogPanel(onDismissRequest = onDismiss, initialFocus = cancel) {
        Text(question.title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Text(question.message, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.ignoreHeldSelect(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.focusRequester(cancel)) { Text(question.cancel) }
            Button(onClick = onConfirm) { Text(question.confirm) }
        }
    }
}

internal class SaveMenuRow(val label: String, val icon: ImageVector, val run: () -> Unit)

internal fun SaveChoice.icon(): ImageVector = when (this) {
    SaveChoice.PAUSE -> FinletIcons.Pause
    SaveChoice.TAKE_OVER, SaveChoice.RESUME -> Icons.Filled.PlayArrow
    SaveChoice.TRY_AGAIN -> Icons.Filled.Refresh
    SaveChoice.STOP, SaveChoice.STOP_REST -> Icons.Filled.Close
    SaveChoice.REMOVE -> Icons.Filled.Delete
}

/** What can be done with one save. Opens with the OK that asked for it still held down, maybe. */
@Composable
internal fun SaveMenuDialog(title: String, message: String?, rows: List<SaveMenuRow>, onDismiss: () -> Unit) {
    val first = remember { FocusRequester() }
    DialogPanel(onDismissRequest = onDismiss, initialFocus = first, width = 440.dp) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        message?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Column(Modifier.ignoreHeldSelect()) {
            rows.forEachIndexed { index, row ->
                ActionListItem(
                    onClick = row.run,
                    headlineContent = { Text(row.label) },
                    leadingContent = { Icon(row.icon, contentDescription = null, modifier = Modifier.size(22.dp)) },
                    modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                )
            }
            ActionListItem(
                onClick = onDismiss,
                headlineContent = { Text("Cancel") },
                modifier = if (rows.isEmpty()) Modifier.focusRequester(first) else Modifier,
            )
        }
    }
}

private val ROW_LIFT = 16.dp

/** Past the parent's edges, for a list that clips at its own. */
internal fun Modifier.bleed(horizontal: Dp): Modifier = layout { measurable, constraints ->
    val extra = horizontal.roundToPx()
    val width = constraints.maxWidth + extra * 2
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
}

internal fun DownloadQuality.about(): String = when (this) {
    DownloadQuality.ORIGINAL -> "The same file as on the server"
    DownloadQuality.HIGH -> "Looks great on a big TV"
    DownloadQuality.STANDARD -> "Good picture, smaller file"
    DownloadQuality.LOW -> "Smallest file"
}

/**
 * Which copy to make, what each would take, and which won't fit. Sizes come
 * from the server: until they do, only Cancel can be chosen.
 */
@Composable
internal fun SaveQualityDialog(
    title: String,
    room: Long?,
    options: SaveOptions?,
    preferred: DownloadQuality,
    /** More than one title: what it all adds up to is only a guess. */
    isGroup: Boolean,
    /** "Remove 3 saved episodes", when some are. */
    removeLabel: String?,
    onChoose: (DownloadQuality) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val start = remember { FocusRequester() }
    val cancel = remember { FocusRequester() }
    DialogPanel(onDismissRequest = onDismiss, initialFocus = cancel, width = 520.dp) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        room?.let { Text("This TV has room for ${ByteFormat.string(it)}.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (options == null) {
            Text("Checking the sizes…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val startAt = options.options.indexOfFirst { it.quality == preferred && it.fits }
                .takeIf { it >= 0 } ?: options.options.indexOfFirst { it.fits }
            LaunchedEffect(Unit) {
                if (startAt < 0) return@LaunchedEffect
                repeat(20) {
                    if (runCatching { start.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                    delay(30)
                }
            }
            // Wider than its rows by as much as a focused one grows, so none is cut off.
            LazyColumn(
                Modifier.ignoreHeldSelect().bleed(ROW_LIFT).heightIn(max = 300.dp),
                contentPadding = PaddingValues(horizontal = ROW_LIFT, vertical = 4.dp),
            ) {
                itemsIndexed(options.options, key = { _, it -> it.quality }) { index, option ->
                    ActionListItem(
                        enabled = option.fits,
                        onClick = { onChoose(option.quality) },
                        headlineContent = { Text(option.quality.displayName) },
                        supportingContent = {
                            Text(
                                when {
                                    isGroup && room != null && (option.bytes ?: 0) > room -> "May not all fit on this TV"
                                    option.fits -> option.quality.about()
                                    else -> "Not enough room on this TV"
                                },
                            )
                        },
                        trailingContent = option.bytes?.let { bytes ->
                            { Text(if (isGroup) "up to ${ByteFormat.string(bytes)}" else option.quality.sizeText(bytes)) }
                        },
                        modifier = if (index == startAt) Modifier.focusRequester(start) else Modifier,
                    )
                }
                if (removeLabel != null) {
                    item("remove") {
                        ActionListItem(
                            onClick = onRemove,
                            headlineContent = { Text(removeLabel) },
                            leadingContent = { Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(22.dp)) },
                        )
                    }
                }
            }
            options.note?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        OutlinedButton(onClick = onDismiss, modifier = Modifier.focusRequester(cancel)) { Text("Cancel") }
    }
}
