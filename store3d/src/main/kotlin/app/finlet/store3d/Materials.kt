package app.finlet.store3d

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The surfaces, drawn into one small texture array when a scene loads: each
 * layer tiles, and all but the carpet are near-white detail that a vertex
 * colour tints. No image ships in the APK.
 */
internal object Materials {
    const val SIZE = 256
    const val PLASTER = 0
    const val CARPET = 1
    const val WOOD = 2
    const val SLAT = 3
    const val CEILING = 4
    const val BEAD = 5
    const val COUNT = 6

    fun draw(layer: Int): IntArray {
        val out = IntArray(SIZE * SIZE)
        when (layer) {
            CARPET -> carpet(out)
            WOOD -> wood(out)
            SLAT -> slat(out)
            CEILING -> ceiling(out)
            BEAD -> bead(out)
            else -> plaster(out)
        }
        return out
    }

    // A wrapping value-noise lattice.
    private fun hash(x: Int, y: Int, seed: Int): Int {
        var h = x * 374761393 + y * 668265263 + seed * 1274126177
        h = (h xor (h ushr 13)) * 1103515245
        return (h xor (h ushr 16)) and 255
    }

    /** 0..255, wrapping every [SIZE] texels; [cw] and [ch] are lattice cell sizes (powers of two). */
    private fun noise(x: Int, y: Int, cw: Int, ch: Int, seed: Int): Int {
        val px = SIZE / cw; val py = SIZE / ch
        val x0 = x / cw; val y0 = y / ch
        val fx = smooth((x % cw) * 256 / cw); val fy = smooth((y % ch) * 256 / ch)
        val x1 = (x0 + 1) % px; val y1 = (y0 + 1) % py
        val a = hash(x0, y0, seed); val b = hash(x1, y0, seed)
        val c = hash(x0, y1, seed); val d = hash(x1, y1, seed)
        val top = a * 256 + (b - a) * fx
        val bottom = c * 256 + (d - c) * fx
        return (top * 256 + (bottom - top) * fy) shr 16
    }

    private fun smooth(t: Int): Int = t * t * (768 - 2 * t) / 65536

    private fun gray(v: Int): Int {
        val c = v.coerceIn(0, 255)
        return (255 shl 24) or (c * 0x010101)
    }

    private fun scale(color: Int, k: Int): Int {
        val r = min(255, ((color shr 16) and 255) * k / 256)
        val g = min(255, ((color shr 8) and 255) * k / 256)
        val b = min(255, (color and 255) * k / 256)
        return (255 shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        val k = (t.coerceIn(0f, 1f) * 256).toInt()
        val r = ((a shr 16) and 255) + ((((b shr 16) and 255) - ((a shr 16) and 255)) * k shr 8)
        val g = ((a shr 8) and 255) + ((((b shr 8) and 255) - ((a shr 8) and 255)) * k shr 8)
        val bl = (a and 255) + (((b and 255) - (a and 255)) * k shr 8)
        return (255 shl 24) or (r shl 16) or (g shl 8) or bl
    }

    private fun plaster(out: IntArray) {
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            val n = noise(x, y, 32, 32, 3) + noise(x, y, 8, 8, 4)
            val fine = hash(x, y, 5) and 7
            out[y * SIZE + x] = gray(236 + (n - 255) / 26 + fine)
        }
    }

