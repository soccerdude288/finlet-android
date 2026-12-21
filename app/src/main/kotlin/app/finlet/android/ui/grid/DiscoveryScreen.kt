package app.finlet.android.ui.grid

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.android.AppGraph
import app.finlet.android.CardAction
import app.finlet.android.DiscoveryPage
import app.finlet.android.DiscoveryTarget
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.FinletIcons
import app.finlet.android.ui.PosterCard
import app.finlet.android.ui.UiMemory
import app.finlet.android.ui.needsServer
import app.finlet.android.ui.restorableFocus
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.GridArrangement
import coil.compose.AsyncImage

private fun DiscoveryPage.memoryKey(): String = "discovery|${target.kind}|${target.id}|$depth"

/** A person's or a studio's titles: photo or glyph, name, count, posters. */
@Composable
fun DiscoveryScreen(
    page: DiscoveryPage,
    memory: UiMemory,
    offline: Boolean,
    cardActions: (MediaItem) -> List<CardAction>,
    onCardAction: (CardAction, MediaItem) -> Unit,
    onOpen: (MediaItem) -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit,
) {
    val key = page.memoryKey()
    val focus = memory.gridMemory(key)
    val gridState = memory.gridState(key)
    val items = page.items
    var menuItem by remember { mutableStateOf<MediaItem?>(null) }
    GridBackHandler(gridState, items, focus, onBack)

    LaunchedEffect(key, items.firstOrNull()?.id, page.busy) {
        val firstVisit = focus.lastKey == null
        when {
            items.isNotEmpty() -> {
                focus.focus(gridFocusKey(focus.lastKey, items))
                if (firstVisit) {
                    // Focus the first poster but keep the name in view.
                    kotlinx.coroutines.delay(150)
                    gridState.scrollToItem(0)
                }
            }
            !page.busy -> focus.focus(MESSAGE_KEY)
        }
    }
    PosterPrefetch(items, gridState)

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Adaptive(minSize = Dimens.PosterWidth),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = Dimens.SafeHorizontal,
            end = Dimens.SafeHorizontal,
            top = Dimens.SafeVertical,
            bottom = Dimens.SafeVertical + 24.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(Dimens.CardGap),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        item(span = fullSpan, key = "header") { DiscoveryHeader(page.target, items.size) }
        when {
            page.busy && items.isEmpty() -> item(span = fullSpan, key = "loading") {
                Text("Loading…", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            page.failed -> item(span = fullSpan, key = "error") {
                GridMessage(
                    "Couldn't load this",
                    "Check the connection and try again.",
                    actionLabel = "Try again",
                    onAction = onRetry,
                    modifier = Modifier.restorableFocus(focus, MESSAGE_KEY),
                )
            }
            items.isEmpty() -> item(span = fullSpan, key = "empty") {
                GridMessage(
                    "Nothing to show",
                    if (offline) {
                        "Nothing from ${page.target.name} is saved on this TV. Reconnect to see everything."
                    } else {
                        "Nothing from ${page.target.name} is in your library."
                    },
                    actionLabel = if (offline) "Try again" else "Back",
                    onAction = if (offline) onRetry else onBack,
                    modifier = Modifier.restorableFocus(focus, MESSAGE_KEY),
                )
            }
        }
        items(items, key = { it.id }, contentType = { "poster" }) { item ->
            PosterCard(
                item = item,
                onClick = { onOpen(item) },
                onLongClick = { menuItem = item },
                dimmed = needsServer(item, offline),
                modifier = Modifier.restorableFocus(focus, itemKey(item.id)),
            )
        }
    }

    menuItem?.let { item ->
        CardMenu(
            item = item,
            actions = cardActions(item),
            offline = offline,
            onAction = { onCardAction(it, item) },
            onDismiss = { menuItem = null },
        )
    }
}

@Composable
private fun DiscoveryHeader(target: DiscoveryTarget, count: Int) {
    Row(
        Modifier.semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        when (target.kind) {
            DiscoveryTarget.Kind.PERSON -> HeaderCircle(100) {
                // Under the photo, for a person the server has none of.
                Text(
                    target.name.take(1).uppercase(),
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clearAndSetSemantics {},
                )
                AsyncImage(
                    model = AppGraph.client.imageUrl(target.id, ImageKind.PRIMARY, null, 240),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            DiscoveryTarget.Kind.STUDIO -> HeaderCircle(80) {
                Icon(
                    FinletIcons.Movie,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                target.name,
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (count > 0) {
                Text(
                    GridArrangement.countLabel(count, count),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun HeaderCircle(sizeDp: Int, content: @Composable () -> Unit) {
    Box(
        Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) { content() }
}
