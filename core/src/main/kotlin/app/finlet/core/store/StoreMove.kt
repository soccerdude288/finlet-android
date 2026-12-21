package app.finlet.core.store

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * This visit, parked in [from], as it goes on in [to]: the same shop laid out
 * again after a title came or went. [StoreController.restore] then finds the
 * visitor with the same title in front of them, or with its neighbour when the
 * title itself is gone.
 *
 * Every box may have moved along by a place. So a visitor who is walking keeps
 * their spot by the nearest title still stocked, not by the floor.
 */
fun StoreParked.movedTo(from: VideoStore, to: VideoStore): StoreParked {
    if (from.blueprint.contentHash == to.blueprint.contentHash && from.world.layoutKey == to.world.layoutKey) return this
    val browsed = selectedId
    if (browsed != null) {
        if (to.world.slotIndex(browsed) >= 0) return copy(moved = true)
        val was = from.world.slotIndex(browsed)
        val next = if (was < 0) -1 else from.nearestStocked(to, from.world.slotX(was), from.world.slotY(was), from.world.slotZ(was), was)
        if (next < 0) return copy(selectedId = null, highlightedId = null, heldId = null)
        val id = from.blueprint.layout.slots[next].itemId
        return copy(
            selectedId = id, highlightedId = id, heldId = null, showingBack = false,
            mode = if (mode == StoreMode.INSPECT) StoreMode.BROWSE else mode,
            returnMode = if (returnMode == StoreMode.INSPECT) StoreMode.BROWSE else returnMode,
        )
    }
    if (!x.isFinite() || !z.isFinite() || !yaw.isFinite()) return this
    val seen = highlightedId?.takeIf { to.world.slotIndex(it) >= 0 }?.let { from.world.slotIndex(it) } ?: -1
    val old = if (seen >= 0) seen else from.nearestStocked(to, x, StoreWalkParams.EYE_HEIGHT, z, -1)
    if (old < 0) return copy(highlightedId = null)
    val id = from.blueprint.layout.slots[old].itemId
    val new = to.world.slotIndex(id)
    val dx = x - from.world.slotX(old)
    val dz = z - from.world.slotZ(old)
    // Out on the open floor, where no one shelf says where they are.
    if (dx * dx + dz * dz > BY_SHELF * BY_SHELF) return copy(highlightedId = id.takeIf { seen >= 0 })
    val turn = ShelfMap.yawToward(to.world.facingX(new), to.world.facingZ(new)) -
        ShelfMap.yawToward(from.world.facingX(old), from.world.facingZ(old))
    val c = cos(turn)
    val s = sin(turn)
    // Yaw turns left seen from above: x' = x cos + z sin, z' = z cos - x sin.
    val nx = to.world.slotX(new) + dx * c + dz * s
    val nz = to.world.slotZ(new) + dz * c - dx * s
    if (to.world.isClear(nx, nz, StoreController.RADIUS)) {
        return copy(x = nx, z = nz, yaw = StoreWalkMath.wrappedYaw(yaw + turn), highlightedId = id)
    }
    val fx = to.world.slotX(new) + to.world.facingX(new) * StoreLayoutSolver.SPAWN_OFFSET
    val fz = to.world.slotZ(new) + to.world.facingZ(new) * StoreLayoutSolver.SPAWN_OFFSET
    if (!to.world.isClear(fx, fz, StoreController.RADIUS)) return copy(highlightedId = id)
    return copy(
        x = fx, z = fz, yaw = ShelfMap.yawToward(-to.world.facingX(new), -to.world.facingZ(new)), highlightedId = id,
    )
}

/** The nearest slot here whose title [to] stocks too; of two as near, the one on [besides]' own shelf. -1 for none. */
private fun VideoStore.nearestStocked(to: VideoStore, x: Float, y: Float, z: Float, besides: Int): Int {
    var best = -1
    var bestDistance = Float.MAX_VALUE
    for (i in 0 until world.slotCount) {
        if (i == besides || to.world.slotIndex(blueprint.layout.slots[i].itemId) < 0) continue
        val dx = world.slotX(i) - x
        val dy = world.slotY(i) - y
        val dz = world.slotZ(i) - z
        var d = dx * dx + dy * dy + dz * dz
        // The back of the same shelf is near, and a walk away.
        if (besides >= 0 && shelves.run(i) != shelves.run(besides)) d += ELSEWHERE
        if (besides >= 0 && abs(dy) > 0.01f) d += OTHER_ROW
        if (d < bestDistance) {
            bestDistance = d
            best = i
        }
    }
    return best
}

private const val BY_SHELF = 4f
private const val ELSEWHERE = 25f
private const val OTHER_ROW = 0.05f
