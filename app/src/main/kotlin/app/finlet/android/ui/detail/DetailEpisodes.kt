package app.finlet.android.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.FilterChip
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import app.finlet.android.DetailCopy
import app.finlet.android.DetailData
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.PivotRow
import app.finlet.android.ui.PosterCardCaption
import app.finlet.android.ui.SectionTitle
import app.finlet.android.ui.WideMediaCard
import app.finlet.android.ui.needsServer
import app.finlet.android.ui.restorableFocus
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.DetailLogic
import app.finlet.core.library.SeasonGroup
import app.finlet.core.playback.ResumeState
import kotlinx.coroutines.launch

/**
 * The season chips and the episode rail. Down from Play enters the chips on
 * the chosen season, and Down again lands on the episode Play would start,
 * with the rail already scrolled to it.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun EpisodesSection(
    data: DetailData,
    target: MediaItem?,
    resume: Map<String, ResumeState>,
    kid: Boolean,
    offline: Boolean,
    memory: DetailMemory,
    onPlay: (MediaItem) -> Unit,
    onMenu: (MediaItem) -> Unit,
    onSelectSeason: (String) -> Unit,
    onRetry: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when {
            data.episodes.isNotEmpty() -> {
                val groups = remember(data.episodes) { SeasonGroup.group(data.episodes) }
                val selected = SeasonGroup.selected(groups, data.selectedSeasonId)
                if (groups.size > 1) {
                    SeasonChips(groups, selected?.id, memory, onSelectSeason)
                } else {
                    SectionTitle(selected?.label ?: "Episodes", Modifier.padding(start = Dimens.SafeHorizontal))
                }
                EpisodeRail(selected, target, resume, offline, memory, onPlay, onMenu)
            }
            // Offline there is nothing to try again; what is saved would be listed.
            data.episodesFailed && !offline -> Row(
                Modifier.padding(horizontal = Dimens.SafeHorizontal),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(DetailCopy.episodesFailed(kid))
                // Stays enabled while it retries, so focus has somewhere to be.
                OutlinedButton(onClick = onRetry, modifier = Modifier.restorableFocus(memory.focus, DetailKeys.RETRY)) {
                    Text(if (data.episodesLoading) "Retrying…" else "Try again")
                }
            }
            data.episodesLoading || data.isShell -> LoadingLine(DetailCopy.episodesLoading(kid))
            else -> Text(
                if (offline) DetailCopy.episodesNotSaved(kid) else "No episodes here yet.",
                Modifier.padding(horizontal = Dimens.SafeHorizontal),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun LoadingLine(text: String) {
    Row(
        Modifier.padding(horizontal = Dimens.SafeHorizontal, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SeasonChips(
    groups: List<SeasonGroup>,
    selectedId: String?,
    memory: DetailMemory,
    onSelectSeason: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val selectedIndex = groups.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
    val state = memory.row("seasons", start = selectedIndex)
    val selectedChip = remember { FocusRequester() }
    PivotRow {
        LazyRow(
            state = state,
            contentPadding = PaddingValues(horizontal = Dimens.SafeHorizontal),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                // Off the row, the chosen chip comes back into view, so it is
                // there to enter on.
                .onFocusChanged { if (!it.hasFocus) scope.launch { state.scrollToItem(selectedIndex) } }
                .rowEntry { selectedChip },
        ) {
            items(groups, key = { it.id }) { group ->
                val isSelected = group.id == selectedId
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelectSeason(group.id) },
                    // The fill alone is too close to the unselected one.
                    leadingIcon = if (isSelected) {
                        { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    } else {
                        null
                    },
                    modifier = Modifier
                        .then(if (isSelected) Modifier.focusRequester(selectedChip) else Modifier)
                        .restorableFocus(memory.focus, "season:${group.id}"),
                ) {
                    Text(group.label, fontWeight = if (isSelected) FontWeight.Bold else null)
                }
            }
        }
    }
}

@Composable
private fun EpisodeRail(
    season: SeasonGroup?,
    target: MediaItem?,
    resume: Map<String, ResumeState>,
    offline: Boolean,
    memory: DetailMemory,
    onPlay: (MediaItem) -> Unit,
    onMenu: (MediaItem) -> Unit,
) {
    val shown = season?.episodes.orEmpty()
    val anchor = DetailLogic.railAnchor(shown, target)
    val anchorIndex = shown.indexOfFirst { it.id == anchor?.id }.coerceAtLeast(0)
    val state = memory.row("episodes:${season?.id}", start = anchorIndex)
    val anchorCard = remember(season?.id) { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    var shownAnchor by remember(season?.id) { mutableStateOf(anchor?.id) }
    // The target moved on (an episode finished): so does the rail, unless
    // someone is on it or about to come back to it.
    LaunchedEffect(season?.id, anchor?.id) {
        if (anchor?.id == shownAnchor) return@LaunchedEffect
        shownAnchor = anchor?.id
        if (!hasFocus && memory.focus.pendingKey == null) state.scrollToItem(anchorIndex)
    }
    PivotRow {
        LazyRow(
            state = state,
            contentPadding = PaddingValues(horizontal = Dimens.SafeHorizontal),
            horizontalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            modifier = Modifier
                .onFocusChanged { hasFocus = it.hasFocus }
                .rowEntry { anchorCard },
        ) {
            itemsIndexed(shown, key = { _, it -> it.id }, contentType = { _, _ -> "episode" }) { index, listed ->
                val episode = DetailLogic.withResume(listed, resume[listed.id])
                WideMediaCard(
                    item = episode,
                    onClick = { onPlay(listed) },
                    onLongClick = { onMenu(listed) },
                    dimmed = needsServer(listed, offline),
                    width = 240.dp,
                    caption = PosterCardCaption(
                        DetailLogic.episodeCardTitle(episode),
                        episode.runtimeMinutes?.takeIf { it > 0 }?.let { "$it min" },
                    ),
                    modifier = Modifier
                        .then(if (index == anchorIndex) Modifier.focusRequester(anchorCard) else Modifier)
                        .restorableFocus(memory.focus, "episode:${listed.id}"),
                )
            }
        }
    }
}
