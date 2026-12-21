package app.finlet.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.android.AppGraph
import app.finlet.android.HomeRow
import app.finlet.android.ui.detail.rowEntry
import app.finlet.android.ui.home.EmptyHomePanel
import app.finlet.android.ui.home.HomeCardActions
import app.finlet.android.ui.home.HomeCardMenu
import app.finlet.android.ui.home.HomeFeatured
import app.finlet.android.ui.home.HomeFocus
import app.finlet.android.ui.home.HomeHero
import app.finlet.android.ui.home.HomePresentation
import app.finlet.android.ui.home.HomeSection
import app.finlet.android.ui.home.HeroCopy
import app.finlet.android.ui.home.LoadingHome
import app.finlet.android.ui.home.ShelfCaption
import app.finlet.android.ui.home.UnreachableBanner
import app.finlet.android.ui.home.UnreachableCopy
import app.finlet.android.ui.home.UnreachablePanel
import app.finlet.android.ui.home.onPlayKey
import app.finlet.android.ui.store.StoreHomeCard
import app.finlet.android.ui.store.storeCardCovers
import app.finlet.core.connection.ServerRecord
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.CollectionRow
import app.finlet.core.library.GridCardState
import app.finlet.core.playback.ResumeState
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What Home shows. Every list in it has been through the profile's gate. */
data class HomeState(
    val rows: List<HomeRow>,
    val collections: List<CollectionRow>,
    val resume: Map<String, ResumeState>,
    /** Did the server answer the last refresh; null before the first ends. */
    val answered: Boolean?,
    val checking: Boolean,
    val offline: Boolean,
    val server: ServerRecord?,
    val profileId: String?,
    val grownUp: Boolean,
    /** The Video Store may be entered. */
    val videoStore: Boolean = false,
)

/** What Home can ask for. One instance for the life of the screen. */
@Stable
class HomeActions(
    val visible: (List<MediaItem>) -> List<MediaItem>,
    val isShowBlocked: (seriesId: String) -> Boolean,
    val play: (MediaItem) -> Unit,
    val playFromBeginning: (MediaItem) -> Unit,
    val open: (MediaItem) -> Unit,
    val openShow: (MediaItem) -> Unit,
    val setWatched: (MediaItem, Boolean) -> Unit,
    val removeFromContinueWatching: (MediaItem) -> Unit,
    val surpriseMe: () -> Unit,
    val retry: () -> Unit,
    val changeServer: () -> Unit,
    val browse: () -> Unit,
    val search: () -> Unit,
    val watchSaved: () -> Unit,
    val openVideoStore: () -> Unit = {},
)

/**
 * Home, Google TV style: a full-bleed billboard, then shelves. OK plays a Keep
 * Watching or Next Up card and opens any other; Play/Pause plays either, and a
 * long press opens the card's menu.
 */
