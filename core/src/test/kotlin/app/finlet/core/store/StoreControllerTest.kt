package app.finlet.core.store

import app.finlet.core.store.StoreKey.DOWN
import app.finlet.core.store.StoreKey.LEFT
import app.finlet.core.store.StoreKey.RIGHT
import app.finlet.core.store.StoreKey.UP
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreControllerTest {
    private val frame = 1f / 60
    private val store by lazy { StoreTestSupport.featureStore(400) }
    private val pi = PI.toFloat()

    /** A big bare room with one shelf far behind: nothing to bump, nothing to straighten. */
    private fun openFloor(yaw: Float = 0f, vararg colliders: Box3, spawn: Vec3 = Vec3(0f, 1.55f, 0f)): VideoStore {
        val room = StoreTestSupport.box(-30f, 0f, -30f, 30f, 3f, 30f)
        val layout = StoreLayout(room, colliders.toList(), emptyList(), spawn, yaw)
        return VideoStore(
            SectionedCatalog(emptyMap()),
            StoreBlueprint(layout, emptyList(), emptyList(), WalkGraph(emptyList(), emptyList()), 1uL),
        )
    }

    private fun StoreController.run(seconds: Float, dt: Float = frame, each: (StoreController) -> Unit = {}) {
        repeat(Math.round(seconds / dt)) {
            update(dt)
            each(this)
        }
    }

    private fun StoreController.tap(key: StoreKey, heldFor: Float = 0.08f) {
        press(key)
        run(heldFor)
        release(key)
    }

    private fun StoreController.drain(): List<StoreEvent> = generateSequence { pollEvent() }.toList()
    private fun StoreController.pose() = listOf(camera.x, camera.y, camera.z, camera.yaw, camera.pitch, camera.fov)

    private fun browsing(s: VideoStore = store): StoreController {
        val c = StoreController(s)
        c.ok()
        c.run(2f)
        c.drain()
        assertEquals(StoreMode.BROWSE, c.mode)
        return c
    }

    private fun assertClose(expected: List<Float>, actual: List<Float>, tolerance: Float, what: String) {
        expected.zip(actual).forEachIndexed { i, (a, b) -> assertEquals("$what [$i]", a, b, tolerance) }
    }

    // Walking

    @Test
    fun aTapIsOnePreciseStep() {
        for (held in listOf(0f, 0.02f, 0.08f, 0.15f, 0.25f)) {
            val c = StoreController(openFloor())
            c.press(UP)
            if (held > 0f) c.run(held)
            c.release(UP)
            c.run(2f)
            assertEquals("held $held", -StoreController.STEP, c.walkerZ, 2e-3f)
            assertEquals(0f, c.walkerX, 1e-4f)
            assertTrue(c.isIdle)
        }
        val back = StoreController(openFloor())
        back.tap(DOWN)
        back.run(2f)
        assertEquals(StoreController.STEP, back.walkerZ, 2e-3f)
    }

    @Test
    fun aPressAndReleaseBetweenTwoFramesIsStillAStep() {
        val c = StoreController(openFloor())
        repeat(3) {
            c.press(UP)
            c.release(UP)
        }
        c.run(3f)
        assertEquals(-3 * StoreController.STEP, c.walkerZ, 5e-3f)
    }

    @Test
    fun aTapTurnsToTheNextFifteenDegreeMark() {
        val c = StoreController(openFloor())
        repeat(6) {
            c.tap(LEFT)
            c.run(1.2f)
            assertEquals((it + 1) * pi / 12, c.walkerYaw, 2e-3f)
        }
        repeat(6) {
            c.tap(RIGHT)
            c.run(1.2f)
        }
        assertEquals(0f, c.walkerYaw, 5e-3f)
        // From anywhere, a tap lands on a mark, and never on one too close to notice.
        for (degrees in listOf(1f, 7f, 14f, 38f, 100f, -50f, 179f, -179f)) {
            for (key in listOf(LEFT, RIGHT)) {
                val start = degrees * pi / 180
                val d = StoreController(openFloor(start))
                d.tap(key)
                d.run(1.5f)
                val turned = StoreWalkMath.wrappedYaw(d.walkerYaw - start) * (if (key == LEFT) 1 else -1)
                assertTrue("$degrees $key turned $turned", turned in pi / 36 - 2e-3f..pi / 9 + 2e-3f)
                val marks = d.walkerYaw / (pi / 12)
                assertEquals("$degrees $key", Math.round(marks).toFloat(), marks, 0.02f)
            }
        }
    }

    @Test
    fun aHeldKeySpeedsUpSmoothlyToTopSpeedAndStopsSoon() {
        val c = StoreController(openFloor())
        c.press(UP)
        var lastSpeed = 0f
        var z = 0f
        repeat(240) {
            c.update(StoreController.TICK)
            val v = (z - c.walkerZ) / StoreController.TICK
            z = c.walkerZ
            assertTrue("slowed down: $lastSpeed -> $v", v >= lastSpeed - 0.02f)
            assertTrue("jerked: $lastSpeed -> $v", v - lastSpeed < 0.15f)
            lastSpeed = v
        }
        assertEquals(StoreWalkParams.MAX_SPEED, lastSpeed, 0.05f)
        c.release(UP)
        c.run(1f)
        assertTrue("coasted ${z - c.walkerZ}", z - c.walkerZ < 0.2f)
        assertTrue(c.isIdle)
    }

    @Test
    fun aHeldTurnSpeedsUpAndEndsSquareWhenNearlySo() {
        val c = StoreController(openFloor())
        c.press(LEFT)
        var guard = 0
        while (c.walkerYaw < (pi / 2) - 0.12f && guard++ < 2000) c.update(StoreController.TICK)
        c.release(LEFT)
        c.run(2f)
        assertEquals(pi / 2, c.walkerYaw, 2e-3f)
        assertTrue(c.isIdle)
        // Let go well off square, and it stays where it was put.
        val off = StoreController(openFloor())
        off.press(LEFT)
        guard = 0
        while (off.walkerYaw < pi / 4 && guard++ < 2000) off.update(StoreController.TICK)
        off.release(LEFT)
        off.run(2f)
        assertTrue(off.walkerYaw in pi / 4..pi / 4 + 0.2f)
    }

    @Test
    fun theOtherKeyOfAPairTakesOverAndComesBack() {
        val c = StoreController(openFloor())
        c.press(UP)
        c.run(0.5f)
        c.press(DOWN)
        c.run(1f)
        val z = c.walkerZ
        c.run(0.2f)
        assertTrue("walks back", c.walkerZ > z)
        c.release(DOWN)
        c.run(1f)
        val y = c.walkerZ
        c.run(0.2f)
        assertTrue("walks on again", c.walkerZ < y)
        c.release(UP)
    }

    @Test
    fun losingFocusLetsGoOfEverything() {
        val c = StoreController(openFloor())
        c.press(UP)
        c.press(LEFT)
        c.run(1f)
        c.releaseAll()
        c.run(2f)
        assertTrue(c.isIdle)
        val z = c.walkerZ
        c.run(1f)
        assertEquals(z, c.walkerZ)
    }

    // Time

    /** One timeline of presses at fixed moments, at any frame rate. */
    private fun timeline(s: VideoStore, rate: Float): List<Float> {
        val c = StoreController(s)
        val script = listOf<Pair<Double, (StoreController) -> Unit>>(
            0.0 to { it.press(DOWN) }, 0.75 to { it.release(DOWN) },
            1.0 to { it.press(LEFT) }, 1.5 to { it.release(LEFT) },
            2.0 to { it.press(UP) }, 4.0 to { it.release(UP) },
            5.0 to { it.press(RIGHT) }, 5.05 to { it.release(RIGHT) },
        )
        var t = 0.0
        var next = 0
        while (t < 8.0) {
            while (next < script.size && script[next].first <= t + 1e-9) script[next++].second(c)
            val until = if (next < script.size) script[next].first else 8.0
            val dt = minOf(1.0 / rate, until - t)
            c.update(dt.toFloat())
            t += dt
        }
        return c.pose()
    }

    @Test
    fun theSameKeysLandInTheSamePlaceAtAnyFrameRate() {
        val expected = timeline(store, 120f)
        for (rate in listOf(5f, 10f, 24f, 25f, 30f, 50f, 60f, 90f, 144f, 240f, 1000f)) {
            assertClose(expected, timeline(store, rate), 0.03f, "at $rate fps")
        }
    }

    @Test
    fun tinyStepsAddUp() {
        val one = StoreController(openFloor())
        one.press(UP)
        one.run(1f)
        val many = StoreController(openFloor())
        many.press(UP)
        repeat(100_000) { many.update(1e-5f) }
        assertEquals(one.walkerZ, many.walkerZ, 0.05f)
        assertTrue(many.walkerZ < -0.5f)
    }

    @Test
    fun hugeNegativeAndBrokenStepsAreSafe() {
        val c = StoreController(store)
        c.press(UP)
        for (dt in listOf(0f, -1f, Float.NaN, Float.NEGATIVE_INFINITY)) {
            val before = c.pose()
            c.update(dt)
            assertEquals("dt=$dt", before, c.pose())
        }
        for (dt in listOf(1e9f, Float.MAX_VALUE, Float.POSITIVE_INFINITY, 1e-30f, Float.MIN_VALUE)) {
            val x = c.walkerX
            val z = c.walkerZ
            c.update(dt)
            val moved = sqrt((c.walkerX - x) * (c.walkerX - x) + (c.walkerZ - z) * (c.walkerZ - z))
            assertTrue("dt=$dt moved $moved", moved <= StoreWalkParams.MAX_SPEED * StoreController.MAX_FRAME + 0.05f)
            assertTrue(c.pose().all { it.isFinite() })
        }
    }

    /** Between ticks the camera is interpolated: no stutter at 144 Hz, and no jump at 24. */
    @Test
    fun theCameraMovesEvenlyAtAnyRefreshRate() {
        for (rate in listOf(24f, 50f, 60f, 90f, 144f)) {
            val c = StoreController(openFloor())
            c.press(UP)
            c.run(3f, 1 / rate)
            var z = c.camera.z
            repeat(60) {
                c.update(1 / rate)
                val v = (z - c.camera.z) * rate
                z = c.camera.z
                assertEquals("at $rate", StoreWalkParams.MAX_SPEED, v, 0.05f)
            }
        }
    }

    // Never stuck, never through anything

    private fun assertOnFloor(c: StoreController, s: VideoStore, radius: Float, what: String) {
        assertTrue("$what at ${c.walkerX},${c.walkerZ}", s.world.isClear(c.walkerX, c.walkerZ, radius))
    }

    @Test
    fun noKeysAndNoFrameTimesPutTheVisitorInAShelf() {
        for ((n, s) in listOf(1, 60, 137, 1500, 5000).map { it to StoreTestSupport.featureStore(it) }) {
            val rng = SplitMix64(n.toULong())
            val c = StoreController(s)
            repeat(3000) {
                val key = StoreKey.entries[(rng.next() % 4uL).toInt()]
                if (rng.next() % 2uL == 0uL) c.press(key) else c.release(key)
                val dt = when ((rng.next() % 8uL).toInt()) {
                    0 -> 1e-4f
                    1 -> 0.25f
                    2 -> 100f
                    else -> frame
                }
                c.update(dt)
                assertOnFloor(c, s, StoreController.RADIUS - 2e-3f, "n=$n")
                assertEquals(StoreMode.WALK, c.mode)
            }
        }
    }

    /** Walk head-on into every gondola end in the store, off centre by any amount, and get past it. */
    @Test
    fun aShelfEndIsSteppedRound() {
        var tried = 0
        for (s in listOf(store, StoreTestSupport.featureStore(1500))) {
            // Gondola ends face the side aisles: x = 2.4 is the west end.
            val ends = s.blueprint.layout.colliders.filter { abs(it.min.x - 2.4f) < 1e-3f && it.min.z > 1f }
            for (end in ends) {
                for (n in 0..10) {
                    val z = end.min.z + (end.max.z - end.min.z) * n / 10f
                    if (!s.world.isClear(1.2f, z, StoreController.RADIUS)) continue
                    val c = StoreController(s)
                    place(c, s, 1.2f, z, -pi / 2) // east
                    c.press(UP)
                    c.run(5f) { assertOnFloor(it, s, StoreController.RADIUS - 2e-3f, "end") }
                    tried++
                    assertTrue("stuck at ${c.walkerX},${c.walkerZ} from z=$z of $end", c.walkerX > 6f)
                }
            }
        }
        assertTrue("$tried walks", tried > 50)
    }

    /** Standing anywhere, facing anywhere: hold Up, and if that ends at something, turning round frees you. */
    @Test
    fun nobodyIsEverTrapped() {
        val rng = SplitMix64(5uL)
        for (s in listOf(store, StoreTestSupport.store(40), StoreTestSupport.store(1500))) {
            val room = s.blueprint.layout.roomBounds.size
            var tried = 0
            while (tried < 60) {
                val x = (rng.next() % 10_000uL).toFloat() / 10_000 * room.x
                val z = (rng.next() % 10_000uL).toFloat() / 10_000 * room.z
                if (!s.world.isClear(x, z, StoreController.RADIUS)) continue
                tried++
                val c = StoreController(s)
                place(c, s, x, z, (rng.next() % 628uL).toFloat() / 100 - pi)
                c.press(UP)
                c.run(4f)
                c.release(UP)
                c.run(0.5f)
                val x0 = c.walkerX
                val z0 = c.walkerZ
                c.press(DOWN)
                c.run(1.5f)
                c.release(DOWN)
                val moved = sqrt((c.walkerX - x0) * (c.walkerX - x0) + (c.walkerZ - z0) * (c.walkerZ - z0))
                assertTrue("trapped at $x0,$z0", moved > 0.5f)
            }
        }
    }

    /** Puts a visitor somewhere through the only door there is: a parked state. */
    private fun place(c: StoreController, s: VideoStore, x: Float, z: Float, yaw: Float) {
        val parked = StoreController(s).park()
        c.restore(parked.copy(x = x, z = z, yaw = yaw, highlightedId = null))
        c.run(0.1f)
        c.drain()
        assertEquals(x, c.walkerX, 1e-4f)
    }

    @Test
    fun walkingDownAnAisleStraightensTheHeading() {
        val c = StoreController(store)
        // Between the west wall shelves and the gondola ends, 12 degrees off north.
        place(c, store, 1.45f, 10f, 0.21f)
        c.press(UP)
        c.run(2.5f)
        assertEquals(0f, c.walkerYaw, 0.03f)
        c.release(UP)
        // Off an aisle, a heading is the visitor's own.
        val open = StoreController(openFloor(0.21f))
        open.press(UP)
        open.run(2.5f)
        assertEquals(0.21f, open.walkerYaw, 1e-4f)
        // And a heading across the aisle is not dragged along it.
        val across = StoreController(store)
        place(across, store, 1.45f, 10f, -0.75f)
        across.press(UP)
        across.run(0.4f)
        assertEquals(-0.75f, across.walkerYaw, 1e-4f)
    }

    @Test
    fun aWallIsBumpedOnce() {
        val c = StoreController(openFloor(0f, spawn = Vec3(0f, 1.55f, -28f)))
        c.press(UP)
        c.run(4f)
        assertEquals(listOf(StoreEvent.Bumped), c.drain().filter { it == StoreEvent.Bumped })
    }

    // Highlight

    @Test
    fun aBoxIsHighlightedOnTheWayIn() {
        val c = StoreController(store)
        assertEquals(StoreMode.WALK, c.mode)
        assertEquals("item-10000", c.highlightedItemId)
        assertEquals(c.highlightedItemId, c.focusedItemId)
        assertTrue(c.isIdle)
        // Turned to face down the aisle, then round to where nothing is.
        c.press(LEFT)
        c.run(0.9f)
        c.release(LEFT)
        c.run(1f)
        assertTrue(c.drain().any { it is StoreEvent.HighlightChanged })
    }

    /** A screen may stop drawing when idle, so an idle store has nothing left to say. */
    @Test
    fun idleMeansTheHighlightIsCurrent() {
        val rng = SplitMix64(8uL)
        val c = StoreController(store)
        repeat(150) {
            when ((rng.next() % 6uL).toInt()) {
                0 -> if (c.mode == StoreMode.WALK) c.ok() else c.back()
                else -> c.tap(StoreKey.entries[(rng.next() % 4uL).toInt()], 0.02f)
            }
            var guard = 0
            while (!c.isIdle && guard++ < 2000) c.update(StoreController.TICK)
            assertTrue(c.isIdle)
            val highlight = c.highlightedItemId
            val pose = c.pose()
            c.drain()
            c.run(0.2f)
            assertEquals(highlight, c.highlightedItemId)
            assertEquals(pose, c.pose())
            assertTrue(c.drain().isEmpty())
        }
    }

    // Browse

    @Test
    fun okGlidesToTheShelfAndBackPutsYouInFrontOfIt() {
        val c = StoreController(store)
        val from = c.pose()
        c.ok()
        assertEquals(StoreMode.BROWSE, c.mode)
        assertEquals("item-10000", c.selectedItemId)
        assertEquals("no jump", from, c.pose())
        c.update(frame)
        assertClose(from, c.pose(), 0.3f, "eases in")
        c.run(2f)
        assertBrowsePose(c, store)
        c.back()
        assertEquals(StoreMode.WALK, c.mode)
        c.run(2f)
        assertEquals(StoreWalkParams.EYE_HEIGHT, c.camera.y, 1e-3f)
        assertEquals(0f, c.camera.pitch, 1e-3f)
        assertEquals(StoreController.FOV_WALK, c.camera.fov, 1e-2f)
        assertEquals(c.walkerX, c.camera.x, 1e-3f)
        assertOnFloor(c, store, StoreController.RADIUS - 2e-3f, "after browse")
        assertTrue(c.highlightedItemId != null)
    }

    /** The box is dead centre, square on, at the browse distance. */
    private fun assertBrowsePose(c: StoreController, s: VideoStore) {
        val i = s.world.slotIndex(c.selectedItemId!!)
        val dx = s.world.slotX(i) - c.camera.x
        val dy = s.world.slotY(i) - c.camera.y
        val dz = s.world.slotZ(i) - c.camera.z
        val length = sqrt(dx * dx + dy * dy + dz * dz)
        val along = dx * -sin(c.camera.yaw) * cos(c.camera.pitch) + dy * sin(c.camera.pitch) +
            dz * -cos(c.camera.yaw) * cos(c.camera.pitch)
        assertEquals("looks at it", length, along, 1e-3f)
        assertTrue(length in StoreController.BROWSE_DISTANCE - 1e-3f..1.2f)
        assertEquals(StoreController.FOV_BROWSE, c.camera.fov, 1e-2f)
    }

    @Test
    fun arrowsGoBoxToBoxAndTheEdgeSaysSo() {
        val c = browsing()
        val first = c.selectedItemId
        // New Releases faces -Z: the viewer looks +Z, so right is world -X and the first box is the rightmost.
        c.tap(RIGHT)
        assertEquals(first, c.selectedItemId)
        assertEquals(listOf<StoreEvent>(StoreEvent.ShelfEdge(RIGHT)), c.drain())
        c.tap(LEFT)
        val second = c.selectedItemId
        assertNotEquals(first, second)
        assertEquals(listOf<StoreEvent>(StoreEvent.SelectionChanged(second!!)), c.drain())
        c.tap(RIGHT)
        assertEquals(first, c.selectedItemId)
        c.tap(DOWN)
        val below = c.selectedItemId
        assertNotEquals(first, below)
        c.run(1.5f)
        assertBrowsePose(c, store)
        c.tap(UP)
        assertEquals(first, c.selectedItemId)
    }

    @Test
    fun aHeldArrowRepeatsFasterAndFasterButNotAtOnce() {
        val wall = store.blueprint.sections.first { it.section == StoreSection.CATALOG }.slotRange.first
        val c = StoreController(store)
        assertTrue(c.jumpTo(store.blueprint.layout.slots[wall].itemId))
        c.drain()
        c.press(RIGHT)
        val moves = ArrayList<Float>()
        var t = 0f
        c.run(3f) {
            t += frame
            if (it.drain().any { e -> e is StoreEvent.SelectionChanged }) moves.add(t)
        }
        c.release(RIGHT)
        assertTrue("$moves", moves.size > 10)
        val gaps = moves.zipWithNext { a, b -> b - a }
        assertTrue("first repeat waits: ${gaps.first()}", gaps.first() >= 0.3f)
        assertTrue("then speeds up: $gaps", gaps[1] > gaps[8])
        c.run(1f)
        val stopped = c.selectedItemId
        c.run(1f)
        assertEquals(stopped, c.selectedItemId)
    }

    @Test
    fun okLetsGoOfAHeldKey() {
        val c = StoreController(store)
        c.press(DOWN)
        c.run(0.2f)
        c.ok()
        c.run(1f)
        assertEquals(StoreMode.BROWSE, c.mode)
        assertEquals("a held key is not an arrow press", "item-10000", c.selectedItemId)
        c.release(DOWN)
        c.back()
        val z = c.walkerZ
        c.run(1f)
        assertEquals(z, c.walkerZ)
    }

    /** Every box in the store can be browsed with the camera well clear of everything. */
    @Test
    fun everyBrowsePoseIsInTheClear() {
        for (s in listOf(12, 137, 400, 1500, 5000).map { StoreTestSupport.featureStore(it) } + StoreTestSupport.store(900)) {
            val c = StoreController(s)
            for (slot in s.blueprint.layout.slots) {
                assertTrue(c.jumpTo(slot.itemId))
                assertBrowsePose(c, s)
                assertOnFloor(c, s, StoreController.RADIUS, slot.itemId)
                assertTrue(s.world.isClear(c.camera.x, c.camera.z, StoreController.RADIUS))
            }
        }
    }

    /** Gliding never takes the camera through a shelf: from any highlight, and along any run. */
    @Test
    fun noGlideGoesThroughAShelf() {
        val rng = SplitMix64(11uL)
        for (s in listOf(store, StoreTestSupport.store(1500))) {
            val room = s.blueprint.layout.roomBounds.size
            var tried = 0
            while (tried < 150) {
                val x = (rng.next() % 10_000uL).toFloat() / 10_000 * room.x
                val z = (rng.next() % 10_000uL).toFloat() / 10_000 * room.z
                if (!s.world.isClear(x, z, StoreController.RADIUS)) continue
                val c = StoreController(s)
                place(c, s, x, z, (rng.next() % 628uL).toFloat() / 100 - pi)
                if (c.highlightedItemId == null) continue
                tried++
                c.ok()
                c.run(1f) { assertTrue("glide", s.world.isClear(it.camera.x, it.camera.z, 0.1f)) }
                repeat(6) {
                    c.tap(StoreKey.entries[(rng.next() % 4uL).toInt()])
                    c.run(0.1f) { assertTrue("browse", s.world.isClear(it.camera.x, it.camera.z, 0.1f)) }
                }
                c.back()
                c.run(1f) { assertTrue("back", s.world.isClear(it.camera.x, it.camera.z, 0.1f)) }
            }
        }
    }

    // Inspect

    @Test
    fun pickUpTurnOverPutBack() {
        val c = browsing()
        val id = c.selectedItemId!!
        assertEquals(-1, c.held.slot)
        c.ok()
        assertEquals(StoreMode.INSPECT, c.mode)
        assertEquals(listOf(StoreEvent.ModeChanged(StoreMode.BROWSE, StoreMode.INSPECT), StoreEvent.PickedUp(id)), c.drain())
        val slot = store.world.slotIndex(id)
        c.update(0f)
        assertEquals(slot, c.held.slot)
        assertEquals("starts on its shelf", store.world.slotX(slot), c.held.x, 1e-3f)
        c.run(2f)
        assertEquals(1f, c.held.progress, 1e-3f)
        val dx = c.held.x - c.camera.x
        val dy = c.held.y - c.camera.y
        val dz = c.held.z - c.camera.z
        assertEquals("in the hand", 0.62f, sqrt(dx * dx + dy * dy + dz * dz), 1e-3f)
        assertEquals(c.camera.yaw, c.held.yaw, 1e-3f)
        assertFalse(c.showingBack)

        c.tap(RIGHT)
        assertTrue(c.showingBack)
        assertEquals(listOf<StoreEvent>(StoreEvent.TurnedOver(true)), c.drain())
        c.run(2f)
        assertEquals(1f, abs(sin(c.held.turn / 2)), 1e-3f)
        c.tap(LEFT)
        c.run(2f)
        assertFalse(c.showingBack)
        assertEquals(1f, cos(c.held.turn), 1e-3f)

        c.drain()
        c.tap(RIGHT)
        c.back()
        assertEquals(StoreMode.BROWSE, c.mode)
        assertEquals("still in the air", slot, c.held.slot)
        c.run(3f)
        assertEquals("home", -1, c.held.slot)
        assertTrue(StoreEvent.PutBack(id) in c.drain())
        assertTrue(c.isIdle)
    }

    @Test
    fun turningOverAndOverStaysNearOneTurn() {
        val c = browsing()
        c.ok()
        repeat(51) { c.tap(RIGHT, 0.02f) }
        assertTrue(c.showingBack)
        c.run(3f)
        assertEquals(-1f, cos(c.held.turn), 1e-2f)
        assertTrue("turn ${c.held.turn}", abs(c.held.turn) < 2 * pi + 0.1f)
    }

    @Test
    fun actionsAreChosenWithUpAndDownAndDoneWithOk() {
        val c = browsing()
        val id = c.selectedItemId!!
        c.ok()
        c.drain()
        assertEquals(StoreAction.PLAY, c.action)
        c.ok()
        assertEquals(listOf<StoreEvent>(StoreEvent.Play(id)), c.drain())
        c.tap(DOWN)
        assertEquals(StoreAction.DETAILS, c.action)
        c.tap(DOWN)
        c.ok()
        assertEquals(listOf(StoreEvent.ActionChanged(StoreAction.DETAILS), StoreEvent.OpenDetails(id)), c.drain())
        c.tap(UP)
        assertEquals(StoreAction.PLAY, c.action)
        assertEquals("the box stays in hand", StoreMode.INSPECT, c.mode)
        // A new box starts on Play again.
        c.tap(DOWN)
        c.back()
        c.ok()
        assertEquals(StoreAction.PLAY, c.action)
    }

    @Test
    fun thePlayKeyPlaysWhatIsInFront() {
        val c = StoreController(store)
        c.play()
        assertEquals(listOf<StoreEvent>(StoreEvent.Play("item-10000")), c.drain())
        c.ok()
        c.tap(LEFT)
        c.drain()
        c.play()
        assertEquals(listOf<StoreEvent>(StoreEvent.Play(c.selectedItemId!!)), c.drain())
        c.longOk()
        c.drain()
        c.play()
        assertTrue(c.drain().isEmpty())
    }

    /** The Swift Menu cascade, with the two levels this store adds. */
    @Test
    fun backStepsOutOneLevelAtATimeAndAlwaysGetsOut() {
        val c = browsing()
        c.ok()
        val modes = ArrayList<StoreMode>()
        var left = false
        var presses = 0
        while (!left && presses++ < 10) {
            modes.add(c.mode)
            c.back()
            left = StoreEvent.LeaveStore in c.drain()
        }
        assertEquals(listOf(StoreMode.INSPECT, StoreMode.BROWSE, StoreMode.WALK), modes)
    }

    // Directory and travel

    @Test
    fun theDirectoryOpensWhereYouStandAndClosesToWhereYouWere() {
        val c = StoreController(store)
        c.longOk()
        assertEquals(StoreMode.DIRECTORY, c.mode)
        assertEquals(StoreSection.NEW_RELEASES, store.directory[c.directoryIndex].section)
        c.tap(DOWN)
        c.tap(DOWN)
        assertEquals(2, c.directoryIndex)
        repeat(50) { c.tap(DOWN, 0.02f) }
        assertEquals(store.directory.size - 1, c.directoryIndex)
        repeat(50) { c.tap(UP, 0.02f) }
        assertEquals(0, c.directoryIndex)
        c.back()
        assertEquals(StoreMode.WALK, c.mode)

        val b = browsing()
        val pose = b.pose()
        val selected = b.selectedItemId
        b.longOk()
        b.run(1f)
        assertClose(pose, b.pose(), 1e-3f, "the camera stays")
        b.back()
        assertEquals(StoreMode.BROWSE, b.mode)
        assertEquals(selected, b.selectedItemId)
    }

    @Test
    fun okWithNothingInFrontOpensTheDirectory() {
        // In the west aisle facing out of the front-left corner, at the door.
        val c = StoreController(store)
        place(c, store, 2.2f, 12.8f, pi)
        assertNull(c.highlightedItemId)
        c.ok()
        assertEquals(StoreMode.DIRECTORY, c.mode)
        // A bare room has no directory to open.
        val bare = StoreController(openFloor())
        bare.ok()
        bare.longOk()
        assertEquals(StoreMode.WALK, bare.mode)
    }

    private fun travel(c: StoreController, s: VideoStore, limit: Float = 30f, each: (StoreController) -> Unit = {}): Float {
        var t = 0f
        while (c.mode == StoreMode.TRAVEL && t < limit) {
            c.update(frame)
            t += frame
            each(c)
        }
        return t
    }

    @Test
    fun everySectionCanBeTravelledToFromEveryOther() {
        for (s in listOf(store, StoreTestSupport.store(40), StoreTestSupport.store(1500), StoreTestSupport.store(5000))) {
            for (style in TravelStyle.entries) {
                val c = StoreController(s)
                for (stop in s.directory.reversed()) {
                    c.drain()
                    assertTrue(c.travelTo(stop.section, style))
                    val seconds = travel(c, s) {
                        assertOnFloor(it, s, 0.3f, "${stop.section} $style")
                        assertTrue(s.world.isClear(it.camera.x, it.camera.z, 0.3f))
                    }
                    assertTrue("$style took $seconds", seconds < 15f)
                    assertEquals(StoreMode.WALK, c.mode)
                    assertTrue(StoreEvent.Arrived(stop.section) in c.drain())
                    c.run(1f)
                    assertEquals(0f, c.fade, 0f)
                    assertEquals(stop.x, c.camera.x, 0.02f)
                    assertEquals(stop.z, c.camera.z, 0.02f)
                    assertEquals(0f, StoreWalkMath.wrappedYaw(stop.yaw - c.camera.yaw), 0.02f)
                    assertEquals("faces the first box", s.blueprint.layout.slots[stop.slot].itemId, c.highlightedItemId)
                }
            }
        }
    }

    @Test
    fun aWalkedPathIsSmooth() {
        val c = StoreController(store)
        assertTrue(c.travelTo(StoreSection.CATALOG, TravelStyle.WALKED))
        assertEquals(StoreEvent.TravelStarted(StoreSection.CATALOG, TravelStyle.WALKED), c.drain().last())
        var x = c.camera.x
        var z = c.camera.z
        var yaw = c.camera.yaw
        travel(c, store) {
            val v = sqrt((it.camera.x - x) * (it.camera.x - x) + (it.camera.z - z) * (it.camera.z - z)) / frame
            val turn = abs(StoreWalkMath.wrappedYaw(it.camera.yaw - yaw)) / frame
            assertTrue("speed $v", v < 3.6f)
            assertTrue("turn $turn", turn < 2.6f)
            x = it.camera.x
            z = it.camera.z
            yaw = it.camera.yaw
        }
        assertEquals(0f, c.fade, 0f)
    }

    @Test
    fun aFarSectionFadesAndAnyKeyStopsAWalk() {
        val c = StoreController(store)
        assertTrue(c.travelTo(StoreSection.KIDS, TravelStyle.FADED))
        var darkest = 0f
        travel(c, store) { darkest = maxOf(darkest, it.fade) }
        assertEquals(1f, darkest, 0.15f)
        c.run(1f)
        assertEquals(0f, c.fade, 0f)

        for (stop in listOf<(StoreController) -> Unit>({ it.back() }, { it.press(UP) })) {
            val w = StoreController(store)
            assertTrue(w.travelTo(StoreSection.CATALOG, TravelStyle.WALKED))
            w.run(2.5f)
            assertEquals(StoreMode.TRAVEL, w.mode)
            w.drain()
            val before = w.pose()
            stop(w)
            assertEquals(StoreMode.WALK, w.mode)
            assertTrue(StoreEvent.TravelCancelled in w.drain())
            assertEquals("no jump", before, w.pose())
            w.run(1.5f)
            assertOnFloor(w, store, StoreController.RADIUS - 2e-3f, "cancelled")
            assertTrue(abs(w.camera.x - before[0]) < 0.6f && abs(w.camera.z - before[2]) < 0.6f)
        }

        val hurry = StoreController(store)
        hurry.travelTo(StoreSection.CATALOG, TravelStyle.WALKED)
        hurry.run(0.5f)
        hurry.ok()
        assertTrue(travel(hurry, store) < 1f)
        assertTrue(StoreEvent.Arrived(StoreSection.CATALOG) in hurry.drain())
    }

    @Test
    fun travelFromBrowseAndDirectoryDoesNotJump() {
        val c = browsing()
        c.tap(DOWN)
        c.run(1f)
        c.longOk()
        c.selectDirectory(store.directory.indexOfFirst { it.section == StoreSection.CATALOG })
        val before = c.pose()
        c.ok()
        c.update(0f)
        assertClose(before, c.pose(), 1e-3f, "start of travel")
        assertEquals(StoreMode.TRAVEL, c.mode)
        assertNull(c.selectedItemId)
        assertTrue(travel(c, store) < 15f)
    }

    @Test
    fun aSectionThatIsNotThereIsRefused() {
        val s = VideoStore.build(listOf(StoreTestSupport.entry(1)), 1uL)
        val c = StoreController(s)
        assertFalse(c.travelTo(StoreSection.HORROR))
        assertEquals(StoreMode.WALK, c.mode)
        assertFalse(c.jumpTo("nothing"))
    }

    @Test
    fun reducedMotionCutsInsteadOfGliding() {
        val c = StoreController(store, StoreComfort(reduceMotion = true))
        c.ok()
        c.update(frame)
        assertBrowsePose(c, store)
        c.tap(LEFT, 0.02f)
        assertBrowsePose(c, store)
        c.ok()
        c.update(frame)
        assertEquals(1f, c.held.progress)
        c.press(RIGHT)
        c.update(frame)
        assertEquals(-1f, cos(c.held.turn), 1e-3f)
        c.back()
        c.update(0f)
        assertEquals(-1, c.held.slot)
        c.back()
        assertTrue(c.travelTo(StoreSection.CATALOG, TravelStyle.WALKED))
        assertTrue(StoreEvent.TravelStarted(StoreSection.CATALOG, TravelStyle.FADED) in c.drain())
        travel(c, store)
        assertEquals(StoreMode.WALK, c.mode)
    }

    @Test
    fun comfortScalesSpeedButNotTheSizeOfATap() {
        val slow = StoreController(openFloor(), StoreComfort(walkScale = 0.5f, turnScale = 0.5f))
        slow.tap(UP)
        slow.run(3f)
        assertEquals(-StoreController.STEP, slow.walkerZ, 2e-3f)
        val fast = StoreController(openFloor())
        val z = slow.walkerZ
        slow.press(UP)
        fast.press(UP)
        slow.run(3f)
        fast.run(3f)
        assertEquals(0.5f, (slow.walkerZ - z) / fast.walkerZ, 0.05f)
    }

    // Parking

    private fun assertSameFuture(a: StoreController, b: StoreController) {
        fun step(c: StoreController): List<Any?> = c.pose() + listOf(
            c.mode, c.focusedItemId, c.action, c.showingBack, c.directoryIndex, c.fade,
            c.held.slot, if (c.held.slot >= 0) c.held.x else 0f, c.held.progress, c.held.turn, c.drain(),
        )
        assertEquals(step(a), step(b))
        val rng = SplitMix64(3uL)
        repeat(400) {
            val key = StoreKey.entries[(rng.next() % 4uL).toInt()]
            val what = (rng.next() % 12uL).toInt()
            for (c in listOf(a, b)) {
                when (what) {
                    0 -> c.ok()
                    1 -> if (c.mode != StoreMode.WALK) c.back()
                    2, 3, 4, 5 -> c.press(key)
                    6, 7, 8 -> c.release(key)
                    9 -> c.longOk()
                }
                c.update(0.017f)
            }
            assertEquals("step $it", step(a), step(b))
        }
    }

    /** From every mode, mid-glide and mid-turn: through JSON, bit for bit, and the same ever after. */
    @Test
    fun aParkedVisitIsRestoredExactly() {
        val ways = listOf<(StoreController) -> Unit>(
            { },
            { it.press(UP); it.run(0.4f); it.press(LEFT); it.run(0.313f, 0.0101f) },
            { it.ok(); it.run(0.1f, 0.013f) },
            { it.ok(); it.run(1f); it.tap(LEFT); it.tap(DOWN); it.run(0.05f, 0.011f) },
            { it.ok(); it.run(1f); it.ok(); it.run(0.09f, 0.013f) },
            { it.ok(); it.run(1f); it.ok(); it.run(1f); it.tap(DOWN); it.tap(RIGHT); it.run(0.07f, 0.007f) },
            { it.ok(); it.run(1f); it.ok(); it.run(1f); it.back(); it.run(0.06f, 0.017f) },
            { it.longOk(); it.tap(DOWN) },
            { it.ok(); it.run(1f); it.longOk(); it.run(0.2f) },
            { it.travelTo(StoreSection.CATALOG, TravelStyle.WALKED); it.run(2f) },
            { it.travelTo(StoreSection.CATALOG, TravelStyle.FADED); it.run(0.1f) },
            { it.travelTo(StoreSection.CATALOG, TravelStyle.FADED); it.run(0.35f) },
        )
        ways.forEachIndexed { n, go ->
            val a = StoreController(store)
            go(a)
            val drawn = a.pose()
            val parked = Json.decodeFromString<StoreParked>(Json.encodeToString(StoreParked.serializer(), a.park()))
            assertEquals("way $n: parking does not move the camera", drawn, a.pose())
            a.drain()
            val b = StoreController(store)
            b.restore(parked)
            assertEquals("way $n", drawn, b.pose())
            assertEquals("way $n: parked twice", parked, b.park())
            assertSameFuture(a, b)
        }
    }

    @Test
    fun aParkedTitleIsFoundInAChangedStore() {
        val c = StoreController(store)
        val id = store.blueprint.layout.slots[200].itemId
        assertTrue(c.jumpTo(id))
        c.ok()
        c.run(1f)
        val parked = c.park()
        val other = StoreTestSupport.featureStore(137)
        val there = StoreController(other)
        if (other.world.slotIndex(id) < 0) {
            there.restore(parked)
            assertNull(there.selectedItemId)
            assertEquals(StoreMode.WALK, there.mode)
        }
        val bigger = StoreTestSupport.featureStore(500)
        assertTrue(bigger.world.slotIndex(id) >= 0)
        val again = StoreController(bigger)
        again.restore(parked)
        assertEquals(id, again.selectedItemId)
        assertEquals(StoreMode.BROWSE, again.mode)
        assertBrowsePose(again, bigger)
    }

    /** A kid's limit was lowered while Detail was open: the title is gone, and so is every trace of it. */
    @Test
    fun aTitleNoLongerStockedIsNeverRestored() {
        val entries = StoreTestSupport.library(300)
        val before = VideoStore.build(entries, 7uL)
        for (mode in 0..2) {
            val c = StoreController(before)
            val gone = before.blueprint.layout.slots[120].itemId
            assertTrue(c.jumpTo(gone))
            if (mode >= 1) c.ok()
            if (mode == 2) c.longOk()
            c.run(0.5f)
            val parked = c.park()
            val after = VideoStore.build(entries.filter { it.id != gone }, 7uL)
            val b = StoreController(after)
            b.restore(parked)
            assertEquals(StoreMode.WALK, b.mode)
            assertNotEquals(gone, b.focusedItemId)
            assertEquals(-1, b.held.slot)
            assertOnFloor(b, after, StoreController.RADIUS - 2e-3f, "restored")
            b.play()
            assertFalse(StoreEvent.Play(gone) in b.drain())
        }
    }

    @Test
    fun aBrokenParkedStateLandsAtTheDoor() {
        val good = StoreController(store).park()
        val spawn = store.blueprint.layout.spawnPosition
        for (bad in listOf(
            good.copy(x = Float.NaN), good.copy(yaw = Float.POSITIVE_INFINITY),
            good.copy(contentHash = 0, x = -50f), good.copy(contentHash = 0, x = 0f, z = 0f),
            good.copy(springs = emptyList(), x = 1e9f), good.copy(mode = StoreMode.INSPECT, x = -3f),
        )) {
            val c = StoreController(store)
            c.restore(bad)
            c.run(0.5f)
            assertEquals(StoreMode.WALK, c.mode)
            assertEquals(spawn.x, c.camera.x, 1e-3f)
            assertEquals(spawn.z, c.camera.z, 1e-3f)
        }
    }

    // Everything at once

    @Test
    fun anEmptyStoreTakesEveryInput() {
        val c = StoreController(VideoStore.build(emptyList(), 1uL))
        for (key in StoreKey.entries) {
            c.press(key)
            c.run(0.3f)
            c.ok()
            c.longOk()
            c.play()
            c.release(key)
            c.run(0.3f)
        }
        assertEquals(StoreMode.WALK, c.mode)
        assertEquals(-1, c.focusedSlot)
        c.restore(c.park())
        c.back()
        assertTrue(StoreEvent.LeaveStore in c.drain())
    }

    @Test
    fun unreadEventsDoNotPileUp() {
        val c = StoreController(store)
        repeat(5000) { c.back() }
        assertTrue(c.drain().size <= 256)
    }

    /** Any keys in any order for a long time: always finite, in the room, and Back always gets out. */
    @Test
    fun fuzz() {
        for (seed in 1..6) {
            val s = if (seed % 2 == 0) store else StoreTestSupport.store(300, seed.toULong())
            val rng = SplitMix64(seed.toULong())
            val c = StoreController(s, StoreComfort(reduceMotion = seed == 5))
            val room = s.blueprint.layout.roomBounds
            val visited = HashSet<StoreMode>()
            repeat(6000) {
                val key = StoreKey.entries[(rng.next() % 4uL).toInt()]
                when ((rng.next() % 40uL).toInt()) {
                    0, 1 -> c.ok()
                    2 -> c.longOk()
                    3 -> c.back()
                    4 -> c.play()
                    5 -> c.travelTo(s.directory[(rng.next() % s.directory.size.toULong()).toInt()].section)
                    6 -> c.releaseAll()
                    7 -> c.jumpTo(s.blueprint.layout.slots[(rng.next() % s.world.slotCount.toULong()).toInt()].itemId)
                    8 -> c.restore(c.park())
                    in 9..24 -> c.press(key)
                    in 25..32 -> c.release(key)
                }
                c.update(if (rng.next() % 50uL == 0uL) 5f else frame)
                visited.add(c.mode)
                assertTrue(c.pose().all { it.isFinite() })
                assertTrue(c.camera.x in room.min.x..room.max.x && c.camera.z in room.min.z..room.max.z)
                assertTrue("pitch ${c.camera.pitch}", abs(c.camera.pitch) < StoreWalkParams.PITCH_LIMIT)
                assertTrue("fov ${c.camera.fov}", c.camera.fov in 35f..70f)
                assertTrue(c.fade in 0f..1f)
                assertEquals(c.mode == StoreMode.BROWSE || c.mode == StoreMode.INSPECT, c.selectedItemId != null && c.mode != StoreMode.DIRECTORY)
                assertOnFloor(c, s, 0.3f, "seed $seed")
            }
            assertEquals(StoreMode.entries.toSet(), visited)
            var presses = 0
            c.drain()
            do {
                c.back()
                presses++
            } while (StoreEvent.LeaveStore !in c.drain() && presses < 10)
            assertTrue("$presses presses to leave", presses <= 5)
        }
    }
}
