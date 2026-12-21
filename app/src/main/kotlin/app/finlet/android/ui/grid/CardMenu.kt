package app.finlet.android.ui.grid

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.android.CardAction
import app.finlet.android.ui.ActionListItem
import app.finlet.android.ui.DialogPanel
import app.finlet.core.jellyfin.MediaItem

internal fun CardAction.label(): String = when (this) {
    CardAction.MARK_WATCHED -> "Mark watched"
    CardAction.MARK_UNWATCHED -> "Mark unwatched"
    CardAction.ADD_FAVORITE -> "Add to favorites"
    CardAction.REMOVE_FAVORITE -> "Remove from favorites"
}

/** A poster's long-press menu. [actions] comes from `AppViewModel.cardActions`. */
@Composable
internal fun CardMenu(
    item: MediaItem,
    actions: List<CardAction>,
    offline: Boolean,
    onAction: (CardAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val first = remember { FocusRequester() }
    DialogPanel(onDismissRequest = onDismiss, initialFocus = first, width = 400.dp) {
        Text(item.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Column(Modifier.ignoreHeldSelect()) {
            actions.forEachIndexed { index, action ->
                // Offline the writes can't land, so say so rather than fail after.
                ActionListItem(
                    enabled = !offline,
                    onClick = {
                        onAction(action)
                        onDismiss()
                    },
                    headlineContent = { Text(action.label()) },
                    supportingContent = if (offline) { { Text("Connect to the internet to change this") } } else null,
                    modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                )
            }
            ActionListItem(onClick = onDismiss, headlineContent = { Text("Cancel") })
        }
    }
}

/**
 * The menu opens while OK is still held from the long press, and this window
 * gets the rest of that press. Nothing here may be chosen by it.
 */
@Composable
internal fun Modifier.ignoreHeldSelect(): Modifier {
    var armed by remember { mutableStateOf(false) }
    return onPreviewKeyEvent { event ->
        if (event.key != Key.DirectionCenter && event.key != Key.Enter && event.key != Key.NumPadEnter) {
            return@onPreviewKeyEvent false
        }
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) armed = true
        !armed
    }
}
