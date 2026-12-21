package app.finlet.android.ui.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.android.HomeRowKind
import app.finlet.android.ui.ActionListItem
import app.finlet.android.ui.DialogPanel
import app.finlet.android.ui.FinletIcons
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem

/**
 * What a card's long-press menu offers, from the row it sits in and who is
 * watching (`FinletTVHomeCardActions`).
 */
data class HomeCardActions(
    /** Android only: the details of a card whose OK plays. */
    val moreInfo: Boolean = false,
    val goToShow: Boolean = false,
    val playFromBeginning: Boolean = false,
    val markWatched: Boolean = false,
    val markUnwatched: Boolean = false,
    val removeFromContinueWatching: Boolean = false,
) {
    val isEmpty: Boolean get() = this == NONE

    companion object {
        val NONE = HomeCardActions()

        /**
         * - Go to Show: an episode, unless the kid gate blocks its show. A
         *   TV-Y episode can sit in a show rated above the kid's cap, or in
         *   one not rated at all.
         * - Watched and Remove: grown-up profiles only, online only, the rule
         *   of `setPlayed`. Remove only in Continue Watching, the one row the
         *   server lets us take a title out of.
         */
        fun resolve(
            item: MediaItem,
            rowKind: HomeRowKind,
            isPlayed: Boolean,
            resumeFraction: Double?,
            canEditWatchState: Boolean,
            offline: Boolean,
            showBlocked: Boolean,
            okPlays: Boolean = false,
            /** Saved on this TV, so it plays with or without the server. */
            saved: Boolean = false,
        ): HomeCardActions {
            val writable = canEditWatchState && !offline
            return HomeCardActions(
                moreInfo = okPlays,
                goToShow = item.type == JellyfinItemType.EPISODE && !item.seriesId.isNullOrEmpty() && !showBlocked,
                playFromBeginning = (resumeFraction ?: 0.0) > 0.01 && !item.isGroup && (!offline || saved),
                markWatched = writable && !isPlayed,
                markUnwatched = writable && isPlayed,
                removeFromContinueWatching = writable && rowKind == HomeRowKind.KEEP_WATCHING,
            )
        }
    }
}

/**
 * The OK press that opened a menu is still down when the menu appears; its
 * repeats and its release must not choose the first item. Swallows OK until a
 * fresh press begins.
 */
class LongPressGuard {
    private var armed = false

    /** True when this OK event belongs to the press that opened the menu. */
    fun swallows(isDown: Boolean, repeatCount: Int): Boolean {
        if (!armed && isDown && repeatCount == 0) armed = true
        return !armed
    }
}

@Composable
internal fun HomeCardMenu(
    item: MediaItem,
    actions: HomeCardActions,
    onDismiss: () -> Unit,
    onMoreInfo: () -> Unit,
    onGoToShow: () -> Unit,
    onPlayFromBeginning: () -> Unit,
    onSetWatched: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    val entries = buildList {
        if (actions.goToShow) add(MenuEntry("Go to Show", FinletIcons.VideoLibrary, onGoToShow))
        if (actions.playFromBeginning) add(MenuEntry("Play from Beginning", Icons.Filled.PlayArrow, onPlayFromBeginning))
        if (actions.moreInfo) add(MenuEntry("More Info", Icons.Filled.Info, onMoreInfo))
        if (actions.markWatched) add(MenuEntry("Mark as Watched", Icons.Filled.CheckCircle) { onSetWatched(true) })
        if (actions.markUnwatched) add(MenuEntry("Mark as Unwatched", Icons.Filled.Refresh) { onSetWatched(false) })
        if (actions.removeFromContinueWatching) {
            add(MenuEntry("Remove from Continue Watching", Icons.Filled.Clear, onRemove))
        }
    }
    val first = remember { FocusRequester() }
    val guard = remember { LongPressGuard() }
    DialogPanel(onDismissRequest = onDismiss, initialFocus = first, width = 400.dp) {
        Text(
            HeroCopy.displayTitle(item),
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Column(
            Modifier.onPreviewKeyEvent { event ->
                event.isOk && guard.swallows(event.type == KeyEventType.KeyDown, event.nativeKeyEvent.repeatCount)
            },
        ) {
            entries.forEachIndexed { index, entry ->
                ActionListItem(
                    onClick = {
                        onDismiss()
                        entry.run()
                    },
                    headlineContent = { Text(entry.label) },
                    leadingContent = { Icon(entry.icon, contentDescription = null, modifier = Modifier.size(22.dp)) },
                    modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                )
            }
        }
    }
}

private class MenuEntry(val label: String, val icon: ImageVector, val run: () -> Unit)

private val KeyEvent.isOk: Boolean
    get() = key.nativeKeyCode.let {
        it == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
            it == android.view.KeyEvent.KEYCODE_ENTER ||
            it == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
    }

private val KeyEvent.isPlayKey: Boolean
    get() = key.nativeKeyCode.let {
        it == android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || it == android.view.KeyEvent.KEYCODE_MEDIA_PLAY
    }

/**
 * The remote's Play/Pause plays the focused card. Acts on the release, so the
 * player that opens never sees half a press.
 */
internal fun Modifier.onPlayKey(onPlay: () -> Unit): Modifier = onKeyEvent { event ->
    if (!event.isPlayKey) return@onKeyEvent false
    if (event.type == KeyEventType.KeyUp) onPlay()
    true
}