@Composable
fun HomeScreen(state: HomeState, actions: HomeActions, memory: UiMemory) {
    val home = memory.home
    val sections = remember(state.rows, state.collections, state.grownUp) {
        HomeSection.list(state.rows, state.collections, state.grownUp)
    }
    val presentation = HomePresentation.resolve(sections.isEmpty(), state.answered, state.offline)
    val today = HomeFeatured.daySeed(state.profileId)
    val saves = LocalCardSaves.current
    // Online none of this depends on what is saved, and none of it is read.
    val saved by remember(saves, state.offline, state.rows) {
        derivedStateOf { if (state.offline) state.savedOn(saves) else emptySet() }
    }
    val featured = remember(state.rows, state.resume, today, saved) {
        HomeFeatured.titles(
            rows = state.rows,
            // With no server, the billboard offers what will play.
            visible = { items ->
                val visible = actions.visible(items)
                if (saved.isEmpty()) visible else visible.filter { it.id in saved }
            },
            isUnstarted = { HomeFeatured.isUnstarted(it, state.resume[it.id]?.fraction) },
            seed = today,
        )
    }
    val banner = presentation == HomePresentation.CONTENT && (state.answered == false || (state.offline && state.answered != null))
    val scene = HomeFocus.Scene(
        presentation = presentation,
        sections = sections,
        hasHero = featured.isNotEmpty(),
        hasBanner = banner,
        hasSurprise = !state.grownUp,
        hasSaved = state.unreachableWithSaved(saves),
        hasStore = state.videoStore,
    )
    var menuFor by remember { mutableStateOf<Pair<MediaItem, HomeSection>?>(null) }

    HomeStartingFocus(scene, memory)
    HomeBackToTop(scene, memory)
    HomeFromBar(scene, memory)
    DisposableEffect(Unit) { onDispose { home.contentFocused = false } }

    Box(Modifier.fillMaxSize().onFocusChanged { home.contentFocused = it.hasFocus }) {
        when (presentation) {
            HomePresentation.LOADING -> LoadingHome()
            HomePresentation.UNREACHABLE -> UnreachablePanel(
                serverName = state.server?.name,
                address = UnreachableCopy.address(state.server),
                checking = state.checking,
                memory = memory,
                hasSaved = scene.hasSaved,
                kid = !state.grownUp,
                onRetry = actions.retry,
                onChangeServer = actions.changeServer,
                onWatchSaved = actions.watchSaved,
            )
            HomePresentation.EMPTY -> EmptyHomePanel(
                checking = state.checking,
                memory = memory,
                onRetry = actions.retry,
                onBrowse = actions.browse,
                onSearch = actions.search,
            )
            HomePresentation.CONTENT -> HomeContent(
                state = state,
                actions = actions,
                memory = memory,
                featured = featured,
                sections = sections,
                banner = banner,
                // Nothing to offer: no menu, rather than an empty one.
                onMenu = { item, section ->
                    if (!cardActions(item, section, state, actions, saves).isEmpty) menuFor = item to section
                },
            )
        }
    }

    menuFor?.let { (item, section) ->
        HomeCardMenu(
            item = item,
            actions = cardActions(item, section, state, actions, saves),
            onDismiss = { menuFor = null },
            onMoreInfo = { actions.open(item) },
            onGoToShow = { actions.openShow(item) },
            onPlayFromBeginning = { actions.playFromBeginning(item) },
            onSetWatched = { actions.setWatched(item, it) },
            onRemove = { actions.removeFromContinueWatching(item) },
        )
    }
}

private fun HomeState.savedOn(saves: CardSaves): Set<String> =
    rows.flatMap { it.items }.filter { saves.plays(it.id) }.mapTo(HashSet()) { it.id }

/** Only the unreachable panel asks, so only it follows what is saved. */
private fun HomeState.unreachableWithSaved(saves: CardSaves): Boolean =
    rows.isEmpty() && answered != null && (offline || answered == false) && saves.hasAny

/** How far into [item] this profile is: this TV's own position, else the server's. */
private fun Map<String, ResumeState>.fraction(item: MediaItem): Double? =
    this[item.id]?.fraction ?: GridCardState.resumeFraction(item)

private fun cardActions(
    item: MediaItem,
    section: HomeSection,
    state: HomeState,
    actions: HomeActions,
    saves: CardSaves,
): HomeCardActions =
    HomeCardActions.resolve(
        item = item,
        rowKind = section.row.kind,
        isPlayed = GridCardState.isPlayed(item),
        resumeFraction = state.resume.fraction(item),
        canEditWatchState = state.grownUp,
        offline = state.offline,
        showBlocked = item.seriesId?.let(actions.isShowBlocked) ?: true,
        okPlays = section.plays,
        saved = saves.plays(item.id),
    )

// —— Focus ——

/**
 * The first launch starts on the billboard's Play (or Try Again); coming back
 * from Detail or the player lands on the card that opened it; a card that
 * vanishes under the focus hands it to its neighbour. A plain tab switch
 * leaves focus on the tab bar.
 */
