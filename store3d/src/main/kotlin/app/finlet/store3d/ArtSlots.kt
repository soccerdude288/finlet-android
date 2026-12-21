package app.finlet.store3d

/** Where the texture memory goes. Sizes are exact: ETC is 8 bytes per 4x4 block. */
internal class TextureBudget(boxCount: Int, maxLayers: Int, budgetBytes: Int) {
    /** Cases that can hold a small cover at once: all of them, unless the budget says otherwise. */
    val baseSlots: Int
    /** Cases that can hold a large cover, the nearest ones. */
    val detailSlots: Int
    val basePerPage: Int = minOf(BASE_PAGE, maxLayers)
    val detailPerPage: Int = minOf(DETAIL_PAGE, maxLayers)

    init {
        val detailWanted = minOf(DETAIL_MAX, boxCount)
        val detailAffordable = (budgetBytes / 3) / bytes(DETAIL)
        detailSlots = minOf(detailWanted, detailAffordable).coerceAtLeast(0)
        val left = budgetBytes - detailSlots * bytes(DETAIL)
        baseSlots = minOf(boxCount, left / bytes(BASE)).coerceAtLeast(0)
    }

    val totalBytes: Int get() = baseSlots * bytes(BASE) + detailSlots * bytes(DETAIL)

    companion object {
        const val BASE_PAGE = 64
        const val DETAIL_PAGE = 24
        const val DETAIL_MAX = 96
        val BASE = JacketSize(width = 144, height = 192, spine = 16)
        val DETAIL = JacketSize(width = 288, height = 384, spine = 32)

        fun bytes(size: JacketSize): Int {
            var sum = 0
            for (l in 0 until size.levels) sum += Etc1.sizeOf(size.width shr l, size.height shr l)
            return sum
        }
    }
}

/** One jacket image: a spine strip on the left, the cover on the rest. */
internal class JacketSize(val width: Int, val height: Int, val spine: Int) {
    val front: Int get() = width - spine
    /** Down to the level where the short side is about 4 texels. */
    val levels: Int = run {
        var n = 1
        while (minOf(width, height) shr n >= 4) n++
        n
    }
}

/**
 * Which box owns which texture slot. The nearest boxes win: a full table gives
 * up its farthest owner, and only to a box that is clearly nearer, so two boxes
 * at about the same distance don't take turns.
 */
internal class ArtSlots(private val boxCount: Int, val capacity: Int) {
    private val slotOf = IntArray(boxCount) { -1 }
    private val boxOf = IntArray(capacity) { -1 }
    private var used = 0

    fun slot(box: Int): Int = slotOf[box]

    fun owner(slot: Int): Int = boxOf[slot]

    val size: Int get() = used

    /**
     * A slot for [box], or -1 when everything resident is nearer. [distance]
     * is read for owners when one has to go. The evicted box, if any, is in
     * [evicted].
     */
    fun acquire(box: Int, distance: FloatArray): Int {
        evicted = -1
        val held = slotOf[box]
        if (held >= 0) return held
        if (capacity == 0) return -1
        if (used < capacity) {
            // Slots are only freed by eviction or clear(), so they fill in order.
            val s = used++
            take(s, box)
            return s
        }
        var worst = -1
        var worstDistance = distance[box] * KEEP_MARGIN
        for (s in 0 until capacity) {
            val d = distance[boxOf[s]]
            if (d > worstDistance) {
                worstDistance = d
                worst = s
            }
        }
        if (worst < 0) return -1
        evicted = boxOf[worst]
        slotOf[evicted] = -1
        take(worst, box)
        return worst
    }

    var evicted: Int = -1
        private set

    /** How near a case without a slot must be for [acquire] to give it one. */
    fun within(distance: FloatArray): Float {
        if (used < capacity) return Float.MAX_VALUE
        var worst = 0f
        for (s in 0 until capacity) worst = maxOf(worst, distance[boxOf[s]])
        return worst / KEEP_MARGIN
    }

    /** Undoes an [acquire] whose picture never came: [lost] still has its own in the slot. */
    fun giveBack(box: Int, slot: Int, lost: Int) {
        if (boxOf[slot] != box) return
        slotOf[box] = -1
        if (lost >= 0) {
            take(slot, lost)
        } else if (slot == used - 1) {
            boxOf[slot] = -1
            used--
        } else {
            // Not the newest: it stays this box's, which will be sent again.
            slotOf[box] = slot
        }
    }

    private fun take(slot: Int, box: Int) {
        slotOf[box] = slot
        boxOf[slot] = box
    }

    fun clear() {
        slotOf.fill(-1)
        boxOf.fill(-1)
        used = 0
    }

    companion object {
        const val KEEP_MARGIN = 1.15f
    }
}
