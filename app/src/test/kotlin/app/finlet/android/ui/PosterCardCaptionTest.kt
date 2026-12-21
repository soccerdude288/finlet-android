package app.finlet.android.ui

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

class PosterCardCaptionTest {
    @Test
    fun episodeWithSeriesShowsSeriesAndNumberedName() {
        val caption = posterCardCaption(episode(seriesName = "  The Series  ", indexNumber = 1))

        assertEquals(PosterCardCaption("The Series", "1. Pilot"), caption)
        assertEquals("The Series, 1. Pilot", caption.accessibilityLabel)
    }

    @Test
    fun episodeSubTextIncludesRuntimeWhenAvailable() {
        val caption = posterCardCaption(
            episode(seriesName = "The Series", indexNumber = 2, runTimeTicks = 1_800_000_000L),
        )

        assertEquals(PosterCardCaption("The Series", "2. Pilot · 3 min"), caption)
    }

    @Test
    fun episodeWithoutSeriesFallsBackToNumberedName() {
        assertEquals(
            PosterCardCaption("1. Pilot"),
            posterCardCaption(episode(seriesName = " \n ", indexNumber = 1)),
        )
        assertEquals(
            PosterCardCaption("Pilot"),
            posterCardCaption(episode(seriesName = null, indexNumber = null)),
        )
    }

    @Test
    fun movieCaptionIsUnchangedEvenIfSeriesNameIsPresent() {
        val movie = MediaItem(
            id = "movie",
            name = "The Movie",
            type = JellyfinItemType.MOVIE,
            seriesName = "Unrelated",
            indexNumber = 1,
        )

        assertEquals(PosterCardCaption("The Movie"), posterCardCaption(movie))
        assertEquals("The Movie", posterCardCaption(movie).accessibilityLabel)
    }

    private fun episode(
        seriesName: String?,
        indexNumber: Int?,
        runTimeTicks: Long? = null,
    ) = MediaItem(
        id = "episode",
        name = "Pilot",
        type = JellyfinItemType.EPISODE,
        seriesName = seriesName,
        indexNumber = indexNumber,
        runTimeTicks = runTimeTicks,
    )
}
