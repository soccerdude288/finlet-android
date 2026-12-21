package app.finlet.store3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class BayCullerTest {
    private fun vp(x: Float, z: Float, yaw: Float): FloatArray {
        val p = FloatArray(16); val v = FloatArray(16); val m = FloatArray(16)
        Mat4.perspective(p, 60f, 16f / 9f, 0.06f, 60f)
        Mat4.view(v, x, 1.55f, z, yaw, 0f)
        Mat4.multiply(m, p, v)
        return m
    }

    private fun BayCuller.bay(z: Float): Int = add(-0.9f, 0f, z - 0.2f, 0.9f, 2.2f, z + 0.2f)

    @Test fun `visible bays come nearest first whatever order they were added in`() {
        val c = BayCuller(4, 20f)
        val far = c.bay(-9f); val near = c.bay(-3f); val behind = c.bay(5f); val mid = c.bay(-6f)
        c.cull(vp(0f, 0f, 0f), 0f, 1.55f, 0f)
        assertEquals(listOf(near, mid, far), c.visible.take(c.visibleCount))
        assertFalse(c.visible.take(c.visibleCount).contains(behind))
        // Turning round changes the answer, and the order follows the camera.
        c.cull(vp(0f, 0f, PI.toFloat()), 0f, 1.55f, 0f)
        assertEquals(listOf(behind), c.visible.take(c.visibleCount))
        c.cull(vp(0f, -12f, PI.toFloat()), 0f, 1.55f, -12f)
        assertEquals(listOf(far, mid, near, behind), c.visible.take(c.visibleCount))
    }

    @Test fun `cases are drawn only from in front of their face`() {
        val c = BayCuller(2, 20f)
        val towards = c.bay(-3f); c.setFace(towards, 0f, -2.8f, 0f)
        val away = c.bay(-6f); c.setFace(away, 0f, -6.2f, PI.toFloat())
        c.cull(vp(0f, 0f, 0f), 0f, 1.55f, 0f)
        assertEquals(2, c.visibleCount)
        assertTrue(c.drawsBoxes(towards))
        assertFalse(c.drawsBoxes(away))
        c.cull(vp(0f, -12f, PI.toFloat()), 0f, 1.55f, -12f)
        assertTrue(c.drawsBoxes(away))
        assertFalse(c.drawsBoxes(towards))
    }

    @Test fun `far cases are dropped but their bay is not`() {
        val c = BayCuller(1, 10f)
        val bay = c.bay(-15f)
        c.cull(vp(0f, 0f, 0f), 0f, 1.55f, 0f)
        assertEquals(1, c.visibleCount)
        assertFalse(c.drawsBoxes(bay))
        c.cull(vp(0f, -6f, 0f), 0f, 1.55f, -6f)
        assertTrue(c.drawsBoxes(bay))
    }

    @Test fun `a bay grows to hold its boxes`() {
        val c = BayCuller(1, 20f)
        val bay = c.add(50f, 0f, -3f, 51f, 1f, -2f)
        c.cull(vp(0f, 0f, 0f), 0f, 1.55f, 0f)
        assertEquals(0, c.visibleCount)
        c.include(bay, -0.1f, 1f, -3f, 0.1f, 1.4f, -2.9f)
        c.cull(vp(0f, 0f, 0f), 0f, 1.55f, 0f)
        assertEquals(1, c.visibleCount)
    }

    @Test fun `standing inside a bay's bounds it is at distance zero`() {
        val c = BayCuller(1, 5f)
        val bay = c.add(-1f, 0f, -1f, 1f, 3f, 1f)
        c.cull(vp(0f, 0f, 0f), 0f, 1.55f, 0f)
        assertEquals(0f, c.distanceTo(bay), 0f)
        assertTrue(c.drawsBoxes(bay))
    }
}
