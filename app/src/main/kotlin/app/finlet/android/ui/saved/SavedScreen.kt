package app.finlet.android.ui.saved

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Card
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.StandardCardContainer
import androidx.tv.material3.Text
import app.finlet.android.AppViewModel
import app.finlet.android.download.SavedLayout
import app.finlet.android.download.SavedTile
import app.finlet.android.download.SavingCard
import app.finlet.android.ui.Artwork
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.FinletIcons
import app.finlet.android.ui.LocalCardSaves
import app.finlet.android.ui.MessageState
import app.finlet.android.ui.PivotRow
import app.finlet.android.ui.PosterCard
import app.finlet.android.ui.PosterCardCaption
import app.finlet.android.ui.SectionTitle
import app.finlet.android.ui.UiMemory
import app.finlet.android.ui.detail.rowEntry
import app.finlet.android.ui.grid.GridMessage
import app.finlet.android.ui.grid.fullSpan
import app.finlet.android.ui.home.onPlayKey
import app.finlet.android.ui.landscapeImageUrl
import app.finlet.android.ui.rememberRowFocus
import app.finlet.android.ui.rememberSavedArt
import app.finlet.android.ui.restorableFocus
import app.finlet.android.ui.rowCard
import app.finlet.android.ui.wideArt
import app.finlet.core.download.DownloadCopy
import app.finlet.core.download.DownloadDisplay
import app.finlet.core.download.DownloadPhase
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.DownloadsLogic
import app.finlet.core.download.GroupDownloadSummary
import app.finlet.core.playback.ByteFormat
import kotlinx.coroutines.delay

/** Saved's data: this profile's, judged again on the way to the screen. */
@Composable
fun SavedTab(viewModel: AppViewModel, memory: UiMemory, offline: Boolean, onFindSomething: () -> Unit) {
    val profile by viewModel.session.profile.collectAsStateWithLifecycle()
    val serverId by viewModel.session.activeServerId.collectAsStateWithLifecycle()
    val kidRatings by viewModel.kidRatings.collectAsStateWithLifecycle()
    val loaded by viewModel.savedShelf.layout.collectAsStateWithLifecycle(null)
    val layout = remember(loaded, profile, serverId, kidRatings) {
        loaded?.takeIf { profile != null && it.serverId == serverId && it.profileId == profile?.id }?.let { mine ->
            mine.copy(
                saving = mine.saving.filterNot { viewModel.isBlocked(it.item) },
                tiles = mine.tiles.filterNot { viewModel.isBlocked(it.item) },
            )
        }
    }
    val kid = profile?.isGrownUp != true
    if (layout != null) {
        SavedScreen(layout, viewModel, memory, offline, kid, onFindSomething)
    } else {
        Box(Modifier.fillMaxSize())
    }
}

/** What is open over the page. */
private sealed interface SavedDialog {
    data class Saving(val card: SavingCard) : SavedDialog
    data class Tile(val tile: SavedTile) : SavedDialog

    /** [unfinished]: only while that save still is. */
    data class Ask(val question: SaveQuestion, val unfinished: String? = null, val act: () -> Unit) : SavedDialog
}

