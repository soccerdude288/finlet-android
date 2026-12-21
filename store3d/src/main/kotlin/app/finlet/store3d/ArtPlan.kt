package app.finlet.store3d

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Which covers to ask for, and which cases hold texture memory: the rules of
 * [ArtPipeline], without its threads and pictures. One thread.
 *
 * With the camera still it comes to rest: a cover is asked for only if it would
 * be given a slot when it comes, and a slot changes hands only to a case that
 * is clearly nearer.
 */
internal class ArtPlan(private val boxes: List<Box>, private val budget: TextureBudget) {
    /** What [tick] decided. */
    interface Work {
        /** Space to take a cover in, now. */
        val room: Boolean
        val open: Boolean

        /** Paint [box]'s own sleeve into [slot], which [evicted] (or -1) lost. */
        fun placeholder(box: Int, slot: Int, evicted: Int)

        fun ask(box: Int, width: Int)
    }

    private val n = boxes.size
    val base = ArtSlots(n, budget.baseSlots)
    val detail = ArtSlots(n, budget.detailSlots)
    private val distance = FloatArray(n)
    private val order = LongArray(n)

    /** What the box's small slot shows: 0 nothing, 1 its own sleeve, 2 its art. */
    private val shown = ByteArray(n)

    /** When art was asked for (ms), 0 when not. */
    private val asked = LongArray(n)

    /** The last one asked for was a large one. */
    private val large = BooleanArray(n)

    /** When art came back missing (ms), 0 when not. */
    private val failed = LongArray(n)

    /** The server has no large cover of this one: asking for it again brings the same. */
    private val onlySmall = BooleanArray(n)

    fun look(x: Float, z: Float, yaw: Float) {
        val fx = -sin(yaw); val fz = -cos(yaw)
        for (i in 0 until n) {
            val b = boxes[i]
            val dx = b.x - x; val dz = b.z - z
            var d = sqrt(dx * dx + dz * dz)
            // What is behind the camera, or facing away from it, can wait.
            if (dx * fx + dz * fz < -0.4f) d *= 1.6f
            if (dx * sin(b.yaw) + dz * cos(b.yaw) > 0f) d *= 1.8f
            distance[i] = d
            order[i] = ((d * 1000f).toLong() shl 20) or i.toLong()
        }
        order.sort()
    }

    fun tick(time: Long, work: Work, asks: Boolean) {
        var outstanding = 0
        for (i in 0 until n) if (asked[i] != 0L) {
            if (time - asked[i] > ASK_TIMEOUT) asked[i] = 0 else outstanding++
        }
        // What a case must be nearer than to get a large slot. No large slot changes hands here.
        val detailWithin = detail.within(distance)
        var painted = 0
        var k = 0
        while (k < n && work.open) {
            val box = (order[k] and 0xFFFFF).toInt()
            if (shown[box].toInt() == 0 && painted < PAINT_MAX && couldHold(box)) {
                try {
                    if (give(base, box) { slot, lost -> work.placeholder(box, slot, lost) }) shown[box] = 1
                } catch (e: RuntimeException) {
                    // Not again, or it would hold up every case behind it: this one keeps its plain colour.
                    shown[box] = 1
                }
                painted++
            }
            val wantsLarge = k < budget.detailSlots && distance[box] < DETAIL_RANGE && !onlySmall[box] &&
                detail.slot(box) < 0 && distance[box] < detailWithin
            val lacking = wantsLarge || (shown[box] < 2 && couldHold(box))
            if (asks && lacking && asked[box] == 0L && outstanding < ASK_MAX && work.room &&
                (failed[box] == 0L || time - failed[box] > RETRY)
            ) {
                asked[box] = time
                large[box] = wantsLarge
                outstanding++
                work.ask(box, if (wantsLarge) LARGE else SMALL)
            }
            if (painted >= PAINT_MAX && outstanding >= ASK_MAX) break
            k++
        }
    }

    /** A cover came, [width] pixels wide. [send] prints it into a slot; whatever it throws, the slot is nobody's news. */
    inline fun accept(box: Int, width: Int, send: (large: Boolean, slot: Int, evicted: Int) -> Unit) {
        asked[box] = 0
        failed[box] = 0
        if (width >= LARGE_ENOUGH) onlySmall[box] = false else if (large[box]) onlySmall[box] = true
        if (distance[box] < DETAIL_RANGE && width >= LARGE_ENOUGH) give(detail, box) { slot, lost -> send(true, slot, lost) }
        if (give(base, box) { slot, lost -> send(false, slot, lost) }) shown[box] = 2
    }

    /** There is no cover, or it could not be read. */
    fun missing(box: Int, time: Long) {
        asked[box] = 0
        failed[box] = time
    }

    /** It came when there was no room for it. */
    fun refused(box: Int) {
        asked[box] = 0
    }

    /** Everything on the GPU is gone. */
    fun clear() {
        base.clear()
        detail.clear()
        shown.fill(0)
        asked.fill(0)
    }

    /** A slot of [slots] for [box], filled by [send]. Should that fail, the slot goes back to whoever has their picture in it. */
    inline fun give(slots: ArtSlots, box: Int, send: (slot: Int, evicted: Int) -> Unit): Boolean {
        val held = slots.slot(box)
        val slot = slots.acquire(box, distance)
        if (slot < 0) return false
        val lost = slots.evicted
        var sent = false
        try {
            send(slot, lost)
            sent = true
        } finally {
            if (!sent && held < 0) slots.giveBack(box, slot, lost)
        }
        if (lost >= 0 && slots === base) shown[lost] = 0
        return true
    }

    private fun couldHold(box: Int): Boolean {
        if (base.slot(box) >= 0 || base.size < base.capacity) return true
        if (base.capacity == 0) return false
        // The capacity'th nearest decides; cheaper than asking every owner.
        val limit = (order[minOf(base.capacity, n) - 1] shr 20) / 1000f
        return distance[box] * ArtSlots.KEEP_MARGIN < limit
    }

    companion object {
        const val ASK_MAX = 8
        const val ASK_TIMEOUT = 20_000L
        const val RETRY = 60_000L
        const val DETAIL_RANGE = 4.5f
        const val PAINT_MAX = 12

        /** The widths asked for. */
        const val LARGE = 256
        const val SMALL = 128

        /** A cover narrower than this has nothing to show in a large slot. */
        const val LARGE_ENOUGH = 200
    }
}

/** A few buffers of one size, going round between the encoder and the GL thread. */
internal class UploadPool(count: Int, large: Boolean, bytes: Int) {
    private val free = java.util.concurrent.ArrayBlockingQueue<Upload>(count)

    init {
        repeat(count) { free.add(Upload(large, bytes)) }
    }

    /** Waits for a buffer and hands it to [fill], which passes it on. One it throws over comes back. */
    inline fun lend(fill: (Upload) -> Unit) {
        val u = free.take()
        var away = false
        try {
            fill(u)
            away = true
        } finally {
            if (!away) giveBack(u)
        }
    }

    fun giveBack(u: Upload) {
        u.data.clear()
        free.offer(u)
    }

    val left: Int get() = free.size
}
