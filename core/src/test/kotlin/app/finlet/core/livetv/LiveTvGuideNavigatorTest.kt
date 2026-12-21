package app.finlet.core.livetv

import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveTvGuideNavigatorTest {

    private val programs = mapOf(
        "a" to listOf(program("a0", "a", 0, 30), program("a1", "a", 30, 60), program("a2", "a", 90, 30), program("a3", "a", 120, 240)),
        "b" to listOf(program("b0", "b", -60, 75), program("b1", "b", 15, 165), program("b2", "b", 180, 60)),
        "c" to emptyList(),
    )

    private fun grid(now: Long = 20, from: Long = 0, to: Long = 360, ids: List<String> = listOf("a", "b", "c")) = LiveTvGuideGrid(
        channelIds = ids,
        from = minutes(from),
        to = minutes(to),
        now = minutes(now),
        span = Duration.ofMinutes(120),
        cells = { id -> LiveTvGuideLayout.cells(id, programs[id].orEmpty(), minutes(from), minutes(to)) },
    )

    private fun LiveTvGuideCursor.cellId(grid: LiveTvGuideGrid) = LiveTvGuideNavigator.cell(this, grid)?.id

    private fun LiveTvGuideCursor.go(vararg moves: LiveTvGuideMove, grid: LiveTvGuideGrid = grid()): LiveTvGuideCursor =
        moves.fold(this) { cursor, move -> LiveTvGuideNavigator.move(cursor, move, grid)!! }

    private val start get() = LiveTvGuideNavigator.start(grid())!!

    @Test
    fun `focus starts on what is airing on the first channel`() {
        assertEquals("a0", start.cellId(grid()))
        assertNull(LiveTvGuideNavigator.start(grid(ids = emptyList())))
    }

    @Test
    fun `up and down keep to the same time`() {
        val grid = grid()
        val down = start.go(LiveTvGuideMove.DOWN)
        assertEquals("b1", down.cellId(grid))
        assertEquals("a0", down.go(LiveTvGuideMove.UP).cellId(grid))
        val later = start.go(LiveTvGuideMove.RIGHT, LiveTvGuideMove.RIGHT)
        assertEquals("a2", later.cellId(grid))
        assertEquals("back to the same programme", "a2", later.go(LiveTvGuideMove.DOWN, LiveTvGuideMove.UP).cellId(grid))
    }

    @Test
    fun `a channel without listings is still a stop`() {
        val grid = grid()
        val last = start.go(LiveTvGuideMove.DOWN, LiveTvGuideMove.DOWN)
        assertEquals("c", last.channelId)
        assertNull(LiveTvGuideNavigator.cell(last, grid)!!.program)
        assertEquals("the last row stays put", last, last.go(LiveTvGuideMove.DOWN))
    }

    @Test
    fun `up from the first row leaves the guide`() {
        assertNull(LiveTvGuideNavigator.move(start, LiveTvGuideMove.UP, grid()))
    }

    @Test
    fun `left at the left edge stays`() {
        assertEquals(start, start.go(LiveTvGuideMove.LEFT))
    }

    /** Anchored at the programme's start, Down would land on what already ended elsewhere. */
    @Test
    fun `coming back to an airing programme anchors at now`() {
        val grid = grid()
        val back = start.go(LiveTvGuideMove.RIGHT, LiveTvGuideMove.LEFT)
        assertEquals(minutes(20), back.anchor)
        assertEquals("b1", back.go(LiveTvGuideMove.DOWN).cellId(grid))
    }

    @Test
    fun `the view scrolls only when a cell would not show`() {
        val one = start.go(LiveTvGuideMove.RIGHT)
        assertEquals(t0, one.viewStart)
        val two = one.go(LiveTvGuideMove.RIGHT)
        assertEquals("a2 starts with a full slot still to show", t0, two.viewStart)
        val three = two.go(LiveTvGuideMove.RIGHT)
        assertEquals("a3 starts at the right edge", minutes(90), three.viewStart)
        assertEquals(minutes(90), three.go(LiveTvGuideMove.LEFT).viewStart)
        assertEquals(minutes(30), three.go(LiveTvGuideMove.LEFT, LiveTvGuideMove.LEFT).viewStart)
    }

    @Test
    fun `left uncovers the start of the edge programme`() {
        val scrolled = LiveTvGuideCursor("b", minutes(20), viewStart = minutes(60))
        assertEquals(t0, scrolled.go(LiveTvGuideMove.LEFT).viewStart)
    }

    @Test
    fun `the cursor survives the window rolling and channels going`() {
        val rolled = grid(now = 65, from = 60)
        val settled = LiveTvGuideNavigator.settle(start, rolled)!!
        assertEquals("a", settled.channelId)
        assertEquals(minutes(65), settled.anchor)
        assertEquals(minutes(60), settled.viewStart)

        val ahead = LiveTvGuideCursor("a", minutes(200), viewStart = minutes(120))
        assertEquals("a moment still ahead is kept", ahead, LiveTvGuideNavigator.settle(ahead, rolled))
        val gone = LiveTvGuideNavigator.settle(start.copy(channelId = "gone"), grid())!!
        assertEquals("a", gone.channelId)
        assertEquals("a", LiveTvGuideNavigator.settle(null, grid())!!.channelId)
        val past = LiveTvGuideNavigator.settle(LiveTvGuideCursor("a", minutes(900), minutes(800)), grid())!!
        assertEquals("a3", past.cellId(grid()))
    }
}
