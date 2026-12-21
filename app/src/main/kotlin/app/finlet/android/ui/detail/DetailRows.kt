package app.finlet.android.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.AssistChip
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.SuggestionChip
import androidx.tv.material3.Text
import app.finlet.android.AppGraph
import app.finlet.android.ui.Artwork
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.FinletIcons
import app.finlet.android.ui.PivotRow
import app.finlet.android.ui.PosterCard
import app.finlet.android.ui.SectionTitle
import app.finlet.android.ui.WideMediaCard
import app.finlet.android.ui.needsServer
import app.finlet.android.ui.personTileAnnouncement
import app.finlet.android.ui.restorableFocus
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.NameIdPair
import app.finlet.core.jellyfin.PersonInfo
import app.finlet.core.library.DetailLogic
import app.finlet.core.playback.ResumeState

/**
 * A titled row that is entered, from above or below, where it was last left.
 * [key] names it in the page's memory; [modifierFor] makes a card one of its
 * stops.
 */
@Composable
private fun <T> DetailRow(
    key: String,
    title: String?,
    items: List<T>,
    memory: DetailMemory,
    idOf: (T) -> String,
    spacing: androidx.compose.ui.unit.Dp = Dimens.CardGap,
    card: @Composable (T, Modifier) -> Unit,
) {
    val requesters = remember { HashMap<String, FocusRequester>() }
    val lastId = remember { arrayOfNulls<String>(1) }
    Column {
        title?.let { SectionTitle(it, Modifier.padding(start = Dimens.SafeHorizontal)) }
        PivotRow {
            LazyRow(
                state = memory.row(key),
                contentPadding = PaddingValues(horizontal = Dimens.SafeHorizontal),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                modifier = Modifier.rowEntry {
                    val id = lastId[0] ?: items.firstOrNull()?.let(idOf)
                    id?.let(requesters::get)
                },
            ) {
                itemsIndexed(items, key = { _, it -> idOf(it) }) { _, item ->
                    val id = idOf(item)
                    card(
                        item,
                        Modifier
                            .focusRequester(remember(id) { requesters.getOrPut(id) { FocusRequester() } })
                            .onFocusChanged { if (it.hasFocus) lastId[0] = id }
                            .restorableFocus(memory.focus, "$key:$id"),
                    )
                }
            }
        }
    }
}

@Composable
internal fun PosterRow(
    key: String,
    title: String,
    items: List<MediaItem>,
    memory: DetailMemory,
    resume: Map<String, ResumeState>,
    offline: Boolean,
    onOpen: (MediaItem) -> Unit,
) = DetailRow(key, title, items, memory, MediaItem::id) { item, modifier ->
    PosterCard(
        item = DetailLogic.withResume(item, resume[item.id]),
        onClick = { onOpen(item) },
        dimmed = needsServer(item, offline),
        modifier = modifier,
    )
}

@Composable
internal fun ExtrasRow(
    items: List<MediaItem>,
    memory: DetailMemory,
    resume: Map<String, ResumeState>,
    offline: Boolean,
    onPlay: (MediaItem) -> Unit,
) = DetailRow("extras", "Extras", items, memory, MediaItem::id) { item, modifier ->
    WideMediaCard(
        item = DetailLogic.withResume(item, resume[item.id]),
        onClick = { onPlay(item) },
        dimmed = needsServer(item, offline),
        modifier = modifier,
    )
}

/** Studios, then genres. Keywords are in Details, not a row of stops. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun ChipRow(
    studios: List<NameIdPair>,
    genres: List<String>,
    memory: DetailMemory,
    onStudio: (NameIdPair) -> Unit,
    onGenre: (String) -> Unit,
) {
    val chips = remember(studios, genres) {
        studios.map { DetailChip("studio:${it.id}", it.name, it) } + genres.map { DetailChip("genre:$it", it, null) }
    }
    DetailRow("chips", null, chips, memory, DetailChip::id, spacing = 10.dp) { chip, modifier ->
        if (chip.studio != null) {
            AssistChip(
                onClick = { onStudio(chip.studio) },
                leadingIcon = { Icon(FinletIcons.Movie, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = modifier.semantics { contentDescription = "Studio, ${chip.title}" },
            ) { Text(chip.title) }
        } else {
            SuggestionChip(onClick = { onGenre(chip.title) }, modifier = modifier) { Text(chip.title) }
        }
    }
}

private class DetailChip(val id: String, val title: String, val studio: NameIdPair?)

/** Grown-ups only (the screen checks); each tile opens that person's titles. */
@Composable
internal fun CastRow(people: List<PersonInfo>, memory: DetailMemory, onOpen: (PersonInfo) -> Unit) {
    // One person can be listed twice, as actor and director.
    val tiles = remember(people) { people.distinctBy { it.id + (it.role ?: "") } }
    DetailRow("cast", "Cast & crew", tiles, memory, { it.id + (it.role ?: "") }, spacing = 20.dp) { person, modifier ->
        PersonTile(person, modifier) { onOpen(person) }
    }
}

@Composable
private fun PersonTile(person: PersonInfo, modifier: Modifier, onClick: () -> Unit) {
    Column(Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Card(
            onClick = onClick,
            shape = CardDefaults.shape(CircleShape),
            modifier = modifier
                .size(80.dp)
                .semantics { contentDescription = personTileAnnouncement(person) },
        ) {
            Box(Modifier.fillMaxSize().clip(CircleShape)) {
                Artwork(
                    url = AppGraph.client.imageUrl(person.id, ImageKind.PRIMARY, person.primaryImageTag, 200),
                    blurHash = null,
                    fallbackTitle = person.name.take(1),
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        // The card above already says both.
        Column(
            Modifier.padding(top = 8.dp).clearAndSetSemantics {},
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(person.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            person.roleLabel?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
