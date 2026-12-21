package app.finlet.store3d

/**
 * Picks the internal resolution that holds the panel's frame time, from the
 * time between frames that were drawn back to back.
 *
 * That is the only figure worth having on these TVs. A fence says when the
 * display let go of the last buffer (two refreshes, whatever was drawn), and
 * Mali's timer queries answer 0.5 ms for a full frame. So it steps and looks:
 *
 *  - Too slow over a window of frames: one step down. If it and one more step
 *    are no faster, pixels are not the problem (another app, a screen recorder, a
 *    compositor that scales on the GPU), so they are taken back and none is
 *    tried for a while.
 *  - On time for long enough: one step up. If that turns out too slow, it comes
 *    down and that level is left alone for longer each time, because changing
 *    the surface size costs a frame or two of its own.
 */
internal class ResolutionController(
    /** Surface heights to choose from, largest first. */
    val levels: IntArray,
    startLevel: Int = 0,
    val frameNanos: Long = 16_666_667L,
) {
    var level: Int = startLevel.coerceIn(0, levels.size - 1)
        private set
    val height: Int get() = levels[level]

    private var frames = 0
    private var sum = 0L
    private var late = 0
    private var calm = 0
    private var settle = SETTLE_FRAMES
    private val banned = IntArray(levels.size)
    private val failures = IntArray(levels.size)

    /** A running mean of the frame time at each level, 0 where it hasn't been. */
    private val typical = FloatArray(levels.size)
    private var stepped = 0
    private var noLower = 0
    private var useless = 0

    /**
     * The time since the previous frame, when both were part of one movement.
     * Returns true when [level] changed. [mayRaise] is false while a hitch
     * would be noticed.
     */
    fun onFrame(intervalNanos: Long, mayRaise: Boolean = true): Boolean {
        for (i in banned.indices) if (banned[i] > 0) banned[i]--
        if (noLower > 0) noLower--
        if (settle > 0) {
            settle--
            return false
        }
        frames++
        // One long stall (a page of covers, a garbage collection) says nothing about the GPU.
        sum += minOf(intervalNanos, frameNanos * 4)
        if (intervalNanos > frameNanos * 3 / 2) {
            late++
            calm = 0
        } else {
            calm++
        }
        if (frames < WINDOW) return raise(mayRaise)

        val mean = sum.toFloat() / frames
        val slow = mean > frameNanos * SLOW || late > frames * LATE
        frames = 0
        sum = 0
        late = 0
        if (slow) calm = 0
        typical[level] = if (typical[level] == 0f) mean else typical[level] + (mean - typical[level]) * 0.3f
        if (!slow) {
            stepped = 0
            return raise(mayRaise)
        }
        calm = 0
        for (l in level + 1 until levels.size) if (typical[l] > 0f && typical[l] < typical[level] * HELPED) {
            // A smaller size is known to be faster.
            ban()
            stepped = 0
            return move(l)
        }
        val higher = noBetter()
        if (higher >= 0) {
            // Fewer pixels, no faster. One more step, in case vsync hid the gain, then back.
            if (stepped == 1 && level < levels.size - 1) {
                stepped = 2
                ban()
                return move(level + 1)
            }
            noLower = BAN_FRAMES shl useless.coerceAtMost(5)
            useless++
            stepped = 0
            banned[higher] = 0
            return move(higher)
        }
        if (noLower == 0 && level < levels.size - 1) {
            ban()
            stepped = 1
            return move(level + 1)
        }
        return raise(mayRaise)
    }

    /** One that goes on from here, for a new view: what it learned, and none of the frames it was counting. */
    fun resumed(): ResolutionController {
        val next = ResolutionController(levels, level, frameNanos)
        banned.copyInto(next.banned)
        failures.copyInto(next.failures)
        typical.copyInto(next.typical)
        next.noLower = noLower
        next.useless = useless
        return next
    }

    private fun ban() {
        banned[level] = BAN_FRAMES shl failures[level].coerceAtMost(5)
        failures[level]++
    }

    /** The largest level whose frames came about as fast as this one's, or -1 when being down here helps. */
    private fun noBetter(): Int {
        for (l in 0 until level) if (typical[l] > 0f && typical[level] > typical[l] * HELPED) return l
        return -1
    }

    private fun raise(mayRaise: Boolean): Boolean {
        if (!mayRaise || calm < CALM_FRAMES || level == 0 || banned[level - 1] > 0) return false
        return move(level - 1)
    }

    private fun move(to: Int): Boolean {
        level = to
        frames = 0
        sum = 0
        late = 0
        calm = 0
        settle = SETTLE_FRAMES
        return true
    }

    companion object {
        const val WINDOW: Int = 45
        const val SETTLE_FRAMES: Int = 20
        const val CALM_FRAMES: Int = 240
        const val BAN_FRAMES: Int = 1800
        private const val SLOW = 1.10f
        private const val LATE = 0.08f
        private const val HELPED = 0.92f

        /** Surface heights for a view this tall: never more than it, never under about two fifths of it. */
        fun ladder(viewHeight: Int): IntArray {
            val all = intArrayOf(1080, 900, 810, 720, 630, 540, 450, 360)
            val floor = kotlin.math.max(360, minOf(1080, viewHeight) * 4 / 10)
            val fit = all.filter { it <= viewHeight && it >= floor }
            return if (fit.isEmpty()) intArrayOf(viewHeight.coerceAtLeast(1)) else fit.toIntArray()
        }
    }
}
