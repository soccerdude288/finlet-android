package app.finlet.android.ui.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.SuggestionChip
import androidx.tv.material3.Text
import app.finlet.android.AppGraph
import app.finlet.android.GridKind
import app.finlet.android.GridSpec
import app.finlet.android.ui.Artwork
import app.finlet.android.ui.BrowseEntryAvailability
import app.finlet.android.ui.BrowseEntryKind
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.FinletIcons
import app.finlet.android.ui.FocusMemory
import app.finlet.android.ui.PivotRow
import app.finlet.android.ui.SectionTitle
import app.finlet.android.ui.UiMemory
import app.finlet.android.ui.browseEntryAvailability
import app.finlet.android.ui.browseLibraries
import app.finlet.android.ui.detail.rowEntry
import app.finlet.android.ui.landscapeImageUrl
import app.finlet.android.ui.rememberRowFocus
import app.finlet.android.ui.rememberSavedArt
import app.finlet.android.ui.restorableFocus
import app.finlet.android.ui.rowCard
import app.finlet.android.ui.wideArt
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.MediaItem

/**
 * Browse: shortcut and library cards in one row, then genres, topics and
 * playlists. Everything opens a grid.
 */
@Composable
internal fun BrowseScreen(
    views: List<MediaItem>,
    libraryCounts: Map<String, Int>,
    genres: List<String>,
    /** A kid's genres as pictures: genre -> the title on its tile. Null draws chips. */
    genreArt: Map<String, MediaItem>?,
    tags: List<String>,
    playlists: List<MediaItem>,
    favoritesCount: Int,
    presentation: BrowsePresentation,
    busy: Boolean,
    offline: Boolean,
    /** This profile has something on the TV, which is what grids list offline. */
    hasSaved: Boolean,
    memory: UiMemory,
    onOpenGrid: (GridSpec) -> Unit,
    onRetry: () -> Unit,
) {
    val focus = memory.browseFocus
    LaunchedEffect(Unit) { if (memory.consumeReturnToContent()) focus.restore(fallback = "lib:everything") }
    var retried by remember { mutableStateOf(false) }
    if (presentation != BrowsePresentation.CONTENT) {
        BrowseMessage(presentation, offline, busy, focus, onRetry = { retried = true; onRetry() })
        return
    }
    // Try again was the only thing to focus; what it brought takes the focus on.
    LaunchedEffect(Unit) { if (retried) focus.focus("lib:everything") }
    val libraries = browseLibraries(views)

    LazyColumn(
        state = memory.browseList,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 8.dp, bottom = Dimens.SafeVertical + 24.dp),
        verticalArrangement = Arrangement.spacedBy(Dimens.RowGap),
    ) {
        if (offline) {
            item("offline") {
                Text(
                    if (hasSaved) {
                        "You're offline. You can still look through what's saved on this TV."
                    } else {
                        "You're offline. Connect to browse your libraries."
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Dimens.SafeHorizontal),
                )
            }
        }
        item("libraries") {
            val availability = browseEntryAvailability(BrowseEntryKind.Library, offline, hasSaved)
            val rowFocus = rememberRowFocus(memory, "browse:libraries")
            Column {
                SectionTitle("Libraries", Modifier.padding(start = Dimens.SafeHorizontal))
                PivotRow {
                    LazyRow(
                        state = memory.homeRow("browse:libraries"),
                        contentPadding = PaddingValues(horizontal = Dimens.SafeHorizontal),
                        horizontalArrangement = Arrangement.spacedBy(Dimens.CardGap),
                        modifier = Modifier.rowEntry { rowFocus.target("everything") },
                    ) {
                        item("everything") {
                            ShortcutCard(
                                title = "Everything",
                                subtitle = "All shows & movies",
                                icon = FinletIcons.VideoLibrary,
                                availability = browseEntryAvailability(BrowseEntryKind.Everything, offline, hasSaved),
                                modifier = Modifier.rowCard(rowFocus, "everything").restorableFocus(focus, "lib:everything"),
                                onClick = { onOpenGrid(GridSpec("All shows & movies", GridKind.Everything)) },
                            )
                        }
                        if (favoritesCount > 0) {
                            item("favorites") {
                                ShortcutCard(
                                    title = "My favorites",
                                    subtitle = if (favoritesCount == 1) "1 title" else "$favoritesCount titles",
                                    icon = Icons.Filled.Favorite,
                                    availability = browseEntryAvailability(BrowseEntryKind.Favorites, offline, hasSaved),
                                    modifier = Modifier.rowCard(rowFocus, "favorites").restorableFocus(focus, "lib:favorites"),
                                    onClick = { onOpenGrid(GridSpec("My favorites", GridKind.Favorites)) },
                                )
                            }
                        }
                        items(libraries, key = { it.id }) { view ->
                            LibraryCard(
                                view = view,
                                // The server's count says nothing about what is saved.
                                count = libraryCounts[view.id].takeUnless { offline },
                                nameIt = offline,
                                availability = availability,
                                modifier = Modifier.rowCard(rowFocus, view.id).restorableFocus(focus, "lib:${view.id}"),
                                onClick = {
                                    onOpenGrid(GridSpec(view.name, GridKind.Library(view.id, view.collectionType)))
                                },
                            )
                        }
                    }
                }
            }
        }
        if (genres.isNotEmpty()) {
            val availability = browseEntryAvailability(BrowseEntryKind.Genre, offline, hasSaved)
            val open = { genre: String -> onOpenGrid(GridSpec(genre, GridKind.Genre(genre))) }
            if (genreArt == null) {
                item("genres") { ChipRow("Genres", genres, availability, memory, "genre", open) }
            } else {
                item("genres") { SectionTitle("Genres", Modifier.padding(start = Dimens.SafeHorizontal)) }
                genreTileRows(genres, genreArt, availability, focus, open)
            }
        }
        if (tags.isNotEmpty()) {
            item("tags") {
                ChipRow("Topics", tags, browseEntryAvailability(BrowseEntryKind.Topic, offline, hasSaved), memory, "tag") {
                    onOpenGrid(GridSpec(it, GridKind.Tag(it)))
                }
            }
        }
        if (playlists.isNotEmpty()) {
            item("playlists") {
                val availability = browseEntryAvailability(BrowseEntryKind.Playlist, offline, hasSaved)
                ChipRow("Playlists", playlists.map { it.name }.distinct(), availability, memory, "playlist") { name ->
                    playlists.firstOrNull { it.name == name }?.let {
                        onOpenGrid(GridSpec(it.name, GridKind.Playlist(it.id)))
                    }
                }
            }
        }
    }
}

