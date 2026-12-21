package app.finlet.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.RadioButton
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import app.finlet.android.PlaybackSpec
import app.finlet.android.PlayerChrome
import app.finlet.android.UpNextState
import app.finlet.android.playback.TroubleCopy
import app.finlet.android.playback.TroubleKind
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.playback.ChapterMarker
import app.finlet.core.playback.PlaybackSpeed
import app.finlet.core.playback.PlayerEpisodes
import app.finlet.core.playback.SleepTimer
import app.finlet.core.playback.TimeText

// Everything the player draws over its controls. All of it lives in the
// player's own window (no Dialog), so every remote key passes the player
// first: play/pause works behind the bedtime panel, and a press that was
// already down when a panel appeared can't click it. Back is the screen's.

// —— Loading ——

/** Art, title and a spinner until there is a picture. */
@Composable
internal fun PlayerLoading(item: MediaItem, showTitle: Boolean) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Artwork(
            url = rememberSavedArt(item, HeroArt) ?: heroImageUrl(item),
            blurHash = item.backdropBlurHash,
            modifier = Modifier.fillMaxSize(),
        )
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))
        if (showTitle) {
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(horizontal = Dimens.SafeHorizontal, vertical = 28.dp),
            ) {
                val line = PlayerChrome.episodeLine(item)
                if (line.isNotEmpty()) {
                    Text(line, style = MaterialTheme.typography.titleSmall, color = Color.White.copy(alpha = 0.8f))
                }
                Text(item.name, style = MaterialTheme.typography.headlineSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        BufferingSpinner()
    }
}

/** [stalled]: long enough that a child would think it broke. */
@Composable
internal fun BufferingSpinner(stalled: Boolean = false) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.size(56.dp).semantics { contentDescription = "Loading" },
            )
            if (stalled) {
                Text(
                    PlayerChrome.BUFFERING_MESSAGE,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(50))
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/**
 * One panel, read as one. There is no window to keep TalkBack in it, so the
 * screen leaves nothing behind it to press ([PlayerSurface.isPanel]). Panels
 * the announcer already spoke for have no [title] to say again.
 */
private fun Modifier.playerPane(title: String?): Modifier = semantics {
    isTraversalGroup = true
    if (title != null) paneTitle = title
}

// —— Side panels ——

@Composable
private fun SidePanel(
    title: String,
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)).playerPane(title),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Surface(
            colors = SurfaceDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp),
            modifier = Modifier.fillMaxHeight().width(404.dp),
        ) {
            // The panel touches the screen edge; its rows stay inside the safe area.
            LazyColumn(
                state = state,
                contentPadding = PaddingValues(
                    start = 24.dp,
                    end = Dimens.SafeHorizontal,
                    top = Dimens.SafeVertical,
                    bottom = Dimens.SafeVertical,
                ),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(bottom = 12.dp).semantics { heading() },
                    )
                }
                content()
            }
        }
    }
}

@Composable
internal fun OptionsPanel(
    spec: PlaybackSpec,
    sleepOption: SleepTimer.Option,
    showSpeed: Boolean,
    currentRate: Double,
    onSelectAudio: (Int) -> Unit,
    onSelectSubtitle: (Int?) -> Unit,
    onSetSleep: (SleepTimer.Option) -> Unit,
    onSetSpeed: (Double) -> Unit,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { requestFocusWhenReady(first) }
    // Focus starts on what is currently chosen in the first section shown.
    val focusSection = when {
        spec.subtitleOptions.isNotEmpty() -> "subtitles"
        spec.audioOptions.size > 1 -> "audio"
        showSpeed -> "speed"
        else -> "sleep"
    }
    fun mark(section: String, selected: Boolean): Modifier =
        if (section == focusSection && selected) Modifier.focusRequester(first) else Modifier

    SidePanel("Options") {
        if (spec.subtitleOptions.isNotEmpty()) {
            item { PanelHeader("Subtitles") }
            item { RadioRow("Off", !spec.subtitlesOn, mark("subtitles", !spec.subtitlesOn)) { onSelectSubtitle(null) } }
            items(spec.subtitleOptions) { option ->
                RadioRow(option.label, option.selected, mark("subtitles", spec.subtitlesOn && option.selected)) { onSelectSubtitle(option.index) }
            }
        }
        if (spec.audioOptions.size > 1) {
            item { PanelHeader("Audio") }
            items(spec.audioOptions) { option -> RadioRow(option.label, option.selected, mark("audio", option.selected)) { onSelectAudio(option.index) } }
        }
        if (showSpeed) {
            item { PanelHeader("Speed") }
            items(PlaybackSpeed.entries) { speed ->
                val chosen = kotlin.math.abs(currentRate - speed.rate) < 0.01
                RadioRow(speed.displayName, chosen, mark("speed", chosen)) { onSetSpeed(speed.rate) }
            }
        }
        item { PanelHeader("Sleep timer") }
        items(SleepTimer.menuOptions) { option ->
            val label = when (option) {
                is SleepTimer.Option.AfterThisEpisode -> "After this episode"
                is SleepTimer.Option.Minutes -> "In ${option.minutes} minutes"
                is SleepTimer.Option.Off -> if (sleepOption !is SleepTimer.Option.Off) "Turn off timer" else "Off"
            }
            val chosen = option == sleepOption
            RadioRow(label, chosen, mark("sleep", chosen)) { onSetSleep(option) }
        }
    }
}

