package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

class GridLetterIndexTest {
    private fun movie(id: String, name: String) = MediaItem(id = id, name = name, type = JellyfinItemType.MOVIE)

    private fun List<GridLetterEntry>.pairs() = map { it.letter to it.itemId }

    @Test
    fun titlesFileTheWaySortNameDoes() {
        assertEquals("A", GridLetterIndex.letter("The Aristocats"))
        assertEquals("B", GridLetterIndex.letter("A Bug's Life"))
        assertEquals("E", GridLetterIndex.letter("Émile"))
        assertEquals("#", GridLetterIndex.letter("101 Dalmatians"))
        assertEquals("a one-word title keeps its article", "A", GridLetterIndex.letter("A"))
        assertEquals("leading punctuation is skipped", "B", GridLetterIndex.letter("'Bluey"))
        assertEquals("#", GridLetterIndex.letter("となりのトトロ"))
        assertEquals("#", GridLetterIndex.letter(""))
    }

    @Test
    fun eachLetterPointsAtItsFirstTitle() {
        val entries = GridLetterIndex.entries(
            listOf(movie("1", "101 Dalmatians"), movie("2", "The Aristocats"), movie("3", "Aladdin"), movie("4", "Bambi")),
        )
        assertEquals(listOf("#" to "1", "A" to "2", "B" to "4"), entries.pairs())
        assertEquals(emptyList<GridLetterEntry>(), GridLetterIndex.entries(emptyList()))
    }

    @Test
    fun theRailReadsInOrderEvenIfTheServerFilesArticlesUnderT() {
        val entries = GridLetterIndex.entries(
            listOf(movie("b", "Bambi"), movie("t", "Toy Story"), movie("c", "The Clockmaker")),
        )
        assertEquals(listOf("B" to "b", "C" to "c", "T" to "t"), entries.pairs())
    }

    @Test
    fun zToARunsTheRailBackwards() {
        val entries = GridLetterIndex.entries(listOf(movie("z", "Zoo"), movie("m", "Moana"), movie("1", "101")))
        assertEquals(listOf("Z", "M", "#"), entries.map { it.letter })
    }

    @Test
    fun sortNameDropsArticlesAndAccents() {
        assertEquals(
            listOf("The Aristocats", "Bambi", "Émile", "Frozen"),
            listOf("Frozen", "Émile", "Bambi", "The Aristocats").sortedBy(GridLetterIndex::sortName),
        )
    }
}