private const val RETRY_KEY = "retry"

/** Nothing to browse: why, and something to press. */
@Composable
private fun BrowseMessage(
    presentation: BrowsePresentation,
    offline: Boolean,
    busy: Boolean,
    focus: FocusMemory,
    onRetry: () -> Unit,
) {
    val (title, hint) = when (presentation) {
        BrowsePresentation.LOADING -> "Loading…" to null
        BrowsePresentation.FAILED -> "Couldn't load this" to "Check the connection and try again."
        else -> "Nothing to browse yet" to if (offline) {
            "Reconnect to see your libraries and categories."
        } else {
            "Your libraries and categories appear here once the server answers."
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Dimens.SafeHorizontal, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        if (hint != null) {
            Text(hint, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (presentation != BrowsePresentation.LOADING) {
            Button(onClick = { if (!busy) onRetry() }, modifier = Modifier.restorableFocus(focus, RETRY_KEY)) {
                Text(if (busy) "Trying…" else "Try again")
            }
        }
    }
}

private fun Modifier.availability(availability: BrowseEntryAvailability): Modifier =
    focusProperties { canFocus = availability.canFocus }
        .then(if (availability.canOpen) Modifier else Modifier.semantics { disabled() })
        .alpha(if (availability.canOpen) 1f else 0.45f)

@Composable
private fun ShortcutCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    availability: BrowseEntryAvailability,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Card(
        onClick = { availability.open(onClick) },
        modifier = modifier
            .size(Dimens.LibraryWidth, Dimens.LibraryHeight)
            .availability(availability),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.linearGradient(
                        listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.secondaryContainer),
                    ),
                )
                .padding(20.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            Column(Modifier.align(Alignment.BottomStart)) {
                Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(subtitle, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f))
            }
        }
    }
}

