package app.finlet.core.store

import kotlin.math.exp
import kotlinx.serialization.Serializable

/**
 * Where the visitor is. Back steps INSPECT -> BROWSE -> WALK -> out of the
 * store; it closes DIRECTORY to whatever opened it and ends TRAVEL where you
 * stand.
 */
enum class StoreMode {
    /** Up/Down walk, Left/Right turn. OK browses the highlighted box's shelf. */
    WALK,

    /** Feet planted: arrows move box to box. OK picks the box up. */
    BROWSE,

    /** A box in hand: Left/Right turn it over, Up/Down choose an action, OK does it. */
    INSPECT,

    /** The section list is open over the store. */
    DIRECTORY,

    /** Being taken to a section. */
    TRAVEL,
}

/** What OK does with the box in hand. */
enum class StoreAction { PLAY, DETAILS }

enum class TravelStyle {
    /** Walked when it is short, faded when it is far. */
    AUTO,
    WALKED,
    FADED,
}

/** Something the screen may want to act on, announce or make a sound for. */
sealed interface StoreEvent {
    data class ModeChanged(val from: StoreMode, val to: StoreMode) : StoreEvent

    /** WALK only; null when nothing is in front. */
    data class HighlightChanged(val itemId: String?) : StoreEvent

    /** BROWSE moved to another box. */
    data class SelectionChanged(val itemId: String) : StoreEvent

    /** BROWSE ran out of shelf that way. */
    data class ShelfEdge(val key: StoreKey) : StoreEvent
    data class PickedUp(val itemId: String) : StoreEvent
    data class PutBack(val itemId: String) : StoreEvent
    data class TurnedOver(val showingBack: Boolean) : StoreEvent
    data class ActionChanged(val action: StoreAction) : StoreEvent

    /** The caller still asks the parental gate before it plays. */
    data class Play(val itemId: String) : StoreEvent

    /** Park the store, then open Detail. */
    data class OpenDetails(val itemId: String) : StoreEvent

    /** Walked into something with no way round. */
    data object Bumped : StoreEvent
    data class DirectoryMoved(val index: Int) : StoreEvent
    data class TravelStarted(val section: StoreSection, val style: TravelStyle) : StoreEvent
    data class Arrived(val section: StoreSection) : StoreEvent
    data object TravelCancelled : StoreEvent
    data object LeaveStore : StoreEvent
}

/** Comfort settings; the defaults suit a grown-up on a sofa. */
data class StoreComfort(
    /** Multiplies walking speed, held or tapped. */
    val walkScale: Float = 1f,
    /** Multiplies turning speed. A tap still turns the same angle. */
    val turnScale: Float = 1f,
    /** No glides and no walked travel: the camera cuts, and travel fades. */
    val reduceMotion: Boolean = false,
    /** The box in hand sits this far right of centre (m; negative is left). */
    val inspectOffsetX: Float = 0f,
)

/** Camera for one frame. Vertical field of view in degrees. */
class CameraPose {
    @JvmField var x = 0f
    @JvmField var y = 0f
    @JvmField var z = 0f
    @JvmField var yaw = 0f
    @JvmField var pitch = 0f
    @JvmField var fov = 0f
}

/**
 * The box that is off its shelf this frame, if any. Orientation is
 * `Ry(yaw) * Rx(pitch) * Ry(turn)` of a box whose cover faces +Z.
 */
class HeldBox {
    /** Slot index, or -1 when every box is on its shelf. */
    @JvmField var slot = -1
    @JvmField var x = 0f
    @JvmField var y = 0f
    @JvmField var z = 0f
    @JvmField var yaw = 0f
    @JvmField var pitch = 0f
    @JvmField var turn = 0f

    /** 0 on the shelf, 1 in the hand. */
    @JvmField var progress = 0f
}

/**
 * Critically damped spring in closed form: exact for any step, keeps its speed
 * when the target moves, and never overshoots from rest.
 */
internal class Spring {
    @JvmField var value = 0f
    @JvmField var velocity = 0f
    @JvmField var target = 0f

    fun snap(to: Float) {
        value = to
        target = to
        velocity = 0f
    }

    fun step(omega: Float, decay: Float, dt: Float) {
        val x = value - target
        if (x == 0f && velocity == 0f) return
        val c = velocity + omega * x
        value = target + (x + c * dt) * decay
        velocity = (velocity - omega * c * dt) * decay
        if (value - target < REST && target - value < REST && velocity < REST && -velocity < REST) {
            value = target
            velocity = 0f
        }
    }

    val atRest: Boolean get() = value == target && velocity == 0f

    companion object {
        private const val REST = 2e-5f
        fun decay(omega: Float, dt: Float): Float = exp(-omega * dt)
    }
}

/**
 * Everything needed to come back to the same spot: from [StoreController.park],
 * to [StoreController.restore]. Holds item ids, so it must not outlive the
 * session that made it.
 */
@Serializable
data class StoreParked(
    val contentHash: Long,
    val layoutKey: Long,
    val mode: StoreMode,
    val returnMode: StoreMode,
    val x: Float,
    val z: Float,
    val yaw: Float,
    val selectedId: String?,
    val highlightedId: String?,
    val heldId: String?,
    val rowY: Float,
    val column: Float,
    val action: StoreAction,
    val showingBack: Boolean,
    val directoryIndex: Int,
    val fade: Float,
    val fadingIn: Boolean,
    val glide: Float,
    /** value, velocity, target for every spring. */
    val springs: List<Float>,
    /** The last drawn tick and the fraction of the next one. */
    val previous: List<Float>,
    val clock: Double,
    val ticks: Int,
    /** Carried over to a store laid out again around the visitor ([movedTo]): what is in hand stays there. */
    val moved: Boolean = false,
)
