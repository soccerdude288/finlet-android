package app.finlet.core.playback

import app.finlet.core.jellyfin.TrickplayInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrickplayMathTest {

    // MARK: Manifest selection

    private fun info(width: Int): TrickplayInfo = TrickplayInfo(
        width = width,
        height = width * 9 / 16,
        tileWidth = 10,
        tileHeight = 10,
        thumbnailCount = 100,
        interval = 10000,
    )

    @Test
    fun manifestPrefersMatchingSourceAndLargestWidthUnderCap() {
        val trickplay: Map<String, Map<String, TrickplayInfo>> = mapOf(
            "src-1" to mapOf(
                "192" to info(192), "320" to info(320), "960" to info(960),
            ),
            "src-2" to mapOf("480" to info(480)),
        )
        val picked = Trickplay.manifest(trickplay, mediaSourceID = "src-1")
        // Largest ≤ 480 wins; 960 is wasteful.
        assertEquals(320, picked?.width)

        val other = Trickplay.manifest(trickplay, mediaSourceID = "src-2")
        assertEquals(480, other?.width)
    }

    @Test
    fun manifestFallsBackWhenSourceUnknownOrOnlyLargeWidths() {
        val trickplay: Map<String, Map<String, TrickplayInfo>> = mapOf(
            "only" to mapOf("960" to info(960)),
        )
        // Unknown source id → any entry; only width above the cap → smallest.
        assertEquals(960, Trickplay.manifest(trickplay, mediaSourceID = "nope")?.width)
        assertEquals(960, Trickplay.manifest(trickplay, mediaSourceID = null)?.width)
        assertNull(Trickplay.manifest(null, mediaSourceID = "x"))
        assertNull(Trickplay.manifest(emptyMap(), mediaSourceID = "x"))
    }

    // MARK: Tile math (the classic off-by-one territory)

    /** 320×180 thumbs, 4×3 grid (12 per sheet), 50 thumbs, 10s interval. */
    private val grid = TrickplayInfo(
        width = 320,
        height = 180,
        tileWidth = 4,
        tileHeight = 3,
        thumbnailCount = 50,
        interval = 10_000,
    )

    @Test
    fun thumbnailIndexFromPosition() {
        assertEquals(0, Trickplay.thumbnailIndex(seconds = 0.0, info = grid))
        assertEquals(0, Trickplay.thumbnailIndex(seconds = 9.999, info = grid))
        assertEquals(1, Trickplay.thumbnailIndex(seconds = 10.0, info = grid))
        assertEquals(12, Trickplay.thumbnailIndex(seconds = 125.0, info = grid))
        // Clamped: positions past the end use the last thumbnail…
        assertEquals(49, Trickplay.thumbnailIndex(seconds = 9_999.0, info = grid))
        // …and negative positions the first.
        assertEquals(0, Trickplay.thumbnailIndex(seconds = -5.0, info = grid))
    }

    @Test
    fun firstTileOfFirstSheet() {
        val tile = Trickplay.tile(seconds = 0.0, info = grid)
        assertEquals(
            TrickplayTile(sheetIndex = 0, rect = Rect(x = 0, y = 0, width = 320, height = 180)),
            tile,
        )
    }

    @Test
    fun rowMajorWalkWithinASheet() {
        // Thumb 5 (50–60s): row 1, column 1 of sheet 0.
        val tile = Trickplay.tile(seconds = 55.0, info = grid)
        assertEquals(0, tile?.sheetIndex)
        assertEquals(Rect(x = 320, y = 180, width = 320, height = 180), tile?.rect)
    }

    @Test
    fun lastTileOfASheetThenFirstOfNext() {
        // Thumb 11 = last cell of sheet 0 (row 2, col 3).
        val last = Trickplay.tile(seconds = 110.0, info = grid)
        assertEquals(0, last?.sheetIndex)
        assertEquals(Rect(x = 960, y = 360, width = 320, height = 180), last?.rect)

        // Thumb 12 = first cell of sheet 1 — NOT cell 12 of sheet 0.
        val next = Trickplay.tile(seconds = 120.0, info = grid)
        assertEquals(1, next?.sheetIndex)
        assertEquals(Rect(x = 0, y = 0, width = 320, height = 180), next?.rect)
    }

    @Test
    fun lastThumbnailLandsInPartialFinalSheet() {
        // Thumb 49: sheet 4 (49 / 12), cell 1 within it (49 % 12 = 1).
        val tile = Trickplay.tile(seconds = 490.0, info = grid)
        assertEquals(4, tile?.sheetIndex)
        assertEquals(Rect(x = 320, y = 0, width = 320, height = 180), tile?.rect)

        // Way past the end clamps to the same final thumbnail.
        assertEquals(tile, Trickplay.tile(seconds = 99_999.0, info = grid))
    }

    @Test
    fun sheetCount() {
        assertEquals(5, grid.sheetCount) // 50 thumbs / 12 per sheet → 5 sheets
        assertEquals(1, info(320).sheetCount) // 100 thumbs, 100 per sheet
        assertEquals(0, grid.copy(thumbnailCount = 0).sheetCount)
        // Exactly 4 sheets — no phantom 5th.
        assertEquals(4, grid.copy(thumbnailCount = 48).sheetCount)
    }

    @Test
    fun degenerateManifestsYieldNoTile() {
        assertNull(Trickplay.tile(seconds = 10.0, info = grid.copy(thumbnailCount = 0)))
        assertNull(Trickplay.tile(seconds = 10.0, info = grid.copy(interval = 0)))
        assertNull(Trickplay.tile(seconds = 10.0, info = grid.copy(tileWidth = 0)))
    }

    @Test
    fun singleColumnGrid() {
        // 1×5 grid: every thumb advances one ROW, sheet flips every 5.
        val column = TrickplayInfo(
            width = 100, height = 56, tileWidth = 1, tileHeight = 5,
            thumbnailCount = 12, interval = 1000,
        )
        val third = Trickplay.tile(seconds = 3.0, info = column)
        assertEquals(0, third?.sheetIndex)
        assertEquals(Rect(x = 0, y = 3 * 56, width = 100, height = 56), third?.rect)

        val sixth = Trickplay.tile(seconds = 5.0, info = column)
        assertEquals(1, sixth?.sheetIndex)
        assertEquals(Rect(x = 0, y = 0, width = 100, height = 56), sixth?.rect)
    }
}
