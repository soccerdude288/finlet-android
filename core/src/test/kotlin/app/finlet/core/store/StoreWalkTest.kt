package app.finlet.core.store

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the Swift `StoreWalkTests`. */
class StoreWalkTest {
    private val radius = StoreWalkParams.BODY_RADIUS
    private val maxSpeed = StoreWalkParams.MAX_SPEED
    private val start = StoreWalkParams.VELOCITY_SMOOTHING
    private val stop = StoreWalkParams.STOP_SMOOTHING
    private val pi = 3.1415925f

    private fun world(
        room: Box3 = StoreTestSupport.box(-10f, 0f, -10f, 10f, 3f, 10f),
        vararg colliders: Box3,
    ) = StoreWorld(
        StoreLayout(room, colliders.toList(), emptyList(), Vec3(0f, StoreWalkParams.EYE_HEIGHT, 0f), 0f),
    )

    private fun Walker.run(
        world: StoreWorld, hz: Int, seconds: Float,
        moveX: Float = 0f, moveY: Float = 0f, turn: Float = 0f, onStep: (Walker) -> Unit = {},
    ): Walker {
        repeat(Math.round(seconds * hz)) {
            StoreWalkMath.step(this, moveX, moveY, turn, 1f / hz, world)
            onStep(this)
        }
        return this
    }

    private fun speed(w: Walker) = sqrt(w.vx * w.vx + w.vz * w.vz)
    private fun gap(a: Walker, b: Walker) = sqrt((a.x - b.x) * (a.x - b.x) + (a.z - b.z) * (a.z - b.z))

    private fun clearance(w: Walker, b: Box3): Float {
        val dx = w.x - w.x.coerceIn(b.min.x, b.max.x)
        val dz = w.z - w.z.coerceIn(b.min.z, b.max.z)
        return sqrt(dx * dx + dz * dz)
    }

    @Test
    fun forwardWalkIsIndependentOfFrameRate() {
        val (p30, p60, p120) = listOf(30, 60, 120).map { Walker(0f, 8f, 0f).run(world(), it, 2f, moveY = 1f) }
        assertTrue(p60.z < 5)
        assertEquals(0f, p60.x, 1e-4f)
        assertTrue(gap(p30, p60) < 0.02f && gap(p60, p120) < 0.02f)
        assertTrue(gap(p30, p120) < 1e-3f)
    }

    @Test
    fun brakingIsIndependentOfFrameRate() {
        val (p30, p60, p120) = listOf(30, 60, 120).map { Walker(0f, 0f, 0f, vx = maxSpeed).run(world(), it, 1f) }
        assertEquals(maxSpeed * stop, p60.x, 1e-3f)
        assertTrue(gap(p30, p60) < 5e-4f && gap(p60, p120) < 5e-4f && gap(p30, p120) < 5e-4f)
    }

    @Test
    fun walkingIntoAColliderNeverPenetrates() {
        val box = StoreTestSupport.box(-1f, 0f, -1f, 1f, 2f, 1f)
        val world = world(colliders = arrayOf(box))
        for (i in 0 until 24) {
            val a = i / 24f * 2 * pi
            val w = Walker(3 * cos(a), 3 * sin(a), atan2(cos(a), sin(a)))
            w.run(world, 60, 3f, moveY = 1f) { assertTrue("angle $i", clearance(it, box) >= radius - 1e-3f) }
        }
    }

    @Test
    fun walkingIntoRoomWallsStaysInside() {
        val room = StoreTestSupport.box(-3f, 0f, -3f, 3f, 3f, 3f)
        for (i in 0 until 24) {
            val a = i / 24f * 2 * pi
            Walker(0f, 0f, atan2(-cos(a), -sin(a))).run(world(room), 60, 3f, moveY = 1f) {
                assertTrue("angle $i", abs(it.x) <= 3 - radius + 1e-3f && abs(it.z) <= 3 - radius + 1e-3f)
            }
        }
    }

    @Test
    fun slidingAlongAWallKeepsTangentialProgress() {
        val w = Walker(8f, -4f, atan2(1f, 1f))
        w.run(world(StoreTestSupport.box(-10f, 0f, -5f, 10f, 3f, 5f)), 60, 3f, moveY = 1f)
        assertEquals(-5 + radius, w.z, 1e-2f)
        assertTrue(w.x < 3.5f)
    }

    @Test
    fun diagonalInputClampsToTopSpeed() {
        val w = Walker(0f, 8f, 0f).run(world(), 60, 2f, moveX = 1f, moveY = 1f)
        assertEquals(maxSpeed, speed(w), 1e-2f)
        val travel = sqrt(w.x * w.x + (w.z - 8) * (w.z - 8))
        assertEquals(maxSpeed * (2 - start * (1 - exp(-2 / start))), travel, 1e-2f)
        assertEquals(w.x, -(w.z - 8), 1e-3f)
    }

    @Test
    fun partialDeflectionScalesSpeed() {
        assertEquals(maxSpeed * 0.5f, speed(Walker(0f, 8f, 0f).run(world(), 60, 1f, moveY = 0.5f)), 1e-2f)
    }

