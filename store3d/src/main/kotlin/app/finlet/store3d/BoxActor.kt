package app.finlet.store3d

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tan

/** The camera a frame is drawn with. */
internal class CameraPose {
    var x = 0f
    var y = 1.55f
    var z = 0f
    var yaw = 0f
    var pitch = 0f
    var fov = 60f

    fun set(o: CameraPose) {
        x = o.x; y = o.y; z = o.z; yaw = o.yaw; pitch = o.pitch; fov = o.fov
    }

    fun same(o: CameraPose): Boolean =
        x == o.x && y == o.y && z == o.z && yaw == o.yaw && pitch == o.pitch && fov == o.fov
}

/**
 * One case that is out of the batch: highlighted, held in front of the camera,
 * or on its way back. Pure motion, no GL.
 */
internal class BoxActor {
    var box: Int = -1
    /** 0 on the shelf, 1 nudged out. */
    var lift = 0f
    /** 0 on the shelf, 1 in the hand. */
    var held = 0f
    /** 0 cover, 1 back. */
    var turned = 0f
    var wantLift = false
    var wantHeld = false
    var wantBack = false

    // The pose worked out by place().
    var x = 0f
    var y = 0f
    var z = 0f
    var yaw = 0f
    var lean = 0f
    var scale = 1f

    val idle: Boolean get() = !wantLift && !wantHeld && lift == 0f && held == 0f

    fun start(b: Int) {
        box = b
        lift = 0f; held = 0f; turned = 0f
        wantLift = false; wantHeld = false; wantBack = false
    }

    /** Moves on by [dt] seconds. True while it is still moving. */
    fun step(dt: Float): Boolean {
        lift = approach(lift, if (wantLift) 1f else 0f, dt, 13f)
        // The hand moves at a steady rate and is eased when placed.
        held = toward(held, if (wantHeld) 1f else 0f, dt / if (wantHeld) 0.62f else 0.46f)
        turned = toward(turned, if (wantBack && wantHeld) 1f else 0f, dt / 0.50f)
        return lift != (if (wantLift) 1f else 0f) || held != (if (wantHeld) 1f else 0f) ||
            turned != (if (wantBack && wantHeld) 1f else 0f)
    }

    /**
     * Works out where the case is. [d] is its instance data at [o]; [shift] is
     * where the hand holds it across the screen (-1 left edge, 1 right edge).
     */
    fun place(d: FloatArray, o: Int, camera: CameraPose, aspect: Float, shift: Float, fill: Float) {
        val cosYaw = d[o + 4]; val sinYaw = d[o + 5]
        val shelfYaw = kotlin.math.atan2(sinYaw, cosYaw)
        val h = d[o + 7]
        val out = 0.055f * lift + 0.30f * smooth(held / 0.40f)
        val ax = d[o] + sinYaw * out
        val ay = d[o + 1] + 0.012f * lift
        val az = d[o + 2] + cosYaw * out
        val t = smooth((held - 0.18f) / 0.82f)
        val half = tan(camera.fov * PI.toFloat() / 360f)
        // Sized by height, but never wider than its share of the screen.
        val distance = maxOf(h / (2f * half * fill), d[o + 3] / (2f * half * aspect * 0.5f))
        val side = shift * half * aspect * distance
        val cy = cos(camera.yaw); val sy = sin(camera.yaw)
        val cp = cos(camera.pitch); val sp = sin(camera.pitch)
        val bx = camera.x - sy * cp * distance + cy * side
        val by = camera.y + sp * distance
        val bz = camera.z - cy * cp * distance - sy * side
        x = ax + (bx - ax) * t
        y = ay + (by - ay) * t + 0.06f * sin(t * PI.toFloat())
        z = az + (bz - az) * t
        var turn = camera.yaw - shelfYaw
        while (turn > PI) turn -= 2 * PI.toFloat()
        while (turn < -PI) turn += 2 * PI.toFloat()
        val spin = smooth(turned) * PI.toFloat()
        // Square to the screen, which keeps a case held to one side a true
        // rectangle (turned to the eye it keystones); the cover a touch off, for life.
        val pose = 0.07f * (1f - smooth(turned)) * t
        yaw = shelfYaw + (turn + pose) * t + spin
        lean = d[o + 6] * (1 - 0.6f * lift) * (1 - t) + (-camera.pitch * cos(spin)) * t
        scale = 1f + 0.05f * lift * (1f - t)
    }

    companion object {
        /** A step long enough to end any motion. */
        const val AT_ONCE = 5f

        fun smooth(v: Float): Float {
            val t = v.coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        fun approach(v: Float, to: Float, dt: Float, rate: Float): Float {
            val n = to + (v - to) * exp(-dt * rate)
            return if (kotlin.math.abs(n - to) < 0.004f) to else n
        }

        fun toward(v: Float, to: Float, by: Float): Float =
            if (v < to) minOf(to, v + by) else maxOf(to, v - by)
    }
}
