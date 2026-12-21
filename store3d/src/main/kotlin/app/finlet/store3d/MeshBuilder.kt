package app.finlet.store3d

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Darkening at a point, in the local coordinates of the piece being built. 1 is none. */
internal fun interface Occlusion {
    fun at(u: Float, v: Float): Float
}

/**
 * Collects lit, coloured, textured quads. A vertex is 24 bytes: position (3
 * floats), uv (2 shorts, 1/256), colour (4 bytes, 128 = 1.0), layer.
 */
internal class MeshBuilder(private val rig: LightRig) {
    private var data = IntArray(1 shl 14)
    private var words = 0
    private var index = IntArray(1 shl 14)
    var indexCount: Int = 0
        private set
    val vertexCount: Int get() = words / WORDS
    private val lit = FloatArray(3)

    private fun room(extra: Int) {
        if (words + extra > data.size) data = data.copyOf(maxOf(data.size * 2, words + extra))
    }

    private fun roomIndex(extra: Int) {
        if (indexCount + extra > index.size) index = index.copyOf(maxOf(index.size * 2, indexCount + extra))
    }

    private fun vertex(x: Float, y: Float, z: Float, u: Float, v: Float, r: Float, g: Float, b: Float, layer: Int) {
        room(WORDS)
        data[words++] = x.toRawBits()
        data[words++] = y.toRawBits()
        data[words++] = z.toRawBits()
        val su = Math.round(u * 256f).coerceIn(-32768, 32767) and 0xFFFF
        val sv = Math.round(v * 256f).coerceIn(-32768, 32767) and 0xFFFF
        data[words++] = su or (sv shl 16)
        data[words++] = unit(r) or (unit(g) shl 8) or (unit(b) shl 16) or (255 shl 24)
        data[words++] = layer
    }

    private fun unit(v: Float): Int = Math.round(v * 128f).coerceIn(0, 255)

    /**
     * A parallelogram from p along U and V (both in metres), its front towards
     * U x V, split into a grid of cells. [tint] is 0xRRGGBB. [us] and [vs] are
     * the grid lines (0..1). The texture is mapped in metres: [tile] per repeat,
     * from a world-anchored origin so neighbours line up. A light of null bakes
     * the rig; otherwise the colour is [glow] times the tint.
     */
    fun grid(
        px: Float, py: Float, pz: Float,
        ux: Float, uy: Float, uz: Float,
        vx: Float, vy: Float, vz: Float,
        us: FloatArray, vs: FloatArray,
        layer: Int, tileU: Float, tileV: Float, tint: Int,
        turned: Boolean = false, glow: Float = 0f, occlusion: Occlusion? = null, bounce: Float = 0f,
    ) {
        var nx = uy * vz - uz * vy
        var ny = uz * vx - ux * vz
        var nz = ux * vy - uy * vx
        val nl = sqrt(nx * nx + ny * ny + nz * nz)
        if (nl < 1e-9f) return
        nx /= nl; ny /= nl; nz /= nl
        val ul = sqrt(ux * ux + uy * uy + uz * uz)
        val vl = sqrt(vx * vx + vy * vy + vz * vz)
        // Anchor the texture in the world, but keep uv small: whole repeats drop out.
        val startU = ((px * ux + py * uy + pz * uz) / ul).mod(if (turned) tileV else tileU)
        val startV = ((px * vx + py * vy + pz * vz) / vl).mod(if (turned) tileU else tileV)
        val tr = ((tint shr 16) and 255) / 255f
        val tg = ((tint shr 8) and 255) / 255f
        val tb = (tint and 255) / 255f
        val first = vertexCount
        for (v in vs) for (u in us) {
            val x = px + ux * u + vx * v
            val y = py + uy * u + vy * v
            val z = pz + uz * u + vz * v
            val a = (startU + u * ul)
            val b = (startV + v * vl)
            val tu = if (turned) b / tileU else a / tileU
            val tv = if (turned) a / tileV else b / tileV
            val ao = occlusion?.at(u, v) ?: 1f
            if (glow > 0f) {
                vertex(x, y, z, tu, tv, tr * glow * ao, tg * glow * ao, tb * glow * ao, layer)
            } else if (bounce > 0f) {
                // A ceiling sees no lamp, only what the floor sends back up.
                rig.shade(x, y - 1.7f, z, 0f, 1f, 0f, ao, lit)
                vertex(x, y, z, tu, tv, tr * lit[0] * bounce, tg * lit[1] * bounce, tb * lit[2] * bounce, layer)
            } else {
                // Lifted off the surface so a lamp flush with the ceiling still lights it.
                rig.shade(x + nx * 0.01f, y, z + nz * 0.01f, nx, ny, nz, ao, lit)
                vertex(x, y, z, tu, tv, tr * lit[0], tg * lit[1], tb * lit[2], layer)
            }
        }
        val w = us.size
        roomIndex((us.size - 1) * (vs.size - 1) * 6)
        for (j in 0 until vs.size - 1) for (i in 0 until w - 1) {
            val a = first + j * w + i
            index[indexCount++] = a
            index[indexCount++] = a + 1
            index[indexCount++] = a + w + 1
            index[indexCount++] = a
            index[indexCount++] = a + w + 1
            index[indexCount++] = a + w
        }
    }

