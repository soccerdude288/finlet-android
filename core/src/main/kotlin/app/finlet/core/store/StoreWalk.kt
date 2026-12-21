package app.finlet.core.store

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Tunables shared by walking and picking, as on Apple TV. */
object StoreWalkParams {
    /** Camera eye height (m): a kid-friendly sightline. */
    const val EYE_HEIGHT = 1.55f

    /** Collision radius (m). */
    const val BODY_RADIUS = 0.35f

    /** Top walking speed (m/s). */
    const val MAX_SPEED = 2.6f

    /** Exponential time constant (s) toward a faster target. */
    const val VELOCITY_SMOOTHING = 0.10f

    /** The same when braking: letting go must not coast past the shelf. */
    const val STOP_SMOOTHING = 0.05f

    /** Yaw rate (rad/s) at full turn input. */
    const val MAX_YAW_RATE = 1.6f
    const val PITCH_LIMIT = 0.96f

    /** Gaze pick range (m) and cone half-angle (deg) for the near-miss snap. */
    const val PICK_RANGE = 3.5f
    const val PICK_CONE_DEGREES = 3.0f
}

/**
 * First-person walker, mutated in place. Position is the eye point; its height
 * is always [StoreWalkParams.EYE_HEIGHT]. Pitch belongs to the input layer and
 * walking ignores it.
 */
class Walker(
    @JvmField var x: Float,
    @JvmField var z: Float,
    @JvmField var yaw: Float,
    @JvmField var pitch: Float = 0f,
    @JvmField var vx: Float = 0f,
    @JvmField var vz: Float = 0f,
) {
    /** Unit forward on the floor: the walk direction. */
    val forwardX: Float get() = -sin(yaw)
    val forwardZ: Float get() = -cos(yaw)

    /** Solids near the current step. Grows once to the world's size, then stays. */
    internal var near = IntArray(16)
    internal var nearCount = 0
}

/**
 * Pure frame step: yaw, smoothed velocity and collide-and-slide. The velocity
 * and displacement use the closed form of the exponential approach, which
 * composes exactly across step splits, so 30, 60 and 120 Hz land in the same
 * place. Port of the Swift `StoreWalkMath`, without its allocations.
 */
object StoreWalkMath {
    /** Swift's `Float.pi`, which rounds toward zero: the same wrap point. */
    private const val PI_F = 3.1415925f
    private const val TWO_PI = 2 * PI_F

    /** The longest step taken at once; more than this is a suspended app. */
    const val MAX_STEP_SECONDS = 2f

    /** Wraps any yaw into (-pi, pi]. */
    fun wrappedYaw(yaw: Float): Float {
        var wrapped = yaw % TWO_PI
        if (wrapped > PI_F) wrapped -= TWO_PI
        if (wrapped <= -PI_F) wrapped += TWO_PI
        return wrapped
    }

    /** One frame of analog input: [moveX] strafes right, [moveY] walks, [turn] is -1..1. */
    fun step(
        walker: Walker,
        moveX: Float,
        moveY: Float,
        turn: Float,
        dt: Float,
        world: StoreWorld,
        radius: Float = StoreWalkParams.BODY_RADIUS,
    ) {
        if (!(dt > 0f) || dt == Float.POSITIVE_INFINITY) return
        val span = min(dt, MAX_STEP_SECONDS)
        // Yaw first: the stick means what the player SEES this frame.
        val yaw = wrappedYaw(walker.yaw + turn * StoreWalkParams.MAX_YAW_RATE * span)
        walker.yaw = yaw

        var mx = moveX
        var my = moveY
        val length = sqrt(mx * mx + my * my)
        if (length > 1f) {
            mx /= length
            my /= length
        }
        val sinYaw = sin(yaw)
        val cosYaw = cos(yaw)
        val targetX = (cosYaw * mx - sinYaw * my) * StoreWalkParams.MAX_SPEED
        val targetZ = (-sinYaw * mx - cosYaw * my) * StoreWalkParams.MAX_SPEED

        // Substep so no advance exceeds half the body: the resolver is
        // positional, and a longer one could start past a thin collider.
        val speed = sqrt(walker.vx * walker.vx + walker.vz * walker.vz)
        val targetSpeed = sqrt(targetX * targetX + targetZ * targetZ)
        val travel = max(speed, targetSpeed) * span
        gatherNear(walker, world, travel + radius)
        val substeps = max(1, ceil(travel / (radius / 2f)).toInt())
        val sub = span / substeps

        for (n in 0 until substeps) {
            // Braking iff the change asked for opposes the motion we have.
            val opposes = (targetX - walker.vx) * walker.vx + (targetZ - walker.vz) * walker.vz
            val tau = if (opposes < 0f) StoreWalkParams.STOP_SMOOTHING else StoreWalkParams.VELOCITY_SMOOTHING
            val decay = exp(-sub / tau)
            val devX = walker.vx - targetX
            val devZ = walker.vz - targetZ
            val k = tau * (1f - decay)
            walker.x += targetX * sub + devX * k
            walker.z += targetZ * sub + devZ * k
            walker.vx = targetX + devX * decay
            walker.vz = targetZ + devZ * decay
            resolveContacts(walker, world, radius)
        }
    }

