package app.finlet.core.store

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The directory, the list form, and the scene as data. */
class VideoStoreTest {
    private val store = StoreTestSupport.store(700)

    @Test
    fun theDirectoryIsTheStockedSectionsInWalkOrder() {
        assertEquals(store.blueprint.sections.map { it.section }, store.directory.map { it.section })
        assertEquals(store.world.slotCount, store.directory.sumOf { it.count })
        for (stop in store.directory) {
            assertTrue(stop.slot in stop.slots)
            assertEquals(stop.section, store.sectionOf(stop.slot))
            // Looking at the box it stands before.
            val dx = store.world.slotX(stop.slot) - stop.x
            val dz = store.world.slotZ(stop.slot) - stop.z
            assertEquals(StoreLayoutSolver.SPAWN_OFFSET, dx * -sin(stop.yaw) + dz * -cos(stop.yaw), 1e-3f)
        }
    }

    @Test
    fun foldedSectionsAreListedAtTheirFinalHost() {
        fun entry(id: String, vararg genres: String) = CatalogEntry(
            id, id, id, genres.toList(), null, 2000, false, null, null,
        )
        val s = VideoStore.build(
            (0 until 3).map { entry("h$it", "Horror") } + (0 until 9).map { entry("d$it", "Drama") } +
                (0 until 2).map { entry("r$it", "Romance") },
            1uL,
        )
        val byName = s.directory.associateBy { it.section }
        assertEquals(listOf(StoreSection.HORROR, StoreSection.THRILLER), byName.getValue(StoreSection.CATALOG).includes)
        assertEquals(listOf(StoreSection.ROMANCE), byName.getValue(StoreSection.DRAMA).includes)
        assertEquals(byName.getValue(StoreSection.DRAMA).includes, s.shelfList.first { it.section == StoreSection.DRAMA }.includes)
    }

    @Test
    fun theListIsTheSameShelvesInTheSameOrder() {
        assertEquals(
            store.blueprint.layout.slots.map { it.itemId },
            store.shelfList.flatMap { s -> s.items.map { it.itemId } },
        )
        for (section in store.shelfList) {
            assertEquals((1..section.items.size).toList(), section.items.map { it.position })
            assertEquals(store.sectioned.placements.getValue(section.section).map { it.title }, section.items.map { it.title })
            val placed = store.blueprint.sections.first { it.section == section.section }
            assertEquals(placed.bayIndices.indices.map { it + 1 }, section.items.map { it.bay }.distinct())
            for (item in section.items) {
                assertTrue(item.shelf >= 1)
                // Shelf 1 is the top shelf of its bay.
                val top = section.items.filter { it.bay == item.bay }.maxOf { store.world.slotY(it.slot) }
                assertEquals(item.shelf == 1, abs(store.world.slotY(item.slot) - top) < 0.01f)
            }
        }
    }

    @Test
    fun artOrderIsNearestFirstAndComplete() {
        val spawn = store.blueprint.layout.spawnPosition
        val order = store.world.artOrder(spawn.x, spawn.z, store.blueprint.layout.spawnYaw)
        assertEquals((0 until store.world.slotCount).toSet(), order.toSet())
        assertEquals(store.world.slotCount, order.size)
        assertEquals(StoreSection.NEW_RELEASES, store.sectionOf(order.first()))
    }

    @Test
    fun aSceneHasABoxForEverySlotAndFurnitureForEveryBay() {
        val scene = store.scene
        assertEquals(store.world.slotCount, scene.boxes.size)
        scene.boxes.forEachIndexed { i, b ->
            val slot = store.blueprint.layout.slots[i]
            assertEquals(slot.itemId, b.itemId)
            assertEquals(StoreLayoutSolver.BOX_WIDTH, b.width, 1e-4f)
            assertEquals(StoreLayoutSolver.BOX_HEIGHT, b.height, 1e-4f)
            assertEquals(StoreLayoutSolver.BOX_DEPTH, b.depth, 1e-4f)
            // Ry(yaw) turns a +Z cover to the slot's facing.
            assertEquals(slot.facing.x, sin(b.yaw), 1e-5f)
            assertEquals(slot.facing.z, cos(b.yaw), 1e-5f)
        }
        val shelving = scene.fixtures.filter { it.kind == SceneFixtureKind.SHELVING }
        val fixtureBays = store.blueprint.fixtures.mapNotNull { it.colliderIndex }
        assertEquals(store.blueprint.layout.colliders.size - fixtureBays.size, shelving.size)
        for (unit in shelving) {
            assertTrue(unit.shelves.isNotEmpty() && unit.shelves == unit.shelves.sorted())
            assertNotNull(unit.section)
        }
        for (kind in listOf(SceneFixtureKind.CHECKOUT, SceneFixtureKind.RETURNS_CART, SceneFixtureKind.DOORWAY)) {
            assertEquals(1, scene.fixtures.count { it.kind == kind })
        }
        // Every box rests on a board.
        for (slot in store.blueprint.layout.slots.take(200)) {
            val y = slot.frame.min.y
            assertTrue(
                scene.fixtures.any { f -> f.shelves.any { abs(it - y) < 0.03f } && near(f.bounds, slot.frame.center) },
            )
        }
    }

    private fun near(b: Box3, p: Vec3) =
        p.x > b.min.x - 0.1f && p.x < b.max.x + 0.1f && p.z > b.min.z - 0.1f && p.z < b.max.z + 0.1f

    @Test
    fun signsHangBelowTheCeilingAndPiecesAreRightWayRound() {
        for (s in listOf(store, StoreTestSupport.featureStore(1500), StoreTestSupport.featureStore(5000))) {
            val scene = s.scene
            val ceiling = scene.room.bounds.max.y
            for (section in s.directory) assertEquals(1, scene.signs.count { it.section == section.section })
            for (sign in scene.signs) {
                assertTrue("${sign.text} at ${sign.center.y}", sign.center.y + sign.height / 2 <= ceiling + 1e-3f)
                assertEquals(1f, sign.facing.length, 1e-5f)
            }
            for (p in scene.parts) {
                val size = p.box.size
                assertTrue("${p.surface} $size", size.x > 0 && size.y > 0 && size.z > 0)
            }
            assertTrue(scene.lights.panels.isNotEmpty())
            assertEquals(1f, scene.lights.keyDirection.length, 1e-4f)
        }
    }

    @Test
    fun anEmptyStoreIsARoomWithADirectoryOfNothing() {
        val empty = VideoStore.build(emptyList(), 1uL)
        assertTrue(empty.directory.isEmpty())
        assertTrue(empty.shelfList.isEmpty())
        assertTrue(empty.scene.boxes.isEmpty())
        assertNull(empty.scene.room.doorway)
        assertTrue(empty.scene.parts.isNotEmpty())
        assertNull(empty.entry(0))
    }
}
