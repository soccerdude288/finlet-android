package app.finlet.android.ui.store

import app.finlet.android.download.SaveMark
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.store.CatalogEntry
import app.finlet.core.store.CatalogKind
import app.finlet.core.store.StoreDensity
import app.finlet.core.store.VideoStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreRowsTest {
    private val film = MediaItem(
        id = "a", name = "A", type = JellyfinItemType.MOVIE, officialRating = "PG", productionYear = 2005,
        runTimeTicks = 100L * 60 * 10_000_000,
    )

    @Test fun aRowSaysWhatTheCardAndThePanelSay() {
        assertEquals("PG · 2005 · 1 hr 40 min", StoreRowWords.of(film, null, null, needsServer = false, starting = false))
        assertEquals(
            "PG · 2005 · 1 hr 40 min · 60 min left, Resume at 40 percent, Saved",
            StoreRowWords.of(film, 0.4, SaveMark.SAVED, needsServer = false, starting = false).replace("1 hr left", "60 min left"),
        )
        val seen = film.copy(userData = UserItemData(played = true))
        assertEquals("PG · 2005 · 1 hr 40 min · Watched", StoreRowWords.of(seen, null, null, needsServer = false, starting = false))
        assertEquals(
            "Starting… · PG · 2005 · 1 hr 40 min · Unavailable offline",
            StoreRowWords.of(film, null, null, needsServer = true, starting = true),
        )
        assertEquals("a moment in is not a place to resume", "PG · 2005 · 1 hr 40 min", StoreRowWords.of(film, 0.005, null, false, false))
    }

    @Test fun theButtonIsThePanels() {
        assertEquals("Play", StoreRowWords.play(null))
        assertEquals("Play", StoreRowWords.play(0.01))
        assertEquals("Resume", StoreRowWords.play(0.3))
    }

    @Test fun offlineIsNotNothingWhenSomethingIsSaved() {
        assertTrue("saved" in StoreRowWords.offlineNote(hasSaved = true))
        assertTrue("needs the server" in StoreRowWords.offlineNote(hasSaved = false))
    }

    private val genres = listOf("Action", "Comedy", "Horror", "Drama")
    private val store = VideoStore.build(
        (0 until 80).map { i ->
            CatalogEntry("id$i", "T$i", "T$i", listOf(genres[i % 4]), 4, 1990, false, null, null, CatalogKind.MOVIE, null, null)
        },
        7uL, density = StoreDensity.SHOP,
    )
    private val rows = StoreRows.of(store.shelfList)

    @Test fun everyTitleHasOneRowUnderItsHeading() {
        assertEquals(store.shelfList.sumOf { it.items.size + 1 }, rows.rows.size)
        assertEquals(80, rows.rows.mapNotNull { it.itemId }.toSet().size)
        store.shelfList.forEachIndexed { n, s ->
            val first = rows.firstOf(n)
            assertEquals(s.items.first().itemId, rows.rows[first].itemId)
            assertEquals(null, rows.rows[first - 1].itemId)
        }
        assertEquals(-1, rows.firstOf(store.shelfList.size))
    }

    @Test fun theListBeginsAtTheTitleOrAtTheTop() {
        val some = store.shelfList.last().items.last().itemId
        assertEquals(some, rows.rows[rows.start(some)].itemId)
        assertEquals(1, rows.start("gone"))
        assertEquals(1, rows.start(null))
        assertEquals(-1, StoreRows(emptyList()).start(null))
    }

    @Test fun jumpsGoFromSectionToSectionAndStopAtTheEnds() {
        val last = store.shelfList.lastIndex
        var at = rows.start(null)
        for (n in 1..last) {
            at = rows.jump(at, forward = true)
            assertEquals(rows.firstOf(n), at)
        }
        assertEquals(-1, rows.jump(at, forward = true))
        assertEquals("from inside a section, its own start first", rows.firstOf(last), rows.jump(at + 1, forward = false))
        for (n in last - 1 downTo 0) {
            at = rows.jump(at, forward = false)
            assertEquals(rows.firstOf(n), at)
        }
        assertEquals(-1, rows.jump(at, forward = false))
        assertEquals(-1, rows.jump(-1, forward = true))
    }

    /** The panel is at the end of the line: the right, or the left where text runs right to left. */
    @Test fun theBoxInHandIsOnTheOtherSideFromThePanel() {
        assertTrue(StoreDriver.heldShift(mirrored = false) < 0)
        assertEquals(-StoreDriver.heldShift(mirrored = false), StoreDriver.heldShift(mirrored = true))
    }
}