    /** Moves the walker by a displacement, sliding along whatever is in the way. */
    fun slide(walker: Walker, dx: Float, dz: Float, world: StoreWorld, radius: Float = StoreWalkParams.BODY_RADIUS) {
        val travel = sqrt(dx * dx + dz * dz)
        if (!(travel < MAX_TRAVEL)) return
        gatherNear(walker, world, travel + radius)
        val substeps = max(1, ceil(travel / (radius / 2f)).toInt())
        for (n in 0 until substeps) {
            walker.x += dx / substeps
            walker.z += dz / substeps
            resolveContacts(walker, world, radius)
        }
    }

    private const val MAX_TRAVEL = 100f

    /** Room for the resolver to push a walker that starts inside something. */
    private const val NEAR_MARGIN = 2f

    private fun gatherNear(walker: Walker, world: StoreWorld, reach: Float) {
        if (walker.near.size < world.solidCount) walker.near = IntArray(world.solidCount)
        val r = reach + NEAR_MARGIN
        val near = walker.near
        var count = 0
        for (i in 0 until world.solidCount) {
            if (walker.x + r > world.solidMinX(i) && walker.x - r < world.solidMaxX(i) &&
                walker.z + r > world.solidMinZ(i) && walker.z - r < world.solidMaxZ(i)
            ) {
                near[count++] = i
            }
        }
        walker.nearCount = count
    }

    /**
     * Pushes the body circle out of every overlap along the shortest way and
     * kills only the inward part of the velocity, so sliding survives. A few
     * passes, so wall-and-wall corners settle instead of jittering.
     */
    private fun resolveContacts(w: Walker, world: StoreWorld, r: Float) {
        for (pass in 0 until 4) {
            var corrected = false
            if (w.x < world.roomMinX + r) {
                w.x = world.roomMinX + r
                if (w.vx < 0f) w.vx = 0f
                corrected = true
            }
            if (w.x > world.roomMaxX - r) {
                w.x = world.roomMaxX - r
                if (w.vx > 0f) w.vx = 0f
                corrected = true
            }
            if (w.z < world.roomMinZ + r) {
                w.z = world.roomMinZ + r
                if (w.vz < 0f) w.vz = 0f
                corrected = true
            }
            if (w.z > world.roomMaxZ - r) {
                w.z = world.roomMaxZ - r
                if (w.vz > 0f) w.vz = 0f
                corrected = true
            }

            for (k in 0 until w.nearCount) {
                val i = w.near[k]
                val minX = world.solidMinX(i)
                val minZ = world.solidMinZ(i)
                val maxX = world.solidMaxX(i)
                val maxZ = world.solidMaxZ(i)
                val ox = w.x - min(max(w.x, minX), maxX)
                val oz = w.z - min(max(w.z, minZ), maxZ)
                val distanceSq = ox * ox + oz * oz
                if (distanceSq >= r * r) continue
                corrected = true

                var nx: Float
                var nz: Float
                var depth: Float
                if (distanceSq > 1e-12f) {
                    val distance = sqrt(distanceSq)
                    nx = ox / distance
                    nz = oz / distance
                    depth = r - distance
                } else {
                    // Centre inside: leave through the nearest face. Substeps
                    // should prevent it; this is the net.
                    nx = -1f
                    nz = 0f
                    depth = w.x - minX + r
                    if (maxX - w.x + r < depth) {
                        nx = 1f
                        depth = maxX - w.x + r
                    }
                    if (w.z - minZ + r < depth) {
                        nx = 0f
                        nz = -1f
                        depth = w.z - minZ + r
                    }
                    if (maxZ - w.z + r < depth) {
                        nx = 0f
                        nz = 1f
                        depth = maxZ - w.z + r
                    }
                }
                w.x += nx * depth
                w.z += nz * depth
                val inward = w.vx * nx + w.vz * nz
                if (inward < 0f) {
                    w.vx -= nx * inward
                    w.vz -= nz * inward
                }
            }
            if (!corrected) break
        }
    }
}
