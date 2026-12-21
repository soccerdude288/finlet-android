package app.finlet.android.ui.search

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.SuggestionChip
import androidx.tv.material3.Text
import app.finlet.android.CardAction
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.FinletIcons
import app.finlet.android.ui.MessageState
import app.finlet.android.ui.PivotRow
import app.finlet.android.ui.PosterCard
import app.finlet.android.ui.SectionTitle
import app.finlet.android.ui.TvTextField
import app.finlet.android.ui.UiMemory
import app.finlet.android.ui.grid.CardMenu
import app.finlet.android.ui.needsServer
import app.finlet.android.ui.restorableFocus
import app.finlet.android.ui.stopAtRowEnd
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.GridCardState
import app.finlet.core.search.KidSuggestions
import app.finlet.core.search.SearchGroup
import app.finlet.core.search.SearchSection
import kotlinx.coroutines.delay

/** What Search shows; all of it one profile's. */
data class SearchState(
    /** Who the gate judges for: another one filters every list again. */
    val gate: Any?,
    val isKid: Boolean,
    val query: String = "",
    val results: List<MediaItem> = emptyList(),
    val error: String? = null,
    val busy: Boolean = false,
    val library: List<MediaItem> = emptyList(),
    val libraryLoaded: Boolean = false,
    val recentActivity: List<MediaItem> = emptyList(),
    val recentSearches: List<String> = emptyList(),
    val favorites: Set<String> = emptySet(),
    val offline: Boolean,
)

/** What Search can ask for. One instance for the life of the screen. */
@Stable
class SearchActions(
    val visible: (List<MediaItem>) -> List<MediaItem>,
    val search: (String) -> Unit,
    val retry: () -> Unit,
    val open: (MediaItem) -> Unit,
    val openGenre: (String) -> Unit,
    val openPerson: (MediaItem) -> Unit,
    val recordSearch: (String) -> Unit,
    val clearRecentSearches: () -> Unit,
    val cardActions: (MediaItem) -> List<CardAction>,
    val performCardAction: (CardAction, MediaItem) -> Unit,
)

