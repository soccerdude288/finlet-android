package app.finlet.store3d

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The store's light, evaluated once per vertex while the scene is baked: a dim
 * violet fill, a warm pool under every ceiling panel, the low evening sun
 * through the openings, and a little colour spilled by the signs.
 *
 * [shade] writes a multiplier for a surface's display colour (already gamma
 * encoded), so the shaders only multiply.
 */
internal class LightRig(private val scene: StoreScene) {
    val lamps: List<CeilingLight> = scene.lights.ifEmpty { grid(scene.room) }

    private class Glow(val x: Float, val y: Float, val z: Float, val r: Float, val g: Float, val b: Float, val reach: Float)

    private class Opening(
        val x: Float, val z: Float, val nx: Float, val nz: Float,
        val halfWidth: Float, val y0: Float, val y1: Float,
        val sx: Float, val sy: Float, val sz: Float,
    )

    private val room = scene.room
    private val cell = 2f
    private val cols = max(1, ((room.maxX - room.minX) / cell).toInt() + 1)
    private val rows = max(1, ((room.maxZ - room.minZ) / cell).toInt() + 1)
    private val lampCells = bin(lamps.size) { i -> floatArrayOf(lamps[i].x, lamps[i].z, LAMP_REACH) }
    private val glows = buildList {
        for (s in scene.signs) {
            val r = srgb(s.color shr 16); val g = srgb(s.color shr 8); val b = srgb(s.color)
            val sides = if (s.twoSided) 2 else 1
            for (k in 0 until sides) {
                val out = if (k == 0) 0.25f else -0.25f
                add(Glow(s.x + sin(s.yaw) * out, s.y - 0.05f, s.z + cos(s.yaw) * out, r, g, b, 1.9f))
            }
        }
        for (f in scene.fixtures) {
            if (f.kind == FixtureKind.TELEVISION) {
                add(Glow(f.x + sin(f.yaw) * 0.5f, f.y + f.height / 2, f.z + cos(f.yaw) * 0.5f, 0.25f, 0.5f, 0.9f, 2.4f))
            }
        }
    }
    private val glowCells = bin(glows.size) { i -> floatArrayOf(glows[i].x, glows[i].z, glows[i].reach) }
    private val openings = scene.fixtures
        .filter { it.kind == FixtureKind.DOORWAY || it.kind == FixtureKind.WINDOW }
        .map { f ->
            // The sun stands low outside this wall and a little to one side.
            val nx = sin(f.yaw); val nz = cos(f.yaw)
            var sx = -nx + nz * 0.55f
            var sz = -nz - nx * 0.55f
            var sy = 0.46f
            val l = sqrt(sx * sx + sy * sy + sz * sz)
            sx /= l; sy /= l; sz /= l
            Opening(f.x, f.z, nx, nz, f.width / 2, f.y, f.y + f.height, sx, sy, sz)
        }

    private fun bin(n: Int, circle: (Int) -> FloatArray): Array<IntArray> {
        val lists = Array(cols * rows) { ArrayList<Int>() }
        for (i in 0 until n) {
            val (x, z, reach) = circle(i)
            val c0 = column(x - reach); val c1 = column(x + reach)
            val r0 = row(z - reach); val r1 = row(z + reach)
            for (r in r0..r1) for (c in c0..c1) lists[r * cols + c].add(i)
        }
        return Array(lists.size) { lists[it].toIntArray() }
    }

    private fun column(x: Float) = ((x - room.minX) / cell).toInt().coerceIn(0, cols - 1)
    private fun row(z: Float) = ((z - room.minZ) / cell).toInt().coerceIn(0, rows - 1)

