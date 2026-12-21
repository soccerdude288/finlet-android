package app.finlet.store3d

import java.nio.ByteBuffer
import java.nio.IntBuffer

/**
 * A fast ETC1 encoder. ETC1 blocks are valid ETC2 RGB8, which every GLES 3.0
 * GPU must sample, at 4 bits a texel (a quarter of RGB565's memory traffic).
 *
 * It makes one good guess per block instead of searching: the split with the
 * larger colour difference, the averages as base colours, and the modifier
 * table with the least error along grey. On posters that is hard to tell from
 * a slow encoder at shelf distance, and it runs in a few ms per cover.
 */
internal object Etc1 {
    fun sizeOf(width: Int, height: Int): Int =
        ((width.coerceAtLeast(1) + 3) / 4) * ((height.coerceAtLeast(1) + 3) / 4) * 8

    private val SMALL = intArrayOf(2, 5, 9, 13, 18, 24, 33, 47)
    private val LARGE = intArrayOf(8, 17, 29, 42, 60, 80, 106, 183)

    /** Scratch for one encoding thread. */
    class Work {
        val r = IntArray(16)
        val g = IntArray(16)
        val b = IntArray(16)
        val d = IntArray(8)
        var table = 0
        var bits = 0
    }

    /** Appends [width] x [height] pixels (0xAARRGGBB, row by row from [offset]) to [out]. */
    fun encode(pixels: IntArray, offset: Int, width: Int, height: Int, out: ByteBuffer, work: Work) {
        var by = 0
        while (by < height) {
            var bx = 0
            while (bx < width) {
                // Pixels are column-major inside a block, as the format stores them.
                for (x in 0..3) {
                    val px = minOf(bx + x, width - 1)
                    for (y in 0..3) {
                        val p = pixels[offset + minOf(by + y, height - 1) * width + px]
                        val i = x * 4 + y
                        work.r[i] = (p shr 16) and 255
                        work.g[i] = (p shr 8) and 255
                        work.b[i] = p and 255
                    }
                }
                block(work, out)
                bx += 4
            }
            by += 4
        }
    }

    /**
     * Unpacks blocks this encoder made into RGBA bytes (a little-endian int each), for a GPU that won't take
     * them. [offset] is where they start in [data], which is not moved.
     */
    fun decode(data: ByteBuffer, offset: Int, width: Int, height: Int, out: IntBuffer) {
        val base = IntArray(6)
        for (by in 0 until height step 4) for (bx in 0 until width step 4) {
            val at = offset + ((by / 4) * ((width + 3) / 4) + bx / 4) * 8
            val hi = word(data, at)
            val lo = word(data, at + 4)
            for (k in 0..2) {
                val byte = (hi ushr (24 - k * 8)) and 255
                if (hi and 2 != 0) {
                    val a = byte ushr 3
                    val b = a + ((byte and 7) xor 4) - 4
                    base[k] = (a shl 3) or (a ushr 2)
                    base[k + 3] = (b shl 3) or (b ushr 2)
                } else {
                    base[k] = (byte ushr 4) * 17
                    base[k + 3] = (byte and 15) * 17
                }
            }
            for (x in 0 until minOf(4, width - bx)) for (y in 0 until minOf(4, height - by)) {
                val i = x * 4 + y
                val half = if (hi and 1 != 0) y / 2 else x / 2
                val table = (hi ushr (if (half == 0) 5 else 2)) and 7
                var m = if ((lo ushr i) and 1 != 0) LARGE[table] else SMALL[table]
                if ((lo ushr (i + 16)) and 1 != 0) m = -m
                val r = (base[half * 3] + m).coerceIn(0, 255)
                val g = (base[half * 3 + 1] + m).coerceIn(0, 255)
                val b = (base[half * 3 + 2] + m).coerceIn(0, 255)
                out.put((by + y) * width + bx + x, (255 shl 24) or (b shl 16) or (g shl 8) or r)
            }
        }
    }

    private fun word(d: ByteBuffer, at: Int): Int =
        ((d.get(at).toInt() and 255) shl 24) or ((d.get(at + 1).toInt() and 255) shl 16) or
            ((d.get(at + 2).toInt() and 255) shl 8) or (d.get(at + 3).toInt() and 255)