    @Test
    fun strafeSlidesAlongAWall() {
        val w = Walker(-8f, -5 + radius, 0f)
        w.run(world(StoreTestSupport.box(-10f, 0f, -5f, 10f, 3f, 5f)), 60, 3f, moveX = 1f, moveY = 1f) {
            assertTrue(it.z >= -5 + radius - 1e-3f)
        }
        val target = maxSpeed / sqrt(2f)
        assertEquals(target * (3 - start * (1 - exp(-3 / start))), w.x + 8, 1e-2f)
    }

    @Test
    fun reversalBrakesHardUntilTheSignMatches() {
        val dt = 1f / 60
        val braked = Walker(0f, 0f, 0f, vz = -maxSpeed)
        StoreWalkMath.step(braked, 0f, -1f, 0f, dt, world())
        assertEquals(maxSpeed - 2 * maxSpeed * exp(-dt / stop), braked.vz, 1e-3f)
        val gained = Walker(0f, 0f, 0f, vz = 1f)
        StoreWalkMath.step(gained, 0f, -1f, 0f, dt, world())
        assertEquals(maxSpeed + (1 - maxSpeed) * exp(-dt / start), gained.vz, 1e-3f)
    }

    @Test
    fun stepCarriesPitchUntouched() {
        val w = Walker(0f, 0f, 0f, pitch = 1.2f)
        StoreWalkMath.step(w, 0f, 1f, 0f, 1f / 60, world())
        assertEquals(1.2f, w.pitch)
    }

    @Test
    fun idleDecaysToRestAndStopsQuickly() {
        val w = Walker(0f, 0f, 0f, vx = 1.8f).run(world(), 60, 1f)
        assertTrue(speed(w) < 0.01f)
        assertEquals(1.8f * stop, w.x, 1e-3f)
        val quick = Walker(0f, 5f, 0f, vz = -maxSpeed).run(world(), 60, 0.25f)
        assertEquals(maxSpeed * exp(-0.25f / stop), speed(quick), 1e-3f)
        assertTrue(speed(quick) < 0.15f)
        assertEquals(maxSpeed * stop * (1 - exp(-0.25f / stop)), 5 - quick.z, 1e-3f)
    }

    @Test
    fun yawWraps() {
        assertEquals(0f, StoreWalkMath.wrappedYaw(0f))
        assertEquals(pi, StoreWalkMath.wrappedYaw(pi))
        assertEquals(pi, StoreWalkMath.wrappedYaw(-pi), 1e-6f)
        assertEquals(-pi / 2, StoreWalkMath.wrappedYaw(3 * pi / 2), 1e-6f)
        assertEquals(pi / 2, StoreWalkMath.wrappedYaw(-3 * pi / 2), 1e-6f)
        assertEquals(pi, StoreWalkMath.wrappedYaw(5 * pi), 1e-5f)
        val edge = StoreWalkMath.wrappedYaw(-5 * pi)
        assertEquals(pi, abs(edge), 1e-5f)
        assertTrue(edge > -pi && edge <= pi)
        val w = Walker(0f, 0f, 3.1f)
        StoreWalkMath.step(w, 0f, 0f, 1f, 0.1f, world())
        assertEquals(3.1f + StoreWalkParams.MAX_YAW_RATE * 0.1f - 2 * pi, w.yaw, 1e-5f)
    }

    @Test
    fun aHalfSecondStepDoesNotTunnel() {
        val wall = StoreTestSupport.box(-2f, 0f, -1.05f, 2f, 2f, -1f)
        val w = Walker(0f, -0.4f, 0f, vz = -maxSpeed)
        StoreWalkMath.step(w, 0f, 1f, 0f, 0.5f, world(colliders = arrayOf(wall)))
        assertTrue(w.z >= wall.max.z + radius - 1e-3f)
    }

    /** Beyond the Swift test: any step, however long, and any jump of [StoreWalkMath.slide]. */
    @Test
    fun noStepHoweverLongTunnels() {
        val wall = StoreTestSupport.box(-10f, 0f, -1.05f, 10f, 2f, -1f)
        val world = world(colliders = arrayOf(wall))
        for (dt in listOf(1e-6f, 0.016f, 0.5f, 1f, 30f, 1e9f, Float.MAX_VALUE)) {
            val w = Walker(0f, 3f, 0f, vz = -maxSpeed)
            StoreWalkMath.step(w, 0f, 1f, 0f, dt, world)
            assertTrue("dt=$dt z=${w.z}", w.z >= wall.max.z + radius - 1e-3f)
        }
        val slid = Walker(0f, 3f, 0f)
        StoreWalkMath.slide(slid, 0f, -8f, world)
        assertEquals(wall.max.z + radius, slid.z, 1e-3f)
        for (dt in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val w = Walker(1f, 2f, 0.5f)
            StoreWalkMath.step(w, 0f, 1f, 1f, dt, world)
            assertEquals("dt=$dt", 1f, w.x)
            assertEquals("dt=$dt", 0.5f, w.yaw)
        }
    }

    @Test
    fun aColliderAboveTheHeadDoesNotBlock() {
        val w = Walker(0f, 0f, 0f)
        w.run(world(colliders = arrayOf(StoreTestSupport.box(-2f, 2f, -2.2f, 2f, 2.5f, -1.8f))), 60, 3f, moveY = 1f)
        assertTrue(w.z < -3)
    }
}
