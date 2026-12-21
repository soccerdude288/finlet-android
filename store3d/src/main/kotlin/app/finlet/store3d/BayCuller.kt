package app.finlet.store3d

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Decides which bays a frame draws, and in what order (nearest first, so the
 * depth test rejects what is behind). No allocation after construction.
 *
 * A bay's woodwork is drawn when its bounds meet the frustum. Its cases are
 * drawn only when the camera is also in front of the bay's face and within
 * [boxRange]: from behind a gondola its cases can never be seen.
 */
internal class BayCuller(capacity: Int, private val boxRange: Float) {
    private val bounds = FloatArray(capacity * 6)
    private val faces = FloatArray(capacity * 4) // face x, z, normal x, z
    private val hasFace = BooleanArray(capacity)
    private val distance = FloatArray(capacity)
    private val order = IntArray(capacity)
    private val frustum = Frustum()
    var count: Int = 0
        private set

    /** Visible bays, nearest first. */
    val visible: IntArray = IntArray(capacity)
    var visibleCount: Int = 0
        private set
    private val boxesVisible = BooleanArray(capacity)

    fun add(minX: Float, minY: Float, minZ: Float, maxX: Float, maxY: Float, maxZ: Float): Int {
        val i = count++
        val o = i * 6
        bounds[o] = minX; bounds[o + 1] = minY; bounds[o + 2] = minZ
        bounds[o + 3] = maxX; bounds[o + 4] = maxY; bounds[o + 5] = maxZ
        order[i] = i
        return i
    }

    fun reset(i: Int, minX: Float, minY: Float, minZ: Float, maxX: Float, maxY: Float, maxZ: Float) {
        val o = i * 6
        bounds[o] = minX; bounds[o + 1] = minY; bounds[o + 2] = minZ
        bounds[o + 3] = maxX; bounds[o + 4] = maxY; bounds[o + 5] = maxZ
    }

    /** Cases on bay [i] can only be seen from in front of this vertical plane. */
    fun setFace(i: Int, x: Float, z: Float, yaw: Float) {
        faces[i * 4] = x; faces[i * 4 + 1] = z
        faces[i * 4 + 2] = sin(yaw); faces[i * 4 + 3] = cos(yaw)
        hasFace[i] = true
    }

    /** Grows bay [i] to hold a box. */
    fun include(i: Int, minX: Float, minY: Float, minZ: Float, maxX: Float, maxY: Float, maxZ: Float) {
        val o = i * 6
        bounds[o] = min(bounds[o], minX); bounds[o + 1] = min(bounds[o + 1], minY)
        bounds[o + 2] = min(bounds[o + 2], minZ)
        bounds[o + 3] = max(bounds[o + 3], maxX); bounds[o + 4] = max(bounds[o + 4], maxY)
        bounds[o + 5] = max(bounds[o + 5], maxZ)
    }

    fun drawsBoxes(i: Int): Boolean = boxesVisible[i]

    fun distanceTo(i: Int): Float = distance[i]

    fun cull(viewProjection: FloatArray, ex: Float, ey: Float, ez: Float) {
        frustum.set(viewProjection)
        for (i in 0 until count) {
            val o = i * 6
            val dx = max(0f, max(bounds[o] - ex, ex - bounds[o + 3]))
            val dy = max(0f, max(bounds[o + 1] - ey, ey - bounds[o + 4]))
            val dz = max(0f, max(bounds[o + 2] - ez, ez - bounds[o + 5]))
            distance[i] = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
        }
        // Insertion sort: from one frame to the next the order barely changes.
        for (i in 1 until count) {
            val bay = order[i]
            val d = distance[bay]
            var j = i - 1
            while (j >= 0 && distance[order[j]] > d) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = bay
        }
        visibleCount = 0
        for (k in 0 until count) {
            val i = order[k]
            val o = i * 6
            if (!frustum.mayIntersect(
                    bounds[o], bounds[o + 1], bounds[o + 2], bounds[o + 3], bounds[o + 4], bounds[o + 5],
                )
            ) continue
            visible[visibleCount++] = i
            val f = i * 4
            val inFront = !hasFace[i] ||
                (ex - faces[f]) * faces[f + 2] + (ez - faces[f + 1]) * faces[f + 3] > 0f
            boxesVisible[i] = inFront && distance[i] <= boxRange
        }
    }
}
