package app.finlet.core.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the Swift `StorePickingTests`, and the D-pad store's own pick. */
class StorePickingTest {
    private val miss = StorePicking.MISS
    private val origin = Vec3.ZERO
    private val ahead = Vec3(0f, 0f, -1f)

    private fun cube(id: String, x: Float, y: Float, z: Float, half: Float = 0.15f) = BoxSlot(
        id, StoreTestSupport.box(x - half, y - half, z - half, x + half, y + half, z + half), Vec3(0f, 0f, 1f),
    )

    private fun shelf(id: String, x: Float, y: Float, z: Float, facing: Vec3 = Vec3(0f, 0f, 1f)) =
        BoxSlot(id, StoreTestSupport.box(x - 0.14f, y, z, x + 0.14f, y + 0.4f, z + 0.05f), facing)

    private fun world(slots: List<BoxSlot>, vararg colliders: Box3) = StoreWorld(
        StoreLayout(StoreTestSupport.box(-20f, 0f, -20f, 20f, 3f, 20f), colliders.toList(), slots, Vec3.ZERO, 0f),
    )

    private fun gaze(
        vararg slots: BoxSlot, range: Float = StoreWalkParams.PICK_RANGE,
        cone: Float = StoreWalkParams.PICK_CONE_DEGREES, forward: Vec3 = ahead,
    ): String? {
        val w = world(slots.toList())
        val i = StorePicking.gazePick(w, 0f, 0f, 0f, forward.x, forward.y, forward.z, range, cone)
        return slots.getOrNull(i)?.itemId
    }

    @Test
    fun rayHitDistances() {
        val box = StoreTestSupport.box(-0.15f, -0.15f, -2.15f, 0.15f, 0.15f, -1.85f)
        assertEquals(1.85f, StorePicking.rayHit(origin, ahead, box), 1e-5f)
        assertEquals(1.85f, StorePicking.rayHit(origin, Vec3(0f, 0f, -3f), box), 1e-5f)
        val aside = StoreTestSupport.box(0.85f, -0.15f, -2.15f, 1.15f, 0.15f, -1.85f)
        assertEquals(miss, StorePicking.rayHit(origin, ahead, aside), 0f)
        assertEquals(miss, StorePicking.rayHit(origin, Vec3.ZERO, aside), 0f)
        val behind = StoreTestSupport.box(-0.15f, -0.15f, 1.85f, 0.15f, 0.15f, 2.15f)
        assertEquals(miss, StorePicking.rayHit(origin, ahead, behind), 0f)
        assertEquals(0f, StorePicking.rayHit(origin, ahead, StoreTestSupport.box(-1f, -1f, -1f, 1f, 1f, 1f)), 0f)
        assertEquals(2f, StorePicking.rayHit(origin, ahead, StoreTestSupport.box(0f, 0f, -2f, 0f, 0f, -2f)), 1e-6f)
        assertEquals(
            miss, StorePicking.rayHit(origin, ahead, StoreTestSupport.box(0.5f, 0f, -2f, 0.5f, 0f, -2f)), 0f,
        )
    }

    @Test
    fun directHitsBeatTheConeAndNearBeatsFar() {
        assertEquals("direct", gaze(cube("direct", 0f, 0f, -3f), cube("cone", 0.04f, 0f, -1f, 0.005f)))
        assertEquals("near", gaze(cube("far", 0f, 0f, -3f), cube("near", 0f, 0f, -1.5f)))
    }

    @Test
    fun coneSnapPrefersTheSmallestAngleThenTheNearest() {
        assertEquals("tight", gaze(cube("wide", 0.05f, 0f, -1f, 0.005f), cube("tight", 0.03f, 0f, -2f, 0.005f)))
        assertEquals(
            "once", gaze(cube("twice", 0.0625f, 0f, -2f, 0.005f), cube("once", 0.03125f, 0f, -1f, 0.005f)),
        )
    }

    @Test
    fun rangeAndBehind() {
        assertNull(gaze(cube("d", 0f, 0f, -4f)))
        assertNull(gaze(cube("c", 0.05f, 0f, -4f, 0.005f)))
        assertNull(gaze(cube("b", 0f, 0f, 2f), cube("o", 0.04f, 0f, 1f, 0.005f)))
        val edge = BoxSlot("edge", StoreTestSupport.box(-0.15f, -0.15f, -3.7f, 0.15f, 0.15f, -3.5f), Vec3(0f, 0f, 1f))
        assertEquals("edge", gaze(edge))
        assertEquals("hyp", gaze(cube("hyp", 3f, 0f, -4f, 0.005f), range = 5f, cone = 40f))
        assertNull(gaze())
        assertNull(gaze(cube("any", 0f, 0f, -2f), forward = Vec3.ZERO))
    }

