package app.finlet.store3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.log10
import kotlin.math.sin

class Etc1Test {
    private val tables = arrayOf(
        intArrayOf(2, 8), intArrayOf(5, 17), intArrayOf(9, 29), intArrayOf(13, 42),
        intArrayOf(18, 60), intArrayOf(24, 80), intArrayOf(33, 106), intArrayOf(47, 183),
    )

    /** A straight decoder from the specification. Fails on blocks ETC2 would read differently. */
    private fun decode(data: ByteBuffer, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (by in 0 until h step 4) for (bx in 0 until w step 4) {
            val hi = data.int
            val lo = data.int
            val flip = hi and 1 == 1
            val base = Array(2) { IntArray(3) }
            for (k in 0..2) {
                val byte = (hi ushr (24 - k * 8)) and 255
                if (hi and 2 != 0) {
                    val a = byte ushr 3
                    var d = byte and 7
                    if (d > 3) d -= 8
                    assertTrue("a differential overflow is an ETC2 mode", a + d in 0..31)
                    base[0][k] = (a shl 3) or (a ushr 2)
                    base[1][k] = ((a + d) shl 3) or ((a + d) ushr 2)
                } else {
                    base[0][k] = (byte ushr 4) * 17
                    base[1][k] = (byte and 15) * 17
                }
            }
            val t = intArrayOf((hi ushr 5) and 7, (hi ushr 2) and 7)
            for (x in 0..3) for (y in 0..3) {
                if (bx + x >= w || by + y >= h) continue
                val i = x * 4 + y
                val half = if (flip) y / 2 else x / 2
                val large = (lo ushr i) and 1
                val negative = (lo ushr (i + 16)) and 1
                val m = tables[t[half]][large] * if (negative == 1) -1 else 1
                val c = base[half].map { (it + m).coerceIn(0, 255) }
                out[(by + y) * w + bx + x] = (255 shl 24) or (c[0] shl 16) or (c[1] shl 8) or c[2]
            }
        }
        return out
    }

    private fun roundTrip(p: IntArray, w: Int, h: Int): IntArray {
        val b = ByteBuffer.allocate(Etc1.sizeOf(w, h))
        Etc1.encode(p, 0, w, h, b, Etc1.Work())
        assertEquals("exactly filled", 0, b.remaining())
        b.flip()
        return decode(b, w, h)
    }

    private fun psnr(a: IntArray, b: IntArray): Double {
        var e = 0.0
        for (i in a.indices) for (s in intArrayOf(0, 8, 16)) {
            val d = ((a[i] shr s) and 255) - ((b[i] shr s) and 255)
            e += d * d
        }
        return 10 * log10(255.0 * 255 / (e / (a.size * 3)).coerceAtLeast(1e-9))
    }

    @Test fun `flat colours survive`() {
        for (c in intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF336699.toInt(), 0xFFFF0000.toInt(), 0xFF808080.toInt())) {
            val p = IntArray(64) { c }
            val q = roundTrip(p, 8, 8)
            assertTrue("${Integer.toHexString(c)} ${Integer.toHexString(q[0])}", psnr(p, q) > 34)
        }
    }

    @Test fun `a poster-like picture keeps its quality`() {
        val w = 144; val h = 192
        val p = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val r = (120 + 90 * sin(x * 0.05) + 20 * sin(y * 0.3)).toInt().coerceIn(0, 255)
            val g = (100 + 80 * sin(y * 0.04)).toInt().coerceIn(0, 255)
            val b = (140 + 60 * sin((x + y) * 0.06)).toInt().coerceIn(0, 255)
            (255 shl 24) or (r shl 16) or (g shl 8) or b
        }
        val q = psnr(p, roundTrip(p, w, h))
        assertTrue("psnr $q", q > 33)
    }

    @Test fun `white lettering on a dark ground stays legible`() {
        val w = 64; val h = 64
        val p = IntArray(w * h) { i -> if ((i % w) / 3 % 3 == 0) 0xFFF0F0F0.toInt() else 0xFF202028.toInt() }
        val q = psnr(p, roundTrip(p, w, h))
        assertTrue("psnr $q", q > 24)
    }

    @Test fun `sizes round up to whole blocks and small mips work`() {
        assertEquals(8, Etc1.sizeOf(1, 1))
        assertEquals(8, Etc1.sizeOf(4, 4))
        assertEquals(16, Etc1.sizeOf(5, 4))
        val p = IntArray(9 * 12) { 0xFF102030.toInt() + it }
        assertEquals(9 * 12, roundTrip(p, 9, 12).size)
    }

    @Test fun `unpacking agrees with the specification's decoder`() {
        for ((w, h) in listOf(144 to 192, 9 to 12, 2 to 3, 1 to 1)) {
            val r = java.util.Random(w.toLong())
            val p = IntArray(w * h) { (255 shl 24) or (r.nextInt(64) + (it % w)).shl(16) or (r.nextInt(255) shl 8) or (it and 127) }
            val b = ByteBuffer.allocate(Etc1.sizeOf(w, h) + 8)
            b.position(8)
            Etc1.encode(p, 0, w, h, b, Etc1.Work())
            b.position(8)
            val want = decode(b, w, h)
            val got = java.nio.IntBuffer.allocate(w * h)
            Etc1.decode(b, 8, w, h, got)
            for (i in want.indices) {
                val c = want[i]
                val rgba = (c and 0xFF00FF00.toInt()) or ((c and 255) shl 16) or ((c shr 16) and 255)
                assertEquals("$w x $h at $i", rgba, got[i])
            }
        }
    }

    @Test fun `a chain fills exactly its budget`() {
        val s = TextureBudget.BASE
        val p = IntArray(s.width * s.height) { it * 2654435 or (255 shl 24) }
        val out = ByteBuffer.allocateDirect(TextureBudget.bytes(s))
        ArtPipeline.encodeChain(p, s.width, s.height, s.levels, out, IntArray(p.size), Etc1.Work())
        assertEquals(0, out.remaining())
    }

    @Test fun `halving averages, and in place gives the same`() {
        val p = IntArray(16) { (255 shl 24) or ((it * 16) shl 16) or ((255 - it * 16) shl 8) or 7 }
        val a = IntArray(4)
        Resample.half(p, 0, 4, 4, a, 0)
        assertEquals((0 + 16 + 64 + 80 + 2) / 4, (a[0] shr 16) and 255)
        assertEquals(7, a[3] and 255)
        val q = p.copyOf()
        Resample.half(q, 0, 4, 4, q, 0)
        assertEquals(a.toList(), q.take(4))
    }
}
