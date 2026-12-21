package app.finlet.core.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreRouterTest {
    private val stores: List<VideoStore> by lazy {
        listOf(1, 12, 60, 137, 400, 1200, 1500, 3000, 5000).map { StoreTestSupport.featureStore(it) } +
            listOf(5, 40, 250, 900, 1500, 5000).map { StoreTestSupport.store(it) }
    }

    @Test
    fun theRouteMapIsOnePiece() {
        for (s in stores) {
            val router = StoreRouter(s.world, s.blueprint.walkGraph)
            assertTrue("${s.world.slotCount} titles", router.isConnected)
            assertTrue(router.nodeCount > 0)
        }
    }

    /** From the door to every section, and between every two: no path touches a shelf. */
    @Test
    fun everySectionIsReachableWithoutTouchingAnything() {
        for (s in stores) {
            val spawn = s.blueprint.layout.spawnPosition
            val from = listOf(spawn.x to spawn.z) + s.directory.map { it.x to it.z }
            for (stop in s.directory) {
                assertTrue("${s.world.slotCount}: ${stop.section}", s.world.isClear(stop.x, stop.z, StoreController.RADIUS))
                for ((x, z) in from) {
                    val path = s.route(x, z, stop)
                    assertNotNull("${s.world.slotCount}: ($x,$z) -> ${stop.section}", path)
                    path!!
                    assertEquals(x, path[0])
                    assertEquals(stop.z, path[path.size - 1])
                    for (i in 2 until path.size step 2) {
                        assertTrue(
                            s.world.isSegmentClear(path[i - 2], path[i - 1], path[i], path[i + 1], StoreRouter.RADIUS),
                        )
                    }
                }
            }
        }
    }

    /** Why the router exists: the graph it is given does cross shelves. */
    @Test
    fun theSolversOwnGraphCrossesShelves() {
        val bad = stores.sumOf { s ->
            s.blueprint.walkGraph.edges.count { e ->
                val a = s.blueprint.walkGraph.nodes[e.a]
                val b = s.blueprint.walkGraph.nodes[e.b]
                !s.world.isSegmentClear(a.x, a.z, b.x, b.z, 0.01f)
            }
        }
        println("walk graph edges through a shelf, over ${stores.size} stores: $bad")
        assertTrue(bad > 0)
    }

    @Test
    fun noWayGivesNoRoute() {
        val room = StoreTestSupport.box(0f, 0f, 0f, 10f, 3f, 10f)
        val wall = StoreTestSupport.box(0f, 0f, 4.5f, 10f, 2f, 5f)
        val world = StoreWorld(StoreLayout(room, listOf(wall), emptyList(), Vec3.ZERO, 0f))
        val graph = WalkGraph(listOf(Vec3(2f, 1.55f, 2f), Vec3(2f, 1.55f, 8f)), listOf(WalkEdge(0, 1)))
        val router = StoreRouter(world, graph)
        assertTrue(!router.isConnected)
        assertEquals(null, router.route(5f, 2f, 5f, 8f))
        assertNotNull(router.route(5f, 2f, 8f, 3f))
        assertEquals(null, StoreRouter(world, WalkGraph(emptyList(), emptyList())).route(5f, 2f, 5f, 8f))
    }
}
