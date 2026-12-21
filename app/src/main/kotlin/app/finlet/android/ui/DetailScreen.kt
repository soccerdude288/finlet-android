package app.finlet.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import app.finlet.android.AppGraph
import app.finlet.android.AppViewModel
import app.finlet.android.DetailCopy
import app.finlet.android.DetailData
import app.finlet.android.chooseVersion
import app.finlet.android.download.isSavable
import app.finlet.android.openPerson
import app.finlet.android.openSeries
import app.finlet.android.openStudio
import app.finlet.android.playFromBeginning
import app.finlet.android.ui.detail.CastRow
import app.finlet.android.ui.detail.ChipRow
import app.finlet.android.ui.detail.DetailActionCallbacks
import app.finlet.android.ui.detail.DetailActionRow
import app.finlet.android.ui.detail.DetailActionState
import app.finlet.android.ui.detail.DetailKeys
import app.finlet.android.ui.detail.DetailMemories
import app.finlet.android.ui.detail.DetailMemory
import app.finlet.android.ui.detail.DetailScrollSpec
import app.finlet.android.ui.detail.DetailsPanel
import app.finlet.android.ui.detail.EpisodeMenu
import app.finlet.android.ui.detail.EpisodesSection
import app.finlet.android.ui.detail.ExtrasRow
import app.finlet.android.ui.detail.HeroBackdrop
import app.finlet.android.ui.detail.HeroTextWidth
import app.finlet.android.ui.detail.HeroTitle
import app.finlet.android.ui.detail.LoadingLine
import app.finlet.android.ui.detail.PosterRow
import app.finlet.android.ui.detail.SaveAction
import app.finlet.android.ui.detail.SavedCopyNote
import app.finlet.android.ui.detail.VersionPanel
import app.finlet.android.ui.detail.WithScrollSpec
import app.finlet.android.ui.detail.YouTubeApp
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.DetailHeroArtResolver
import app.finlet.core.library.DetailLogic
import app.finlet.core.library.DetailPlayTargets
import app.finlet.core.library.PlayPress
import app.finlet.core.library.TrailerRoute
import app.finlet.core.playback.ResumeState
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One title's page; a page opened from it, and the way back, are new ones. */
@Composable
fun DetailScreen(
    data: DetailData,
    viewModel: AppViewModel,
    memories: DetailMemories,
    themeSongUrl: String?,
    speakTitle: Boolean,
) {
    ThemeMusicEffect(themeSongUrl)
    if (speakTitle) {
        val context = LocalContext.current
        val title = data.item?.name
        LaunchedEffect(data.routeId, title) { if (!title.isNullOrBlank()) ReadAloud.speak(title, context) }
    }
    key(data.routeId) {
        val item = data.item
        if (data.unavailable || item == null) {
            NotAvailable(onBack = viewModel::closeDetail)
        } else {
            DetailPage(item, data, viewModel, memories.page(data.routeId))
        }
    }
}