    /** One free quad; [emit] is called for corners 0 to 3, counter-clockwise, and must call [corner] once each. */
    inline fun quad(corners: Int, emit: (Int) -> Unit) {
        val first = vertexCount
        for (v in 0 until corners) emit(v)
        close(first)
    }

    fun close(first: Int) {
        roomIndex(6)
        for (k in CORNERS) index[indexCount++] = first + k
    }

    fun corner(
        x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, u: Float, v: Float, look: Piece.Look,
    ) {
        var r = look.glow; var g = look.glow; var b = look.glow
        if (look.glow <= 0f) {
            rig.shade(x + nx * 0.01f, y, z + nz * 0.01f, nx, ny, nz, 1f, lit)
            r = lit[0]; g = lit[1]; b = lit[2]
        }
        vertex(
            x, y, z, u, v,
            ((look.tint shr 16) and 255) / 255f * r, ((look.tint shr 8) and 255) / 255f * g, (look.tint and 255) / 255f * b, look.layer,
        )
    }

    /** Adds everything in [o] after what is here. */
    fun append(o: MeshBuilder) {
        val first = vertexCount
        room(o.words)
        System.arraycopy(o.data, 0, data, words, o.words)
        words += o.words
        roomIndex(o.indexCount)
        for (i in 0 until o.indexCount) index[indexCount + i] = o.index[i] + first
        indexCount += o.indexCount
    }

    fun vertexBytes(): ByteBuffer {
        val out = ByteBuffer.allocateDirect(words * 4).order(ByteOrder.nativeOrder())
        out.asIntBuffer().put(data, 0, words)
        return out
    }

    fun indexBytes(): ByteBuffer {
        val out = ByteBuffer.allocateDirect(indexCount * 4).order(ByteOrder.nativeOrder())
        out.asIntBuffer().put(index, 0, indexCount)
        return out
    }

    companion object {
        const val WORDS = 6
        const val STRIDE = 24
        val ENDS = floatArrayOf(0f, 1f)
        private val CORNERS = intArrayOf(0, 1, 2, 0, 2, 3)

        fun lines(n: Int): FloatArray = FloatArray(n + 1) { it.toFloat() / n }
    }
}

/**
 * Builds axis-aligned pieces in an object's own frame: lat to the viewer's
 * right, y up, out towards the viewer. The origin is the object's floor point.
 */
internal class Piece(private val mesh: MeshBuilder, private val x: Float, private val y: Float, private val z: Float, yaw: Float) {
    private val sx = cos(yaw); private val sz = -sin(yaw) // lat axis
    private val ox = sin(yaw); private val oz = cos(yaw) // out axis

    class Look(
        val layer: Int,
        val tint: Int,
        val tileU: Float = 1f,
        val tileV: Float = 1f,
        val turned: Boolean = false,
        val glow: Float = 0f,
    )

    private fun wx(lat: Float, out: Float) = x + sx * lat + ox * out
    private fun wz(lat: Float, out: Float) = z + sz * lat + oz * out

    /** Faces the viewer (towards +out). u runs right, v up. */
    fun front(
        lat0: Float, lat1: Float, y0: Float, y1: Float, out: Float, look: Look,
        us: FloatArray = MeshBuilder.ENDS, vs: FloatArray = MeshBuilder.ENDS, ao: Occlusion? = null,
    ) = mesh.grid(
        wx(lat0, out), y + y0, wz(lat0, out),
        sx * (lat1 - lat0), 0f, sz * (lat1 - lat0), 0f, y1 - y0, 0f,
        us, vs, look.layer, look.tileU, look.tileV, look.tint, look.turned, look.glow, ao,
    )

    /** Faces away from the viewer. u runs left, v up. */
    fun back(lat0: Float, lat1: Float, y0: Float, y1: Float, out: Float, look: Look, ao: Occlusion? = null) = mesh.grid(
        wx(lat1, out), y + y0, wz(lat1, out),
        sx * (lat0 - lat1), 0f, sz * (lat0 - lat1), 0f, y1 - y0, 0f,
        MeshBuilder.ENDS, MeshBuilder.ENDS, look.layer, look.tileU, look.tileV, look.tint, look.turned, look.glow, ao,
    )

    /** Faces up. u runs right, v away from the viewer. */
    fun top(
        lat0: Float, lat1: Float, out0: Float, out1: Float, at: Float, look: Look,
        us: FloatArray = MeshBuilder.ENDS, vs: FloatArray = MeshBuilder.ENDS, ao: Occlusion? = null,
    ) = mesh.grid(
        wx(lat0, out1), y + at, wz(lat0, out1),
        sx * (lat1 - lat0), 0f, sz * (lat1 - lat0), ox * (out0 - out1), 0f, oz * (out0 - out1),
        us, vs, look.layer, look.tileU, look.tileV, look.tint, look.turned, look.glow, ao,
    )

