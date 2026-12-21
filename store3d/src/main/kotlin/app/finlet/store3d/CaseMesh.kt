package app.finlet.store3d

/**
 * The movie case, as a unit cube: 7 floats a vertex (position, jacket u and v,
 * shade, plastic). The near one has a bevelled plastic rim around the cover;
 * the far one is four bare sides. Both face +Z.
 */
internal class CaseMesh(val vertices: FloatArray, val indices: ShortArray, val backStart: Int) {
    val mainCount: Int get() = backStart
    val backCount: Int get() = indices.size - backStart

    companion object {
        const val FLOATS = 7
        private val SPINE = TextureBudget.BASE.spine.toFloat() / TextureBudget.BASE.width

        fun far(): CaseMesh = Build().apply {
            front(0.5f, 0.5f, 0.5f)
            sides(0.5f)
        }.done()

        fun near(): CaseMesh = Build().apply {
            val ix = 0.5f - 0.020f
            val iy = 0.5f - 0.014f
            front(ix, iy, 0.5f)
            rim(ix, iy)
            sides(0.40f)
        }.done()
    }

    private class Build {
        private val v = ArrayList<Float>()
        private val i = ArrayList<Short>()
        private var back = -1

        private fun vertex(x: Float, y: Float, z: Float, u: Float, t: Float, shade: Float, plastic: Float) {
            v.add(x); v.add(y); v.add(z); v.add(u); v.add(t); v.add(shade); v.add(plastic)
        }

        private fun quad() {
            val n = v.size / FLOATS - 4
            for (k in intArrayOf(0, 1, 2, 0, 2, 3)) i.add((n + k).toShort())
        }

        fun front(hx: Float, hy: Float, z: Float) {
            // A touch darker at the foot, where the case stands on the board.
            vertex(-hx, -hy, z, SPINE, 1f, 0.90f, 0f)
            vertex(hx, -hy, z, 1f, 1f, 0.90f, 0f)
            vertex(hx, hy, z, 1f, 0f, 1.03f, 0f)
            vertex(-hx, hy, z, SPINE, 0f, 1.03f, 0f)
            quad()
        }

        fun rim(ix: Float, iy: Float) {
            val o = 0.5f
            val zo = 0.40f
            fun side(ax: Float, ay: Float, bx: Float, by: Float, shade: Float) {
                // Outer edge a-b, inner edge the same corners pulled in.
                val sx = ix / o; val sy = iy / o
                vertex(ax, ay, zo, 0f, 0f, shade * 0.8f, 1f)
                vertex(bx, by, zo, 0f, 0f, shade * 0.8f, 1f)
                vertex(bx * sx, by * sy, 0.5f, 0f, 0f, shade, 1f)
                vertex(ax * sx, ay * sy, 0.5f, 0f, 0f, shade, 1f)
                quad()
            }
            side(-o, -o, o, -o, 0.7f)
            side(o, -o, o, o, 1.3f)
            side(o, o, -o, o, 2.6f)
            side(-o, o, -o, -o, 1.5f)
        }

        fun sides(zf: Float) {
            val o = 0.5f
            // Spine, on the viewer's left.
            vertex(-o, -o, -o, 0f, 1f, 0.50f, 0f)
            vertex(-o, -o, zf, SPINE, 1f, 0.62f, 0f)
            vertex(-o, o, zf, SPINE, 0f, 0.74f, 0f)
            vertex(-o, o, -o, 0f, 0f, 0.60f, 0f)
            quad()
            vertex(o, -o, zf, 0f, 0f, 0.8f, 1f)
            vertex(o, -o, -o, 0f, 0f, 0.6f, 1f)
            vertex(o, o, -o, 0f, 0f, 0.8f, 1f)
            vertex(o, o, zf, 0f, 0f, 1.1f, 1f)
            quad()
            vertex(-o, o, zf, 0f, 0f, 2.2f, 1f)
            vertex(o, o, zf, 0f, 0f, 2.2f, 1f)
            vertex(o, o, -o, 0f, 0f, 1.0f, 1f)
            vertex(-o, o, -o, 0f, 0f, 1.0f, 1f)
            quad()
            vertex(-o, -o, -o, 0f, 0f, 0.4f, 1f)
            vertex(o, -o, -o, 0f, 0f, 0.4f, 1f)
            vertex(o, -o, zf, 0f, 0f, 0.4f, 1f)
            vertex(-o, -o, zf, 0f, 0f, 0.4f, 1f)
            quad()
            back = i.size
            // Only drawn for a case being turned over. Its art is the cover part of its own layer.
            val hx = 0.5f - 0.02f; val hy = 0.5f - 0.014f
            vertex(o, -o, -o, 0f, 0f, 1f, 1f)
            vertex(-o, -o, -o, 0f, 0f, 1f, 1f)
            vertex(-o, o, -o, 0f, 0f, 1.4f, 1f)
            vertex(o, o, -o, 0f, 0f, 1.4f, 1f)
            quad()
            val z = -0.5f - 0.012f
            vertex(hx, -hy, z, SPINE, 1f, 1f, 0f)
            vertex(-hx, -hy, z, 1f, 1f, 1f, 0f)
            vertex(-hx, hy, z, 1f, 0f, 1f, 0f)
            vertex(hx, hy, z, SPINE, 0f, 1f, 0f)
            quad()
        }

        fun done() = CaseMesh(v.toFloatArray(), i.toShortArray(), back)
    }
}
