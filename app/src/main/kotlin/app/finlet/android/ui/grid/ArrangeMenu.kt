package app.finlet.android.ui.grid

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.FilterChip
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.android.ui.DialogPanel
import app.finlet.android.ui.FinletIcons
import app.finlet.core.library.GridArrangement
import app.finlet.core.library.GridSort
import app.finlet.core.library.GridTypeFilter

/**
 * The one control for everything about a grid's order. Sort and genre chips
 * used to fill the first screen before any poster did.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun ArrangeButton(
    arrangement: GridArrangement,
    isPlaylist: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val summary = arrangement.summary(isPlaylist).joinToString(", ")
    FilterChip(
        selected = arrangement.isFiltered,
        onClick = onClick,
        leadingIcon = { Icon(FinletIcons.Tune, contentDescription = null, modifier = Modifier.size(18.dp)) },
        modifier = modifier.semantics { stateDescription = summary },
    ) { Text("Sort and filter") }
}

/** The active sort and filters as quiet capsules, with the count. Not focusable. */
@Composable
internal fun ArrangementSummary(arrangement: GridArrangement, isPlaylist: Boolean, shown: Int, total: Int) {
    Row(
        Modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        arrangement.summary(isPlaylist).forEach { part ->
            Text(
                part,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)
                    .padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
        Text(
            GridArrangement.countLabel(shown, total),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Every choice in one list. It stays open so several can be made; Back closes it. */
@Composable
internal fun ArrangeMenu(
    arrangement: GridArrangement,
    isPlaylist: Boolean,
    offersTypes: Boolean,
    genres: List<String>,
    onChange: (GridArrangement) -> Unit,
    onDismiss: () -> Unit,
) {
    val first = remember { FocusRequester() }
    DialogPanel(onDismissRequest = onDismiss, initialFocus = first, width = 400.dp) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            section("Sort by")
            items(GridSort.entries, key = { it.wire }) { sort ->
                ChoiceRow(
                    sort.title(isPlaylist),
                    selected = arrangement.sort == sort,
                    modifier = if (sort == GridSort.entries.first()) Modifier.focusRequester(first) else Modifier,
                ) { onChange(arrangement.copy(sort = sort)) }
            }
            section("Order")
            items(listOf(false, true), key = { "reversed-$it" }) { reversed ->
                ChoiceRow(
                    arrangement.sort.directionTitle(isPlaylist, reversed),
                    selected = arrangement.reversed == reversed,
                ) { onChange(arrangement.copy(reversed = reversed)) }
            }
            section("Show")
            if (offersTypes) {
                items(GridTypeFilter.entries, key = { "type-${it.wire}" }) { type ->
                    ChoiceRow(type.title, selected = arrangement.type == type) {
                        onChange(arrangement.copy(type = type))
                    }
                }
            }
            item("unwatched") {
                ChoiceRow("Unwatched only", selected = arrangement.unwatchedOnly) {
                    onChange(arrangement.copy(unwatchedOnly = !arrangement.unwatchedOnly))
                }
            }
            if (!arrangement.isDefault) {
                // Its own row disappears with the filters, so it closes the menu.
                item("clear") {
                    ChoiceRow("Clear filters", selected = false) {
                        onChange(GridArrangement())
                        onDismiss()
                    }
                }
            }
            if (genres.size > 1) {
                section("Genre")
                item("genre-all") {
                    ChoiceRow("All genres", selected = arrangement.genre == null) {
                        onChange(arrangement.copy(genre = null))
                    }
                }
                items(genres, key = { "genre:$it" }) { genre ->
                    ChoiceRow(genre, selected = arrangement.genre == genre) {
                        onChange(arrangement.copy(genre = genre))
                    }
                }
            }
        }
    }
}

private fun LazyListScope.section(title: String) = item("section-$title") {
    Text(
        title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
    )
}

@Composable
private fun ChoiceRow(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    ListItem(
        selected = selected,
        onClick = onClick,
        headlineContent = { Text(text) },
        trailingContent = if (selected) {
            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(20.dp)) }
        } else {
            null
        },
        modifier = modifier,
    )
}
