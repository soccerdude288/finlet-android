package app.finlet.core.store

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/** An arrow on the remote. */
enum class StoreKey { UP, DOWN, LEFT, RIGHT }

/**
 * Box-to-box movement along the shelves. Boxes that face the same way in the
 * same plane with no long gap form a run, and arrows stay inside it: Left and
 * Right cross bays (and section borders) column by column, Up and Down cross
 * rows. Directions are the viewer's.
 */
class ShelfMap(private val world: StoreWorld) {
    private val runOf = IntArray(world.slotCount)
    private val alongRun = FloatArray(world.slotCount)
    private val runs: List<IntArray>

    init {
        val built = ArrayList<IntArray>()
        val faces = (0 until world.slotCount).groupBy { facingIndex(it) }
        for (face in 0 until 4) {
            val slots = faces[face] ?: continue
            for (i in slots) alongRun[i] = rightCoordinate(i)
            val byPlane = slots.sortedWith(compareBy({ plane(it) }, { it }))
            splitWhere(byPlane) { a, b -> plane(b) - plane(a) > PLANE_TOLERANCE }.forEach { wall ->
                val ordered = wall.sortedWith(compareBy({ alongRun[it] }, { world.slotY(it) }, { it }))
                splitWhere(ordered) { a, b -> alongRun[b] - alongRun[a] > RUN_GAP }.forEach { run ->
                    for (i in run) runOf[i] = built.size
                    built.add(run.toIntArray())
                }
            }
        }
        runs = built
    }

    val runCount: Int get() = runs.size
    fun run(slot: Int): Int = runOf[slot]

    /** How far along its run a box is, growing to the viewer's right. */
    fun along(slot: Int): Float = alongRun[slot]

    /**
     * The next box that way, or -1 at the run's edge. [rowY] and [column] are
     * where the viewer was heading: passing a half-empty bay can bump the
     * selection to another row, and the next column puts it back.
     */
    fun neighbor(
        slot: Int,
        key: StoreKey,
        rowY: Float = world.slotY(slot),
        column: Float = alongRun[slot],
    ): Int {
        val run = runs[runOf[slot]]
        var best = -1
        var bestScore = Float.MAX_VALUE
        for (i in run) {
            val score = when (key) {
                StoreKey.LEFT, StoreKey.RIGHT -> {
                    val d = alongRun[i] - alongRun[slot]
                    val step = if (key == StoreKey.RIGHT) d else -d
                    if (step < MIN_STEP) continue
                    // The nearest column first; the row only decides within it.
                    step * COLUMN_WEIGHT + abs(world.slotY(i) - rowY)
                }
                StoreKey.UP, StoreKey.DOWN -> {
                    val d = world.slotY(i) - world.slotY(slot)
                    val step = if (key == StoreKey.UP) d else -d
                    val drift = abs(alongRun[i] - column)
                    if (step < MIN_STEP || drift > ROW_REACH) continue
                    step + drift * 2
                }
            }
            if (score < bestScore) {
                best = i
                bestScore = score
            }
        }
        return best
    }

    private fun facingIndex(i: Int): Int = when {
        world.facingZ(i) > 0.5f -> 0
        world.facingZ(i) < -0.5f -> 1
        world.facingX(i) > 0.5f -> 2
        else -> 3
    }

    private fun plane(i: Int): Float =
        world.slotX(i) * world.facingX(i) + world.slotZ(i) * world.facingZ(i)

    /** The viewer looks along -facing, so right is (facing.z, -facing.x). */
    private fun rightCoordinate(i: Int): Float =
        world.slotX(i) * world.facingZ(i) - world.slotZ(i) * world.facingX(i)

    private inline fun splitWhere(list: List<Int>, gap: (Int, Int) -> Boolean): List<List<Int>> {
        val out = ArrayList<MutableList<Int>>()
        for ((n, i) in list.withIndex()) {
            if (n == 0 || gap(list[n - 1], i)) out.add(ArrayList())
            out.last().add(i)
        }
        return out
    }

    companion object {
        /** The cart stands 5 cm proud of the New Releases bays beside it. */
        private const val PLANE_TOLERANCE = 0.1f

        /** A bay holding a single box leaves 2.1 m to the next; more is a break. */
        private const val RUN_GAP = 2.4f
        private const val MIN_STEP = 0.05f
        private const val ROW_REACH = 0.75f
        private const val COLUMN_WEIGHT = 20f

        /** Yaw that points a level gaze along the given floor direction. */
        fun yawToward(dx: Float, dz: Float): Float = atan2(-dx, -dz)

        /** Pitch that centres a point [dy] above the eye at [flat] metres. */
        fun pitchToward(dy: Float, flat: Float): Float = atan2(dy, flat)

        internal fun flat(dx: Float, dz: Float): Float = sqrt(dx * dx + dz * dz)
    }
}
