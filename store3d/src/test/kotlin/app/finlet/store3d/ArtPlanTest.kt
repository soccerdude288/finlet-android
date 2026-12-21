package app.finlet.store3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtPlanTest {
    private class Work : ArtPlan.Work {
        val asks = ArrayList<Pair<Int, Int>>()
        val painted = ArrayList<Int>()
        var unpaintable = -1
        override var room = true
        override val open get() = true
        override fun placeholder(box: Int, slot: Int, evicted: Int) {
            if (box == unpaintable) throw IllegalStateException("no")
            painted.add(box)
        }

        override fun ask(box: Int, width: Int) {
            asks.add(box to width)
        }
    }

    private fun boxes(n: Int) = List(n) { Box("b$it", "T", 0f, 1f, -1f - it * 0.5f, 0f, -1) }
    private fun plan(n: Int, bytes: Int = 40 * 1024 * 1024) =
        ArtPlan(boxes(n), TextureBudget(n, 256, bytes)).also { it.look(0f, 0f, 0f) }

    private val nothing: (Boolean, Int, Int) -> Unit = { _, _, _ -> }

    @Test fun `near cases are asked for large, far ones small, eight at a time`() {
        val p = plan(20)
        val w = Work()
        p.tick(1000, w, asks = true)
        assertEquals((0 until 8).toList(), w.asks.map { it.first })
        assertTrue(w.asks.all { it.second == if (it.first < 7) ArtPlan.LARGE else ArtPlan.SMALL })
        p.tick(1120, w, asks = true)
        assertEquals("none until some came", 8, w.asks.size)
    }

    @Test fun `a small cover that came for a far case is asked for again up close`() {
        val p = plan(12)
        val w = Work()
        p.accept(11, 150, nothing)
        p.tick(1000, w, asks = true)
        assertFalse("it has its small one", w.asks.any { it.first == 11 })
        p.look(0f, -5.5f, 0f)
        w.asks.clear()
        p.accept(0, 256, nothing)
        repeat(5) { t -> p.tick(2000L + t, w, asks = true); w.asks.map { it.first }.filter { it != 11 }.forEach { b -> p.accept(b, 256, nothing) } }
        assertTrue("near now, and no large one was ever asked for", (11 to ArtPlan.LARGE) in w.asks)
        p.accept(11, 150, nothing)
        w.asks.clear()
        repeat(50) { t -> p.tick(100_000L + t * 120, w, asks = true) }
        assertFalse("that is all the server has", w.asks.any { it.first == 11 })
        p.accept(11, 400, nothing)
        assertTrue("a better one that comes by itself is used", p.detail.slot(11) >= 0)
    }

    @Test fun `what comes back missing is left alone for a minute`() {
        val p = plan(1)
        val w = Work()
        p.tick(1000, w, asks = true)
        p.missing(0, 1500)
        repeat(100) { p.tick(2000L + it * 120, w, asks = true) }
        assertEquals(1, w.asks.size)
        p.tick(1500 + ArtPlan.RETRY + 1, w, asks = true)
        assertEquals(2, w.asks.size)
    }

    @Test fun `nothing is asked of a host that brings its own`() {
        val w = Work()
        plan(5).tick(1000, w, asks = false)
        assertTrue(w.asks.isEmpty())
        assertEquals(5, w.painted.size)
    }

    @Test fun `a case that can't be painted does not hold up the others`() {
        val p = plan(6)
        val w = Work().apply { unpaintable = 0 }
        repeat(3) { p.tick(1000L + it, w, asks = false) }
        assertEquals(listOf(1, 2, 3, 4, 5), w.painted)
        assertEquals("its slot went to someone else", -1, p.base.slot(0))
        p.accept(0, 256, nothing)
        assertTrue("its cover still can be", p.base.slot(0) >= 0)
    }

    /** The GPU still has the evicted one's picture in the slot, and was not told otherwise. */
    @Test fun `a cover that fails half way leaves the slot to its owner`() {
        val bytes = TextureBudget.bytes(TextureBudget.BASE) * 3
        val p = plan(8, bytes)
        assertEquals(3, p.base.capacity)
        val w = Work()
        p.tick(1000, w, asks = false)
        assertEquals(listOf(0, 1, 2), w.painted)
        p.look(0f, -4.6f, 0f)
        val before = (0 until 8).map { p.base.slot(it) }
        assertThrows(IllegalStateException::class.java) { p.accept(7, 256) { _, _, _ -> throw IllegalStateException("recycled") } }
        assertEquals(before, (0 until 8).map { p.base.slot(it) })
        var told = -1
        p.accept(7, 150) { _, _, evicted -> told = evicted }
        assertTrue("and next time the GPU hears who lost it", told in 0..2)
        assertEquals(-1, p.base.slot(told))
    }

    @Test fun `a lost context starts over, and remembers what is only small`() {
        val p = plan(1)
        val w = Work()
        p.tick(1000, w, asks = true)
        p.accept(0, 150, nothing)
        p.clear()
        p.tick(2000, w, asks = true)
        assertEquals(listOf(0 to ArtPlan.LARGE, 0 to ArtPlan.SMALL), w.asks)
        assertEquals(2, w.painted.size)
    }

    @Test fun `a buffer survives whatever happens to what was in it`() {
        val pool = UploadPool(2, false, 8)
        repeat(20) {
            runCatching { pool.lend { throw IllegalStateException("encoder") } }
            runCatching { pool.lend { throw OutOfMemoryError() } }
        }
        assertEquals(2, pool.left)
        var u: Upload? = null
        pool.lend { u = it }
        assertEquals("handed on", 1, pool.left)
        pool.giveBack(u!!)
        assertEquals(2, pool.left)
    }

    @Test fun `within says what acquire would do`() {
        val random = java.util.Random(3)
        repeat(300) {
            val n = 2 + random.nextInt(10)
            val s = ArtSlots(n, 1 + random.nextInt(n))
            val d = FloatArray(n) { random.nextFloat() * 9 }
            repeat(random.nextInt(8)) { s.acquire(random.nextInt(n), d) }
            for (i in 0 until n) d[i] = random.nextFloat() * 9
            val box = random.nextInt(n)
            if (s.slot(box) >= 0) return@repeat
            val would = d[box] < s.within(d)
            assertEquals(would, s.acquire(box, d) >= 0)
        }
    }
}
