package app.finlet.store3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtSlotsTest {
    private val mb = 1024 * 1024

    @Test fun `fifteen hundred titles all fit in the default budget`() {
        val b = TextureBudget(1500, 2048, 40 * mb)
        assertEquals(1500, b.baseSlots)
        assertEquals(TextureBudget.DETAIL_MAX, b.detailSlots)
        assertTrue("${b.totalBytes}", b.totalBytes <= 40 * mb)
    }

    @Test fun `a budget is never overrun`() {
        for (boxes in intArrayOf(0, 1, 40, 300, 1500, 4000)) for (size in intArrayOf(1, 2, 8, 20, 40)) {
            val b = TextureBudget(boxes, 256, size * mb)
            assertTrue("$boxes in $size MB: ${b.totalBytes}", b.totalBytes <= size * mb)
            assertTrue(b.baseSlots <= boxes && b.detailSlots <= boxes)
        }
        assertTrue(TextureBudget(4000, 256, 20 * mb).baseSlots in 500..4000)
    }

    @Test fun `pages respect the GPU's layer limit`() {
        val b = TextureBudget(1500, 16, 40 * mb)
        assertEquals(16, b.basePerPage)
        assertEquals(16, b.detailPerPage)
    }

    @Test fun `a jacket's bytes are its ETC blocks down the chain`() {
        val s = JacketSize(16, 16, 4)
        assertEquals(3, s.levels)
        assertEquals(16 * 8 + 4 * 8 + 8, TextureBudget.bytes(s))
        // The large size's second level is exactly the small size.
        assertEquals(TextureBudget.BASE.width, TextureBudget.DETAIL.width / 2)
        assertEquals(TextureBudget.BASE.height, TextureBudget.DETAIL.height / 2)
        assertEquals(TextureBudget.BASE.spine, TextureBudget.DETAIL.spine / 2)
    }

    @Test fun `slots fill, then the farthest owner gives way`() {
        val s = ArtSlots(5, 3)
        val d = floatArrayOf(1f, 9f, 4f, 2f, 20f)
        val a = s.acquire(0, d); val b = s.acquire(1, d); val c = s.acquire(2, d)
        assertEquals(setOf(0, 1, 2), setOf(a, b, c))
        assertEquals(-1, s.evicted)
        assertEquals("held already", b, s.acquire(1, d))
        assertEquals(b, s.acquire(3, d))
        assertEquals(1, s.evicted)
        assertEquals(-1, s.slot(1))
        assertEquals(3, s.owner(b))
        assertEquals("farther than everyone", -1, s.acquire(4, d))
        assertEquals(-1, s.evicted)
    }

    @Test fun `boxes at about the same distance don't take turns`() {
        val s = ArtSlots(2, 1)
        val d = floatArrayOf(4.0f, 3.9f)
        val slot = s.acquire(0, d)
        assertEquals(-1, s.acquire(1, d))
        assertEquals(slot, s.slot(0))
        d[1] = 3f
        assertEquals(slot, s.acquire(1, d))
        assertEquals(0, s.evicted)
    }

    @Test fun `every slot has one owner after a long walk`() {
        val n = 400
        val s = ArtSlots(n, 60)
        val d = FloatArray(n)
        val r = java.util.Random(3)
        repeat(200) { step ->
            for (i in 0 until n) d[i] = kotlin.math.abs(i - step * 2f) * 0.1f + 0.01f
            repeat(30) { s.acquire(r.nextInt(n), d) }
        }
        val owners = (0 until s.capacity).map { s.owner(it) }
        assertEquals(owners.size, owners.toSet().size)
        for ((slot, box) in owners.withIndex()) assertEquals(slot, s.slot(box))
        s.clear()
        assertEquals(0, s.size)
        assertNotEquals(-1, s.acquire(7, d))
    }

    @Test fun `no capacity means no slot`() {
        assertEquals(-1, ArtSlots(3, 0).acquire(1, floatArrayOf(1f, 1f, 1f)))
    }
}