@Composable
internal fun ChaptersPanel(
    chapters: List<ChapterMarker>,
    currentIndex: Int?,
    /** Null without trickplay on the server, or before there is a picture. */
    stills: ChapterStills?,
    onPick: (ChapterMarker) -> Unit,
) {
    val current = remember { FocusRequester() }
    LaunchedEffect(Unit) { requestFocusWhenReady(current) }
    val focusIndex = currentIndex ?: chapters.firstOrNull()?.index
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (focusIndex ?: 0).coerceAtLeast(0))
    SidePanel("Chapters", listState) {
        items(chapters) { marker ->
            ActionListItem(
                onClick = { onPick(marker) },
                leadingContent = stills?.let { { ChapterStillImage(it, marker.startSeconds) } },
                headlineContent = { Text(marker.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = {
                    Text(TimeText.compact(marker.startSeconds) + if (marker.index == currentIndex) "  ·  Now playing" else "")
                },
                modifier = if (marker.index == focusIndex) Modifier.focusRequester(current) else Modifier,
            )
        }
    }
}

@Composable
private fun PanelHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp, start = 12.dp).semantics { heading() },
    )
}

@Composable
private fun RadioRow(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    ChoiceListItem(
        selected = selected,
        onClick = onClick,
        headlineContent = { Text(label) },
        leadingContent = { RadioButton(selected = selected, onClick = null) },
        modifier = modifier,
    )
}

// —— Episodes ——

/** The series in one row over the still-playing video, starting at the episode on screen. */
@Composable
internal fun EpisodesPanel(
    /** Already filtered for this profile (`AppViewModel.playerEpisodes`). */
    episodes: List<MediaItem>,
    currentId: String,
    onPick: (MediaItem) -> Unit,
) {
    val currentIndex = episodes.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
    val focus = remember { FocusRequester() }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentIndex)
    LaunchedEffect(Unit) { requestFocusWhenReady(focus) }
    Box(Modifier.fillMaxSize().playerPane("Episodes"), contentAlignment = Alignment.BottomCenter) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.9f), Color.Black.copy(alpha = 0.95f))))
                .padding(top = 56.dp, bottom = Dimens.SafeVertical),
        ) {
            Text(
                "Episodes",
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                modifier = Modifier.padding(start = Dimens.SafeHorizontal, bottom = 14.dp).semantics { heading() },
            )
            PivotRow {
                LazyRow(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = Dimens.SafeHorizontal, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(Dimens.CardGap),
                ) {
                    items(episodes, key = { it.id }) { episode ->
                        val isCurrent = episode.id == currentId
                        WideMediaCard(
                            item = episode,
                            onClick = { if (!isCurrent) onPick(episode) },
                            modifier = if (episode.id == episodes[currentIndex].id) Modifier.focusRequester(focus) else Modifier,
                            caption = PosterCardCaption(
                                title = episode.name,
                                subText = PlayerEpisodes.cardLine(episode) + if (isCurrent) " · Now playing" else "",
                            ),
                        )
                    }
                }
            }
        }
    }
}

// —— Cards ——

