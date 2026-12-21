package app.finlet.android.ui.store

import app.finlet.core.store.CatalogEntry
import app.finlet.core.store.CatalogKind
import app.finlet.core.store.StoreDensity
import app.finlet.core.store.StoreLayoutSolver
import app.finlet.core.store.VideoStore
import app.finlet.store3d.FixtureKind
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreSceneAdapterTest {
    private val genres = listOf("Action", "Comedy", "Horror", "Drama", "Romance", "Science Fiction")

    private fun store(n: Int) = VideoStore.build(
        (0 until n).map { i ->
            CatalogEntry(
                "id$i", "Title $i", "TITLE $i", listOf(genres[i % genres.size]), 3, 1990, i % 40 == 0, null, null,
                CatalogKind.MOVIE, i.toDouble(), if (i % 17 == 0) i.toDouble() else null,
            )
        },
        7uL, density = StoreDensity.SHOP,
    )

    @Test fun aSlotIsTheRenderersHandle() {
        val s = store(219)
        val scene = StoreSceneAdapter.adapt(s)
        assertEquals(s.blueprint.layout.slots.map { it.itemId }, scene.boxes.map { it.id })
        assertEquals("Title 0", scene.boxes[scene.indexOfBox("id0")].title)
    }

    @Test fun everyCaseStandsOnItsOwnBay() {
        for (n in listOf(1, 30, 219, 1500)) {
            val scene = StoreSceneAdapter.adapt(store(n))
            for (box in scene.boxes) {
                if (box.shelf < 0) continue
                val bay = scene.shelves[box.shelf]
                val dx = box.x - bay.x
                val dz = box.z - bay.z
                val out = dx * sin(bay.yaw) + dz * cos(bay.yaw)
                val along = abs(dx * cos(bay.yaw) - dz * sin(bay.yaw))
                assertTrue("faces out of it", cos(box.yaw - bay.yaw) > 0.99f)
                assertTrue("on the boards: $out", out > 0f && out < bay.shelfDepth)
                assertTrue("within it: $along", along + box.width / 2 <= bay.width / 2 + 0.01f)
                // The foot of a leaning case is on a board.
                val foot = box.y - box.height / 2 * cos(box.lean) - box.depth / 2 * sin(box.lean)
                assertTrue("at $foot of ${bay.boards}", bay.boards.any { abs(it - foot) < 0.005f })
                // Neither edge goes through the panel or off the front.
                val reach = box.height / 2 * sin(box.lean) + box.depth / 2 * cos(box.lean)
                assertTrue("back", out - reach > 0f)
                assertTrue("front", out + reach < bay.shelfDepth)
            }
        }
    }

    @Test fun onlyReturnsStandOnTheCart() {
        val s = store(219)
        val scene = StoreSceneAdapter.adapt(s)
        val loose = scene.boxes.indices.filter { scene.boxes[it].shelf < 0 }
        val returns = s.directory.first { it.section.raw == "returns" }.slots.toList()
        assertEquals(returns, loose)
        val cart = scene.fixtures.single { it.kind == FixtureKind.CART }
        for (i in loose) assertTrue("inside it", abs(scene.boxes[i].z - cart.z) < cart.depth / 2)
    }

    @Test fun baysOfARunAreOneLongCase() {
        val scene = StoreSceneAdapter.adapt(store(219))
        assertTrue(scene.shelves.all { it.width > StoreLayoutSolver.BAY_WIDTH && it.width < StoreLayoutSolver.BAY_WIDTH + StoreLayoutSolver.WALL_GAP })
    }

    @Test fun theDoorAndWindowsLieOnTheFrontWall() {
        val s = store(219)
        val scene = StoreSceneAdapter.adapt(s)
        val door = scene.fixtures.single { it.kind == FixtureKind.DOORWAY }
        assertEquals(scene.room.maxZ, door.z, 1e-4f)
        for (w in scene.fixtures.filter { it.kind == FixtureKind.WINDOW }) {
            assertEquals(scene.room.maxZ, w.z, 1e-4f)
            assertTrue(w.y + w.height < scene.room.height)
            assertTrue("clear of the door", abs(w.x - door.x) > (w.width + door.width) / 2)
        }
    }

    /** Nobody can walk into what only the adapter knows about. */
    @Test fun theDressingIsOutOfReach() {
        val s = store(219)
        val scene = StoreSceneAdapter.adapt(s)
        val dressing = scene.fixtures.filter { it.kind == FixtureKind.PLANT || it.kind == FixtureKind.GUMBALL }
        assertTrue(dressing.isNotEmpty())
        for (f in dressing) assertTrue("${f.kind}", !s.world.isClear(f.x, f.z, 0.5f))
    }

    @Test fun anEmptyStoreStillAdapts() {
        val scene = StoreSceneAdapter.adapt(store(0))
        assertEquals(0, scene.boxes.size)
        assertNotNull(scene.room)
    }
}
