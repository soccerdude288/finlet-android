package app.finlet.android.ui.store

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.store.StoreMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreWordsTest {
    @Test fun aHintGoesOnceItsKeyIsKnown() {
        var h = StoreHints()
        assertEquals(listOf(StoreHint.WALK, StoreHint.TURN, StoreHint.LOOK, StoreHint.SECTIONS), h.shown(StoreMode.WALK))
        repeat(StoreHints.ENOUGH - 1) { h = h.used(StoreHint.WALK) }
        assertTrue(StoreHint.WALK in h.shown(StoreMode.WALK))
        h = h.used(StoreHint.WALK)
        assertFalse(StoreHint.WALK in h.shown(StoreMode.WALK))
        assertTrue("nothing to learn while being taken", h.shown(StoreMode.TRAVEL).isEmpty())
        assertEquals(h, StoreHints.parse(h.format()))
        assertEquals(StoreHints(), StoreHints.parse(null))
        assertEquals("a name from another version", StoreHints(), StoreHints.parse("DANCE,"))
    }

    @Test fun aCaseSaysOnlyWhatIsKnown() {
        val film = MediaItem(
            id = "m", name = "Matilda", type = JellyfinItemType.MOVIE, overview = " A girl\n reads. ",
            genres = listOf("Comedy", "Family", "Fantasy", "Kids"), officialRating = "PG", productionYear = 1996,
            runTimeTicks = 98L * 60 * 10_000_000,
        )
        val facts = StoreFacts.of(film)
        assertEquals("A girl reads.", facts.synopsis)
        assertEquals("PG · 1996 · 1 hr 38 min", facts.meta)
        assertEquals("Comedy · Family · Fantasy", facts.genres)
        val bare = StoreFacts.of(MediaItem(id = "x", name = "X", type = JellyfinItemType.VIDEO))
        assertEquals("", bare.meta)
        assertNull(bare.synopsis)
        val show = MediaItem(id = "s", name = "Bluey", type = JellyfinItemType.SERIES, officialRating = "TV-Y", childCount = 3)
        assertEquals("TV-Y · 3 Seasons", StoreFacts.of(show).meta)
    }

    @Test fun troubleNamesTheServerWhenItCan() {
        assertTrue("media-server" in StoreIssue.OFFLINE.message("media-server"))
        assertTrue("the server" in StoreIssue.OFFLINE.message(null))
    }

    @Test fun theCardsShelfShowsCovers() {
        fun item(id: String, ratio: Double? = 0.67, art: Boolean = true) = MediaItem(
            id = id, name = id, type = JellyfinItemType.MOVIE, primaryImageAspectRatio = ratio,
            imageTags = if (art) mapOf("Primary" to "t") else null,
        )
        val shelves = listOf(
            listOf(item("still", 1.78), item("a"), item("none", art = false)),
            listOf(item("a"), item("b", null)) + (0 until 20).map { item("c$it") },
        )
        val covers = storeCardCovers(shelves)
        assertEquals(listOf("a", "b", "c0", "c1", "c2", "c3"), covers.map { it.id })
    }

    @Test fun theTvNeedsGles3() {
        assertEquals(StoreAvailability.AVAILABLE, StoreAvailability.ofGles(0x30000))
        assertEquals(StoreAvailability.AVAILABLE, StoreAvailability.ofGles(0x30002))
        assertEquals(StoreAvailability.NO_GRAPHICS, StoreAvailability.ofGles(0x20000))
        assertEquals(StoreAvailability.NO_GRAPHICS, StoreAvailability.ofGles(0))
        assertTrue(StoreAvailability.NO_GRAPHICS.reason != null)
    }
}