@Composable
private fun HomeStartingFocus(scene: HomeFocus.Scene, memory: UiMemory) {
    val home = memory.home

    suspend fun claim(key: String) {
        memory.focusHome(key, scene)
        for (wait in HomeFocus.CLAIM_DELAYS_MILLIS) {
            delay(wait)
            if (home.contentFocused) return
            memory.focusHome(key, scene)
        }
    }

    // Decided while composing the new scene: the card that is about to go
    // still has its focus now, and won't by the time an effect runs.
    val orphaned = remember(scene) {
        Snapshot.withoutReadObservation {
            val saved = memory.homeFocus.lastKey
            if (home.contentFocused && saved != null && saved !in scene) {
                HomeFocus.resolve(saved, scene, home.rowIndex, home.cardIndex)
            } else {
                null
            }
        }
    }
    LaunchedEffect(scene.presentation, scene.entry != null, memory.generation) {
        val entry = scene.entry ?: return@LaunchedEffect
        val returning = memory.consumeReturnToContent()
        when {
            !memory.homeIntroDone && scene.presentation == HomePresentation.CONTENT -> {
                memory.homeIntroDone = true
                claim(entry)
            }
            !memory.homeIntroDone && !home.panelClaimed -> {
                home.panelClaimed = true
                claim(entry)
            }
            returning -> HomeFocus.resolve(memory.homeFocus.lastKey, scene, home.rowIndex, home.cardIndex)?.let { claim(it) }
        }
    }
    LaunchedEffect(orphaned, scene) {
        // Focus the removal dropped may have fallen to the tab bar; take it back.
        orphaned?.let {
            memory.focusHome(it, scene)
            delay(120)
            if (!home.contentFocused) memory.focusHome(it, scene)
        }
    }
}

/** Scrolls to [key]'s card if it isn't on screen, then asks it to take focus. */
private suspend fun UiMemory.focusHome(key: String, scene: HomeFocus.Scene) {
    HomeFocus.parseCard(key)?.let { (rowKey, itemId) ->
        val rowIndex = scene.sections.indexOfFirst { it.key == rowKey }
        val cardIndex = scene.sections.getOrNull(rowIndex)?.row?.items?.indexOfFirst { it.id == itemId } ?: -1
        if (rowIndex >= 0 && homeList.layoutInfo.visibleItemsInfo.none { it.key == rowKey }) {
            homeList.scrollToItem(rowIndex + listOf(scene.hasHero, scene.hasBanner).count { it })
        }
        val row = homeRow(rowKey)
        if (cardIndex >= 0 && row.layoutInfo.visibleItemsInfo.let { it.isNotEmpty() && it.none { card -> card.key == itemId } }) {
            row.scrollToItem(cardIndex)
        }
    }
    homeFocus.focus(key)
}

/** Back from a shelf goes up to the billboard first; from there it leaves for the tab bar. */
@Composable
private fun HomeBackToTop(scene: HomeFocus.Scene, memory: UiMemory) {
    val scope = rememberCoroutineScope()
    val scrolled by remember(memory) {
        derivedStateOf {
            memory.home.contentFocused &&
                (memory.homeList.firstVisibleItemIndex > 0 || memory.homeList.firstVisibleItemScrollOffset > 0)
        }
    }
    BackHandler(enabled = scrolled && scene.presentation == HomePresentation.CONTENT) {
        scope.launch {
            // Straight there: scrolling through every shelf on the way would
            // compose each one for a frame.
            memory.homeList.scrollToItem(0)
            scene.entry?.let { memory.focusHome(it, scene) }
        }
    }
}

/** Down from the tab bar, which the focus search can't answer here. */
@Composable
private fun HomeFromBar(scene: HomeFocus.Scene, memory: UiMemory) {
    val scope = rememberCoroutineScope()
    DisposableEffect(scene, memory) {
        memory.home.fromBar = scene.belowBar?.let { target ->
            {
                scope.launch {
                    if (scene.presentation == HomePresentation.CONTENT) memory.homeList.scrollToItem(0)
                    memory.focusHome(target, scene)
                }
            }
        }
        onDispose { memory.home.fromBar = null }
    }
}

