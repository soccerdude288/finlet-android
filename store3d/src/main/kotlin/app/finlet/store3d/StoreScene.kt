package app.finlet.store3d

/*
 * What the renderer draws, as plain immutable data.
 *
 * Units are metres, +Y is up. A yaw of 0 makes an object face +Z and a camera
 * look along -Z, so a camera and a shelf with the same yaw look straight at
 * each other; a positive yaw turns left (counter-clockwise seen from above).
 * Colours are 0xRRGGBB or 0xAARRGGBB (alpha ignored).
 *
 * The renderer decides nothing about layout: what is not in the scene is not
 * drawn, and a StoreScene can be built and kept on any thread.
 */

/** A whole store. Positions in [boxes] are stable: their index is the box's handle in [StoreView]. */
public class StoreScene(
    public val room: Room,
    shelves: List<Shelf>,
    boxes: List<Box>,
    signs: List<Sign> = emptyList(),
    fixtures: List<Fixture> = emptyList(),
    lights: List<CeilingLight> = emptyList(),
    public val palette: StorePalette = StorePalette(),
) {
    public val shelves: List<Shelf> = shelves.toList()
    public val boxes: List<Box> = boxes.toList()
    public val signs: List<Sign> = signs.toList()
    public val fixtures: List<Fixture> = fixtures.toList()

    /** Ceiling panels. Empty means the renderer lays out a regular grid. */
    public val lights: List<CeilingLight> = lights.toList()

    init {
        require(room.maxX > room.minX && room.maxZ > room.minZ && room.height > 0f) { "empty room" }
        for (box in this.boxes) {
            require(box.shelf in -1 until this.shelves.size) { "box ${box.id} names shelf ${box.shelf}" }
        }
    }

    private val indexById: Map<String, Int> by lazy {
        HashMap<String, Int>(this.boxes.size * 2).also { map ->
            this.boxes.forEachIndexed { i, b -> map.putIfAbsent(b.id, i) }
        }
    }

    /** The index of the box with this id, or -1. */
    public fun indexOfBox(id: String): Int = indexById[id] ?: -1
}

/** The shell: floor at y = 0, ceiling at [height]. */
public data class Room(
    public val minX: Float,
    public val minZ: Float,
    public val maxX: Float,
    public val maxZ: Float,
    public val height: Float,
)

/**
 * One bay of shelving.
 *
 * ([x], [z]) is the middle of its display face at floor level, [yaw] the way
 * that face looks. The carcass goes [depth] back from the face; the boards
 * stick out [shelfDepth] in front of it.
 */
public data class Shelf(
    public val x: Float,
    public val z: Float,
    public val yaw: Float,
    public val width: Float,
    public val height: Float,
    public val depth: Float,
    /** How far the boards reach in front of the display face. */
    public val shelfDepth: Float = 0.2f,
    /** Height of each board's top above the floor, ascending. */
    public val boards: List<Float>,
    /** The glowing line along the header. 0 for a neutral warm one. */
    public val accent: Int = 0,
)

/**
 * A movie case. ([x], [y], [z]) is its centre, [yaw] the way the cover looks,
 * [lean] how far it leans back (radians, 0 to about 0.5). [shelf] is the index
 * of the bay it belongs to and is culled with, or -1 for a loose box.
 */
public data class Box(
    public val id: String,
    public val title: String,
    public val x: Float,
    public val y: Float,
    public val z: Float,
    public val yaw: Float,
    public val shelf: Int,
    public val width: Float = 0.28f,
    public val height: Float = 0.40f,
    public val depth: Float = 0.05f,
    public val lean: Float = 0f,
    /** The case's colour until art arrives; 0 picks one from the id. */
    public val color: Int = 0,
)

/** A lightbox sign. ([x], [y], [z]) is its centre. With [rods] it hangs from the ceiling. */
public data class Sign(
    public val text: String,
    public val x: Float,
    public val y: Float,
    public val z: Float,
    public val yaw: Float,
    public val width: Float,
    public val height: Float,
    public val color: Int,
    public val rods: Boolean = true,
    /** Lit and lettered on both sides. */
    public val twoSided: Boolean = false,
)

/** A lamp panel in the ceiling. */
public data class CeilingLight(
    public val x: Float,
    public val z: Float,
    public val width: Float = 1.2f,
    public val depth: Float = 0.4f,
    public val strength: Float = 1f,
)

/**
 * Furniture and openings. ([x], [y], [z]) is the middle of the bottom, [yaw]
 * the way it faces. A [FixtureKind.DOORWAY] or [FixtureKind.WINDOW] must lie on
 * a wall of the room and cuts a hole in it; the evening street is behind it.
 */
public data class Fixture(
    public val kind: FixtureKind,
    public val x: Float,
    public val y: Float,
    public val z: Float,
    public val yaw: Float,
    public val width: Float,
    public val height: Float,
    public val depth: Float,
)

public enum class FixtureKind { DOORWAY, WINDOW, CHECKOUT, CART, TELEVISION, GUMBALL, PLANT, MAT }

/** The store's colours. The defaults are the house look. */
public data class StorePalette(
    public val paint: Int = 0xE6D3B3,
    public val wainscot: Int = 0x6A4468,
    public val stripeA: Int = 0xD9643A,
    public val stripeB: Int = 0xE3A63B,
    public val wood: Int = 0xC99A60,
    public val panel: Int = 0x4A3450,
    public val trim: Int = 0x1E1822,
    public val ceiling: Int = 0xD8CBB4,
    public val counter: Int = 0x1F6A68,
    public val glow: Int = 0xFFC46B,
)
