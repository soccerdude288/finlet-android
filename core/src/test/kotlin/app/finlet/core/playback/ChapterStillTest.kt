package app.finlet.core.playback

import app.finlet.core.jellyfin.TrickplayInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChapterStillTest {
    /** The server's usual: 320 x 174 stills, ten by ten. */
    private val info = TrickplayInfo(
        width = 320, height = 174, tileWidth = 10, tileHeight = 10, thumbnailCount = 587, interval = 10_000,
    )

    @Test fun cutsTheTileOutOfAFullSizeSheet() {
        val tile = Trickplay.tile(1_234.0, info)!!
        assertEquals(1, tile.sheetIndex)
        assertEquals(Rect(960, 348, 320, 174), ChapterStill.region(tile, info, 3200, 1740))
    }

    @Test fun followsASheetTheServerScaled() {
        val tile = Trickplay.tile(1_234.0, info)!!
        assertEquals(Rect(480, 174, 160, 87), ChapterStill.region(tile, info, 1600, 870))
    }

    @Test fun neverReachesOutsideAShortLastSheet() {
        val tile = TrickplayTile(0, Rect(0, 1566, 320, 174))
        assertEquals(Rect(0, 1566, 320, 34), ChapterStill.region(tile, info, 3200, 1600))
        assertNull(ChapterStill.region(tile, info, 3200, 1000))
        assertNull(ChapterStill.region(tile, info, 0, 0))
    }

    @Test fun neverDecodesSmallerThanItIsDrawn() {
        assertEquals(1, ChapterStill.sampleSize(320, 192))
        assertEquals(2, ChapterStill.sampleSize(480, 192))
        assertEquals(4, ChapterStill.sampleSize(960, 192))
        assertEquals(1, ChapterStill.sampleSize(100, 192))
        assertEquals(1, ChapterStill.sampleSize(100, 0))
    }

    /** What the panel may add on a 2 GB TV: even a very long list of stills is small. */
    @Test fun aStillIsSmall() {
        val width = 320 / ChapterStill.sampleSize(320, 192)
        assertEquals(111_360, width * 174 * 2)
    }
}
