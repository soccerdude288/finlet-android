package app.finlet.android.ui.detail

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.android.ui.DialogPanel
import app.finlet.android.ui.MenuItem
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.GridCardState
import app.finlet.core.playback.MediaVersion
import kotlinx.coroutines.launch

/** The whole synopsis and, for grown-ups, keywords and the file's facts. */
@Composable
internal fun DetailsPanel(
    item: MediaItem,
    facts: String,
    isGrownUp: Boolean,
    mediaChips: List<String>,
    onDismiss: () -> Unit,
) {
    val close = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    DialogPanel(onDismissRequest = onDismiss, initialFocus = close, width = 640.dp) {
        Text(item.name, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        if (facts.isNotEmpty()) SmallText(facts)
        Column(
            Modifier
                .heightIn(max = 260.dp)
                // Up from Close reads on through a text too long to fit.
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when {
                        event.key == Key.DirectionDown && scroll.canScrollForward -> {
                            scope.launch { scroll.animateScrollTo(scroll.value + SCROLL_STEP) }
                            true
                        }
                        event.key == Key.DirectionUp && scroll.canScrollBackward -> {
                            scope.launch { scroll.animateScrollTo(scroll.value - SCROLL_STEP) }
                            true
                        }
                        else -> false
                    }
                }
                .focusable(enabled = scroll.maxValue > 0)
                .verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item.overview?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            if (isGrownUp) {
                item.tags?.takeIf { it.isNotEmpty() }?.let { SmallText(it.joinToString(", ")) }
                mediaChips.takeIf { it.isNotEmpty() }?.let { SmallText(it.joinToString("  ·  ")) }
            }
        }
        Button(onClick = onDismiss, modifier = Modifier.focusRequester(close)) { Text("Close") }
    }
}

private const val SCROLL_STEP = 200

@Composable
private fun SmallText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** 2D or 3D; opens on the one Play would use. */
@Composable
internal fun VersionPanel(
    versions: List<MediaVersion>,
    selectedId: String?,
    onChoose: (MediaVersion) -> Unit,
    onDismiss: () -> Unit,
) {
    val current = remember { FocusRequester() }
    DialogPanel(onDismissRequest = onDismiss, initialFocus = current, width = 480.dp) {
        Text("Version", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        LazyColumn(Modifier.heightIn(max = 320.dp)) {
            items(versions, key = { it.id }) { version ->
                val selected = version.id == selectedId
                ListItem(
                    selected = selected,
                    onClick = { onChoose(version) },
                    headlineContent = { Text(version.label) },
                    supportingContent = version.detail
                        .takeIf { it.isNotEmpty() && it != version.label }
                        ?.let { { Text(it) } },
                    trailingContent = if (selected) {
                        { Icon(Icons.Filled.Check, contentDescription = "Selected", modifier = Modifier.size(20.dp)) }
                    } else {
                        null
                    },
                    modifier = if (selected) Modifier.focusRequester(current) else Modifier,
                )
            }
        }
    }
}

@Composable
internal fun EpisodeMenu(
    episode: MediaItem,
    isGrownUp: Boolean,
    onDismiss: () -> Unit,
    onDetails: () -> Unit,
    onPlay: () -> Unit,
    onToggleWatched: () -> Unit,
) {
    val first = remember { FocusRequester() }
    DialogPanel(onDismissRequest = onDismiss, initialFocus = first, width = 440.dp) {
        Text(episode.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        MenuItem("Play", Modifier.focusRequester(first), onClick = onPlay)
        MenuItem("Details", onClick = onDetails)
        if (isGrownUp) {
            MenuItem(
                if (GridCardState.isPlayed(episode)) "Mark unwatched" else "Mark watched",
                onClick = onToggleWatched,
            )
        }
        MenuItem("Cancel", onClick = onDismiss)
    }
}
