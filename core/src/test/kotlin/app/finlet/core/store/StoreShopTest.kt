package app.finlet.core.store

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Android store asks for beyond the Apple TV's: full shelves, an entrance, aisles in a kids' library. */
class StoreShopTest {
    private val sizes = listOf(1, 12, 60, 119, 219, 600, 1500, 3000, 5000)

    private fun shop(n: Int) = VideoStore.build(StoreTestSupport.library(n), 7uL, density = StoreDensity.SHOP)

    @Test
    fun everythingIsShelvedOnceAndNothingOverlaps() {
        for (n in sizes) {
            val slots = shop(n).blueprint.layout.slots
            assertEquals(n, slots.map { it.itemId }.toSet().size)
            for (face in slots.groupBy { it.facing }.values) {
                val sorted = face.sortedBy { it.frame.min.x + it.frame.min.z * 1000 }
                for (i in sorted.indices) for (j in i + 1 until minOf(i + 12, sorted.size)) {
                    val a = sorted[i].frame
                    val b = sorted[j].frame
                    val overlap = a.min.x < b.max.x - 1e-3f && b.min.x < a.max.x - 1e-3f &&
                        a.min.y < b.max.y - 1e-3f && b.min.y < a.max.y - 1e-3f &&
                        a.min.z < b.max.z - 1e-3f && b.min.z < a.max.z - 1e-3f
                    assertTrue("n=$n ${sorted[i].itemId} ${sorted[j].itemId}", !overlap)
                }
            }
        }
    }

    @Test
    fun aShopHasFewerBaysThanAGalleryAndEvenRows() {
        for (n in listOf(30, 60)) {
            val library = StoreTestSupport.library(n)
            val shop = VideoStore.build(library, 7uL, density = StoreDensity.SHOP)
            val gallery = VideoStore.build(library, 7uL)
            assertTrue(shop.blueprint.layout.colliders.size <= gallery.blueprint.layout.colliders.size)
        }
        // Along a full run the gap from bay to bay is the gap within one.
        val s = shop(600)
        val wall = s.blueprint.sections.first { it.section == StoreSection.CATALOG || it.slotRange.count() > 40 }
        val row = wall.slotRange.filter { s.rowKey(it) == s.rowKey(wall.slotRange.first) && s.shelves.run(it) == s.shelves.run(wall.slotRange.first) }
            .map { s.shelves.along(it) }.sorted()
        val gaps = row.zipWithNext { a, b -> b - a }.filter { it < 1f }
        assertTrue(gaps.isNotEmpty())
        assertTrue("$gaps", gaps.all { abs(it - gaps[0]) < 0.01f })
    }

    @Test
    fun everyBoxCanBeBrowsedAndEverySectionReached() {
        for (n in sizes) {
            val s = shop(n)
            val c = StoreController(s)
            for (slot in s.blueprint.layout.slots) {
                assertTrue(c.jumpTo(slot.itemId))
                assertTrue("n=$n ${slot.itemId}", s.world.isClear(c.camera.x, c.camera.z, StoreController.RADIUS))
            }
            for (stop in s.directory) {
                assertTrue("n=$n ${stop.section}", s.route(s.entrance.position.x, s.entrance.position.z, stop) != null)
                assertTrue(s.entry(stop.slot) != null)
            }
        }
    }

    @Test
    fun theEntranceIsInsideTheDoorWithRoomToWalk() {
        for (n in sizes) {
            val s = shop(n)
            val e = s.entrance
            val door = s.blueprint.fixtures.first { it.kind == FixtureKind.DOORWAY }.box
            assertTrue(s.world.isClear(e.position.x, e.position.z, StoreController.RADIUS))
            assertTrue(e.position.z < door.min.z && e.position.z > door.min.z - 1.5f)
            val c = StoreController(s, start = e)
            assertEquals(e.position.x, c.camera.x, 1e-4f)
            assertEquals(e.yaw, c.camera.yaw, 1e-4f)
            // The two steps a visit starts with.
            repeat(2) {
                c.press(StoreKey.UP)
                c.release(StoreKey.UP)
            }
            repeat(120) { c.update(1f / 60) }
            assertEquals(2 * StoreController.STEP, abs(c.camera.x - e.position.x) / abs(kotlin.math.sin(e.yaw)), 0.05f)
        }
        val empty = VideoStore.build(emptyList(), 7uL, density = StoreDensity.SHOP)
        assertEquals("no door: the layout's spawn", empty.blueprint.layout.spawnPosition, empty.entrance.position)
    }

    /** A tick is taken a hair early, so the clock can stand just under zero when the visit is parked. */
    @Test
    fun aVisitParkedOnATickIsRestoredExactly() {
        val s = shop(119)
        val c = StoreController(s, start = s.entrance)
        c.jumpTo(s.blueprint.layout.slots[20].itemId)
        c.ok()
        repeat(100) { c.update(1f / 120 - 5e-9f) }
        c.update(StoreController.TICK - 5e-7f)
        val parked = c.park()
        assertTrue("${parked.clock}", parked.clock < 0.0)
        val back = StoreController(s).also { it.restore(parked) }
        assertEquals(StoreMode.INSPECT, back.mode)
        assertEquals(c.selectedItemId, back.selectedItemId)
    }

    @Test
    fun theKidsCornerStaysACorner() {
        fun film(i: Int, rank: Int, vararg genres: String) =
            StoreTestSupport.entry(i).copy(genres = genres.toList(), ratingRank = rank)
        val mixed = (0 until 100).map { if (it < 20) film(it, 2, "Family") else film(it, 5, "Drama") }
        assertEquals(StoreCatalog.KIDS_MAX_RANK, SectionMapping.kidsRank(mixed))

        val kids = (0 until 100).map { film(it, if (it < 15) 0 else 2, "Family", if (it % 2 == 0) "Comedy" else "Action") }
        assertEquals(1, SectionMapping.kidsRank(kids))
        val placed = SectionMapping.assign(kids, SectionMapping.kidsRank(kids)).placements
        assertEquals(15, placed.getValue(StoreSection.KIDS).size)
        assertTrue(placed.getValue(StoreSection.COMEDY).size > 30)

        val little = (0 until 100).map { film(it, 0, "Animation", "Comedy") }
        assertEquals("all for the littlest: no corner at all", -1, SectionMapping.kidsRank(little))
        assertEquals(StoreCatalog.KIDS_MAX_RANK, SectionMapping.kidsRank(emptyList()))
    }
}