    private fun block(w: Work, out: ByteBuffer) {
        // Quadrant sums: 0 = left top, 1 = left bottom, 2 = right top, 3 = right bottom.
        var r0 = 0; var g0 = 0; var b0 = 0
        var r1 = 0; var g1 = 0; var b1 = 0
        var r2 = 0; var g2 = 0; var b2 = 0
        var r3 = 0; var g3 = 0; var b3 = 0
        for (i in 0..15) {
            val q = (i shr 3) * 2 + ((i shr 1) and 1)
            when (q) {
                0 -> { r0 += w.r[i]; g0 += w.g[i]; b0 += w.b[i] }
                1 -> { r1 += w.r[i]; g1 += w.g[i]; b1 += w.b[i] }
                2 -> { r2 += w.r[i]; g2 += w.g[i]; b2 += w.b[i] }
                else -> { r3 += w.r[i]; g3 += w.g[i]; b3 += w.b[i] }
            }
        }
        val acrossR = r0 + r1 - r2 - r3; val acrossG = g0 + g1 - g2 - g3; val acrossB = b0 + b1 - b2 - b3
        val downR = r0 + r2 - r1 - r3; val downG = g0 + g2 - g1 - g3; val downB = b0 + b2 - b1 - b3
        val flip = downR * downR + downG * downG + downB * downB >
            acrossR * acrossR + acrossG * acrossG + acrossB * acrossB
        val ar: Int; val ag: Int; val ab: Int; val cr: Int; val cg: Int; val cb: Int
        if (flip) {
            ar = r0 + r2; ag = g0 + g2; ab = b0 + b2
            cr = r1 + r3; cg = g1 + g3; cb = b1 + b3
        } else {
            ar = r0 + r1; ag = g0 + g1; ab = b0 + b1
            cr = r2 + r3; cg = g2 + g3; cb = b2 + b3
        }
        // Sums of 8 pixels to 5 bits.
        val r5a = (ar * 31 + 1020) / 2040; val g5a = (ag * 31 + 1020) / 2040; val b5a = (ab * 31 + 1020) / 2040
        val r5c = (cr * 31 + 1020) / 2040; val g5c = (cg * 31 + 1020) / 2040; val b5c = (cb * 31 + 1020) / 2040
        val dr = r5c - r5a; val dg = g5c - g5a; val db = b5c - b5a
        var high: Int
        val br1: Int; val bg1: Int; val bb1: Int; val br2: Int; val bg2: Int; val bb2: Int
        if (dr in -4..3 && dg in -4..3 && db in -4..3) {
            high = (r5a shl 27) or ((dr and 7) shl 24) or (g5a shl 19) or ((dg and 7) shl 16) or
                (b5a shl 11) or ((db and 7) shl 8) or 2
            br1 = (r5a shl 3) or (r5a shr 2); bg1 = (g5a shl 3) or (g5a shr 2); bb1 = (b5a shl 3) or (b5a shr 2)
            br2 = (r5c shl 3) or (r5c shr 2); bg2 = (g5c shl 3) or (g5c shr 2); bb2 = (b5c shl 3) or (b5c shr 2)
        } else {
            val r4a = (ar * 15 + 1020) / 2040; val g4a = (ag * 15 + 1020) / 2040; val b4a = (ab * 15 + 1020) / 2040
            val r4c = (cr * 15 + 1020) / 2040; val g4c = (cg * 15 + 1020) / 2040; val b4c = (cb * 15 + 1020) / 2040
            high = (r4a shl 28) or (r4c shl 24) or (g4a shl 20) or (g4c shl 16) or (b4a shl 12) or (b4c shl 8)
            br1 = r4a * 17; bg1 = g4a * 17; bb1 = b4a * 17
            br2 = r4c * 17; bg2 = g4c * 17; bb2 = b4c * 17
        }
        if (flip) high = high or 1
        w.bits = 0
        half(w, flip, 0, br1, bg1, bb1)
        high = high or (w.table shl 5)
        half(w, flip, 1, br2, bg2, bb2)
        high = high or (w.table shl 2)
        putBigEndian(out, high)
        putBigEndian(out, w.bits)
    }

    private fun putBigEndian(out: ByteBuffer, v: Int) {
        out.put((v ushr 24).toByte()).put((v ushr 16).toByte()).put((v ushr 8).toByte()).put(v.toByte())
    }

    private fun pixel(flip: Boolean, half: Int, k: Int): Int =
        if (flip) (k shr 1) * 4 + half * 2 + (k and 1) else half * 8 + k

    private fun half(w: Work, flip: Boolean, half: Int, br: Int, bg: Int, bb: Int) {
        var most = 0
        for (k in 0..7) {
            val i = pixel(flip, half, k)
            val d = (w.r[i] - br + w.g[i] - bg + w.b[i] - bb) / 3
            w.d[k] = d
            val m = if (d < 0) -d else d
            if (m > most) most = m
        }
        var best = 0
        var bestError = Int.MAX_VALUE
        for (t in 0..7) {
            // Tables far coarser than the spread can't win.
            if (t > 0 && SMALL[t] > most) break
            val small = SMALL[t]; val large = LARGE[t]
            val mid = (small + large) shr 1
            var error = 0
            for (k in 0..7) {
                var m = w.d[k]
                if (m < 0) m = -m
                val e = m - (if (m > mid) large else small)
                error += e * e
            }
            if (error < bestError) {
                bestError = error
                best = t
            }
        }
        w.table = best
        val mid = (SMALL[best] + LARGE[best]) shr 1
        for (k in 0..7) {
            val d = w.d[k]
            val m = if (d < 0) -d else d
            val i = pixel(flip, half, k)
            if (m > mid) w.bits = w.bits or (1 shl i)
            if (d < 0) w.bits = w.bits or (1 shl (i + 16))
        }
    }
}

internal object Resample {
    /** Averages 2x2 pixels. [dst] may be [src] itself when [off] equals [so]: it never writes ahead of its reading. */
    fun half(src: IntArray, so: Int, sw: Int, sh: Int, dst: IntArray, off: Int) {
        val dw = maxOf(1, sw shr 1)
        val dh = maxOf(1, sh shr 1)
        for (y in 0 until dh) {
            val y0 = minOf(y * 2, sh - 1); val y1 = minOf(y * 2 + 1, sh - 1)
            for (x in 0 until dw) {
                val x0 = minOf(x * 2, sw - 1); val x1 = minOf(x * 2 + 1, sw - 1)
                val a = src[so + y0 * sw + x0]; val b = src[so + y0 * sw + x1]
                val c = src[so + y1 * sw + x0]; val d = src[so + y1 * sw + x1]
                val rb = ((a and 0xFF00FF) + (b and 0xFF00FF) + (c and 0xFF00FF) + (d and 0xFF00FF) + 0x20002) ushr 2
                val g = ((a and 0xFF00) + (b and 0xFF00) + (c and 0xFF00) + (d and 0xFF00) + 0x200) ushr 2
                dst[off + y * dw + x] = (255 shl 24) or (rb and 0xFF00FF) or (g and 0xFF00)
            }
        }
    }
}
