package app.finlet.android.ui

import app.finlet.android.ui.detail.DetailKeys
import app.finlet.android.ui.detail.DetailMemories
import app.finlet.android.ui.detail.DetailScroll
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DetailPageUiTest {
    private fun distance(offset: Float, size: Float) =
        DetailScroll.distance(offset, size, container = 1080f, lead = 140f, trail = 170f)

    @Test fun whatIsAlreadyOnScreenWithItsCaptionsDoesNotMoveThePage() {
        assertEquals(0f, distance(700f, 90f), 0f)
        assertEquals(0f, distance(140f, 90f), 0f)
    }

    @Test fun aCardNearAnEdgeScrollsJustFarEnoughForItsTitleOrCaption() {
        assertEquals("its caption stays below it", 140f, distance(1000f, 50f), 0f)
        assertEquals("its row's title stays above it", -100f, distance(40f, 270f), 0f)
    }

    @Test fun comingBackFromAChildPageRestoresTheParentsPlace() {
        val memories = DetailMemories()
        val parent = memories.page(1)
        parent.focus.noteFocused("episode:e9")
        val child = memories.page(2)
        assertNull("a new page has no history: it opens on Play", child.focus.lastKey)
        child.focus.restore(fallback = DetailKeys.PLAY)
        assertEquals(DetailKeys.PLAY, child.focus.pendingKey)

        assertSame("the parent's page is kept under the child", parent, memories.page(1))
        memories.page(1).focus.restore(fallback = DetailKeys.PLAY)
        assertEquals("episode:e9", memories.page(1).focus.pendingKey)
        assertNotSame("the closed child is forgotten", child, memories.page(2))
    }

    @Test fun theSamePageComingBackFromThePlayerKeepsItsScroll() {
        val memories = DetailMemories()
        assertSame(memories.page(3).list, memories.page(3).list)
        val rail = memories.page(3).row("episodes:s1", start = 8)
        assertSame(rail, memories.page(3).row("episodes:s1", start = 0))
        assertEquals("a rail opens scrolled to its target", 8, rail.firstVisibleItemIndex)
        memories.reset()
        assertNotSame(rail, memories.page(3).row("episodes:s1"))
    }
}
