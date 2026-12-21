package app.finlet.core.store

import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review R2 probes of the shop the app really builds (SHOP density, real walking), not the gallery. */
class ReviewR2StoreTest {
    private val sizes = listOf(1, 2, 3, 7, 12, 40, 119, 300, 700, 1500, 5000)

    private fun shop(n: Int, seed: ULong = 99uL): VideoStore {
        val e = StoreTestSupport.library(n, seed)
        return VideoStore.build(e, 7uL, kidsMaxRank = SectionMapping.kidsRank(e), density = StoreDensity.SHOP)
    }

    /** The keys as the controller handles them: rowY and column travel with the selection. Every state is followed. */
    private fun reach(s: VideoStore, start: Int): Set<Int> {
        val seen = hashSetOf<Triple<Int, Float, Float>>()
        val queue = ArrayDeque<Triple<Int, Float, Float>>()
        fun add(state: Triple<Int, Float, Float>) {
            if (seen.add(state)) queue.add(state)
        }
        add(Triple(start, s.world.slotY(start), s.shelves.along(start)))
        while (queue.isNotEmpty()) {
            val (at, rowY, column) = queue.removeFirst()
            for (key in StoreKey.entries) {
                val next = s.shelves.neighbor(at, key, rowY, column)
                if (next < 0) continue
                if (key == StoreKey.LEFT || key == StoreKey.RIGHT) add(Triple(next, rowY, s.shelves.along(next)))
                else add(Triple(next, s.world.slotY(next), column))
            }
        }
        return seen.mapTo(HashSet()) { it.first }
    }