/**
 * Search. A kid gets picture-first suggestions before typing and big posters
 * grouped Shows / Movies; a grown-up gets recent searches and results grouped
 * Movies / Shows / Episodes / People / Collections. Everything drawn goes
 * through [SearchActions.visible] here, on top of the store's own gate.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SearchScreen(
    state: SearchState,
    actions: SearchActions,
    memory: UiMemory,
    /** Opens the system speech recognizer; null when the TV has none. */
    onVoiceSearch: (() -> Unit)? = null,
) {
    val search = memory.search
    val focus = search.focus
    val term = state.query.trim()
    val sections = remember(state.results, state.gate) {
        SearchGroup.grouped(actions.visible(state.results), kid = state.isKid)
    }
    val suggestions = remember(state.library, state.recentActivity, state.favorites, state.gate) {
        if (state.isKid) {
            KidSuggestions.build(actions.visible(state.library), state.recentActivity, state.favorites)
        } else {
            KidSuggestions()
        }
    }
    val rows = remember(term, sections, suggestions, state.recentSearches, state.isKid) {
        searchRows(term, state.isKid, sections, suggestions, state.recentSearches)
    }
    val notice = searchNotice(state.query, sections.isNotEmpty(), state.error, state.busy)
    val inlineFailure = (notice as? SearchNotice.Failed)?.takeIf { rows.isNotEmpty() }
    val headerItems = if (inlineFailure != null) 2 else 1
    val firstResult = sections.firstOrNull()?.let { SearchFocus.key("search-${it.group.key}", it.items.first().id) }
    var menuItem by remember { mutableStateOf<MediaItem?>(null) }
    // The query of a kid's picked tile: its titles are what they want next.
    var goToResultsOf by remember { mutableStateOf<String?>(null) }
    // Read while composing: the side effect below has run by the time any
    // launched effect does.
    val before = remember(rows) { search.rows }

    LaunchedEffect(term) { search.startRowsFor(term) }

    // Back from Detail, a grid or a person's page: the card that opened it.
    LaunchedEffect(Unit) {
        if (memory.consumeReturnToContent()) {
            search.focusOn(SearchFocus.resolve(focus.lastKey, rows, before), rows, headerItems)
        }
    }
    // Decided while composing the new rows: a card about to go (an unhearted
    // favorite) still has its focus now, and won't by the time an effect runs.
    val orphaned = remember(rows) {
        Snapshot.withoutReadObservation {
            focus.lastKey
                ?.takeIf { search.contentFocused && SearchFocus.isCard(it) && SearchFocus.place(it, rows) == null }
                ?.let { SearchFocus.resolve(it, rows, before) }
        }
    }
    LaunchedEffect(orphaned, rows) {
        orphaned?.let {
            search.focusOn(it, rows, headerItems)
            delay(120)
            if (!search.contentFocused) search.focusOn(it, rows, headerItems)
        }
    }
    SideEffect { search.rows = rows }
    DisposableEffect(Unit) { onDispose { search.contentFocused = false } }
    LaunchedEffect(goToResultsOf, term, firstResult) {
        if (goToResultsOf == term && firstResult != null) {
            goToResultsOf = null
            search.focusOn(firstResult, rows, headerItems)
        }
    }

    /** What has focus is about to go: park it on the box first. */
    fun parkFocus() {
        search.list.requestScrollToItem(0)
        focus.noteFocused(SearchFocus.FIELD)
        focus.focus(SearchFocus.FIELD)
    }

    val onOpen: (MediaItem, String) -> Unit = { item, key ->
        focus.noteFocused(key)
        if (!state.isKid && term.isNotEmpty()) actions.recordSearch(term)
        if (item.type == JellyfinItemType.PERSON) actions.openPerson(item) else actions.open(item)
    }
    val onMenu: (MediaItem, String) -> Unit = { item, key ->
        focus.noteFocused(key)
        if (actions.cardActions(item).isNotEmpty()) menuItem = item
    }
    val retry = {
        parkFocus()
        actions.retry()
    }

    LazyColumn(
        state = search.list,
        // Right from the box, or from the end of a short row, must not escape
        // up to the Settings gear (audit P2). Up still reaches the tab bar.
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { search.contentFocused = it.hasFocus }
            .focusProperties {
                onExit = {
                    if (requestedFocusDirection == FocusDirection.Right || requestedFocusDirection == FocusDirection.Left) {
                        cancelFocusChange()
                    }
                }
            }
            .focusGroup(),
        contentPadding = PaddingValues(top = 8.dp, bottom = Dimens.SafeVertical + 24.dp),
        verticalArrangement = Arrangement.spacedBy(if (state.isKid) 28.dp else 22.dp),
    ) {
        item(key = "field") {
            SearchField(
                state = state,
                search = search,
                onQueryChange = actions.search,
                onImeSearch = { if (firstResult != null) focus.focus(firstResult) },
                onClear = {
                    parkFocus()
                    actions.search("")
                },
                onVoiceSearch = onVoiceSearch,
            )
        }
        if (inlineFailure != null) {
            item(key = "inline-failed") {
                Row(
                    modifier = Modifier.padding(horizontal = Dimens.SafeHorizontal),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        inlineFailure.message,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = retry) { Text("Try again") }
                }
            }
        }
        if (rows.isEmpty()) {
            item(key = "message") {
                SearchMessage(state, notice, hasMicrophone = onVoiceSearch != null, onRetry = retry)
            }
        }
        items(rows, key = { it.key }, contentType = { it::class }) { row ->
            SearchShelf(row, search, gap = if (state.isKid) 20.dp else Dimens.CardGap) {
                when (row) {
                    is SearchRow.Results -> resultCards(row, state.isKid, state.offline, search, onOpen, onMenu)
                    is SearchRow.Posters -> items(row.items, key = { it.id }) { item ->
                        val key = SearchFocus.key(row.key, item.id)
                        KidSearchPosterCard(
                            item = item,
                            onClick = { onOpen(item, key) },
                            onLongClick = { onMenu(item, key) },
                            dimmed = needsServer(item, state.offline),
                            modifier = Modifier.restorableFocus(focus, key),
                        )
                    }
                    is SearchRow.Franchises -> items(row.tiles, key = { it.key }) { franchise ->
                        KidSearchTileCard(
                            title = franchise.name,
                            artwork = franchise.items.first(),
                            // Searching the name shows the whole family, matched locally.
                            onClick = {
                                parkFocus()
                                goToResultsOf = franchise.name
                                actions.search(franchise.name)
                            },
                            modifier = Modifier.restorableFocus(focus, SearchFocus.key(row.key, franchise.key)),
                        )
                    }
                    is SearchRow.Genres -> items(row.tiles, key = { it.name }) { genre ->
                        val key = SearchFocus.key(row.key, genre.name)
                        KidSearchTileCard(
                            title = genre.name,
                            artwork = genre.artwork,
                            onClick = {
                                focus.noteFocused(key)
                                actions.openGenre(genre.name)
                            },
                            modifier = Modifier.restorableFocus(focus, key),
                        )
                    }
                    is SearchRow.Recents -> recentChips(
                        row = row,
                        search = search,
                        onPick = {
                            parkFocus()
                            actions.search(it)
                        },
                        onClear = {
                            parkFocus()
                            actions.clearRecentSearches()
                        },
                    )
                }
            }
        }
    }

    menuItem?.let { item ->
        CardMenu(
            item = item,
            actions = actions.cardActions(item),
            offline = state.offline,
            onAction = { actions.performCardAction(it, item) },
            onDismiss = { menuItem = null },
        )
    }
}

