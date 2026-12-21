package app.finlet.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class GridPrefetchTest {
    @Test
    fun emptyGridAndEmptyLayoutHaveNoWindow() {
        assertEquals(IntRange.EMPTY, gridPrefetchWindow(0, 0..3))
        assertEquals(IntRange.EMPTY, gridPrefetchWindow(20, null))
        assertEquals(IntRange.EMPTY, gridPrefetchWindow(20, IntRange.EMPTY))
    }

    @Test
    fun firstMiddleAndLastVisiblePagesStayWithinTheGrid() {
        assertEquals(0..7, gridPrefetchWindow(20, 0..3))
        assertEquals(8..15, gridPrefetchWindow(20, 8..11))
        assertEquals(17..19, gridPrefetchWindow(20, 17..19))
    }

    @Test
    fun partiallyOutOfBoundsPagesAreClamped() {
        assertEquals(0..5, gridPrefetchWindow(20, -2..2))
        assertEquals(18..19, gridPrefetchWindow(20, 18..25))
        assertEquals(IntRange.EMPTY, gridPrefetchWindow(20, -5..-1))
        assertEquals(IntRange.EMPTY, gridPrefetchWindow(20, 20..24))
    }

    @Test
    fun repeatedAndOverlappingRangesEnqueueEachUrlOnce() {
        val items = (0 until 12).toList()
        val enqueuedUrls = mutableSetOf<String>()
        val requests = mutableListOf<String>()
        fun prefetch(range: IntRange?) = enqueueGridPrefetchUrls(
            items = items,
            visibleRange = range,
            enqueuedUrls = enqueuedUrls,
            imageUrl = { "poster-$it" },
            enqueue = requests::add,
        )

        prefetch(null)
        prefetch(0..3)
        prefetch(0..3)
        prefetch(2..5)

        assertEquals((0..9).map { "poster-$it" }, requests)
    }
}