    @Test
    fun everyBoxOfEveryRunIsReachableByArrowsInTheShop() {
        val bad = ArrayList<String>()
        for (n in (1..60) + sizes) for (seed in listOf(99uL, 3uL)) {
            val s = shop(n, seed)
            for ((run, slots) in (0 until s.world.slotCount).groupBy { s.shelves.run(it) }) {
                val all = slots.toSet()
                for (start in if (all.size <= 60) slots else listOf(slots.first(), slots.last(), slots[slots.size / 2])) {
                    val seen = reach(s, start)
                    if (seen != all) {
                        fun at(i: Int) = "$i(along ${s.shelves.along(i)}, y ${s.world.slotY(i)}, ${s.sectionOf(i)})"
                        bad += "n=$n seed=$seed run=$run from=${at(start)} never gets to ${(all - seen).map(::at)}"
                    }
                }
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** Every run can be walked to and looked at: a path from the door, and the highlight picks one of its boxes there. */
    @Test
    fun everyRunCanBeWalkedToAndHighlighted() {
        val bad = ArrayList<String>()
        for (n in sizes) {
            val s = shop(n)
            for ((run, slots) in (0 until s.world.slotCount).groupBy { s.shelves.run(it) }) {
                val ok = slots.any { slot ->
                    val x = s.world.slotX(slot) + s.world.facingX(slot) * 0.95f
                    val z = s.world.slotZ(slot) + s.world.facingZ(slot) * 0.95f
                    val yaw = ShelfMap.yawToward(-s.world.facingX(slot), -s.world.facingZ(slot))
                    val stop = s.directory.first().copy(x = x, z = z, yaw = yaw)
                    s.world.isClear(x, z, StoreController.RADIUS) &&
                        s.route(s.entrance.position.x, s.entrance.position.z, stop) != null &&
                        StorePicking.focus(s.world, x, z, yaw, -1, 0.95f).let { it >= 0 && s.shelves.run(it) == run }
                }
                if (!ok) bad += "n=$n run=$run (${slots.size} boxes)"
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun nobodyIsTrappedInTheShopAndTravelWorksFromAnywhere() {
        val rng = SplitMix64(11uL)
        val bad = ArrayList<String>()
        for (n in listOf(1, 3, 40, 300, 1500, 5000)) {
            val s = shop(n)
            val room = s.blueprint.layout.roomBounds.size
            var tried = 0
            while (tried < 40) {
                val x = (rng.next() % 10_000uL).toFloat() / 10_000 * room.x
                val z = (rng.next() % 10_000uL).toFloat() / 10_000 * room.z
                if (!s.world.isClear(x, z, StoreController.RADIUS)) continue
                tried++
                val yaw = (rng.next() % 628uL).toFloat() / 100 - 3.14f
                val c = StoreController(s)
                c.restore(StoreController(s).park().copy(x = x, z = z, yaw = yaw, highlightedId = null))
                c.press(StoreKey.UP)
                repeat(240) { c.update(1f / 60) }
                c.release(StoreKey.UP)
                repeat(30) { c.update(1f / 60) }
                val x0 = c.walkerX; val z0 = c.walkerZ
                c.press(StoreKey.DOWN)
                repeat(90) { c.update(1f / 60) }
                c.release(StoreKey.DOWN)
                val moved = sqrt((c.walkerX - x0) * (c.walkerX - x0) + (c.walkerZ - z0) * (c.walkerZ - z0))
                if (moved < 0.5f) bad += "n=$n trapped at $x0,$z0"
                val stop = s.directory[(rng.next() % s.directory.size.toULong()).toInt()]
                c.travelTo(stop.section)
                var t = 0
                while (c.mode == StoreMode.TRAVEL && t < 60 * 20) { c.update(1f / 60); t++ }
                if (c.mode == StoreMode.TRAVEL) bad += "n=$n travel to ${stop.section} from $x0,$z0 never ends"
                repeat(300) { c.update(1f / 60) }
                if (abs(c.walkerX - stop.x) > 0.05f || abs(c.walkerZ - stop.z) > 0.05f) bad += "n=$n ended off ${stop.section}"
                if (!c.isIdle) bad += "n=$n not idle after travel"
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** Any random session of keys, then nothing pressed: the frame loop must be able to stop. */
    @Test
    fun itAlwaysComesToRest() {
        val bad = ArrayList<String>()
        for (n in listOf(1, 3, 40, 300, 1500)) for (still in listOf(false, true)) {
            val s = shop(n)
            val rng = SplitMix64((n + if (still) 1 else 0).toULong())
            repeat(60) { round ->
                val c = StoreController(s, StoreComfort(reduceMotion = still), s.entrance)
                val log = StringBuilder()
                repeat(60) {
                    val k = StoreKey.entries[(rng.next() % 4uL).toInt()]
                    when ((rng.next() % 9uL).toInt()) {
                        0, 1, 2 -> c.press(k)
                        3, 4 -> c.release(k)
                        5 -> { c.ok(); log.append("ok ") }
                        6 -> { c.longOk(); log.append("long ") }
                        7 -> { c.back(); log.append("back ") }
                        else -> c.play()
                    }
                    repeat((rng.next() % 30uL).toInt()) { c.update(1f / 60) }
                }
                c.releaseAll()
                repeat(60 * 25) { c.update(1f / 60) }
                if (!c.isIdle) bad += "n=$n still=$still round=$round mode=${c.mode} $log"
                if (!s.world.isClear(c.walkerX, c.walkerZ, 0.29f)) bad += "n=$n in a shelf at ${c.walkerX},${c.walkerZ}"
            }
        }
        assertTrue(bad.take(5).joinToString("\n"), bad.isEmpty())
    }

    /** What the app's 60 m far plane must cover. */
    @Test
    fun theRoomFitsTheFarPlane() {
        for (n in sizes) {
            val b = shop(n).blueprint.layout.roomBounds
            val d = sqrt(b.size.x * b.size.x + b.size.z * b.size.z)
            println("n=$n room ${b.size.x} x ${b.size.z} diagonal $d bays ${shop(n).blueprint.layout.colliders.size}")
            assertTrue("n=$n diagonal $d", d < 60f)
        }
    }

    /** Everything a list row needs is unique: LazyColumn keys are the item ids. */
    @Test
    fun theListHasNoItemTwice() {
        for (n in sizes) {
            val ids = shop(n).shelfList.flatMap { l -> l.items.map { it.itemId } }
            assertEquals(ids.size, ids.toSet().size)
        }
    }
}