// —— Content ——

/** Where a focused card's top settles, so its shelf's title clears the bar. */
private val CARD_TOP = 160.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeContent(
    state: HomeState,
    actions: HomeActions,
    memory: UiMemory,
    featured: List<MediaItem>,
    sections: List<HomeSection>,
    banner: Boolean,
    onMenu: (MediaItem, HomeSection) -> Unit,
) {
    val context = LocalContext.current
    val enqueued = remember { mutableSetOf<String>() }
    val enqueue: (List<String?>) -> Unit = remember(context) {
        { urls ->
            urls.filterNotNull().forEach {
                AppGraph.imageLoader.enqueue(ImageRequest.Builder(context).data(it).build())
            }
        }
    }
    val rows = remember(sections) { sections.map { it.row } }
    val wideKeys = remember(sections) { sections.filter { it.wide }.mapTo(HashSet()) { it.key } }
    val prefetchAround: (Int, String?) -> Unit = remember(rows, state.offline) {
        { rowIndex, itemId ->
            if (!state.offline) {
                enqueue(
                    homePrefetchCards(rows, rowIndex, itemId).map { (row, item) ->
                        if (row.key in wideKeys) landscapeImageUrl(item) else posterImageUrl(item)
                    }.filter { it != null && enqueued.add(it) },
                )
            }
        }
    }
    LaunchedEffect(prefetchAround) {
        // The cards on screen are loading their own; asking again at once
        // would fetch each one twice.
        delay(800)
        prefetchAround(0, null)
    }

    val cardTop = with(LocalDensity.current) { CARD_TOP.toPx() }
    val spec = remember(memory, cardTop) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = when {
                // A billboard button shows the whole billboard.
                memory.home.heroFocused && memory.homeList.firstVisibleItemIndex == 0 ->
                    -memory.homeList.firstVisibleItemScrollOffset.toFloat()
                else -> offset - cardTop
            }
        }
    }
    val saves = LocalCardSaves.current
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
        LazyColumn(
            state = memory.homeList,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = if (featured.isEmpty()) Dimens.TopBarHeight + 8.dp else 0.dp,
                bottom = Dimens.SafeVertical + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(Dimens.RowGap),
        ) {
            if (featured.isNotEmpty()) {
                item("featured", contentType = "featured") {
                    HomeHero(
                        items = featured,
                        memory = memory,
                        offline = state.offline,
                        showSurpriseMe = !state.grownUp,
                        canSurprise = !state.offline || saves.hasAny,
                        resumeFraction = { state.resume.fraction(it) },
                        onPlay = actions.play,
                        onOpen = actions.open,
                        onSurpriseMe = actions.surpriseMe,
                        // Not deduplicated: art this size leaves the memory cache first.
                        prefetch = enqueue,
                    )
                }
            }
            if (banner) {
                item("banner", contentType = "banner") {
                    val hasSaved by remember(saves) { derivedStateOf { saves.hasAny } }
                    UnreachableBanner(state.server?.name, state.checking, memory, hasSaved, actions.retry)
                }
            }
            itemsIndexed(
                sections,
                key = { _, section -> section.key },
                contentType = { _, section -> if (section.wide) "wide-row" else "poster-row" },
            ) { rowIndex, section -> Column {
                HomeShelfRow(
                    section = section,
                    resume = state.resume,
                    offline = state.offline,
                    actions = actions,
                    memory = memory,
                    onMenu = onMenu,
                    onFocused = { cardIndex, item ->
                        memory.home.rowIndex = rowIndex
                        memory.home.cardIndex = cardIndex
                        prefetchAround(rowIndex, item.id)
                    },
                )
                // In the first shelf's own list item, so no other one's index moves.
                if (rowIndex == 0 && state.videoStore) {
                    val covers = remember(rows) { storeCardCovers(rows.drop(1).map { it.items } + rows.take(1).map { it.items }) }
                    StoreHomeCard(covers, memory, actions.openVideoStore)
                }
            } }
        }
    }
}

