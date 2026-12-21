package app.finlet.core.store

import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shelves changed while the visitor was in the shop: where they are then. */
class StoreMoveTest {
    private val entries = StoreTestSupport.library(300)

    private fun shop(list: List<CatalogEntry>) = VideoStore.build(list, 7uL, density = StoreDensity.SHOP)

    private fun VideoStore.id(slot: Int) = blueprint.layout.slots[slot].itemId

    private fun VideoStore.without(vararg ids: String) = shop(entries.filter { it.id !in ids })

    private fun StoreController.run(seconds: Float) {
        repeat((seconds * 60).toInt()) { update(1f / 60) }
    }

    private fun inHand(store: VideoStore, slot: Int) = StoreController(store).also {
        assertTrue(it.jumpTo(store.id(slot)))
        it.ok()
        it.run(1f)
        assertEquals(StoreMode.INSPECT, it.mode)
    }

    @Test
    fun theSameShopKeepsTheVisitExactly() {
        val before = shop(entries)
        val parked = inHand(before, 50).park()
        assertSame(parked, parked.movedTo(before, shop(entries)))
    }

    @Test
    fun aBoxInHandStaysInHandWhileAnotherTitleGoes() {
        val before = shop(entries)
        for (slot in 0 until before.world.slotCount step 7) {
            val c = inHand(before, slot)
            c.press(StoreKey.DOWN)
            c.release(StoreKey.DOWN)
            c.press(StoreKey.RIGHT)
            c.release(StoreKey.RIGHT)
            c.run(1f)
            val after = before.without(before.id((slot + 3) % before.world.slotCount))
            val b = StoreController(after).also { it.restore(c.park().movedTo(before, after)) }
            assertEquals(StoreMode.INSPECT, b.mode)
            assertEquals(before.id(slot), b.selectedItemId)
            assertEquals(StoreAction.DETAILS, b.action)
            assertTrue(b.showingBack)
            assertEquals("the hand does not move", 1f, b.held.progress, 1e-4f)
            assertEquals(after.world.slotIndex(before.id(slot)), b.held.slot)
            assertTrue(b.isIdle)
            b.ok()
            assertTrue(generateSequence { b.pollEvent() }.any { it == StoreEvent.OpenDetails(before.id(slot)) })
        }
    }

    @Test
    fun aTitleThatWentLeavesTheVisitorAtItsNeighbour() {
        val before = shop(entries)
        for (slot in 0 until before.world.slotCount step 5) for (picked in listOf(false, true)) {
            val c = StoreController(before)
            assertTrue(c.jumpTo(before.id(slot)))
            if (picked) c.ok()
            c.run(0.4f)
            val after = before.without(before.id(slot))
            val b = StoreController(after).also { it.restore(c.park().movedTo(before, after)) }
            assertEquals("a step back from what went", StoreMode.BROWSE, b.mode)
            assertNotEquals(before.id(slot), b.selectedItemId)
            assertEquals(-1, b.held.slot)
            val was = before.world.slotIndex(b.selectedItemId!!)
            val dx = before.world.slotX(was) - before.world.slotX(slot)
            val dz = before.world.slotZ(was) - before.world.slotZ(slot)
            val alone = before.shelves.run(was) != before.shelves.run(slot)
            assertTrue("slot $slot", alone || sqrt(dx * dx + dz * dz) < 1.5f)
        }
    }

    @Test
    fun walkingItIsTheSameShelfInFrontAtTheSameDistance() {
        val before = shop(entries)
        val rng = SplitMix64(5uL)
        var moved = 0
        for (slot in 0 until before.world.slotCount step 11) {
            val c = StoreController(before)
            assertTrue(c.jumpTo(before.id(slot)))
            c.back()
            c.run(1f)
            assertEquals(StoreMode.WALK, c.mode)
            val seen = c.park().highlightedId ?: continue
            val gone = generateSequence { before.id((rng.next() % before.world.slotCount.toULong()).toInt()) }.first { it != seen }
            val after = before.without(gone)
            val parked = c.park().movedTo(before, after)
            val b = StoreController(after).also { it.restore(parked) }
            assertEquals(StoreMode.WALK, b.mode)
            assertTrue(after.world.isClear(b.walkerX, b.walkerZ, StoreController.RADIUS))
            val i = after.world.slotIndex(seen)
            val o = before.world.slotIndex(seen)
            fun reach(w: StoreWorld, s: Int, x: Float, z: Float) =
                (x - w.slotX(s)) * w.facingX(s) + (z - w.slotZ(s)) * w.facingZ(s)
            assertEquals(reach(before.world, o, c.walkerX, c.walkerZ), reach(after.world, i, b.walkerX, b.walkerZ), 0.25f)
            val was = StoreWalkMath.wrappedYaw(c.walkerYaw - ShelfMap.yawToward(-before.world.facingX(o), -before.world.facingZ(o)))
            val now = StoreWalkMath.wrappedYaw(b.walkerYaw - ShelfMap.yawToward(-after.world.facingX(i), -after.world.facingZ(i)))
            assertTrue("$was $now", abs(StoreWalkMath.wrappedYaw(was - now)) < 1e-3f)
            if (parked.x != c.walkerX || parked.z != c.walkerZ) moved++
        }
        assertTrue("some did move along", moved > 0)
    }

    @Test
    fun anEmptiedShopPutsTheVisitorDown() {
        val before = shop(entries)
        val after = shop(emptyList())
        val c = inHand(before, 10)
        val parked = c.park().movedTo(before, after)
        assertNull(parked.selectedId)
        val b = StoreController(after).also { it.restore(parked) }
        assertEquals(StoreMode.WALK, b.mode)
        assertNull(b.focusedItemId)
        assertEquals(-1, b.held.slot)
    }

    /** Wherever they stood and whatever went: on the floor, and never at what is gone. */
    @Test
    fun anyVisitAndAnyChangeLandsSomewhereWalkable() {
        val rng = SplitMix64(17uL)
        fun draw(n: Int) = (rng.next() % n.toULong()).toInt()
        repeat(60) {
            val before = shop(entries.filter { draw(10) > 1 })
            val c = StoreController(before, start = before.entrance)
            repeat(12) {
                when (draw(6)) {
                    0 -> c.ok()
                    1 -> c.longOk()
                    2 -> c.back()
                    else -> StoreKey.entries[draw(4)].let { k -> c.press(k); c.run(draw(90) / 60f); c.release(k) }
                }
                c.run(draw(30) / 60f)
            }
            val after = shop(entries.filter { draw(10) > 2 })
            val b = StoreController(after).also { it.restore(c.park().movedTo(before, after)) }
            assertTrue(after.world.isClear(b.walkerX, b.walkerZ, 0.29f))
            b.run(1f)
            b.releaseAll()
            b.run(3f)
            assertTrue(b.isIdle)
        }
    }
}
