package app.finlet.store3d

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Column-major 4x4 matrices in plain float arrays. Nothing here allocates. */
internal object Mat4 {
    fun identity(out: FloatArray) {
        out.fill(0f)
        out[0] = 1f; out[5] = 1f; out[10] = 1f; out[15] = 1f
    }

    /** A right-handed perspective with the usual -1..1 clip depth. */
    fun perspective(out: FloatArray, fovYDegrees: Float, aspect: Float, near: Float, far: Float) {
        val f = 1f / tan(Math.toRadians(fovYDegrees / 2.0)).toFloat()
        out.fill(0f)
        out[0] = f / aspect
        out[5] = f
        out[10] = (far + near) / (near - far)
        out[11] = -1f
        out[14] = 2f * far * near / (near - far)
    }

    /** World to camera. Yaw 0 looks along -Z, positive yaw turns left, positive pitch looks up. */
    fun view(out: FloatArray, x: Float, y: Float, z: Float, yaw: Float, pitch: Float) {
        val cy = cos(yaw); val sy = sin(yaw)
        val cp = cos(pitch); val sp = sin(pitch)
        // Rows are the camera's right, up and back vectors.
        val rx = cy; val ry = 0f; val rz = -sy
        val ux = sy * sp; val uy = cp; val uz = cy * sp
        val bx = sy * cp; val by = -sp; val bz = cy * cp
        out[0] = rx; out[4] = ry; out[8] = rz; out[12] = -(rx * x + ry * y + rz * z)
        out[1] = ux; out[5] = uy; out[9] = uz; out[13] = -(ux * x + uy * y + uz * z)
        out[2] = bx; out[6] = by; out[10] = bz; out[14] = -(bx * x + by * y + bz * z)
        out[3] = 0f; out[7] = 0f; out[11] = 0f; out[15] = 1f
    }

    /** out = a * b. [out] must be neither. */
    fun multiply(out: FloatArray, a: FloatArray, b: FloatArray) {
        for (c in 0..3) {
            val b0 = b[c * 4]; val b1 = b[c * 4 + 1]; val b2 = b[c * 4 + 2]; val b3 = b[c * 4 + 3]
            for (r in 0..3) {
                out[c * 4 + r] = a[r] * b0 + a[4 + r] * b1 + a[8 + r] * b2 + a[12 + r] * b3
            }
        }
    }

    /**
     * A model matrix for a box: scale, then lean back, then yaw, then move.
     * The same order as the instanced shader's.
     */
    fun box(
        out: FloatArray, x: Float, y: Float, z: Float, yaw: Float, lean: Float,
        width: Float, height: Float, depth: Float,
    ) {
        val cy = cos(yaw); val sy = sin(yaw)
        val cl = cos(lean); val sl = sin(lean)
        // local y -> (y*cl, -y*sl) in (y, z): the top tips away from the viewer.
        out[0] = cy * width; out[1] = 0f; out[2] = -sy * width; out[3] = 0f
        out[4] = -sy * sl * height; out[5] = cl * height; out[6] = -cy * sl * height; out[7] = 0f
        out[8] = sy * cl * depth; out[9] = sl * depth; out[10] = cy * cl * depth; out[11] = 0f
        out[12] = x; out[13] = y; out[14] = z; out[15] = 1f
    }

    /** Transforms a point, writing clip x, y, z, w to [out]. */
    fun transform(out: FloatArray, m: FloatArray, x: Float, y: Float, z: Float) {
        for (r in 0..3) out[r] = m[r] * x + m[4 + r] * y + m[8 + r] * z + m[12 + r]
    }
}

/** The six planes of a view-projection matrix, pointing inward. */
internal class Frustum {
    private val planes = FloatArray(24)

    fun set(vp: FloatArray) {
        for (i in 0..2) {
            for (c in 0..3) {
                val w = vp[c * 4 + 3]
                val v = vp[c * 4 + i]
                planes[i * 8 + c] = w + v
                planes[i * 8 + 4 + c] = w - v
            }
        }
    }

    /** False only when the box is certainly outside. */
    fun mayIntersect(
        minX: Float, minY: Float, minZ: Float, maxX: Float, maxY: Float, maxZ: Float,
    ): Boolean {
        var i = 0
        while (i < 24) {
            val a = planes[i]; val b = planes[i + 1]; val c = planes[i + 2]
            val px = if (a >= 0f) maxX else minX
            val py = if (b >= 0f) maxY else minY
            val pz = if (c >= 0f) maxZ else minZ
            if (a * px + b * py + c * pz + planes[i + 3] < 0f) return false
            i += 4
        }
        return true
    }
}
