package app.finlet.core.store

import app.finlet.core.store.StoreSection.ACTION
import app.finlet.core.store.StoreSection.CATALOG
import app.finlet.core.store.StoreSection.CLASSICS
import app.finlet.core.store.StoreSection.COMEDY
import app.finlet.core.store.StoreSection.DOCUMENTARY
import app.finlet.core.store.StoreSection.DRAMA
import app.finlet.core.store.StoreSection.HORROR
import app.finlet.core.store.StoreSection.KIDS
import app.finlet.core.store.StoreSection.NEW_RELEASES
import app.finlet.core.store.StoreSection.RETURNS
import app.finlet.core.store.StoreSection.ROMANCE
import app.finlet.core.store.StoreSection.SCI_FI_FANTASY
import app.finlet.core.store.StoreSection.STAFF_PICKS
import app.finlet.core.store.StoreSection.THRILLER
import app.finlet.core.store.StoreSection.TV_SHOWS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the Swift `StoreSectionsTests`. Kids tests pass the Swift default rank of 2. */
class SectionMappingTest {
    private fun entry(
        id: String,
        vararg genres: String,
        rank: Int? = null,
        year: Int? = 2000,
        title: String = id,
        kind: CatalogKind = CatalogKind.MOVIE,
        favorite: Boolean = false,
        addedAt: Double? = null,
        lastPlayedAt: Double? = null,
    ) = CatalogEntry(
        id, title, title.uppercase(), genres.toList(), rank, year, favorite, null, null, kind, addedAt, lastPlayedAt,
    )

    private fun bulk(n: Int, prefix: String, vararg genres: String, rank: Int? = null, year: Int? = 2000) =
        (0 until n).map { entry("$prefix$it", *genres, rank = rank, year = year) }

    private fun section(e: CatalogEntry, kidsMaxRank: Int = 2) = SectionMapping.section(e, kidsMaxRank)

    private fun mixedCorpus() = bulk(9, "h", "Horror") + bulk(3, "r", "Romance") + bulk(10, "d", "Drama") +
        bulk(8, "c", "Comedy") + bulk(4, "s", "Science Fiction") + bulk(2, "doc", "Documentary") +
        bulk(5, "k", "Animation", rank = 1) + bulk(6, "w", "Western") + bulk(3, "cl", year = 1965)

    private fun <T> shuffle(list: List<T>, rng: SplitMix64): List<T> {
        val out = list.toMutableList()
        for (i in out.size - 1 downTo 1) {
            val j = (rng.next() % (i + 1).toULong()).toInt()
            out[i] = out[j].also { out[j] = out[i] }
        }
        return out
    }

    @Test
    fun priorityOrderFirstMatchWins() {
        assertEquals(HORROR, section(entry("a", "Horror", "Science Fiction", "Action")))
        assertEquals(SCI_FI_FANTASY, section(entry("b", "Science Fiction", "Action")))
        assertEquals(ACTION, section(entry("c", "Action", "Comedy")))
        assertEquals(COMEDY, section(entry("d", "Comedy", "Thriller")))
        assertEquals(THRILLER, section(entry("e", "Thriller", "Romance")))
        assertEquals(ROMANCE, section(entry("f", "Romance", "Documentary")))
        assertEquals(DOCUMENTARY, section(entry("g", "Documentary", "Drama")))
        assertEquals(DRAMA, section(entry("h", "Drama")))
        assertEquals(HORROR, section(entry("i", "Comedy", "Horror")))
        assertEquals(KIDS, section(entry("k", "Animation", "Horror", "Action", rank = 2)))
    }

    @Test
    fun kidsGate() {
        assertEquals(KIDS, section(entry("a", "Animation", rank = 2)))
        assertEquals(HORROR, section(entry("b", "Animation", "Horror", rank = 9)))
        assertEquals(CATALOG, section(entry("c", "Animation", rank = 3)))
        assertEquals(CATALOG, section(entry("d", "Family", rank = null)))
        assertEquals(COMEDY, section(entry("e", "Comedy", rank = 1)))
        assertEquals(KIDS, section(entry("f", "Children", rank = 4), 4))
        assertEquals(CATALOG, section(entry("g", "Children", rank = 4), 3))
        // The app's own band ends at PG.
        assertEquals(KIDS, SectionMapping.section(entry("h", "Family", rank = 3)))
        assertEquals(CATALOG, SectionMapping.section(entry("i", "Family", rank = 4)))
    }

