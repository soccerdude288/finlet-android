package app.finlet.android.ui.detail

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import app.finlet.android.DetailData
import app.finlet.android.SpokenCopy
import app.finlet.android.ui.FinletIcons
import app.finlet.android.ui.FocusMemory
import app.finlet.android.ui.restorableFocus
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.TrailerRoute

private val LIFT_ROOM = 10.dp

/** What the row needs to draw; decided by the screen. */
internal class DetailActionState(
    val playLabel: String,
    val playHeld: Boolean,
    /** Offline and not saved: Play keeps its place, and says why it won't. */
    val playNeedsServer: Boolean,
    val startOver: MediaItem?,
    val trailer: TrailerRoute?,
    /** The chosen version's name; null when there is nothing to choose. */
    val version: String?,
    val showWatched: Boolean,
    val showDetails: Boolean,
)

internal class DetailActionCallbacks(
    val onPlay: () -> Unit,
    val onStartOver: (MediaItem) -> Unit,
    val onTrailer: (TrailerRoute) -> Unit,
    val onOpenSeries: () -> Unit,
    val onVersion: () -> Unit,
    val onFavorite: () -> Unit,
    val onWatched: () -> Unit,
    val onDetails: () -> Unit,
)

/**
 * Play first, always there and never disabled, so focus has it from the first
 * frame; Up from the rows comes back to it. Favorite, Watched and Details are icons that show their label while
 * focused, leaving the width to the buttons that play something.
 */
@Composable
internal fun DetailActionRow(
    data: DetailData,
    state: DetailActionState,
    focus: FocusMemory,
    /** Save, when this title can be saved. */
    save: (@Composable (Modifier) -> Unit)?,
    on: DetailActionCallbacks,
    modifier: Modifier = Modifier,
) {
    val play = remember { FocusRequester() }
    WithScrollSpec(MinimalScroll) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            // The padding keeps a focused button's lift unclipped; the offset
            // puts the first button back on the text's edge.
            modifier = modifier
                .rowEntry { play }
                .offset(x = -LIFT_ROOM)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = LIFT_ROOM, vertical = 6.dp),
        ) {
            Button(
                onClick = on.onPlay,
                modifier = Modifier
                    .focusRequester(play)
                    .restorableFocus(focus, DetailKeys.PLAY)
                    .then(if (state.playNeedsServer) Modifier.alpha(0.5f) else Modifier)
                    .semantics {
                        if (state.playHeld) stateDescription = "Loading"
                        else if (state.playNeedsServer) stateDescription = SpokenCopy.NEEDS_INTERNET
                    },
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            ) {
                if (state.playHeld) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                }
                Text(state.playLabel, Modifier.padding(start = 8.dp), maxLines = 1)
            }
            state.startOver?.let { target ->
                TextAction(Icons.Filled.Refresh, "Start Over", Modifier.restorableFocus(focus, DetailKeys.START_OVER)) {
                    on.onStartOver(target)
                }
            }
            state.trailer?.let { route ->
                TextAction(
                    FinletIcons.Movie,
                    "Trailer",
                    Modifier
                        .restorableFocus(focus, DetailKeys.TRAILER)
                        .semantics { if (route is TrailerRoute.YouTube) contentDescription = "Trailer, opens YouTube" },
                ) { on.onTrailer(route) }
            }
            if (data.canOpenSeries) {
                TextAction(
                    FinletIcons.VideoLibrary, "Go to Series",
                    Modifier.restorableFocus(focus, DetailKeys.SERIES), on.onOpenSeries,
                )
            }
            state.version?.let { label ->
                TextAction(
                    FinletIcons.Tune,
                    label,
                    Modifier
                        .restorableFocus(focus, DetailKeys.VERSION)
                        .semantics { contentDescription = "Version, $label" },
                    on.onVersion,
                )
            }
            save?.invoke(Modifier.restorableFocus(focus, DetailKeys.SAVE))
            IconAction(
                icon = if (data.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                label = if (data.isFavorite) "Remove favorite" else "Add favorite",
                modifier = Modifier.restorableFocus(focus, DetailKeys.FAVORITE),
                onClick = on.onFavorite,
            )
            if (state.showWatched) {
                IconAction(
                    icon = if (data.isPlayed) Icons.Filled.CheckCircle else FinletIcons.Visibility,
                    label = if (data.isPlayed) "Mark unwatched" else "Mark watched",
                    modifier = Modifier.restorableFocus(focus, DetailKeys.WATCHED),
                    onClick = on.onWatched,
                )
            }
            if (state.showDetails) {
                IconAction(
                    icon = Icons.Filled.Info,
                    label = "Details",
                    modifier = Modifier.restorableFocus(focus, DetailKeys.DETAILS),
                    onClick = on.onDetails,
                )
            }
        }
    }
}

@Composable
private fun TextAction(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = modifier, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Text(label, Modifier.padding(start = 8.dp), maxLines = 1)
    }
}

/** No width animation: it would lay the whole row out every frame. */
@Composable
private fun IconAction(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Button(
        onClick = onClick,
        modifier = modifier
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = label },
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        if (focused) Text(label, Modifier.padding(start = 8.dp), maxLines = 1)
    }
}