    /** Faces down. u runs right, v towards the viewer. */
    fun bottom(lat0: Float, lat1: Float, out0: Float, out1: Float, at: Float, look: Look, ao: Occlusion? = null) = mesh.grid(
        wx(lat0, out0), y + at, wz(lat0, out0),
        sx * (lat1 - lat0), 0f, sz * (lat1 - lat0), ox * (out1 - out0), 0f, oz * (out1 - out0),
        MeshBuilder.ENDS, MeshBuilder.ENDS, look.layer, look.tileU, look.tileV, look.tint, look.turned, look.glow, ao,
    )

    /** Faces the viewer's right. u runs away from the viewer, v up. */
    fun right(
        lat: Float, out0: Float, out1: Float, y0: Float, y1: Float, look: Look,
        vs: FloatArray = MeshBuilder.ENDS, ao: Occlusion? = null,
    ) = mesh.grid(
        wx(lat, out1), y + y0, wz(lat, out1),
        ox * (out0 - out1), 0f, oz * (out0 - out1), 0f, y1 - y0, 0f,
        MeshBuilder.ENDS, vs, look.layer, look.tileU, look.tileV, look.tint, look.turned, look.glow, ao,
    )

    /** Faces the viewer's left. u runs towards the viewer, v up. */
    fun left(
        lat: Float, out0: Float, out1: Float, y0: Float, y1: Float, look: Look,
        vs: FloatArray = MeshBuilder.ENDS, ao: Occlusion? = null,
    ) = mesh.grid(
        wx(lat, out0), y + y0, wz(lat, out0),
        ox * (out1 - out0), 0f, oz * (out1 - out0), 0f, y1 - y0, 0f,
        MeshBuilder.ENDS, vs, look.layer, look.tileU, look.tileV, look.tint, look.turned, look.glow, ao,
    )

    /** All six sides, or fewer. */
    fun block(
        lat0: Float, lat1: Float, out0: Float, out1: Float, y0: Float, y1: Float, look: Look,
        sides: Int = ALL, side: Look = look, ao: Occlusion? = null,
    ) {
        if (sides and FRONT != 0) front(lat0, lat1, y0, y1, out1, look, ao = ao)
        if (sides and BACK != 0) back(lat0, lat1, y0, y1, out0, look, ao = ao)
        if (sides and TOP != 0) top(lat0, lat1, out0, out1, y1, side)
        if (sides and BOTTOM != 0) bottom(lat0, lat1, out0, out1, y0, side)
        if (sides and RIGHT != 0) right(lat1, out0, out1, y0, y1, side, ao = ao)
        if (sides and LEFT != 0) left(lat0, out0, out1, y0, y1, side, ao = ao)
    }

    /** An upright tube with [n] sides whose radius follows [profile] (y, radius pairs), smoothly shaded. */
    fun lathe(lat: Float, out: Float, profile: FloatArray, n: Int, look: Look) {
        val c = FloatArray(n + 1); val s = FloatArray(n + 1)
        for (i in 0..n) {
            val a = (i * 2 * Math.PI / n).toFloat()
            c[i] = cos(a); s[i] = sin(a)
        }
        for (k in 0 until profile.size / 2 - 1) {
            val ya = profile[k * 2]; val ra = profile[k * 2 + 1]
            val yb = profile[k * 2 + 2]; val rb = profile[k * 2 + 3]
            val rise = yb - ya; val run = ra - rb
            val l = sqrt(rise * rise + run * run)
            if (l < 1e-6f) continue
            // The outline's normal, outward and up.
            val no = rise / l; val ny = run / l
            for (i in 0 until n) {
                val xs = floatArrayOf(s[i] * ra, s[i + 1] * ra, s[i + 1] * rb, s[i] * rb)
                val zs = floatArrayOf(c[i] * ra, c[i + 1] * ra, c[i + 1] * rb, c[i] * rb)
                mesh.quad(4) { v ->
                    val j = if (v == 1 || v == 2) i + 1 else i
                    val la = lat + xs[v]; val o = out + zs[v]
                    val nl = s[j] * no; val nz = c[j] * no
                    mesh.corner(
                        wx(la, o), y + if (v >= 2) yb else ya, wz(la, o),
                        sx * nl + ox * nz, ny, sz * nl + oz * nz,
                        j * 2f / n, (if (v >= 2) yb else ya) * 2f, look,
                    )
                }
            }
        }
    }

    companion object {
        const val FRONT = 1
        const val BACK = 2
        const val TOP = 4
        const val BOTTOM = 8
        const val RIGHT = 16
        const val LEFT = 32
        const val ALL = 63
    }
}

internal fun near(a: Float, b: Float, e: Float = 1e-3f): Boolean = abs(a - b) < e
