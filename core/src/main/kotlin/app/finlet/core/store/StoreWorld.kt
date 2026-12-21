package app.finlet.core.store

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A [StoreLayout] flattened for the per-frame code: plain float arrays and a
 * coarse grid over the boxes, so walking and picking allocate nothing and look
 * only at what is near. Immutable; safe to share between threads.
 */
class StoreWorld(val layout: StoreLayout) {
    val roomMinX = layout.roomBounds.min.x
    val roomMinZ = layout.roomBounds.min.z
    val roomMaxX = layout.roomBounds.max.x
    val roomMaxZ = layout.roomBounds.max.z

    /** How many solids can block a body; index [solidMinX] and friends with it. */
    val solidCount: Int

    /** minX, minZ, maxX, maxZ per solid. */
    private val solids: FloatArray

    val slotCount: Int = layout.slots.size
    private val slotCenters = FloatArray(slotCount * 3)
    private val slotHalf = FloatArray(slotCount * 3)
    private val slotFacing = FloatArray(slotCount * 2)
    private val indexById = HashMap<String, Int>(slotCount * 2)

    private val cellsX: Int
    private val cellsZ: Int
    private val cellStart: IntArray
    private val cellSlots: IntArray

    init {
        // Only boxes between the floor and the eye block: overhead signage
        // and floor slabs walk through.
        val blocking = layout.colliders.filter { it.max.y > 0f && it.min.y < StoreWalkParams.EYE_HEIGHT }
        solidCount = blocking.size
        solids = FloatArray(solidCount * 4)
        blocking.forEachIndexed { i, b ->
            solids[i * 4] = b.min.x
            solids[i * 4 + 1] = b.min.z
            solids[i * 4 + 2] = b.max.x
            solids[i * 4 + 3] = b.max.z
        }

        layout.slots.forEachIndexed { i, s ->
            val c = s.frame.center
            val half = s.frame.size * 0.5f
            slotCenters[i * 3] = c.x
            slotCenters[i * 3 + 1] = c.y
            slotCenters[i * 3 + 2] = c.z
            slotHalf[i * 3] = half.x
            slotHalf[i * 3 + 1] = half.y
            slotHalf[i * 3 + 2] = half.z
            slotFacing[i * 2] = s.facing.x
            slotFacing[i * 2 + 1] = s.facing.z
            if (s.itemId !in indexById) indexById[s.itemId] = i
        }

        cellsX = max(1, ceil((roomMaxX - roomMinX) / CELL).toInt())
        cellsZ = max(1, ceil((roomMaxZ - roomMinZ) / CELL).toInt())
        cellStart = IntArray(cellsX * cellsZ + 1)
        val cellOf = IntArray(slotCount) { i -> cellZ(slotZ(i)) * cellsX + cellX(slotX(i)) }
        for (c in cellOf) cellStart[c + 1]++
        for (c in 0 until cellsX * cellsZ) cellStart[c + 1] += cellStart[c]
        val fill = cellStart.copyOf()
        cellSlots = IntArray(slotCount)
        for (i in 0 until slotCount) cellSlots[fill[cellOf[i]]++] = i
    }

    fun slotIndex(itemId: String): Int = indexById[itemId] ?: -1
    fun slotX(i: Int) = slotCenters[i * 3]
    fun slotY(i: Int) = slotCenters[i * 3 + 1]
    fun slotZ(i: Int) = slotCenters[i * 3 + 2]
    fun slotHalfX(i: Int) = slotHalf[i * 3]
    fun slotHalfY(i: Int) = slotHalf[i * 3 + 1]
    fun slotHalfZ(i: Int) = slotHalf[i * 3 + 2]
    fun facingX(i: Int) = slotFacing[i * 2]
    fun facingZ(i: Int) = slotFacing[i * 2 + 1]

    fun solidMinX(i: Int) = solids[i * 4]
    fun solidMinZ(i: Int) = solids[i * 4 + 1]
    fun solidMaxX(i: Int) = solids[i * 4 + 2]
    fun solidMaxZ(i: Int) = solids[i * 4 + 3]

    internal fun cellX(x: Float): Int = floor((x - roomMinX) / CELL).toInt().coerceIn(0, cellsX - 1)
    internal fun cellZ(z: Float): Int = floor((z - roomMinZ) / CELL).toInt().coerceIn(0, cellsZ - 1)

