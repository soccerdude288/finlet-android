package app.finlet.core.library

import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailHeroArtTest {
    @Test
    fun prefersItemBackdropThenPrimaryThumbThenAncestor() {
        val withBackdrop = MediaItem(
            id = "m1",
            name = "Movie",
            type = JellyfinItemType.MOVIE,
            backdropImageTags = listOf("bd"),
            imageBlurHashes = mapOf("Backdrop" to mapOf("bd" to "hash-bd")),
        )
        val art = DetailHeroArtResolver.resolve(withBackdrop, ancestor = null)
        assertEquals("m1", art.itemId)
        assertEquals(ImageKind.BACKDROP, art.kind)
        assertEquals("bd", art.tag)
        assertEquals("hash-bd", art.blurHash)

        val withPrimary = MediaItem(
            id = "m2",
            name = "Movie",
            type = JellyfinItemType.MOVIE,
            imageTags = mapOf("Primary" to "p1"),
        )
        val primary = DetailHeroArtResolver.resolve(withPrimary, ancestor = null)
        assertEquals(ImageKind.PRIMARY, primary.kind)
        assertEquals("p1", primary.tag)
    }

    @Test
    fun fallsBackToSeasonThenSeriesWhenEpisodeHasNoArt() {
        val episode = MediaItem(
            id = "e1",
            name = "Ep",
            type = JellyfinItemType.EPISODE,
            seasonId = "season1",
            seriesId = "series1",
        )
        assertEquals(listOf("season1", "series1"), DetailHeroArtResolver.ancestorFetchIds(episode))
        assertFalse(DetailHeroArtResolver.hasUsableArt(episode))

        val season = MediaItem(
            id = "season1",
            name = "S1",
            type = JellyfinItemType.SEASON,
            imageTags = mapOf("Primary" to "sp"),
        )
        val fromSeason = DetailHeroArtResolver.resolve(episode, ancestor = season)
        assertEquals("season1", fromSeason.itemId)
        assertEquals(ImageKind.PRIMARY, fromSeason.kind)

        val series = MediaItem(
            id = "series1",
            name = "Show",
            type = JellyfinItemType.SERIES,
            backdropImageTags = listOf("sb"),
        )
        val fromSeries = DetailHeroArtResolver.resolve(episode, ancestor = series)
        assertEquals("series1", fromSeries.itemId)
        assertEquals(ImageKind.BACKDROP, fromSeries.kind)
    }

    @Test
    fun skipsAncestorFetchWhenItemAlreadyHasArt() {
        val episode = MediaItem(
            id = "e1",
            name = "Ep",
            type = JellyfinItemType.EPISODE,
            seasonId = "season1",
            seriesId = "series1",
            imageTags = mapOf("Thumb" to "t1"),
        )
        assertTrue(DetailHeroArtResolver.hasUsableArt(episode))
        assertTrue(DetailHeroArtResolver.ancestorFetchIds(episode).isEmpty())
    }
}
