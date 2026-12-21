package app.finlet.store3d

import android.graphics.Bitmap
import android.os.Process
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** One encoded jacket on its way to a texture layer. */
internal class Upload(val detail: Boolean, bytes: Int) {
    val data: ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
    var epoch = 0
    var box = -1
    var slot = -1
    /** The box that lost this slot, or -1. */
    var evicted = -1
}

/**
 * Turns bitmaps into compressed jackets on one background thread and decides
 * who gets texture memory. The GL thread only takes finished [Upload]s.
 *
 * Nothing here can grow without bound: a full queue refuses art (and asks for
 * it again later), and a paused GL thread stops the encoder, because it runs
 * out of buffers.
 */
internal class ArtPipeline(
    private val scene: StoreScene,
    private val budget: TextureBudget,
    /** Where the camera starts: x, z, yaw. */
    start: FloatArray,
    /** Ask the host for a cover (any thread). */
    private val want: ((box: Int, width: Int) -> Unit)?,
    private val ready: () -> Unit,
) {
    private val n = scene.boxes.size
    private val executor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND + Process.THREAD_PRIORITY_LESS_FAVORABLE)
            r.run()
        }, "store-art")
    }
    private val plan = ArtPlan(scene.boxes, budget)
    private val painter = JacketPainter()
    private val etc = Etc1.Work()
    private val big = IntArray(TextureBudget.DETAIL.width * TextureBudget.DETAIL.height)
    private val small = IntArray(TextureBudget.BASE.width * TextureBudget.BASE.height)
    private val mip = IntArray(big.size)
    private val baseFree = UploadPool(12, false, TextureBudget.bytes(TextureBudget.BASE))
    private val detailFree = UploadPool(4, true, TextureBudget.bytes(TextureBudget.DETAIL))
    private val done = ConcurrentLinkedQueue<Upload>()
    private val waiting = AtomicInteger()

    /** The GL context uploads are for. The art thread's. */
    private var epoch = 0
    @Volatile private var closed = false
    @Volatile private var moved = true
    private val pose = start.copyOf(3)

    init {
        executor.scheduleWithFixedDelay({ guarded { tick() } }, 0, 120, TimeUnit.MILLISECONDS)
    }

    private inline fun guarded(block: () -> Unit) {
        if (closed) return
        try {
            block()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: OutOfMemoryError) {
            // A cover lost; the case keeps its placeholder.
        } catch (e: RuntimeException) {
            // Thrown on, it would end the clock this runs by, and every later cover with it.
            Log.w(TAG, "covers", e)
        }
    }

    private fun submit(block: () -> Unit): Boolean = try {
        executor.execute { guarded(block) }
        true
    } catch (e: RejectedExecutionException) {
        false
    }

    // Any thread

    /** Where the camera is, for nearest-first. */
    fun look(x: Float, z: Float, yaw: Float) {
        synchronized(pose) {
            val dx = x - pose[0]; val dz = z - pose[1]
            if (dx * dx + dz * dz < 0.09f && kotlin.math.abs(yaw - pose[2]) < 0.15f) return
            pose[0] = x; pose[1] = z; pose[2] = yaw
        }
        moved = true
    }

    /** A new GL context: everything uploaded so far is gone. */
    fun contextLost(newEpoch: Int) {
        submit {
            // Here, and not at once: a cover half encoded was for a slot this is about to take away.
            epoch = newEpoch
            plan.clear()
            moved = true
        }
    }

    fun deliver(box: Int, art: Bitmap?): Boolean {
        if (box !in 0 until n || closed) return false
        if (art == null) return submit { plan.missing(box, now()) }
        if (waiting.incrementAndGet() > QUEUE) {
            waiting.decrementAndGet()
            submit { plan.refused(box) }
            return false
        }
        return submit {
            try {
                accept(box, art)
            } finally {
                waiting.decrementAndGet()
            }
        }
    }

    /** Paints both sides of a held case at full size and hands them over. */
    fun paintHeld(box: Int, front: Bitmap?, back: Bitmap?, size: JacketSize, done: (IntArray?, IntArray) -> Unit) {
        val b = scene.boxes[box]
        submit {
            val art = front?.let { software(it, 1024) }
            val frontPixels = art?.let { IntArray(size.width * size.height).also { out -> painter.jacket(it, b.title, size, out) } }
            val backPixels = IntArray(size.width * size.height)
            val backArt = back?.let { software(it, 1024) }
            if (backArt != null) painter.cover(backArt, size, backPixels) else painter.back(b.title, JacketPainter.sleeve(b), size, backPixels)
            done(frontPixels, backPixels)
        }
    }

    fun close() {
        closed = true
        executor.shutdownNow()
        done.clear()
    }

    // GL thread

    fun poll(): Upload? = done.poll()

    fun recycle(u: Upload) {
        (if (u.detail) detailFree else baseFree).giveBack(u)
    }

    // The art thread

    private fun now(): Long = android.os.SystemClock.uptimeMillis().coerceAtLeast(1)

    private val work = object : ArtPlan.Work {
        override val room: Boolean get() = waiting.get() < QUEUE / 2
        override val open: Boolean get() = !closed

        override fun placeholder(box: Int, slot: Int, evicted: Int) {
            val b = scene.boxes[box]
            painter.placeholder(b.title, JacketPainter.sleeve(b), TextureBudget.BASE, small)
            send(baseFree, box, slot, evicted, small, TextureBudget.BASE)
        }

        override fun ask(box: Int, width: Int) {
            want?.invoke(box, width)
        }
    }

    private fun tick() {
        if (n == 0) return
        if (moved) {
            moved = false
            val x: Float; val z: Float; val yaw: Float
            synchronized(pose) { x = pose[0]; z = pose[1]; yaw = pose[2] }
            plan.look(x, z, yaw)
        }
        plan.tick(now(), work, asks = want != null)
    }

    private fun accept(box: Int, art: Bitmap) {
        var read = false
        val soft = software(art, 768)
        try {
            if (soft == null) return
            var printed = false
            plan.accept(box, soft.width) { large, slot, lost ->
                val title = scene.boxes[box].title
                if (large) {
                    painter.jacket(soft, title, TextureBudget.DETAIL, big)
                    send(detailFree, box, slot, lost, big, TextureBudget.DETAIL)
                    printed = true
                } else {
                    // The large one's second level is the small one.
                    if (printed) {
                        Resample.half(big, 0, TextureBudget.DETAIL.width, TextureBudget.DETAIL.height, small, 0)
                    } else {
                        painter.jacket(soft, title, TextureBudget.BASE, small)
                    }
                    send(baseFree, box, slot, lost, small, TextureBudget.BASE)
                }
            }
            read = true
        } finally {
            if (!read) plan.missing(box, now())
            if (soft != null && soft !== art) soft.recycle()
        }
    }

    private fun send(free: UploadPool, box: Int, slot: Int, lost: Int, pixels: IntArray, size: JacketSize) {
        free.lend { u ->
            u.epoch = epoch
            u.box = box
            u.slot = slot
            u.evicted = lost
            u.data.clear()
            encodeChain(pixels, size.width, size.height, size.levels, u.data, mip, etc)
            u.data.flip()
            done.add(u)
        }
        ready()
    }

    private fun software(art: Bitmap, limit: Int): Bitmap? {
        if (art.isRecycled) return null
        var b = art
        if (b.config == Bitmap.Config.HARDWARE || b.config == null) {
            b = b.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        }
        if (b.width > limit || b.height > limit * 3 / 2) {
            val k = minOf(limit.toFloat() / b.width, limit * 1.5f / b.height)
            b = Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true)
        }
        return b
    }

    companion object {
        /** Bitmaps allowed to wait for the encoder. */
        const val QUEUE = 16

        fun encodeChain(pixels: IntArray, width: Int, height: Int, levels: Int, out: ByteBuffer, mip: IntArray, work: Etc1.Work) {
            Etc1.encode(pixels, 0, width, height, out, work)
            var src = pixels
            var w = width; var h = height
            for (l in 1 until levels) {
                // Each level is written over the start of mip, reading ahead of the writing.
                Resample.half(src, 0, w, h, mip, 0)
                src = mip
                w = maxOf(1, w shr 1); h = maxOf(1, h shr 1)
                Etc1.encode(mip, 0, w, h, out, work)
            }
        }
    }
}