    @Test
    fun genreSpellings() {
        assertEquals(SCI_FI_FANTASY, section(entry("a", "SCIENCE FICTION")))
        assertEquals(SCI_FI_FANTASY, section(entry("b", "sci-fi")))
        assertEquals(SCI_FI_FANTASY, section(entry("c", "Fantasy")))
        assertEquals(THRILLER, section(entry("d", "Suspense")))
        assertEquals(ROMANCE, section(entry("e", " Romance ")))
        assertEquals(ACTION, section(entry("f", "Adventure")))
        assertEquals(CATALOG, section(entry("g", "Biography")))
    }

    @Test
    fun classicsByYear() {
        assertEquals(CLASSICS, section(entry("a", year = 1979)))
        assertEquals(CATALOG, section(entry("b", year = 1980)))
        assertEquals(HORROR, section(entry("c", "Horror", year = 1960)))
        assertEquals(CLASSICS, section(entry("d", "Drama", year = 1975)))
        assertEquals(CATALOG, section(entry("e", year = null)))
    }

    @Test
    fun seriesShelveOnTheTvWall() {
        val tv = CatalogKind.SERIES
        assertEquals(TV_SHOWS, section(entry("a", "Drama", kind = tv)))
        assertEquals(TV_SHOWS, section(entry("b", "Horror", kind = tv)))
        assertEquals(TV_SHOWS, section(entry("c", kind = tv)))
        assertEquals(TV_SHOWS, section(entry("d", year = 1965, kind = tv)))
        assertEquals(KIDS, section(entry("e", "Animation", rank = 1, kind = tv)))
        assertEquals(TV_SHOWS, section(entry("f", "Animation", rank = 9, kind = tv)))
        assertEquals(TV_SHOWS, section(entry("g", "Family", rank = null, kind = tv)))
    }

    @Test
    fun sparseTvWallFoldsToCatalog() {
        val out = SectionMapping.assign((0 until 3).map { entry("s$it", "Drama", kind = CatalogKind.SERIES) })
        assertNull(out.placements[TV_SHOWS])
        assertEquals(CATALOG, out.merged[TV_SHOWS])
        assertEquals(3, out.placements[CATALOG]?.size)
    }

    @Test
    fun returnsCartTakesTheMostRecentlyWatched() {
        val out = SectionMapping.assign(
            (0 until 12).map { entry("m$it", "Drama", lastPlayedAt = 100.0 + it) } + bulk(8, "d", "Drama"),
        )
        assertEquals((11 downTo 4).map { "m$it" }, out.placements.getValue(RETURNS).map { it.id })
        assertEquals(12, out.placements[DRAMA]?.size)
    }

    @Test
    fun staffPicksTakesFavoritesAfterReturns() {
        val out = SectionMapping.assign(
            listOf(
                entry("f1", "Drama", title = "Zebra", favorite = true),
                entry("f2", "Drama", title = "Apple", favorite = true),
                entry("f3", "Drama", favorite = true, lastPlayedAt = 50.0),
            ) + bulk(8, "d", "Drama"),
        )
        assertEquals(listOf("f2", "f1"), out.placements[STAFF_PICKS]?.map { it.id })
        assertEquals(listOf("f3"), out.placements[RETURNS]?.map { it.id })
    }

    @Test
    fun newReleasesTakesTheNewestAfterTheOtherFeatures() {
        val out = SectionMapping.assign(
            (0 until 30).map {
                entry(
                    "m%02d".format(it), "Drama", favorite = it == 29, addedAt = 1000.0 + it,
                    lastPlayedAt = if (it == 28) 5.0 else null,
                )
            },
        )
        assertEquals(listOf("m27", "m26", "m25", "m24", "m23"), out.placements[NEW_RELEASES]?.map { it.id })
        assertEquals(listOf("m29"), out.placements[STAFF_PICKS]?.map { it.id })
        assertEquals(listOf("m28"), out.placements[RETURNS]?.map { it.id })
    }

    @Test
    fun featureShelvesNeverFoldAndStayExclusive() {
        val entries = listOf(
            entry("r", "Drama", lastPlayedAt = 1.0),
            entry("p", "Drama", favorite = true),
            entry("n", "Drama", addedAt = 1.0),
        ) + bulk(8, "d", "Drama")
        val out = SectionMapping.assign(entries)
        assertEquals(listOf("r"), out.placements[RETURNS]?.map { it.id })
        assertEquals(listOf("p"), out.placements[STAFF_PICKS]?.map { it.id })
        assertEquals(listOf("n"), out.placements[NEW_RELEASES]?.map { it.id })
        assertTrue(out.merged.keys.none { it in SectionMapping.featureSections })
        val ids = out.placements.values.flatten().map { it.id }
        assertEquals(entries.size, ids.size)
        assertEquals(entries.size, ids.toSet().size)
    }

