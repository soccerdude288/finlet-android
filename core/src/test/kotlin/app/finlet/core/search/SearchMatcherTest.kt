package app.finlet.core.search

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchMatcherTest {
    private fun item(
        id: String,
        name: String,
        type: JellyfinItemType = JellyfinItemType.MOVIE,
        rating: String? = "G",
        genres: List<String>? = null,
        tags: List<String>? = null,
    ) = MediaItem(
        id = id,
        name = name,
        type = type,
        officialRating = rating,
        genres = genres,
        tags = tags,
    )

    private val library = listOf(
        item("sb", "SpongeBob SquarePants", type = JellyfinItemType.SERIES, rating = "TV-Y7"),
        item("fz", "Frozen"),
        item("fz2", "Frozen II"),
        item("olaf", "Olaf's Frozen Adventure"),
        item("ts", "Toy Story"),
        item("ts3", "Toy Story 3"),
        item("pp", "Peppa Pig", type = JellyfinItemType.SERIES, rating = "TV-Y"),
        item("cars", "Cars"),
        item("dino", "The Good Dinosaur", genres = listOf("Adventure"), tags = listOf("prehistoric")),
        item("pets", "The Secret Life of Pets"),
    )

    private val indexed = SearchMatcher.index(library)

    private fun names(query: String): List<String> =
        SearchMatcher.search(query, indexed).map { it.name }

    @Test
    fun misspellingsFindTheShow() {
        assertEquals("SpongeBob SquarePants", names("spongbob").firstOrNull())
        assertEquals("SpongeBob SquarePants", names("sponge bob").firstOrNull())
        assertEquals("SpongeBob SquarePants", names("spogebob").firstOrNull())
        assertEquals("Frozen", names("frozn").firstOrNull())
        assertEquals("Frozen", names("forzen").firstOrNull())
        assertEquals("Peppa Pig", names("pepa pig").firstOrNull())
    }

    @Test
    fun partialWordsMatchByPrefix() {
        assertEquals(listOf("Frozen", "Frozen II"), names("froz").take(2).sorted())
        assertTrue(names("froz").contains("Olaf's Frozen Adventure"))
        assertEquals("SpongeBob SquarePants", names("spong").firstOrNull())
    }

    @Test
    fun wordOrderDoesNotMatter() {
        assertEquals("Toy Story", names("story toy").firstOrNull())
        assertEquals("SpongeBob SquarePants", names("squarepants spongebob").firstOrNull())
        assertEquals("The Secret Life of Pets", names("pets secret").firstOrNull())
    }

    @Test
    fun exactTitleRanksFirst() {
        assertEquals("Frozen", names("frozen").firstOrNull())
        assertEquals("Toy Story 3", names("toy story 3").firstOrNull())
    }

    @Test
    fun fillerWordsAreIgnored() {
        assertEquals("Frozen", names("the frozen movie").firstOrNull())
    }

    @Test
    fun shortTyposDoNotMatchEverything() {
        assertEquals(emptyList<String>(), names("cqr"))
        assertEquals(emptyList<String>(), names("zzzzzz"))
    }

    @Test
    fun genresAndTagsMatchExactOrPrefixAndRankBelowTitles() {
        assertEquals("Olaf's Frozen Adventure", names("adventure").firstOrNull())
        assertTrue(names("adventure").contains("The Good Dinosaur"))
        assertTrue(names("prehist").contains("The Good Dinosaur"))
        // Typo on a keyword tag must not match.
        assertEquals(emptyList<String>(), names("prehsitoric"))
    }

    @Test
    fun accentsAndApostrophesFold() {
        assertEquals("olafs frozen adventure", SearchMatcher.normalize("Olaf\u2019s Fr\u00f3zen-Adventure!"))
        assertEquals("Olaf's Frozen Adventure", names("olafs").firstOrNull())
    }

    @Test
    fun emptyQueryFindsNothing() {
        assertEquals(emptyList<String>(), names("   "))
        assertEquals(emptyList<String>(), names("!!"))
    }

    @Test
    fun distanceHelpers() {
        assertEquals(1, SearchMatcher.osaDistance("frozn", "frozen", limit = 2))
        assertEquals(1, SearchMatcher.osaDistance("ab", "ba", limit = 2))
        assertEquals(1, SearchMatcher.prefixDistance("spongbo", "spongebob", limit = 2))
        assertEquals(2, SearchMatcher.prefixDistance("abcdefgh", "ab", limit = 1))
    }

    @Test
    fun mergeKeepsLocalFirstAndDedupes() {
        val a = item("a", "A")
        val b = item("b", "B")
        val c = item("c", "C")
        assertEquals(listOf("b", "a", "c"), SearchMatcher.merge(listOf(b, a), listOf(a, c)).map { it.id })
    }
}
