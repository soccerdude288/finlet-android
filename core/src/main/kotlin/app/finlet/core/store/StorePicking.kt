package app.finlet.core.store

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Which box is being looked at. [rayHit], [gazePick], [fanColumn] and
 * [fanChoice] are ports of the Swift functions; [focus] is the D-pad store's
 * own pick, run every frame, and allocates nothing.
 */
object StorePicking {
    /** "The ray misses." Distances are never negative otherwise. */
    const val MISS = -1f
    private const val ULP_OF_ONE = 1.1920929e-7f
    private const val DEGREES = (180 / Math.PI).toFloat()

    /**
     * Distance along the direction (any length) where the ray meets the box
     * given by centre and half size; [MISS] when it misses or the box is
     * behind. An origin inside the box hits at 0.
     */
    fun rayHit(
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        cx: Float, cy: Float, cz: Float,
        hx: Float, hy: Float, hz: Float,
    ): Float {
        val lengthSquared = dx * dx + dy * dy + dz * dz
        if (!(lengthSquared > 0f)) return MISS
        val inv = sqrt(lengthSquared)
        var tMin = Float.NEGATIVE_INFINITY
        var tMax = Float.POSITIVE_INFINITY
        for (axis in 0 until 3) {
            val o: Float
            val d: Float
            val lo: Float
            val hi: Float
            when (axis) {
                0 -> { o = ox; d = dx / inv; lo = cx - hx; hi = cx + hx }
                1 -> { o = oy; d = dy / inv; lo = cy - hy; hi = cy + hy }
                else -> { o = oz; d = dz / inv; lo = cz - hz; hi = cz + hz }
            }
            if (abs(d) < ULP_OF_ONE) {
                // Parallel: only passes if the origin is between the planes.
                if (o < lo || o > hi) return MISS
            } else {
                var t0 = (lo - o) / d
                var t1 = (hi - o) / d
                if (t0 > t1) { val s = t0; t0 = t1; t1 = s }
                tMin = max(tMin, t0)
                tMax = min(tMax, t1)
                if (tMin > tMax) return MISS
            }
        }
        if (tMax < 0f) return MISS
        return max(tMin, 0f)
    }

    fun rayHit(origin: Vec3, direction: Vec3, box: Box3): Float {
        val c = box.center
        val h = box.size * 0.5f
        return rayHit(
            origin.x, origin.y, origin.z, direction.x, direction.y, direction.z,
            c.x, c.y, c.z, h.x, h.y, h.z,
        )
    }

    /**
     * Slot index under the gaze, or -1. The nearest box the ray pierces within
     * [range] always wins; only when it pierces none does the smallest miss
     * within [coneDegrees] count. Both range checks are inclusive.
     */
    fun gazePick(
        world: StoreWorld,
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        range: Float = StoreWalkParams.PICK_RANGE,
        coneDegrees: Float = StoreWalkParams.PICK_CONE_DEGREES,
    ): Int {
        val length = sqrt(dx * dx + dy * dy + dz * dz)
        if (!(length > 0f)) return -1
        val nx = dx / length
        val ny = dy / length
        val nz = dz / length

        var best = -1
        var bestDistance = 0f
        // A box's near face can be in range while its centre's cell is not.
        world.forEachSlotNear(ox, oz, range + 1f) { i ->
            val t = rayHit(
                ox, oy, oz, nx, ny, nz,
                world.slotX(i), world.slotY(i), world.slotZ(i),
                world.slotHalfX(i), world.slotHalfY(i), world.slotHalfZ(i),
            )
            if (t != MISS && t <= range && (best < 0 || t < bestDistance || (t == bestDistance && i < best))) {
                best = i
                bestDistance = t
            }
        }
        if (best >= 0) return best

        var bestAngle = 0f
        world.forEachSlotNear(ox, oz, range) { i ->
            val tx = world.slotX(i) - ox
            val ty = world.slotY(i) - oy
            val tz = world.slotZ(i) - oz
            val distance = sqrt(tx * tx + ty * ty + tz * tz)
            val along = tx * nx + ty * ny + tz * nz
            if (distance > 0f && distance <= range && along > 0f) {
                val angle = acos((along / distance).coerceIn(-1f, 1f)) * DEGREES
                if (angle <= coneDegrees) {
                    val better = best < 0 || angle < bestAngle ||
                        (angle == bestAngle && (distance < bestDistance || (distance == bestDistance && i < best)))
                    if (better) {
                        best = i
                        bestAngle = angle
                        bestDistance = distance
                    }
                }
            }
        }
        return best
    }

    /** A box within the horizontal aim cone, at any height. */
    data class FanCandidate(val itemId: String, val pitch: Float, val distance: Float)

