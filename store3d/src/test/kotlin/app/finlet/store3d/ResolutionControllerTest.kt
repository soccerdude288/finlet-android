package app.finlet.store3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResolutionControllerTest {
    private val v = 16_666_667L
    private val step = ResolutionController.SETTLE_FRAMES + ResolutionController.WINDOW
    private fun controller(start: Int = 0) = ResolutionController(intArrayOf(1080, 900, 720, 540), start, v)

    private fun ResolutionController.run(frames: Int, gap: Long): Int = run(frames) { gap }

    private inline fun ResolutionController.run(frames: Int, gap: (Int) -> Long): Int {
        var changes = 0
        repeat(frames) { if (onFrame(gap(it))) changes++ }
        return changes
    }

    /** A GPU that needs [at1080] ms at 1080 and scales with pixels, behind vsync. */
    private fun ResolutionController.gpu(at1080: Double): Long {
        val cost = (at1080 * 1e6 * height * height / (1080.0 * 1080)).toLong()
        return ((cost + v - 1) / v) * v
    }

    @Test fun `steady frames at the top change nothing`() {
        val c = controller()
        assertEquals(0, c.run(5000, v))
        assertEquals(1080, c.height)
    }

    @Test fun `jitter around the refresh is not slowness`() {
        val c = controller()
        assertEquals(0, c.run(3000) { if (it % 2 == 0) v - 2_000_000 else v + 2_000_000 })
    }

    @Test fun `missed frames step down`() {
        val c = controller()
        c.run(step) { if (it % 5 == 0) v * 2 else v }
        assertEquals(900, c.height)
    }

    @Test fun `a rate a little under the panel's steps down too`() {
        val c = controller()
        c.run(step, 20_000_000)
        assertEquals(900, c.height)
    }

    @Test fun `one long stall is forgiven`() {
        val c = controller()
        assertEquals(0, c.run(400) { if (it == 100) 900_000_000 else v })
    }

    @Test fun `it settles on the level that fits and stays there`() {
        val c = controller()
        var changes = 0
        // Ten minutes.
        repeat(60 * 600) { if (c.onFrame(c.gpu(22.0))) changes++ }
        assertEquals(900, c.height)
        assertTrue("changed $changes times in ten minutes", changes <= 14)
    }

    @Test fun `a GPU far too slow walks down to what fits`() {
        val c = controller()
        repeat(60 * 20) { c.onFrame(c.gpu(36.0)) }
        assertEquals(720, c.height)
    }

    @Test fun `a gain that vsync hides is still found`() {
        val c = controller()
        // 1080 and 900 both take two refreshes, 720 takes one.
        repeat(60 * 20) { c.onFrame(c.gpu(30.0)) }
        assertEquals(720, c.height)
    }

    @Test fun `when fewer pixels don't help it goes back up`() {
        val c = controller()
        var lowest = 0
        var below = 0
        repeat(60 * 120) {
            c.onFrame(v * 2)
            lowest = maxOf(lowest, c.level)
            if (c.level > 0) below++
        }
        assertEquals("two tries, no more", 2, lowest)
        assertTrue("spent $below of 7200 frames lower", below < 1000)
    }

    @Test fun `on a TV where scaling costs more than it saves it stays large`() {
        val c = controller()
        val r = java.util.Random(5)
        var large = 0
        repeat(60 * 300) {
            // Native 19 ms, anything scaled 21 ms, with noise from what is in view.
            val base = if (c.level == 0) 19.0 else 21.0
            c.onFrame(((base + r.nextGaussian() * 2.5) * 1e6).toLong())
            if (it > 60 * 30 && c.level == 0) large++
        }
        assertTrue("large for $large frames", large > 60 * 270 * 8 / 10)
    }

    @Test fun `a level that failed is not tried again soon`() {
        val c = controller()
        c.run(step) { if (it % 3 == 0) v * 2 else v }
        assertEquals(900, c.height)
        c.run(ResolutionController.BAN_FRAMES - 100, v)
        assertEquals(900, c.height)
        c.run(400, v)
        assertEquals(1080, c.height)
    }

    @Test fun `a long calm steps up one level at a time`() {
        val c = controller(start = 3)
        c.run(ResolutionController.CALM_FRAMES + ResolutionController.SETTLE_FRAMES, v)
        assertEquals(720, c.height)
    }

    @Test fun `it may not raise while told not to`() {
        val c = controller(start = 3)
        repeat(2000) { c.onFrame(v, mayRaise = false) }
        assertEquals(540, c.height)
    }

    @Test fun `it never leaves the ladder`() {
        val c = controller()
        repeat(60 * 60) { c.onFrame(c.gpu(60.0)) }
        assertEquals(540, c.height)
        assertEquals(0, controller(start = 99).run(100, v * 3))
    }

    @Test fun `the ladder fits the view`() {
        assertEquals(1080, ResolutionController.ladder(1080).first())
        assertEquals(1080, ResolutionController.ladder(2160).first())
        assertEquals(720, ResolutionController.ladder(720).first())
        assertTrue(ResolutionController.ladder(1080).last() >= 360)
        assertEquals(listOf(200), ResolutionController.ladder(200).toList())
    }

    @Test fun `the next view goes on at the size that held`() {
        val kept = StoreResolution()
        val levels = intArrayOf(1080, 900, 720, 540)
        assertEquals("nothing known yet", null, kept.resume(levels, v))
        val c = controller()
        repeat(40) { c.run(step) { c.gpu(22.0) } }
        assertTrue("${c.height}", c.height < 1080)
        kept.keep(c)
        val next = kept.resume(levels, v)!!
        assertEquals(c.height, next.height)
        assertTrue("a new one: the old view's thread may not be done with its own", next !== c)
        // It knows what does not hold, so it does not go looking again at once.
        assertEquals(0, next.run(ResolutionController.CALM_FRAMES * 2) { next.gpu(22.0) })
        assertEquals("another screen", null, kept.resume(intArrayOf(720, 540), v))
        assertEquals("another refresh", null, kept.resume(levels, 20_000_000L))
    }
}