@Composable
internal fun UpNextPanel(state: UpNextState, onPlayNow: () -> Unit, onCancel: () -> Unit) {
    val next = state.next
    val playNow = remember { FocusRequester() }
    LaunchedEffect(Unit) { requestFocusWhenReady(playNow) }
    Box(Modifier.fillMaxSize().padding(48.dp).playerPane(title = null), contentAlignment = Alignment.BottomEnd) {
        Surface(
            colors = SurfaceDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.96f)),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.semantics {
                contentDescription = upNextAccessibilityLabel(next)
                stateDescription = upNextStateDescription(state.secondsLeft)
            },
        ) {
            Row(Modifier.padding(20.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Box(Modifier.size(240.dp, 135.dp).clip(RoundedCornerShape(12.dp))) {
                    Artwork(
                        // An episode's own still is its Primary image.
                        url = rememberSavedArt(next, wideArt(next)) ?: landscapeImageUrl(next, PlayerChrome.UP_NEXT_THUMB_WIDTH),
                        blurHash = next.primaryBlurHash,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Up next in ${state.secondsLeft.coerceAtLeast(1)}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    PlayerChrome.episodeLine(next).takeIf { it.isNotEmpty() }?.let {
                        Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(next.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 4.dp)) {
                        Button(onClick = onPlayNow, modifier = Modifier.focusRequester(playNow)) { Text("Play now") }
                        // Honest label: over the credits it goes back to them,
                        // after a natural finish it closes the player.
                        OutlinedButton(onClick = onCancel) { Text(if (state.returnsToCredits) "Watch credits" else "Done") }
                    }
                }
            }
        }
    }
}

/** A dialog in the player's own window. */
@Composable
private fun PlayerDialog(
    initialFocus: FocusRequester,
    paneTitle: String?,
    content: @Composable ColumnScope.() -> Unit,
) {
    LaunchedEffect(Unit) { requestFocusWhenReady(initialFocus) }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).playerPane(paneTitle),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            colors = SurfaceDefaults.colors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
        ) {
            Column(
                modifier = Modifier.width(560.dp).padding(36.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                content = content,
            )
        }
    }
}

@Composable
internal fun BedtimePanel(atEpisodeEnd: Boolean, onDismiss: () -> Unit) {
    val ok = remember { FocusRequester() }
    PlayerDialog(initialFocus = ok, paneTitle = null) {
        Text(
            "Time for bed",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            // Nothing to resume once the episode is over, so don't promise it.
            if (atEpisodeEnd) "That was the last one for tonight. The episode has ended."
            else "Press play on the remote to keep watching, or OK to pause for now.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onDismiss, modifier = Modifier.focusRequester(ok)) { Text("OK") }
    }
}

@Composable
internal fun TroublePanel(
    kind: TroubleKind,
    kid: Boolean,
    onRetry: () -> Unit,
    onUploadLog: () -> Unit,
    onExit: () -> Unit,
    /** Plays what can be played of it; null when this title must not. */
    onCarryOn: (() -> Unit)? = null,
) {
    val carryOn = TroubleCopy.carryOn(kind).takeIf { onCarryOn != null }
    val retry = remember { FocusRequester() }
    PlayerDialog(initialFocus = retry, paneTitle = TroubleCopy.title(kind, kid)) {
        Text(
            TroubleCopy.title(kind, kid),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(TroubleCopy.message(kind), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // The same file won't be different the next time: what helps comes first.
            if (carryOn != null && onCarryOn != null) {
                Button(onClick = onCarryOn, modifier = Modifier.focusRequester(retry)) { Text(carryOn) }
                OutlinedButton(onClick = onRetry) { Text("Try again") }
            } else {
                Button(onClick = onRetry, modifier = Modifier.focusRequester(retry)) { Text("Try again") }
            }
            OutlinedButton(onClick = onUploadLog) { Text("Send log") }
            OutlinedButton(onClick = onExit) { Text("Go back") }
        }
    }
}

/** Drawn only: whoever raises it says it too, through the announcer. */
@Composable
internal fun PlayerToast(text: String) {
    Box(Modifier.fillMaxSize().padding(top = 48.dp), contentAlignment = Alignment.TopCenter) {
        Surface(
            colors = SurfaceDefaults.colors(containerColor = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface),
            shape = RoundedCornerShape(50),
        ) {
            Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp).clearAndSetSemantics {})
        }
    }
}

/**
 * How long is left, in steps of five: TalkBack reads a state out each time it
 * changes, and a countdown must not be read second by second.
 */
internal fun upNextStateDescription(secondsLeft: Int): String =
    "Starting within ${((secondsLeft.coerceAtLeast(1) + 4) / 5) * 5} seconds"

/** Shared episode line for tests / chrome. */
fun upNextAccessibilityLabel(item: MediaItem): String {
    val line = PlayerChrome.episodeLine(item)
    return buildList {
        add("Up Next")
        if (line.isNotEmpty()) add(line)
        add(item.name)
    }.joinToString(", ")
}