    /**
     * The house carpet: deep plum with confetti (triangles, rings, squiggles
     * and dashes) the way arcades and cinemas have it. One tile is 2.4 m.
     */
    private fun carpet(out: IntArray) {
        val base = 0x5A3D68
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            val pile = (hash(x, y, 7) and 63) - 32
            val worn = noise(x, y, 64, 64, 9) - 128
            out[y * SIZE + x] = scale(base, 256 + pile + worn / 6)
        }
        val inks = intArrayOf(0x2FA39A, 0xE0714A, 0xE8B04A, 0xC6517F, 0x5C7BD0)
        val rng = java.util.Random(42)
        // A jittered grid, so shapes neither clump nor line up.
        val cells = 6
        for (cy in 0 until cells) for (cx in 0 until cells) {
            val x = ((cx + 0.2f + rng.nextFloat() * 0.6f) * SIZE / cells).toInt()
            val y = ((cy + 0.2f + rng.nextFloat() * 0.6f) * SIZE / cells).toInt()
            val ink = inks[(cx * 2 + cy * 3 + rng.nextInt(2)) % inks.size]
            val a = rng.nextFloat() * 6.28f
            when ((cx + cy * 2 + rng.nextInt(2)) % 4) {
                0 -> shape(out, x, y, 12, ink) { u, v ->
                    // A hollow triangle.
                    val s = kotlin.math.cos(a); val t = sin(a)
                    val p = u * s - v * t; val q = u * t + v * s
                    val d = max(abs(p) * 0.866f + q * 0.5f, -q) - 5.5f
                    1.6f - abs(d)
                }
                1 -> shape(out, x, y, 10, ink) { u, v ->
                    1.7f - abs(kotlin.math.sqrt(u * u + v * v) - 5.5f)
                }
                2 -> shape(out, x, y, 18, ink) { u, v ->
                    val s = kotlin.math.cos(a); val t = sin(a)
                    val p = u * s - v * t; val q = u * t + v * s
                    if (abs(p) > 13f) -1f else 2.0f - abs(q - 3.6f * sin(p * 0.52f))
                }
                else -> shape(out, x, y, 10, ink) { u, v ->
                    val s = kotlin.math.cos(a); val t = sin(a)
                    val p = u * s - v * t; val q = u * t + v * s
                    min(7f - abs(p), 1.8f - abs(q))
                }
            }
        }
        // Single-loop flecks between them.
        for (i in 0 until 260) {
            val x = rng.nextInt(SIZE); val y = rng.nextInt(SIZE)
            val at = y * SIZE + x
            out[at] = mix(out[at], inks[rng.nextInt(inks.size)], 0.55f)
        }
    }

    private inline fun shape(out: IntArray, cx: Int, cy: Int, reach: Int, ink: Int, inside: (Float, Float) -> Float) {
        for (dy in -reach..reach) for (dx in -reach..reach) {
            val k = inside(dx.toFloat(), dy.toFloat())
            if (k <= 0f) continue
            val x = (cx + dx + SIZE) % SIZE; val y = (cy + dy + SIZE) % SIZE
            val shaded = scale(ink, 232 + (hash(x, y, 11) and 31))
            out[y * SIZE + x] = mix(out[y * SIZE + x], shaded, min(1f, k) * 0.72f)
        }
    }

    /** Grain runs along u. */
    private fun wood(out: IntArray) {
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            val wave = (noise(x, y, 128, 32, 21) - 128) / 10
            val yy = (y + wave + SIZE) % SIZE
            val broad = noise(x, yy, 128, 16, 22) - 128
            val grain = noise(x, yy, 64, 4, 23) - 128
            val pore = if (hash(x / 10, yy, 24) < 18) -14 else 0
            val v = 226 + broad / 9 + grain / 11 + pore
            val c = v.coerceIn(0, 255)
            // Darker grain is redder.
            out[y * SIZE + x] = (255 shl 24) or (min(255, c + 5) shl 16) or (c shl 8) or max(0, c - 9)
        }
    }

    /** Slatwall: grooves across, two to a tile (a tile is 0.4 m). */
    private fun slat(out: IntArray) {
        for (y in 0 until SIZE) {
            val m = y % 64
            val base = when {
                m < 5 -> 70 + m * 4
                m < 8 -> 130
                m < 11 -> 250
                m > 60 -> 170
                else -> 226 - (m - 11) / 5
            }
            for (x in 0 until SIZE) {
                out[y * SIZE + x] = gray(base + (hash(x, y, 31) and 7) - 4 + (noise(x, y, 64, 16, 32) - 128) / 24)
            }
        }
    }

    /** Mineral-fibre tiles: one tile to a repeat (0.6 m), in a shadowed grid. */
    private fun ceiling(out: IntArray) {
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            val edge = min(min(x, SIZE - 1 - x), min(y, SIZE - 1 - y))
            var v = 232 + (hash(x, y, 41) and 7) - 4
            if (hash(x / 3, y / 3, 42) < 14) v -= 46
            if (edge < 4) v = 244 else if (edge < 8) v = 176 + (edge - 4) * 10
            out[y * SIZE + x] = gray(v)
        }
    }

    /** Beadboard: a groove every quarter tile (a tile is 0.5 m wide). */
    private fun bead(out: IntArray) {
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            val m = x % 64
            val v = when {
                m < 3 -> 120
                m < 5 -> 180
                m < 8 -> 255
                m > 60 -> 200
                else -> 228
            }
            out[y * SIZE + x] = gray(v + (hash(x, y, 51) and 5) - 3)
        }
    }
}
