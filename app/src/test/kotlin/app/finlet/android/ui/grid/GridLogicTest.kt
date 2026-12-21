package app.finlet.android.ui.grid

import app.finlet.android.TestHarness.Companion.movie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GridLogicTest {
    private val items = listOf(movie("a"), movie("b"), movie("c"))

    @Test
    fun focusReturnsToTheSamePosterOrTheArrangeButton() {
        assertEquals("item:b", gridFocusKey("item:b", items))
        assertEquals(ARRANGE_KEY, gridFocusKey(ARRANGE_KEY, items))
    }

    @Test
    fun focusFallsToTheFirstPosterWhenItsPlaceIsGone() {
        assertEquals("first visit", "item:a", gridFocusKey(null, items))
        assertEquals("filtered out", "item:a", gridFocusKey("item:gone", items))
        assertEquals("the message's button went with it", "item:a", gridFocusKey(CLEAR_KEY, items))
        assertEquals(CLEAR_KEY, gridFocusKey("item:a", emptyList()))
    }

    @Test
    fun backLeavesOnlyFromTheTop() {
        assertFalse(backGoesToTop(0, 0))
        assertTrue(backGoesToTop(0, 40))
        assertTrue(backGoesToTop(7, 0))
    }

    @Test
    fun focusMovesToANeighbourOfAPosterThatLeaves() {
        assertEquals("b", focusAfterRemoval("a", items))
        assertEquals("b", focusAfterRemoval("c", items))
        assertNull(focusAfterRemoval("a", items.take(1)))
        assertNull(focusAfterRemoval("gone", items))
    }
}