/** Scrolls to [key] if it isn't on screen, then asks it to take focus. */
private suspend fun SearchMemory.focusOn(key: String, rows: List<SearchRow>, headerItems: Int) {
    val place = SearchFocus.place(key, rows)
    if (place == null) {
        list.scrollToItem(0)
    } else {
        val row = rows[place.row]
        if (list.layoutInfo.visibleItemsInfo.none { it.key == row.key }) list.scrollToItem(headerItems + place.row)
        val cards = row(row.key)
        if (cards.layoutInfo.visibleItemsInfo.let { it.isNotEmpty() && it.none { card -> card.index == place.card } }) {
            cards.scrollToItem(place.card)
        }
    }
    focus.focus(key)
}

@Composable
private fun SearchField(
    state: SearchState,
    search: SearchMemory,
    onQueryChange: (String) -> Unit,
    onImeSearch: () -> Unit,
    onClear: () -> Unit,
    onVoiceSearch: (() -> Unit)?,
) {
    val focus = search.focus
    val clearFocus = remember { FocusRequester() }
    val hasClear = state.query.isNotEmpty()
    Row(
        modifier = Modifier.padding(horizontal = Dimens.SafeHorizontal),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (onVoiceSearch != null) {
            // Say a title instead of spelling it with the D-pad.
            IconButton(
                onClick = onVoiceSearch,
                modifier = Modifier
                    .restorableFocus(focus, SearchFocus.VOICE)
                    .focusProperties {
                        left = FocusRequester.Cancel
                        start = FocusRequester.Cancel
                    }
                    .semantics { contentDescription = "Search by voice" },
            ) {
                Icon(FinletIcons.Mic, contentDescription = null, modifier = Modifier.size(28.dp))
            }
        } else {
            Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(28.dp))
        }
        TvTextField(
            value = state.query,
            onValueChange = onQueryChange,
            label = if (state.isKid) "Find a show or movie" else "Movies, shows, episodes and people",
            imeAction = ImeAction.Search,
            onImeAction = onImeSearch,
            modifier = Modifier
                .width(520.dp)
                .restorableFocus(focus, SearchFocus.FIELD)
                .focusProperties {
                    val nextRight = if (hasClear) clearFocus else FocusRequester.Cancel
                    right = nextRight
                    end = nextRight
                    if (onVoiceSearch == null) {
                        left = FocusRequester.Cancel
                        start = FocusRequester.Cancel
                    }
                },
        )
        if (hasClear) {
            IconButton(
                onClick = onClear,
                modifier = Modifier
                    .focusRequester(clearFocus)
                    .restorableFocus(focus, SearchFocus.CLEAR)
                    .focusProperties {
                        right = FocusRequester.Cancel
                        end = FocusRequester.Cancel
                    }
                    .semantics { contentDescription = "Clear search" },
            ) {
                Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(24.dp))
            }
        }
    }
}

