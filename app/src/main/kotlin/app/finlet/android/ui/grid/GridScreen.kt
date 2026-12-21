package app.finlet.android.ui.grid

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import app.finlet.android.AppGraph
import app.finlet.android.CardAction
import app.finlet.android.GridKind
import app.finlet.android.GridSpec
import app.finlet.android.GridState
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.FocusMemory
import app.finlet.android.ui.PosterCard
import app.finlet.android.ui.UiMemory
import app.finlet.android.ui.enqueueGridPrefetchUrls
import app.finlet.android.ui.needsServer
import app.finlet.android.ui.posterImageUrl
import app.finlet.android.ui.restorableFocus
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.GridArrangement
import app.finlet.core.library.GridLetterIndex
import coil.request.ImageRequest
import kotlinx.coroutines.launch

private fun GridSpec.memoryKey(): String = "${kind}|$title"

internal val fullSpan: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }

/** A full-screen poster grid: title and arrangement, then the posters. */
@Composable
fun GridScreen(
    state: GridState,
    memory: UiMemory,
    offline: Boolean,
    cardActions: (MediaItem) -> List<CardAction>,
    onCardAction: (CardAction, MediaItem) -> Unit,
    onOpen: (MediaItem) -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onArrangementChange: (GridArrangement) -> Unit,
    onFocusRestored: () -> Unit,
) {
    val key = state.spec.memoryKey()
    val focus = memory.gridMemory(key)
    val gridState = memory.gridState(key)
    val arranged = remember(state.items, state.arrangement) { state.arrangedItems }
    val letters = remember(arranged, state.arrangement.sort) {
        if (state.arrangement.showsLetterIndex(state.isPlaylist)) GridLetterIndex.entries(arranged) else emptyList()
    }
    val showRail = letters.size > 1
    val scope = rememberCoroutineScope()
    GridBackHandler(gridState, arranged, focus, onBack)
    var showArrange by remember { mutableStateOf(false) }
    var menuItem by remember { mutableStateOf<MediaItem?>(null) }

    LaunchedEffect(arranged.firstOrNull()?.id, state.busy && state.items.isEmpty()) {
        if (state.focusRestoreItemId != null) onFocusRestored()
        val firstVisit = focus.lastKey == null
        when {
            arranged.isNotEmpty() -> {
                focus.focus(gridFocusKey(focus.lastKey, arranged))
                if (firstVisit) {
                    // Focus the first poster but keep the title in view.
                    kotlinx.coroutines.delay(150)
                    gridState.scrollToItem(0)
                }
            }
            // A remembered filter can open on nothing; never leave the remote unfocused.
            state.items.isNotEmpty() -> if (firstVisit) focus.focus(CLEAR_KEY)
            !state.busy -> focus.focus(MESSAGE_KEY)
        }
    }
    PosterPrefetch(arranged, gridState)

    Row(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(minSize = Dimens.PosterWidth),
            modifier = Modifier.weight(1f).fillMaxHeight(),
            contentPadding = PaddingValues(
                start = Dimens.SafeHorizontal,
                end = if (showRail) 12.dp else Dimens.SafeHorizontal,
                top = Dimens.SafeVertical,
                bottom = Dimens.SafeVertical + 24.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            item(span = fullSpan, key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            state.spec.title,
                            style = MaterialTheme.typography.headlineMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).semantics { heading() },
                        )
                        if (state.items.isNotEmpty()) {
                            ArrangeButton(
                                arrangement = state.arrangement,
                                isPlaylist = state.isPlaylist,
                                modifier = Modifier.restorableFocus(focus, ARRANGE_KEY),
                                onClick = { showArrange = true },
                            )
                        }
                    }
                    if (state.items.isNotEmpty()) {
                        ArrangementSummary(state.arrangement, state.isPlaylist, shown = arranged.size, total = state.items.size)
                    }
                    if (state.error != null && state.items.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text(
                                state.error,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedButton(
                            onClick = {
                                // The notice goes while it tries; don't take the focus along.
                                focus.focus(ARRANGE_KEY)
                                onRetry()
                            },
                        ) {
                                Text("Try again")
                            }
                        }
                    }
                }
            }
            when {
                state.busy && state.items.isEmpty() -> item(span = fullSpan, key = "loading") {
                    Text("Loading…", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                state.error != null && state.items.isEmpty() -> item(span = fullSpan, key = "error") {
                    GridMessage(
                        "Couldn't load ${state.spec.title}",
                        state.error,
                        actionLabel = "Try again",
                        onAction = onRetry,
                        modifier = Modifier.restorableFocus(focus, MESSAGE_KEY),
                    )
                }
                state.items.isEmpty() -> item(span = fullSpan, key = "empty") {
                    GridMessage(
                        "Nothing here yet",
                        if (offline) "Nothing from this view is saved on this TV." else null,
                        actionLabel = "Back",
                        onAction = onBack,
                        modifier = Modifier.restorableFocus(focus, MESSAGE_KEY),
                    )
                }
                arranged.isEmpty() -> item(span = fullSpan, key = "nomatch") {
                    // The direction comes first in the summary and filters nothing.
                    val filters = state.arrangement.summary(state.isPlaylist).drop(1).joinToString(", ")
                    GridMessage(
                        "No matches",
                        "Nothing in ${state.spec.title} matches $filters.",
                        actionLabel = "Clear filters",
                        onAction = { onArrangementChange(GridArrangement()) },
                        modifier = Modifier.restorableFocus(focus, CLEAR_KEY),
                    )
                }
            }
            items(arranged, key = { it.id }, contentType = { "poster" }) { item ->
                PosterCard(
                    item = item,
                    onClick = { onOpen(item) },
                    onLongClick = { menuItem = item },
                    dimmed = needsServer(item, offline),
                    modifier = Modifier.restorableFocus(focus, itemKey(item.id)),
                )
            }
        }
        if (showRail) {
            LetterRail(
                entries = letters,
                currentLetter = { gridItem(focus.lastKey, arranged)?.let { GridLetterIndex.letter(it.name) } },
                onSelect = { entry ->
                    scope.launch {
                        // Scroll first: only a composed poster can take focus.
                        val index = arranged.indexOfFirst { it.id == entry.itemId }
                        if (index >= 0) gridState.scrollToItem(index + HEADER_ITEMS)
                        focus.focus(itemKey(entry.itemId))
                    }
                },
                modifier = Modifier.padding(top = Dimens.SafeVertical, bottom = Dimens.SafeVertical, end = 24.dp),
            )
        }
    }

    menuItem?.let { item ->
        CardMenu(
            item = item,
            actions = cardActions(item),
            offline = offline,
            onAction = { action ->
                // Marked watched in an unwatched-only grid, its poster leaves
                // with the focus; hand that to a neighbour.
                if (action == CardAction.MARK_WATCHED && state.arrangement.unwatchedOnly) {
                    val next = focusAfterRemoval(item.id, arranged)?.let(::itemKey) ?: CLEAR_KEY
                    focus.noteFocused(next)
                    focus.focus(next)
                }
                onCardAction(action, item)
            },
            onDismiss = { menuItem = null },
        )
    }
    if (showArrange) {
        ArrangeMenu(
            arrangement = state.arrangement,
            isPlaylist = state.isPlaylist,
            offersTypes = remember(state.items) { GridArrangement.offersTypeFilter(state.items) },
            genres = remember(state.items) { state.genreFacets },
            onChange = onArrangementChange,
            onDismiss = { showArrange = false },
        )
    }
}