    /** Calls [visit] for every slot in the grid cells within [range] of the point. */
    internal inline fun forEachSlotNear(x: Float, z: Float, range: Float, visit: (Int) -> Unit) {
        val x0 = cellX(x - range)
        val x1 = cellX(x + range)
        val z0 = cellZ(z - range)
        val z1 = cellZ(z + range)
        for (cz in z0..z1) {
            for (cx in x0..x1) {
                val c = cellIndex(cx, cz)
                for (k in cellBegin(c) until cellBegin(c + 1)) visit(cellSlot(k))
            }
        }
    }

    internal fun cellIndex(cx: Int, cz: Int) = cz * cellsX + cx
    internal fun cellBegin(c: Int) = cellStart[c]
    internal fun cellSlot(k: Int) = cellSlots[k]

    /** Changes whenever a box moves: tells a saved pose from another layout's. */
    val layoutKey: ULong by lazy {
        val values = ArrayList<ULong>(slotCenters.size + 2)
        values.add(roomMaxX.toRawBits().toUInt().toULong())
        values.add(roomMaxZ.toRawBits().toUInt().toULong())
        for (c in slotCenters) values.add(c.toRawBits().toUInt().toULong())
        StableHash.combine(values)
    }

    /**
     * Slot indices nearest first, boxes behind [yaw] counted as twice as far:
     * the order to fetch art in. Allocates; call it when the viewer has moved,
     * not every frame.
     */
    fun artOrder(x: Float, z: Float, yaw: Float): List<Int> {
        val fx = -sin(yaw)
        val fz = -cos(yaw)
        val score = FloatArray(slotCount) { i ->
            val dx = slotX(i) - x
            val dz = slotZ(i) - z
            val d = sqrt(dx * dx + dz * dz)
            if (dx * fx + dz * fz < 0f) d * 2 else d
        }
        return (0 until slotCount).sortedBy { score[it] }
    }

    /** True when a body of [radius] standing at the point touches nothing. */
    fun isClear(x: Float, z: Float, radius: Float): Boolean {
        if (x < roomMinX + radius || x > roomMaxX - radius) return false
        if (z < roomMinZ + radius || z > roomMaxZ - radius) return false
        for (i in 0 until solidCount) {
            val dx = x - min(max(x, solidMinX(i)), solidMaxX(i))
            val dz = z - min(max(z, solidMinZ(i)), solidMaxZ(i))
            if (dx * dx + dz * dz < radius * radius) return false
        }
        return true
    }

    /**
     * True when a straight walk between two points keeps [radius] from every
     * solid and wall. Solids are grown by a square of that radius, which is a
     * little stricter than a circle at corners.
     */
    fun isSegmentClear(ax: Float, az: Float, bx: Float, bz: Float, radius: Float): Boolean {
        if (min(ax, bx) < roomMinX + radius || max(ax, bx) > roomMaxX - radius) return false
        if (min(az, bz) < roomMinZ + radius || max(az, bz) > roomMaxZ - radius) return false
        for (i in 0 until solidCount) {
            if (segmentHits(
                    ax, az, bx, bz,
                    solidMinX(i) - radius, solidMinZ(i) - radius,
                    solidMaxX(i) + radius, solidMaxZ(i) + radius,
                )
            ) {
                return false
            }
        }
        return true
    }

    private fun segmentHits(
        ax: Float, az: Float, bx: Float, bz: Float,
        minX: Float, minZ: Float, maxX: Float, maxZ: Float,
    ): Boolean {
        var t0 = 0f
        var t1 = 1f
        val dx = bx - ax
        if (abs(dx) < 1e-6f) {
            if (ax <= minX || ax >= maxX) return false
        } else {
            var a = (minX - ax) / dx
            var b = (maxX - ax) / dx
            if (a > b) { val s = a; a = b; b = s }
            t0 = max(t0, a)
            t1 = min(t1, b)
            if (t0 >= t1) return false
        }
        val dz = bz - az
        if (abs(dz) < 1e-6f) {
            if (az <= minZ || az >= maxZ) return false
        } else {
            var a = (minZ - az) / dz
            var b = (maxZ - az) / dz
            if (a > b) { val s = a; a = b; b = s }
            t0 = max(t0, a)
            t1 = min(t1, b)
            if (t0 >= t1) return false
        }
        return true
    }

    private companion object {
        const val CELL = 2f
    }
}