    @Test
    fun thresholdBoundary() {
        val keep = SectionMapping.assign(bulk(8, "h", "Horror"))
        assertEquals(8, keep.placements[HORROR]?.size)
        assertTrue(keep.merged.isEmpty())
        val fold = SectionMapping.assign(bulk(7, "h", "Horror"))
        assertNull(fold.placements[HORROR])
        assertEquals(mapOf(HORROR to THRILLER, THRILLER to CATALOG), fold.merged)
        assertEquals(7, fold.placements[CATALOG]?.size)
    }

    @Test
    fun foldStopsAtAHostThatIsFullEnough() {
        val out = SectionMapping.assign(bulk(7, "h", "Horror") + bulk(8, "t", "Thriller"))
        assertEquals(mapOf(HORROR to THRILLER), out.merged)
        assertEquals(15, out.placements[THRILLER]?.size)
    }

    @Test
    fun transitiveFold() {
        val out = SectionMapping.assign(bulk(3, "h", "Horror") + bulk(2, "t", "Suspense"))
        assertEquals(mapOf(HORROR to THRILLER, THRILLER to CATALOG), out.merged)
        assertEquals(5, out.placements[CATALOG]?.size)
    }

    @Test
    fun romanceFoldsIntoDrama() {
        val out = SectionMapping.assign(bulk(2, "r", "Romance") + bulk(8, "d", "Drama"))
        assertEquals(mapOf(ROMANCE to DRAMA), out.merged)
        assertEquals(10, out.placements[DRAMA]?.size)
    }

    @Test
    fun kidsAndCatalogNeverFold() {
        val kids = SectionMapping.assign(listOf(entry("k", "Animation", rank = 1)))
        assertEquals(1, kids.placements[KIDS]?.size)
        assertNull(kids.merged[KIDS])
        val sparse = SectionMapping.assign(bulk(3, "w", "Western"))
        assertEquals(3, sparse.placements[CATALOG]?.size)
        assertTrue(sparse.merged.isEmpty())
        assertEquals(
            emptyList<CatalogEntry>(),
            SectionMapping.assign(bulk(9, "k", "Animation", rank = 1)).placements[CATALOG],
        )
    }

    @Test
    fun emptyInput() {
        val out = SectionMapping.assign(emptyList())
        assertEquals(mapOf(CATALOG to emptyList<CatalogEntry>()), out.placements)
        assertTrue(out.merged.isEmpty())
    }

    @Test
    fun shelfOrderIsAlphabeticalWithAnIdTieBreak() {
        val ids = SectionMapping.assign(
            bulk(8, "c", "Comedy") + listOf(
                entry("2", "Comedy", title = "Zebra"),
                entry("3", "Comedy", title = "Apple"),
                entry("1", "Comedy", title = "Apple"),
            ),
        ).placements.getValue(COMEDY).map { it.id }
        assertEquals(listOf("1", "3"), ids.take(2))
        assertEquals("2", ids.last())
    }

    /** Swift compares canonically: a composed and a decomposed É are the same letter. */
    @Test
    fun shelfOrderIgnoresUnicodeForm() {
        assertEquals(0, SwiftStringOrder.compare("ÉLITE", "ÉLITE"))
        assertTrue(SwiftStringOrder.compare("ÉB", "ÉA") > 0)
        assertTrue(SwiftStringOrder.compare("🎬", "Ａ") > 0)
        assertTrue(SwiftStringOrder.compare("AB", "ABC") < 0)
    }

    @Test
    fun everyEntryLandsExactlyOnceAndShufflingChangesNothing() {
        val corpus = mixedCorpus() + (0 until 20).map {
            entry(
                "f$it", "Comedy", favorite = it % 5 == 0, addedAt = it.toDouble(),
                lastPlayedAt = if (it % 3 == 0) 500.0 - it else null,
            )
        }
        val baseline = SectionMapping.assign(corpus)
        val ids = baseline.placements.values.flatten().map { it.id }
        assertEquals(corpus.size, ids.size)
        assertEquals(corpus.size, ids.toSet().size)
        val rng = SplitMix64(0x00F1A51EuL)
        repeat(5) { assertEquals(baseline, SectionMapping.assign(shuffle(corpus, rng))) }
    }
}
