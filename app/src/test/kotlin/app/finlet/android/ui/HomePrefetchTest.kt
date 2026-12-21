package app.finlet.android.ui

import app.finlet.android.HomeRow
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

class HomePrefetchTest {
    @Test
    fun initialPrefetchBoundsALargeFirstRow() {
        val rows = listOf(row("first", 100), row("second", 40))

        assertEquals(
            ids("first", 0..7) + ids("second", 0..7),
            homePrefetchItems(rows, rowIndex = 0).map { it.id },
        )
    }

    @Test
    fun focusPrefetchesNearbyCardsAndTheStartOfTheNextRow() {
        val rows = listOf(row("first", 100), row("second", 40))

        assertEquals(
            ids("first", 47..54) + ids("second", 0..7),
            homePrefetchItems(rows, rowIndex = 0, focusedItemId = "first-50").map { it.id },
        )
        assertEquals(
            ids("first", 92..99) + ids("second", 0..7),
            homePrefetchItems(rows, rowIndex = 0, focusedItemId = "first-99").map { it.id },
        )
    }

    @Test
    fun emptyRowsAreSkippedAndEmptyListsAreSafe() {
        val rows = listOf(row("empty", 0), row("first", 2), row("also-empty", 0), row("next", 3))

        assertEquals(
            ids("first", 0..1) + ids("next", 0..2),
            homePrefetchItems(rows, rowIndex = 0).map { it.id },
        )
        assertEquals(emptyList<String>(), homePrefetchItems(emptyList(), rowIndex = 0).map { it.id })
        assertEquals(emptyList<String>(), homePrefetchItems(rows, rowIndex = 4).map { it.id })
    }

    @Test
    fun changedRowsUseTheNewItemsAndTheirFocusPosition() {
        val oldRows = listOf(row("first", 100), row("next", 10))
        val newRows = listOf(
            row("replacement", 20).copy(title = "first", key = oldRows[0].key),
            row("new-next", 3).copy(title = "next", key = oldRows[1].key),
        )

        assertEquals(
            ids("replacement", 7..14) + ids("new-next", 0..2),
            homePrefetchItems(newRows, rowIndex = 0, focusedItemId = "replacement-10").map { it.id },
        )
        assertEquals(
            ids("replacement", 0..7) + ids("new-next", 0..2),
            homePrefetchItems(newRows, rowIndex = 0).map { it.id },
        )
        assertEquals(
            ids("first", 47..54) + ids("next", 0..7),
            homePrefetchItems(oldRows, rowIndex = 0, focusedItemId = "first-50").map { it.id },
        )
    }

    private fun row(title: String, count: Int) = HomeRow(
        title = title,
        items = (0 until count).map { index ->
            MediaItem(id = "$title-$index", name = "$title $index", type = JellyfinItemType.MOVIE)
        },
    )

    private fun ids(prefix: String, indices: IntRange) = indices.map { "$prefix-$it" }
}
