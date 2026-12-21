package app.finlet.android.ui.store

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import app.finlet.android.AppViewModel
import app.finlet.android.ui.ActionListItem
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.LocalCardSaves
import app.finlet.android.ui.home.onPlayKey
import app.finlet.android.ui.needsServer
import app.finlet.android.ui.saveMarkOf
import app.finlet.core.library.GridCardState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The shop's lightbox sign. */
@Composable
internal fun StoreLightbox(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .background(
                Brush.verticalGradient(listOf(Color(0xFFE88A5E), Color(0xFFD9643A), Color(0xFF8E3A22))),
                RoundedCornerShape(10.dp),
            )
            .padding(5.dp)
            .border(1.5.dp, Color(0x99FFF4E0), RoundedCornerShape(7.dp))
            .padding(horizontal = 22.dp, vertical = 8.dp),
    ) {
        Text(
            text.uppercase(),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Black,
            letterSpacing = 2.sp,
            color = StoreInk.Cream,
        )
    }
}

@Composable
internal fun StoreLoading() {
    Box(Modifier.fillMaxSize().background(StoreInk.Night), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
            StoreLightbox("Video Store")
            Text("Turning on the lights…", style = MaterialTheme.typography.bodyLarge, color = StoreInk.Dim)
        }
    }
}

@Composable
internal fun StoreTrouble(issue: StoreIssue, serverName: String?, onRetry: () -> Unit, onLeave: () -> Unit) {
    BackHandler(onBack = onLeave)
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { claim(first) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier.padding(64.dp),
        ) {
            StoreLightbox("Video Store")
            Text(
                issue.message(serverName),
                style = MaterialTheme.typography.titleMedium,
                color = StoreInk.Cream,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 520.dp).semantics { heading() },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (issue != StoreIssue.EMPTY) {
                    Button(onClick = onRetry, modifier = Modifier.focusRequester(first)) { Text("Try again") }
                }
                OutlinedButton(
                    onClick = onLeave,
                    modifier = if (issue == StoreIssue.EMPTY) Modifier.focusRequester(first) else Modifier,
                ) { Text("Leave") }
            }
        }
    }
}

internal fun StoreIssue.message(serverName: String?): String = when (this) {
    StoreIssue.OFFLINE -> "The store can't reach ${serverName ?: "the server"}. Check the connection and try again."
    StoreIssue.FAILED -> "The shelves couldn't be stocked. Check the connection and try again."
    StoreIssue.EMPTY -> "There are no movies or shows for this profile yet."
}

/**
 * The same shelves as a list: for a screen reader, and for a TV that turned out
 * not to draw the shop. OK opens a title, the Play key plays it, Left and Right
 * go from section to section, and so do the buttons above and, for a screen
 * reader, each row's own actions.
 */
@Composable
internal fun StoreListForm(content: StoreContent, viewModel: AppViewModel, offline: Boolean, undrawable: Boolean) {
    val door = viewModel.videoStore
    BackHandler { door.leave() }
    DisposableEffect(content) {
        val here = door.arrive(content) { null }
        onDispose { door.depart(content, here) }
    }
    val sections = content.store.shelfList
    val rows = remember(content) { StoreRows.of(sections) }
    var target by remember(content) { mutableIntStateOf(rows.start(door.listedId)) }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = maxOf(0, target - 1))
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var claimed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!claimed) claimed = claim(focus) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val resume by viewModel.resumeStates.collectAsStateWithLifecycle()
    val starting by door.starting.collectAsStateWithLifecycle()

    fun go(row: Int): Boolean {
        if (row < 0) return false
        target = row
        scope.launch {
            // With its heading.
            list.scrollToItem(maxOf(0, row - 1))
            claim(focus)
        }
        return true
    }

    Column(Modifier.fillMaxSize().padding(horizontal = Dimens.SafeHorizontal)) {
        Text(
            "Video Store",
            style = MaterialTheme.typography.headlineMedium,
            color = StoreInk.Cream,
            modifier = Modifier.padding(top = Dimens.SafeVertical).semantics { heading() },
        )
        val note = when {
            offline -> StoreRowWords.offlineNote(LocalCardSaves.current.hasAny)
            undrawable -> "This TV couldn't draw the store, so here are its shelves."
            else -> null
        }
        if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, color = StoreInk.Dim)
        if (sections.size > 1) {
            LazyRow(
                contentPadding = PaddingValues(vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.semantics { contentDescription = "Sections" },
            ) {
                items(sections.size, key = { sections[it].section.name }) { n ->
                    OutlinedButton(onClick = { go(rows.firstOf(n)) }) { Text("${sections[n].title} · ${sections[n].items.size}") }
                }
            }
        }
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(top = 12.dp, bottom = Dimens.SafeVertical + 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(
                rows.rows.size,
                key = { rows.rows[it].itemId ?: "section:${sections[rows.rows[it].section].section.name}" },
                contentType = { if (rows.rows[it].itemId == null) "heading" else "title" },
            ) { at ->
                val row = rows.rows[at]
                val section = sections[row.section]
                val id = row.itemId
                if (id == null) {
                    val also = section.includes.joinToString(", ") { it.displayName }
                    Text(
                        section.title + if (also.isEmpty()) "" else " (with $also)",
                        style = MaterialTheme.typography.titleLarge,
                        color = StoreInk.Glow,
                        modifier = Modifier.padding(top = if (at == 0) 0.dp else 18.dp, bottom = 6.dp).semantics { heading() },
                    )
                } else {
                    val item = content.items[id] ?: return@items
                    val fraction = resume[id]?.fraction ?: GridCardState.resumeFraction(item)
                    val mark = saveMarkOf(id)
                    val needs = needsServer(item, offline)
                    val words = remember(item, fraction, mark, needs, starting == id) {
                        StoreRowWords.of(item, fraction, mark, needs, starting == id)
                    }
                    val play = { door.play(content, id) }
                    ActionListItem(
                        onClick = { door.details(content, id) },
                        headlineContent = { Text(item.name) },
                        supportingContent = words.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
                        modifier = Modifier
                            .then(if (at == target) Modifier.focusRequester(focus) else Modifier)
                            .onFocusChanged { if (it.isFocused) door.listedId = id }
                            .onPlayKey(play)
                            .onKeyEvent {
                                val forward = when (it.key) {
                                    Key.DirectionRight -> !rtl
                                    Key.DirectionLeft -> rtl
                                    else -> return@onKeyEvent false
                                }
                                // At the ends too: there is nothing beside a row to move to.
                                if (it.type == KeyEventType.KeyDown) go(rows.jump(at, forward))
                                true
                            }
                            .semantics {
                                customActions = listOfNotNull(
                                    CustomAccessibilityAction(StoreRowWords.play(fraction)) { play(); true },
                                    rows.jump(at, true).takeIf { it >= 0 }?.let { to ->
                                        CustomAccessibilityAction("Next section") { go(to) }
                                    },
                                    rows.jump(at, false).takeIf { it >= 0 }?.let { to ->
                                        CustomAccessibilityAction("Previous section") { go(to) }
                                    },
                                )
                            },
                    )
                }
            }
        }
    }
}

private suspend fun claim(focus: FocusRequester): Boolean {
    repeat(20) {
        if (runCatching { focus.requestFocus() }.getOrDefault(false)) return true
        delay(50)
    }
    return false
}
