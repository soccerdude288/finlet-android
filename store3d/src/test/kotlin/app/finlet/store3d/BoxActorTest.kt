package app.finlet.store3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

class BoxActorTest {
    @Test
    fun stillMotionEndsInOneStep() {
        val a = BoxActor()
        a.start(0)
        a.wantLift = true
        a.wantHeld = true
        a.wantBack = true
        assertTrue(!a.step(BoxActor.AT_ONCE))
        assertEquals(1f, a.held)
        assertEquals(1f, a.turned)
        a.wantLift = false
        a.wantHeld = false
        assertTrue(!a.step(BoxActor.AT_ONCE))
        assertTrue(a.idle)
    }

    /** A case at the origin of a shelf facing +Z. */
    private val data = floatArrayOf(2f, 1.2f, 0f, 0.28f, 1f, 0f, 0.1f, 0.4f, 1f, 1f, 1f, 0.05f)
    private val camera = CameraPose().apply { x = 2f; y = 1.55f; z = 1.5f; yaw = 0f; pitch = -0.1f; fov = 60f }

    private fun settle(a: BoxActor): Int {
        var n = 0
        while (a.step(1 / 60f)) if (++n > 600) error("never settles")
        return n
    }

    @Test fun `resting, it is where the shelf has it`() {
        val a = BoxActor().apply { start(0) }
        a.place(data, 0, camera, 16f / 9, 0f, 0.6f)
        assertEquals(2f, a.x, 1e-6f); assertEquals(1.2f, a.y, 1e-6f); assertEquals(0f, a.z, 1e-6f)
        assertEquals(0.1f, a.lean, 1e-6f)
        assertTrue(a.idle)
    }

    @Test fun `a highlight comes forward and goes home exactly`() {
        val a = BoxActor().apply { start(0); wantLift = true }
        assertTrue(settle(a) < 60)
        a.place(data, 0, camera, 16f / 9, 0f, 0.6f)
        assertTrue(a.z > 0.03f)
        a.wantLift = false
        settle(a)
        assertTrue(a.idle)
    }

    @Test fun `held, it fills its share of the screen in front of the camera`() {
        val a = BoxActor().apply { start(0); wantHeld = true }
        val frames = settle(a)
        assertTrue("took $frames frames", frames in 20..60)
        a.place(data, 0, camera, 16f / 9, 0f, 0.6f)
        val fx = -sin(camera.yaw) * cos(camera.pitch); val fy = sin(camera.pitch); val fz = -cos(camera.yaw) * cos(camera.pitch)
        val along = (a.x - camera.x) * fx + (a.y - camera.y) * fy + (a.z - camera.z) * fz
        val tall = 0.4f / (2 * along * tan(30 * PI.toFloat() / 180))
        assertEquals(0.6f, tall, 0.01f)
    }

    @Test fun `it can be turned over and put back`() {
        val a = BoxActor().apply { start(0); wantHeld = true; wantBack = true }
        settle(a)
        assertEquals(1f, a.turned, 0f)
        a.wantHeld = false
        settle(a)
        assertEquals(0f, a.turned, 0f)
        assertTrue(a.idle)
    }

    @Test fun `the way to the hand has no jumps`() {
        val a = BoxActor().apply { start(0); wantLift = true; wantHeld = true }
        var lx = Float.NaN; var ly = 0f; var lz = 0f
        var biggest = 0f
        do {
            val more = a.step(1 / 60f)
            a.place(data, 0, camera, 16f / 9, -0.3f, 0.6f)
            if (!lx.isNaN()) biggest = maxOf(biggest, abs(a.x - lx) + abs(a.y - ly) + abs(a.z - lz))
            lx = a.x; ly = a.y; lz = a.z
        } while (more)
        assertTrue("moved $biggest m in a frame", biggest < 0.11f)
    }

    @Test fun `it turns the short way round`() {
        val turned = data.copyOf().also { it[4] = cos(3.0f); it[5] = sin(3.0f) }
        val cam = CameraPose().apply { x = 2f; z = -1.5f; yaw = -3.0f }
        val a = BoxActor().apply { start(0); wantHeld = true }
        settle(a)
        a.place(turned, 0, cam, 16f / 9, 0f, 0.6f)
        assertTrue("yaw ${a.yaw}", abs(a.yaw - 3.0f) < 1.0f)
    }

    @Test fun `a long frame cannot overshoot`() {
        val a = BoxActor().apply { start(0); wantHeld = true; wantLift = true }
        a.step(5f)
        assertEquals(1f, a.held, 0f)
        assertEquals(1f, a.lift, 0f)
        assertFalse(a.step(5f))
    }
}