    /** Light on a surface at p facing n, darkened by [ao], into out[0..2] (0..about 1.5). */
    fun shade(px: Float, py: Float, pz: Float, nx: Float, ny: Float, nz: Float, ao: Float, out: FloatArray) {
        val up = ny * 0.5f + 0.5f
        // Fill: violet from below and the sides, warmer bounce from above.
        var r = 0.160f + 0.060f * up
        var g = 0.126f + 0.050f * up
        var b = 0.164f + 0.030f * up

        val here = row(pz) * cols + column(px)
        for (i in lampCells[here]) {
            val lamp = lamps[i]
            // The nearest point of the panel: long panels light long pools.
            val dx0 = lamp.x - px; val dz0 = lamp.z - pz
            val dx = dx0 - dx0.coerceIn(-lamp.width / 2, lamp.width / 2)
            val dz = dz0 - dz0.coerceIn(-lamp.depth / 2, lamp.depth / 2)
            val dy = room.height - py
            val d2 = dx * dx + dy * dy + dz * dz
            if (d2 > LAMP_REACH * LAMP_REACH) continue
            val d = sqrt(max(d2, 0.04f))
            val facing = (nx * dx + ny * dy + nz * dz) / d
            // Wrapped a little, so walls and covers catch light from overhead.
            val lit = (facing + 0.34f) / 1.34f
            if (lit <= 0f) continue
            val down = max(0f, dy / d)
            val edge = 1f - d2 / (LAMP_REACH * LAMP_REACH)
            val k = lamp.strength * lit * down * down * edge / (0.75f + 0.42f * d2)
            r += k * 2.75f
            g += k * 2.02f
            b += k * 1.24f
        }
        for (i in glowCells[here]) {
            val s = glows[i]
            val dx = s.x - px; val dy = s.y - py; val dz = s.z - pz
            val d2 = dx * dx + dy * dy + dz * dz
            if (d2 > s.reach * s.reach) continue
            val d = sqrt(max(d2, 0.0025f))
            val lit = ((nx * dx + ny * dy + nz * dz) / d + 0.4f) / 1.4f
            if (lit <= 0f) continue
            val e = 1f - d / s.reach
            val k = 0.55f * lit * e * e
            r += k * s.r; g += k * s.g; b += k * s.b
        }
        for (o in openings) {
            val ahead = (px - o.x) * o.nx + (pz - o.z) * o.nz
            if (ahead < 0f || ahead > 7f) continue
            val facing = nx * o.sx + ny * o.sy + nz * o.sz
            // Sky light just inside the opening, dusk blue and pink.
            val side = abs((px - o.x) * o.nz - (pz - o.z) * o.nx)
            val near = max(0f, 1f - ahead / 3.2f) * max(0f, 1f - max(0f, side - o.halfWidth) / 1.5f)
            if (near > 0f) {
                val open = max(0f, 0.55f - 0.45f * (nx * o.nx + nz * o.nz))
                val k = near * near * open * 0.5f
                r += k * 0.62f; g += k * 0.42f; b += k * 0.72f
            }
            if (facing <= 0.02f) continue
            val toward = -(o.sx * o.nx + o.sz * o.nz)
            val t = ahead / toward
            val hy = py + t * o.sy
            val hx = px + t * o.sx; val hz = pz + t * o.sz
            val hs = abs((hx - o.x) * o.nz - (hz - o.z) * o.nx)
            // Softer the farther the light has come.
            val soft = 0.05f + t * 0.06f
            val inside = smooth((o.halfWidth - hs) / soft) *
                smooth((hy - o.y0) / soft) * smooth((o.y1 - hy) / soft)
            if (inside > 0f) {
                val k = inside * facing * (1f - ahead / 7f) * 1.55f
                r += k * 1.30f; g += k * 0.56f; b += k * 0.26f
            }
        }
        out[0] = encode(r * ao)
        out[1] = encode(g * ao)
        out[2] = encode(b * ao)
    }

    private fun smooth(v: Float): Float {
        val t = (v + 0.5f).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    companion object {
        const val LAMP_REACH = 4.4f

        /** Linear light to a display multiplier, with a soft shoulder so pools don't clip. */
        fun encode(linear: Float): Float {
            val v = max(0f, linear)
            val shouldered = v / (1f + 0.22f * v)
            return min(1.9f, shouldered.toDouble().pow(0.4545).toFloat() * 1.06f)
        }

        fun srgb(byte: Int): Float = ((byte and 255) / 255f).toDouble().pow(2.2).toFloat()

        /** Rows of panels on a regular grid. */
        fun grid(room: Room): List<CeilingLight> {
            val w = room.maxX - room.minX
            val d = room.maxZ - room.minZ
            val nx = max(1, Math.round(w / 3.4f))
            val nz = max(1, Math.round(d / 2.9f))
            return buildList {
                for (iz in 0 until nz) for (ix in 0 until nx) {
                    add(CeilingLight(room.minX + (ix + 0.5f) * w / nx, room.minZ + (iz + 0.5f) * d / nz))
                }
            }
        }
    }
}
