package app.finlet.core.store

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The store's coordinates: metres, +Y up, the floor at y = 0. The back wall is
 * z = 0 and z grows toward the front door; x grows east. Yaw 0 looks down -Z
 * and a positive yaw turns LEFT. Positive pitch looks up.
 *
 * [Vec3] and [Box3] describe the solved store. The per-frame code (walking,
 * picking, the controller) works on plain floats instead and allocates nothing.
 */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)
    infix fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z
    val lengthSquared: Float get() = this dot this
    val length: Float get() = sqrt(lengthSquared)
    fun absolute() = Vec3(abs(x), abs(y), abs(z))

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
    }
}

/** Axis-aligned box: the only collision and picking primitive. */
data class Box3(val min: Vec3, val max: Vec3) {
    val center: Vec3 get() = (min + max) * 0.5f
    val size: Vec3 get() = max - min

    fun contains(p: Vec3): Boolean =
        p.x >= min.x && p.x <= max.x &&
            p.y >= min.y && p.y <= max.y &&
            p.z >= min.z && p.z <= max.z
}