/** Blocked for this profile, or gone: the same words, so neither tells. */
@Composable
private fun NotAvailable(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val back = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        repeat(20) {
            if (runCatching { back.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            delay(30)
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        MessageState(
            title = "Not Available",
            message = "This title isn't on the server, or isn't allowed for this profile.",
            actionLabel = "Back",
            onAction = onBack,
            actionFocus = back,
        )
    }
}

private enum class DetailPanel { DETAILS, VERSIONS }

@Composable
private fun DetailPage(item: MediaItem, data: DetailData, viewModel: AppViewModel, memory: DetailMemory) {
    val profile by viewModel.session.profile.collectAsStateWithLifecycle()
    val effectiveAddress by viewModel.session.effectiveAddress.collectAsStateWithLifecycle()
    val resume by viewModel.resumeStates.collectAsStateWithLifecycle()
    val isGrownUp = profile?.isGrownUp == true
    val kid = !isGrownUp
    val offline = effectiveAddress == null
    var menuEpisode by remember { mutableStateOf<MediaItem?>(null) }
    var panel by remember { mutableStateOf<DetailPanel?>(null) }
    BackHandler(enabled = menuEpisode == null && panel == null, onBack = viewModel::closeDetail)

    // Play on the first visit, then wherever this page was left.
    remember(memory) { memory.also { it.focus.restore(fallback = DetailKeys.PLAY) } }
    LaunchedEffect(Unit) {
        delay(700)
        // What had focus is gone (Start Over, after it was used).
        if (memory.focus.pendingKey == null) return@LaunchedEffect
        memory.list.scrollToItem(0)
        memory.focus.focus(DetailKeys.PLAY)
    }

    // With no server, Play looks among what is saved.
    val saves = LocalCardSaves.current
    fun List<MediaItem>.here() = if (offline) filter { saves.plays(it.id) } else this
    val playableEpisodes = if (item.isSeries) data.episodes.here() else emptyList()
    val seriesTarget = remember(playableEpisodes, resume) {
        if (item.isSeries) DetailPlayTargets.seriesTarget(playableEpisodes, resume::get) else null
    }
    val playTarget = when {
        item.isSeries -> seriesTarget
        item.isCollection -> DetailPlayTargets.collectionPlayTarget(data.members.here())
        else -> item
    }
    val playNeedsServer = needsServer(item, offline)

    // A press before the children land is kept, and honoured when they do.
    var playHeld by remember { mutableStateOf(false) }
    val press = DetailLogic.playPress(
        item = item,
        known = !data.isShell,
        target = playTarget,
        loading = data.episodesLoading || data.membersLoading,
    )
    LaunchedEffect(playHeld, press) {
        if (playHeld && press is PlayPress.Start) {
            playHeld = false
            viewModel.play(press.item)
        }
    }

    val heroArt = remember(item, data.heroAncestor) { DetailHeroArtResolver.resolve(item, data.heroAncestor) }
    // A shell hasn't passed the kid gate: not even its art is asked for.
    val savedHero = rememberSavedArt(item, HeroArt)
    val heroUrl: Any? = if (data.isShell) null else savedHero ?: AppGraph.client.imageUrl(heroArt.itemId, heroArt.kind, heroArt.tag, 1440)
    PrefetchDetailArtwork(data, seriesTarget)

    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var heroHeight by remember { mutableIntStateOf(0) }
    val rowGap = with(density) { PageRowGap.roundToPx() }
    val scrollSpec = remember(memory) {
        with(density) { DetailScrollSpec(memory.list, lead = 72.dp.toPx(), trail = 88.dp.toPx()) }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        HeroBackdrop(
            url = heroUrl,
            blurHash = if (data.isShell) null else heroArt.blurHash,
            isSeries = item.isSeries,
            // The art leaves with the hero, so rows below never sit on it.
            // Read in the layer block: scrolling moves a layer, nothing else.
            modifier = Modifier.align(Alignment.TopEnd).graphicsLayer {
                val list = memory.list
                translationY = when (list.firstVisibleItemIndex) {
                    0 -> -list.firstVisibleItemScrollOffset.toFloat()
                    1 -> -(heroHeight + rowGap + list.firstVisibleItemScrollOffset).toFloat()
                    else -> -size.height
                }
            },
        )
        WithScrollSpec(scrollSpec) {
            LazyColumn(
                state = memory.list,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = if (item.isSeries) 36.dp else 44.dp, bottom = 48.dp),
                verticalArrangement = Arrangement.spacedBy(PageRowGap),
            ) {
                item("hero") {
                    Column(
                        Modifier
                            .onSizeChanged { heroHeight = it.height }
                            .onFocusChanged {
                                val entered = it.hasFocus && !scrollSpec.heroFocused
                                scrollSpec.heroFocused = it.hasFocus
                                // Coming up from a row shows the whole hero.
                                if (entered && memory.list.canScrollBackward) {
                                    scope.launch { memory.list.animateScrollToItem(0) }
                                }
                            }
                            .heightIn(min = if (item.isSeries) 0.dp else 368.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
                    ) {
                        if (!data.isShell) {
                            Column(
                                Modifier
                                    .padding(start = Dimens.SafeHorizontal + 8.dp)
                                    .widthIn(max = HeroTextWidth),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                HeroTitle(item, data, resume[item.id], offline)
                                item.overview?.takeIf { it.isNotBlank() }?.let {
                                    Text(
                                        it,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = if (item.isSeries) 2 else 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        val context = LocalContext.current
                        val trailer = remember(data.localTrailers, item.remoteTrailers, isGrownUp, offline) {
                            if (offline) {
                                null
                            } else {
                                TrailerRoute.resolve(data.localTrailers, item.remoteTrailers, isGrownUp) {
                                    YouTubeApp.intent(context, it) != null
                                }
                            }
                        }
                        DetailActionRow(
                            data = data,
                            state = DetailActionState(
                                playLabel = DetailLogic.playLabel(item, seriesTarget, resume::get),
                                playHeld = playHeld,
                                playNeedsServer = playNeedsServer && !data.isShell,
                                startOver = DetailLogic.startOverTarget(item, seriesTarget, resume::get),
                                trailer = trailer,
                                version = chosenVersion(data, viewModel)?.label,
                                showWatched = isGrownUp && !data.isShell,
                                showDetails = DetailLogic.wantsDetails(
                                    item, isGrownUp, data.mediaInfo?.chips.orEmpty(),
                                ),
                            ),
                            focus = memory.focus,
                            save = if (data.isShell || !item.isSavable) null else { modifier ->
                                SaveAction(
                                    item = item,
                                    children = when {
                                        item.isSeries -> data.episodes
                                        item.isCollection -> data.members
                                        else -> emptyList()
                                    },
                                    childrenKnown = !data.episodesLoading && !data.membersLoading && !data.loadedOffline,
                                    viewModel = viewModel,
                                    offline = offline,
                                    kid = kid,
                                    modifier = modifier,
                                )
                            },
                            on = DetailActionCallbacks(
                                onPlay = {
                                    when (press) {
                                        is PlayPress.Start -> viewModel.play(press.item)
                                        PlayPress.Hold -> playHeld = true
                                    }
                                },
                                onStartOver = viewModel::playFromBeginning,
                                onTrailer = { route ->
                                    when (route) {
                                        is TrailerRoute.Local -> viewModel.play(route.trailer)
                                        // Asked again on press: it leaves the app.
                                        is TrailerRoute.YouTube -> if (isGrownUp) {
                                            val opened = YouTubeApp.intent(context, route.videoId)
                                                ?.let { runCatching { context.startActivity(it) }.isSuccess }
                                            if (opened != true) viewModel.error.value = "Couldn't open YouTube."
                                        }
                                    }
                                },
                                onOpenSeries = { viewModel.openSeries(item) },
                                onVersion = { panel = DetailPanel.VERSIONS },
                                onFavorite = viewModel::toggleFavorite,
                                onWatched = { viewModel.setPlayed(!data.isPlayed, item) },
                                onDetails = { panel = DetailPanel.DETAILS },
                            ),
                            modifier = Modifier.padding(start = Dimens.SafeHorizontal + 8.dp),
                        )
                        SavedCopyNote(item, data, viewModel)
                    }
                }
                rows(
                    item = item,
                    data = data,
                    viewModel = viewModel,
                    memory = memory,
                    resume = resume,
                    seriesTarget = seriesTarget,
                    kid = kid,
                    offline = offline,
                    onMenu = { menuEpisode = it },
                )
            }
        }

        menuEpisode?.let { episode ->
            EpisodeMenu(
                episode = episode,
                isGrownUp = isGrownUp,
                onDismiss = { menuEpisode = null },
                onDetails = { menuEpisode = null; viewModel.openDetail(episode) },
                onPlay = { menuEpisode = null; viewModel.play(episode) },
                onToggleWatched = {
                    menuEpisode = null
                    viewModel.setPlayed(played = episode.userData?.played != true, item = episode)
                },
            )
        }
        when (panel) {
            DetailPanel.DETAILS -> DetailsPanel(
                item = item,
                facts = (listOfNotNull(item.officialRating?.takeIf { it.isNotEmpty() }) +
                    DetailLogic.metaParts(item, data.episodes.size, data.members.size)).joinToString("  ·  "),
                isGrownUp = isGrownUp,
                mediaChips = data.mediaInfo?.chips.orEmpty(),
                onDismiss = { panel = null },
            )
            DetailPanel.VERSIONS -> VersionPanel(
                versions = data.versions,
                selectedId = chosenVersion(data, viewModel)?.id,
                onChoose = {
                    panel = null
                    viewModel.chooseVersion(data, it.id)
                },
                onDismiss = { panel = null },
            )
            null -> Unit
        }
    }
}

private val PageRowGap = 20.dp

private fun androidx.compose.foundation.lazy.LazyListScope.rows(
    item: MediaItem,
    data: DetailData,
    viewModel: AppViewModel,
    memory: DetailMemory,
    resume: Map<String, ResumeState>,
    seriesTarget: MediaItem?,
    kid: Boolean,
    offline: Boolean,
    onMenu: (MediaItem) -> Unit,
) {
    if (data.isShell) return
    if (item.isSeries) {
        item("episodes") {
            RetryFocus(data.episodesFailed && !offline, memory)
            EpisodesSection(
                data = data,
                target = seriesTarget,
                resume = resume,
                kid = kid,
                offline = offline,
                memory = memory,
                onPlay = viewModel::play,
                onMenu = onMenu,
                onSelectSeason = viewModel::selectSeason,
                onRetry = viewModel::retryEpisodes,
            )
        }
    }
    if (item.isCollection) {
        item("collection") {
            RetryFocus(data.membersFailed && !offline, memory)
            CollectionSection(data, resume, kid, offline, memory, viewModel)
        }
    }
    // Offline their pages list what is saved.
    val studios = item.studios.orEmpty().distinctBy { it.id }.take(2)
    val genres = item.genres.orEmpty().distinct()
    if (studios.isNotEmpty() || genres.isNotEmpty()) {
        item("chips") {
            ChipRow(studios, genres, memory, onStudio = viewModel::openStudio, onGenre = viewModel::openGenreGrid)
        }
    }
    items(data.collectionRows, key = { "part:${it.boxSet.id}" }) { row ->
        PosterRow("part:${row.boxSet.id}", row.title, row.members, memory, resume, offline, viewModel::openDetail)
    }
    if (data.extras.isNotEmpty()) {
        item("extras") { ExtrasRow(data.extras, memory, resume, offline, viewModel::play) }
    }
    if (data.similar.isNotEmpty()) {
        item("similar") {
            PosterRow("similar", "More like this", data.similar, memory, resume, offline, viewModel::openDetail)
        }
    }
    // Grown-up row, which also keeps kids off person pages.
    if (!kid && data.people.isNotEmpty()) {
        item("cast") { CastRow(data.people, memory, viewModel::openPerson) }
    }
}

@Composable
private fun CollectionSection(
    data: DetailData,
    resume: Map<String, ResumeState>,
    kid: Boolean,
    offline: Boolean,
    memory: DetailMemory,
    viewModel: AppViewModel,
) {
    when {
        data.members.isNotEmpty() ->
            PosterRow("members", "In this collection", data.members, memory, resume, offline, viewModel::openDetail)
        data.membersFailed && !offline -> Row(
            Modifier.padding(horizontal = Dimens.SafeHorizontal),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(DetailCopy.collectionFailed(kid))
            OutlinedButton(
                onClick = viewModel::retryCollectionMembers,
                modifier = Modifier.restorableFocus(memory.focus, DetailKeys.RETRY),
            ) { Text(if (data.membersLoading) "Retrying…" else "Try again") }
        }
        data.membersLoading -> LoadingLine(DetailCopy.collectionLoading(kid))
        else -> Text(
            if (offline) DetailCopy.collectionNotSaved(kid) else DetailCopy.collectionEmpty(kid),
            Modifier.padding(horizontal = Dimens.SafeHorizontal),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Try again goes away when it works; focus moves to Play, not nowhere. */
@Composable
private fun RetryFocus(failed: Boolean, memory: DetailMemory) {
    var wasFailed by remember { mutableStateOf(failed) }
    LaunchedEffect(failed) {
        if (wasFailed && !failed && memory.focus.lastKey == DetailKeys.RETRY) memory.focus.focus(DetailKeys.PLAY)
        wasFailed = failed
    }
}

/** The version Play will use: the stored choice, while the server has it. */
@Composable
private fun chosenVersion(data: DetailData, viewModel: AppViewModel): app.finlet.core.playback.MediaVersion? {
    if (data.versions.size < 2) return null
    val preferred by viewModel.preferredVersions.collectAsStateWithLifecycle()
    val stored = preferred[data.item?.id]
    return data.versions.firstOrNull { it.id == stored } ?: data.versions.first()
}

@Composable
fun MenuItem(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    ActionListItem(
        enabled = enabled,
        onClick = onClick,
        headlineContent = { Text(text) },
        modifier = modifier,
    )
}

/** The rail around its target and the first posters below, not everything. */
@Composable
private fun PrefetchDetailArtwork(data: DetailData, seriesTarget: MediaItem?) {
    val context = LocalContext.current
    LaunchedEffect(data.item?.id, data.episodes.size, data.members.size, data.similar.size, seriesTarget?.id) {
        val from = (data.episodes.indexOfFirst { it.id == seriesTarget?.id } - 2).coerceAtLeast(0)
        val urls = buildList {
            data.episodes.drop(from).take(8).forEach { landscapeImageUrl(it)?.let(::add) }
            (data.members.take(8) + data.similar.take(8)).forEach { posterImageUrl(it)?.let(::add) }
        }.distinct()
        urls.forEach { AppGraph.imageLoader.enqueue(ImageRequest.Builder(context).data(it).build()) }
    }
}