/** Back from deep in the posters returns to the first one; from the top it leaves. */
@Composable
internal fun GridBackHandler(
    gridState: LazyGridState,
    items: List<MediaItem>,
    focus: FocusMemory,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    BackHandler {
        val first = items.firstOrNull()
        if (first != null && backGoesToTop(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)) {
            scope.launch {
                gridState.scrollToItem(0)
                focus.focus(itemKey(first.id))
            }
        } else {
            onBack()
        }
    }
}

/**
 * An empty, failed or no-match state. Like `MessageState`, but [modifier] is
 * its button's: on these pages that button is the only thing to focus.
 */
@Composable
internal fun GridMessage(
    title: String,
    message: String? = null,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        if (message != null) {
            Text(
                message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Button(onClick = onAction, modifier = modifier) { Text(actionLabel) }
    }
}

/** Warms the visible page's posters and the next page's. */
@Composable
internal fun PosterPrefetch(items: List<MediaItem>, gridState: LazyGridState) {
    val context = LocalContext.current
    LaunchedEffect(items, gridState) {
        val enqueued = mutableSetOf<String>()
        snapshotFlow {
            val visible = gridState.layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) null else visible.first().index..visible.last().index
        }.collect { range ->
            enqueueGridPrefetchUrls(
                items = items,
                visibleRange = range,
                enqueuedUrls = enqueued,
                imageUrl = { posterImageUrl(it) },
                enqueue = { AppGraph.imageLoader.enqueue(ImageRequest.Builder(context).data(it).build()) },
            )
        }
    }
}
