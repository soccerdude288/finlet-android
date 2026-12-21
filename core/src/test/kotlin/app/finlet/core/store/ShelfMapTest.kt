package app.finlet.core.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Swift `StoreBrowseTests` assertions, and what a D-pad store needs on top. */
class ShelfMapTest {
    private val north = Vec3(0f, 0f, 1f)

    private fun slot(id: String, x: Float, y: Float, z: Float = 2f, facing: Vec3 = north) =
        BoxSlot(id, StoreTestSupport.box(x - 0.14f, y, z, x + 0.14f, y + 0.4f, z + 0.05f), facing)

    private class Shelf(val slots: List<BoxSlot>) {
        val world = StoreWorld(
            StoreLayout(StoreTestSupport.box(0f, 0f, 0f, 20f, 3f, 20f), emptyList(), slots, Vec3.ZERO, 0f),
        )
        val map = ShelfMap(world)
        fun go(from: String, key: StoreKey): String? =
            slots.getOrNull(map.neighbor(world.slotIndex(from), key))?.itemId
    }

    /** Boxes face +Z, so the viewer looks -Z and their right is world +X. */
    @Test
    fun gridNavigationIsTheViewers() {
        val s = Shelf(
            listOf(
                slot("bottom-a", 5f, 0.9f), slot("bottom-b", 4.5f, 0.9f),
                slot("top-a", 5f, 1.5f), slot("top-b", 4.5f, 1.5f),
            ),
        )
        assertEquals("top-a", s.go("bottom-a", StoreKey.UP))
        assertEquals("bottom-a", s.go("top-a", StoreKey.DOWN))
        assertEquals("top-a", s.go("top-b", StoreKey.RIGHT))
        assertEquals("top-b", s.go("top-a", StoreKey.LEFT))
        assertEquals(null, s.go("top-a", StoreKey.UP))
        assertEquals(null, s.go("top-a", StoreKey.RIGHT))
    }

    @Test
    fun upPrefersStraightOverDiagonal() {
        val s = Shelf(listOf(slot("start", 5f, 0.9f), slot("above", 5f, 1.5f), slot("diagonal", 4.7f, 1.3f)))
        assertEquals("above", s.go("start", StoreKey.UP))
    }

    @Test
    fun otherFacesAndOtherPlanesAreNotNeighbours() {
        val s = Shelf(
            listOf(
                slot("start", 5f, 0.9f),
                slot("behind", 5f, 1.5f, z = 1.5f, facing = Vec3(0f, 0f, -1f)),
                slot("next-row", 5f, 1.5f, z = 5f),
                slot("far-run", 9f, 0.9f),
            ),
        )
        for (key in StoreKey.entries) assertEquals(null, s.go("start", key))
    }

    @Test
    fun passingAHalfEmptyBayComesBackToTheSameRow() {
        val s = Shelf(
            listOf(
                slot("low-1", 1f, 0.4f), slot("eye-1", 1f, 1.2f),
                slot("eye-2", 1.45f, 1.2f),
                slot("low-3", 1.9f, 0.4f), slot("eye-3", 1.9f, 1.2f),
            ),
        )
        val start = s.world.slotIndex("low-1")
        val rowY = s.world.slotY(start)
        val bumped = s.map.neighbor(start, StoreKey.RIGHT, rowY)
        assertEquals("eye-2", s.slots[bumped].itemId)
        assertEquals("low-3", s.slots[s.map.neighbor(bumped, StoreKey.RIGHT, rowY)].itemId)
    }

    @Test
    fun yawConventions() {
        assertEquals(0f, ShelfMap.yawToward(0f, -2f), 1e-5f)
        assertTrue("world +X is to the right, and right is negative yaw", ShelfMap.yawToward(1f, -2f) < 0)
        assertTrue(ShelfMap.pitchToward(1f, 2f) > 0)
        assertEquals(0f, ShelfMap.pitchToward(0f, 2f), 1e-5f)
    }

    /** From any box, arrows alone reach every other box of its run; and they always can come back. */
    @Test
    fun everyBoxOfARunIsReachable() {
        for (store in listOf(12, 137, 400, 1500).map { StoreTestSupport.featureStore(it) } + StoreTestSupport.store(700)) {
            val map = store.shelves
            val byRun = (0 until store.world.slotCount).groupBy { map.run(it) }
            assertEquals(map.runCount, byRun.size)
            for ((run, slots) in byRun) {
                for (start in setOf(slots.first(), slots.last(), slots[slots.size / 2])) {
                    val seen = hashSetOf(start)
                    val queue = ArrayDeque(listOf(start))
                    while (queue.isNotEmpty()) {
                        val at = queue.removeFirst()
                        for (key in StoreKey.entries) {
                            val next = map.neighbor(at, key)
                            if (next >= 0 && seen.add(next)) queue.add(next)
                        }
                    }
                    assertEquals("run $run from $start", slots.toSet(), seen)
                }
            }
        }
    }

    /** A section's bays are in as few runs as the floor plan allows: one wall is one run. */
    @Test
    fun rightAlongAWallCrossesEveryBay() {
        val store = StoreTestSupport.featureStore(400)
        val wall = store.blueprint.sections.first { it.section == StoreSection.CATALOG }.slotRange
        assertEquals(1, wall.map { store.shelves.run(it) }.toSet().size)
        var at = wall.first
        var steps = 0
        while (true) {
            val next = store.shelves.neighbor(at, StoreKey.RIGHT, store.world.slotY(wall.first))
            if (next < 0) break
            assertTrue(store.shelves.along(next) > store.shelves.along(at))
            at = next
            steps++
        }
        assertTrue("$steps columns", steps >= wall.count() / 3 - 1)
    }
}