@Composable
private fun LibraryCard(
    view: MediaItem,
    count: Int?,
    /** The picture, and the name in it, may not be there. */
    nameIt: Boolean,
    availability: BrowseEntryAvailability,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val line = availability.explanation ?: count?.let { "$it title" + if (it == 1) "" else "s" }
    Card(
        onClick = { availability.open(onClick) },
        modifier = modifier
            .size(Dimens.LibraryWidth, Dimens.LibraryHeight)
            .availability(availability)
            // The name may only be in the picture.
            .semantics { contentDescription = listOfNotNull(view.name, line).joinToString(", ") },
    ) {
        Box(Modifier.fillMaxSize()) {
            Artwork(
                url = AppGraph.client.imageUrl(view.id, ImageKind.PRIMARY, view.imageTags?.get("Primary"), 520),
                blurHash = view.primaryBlurHash,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f))),
            )
            // Jellyfin library art already carries the library's name.
            val hasArt = view.imageTags?.get("Primary") != null
            Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
                if (!hasArt || nameIt) {
                    Text(view.name, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                line?.let {
                    Text(it, style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.85f))
                }
            }
        }
    }
}

/** One scrolling row, so every genre and topic is here without burying what follows. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ChipRow(
    title: String,
    names: List<String>,
    availability: BrowseEntryAvailability,
    memory: UiMemory,
    keyPrefix: String,
    onClick: (String) -> Unit,
) {
    val rowFocus = rememberRowFocus(memory, "browse:$keyPrefix")
    Column {
        SectionTitle(title, Modifier.padding(start = Dimens.SafeHorizontal))
        PivotRow {
            LazyRow(
                state = memory.homeRow("browse:$keyPrefix"),
                contentPadding = PaddingValues(horizontal = Dimens.SafeHorizontal),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.rowEntry { rowFocus.target(names.firstOrNull()) },
            ) {
                items(names, key = { it }) { name ->
                    SuggestionChip(
                        onClick = { availability.open { onClick(name) } },
                        modifier = Modifier
                            .rowCard(rowFocus, name)
                            .restorableFocus(memory.browseFocus, "$keyPrefix:$name")
                            .availability(availability),
                    ) { Text(name) }
                }
            }
        }
    }
}

private const val TILES_PER_ROW = 4

/** A kid's genres, each a picture of something in it. */
private fun LazyListScope.genreTileRows(
    genres: List<String>,
    art: Map<String, MediaItem>,
    availability: BrowseEntryAvailability,
    focus: FocusMemory,
    onClick: (String) -> Unit,
) {
    // Keyed by position: tiles fill in as they are found, and a key that
    // changed with them would drop the row under the focus.
    itemsIndexed(genres.chunked(TILES_PER_ROW), key = { index, _ -> "genres:$index" }, contentType = { _, _ -> "tiles" }) { _, row ->
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Dimens.SafeHorizontal),
            horizontalArrangement = Arrangement.spacedBy(Dimens.CardGap),
        ) {
            row.forEach { genre ->
                key(genre) {
                    GenreTile(
                        name = genre,
                        item = art[genre],
                        availability = availability,
                        modifier = Modifier.weight(1f).restorableFocus(focus, "genre:$genre"),
                        onClick = { onClick(genre) },
                    )
                }
            }
            repeat(TILES_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun GenreTile(
    name: String,
    item: MediaItem?,
    availability: BrowseEntryAvailability,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Card(
        onClick = { availability.open(onClick) },
        modifier = modifier.aspectRatio(16f / 9f).availability(availability),
    ) {
        Box(Modifier.fillMaxSize()) {
            if (item != null) {
                Artwork(
                    url = rememberSavedArt(item, wideArt(item)) ?: landscapeImageUrl(item, maxWidth = 420),
                    blurHash = item.backdropBlurHash ?: item.primaryBlurHash,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f))),
            )
            Text(
                name,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
            )
        }
    }
}