@Composable
private fun HomeShelfRow(
    section: HomeSection,
    resume: Map<String, ResumeState>,
    offline: Boolean,
    actions: HomeActions,
    memory: UiMemory,
    onMenu: (MediaItem, HomeSection) -> Unit,
    onFocused: (Int, MediaItem) -> Unit,
) {
    val rowFocus = rememberRowFocus(memory, "home:${section.key}")
    val firstId = section.row.items.firstOrNull()?.id
    Column {
        SectionTitle(section.title, Modifier.padding(start = Dimens.SafeHorizontal))
        PivotRow {
            LazyRow(
                state = memory.homeRow(section.key),
                // Re-entering a row returns to its last card; a fresh
                // entry starts at the first one.
                modifier = Modifier.rowEntry { rowFocus.target(firstId) },
                contentPadding = PaddingValues(horizontal = Dimens.SafeHorizontal),
                horizontalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            ) {
                itemsIndexed(
                    section.row.items,
                    key = { _, item -> item.id },
                    contentType = { _, _ -> if (section.wide) "wide" else "poster" },
                ) { index, item ->
                    val base = Modifier
                        .rowCard(rowFocus, item.id)
                        .restorableFocus(memory.homeFocus, HomeFocus.card(section.key, item.id))
                    if (section.isCollections) {
                        PosterCard(
                            item = item,
                            onClick = { actions.open(item) },
                            onFocused = { onFocused(index, item) },
                            dimmed = needsServer(item, offline),
                            resumeFraction = null,
                            spokenDetail = section.collectionCounts?.get(item.id)?.let { "$it titles" },
                            modifier = base,
                        )
                    } else {
                        HomeCard(
                            item = item,
                            section = section,
                            resume = resume,
                            offline = offline,
                            actions = actions,
                            onMenu = onMenu,
                            onFocused = { onFocused(index, item) },
                            modifier = base,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeCard(
    item: MediaItem,
    section: HomeSection,
    resume: Map<String, ResumeState>,
    offline: Boolean,
    actions: HomeActions,
    onMenu: (MediaItem, HomeSection) -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier,
) {
    val fraction = resume.fraction(item)
    val onClick = { if (section.plays) actions.play(item) else actions.open(item) }
    val onLongClick = { onMenu(item, section) }
    val playable = modifier.onPlayKey { actions.play(item) }
    val dimmed = needsServer(item, offline)
    if (section.wide) {
        WideMediaCard(
            item = item,
            onClick = onClick,
            onLongClick = onLongClick,
            onFocused = onFocused,
            dimmed = dimmed,
            caption = remember(item, fraction) { ShelfCaption.of(item, fraction) },
            resumeFraction = fraction,
            subTextLines = 2,
            spokenDetail = HeroCopy.runtimeText(item),
            modifier = playable,
        )
    } else {
        PosterCard(
            item = item,
            onClick = onClick,
            onLongClick = onLongClick,
            onFocused = onFocused,
            dimmed = dimmed,
            resumeFraction = fraction,
            modifier = playable,
        )
    }
}

/** The title's logo art when the server has one, else the title in type. */
@Composable
fun TitleTreatment(item: MediaItem, maxLogoHeight: Int, textStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.displaySmall) {
    val logo = rememberSavedArt(item, LogoArt) ?: logoImageUrl(item)
    val title: @Composable () -> Unit = {
        Text(item.name, style = textStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    if (logo == null) {
        title()
    } else {
        SubcomposeAsyncImage(
            model = logo,
            contentDescription = item.name,
            contentScale = ContentScale.Fit,
            alignment = Alignment.CenterStart,
            modifier = Modifier.heightIn(max = maxLogoHeight.dp).widthIn(max = 360.dp),
            error = { title() },
            loading = { title() },
        )
    }
}