/**
 * Saved: what is being saved, then what is here. OK on a title plays it (a
 * show opens), and holding OK offers the rest. Nothing on the page moves the
 * focus: a save that ends while it has the focus hands it to its neighbour.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SavedScreen(
    layout: SavedLayout,
    viewModel: AppViewModel,
    memory: UiMemory,
    offline: Boolean,
    kid: Boolean,
    onFindSomething: () -> Unit,
) {
    val saved = memory.saved
    val focus = saved.focus
    val copy = remember(kid) { SavedCopy(kid) }
    val pageFocus = rememberRowFocus(memory, "saved:page")
    val hasEmptyAction = !offline
    var dialog by remember { mutableStateOf<SavedDialog?>(null) }

    suspend fun focusOn(key: String) {
        val card = layout.saving.indexOfFirst { SavedFocus.saving(it.id) == key }
        val place = when {
            card >= 0 -> HEADER_ITEMS
            else -> layout.tiles.indexOfFirst { SavedFocus.tile(it.id) == key }
                .takeIf { it >= 0 }?.let { it + HEADER_ITEMS + (if (layout.saving.isEmpty()) 0 else 1) + TILES_TITLE }
        }
        if (place != null && saved.grid.layoutInfo.visibleItemsInfo.none { it.index == place }) saved.grid.scrollToItem(place)
        if (card >= 0 && saved.row.layoutInfo.visibleItemsInfo.let { it.isNotEmpty() && it.none { shown -> shown.index == card } }) {
            saved.row.scrollToItem(card)
        }
        focus.focus(key)
    }

    // Back from Detail or the player: the title that opened it. From a button
    // elsewhere: the first thing here. A tab switch leaves the focus on the bar.
    LaunchedEffect(Unit) {
        val returning = memory.consumeReturnToContent()
        if (!returning && !saved.focusOnOpen) return@LaunchedEffect
        val key = SavedFocus.resolve(focus.lastKey.takeIf { returning }, layout, saved.shown, hasEmptyAction)
        saved.focusOnOpen = false
        if (key != null) focusOn(key) else runCatching { memory.shellTabFocus.requestFocus() }
    }
    // Decided while composing the new page: a card about to go still has its
    // focus now, and won't by the time an effect runs.
    val before = remember(layout) { saved.shown }
    val orphaned = remember(layout, hasEmptyAction) {
        Snapshot.withoutReadObservation {
            val key = focus.lastKey
            val gone = key != null && key !in SavedFocus.keys(layout) && (key != SavedFocus.EMPTY || !layout.isEmpty)
            if (saved.contentFocused && gone) {
                Handover(SavedFocus.resolve(key, layout, before, hasEmptyAction))
            } else {
                null
            }
        }
    }
    LaunchedEffect(orphaned, layout) {
        val to = orphaned ?: return@LaunchedEffect
        if (to.key == null) {
            runCatching { memory.shellTabFocus.requestFocus() }
            return@LaunchedEffect
        }
        focusOn(to.key)
        delay(120)
        if (!saved.contentFocused) focusOn(to.key)
    }
    SideEffect { saved.shown = layout }
    DisposableEffect(Unit) { onDispose { saved.contentFocused = false } }

    // What a menu or question is about may end under it.
    LaunchedEffect(layout) {
        val open = dialog
        val gone = when (open) {
            is SavedDialog.Saving -> layout.saving.none { it.id == open.card.id }
            is SavedDialog.Tile -> layout.tiles.none { it.id == open.tile.id }
            is SavedDialog.Ask -> open.unfinished != null && layout.saving.none { it.id == open.unfinished }
            null -> false
        }
        if (gone) dialog = null
    }

    val firstId = SavedFocus.keys(layout).firstOrNull()
    LazyVerticalGrid(
        state = saved.grid,
        columns = GridCells.Adaptive(minSize = Dimens.PosterWidth),
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { saved.contentFocused = it.hasFocus }
            // Left of the first column is the edge of the page, not the tab bar.
            .focusProperties { onExit = { if (requestedFocusDirection == FocusDirection.Left) cancelFocusChange() } }
            .focusGroup()
            // Down from the tabs comes back to the title it left, else the first.
            .rowEntry { pageFocus.target(firstId) },
        contentPadding = PaddingValues(
            start = Dimens.SafeHorizontal,
            end = Dimens.SafeHorizontal,
            top = 8.dp,
            bottom = Dimens.SafeVertical + 24.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(Dimens.CardGap),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(span = fullSpan, key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(copy.title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                if (!layout.isEmpty) StorageLine(layout, viewModel, copy)
            }
        }
        if (layout.saving.isNotEmpty()) {
            item(span = fullSpan, key = "saving") {
                SavingRow(
                    cards = layout.saving,
                    memory = memory,
                    onOpen = { dialog = SavedDialog.Saving(it) },
                    onPlayKey = { card ->
                        if (card.phase == DownloadPhase.PAUSED || card.phase == DownloadPhase.FAILED) {
                            viewModel.downloads.resume(card.item)
                        } else {
                            viewModel.downloads.pause(card.item)
                        }
                    },
                )
            }
        }
        if (layout.isEmpty) {
            item(span = fullSpan, key = "empty") {
                EmptySaved(copy, offline, Modifier.restorableFocus(focus, SavedFocus.EMPTY), onFindSomething)
            }
        }
        if (layout.tiles.isNotEmpty()) {
            item(span = fullSpan, key = "tiles") {
                Column {
                    Text(copy.ready, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                    Text(copy.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(layout.tiles, key = { it.id }, contentType = { "poster" }) { tile ->
                val key = SavedFocus.tile(tile.id)
                PosterCard(
                    item = tile.item,
                    onClick = { if (tile.item.isSeries) viewModel.openDetail(tile.item) else viewModel.play(tile.item) },
                    onLongClick = { dialog = SavedDialog.Tile(tile) },
                    caption = PosterCardCaption(tile.item.name, tile.line(), spoken = tile.item.name),
                    spokenDetail = tile.line(),
                    fallbackArt = tile.fallbackArt,
                    saveBadge = false,
                    modifier = Modifier
                        .rowCard(pageFocus, key)
                        .restorableFocus(focus, key)
                        .onPlayKey { viewModel.play(tile.item) },
                )
            }
        }
    }

    when (val open = dialog) {
        null -> Unit
        is SavedDialog.Saving -> SavingMenu(
            // Its phase as it is now, not as it was when the menu opened.
            card = layout.saving.firstOrNull { it.id == open.card.id } ?: open.card,
            savingCount = layout.saving.size,
            viewModel = viewModel,
            kid = kid,
            copy = copy,
            onAsk = { dialog = it },
            onDismiss = { dialog = null },
        )
        is SavedDialog.Tile -> TileMenu(
            tile = open.tile,
            onPlay = { dialog = null; viewModel.play(open.tile.item) },
            onDetails = { dialog = null; viewModel.openDetail(open.tile.item) },
            onRemove = {
                val question = SaveLogic.question(
                    SaveChoice.REMOVE, open.tile.item, DownloadPhase.DONE,
                    GroupDownloadSummary(saved = open.tile.episodes), copy,
                )!!
                dialog = SavedDialog.Ask(question) { viewModel.downloads.cancelOrDelete(open.tile.item) }
            },
            onDismiss = { dialog = null },
        )
        is SavedDialog.Ask -> SaveQuestionDialog(
            question = open.question,
            onConfirm = {
                dialog = null
                open.act()
            },
            onDismiss = { dialog = null },
        )
    }
}

private class Handover(val key: String?)

/** The title row. */
private const val HEADER_ITEMS = 1
private const val TILES_TITLE = 1

