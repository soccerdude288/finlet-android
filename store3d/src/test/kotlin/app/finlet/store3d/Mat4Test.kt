package app.finlet.store3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class Mat4Test {
    private val out = FloatArray(4)

    private fun vp(x: Float, y: Float, z: Float, yaw: Float, pitch: Float, fov: Float = 60f): FloatArray {
        val p = FloatArray(16); val v = FloatArray(16); val m = FloatArray(16)
        Mat4.perspective(p, fov, 16f / 9f, 0.1f, 50f)
        Mat4.view(v, x, y, z, yaw, pitch)
        Mat4.multiply(m, p, v)
        return m
    }

    @Test fun `yaw zero looks along minus z`() {
        Mat4.transform(out, vp(1f, 1.5f, 5f, 0f, 0f), 1f, 1.5f, 0f)
        assertEquals(0f, out[0], 1e-4f)
        assertEquals(0f, out[1], 1e-4f)
        assertEquals(5f, out[3], 1e-4f)
    }

    @Test fun `a positive yaw turns left and a positive pitch looks up`() {
        // Facing -Z and turning left a quarter looks along -X.
        Mat4.transform(out, vp(0f, 0f, 0f, (PI / 2).toFloat(), 0f), -4f, 0f, 0f)
        assertEquals(0f, out[0], 1e-4f)
        assertEquals(4f, out[3], 1e-4f)
        Mat4.transform(out, vp(0f, 0f, 0f, 0f, 0.5f), 0f, kotlin.math.sin(0.5f) * 3, -kotlin.math.cos(0.5f) * 3)
        assertEquals(0f, out[1], 1e-3f)
        assertEquals(3f, out[3], 1e-3f)
    }

    @Test fun `the right of the screen is the viewer's right`() {
        Mat4.transform(out, vp(0f, 0f, 0f, 0f, 0f), 1f, 0f, -3f)
        assertTrue(out[0] > 0f)
        Mat4.transform(out, vp(0f, 0f, 0f, PI.toFloat(), 0f), -1f, 0f, 3f)
        assertTrue(out[0] > 0f)
    }

    @Test fun `near and far planes map to the ends of clip depth`() {
        val m = vp(0f, 0f, 0f, 0f, 0f)
        Mat4.transform(out, m, 0f, 0f, -0.1f)
        assertEquals(-1f, out[2] / out[3], 1e-3f)
        Mat4.transform(out, m, 0f, 0f, -50f)
        assertEquals(1f, out[2] / out[3], 1e-3f)
    }

    @Test fun `a box matrix faces its yaw and leans away from the viewer`() {
        val m = FloatArray(16)
        val yaw = 0.7f
        Mat4.box(m, 2f, 1f, 3f, yaw, 0f, 0.28f, 0.4f, 0.05f)
        // The middle of the front face.
        Mat4.transform(out, m, 0f, 0f, 0.5f)
        assertEquals(2f + kotlin.math.sin(yaw) * 0.025f, out[0], 1e-5f)
        assertEquals(3f + kotlin.math.cos(yaw) * 0.025f, out[2], 1e-5f)
        Mat4.box(m, 0f, 0f, 0f, 0f, 0.3f, 1f, 1f, 1f)
        Mat4.transform(out, m, 0f, 0.5f, 0f)
        assertTrue("the top goes back", out[2] < 0f)
    }

    @Test fun `a camera and a box with the same yaw look at each other`() {
        val yaw = 2.1f
        // Two metres in front of a box at the origin.
        val x = kotlin.math.sin(yaw) * 2; val z = kotlin.math.cos(yaw) * 2
        Mat4.transform(out, vp(x, 0f, z, yaw, 0f), 0f, 0f, 0f)
        assertEquals(0f, out[0], 1e-4f)
        assertEquals(2f, out[3], 1e-4f)
    }

    @Test fun `the frustum keeps what is ahead and drops what is not`() {
        val f = Frustum()
        f.set(vp(0f, 1.5f, 0f, 0f, 0f))
        assertTrue(f.mayIntersect(-1f, 0f, -6f, 1f, 2f, -5f))
        assertFalse("behind", f.mayIntersect(-1f, 0f, 5f, 1f, 2f, 6f))
        assertFalse("left", f.mayIntersect(-30f, 0f, -6f, -20f, 2f, -5f))
        assertFalse("beyond", f.mayIntersect(-1f, 0f, -90f, 1f, 2f, -80f))
        assertTrue("around the camera", f.mayIntersect(-9f, 0f, -9f, 9f, 3f, 9f))
    }
}
