package app.finlet.core.store

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.UserItemData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoreCatalogTest {
    private fun item(id: String, type: JellyfinItemType = JellyfinItemType.MOVIE) =
        MediaItem(id = id, name = "The $id", type = type)

    @Test
    fun sortTitleDropsALeadingArticle() {
        assertEquals("IRON GIANT", StoreCatalog.sortTitle("The Iron Giant"))
        assertEquals("AMERICAN TAIL", StoreCatalog.sortTitle("An American Tail"))
        assertEquals("BUG'S LIFE", StoreCatalog.sortTitle("a Bug's Life"))
        assertEquals("THEM!", StoreCatalog.sortTitle("Them!"))
        assertEquals("", StoreCatalog.sortTitle(""))
    }

    @Test
    fun stocksMoviesSeriesAndVideosOnceEach() {
        val entries = StoreCatalog.entries(
            listOf(
                item("a"), item("b", JellyfinItemType.SERIES), item("c", JellyfinItemType.VIDEO),
                item("d", JellyfinItemType.EPISODE), item("e", JellyfinItemType.SEASON),
                item("f", JellyfinItemType.BOX_SET), item("g", JellyfinItemType.PROGRAM), item("a"),
            ),
        ) { it.id == "b" }
        assertEquals(listOf("a", "b", "c"), entries.map { it.id })
        assertEquals(listOf(CatalogKind.MOVIE, CatalogKind.SERIES, CatalogKind.OTHER), entries.map { it.kind })
        assertEquals(listOf(false, true, false), entries.map { it.isFavorite })
    }

    @Test
    fun carriesTheFieldsThePipelineReads() {
        val e = StoreCatalog.entry(
            MediaItem(
                id = "x", name = "The Iron Giant", type = JellyfinItemType.MOVIE, genres = listOf("Animation"),
                officialRating = "pg", productionYear = 1999, imageTags = mapOf("Primary" to "tag"),
                dateCreated = "2026-01-02T03:04:05.5Z",
                userData = UserItemData(lastPlayedDate = "2026-01-03T00:00:00Z"),
            ),
            isFavorite = true,
        )
        assertEquals(3, e.ratingRank)
        assertEquals(1999, e.premiereYear)
        assertEquals("tag", e.primaryImageTag)
        assertEquals(1767323045.5, e.addedAt!!, 1e-6)
        assertEquals(1767398400.0, e.lastPlayedAt!!, 1e-6)
        val bare = StoreCatalog.entry(item("y").copy(officialRating = "NR"), false)
        assertNull(bare.ratingRank)
        assertNull(bare.addedAt)
        assertNull(bare.lastPlayedAt)
    }

    @Test
    fun theSeedIsTheServerAndTheProfile() {
        assertEquals(StableHash.hash("server|nina"), StoreCatalog.seed("server", "nina"))
    }
}