private fun SavedTile.line(): String = when {
    episodes > 0 -> if (episodes == 1) "1 episode" else "$episodes episodes"
    else -> ByteFormat.string(bytes)
}

@Composable
private fun EmptySaved(copy: SavedCopy, offline: Boolean, button: Modifier, onFindSomething: () -> Unit) {
    if (offline) {
        MessageState(copy.emptyTitle, copy.emptyHint(offline = true))
    } else {
        GridMessage(
            title = copy.emptyTitle,
            message = copy.emptyHint(offline = false),
            actionLabel = copy.emptyAction,
            onAction = onFindSomething,
            modifier = button,
        )
    }
}

/** How much of the TV it takes, and how much is left; looks again while something is being saved. */
@Composable
private fun StorageLine(layout: SavedLayout, viewModel: AppViewModel, copy: SavedCopy) {
    val running = layout.saving.any { it.phase == DownloadPhase.DOWNLOADING || it.phase == DownloadPhase.QUEUED }
    val room by produceState(viewModel.savedShelf.room(), layout.usedBytes, running) {
        value = viewModel.savedShelf.room()
        while (running) {
            delay(STORAGE_LOOK_MILLIS)
            value = viewModel.savedShelf.room()
        }
    }
    Text(
        copy.summary(layout.tiles.sumOf { maxOf(it.episodes, 1) }, layout.usedBytes, room),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private const val STORAGE_LOOK_MILLIS = 5_000L

// —— Saving now ——

@Composable
private fun SavingRow(
    cards: List<SavingCard>,
    memory: UiMemory,
    onOpen: (SavingCard) -> Unit,
    onPlayKey: (SavingCard) -> Unit,
) {
    val rowFocus = rememberRowFocus(memory, "saved:saving")
    val pageFocus = rememberRowFocus(memory, "saved:page")
    Column(Modifier.bleed(Dimens.SafeHorizontal)) {
        SectionTitle("Saving now", Modifier.padding(start = Dimens.SafeHorizontal))
        PivotRow {
            LazyRow(
                state = memory.saved.row,
                modifier = Modifier.rowEntry { rowFocus.target(cards.firstOrNull()?.id) },
                contentPadding = PaddingValues(horizontal = Dimens.SafeHorizontal),
                horizontalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            ) {
                items(cards, key = { it.id }) { card ->
                    val key = SavedFocus.saving(card.id)
                    SavingCardView(
                        card = card,
                        onOpen = { onOpen(card) },
                        modifier = Modifier
                            .rowCard(rowFocus, card.id)
                            .rowCard(pageFocus, key)
                            .restorableFocus(memory.saved.focus, key)
                            .onPlayKey { onPlayKey(card) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SavingCardView(card: SavingCard, onOpen: () -> Unit, modifier: Modifier) {
    val saves = LocalCardSaves.current
    val subtitle = DownloadDisplay.subtitle(card.item)
    val title = DownloadDisplay.title(card.item)
    val percent by remember(saves, card.id) { derivedStateOf { DownloadsLogic.percent(saves.progressOf(card.id).toDouble()) } }
    val tens by remember(saves, card.id) { derivedStateOf { percent / 10 * 10 } }
    val width = Dimens.WideWidth
    StandardCardContainer(
        modifier = modifier.width(width),
        imageCard = { interactionSource ->
            Card(
                onClick = onOpen,
                onLongClick = onOpen,
                interactionSource = interactionSource,
                modifier = Modifier
                    .width(width)
                    .height(width * 9f / 16f)
                    .semantics(mergeDescendants = true) {
                        contentDescription = listOfNotNull(title, subtitle).joinToString(", ")
                        // In tens: every percent would talk the whole time.
                        stateDescription = listOfNotNull(card.waitingFor ?: spokenPhase(card.phase), SaveLogic.spokenPercent(tens)).joinToString(", ")
                    },
            ) {
                Box(Modifier.fillMaxSize()) {
                    Artwork(
                        url = rememberSavedArt(card.item, wideArt(card.item)) ?: landscapeImageUrl(card.item),
                        blurHash = card.item.backdropBlurHash ?: card.item.primaryBlurHash,
                        fallbackTitle = title,
                        modifier = Modifier.fillMaxSize(),
                    )
                    SavingBar(card, Modifier.align(Alignment.BottomCenter))
                }
            }
        },
        title = {
            Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // Always two lines, so the row keeps its height as it scrolls.
                Text(
                    subtitle ?: card.bytes?.let(ByteFormat::string).orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                SavingStatus(card)
            }
        },
    )
}

private fun spokenPhase(phase: DownloadPhase): String = when (phase) {
    DownloadPhase.QUEUED -> "Waiting to save"
    DownloadPhase.DOWNLOADING -> "Saving"
    DownloadPhase.PAUSED -> "Paused"
    DownloadPhase.FAILED -> "Couldn't save"
    DownloadPhase.DONE -> "Saved"
}

/** The only text that moves with a save. */
@Composable
private fun SavingStatus(card: SavingCard) {
    val saves = LocalCardSaves.current
    val percent by remember(saves, card.id) { derivedStateOf { DownloadsLogic.percent(saves.progressOf(card.id).toDouble()) } }
    // Tenths of a megabyte would flicker; whole steps of ten don't.
    val written by remember(saves, card.id) { derivedStateOf { saves.writtenOf(card.id) / WRITTEN_STEP * WRITTEN_STEP } }
    Text(
        card.waitingFor ?: SaveLogic.status(card.phase, percent, written),
        style = MaterialTheme.typography.labelMedium,
        color = if (card.phase == DownloadPhase.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

private const val WRITTEN_STEP = 5_000_000L

/** How far along, on the picture. Read and drawn in the draw phase. */
@Composable
private fun SavingBar(card: SavingCard, modifier: Modifier) {
    if (card.phase != DownloadPhase.DOWNLOADING && card.phase != DownloadPhase.PAUSED) return
    val saves = LocalCardSaves.current
    Box(
        modifier
            .fillMaxWidth()
            .height(26.dp)
            .drawWithCache {
                val scrim = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0f), Color.Black.copy(alpha = 0.6f)))
                val bar = 5.dp.toPx()
                val inset = 9.dp.toPx()
                val top = size.height - 8.dp.toPx() - bar
                val width = size.width - inset * 2
                val radius = CornerRadius(bar / 2)
                onDrawBehind {
                    drawRect(scrim)
                    drawRoundRect(Color.White.copy(alpha = 0.3f), Offset(inset, top), Size(width, bar), radius)
                    val fraction = saves.progressOf(card.id).coerceIn(0f, 1f)
                    if (fraction > 0f) {
                        drawRoundRect(Color.White, Offset(inset, top), Size((width * fraction).coerceAtLeast(bar), bar), radius)
                    }
                }
            },
    )
}

// —— Menus ——

@Composable
private fun SavingMenu(
    card: SavingCard,
    savingCount: Int,
    viewModel: AppViewModel,
    kid: Boolean,
    copy: SavedCopy,
    onAsk: (SavedDialog.Ask) -> Unit,
    onDismiss: () -> Unit,
) {
    val downloads = viewModel.downloads
    val summary = GroupDownloadSummary()
    val name = DownloadDisplay.title(card.item)
    fun act(choice: SaveChoice) {
        onDismiss()
        when (choice) {
            SaveChoice.TAKE_OVER -> downloads.takeOver(card.item)
            SaveChoice.PAUSE -> downloads.pause(card.item)
            SaveChoice.RESUME, SaveChoice.TRY_AGAIN -> downloads.resume(card.item)
            else -> downloads.cancelOrDelete(card.item)
        }
    }
    val rows = SaveLogic.choices(card.phase, isGroup = false, summary, downloads.canTakeOver(card.item)).map { choice ->
        SaveMenuRow(SaveLogic.label(choice, copy, summary), choice.icon()) {
            when {
                choice != SaveChoice.STOP || card.phase == DownloadPhase.FAILED -> act(choice)
                else -> onAsk(
                    SavedDialog.Ask(
                        SaveQuestion(copy.stopTitle(name), copy.stopMessage, "Stop saving", "Keep saving"),
                        unfinished = card.id,
                    ) { if (downloads.state(card.item)?.phase != DownloadPhase.DONE) downloads.cancelOrDelete(card.item) },
                )
            }
        }
    } + SaveMenuRow("More info", Icons.Filled.Info) {
        onDismiss()
        viewModel.openDetail(card.item)
    } + if (savingCount > 1) {
        listOf(
            SaveMenuRow("Stop all $savingCount", Icons.Filled.Close) {
                onAsk(
                    SavedDialog.Ask(
                        SaveQuestion(copy.stopAllTitle(savingCount), copy.stopAllMessage, "Stop all", "Keep saving"),
                    ) { downloads.stopAll() },
                )
            },
        )
    } else {
        emptyList()
    }
    val failure = card.failureReason?.takeIf { card.phase == DownloadPhase.FAILED }?.let {
        DownloadCopy(kid).failure(
            DownloadRecord(
                serverId = "", itemId = card.id, phase = card.phase, item = card.item, failureReason = it,
            ),
        )
    }
    SaveMenuDialog(title = name, message = failure ?: card.waitingFor ?: DownloadDisplay.subtitle(card.item), rows = rows, onDismiss = onDismiss)
}

@Composable
private fun TileMenu(
    tile: SavedTile,
    onPlay: () -> Unit,
    onDetails: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val series = tile.item.isSeries
    SaveMenuDialog(
        title = tile.item.name,
        message = if (series) "${tile.line()} saved · ${ByteFormat.string(tile.bytes)}" else ByteFormat.string(tile.bytes),
        rows = listOf(
            SaveMenuRow("Play", Icons.Filled.PlayArrow, onPlay),
            SaveMenuRow(if (series) "Episodes" else "More info", if (series) FinletIcons.VideoLibrary else Icons.Filled.Info, onDetails),
            SaveMenuRow(
                if (series && tile.episodes > 1) "Remove all ${tile.episodes} episodes" else "Remove from this TV",
                Icons.Filled.Delete, onRemove,
            ),
        ),
        onDismiss = onDismiss,
    )
}
