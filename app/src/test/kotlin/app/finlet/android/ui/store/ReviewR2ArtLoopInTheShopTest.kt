@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package app.finlet.android.ui.store

import app.finlet.core.store.CatalogEntry
import app.finlet.core.store.CatalogKind
import app.finlet.core.store.StoreController
import app.finlet.core.store.StoreDensity
import app.finlet.core.store.StoreKey
import app.finlet.core.store.VideoStore
import app.finlet.store3d.ArtPlan
import app.finlet.store3d.TextureBudget
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same as store3d's ReviewR2ArtLoopTest, in the shop the app builds, after a browse along real shelves. */
class ReviewR2ArtLoopInTheShopTest {
    private val genres = listOf("Action", "Comedy", "Horror", "Drama", "Romance", "Science Fiction")

    private fun asksWhenStill(n: Int): Map<String, Int> {
        val s = VideoStore.build(
            (0 until n).map { i ->
                CatalogEntry("id$i", "Title $i", "TITLE $i", listOf(genres[i % genres.size]), 3, 1990, false, null, null, CatalogKind.MOVIE, i.toDouble(), null)
            },
            7uL, density = StoreDensity.SHOP,
        )
        val scene = StoreSceneAdapter.adapt(s)
        val wanted = ArrayList<Int>()
        val plan = ArtPlan(scene.boxes, TextureBudget(n, 256, 40 * 1024 * 1024))
        val work = object : ArtPlan.Work {
            override val room get() = true
            override val open get() = true
            override fun placeholder(box: Int, slot: Int, evicted: Int) = Unit
            override fun ask(box: Int, width: Int) {
                wanted.add(box)
            }
        }
        var time = 0L
        fun look(x: Float, z: Float, yaw: Float) = plan.look(x, z, yaw)
        fun tick(): Int {
            time += 120
            wanted.clear()
            plan.tick(time, work, asks = true)
            for (box in wanted) plan.accept(box, 256) { _, _, _ -> }
            return wanted.size
        }
        val c = StoreController(s)
        val out = LinkedHashMap<String, Int>()
        for (stop in s.directory) {
            c.jumpTo(s.blueprint.layout.slots[stop.slot].itemId)
            repeat(6) {
                c.press(StoreKey.RIGHT)
                c.release(StoreKey.RIGHT)
                repeat(60) { c.update(1f / 60) }
                look(c.camera.x, c.camera.z, c.camera.yaw)
                repeat(200) { tick() }
                // Everything it can be given has been given: a still camera must ask for nothing more.
                val again = (0 until 10).sumOf { tick() }
                if (again > 0) out["${stop.section} step $it"] = again * 50
            }
        }
        return out
    }

    @Test fun aHouseLibrary() = asksWhenStill(219).let { assertTrue("covers decoded again a minute, standing still: $it", it.isEmpty()) }

    @Test fun aBigLibrary() = asksWhenStill(1500).let { assertTrue("covers decoded again a minute, standing still: $it", it.isEmpty()) }
}