    @Test
    fun fanColumn() {
        val eye = Vec3(5f, 1.55f, 4f)
        fun layout(vararg slots: BoxSlot) = world(slots.toList()).layout
        val fan = StorePicking.fanColumn(
            layout(shelf("top", 5f, 1.5f, 2f), shelf("bottom", 5f, 0.9f, 2f), shelf("offside", 7f, 1.5f, 2f)),
            eye, 0f, coneDegrees = 5f,
        )
        assertEquals(listOf("bottom", "top"), fan.map { it.itemId })
        assertTrue(fan[0].pitch < 0 && fan[1].pitch > 0)
        assertTrue(
            StorePicking.fanColumn(
                layout(shelf("behind", 5f, 1.5f, 6f), shelf("far", 5f, 1.5f, -20f)), eye, 0f, coneDegrees = 5f,
            ).isEmpty(),
        )
        val column = listOf(
            StorePicking.FanCandidate("low", -0.3f, 2f),
            StorePicking.FanCandidate("high", 0.2f, 2f),
        )
        assertEquals("high", StorePicking.fanChoice(column, 0.1f, 0)?.itemId)
        assertEquals("low", StorePicking.fanChoice(column, 0.1f, -1)?.itemId)
        assertEquals("high", StorePicking.fanChoice(column, 0.2f, 5)?.itemId)
        assertNull(StorePicking.fanChoice(emptyList(), 0f, 0))
    }

    private fun focus(w: StoreWorld, x: Float, z: Float, yaw: Float, previous: Int = -1) =
        StorePicking.focus(w, x, z, yaw, previous, StoreController.BROWSE_DISTANCE)

    @Test
    fun focusWantsTheCoverNotTheBack() {
        val front = shelf("front", 0f, 1.35f, 0f)
        val back = shelf("back", 0f, 1.35f, 0f, Vec3(0f, 0f, -1f))
        assertEquals(0, focus(world(listOf(front)), 0f, 2f, 0f))
        assertEquals(-1, focus(world(listOf(back)), 0f, 2f, 0f))
        assertEquals(-1, focus(world(listOf(front)), 0f, 2f, 3.1f))
    }

    @Test
    fun focusDoesNotReachThroughAShelf() {
        val slot = shelf("far", 0f, 1.35f, 0f)
        assertEquals(-1, focus(world(listOf(slot), StoreTestSupport.box(-3f, 0f, 1.6f, 3f, 2.2f, 2f)), 0f, 3f, 0f))
    }

    @Test
    fun focusHoldsOnUntilSomethingIsClearlyBetter() {
        val w = world(listOf(shelf("a", -0.3f, 1.35f, 0f), shelf("b", 0.3f, 1.35f, 0f)))
        // Dead centre is a tie; a hair toward b does not steal from a.
        assertEquals(0, focus(w, 0.02f, 1.5f, 0f, previous = 0))
        assertEquals(1, focus(w, 0.02f, 1.5f, 0f, previous = 1))
        assertEquals(1, focus(w, 0.25f, 1.5f, 0f, previous = 0))
    }

    /** The promise of the D-pad store: stand square to any shelf, and a box is highlighted. */
    @Test
    fun everyStretchOfShelfHasAHighlight() {
        for (n in listOf(12, 60, 137, 400, 1500)) {
            val store = StoreTestSupport.featureStore(n)
            val layout = store.blueprint.layout
            for (slot in layout.slots.indices) {
                val w = store.world
                for (distance in listOf(0.6f, 0.95f, 1.3f)) {
                    for (shift in listOf(-0.4f, 0f, 0.4f)) {
                        val x = w.slotX(slot) + w.facingX(slot) * distance + w.facingZ(slot) * shift
                        val z = w.slotZ(slot) + w.facingZ(slot) * distance - w.facingX(slot) * shift
                        if (!w.isClear(x, z, 0.5f)) continue
                        val yaw = ShelfMap.yawToward(-w.facingX(slot), -w.facingZ(slot))
                        assertTrue("n=$n slot=$slot d=$distance s=$shift", focus(w, x, z, yaw) >= 0)
                    }
                }
            }
        }
    }
}