    /** Every slot in the faced column, bottom shelf first. Allocates; not for every frame. */
    fun fanColumn(
        layout: StoreLayout,
        origin: Vec3,
        yaw: Float,
        range: Float = StoreWalkParams.PICK_RANGE,
        coneDegrees: Float = StoreWalkParams.PICK_CONE_DEGREES,
    ): List<FanCandidate> {
        val fx = -sin(yaw)
        val fz = -cos(yaw)
        val out = ArrayList<FanCandidate>()
        for (slot in layout.slots) {
            val to = slot.frame.center - origin
            val flat = sqrt(to.x * to.x + to.z * to.z)
            if (flat <= 0.001f) continue
            val distance = to.length
            if (distance > range) continue
            val along = to.x * fx + to.z * fz
            if (along <= 0f) continue
            val angle = acos((along / flat).coerceIn(-1f, 1f)) * DEGREES
            if (angle > coneDegrees) continue
            out.add(FanCandidate(slot.itemId, atan2(to.y, flat), distance))
        }
        out.sortWith(compareBy<FanCandidate> { it.pitch }.thenBy { it.distance })
        return out
    }

    /** The candidate nearest [currentPitch], shifted by [rowBias] and clamped. */
    fun fanChoice(candidates: List<FanCandidate>, currentPitch: Float, rowBias: Int): FanCandidate? {
        if (candidates.isEmpty()) return null
        var nearest = 0
        var bestDelta = Float.MAX_VALUE
        candidates.forEachIndexed { i, c ->
            val delta = abs(c.pitch - currentPitch)
            if (delta < bestDelta) {
                bestDelta = delta
                nearest = i
            }
        }
        return candidates[(nearest + rowBias).coerceIn(0, candidates.size - 1)]
    }

    // The D-pad store's pick

    /** Half-angle of the "in front of you" wedge. Wide: a D-pad cannot aim finely. */
    private const val FOCUS_COS = 0.82f // 35 degrees
    private const val FOCUS_CLOSE = 0.5f
    private const val FOCUS_VERTICAL_WEIGHT = 0.4f
    private const val FOCUS_DEPTH_WEIGHT = 0.25f
    private const val FOCUS_KEEP = 0.82f

    /**
     * The box in front of a level gaze, or -1: in range, facing the viewer, in
     * a 35° wedge (wider close up), with a clear straight walk to where [browseDistance] would
     * stand. Lowest score wins: how far it is off the gaze line, then height,
     * then depth. [previous] keeps its place until something is clearly
     * better, so the highlight does not flicker between two boxes.
     */
    fun focus(
        world: StoreWorld,
        x: Float,
        z: Float,
        yaw: Float,
        previous: Int,
        browseDistance: Float,
        range: Float = StoreWalkParams.PICK_RANGE,
    ): Int {
        val fx = -sin(yaw)
        val fz = -cos(yaw)
        val eye = StoreWalkParams.EYE_HEIGHT
        // A blocked best candidate is rare (a shelf end between); then look
        // for the next one, a bounded number of times.
        var floor = -1f
        var floorIndex = -1
        for (attempt in 0 until 4) {
            var best = -1
            var bestScore = 0f
            world.forEachSlotNear(x, z, range) { i ->
                val tx = world.slotX(i) - x
                val tz = world.slotZ(i) - z
                val flat = sqrt(tx * tx + tz * tz)
                if (flat > 0.05f && flat <= range) {
                    val along = tx * fx + tz * fz
                    // Facing the viewer: the cover's normal points back at us.
                    val toward = -(tx * world.facingX(i) + tz * world.facingZ(i))
                    val lateral = abs(tx * fz - tz * fx)
                    // Close up, the wedge is narrower than the gap between
                    // two boxes; there, anything nearly ahead counts.
                    val ahead = along > flat * FOCUS_COS || (along > 0.15f && lateral < FOCUS_CLOSE)
                    if (ahead && toward > flat * 0.2f) {
                        val vertical = abs(world.slotY(i) - eye)
                        var score = lateral + vertical * FOCUS_VERTICAL_WEIGHT + flat * FOCUS_DEPTH_WEIGHT
                        if (i == previous) score *= FOCUS_KEEP
                        val past = score > floor || (score == floor && i > floorIndex)
                        if (past && (best < 0 || score < bestScore || (score == bestScore && i < best))) {
                            best = i
                            bestScore = score
                        }
                    }
                }
            }
            if (best < 0) return -1
            val standX = world.slotX(best) + world.facingX(best) * browseDistance
            val standZ = world.slotZ(best) + world.facingZ(best) * browseDistance
            if (world.isSegmentClear(x, z, standX, standZ, FOCUS_CLEARANCE)) return best
            floor = bestScore
            floorIndex = best
        }
        return -1
    }

    private const val FOCUS_CLEARANCE = 0.15f
}