/** In place of rows: still looking, nothing found, or nothing typed yet. */
@Composable
private fun SearchMessage(state: SearchState, notice: SearchNotice, hasMicrophone: Boolean, onRetry: () -> Unit) {
    val modifier = Modifier.padding(horizontal = Dimens.SafeHorizontal)
    when (notice) {
        SearchNotice.Searching -> LoadingText("Searching…", modifier)
        is SearchNotice.Failed -> MessageState(
            title = "Search didn't work",
            message = notice.message,
            actionLabel = "Try again",
            onAction = onRetry,
            modifier = modifier,
        )
        is SearchNotice.Empty -> if (state.isKid) {
            MessageState(
                title = "Nothing Called “${notice.query}”",
                message = if (state.offline) {
                    "There's no internet, so only saved shows and movies can be found."
                } else if (hasMicrophone) {
                    "Try another word, or press the microphone button and say it."
                } else {
                    "Try another word."
                },
                modifier = modifier,
            )
        } else {
            MessageState(
                title = "No results for “${notice.query}”",
                message = if (state.offline) {
                    "With no connection, only titles saved on this TV are searched."
                } else {
                    "Try a different word, or check the spelling."
                },
                modifier = modifier,
            )
        }
        SearchNotice.None -> when {
            !state.isKid -> MessageState(
                title = "Search",
                message = if (hasMicrophone) {
                    "Movies, shows, episodes, people and collections. Press the microphone to speak or OK on the box to type."
                } else {
                    "Movies, shows, episodes, people and collections."
                },
                modifier = modifier,
            )
            !state.libraryLoaded -> LoadingText("Loading…", modifier)
            else -> MessageState(
                title = "What Do You Want to Watch?",
                message = if (hasMicrophone) {
                    "Type a name, or press the microphone button and say it."
                } else {
                    "Press OK on the box to type a name."
                },
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun LoadingText(text: String, modifier: Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

@Composable
private fun SearchShelf(
    row: SearchRow,
    search: SearchMemory,
    gap: Dp,
    content: LazyListScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        SectionTitle(row.title, Modifier.padding(horizontal = Dimens.SafeHorizontal))
        PivotRow {
            LazyRow(
                state = search.row(row.key),
                modifier = Modifier.stopAtRowEnd(),
                contentPadding = PaddingValues(horizontal = Dimens.SafeHorizontal),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.Top,
                content = content,
            )
        }
    }
}

private fun LazyListScope.resultCards(
    row: SearchRow.Results,
    isKid: Boolean,
    offline: Boolean,
    search: SearchMemory,
    onOpen: (MediaItem, String) -> Unit,
    onMenu: (MediaItem, String) -> Unit,
) {
    val section: SearchSection = row.section
    items(section.items, key = { it.id }) { item ->
        val key = SearchFocus.key(row.key, item.id)
        val modifier = Modifier.restorableFocus(search.focus, key)
        when {
            isKid -> KidSearchPosterCard(
                item = item,
                onClick = { onOpen(item, key) },
                onLongClick = { onMenu(item, key) },
                watched = GridCardState.isPlayed(item),
                dimmed = needsServer(item, offline),
                modifier = modifier,
            )
            section.group == SearchGroup.PEOPLE -> PersonSearchCard(
                item = item,
                onClick = { onOpen(item, key) },
                modifier = modifier,
            )
            section.group == SearchGroup.EPISODES -> EpisodeSearchCard(
                item = item,
                onClick = { onOpen(item, key) },
                onLongClick = { onMenu(item, key) },
                dimmed = needsServer(item, offline),
                modifier = modifier,
            )
            else -> PosterCard(
                item = item,
                onClick = { onOpen(item, key) },
                onLongClick = { onMenu(item, key) },
                dimmed = needsServer(item, offline),
                modifier = modifier,
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
private fun LazyListScope.recentChips(
    row: SearchRow.Recents,
    search: SearchMemory,
    onPick: (String) -> Unit,
    onClear: () -> Unit,
) {
    items(row.terms, key = { "term:$it" }) { term ->
        SuggestionChip(
            onClick = { onPick(term) },
            modifier = Modifier.restorableFocus(search.focus, SearchFocus.key(row.key, term)),
        ) { Text(term) }
    }
    item(key = "clear") {
        OutlinedButton(onClick = onClear) { Text("Clear") }
    }
}
