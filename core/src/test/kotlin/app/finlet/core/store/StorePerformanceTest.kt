package app.finlet.core.store

import java.lang.management.ManagementFactory
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Timings on this JVM, printed, with bounds loose enough never to fail for a
 * slow machine; and the one exact promise, that a frame allocates nothing.
 */
class StorePerformanceTest {
    private fun millis(times: Int, work: () -> Unit): Double {
        val samples = (0 until times).map {
            val t = System.nanoTime()
            work()
            (System.nanoTime() - t) / 1e6
        }
        return samples.sorted()[times / 2]
    }

    @Test
    fun buildingAStore() {
        for (n in listOf(1500, 5000)) {
            val library = StoreTestSupport.library(n)
            val first = System.nanoTime()
            VideoStore.build(library, 7uL)
            val cold = (System.nanoTime() - first) / 1e6
            val sectioned = SectionMapping.assign(library)
            val mapping = millis(9) { SectionMapping.assign(library) }
            val solving = millis(9) { StoreLayoutSolver.solve(sectioned, 7uL) }
            val store = VideoStore.build(library, 7uL)
            val indexing = millis(9) { VideoStore(sectioned, store.blueprint) }
            val routing = millis(9) { StoreRouter(store.world, store.blueprint.walkGraph) }
            val scene = millis(9) { StoreSceneBuilder.build(store) }
            val list = millis(9) { VideoStore(sectioned, store.blueprint).shelfList }
            val spawn = store.blueprint.layout.spawnPosition
            val route = millis(9) { store.directory.forEach { store.route(spawn.x, spawn.z, it) } } / store.directory.size
            println(
                "STORE n=$n first build %.1f ms; median: mapping %.2f, solve %.2f, index %.2f, routes %.2f, scene %.2f, list %.2f, one route %.3f ms"
                    .format(cold, mapping, solving, indexing, routing, scene, list, route),
            )
            assertTrue(cold < 2000)
        }
    }

    @Test
    fun aFrameAllocatesNothing() {
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val me = Thread.currentThread().id
        val store = StoreTestSupport.store(1500)
        val c = StoreController(store)
        fun frames(n: Int) {
            for (i in 0 until n) c.update(1f / 60)
        }
        c.press(StoreKey.UP)
        c.press(StoreKey.LEFT)
        frames(20_000)
        while (c.pollEvent() != null) Unit
        // Circling on the spot: highlight events are rare and small.
        val before = threads.getThreadAllocatedBytes(me)
        frames(6000)
        val walking = (threads.getThreadAllocatedBytes(me) - before) / 6000.0
        var events = 0
        while (c.pollEvent() != null) events++
        c.releaseAll()
        c.jumpTo(store.blueprint.layout.slots[700].itemId)
        c.ok()
        frames(2000)
        val still = threads.getThreadAllocatedBytes(me)
        frames(6000)
        val inspecting = (threads.getThreadAllocatedBytes(me) - still) / 6000.0
        println("STORE bytes per frame: walking %.2f (with $events events), inspecting %.2f".format(walking, inspecting))
        assertTrue("walking $walking", walking < 24)
        assertTrue("inspecting $inspecting", inspecting < 1)

        val walker = Walker(store.blueprint.layout.spawnPosition.x, store.blueprint.layout.spawnPosition.z, 0f)
        fun steps(n: Int): Int {
            var hits = 0
            for (i in 0 until n) {
                StoreWalkMath.step(walker, 0.2f, 1f, 0.3f, 1f / 60, store.world)
                hits += StorePicking.gazePick(
                    store.world, walker.x, 1.5f, walker.z, walker.forwardX, 0f, walker.forwardZ,
                )
                hits += StorePicking.focus(store.world, walker.x, walker.z, walker.yaw, -1, 0.95f)
            }
            return hits
        }
        steps(20_000)
        val start = threads.getThreadAllocatedBytes(me)
        steps(5000)
        val perStep = (threads.getThreadAllocatedBytes(me) - start) / 5000.0
        println("STORE bytes per walk step and two picks: %.2f".format(perStep))
        assertTrue("step $perStep", perStep < 1)
    }

    @Test
    fun frameTime() {
        for (n in listOf(1500, 5000)) {
            val store = StoreTestSupport.store(n)
            val c = StoreController(store)
            c.press(StoreKey.UP)
            val rng = SplitMix64(1uL)
            fun walk(frames: Int) {
                for (i in 0 until frames) {
                    if (i % 40 == 0) {
                        c.release(StoreKey.LEFT)
                        c.release(StoreKey.RIGHT)
                        c.press(if (rng.next() % 2uL == 0uL) StoreKey.LEFT else StoreKey.RIGHT)
                    }
                    c.update(1f / 60)
                }
            }
            walk(20_000)
            val ms = millis(9) { walk(2000) }
            println("STORE n=$n one 60 fps frame of walking: %.2f µs".format(ms / 2))
            assertTrue(ms / 2 < 500)
        }
    }
}
