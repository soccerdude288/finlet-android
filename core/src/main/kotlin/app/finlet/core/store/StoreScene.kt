package app.finlet.core.store

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Everything a renderer needs to draw a store, as plain data. Nothing here
 * knows about OpenGL or Android. Colours are 0xRRGGBB, sRGB. Metres, and the
 * axes of [Vec3].
 *
 * The store is told twice on purpose: [fixtures] and [room] say what each thing
 * is (for a renderer with its own models), and [parts] is the same furniture
 * already cut into axis-aligned pieces (for one that only draws boxes).
 */
data class StoreScene(
    val room: SceneRoom,
    /** In layout slot order: `boxes[i]` is slot i. */
    val boxes: List<SceneBox>,
    val fixtures: List<SceneFixture>,
    val parts: List<ScenePart>,
    val signs: List<SceneSign>,
    val lights: SceneLights,
    val spawn: ScenePose,
    /** Changes whenever the stock or its order does. */
    val contentHash: ULong,
)

data class SceneRoom(
    val bounds: Box3,
    val wallThickness: Float,
    /** The door's opening on the front wall; the wall behind stays solid. Null in an empty store. */
    val doorway: Box3?,
)

/** One box on its shelf. The cover is the +Z face of an unturned box. */
data class SceneBox(
    val itemId: String,
    val slot: Int,
    val center: Vec3,
    /** Turn about +Y that points the cover along the slot's facing. */
    val yaw: Float,
    val width: Float,
    val height: Float,
    val depth: Float,
    val section: StoreSection,
)

enum class SceneFixtureKind { SHELVING, CHECKOUT, RETURNS_CART, DOORWAY }

data class SceneFixture(
    val kind: SceneFixtureKind,
    val bounds: Box3,
    val facing: Vec3,
    /** SHELVING and a stocked cart: whose shelves these are. */
    val section: StoreSection?,
    /** Shelf board heights above the floor, ascending. */
    val shelves: List<Float>,
    /** The top of the unit; a header can rise above [bounds]. */
    val top: Float,
)

enum class SceneSurface(val color: Int, val glows: Boolean = false) {
    CARPET(0x1A2138),
    WALL(0xE0D9C9),
    CEILING(0xDBD9D1),
    SLATWALL(0x1C2645),
    WOOD(0xB38557),
    WOOD_UPRIGHT(0xB38557),
    CHARCOAL(0x1A1A1C),
    METAL(0xB8BABF),
    DARK_METAL(0x292B30),
    LAMINATE(0x216E6E),
    LAMP(0xFFF7E6, glows = true),
    LAMP_FRAME(0xB8BABF),
    HEADER_LIGHT(0xFFDB9E, glows = true),

    /** Header strip in its section's colour; see [ScenePart.color]. */
    ACCENT(0xFFDB9E, glows = true),
    GLASS(0x0D121A),
    NIGHT(0x080D1F, glows = true),
    SCREEN(0x4DD97A, glows = true),
}

/** One axis-aligned piece of furniture. */
data class ScenePart(
    val surface: SceneSurface,
    val box: Box3,
    val color: Int = surface.color,
    val bevel: Float = 0f,
)

/** An internally lit sign; [width] runs along the wall. */
data class SceneSign(
    val text: String,
    val color: Int,
    val center: Vec3,
    val facing: Vec3,
    val width: Float,
    val height: Float,
    val depth: Float,
    /** The section it names; null for "Checkout" and the like. */
    val section: StoreSection?,
    /** Two rods run up to this height when not null. */
    val hangTo: Float?,
)

data class SceneLights(
    /** Centres of the ceiling panels, 1.16 x 0.56 m, on the ceiling. */
    val panels: List<Vec3>,
    /** Direction the key light travels, unit length. */
    val keyDirection: Vec3,
    val keyColor: Int,
    /** Suggested floor light under panel p: 0.58 + 0.42 * max(exp(-d² / 1.6)). */
    val panelFalloff: Float,
    /** Suggested contact shade: 1 - 0.55 * exp(-d / [contactReach]) near a fixture. */
    val contactReach: Float,
)

data class ScenePose(val position: Vec3, val yaw: Float, val fov: Float)

/** Section colours: "Horror is the maroon sign". */
object StorePalette {
    const val TEAL = 0x216E6E
    const val MAROON = 0x8C2636
    const val CASE_BLACK = 0x0D0D0F
    const val HIGHLIGHT = 0xFFC75C

    fun sign(section: StoreSection): Int = when (section) {
        StoreSection.NEW_RELEASES -> 0xDB2E29
        StoreSection.RETURNS -> 0x667085
        StoreSection.KIDS -> 0xFA9E29
        StoreSection.HORROR -> 0x9E1F33
        StoreSection.ACTION -> 0xE65724
        StoreSection.SCI_FI_FANTASY -> 0x4D66DB
        StoreSection.COMEDY -> 0xF5C229
        StoreSection.THRILLER -> 0x754DB3
        StoreSection.ROMANCE -> 0xE66199
        StoreSection.DRAMA -> 0x249994
        StoreSection.DOCUMENTARY -> 0x5C9E5C
        StoreSection.CLASSICS -> 0xBD995C
        StoreSection.TV_SHOWS -> 0x33A8DB
        StoreSection.STAFF_PICKS -> 0x9E5CD1
        StoreSection.CATALOG -> 0x6B7A94
    }
}

/** Solved store -> [StoreScene]. The furniture's measurements are the Apple TV store's. */
object StoreSceneBuilder {
    private const val WALL_THICKNESS = 0.05f
    private const val UPRIGHT = 0.035f
    private const val SHELF_DEPTH = 0.27f
    private const val HEADER = 0.16f
    private const val KICK = 0.10f
    private const val SIGN_DEPTH = 0.07f

    fun build(store: VideoStore): StoreScene {
        val blueprint = store.blueprint
        val layout = blueprint.layout
        val out = Out()
        val bounds = layout.roomBounds
        room(bounds, out)
        val panels = panels(bounds, out)
        // Fixture bays are dressed as fixtures, not as shelving.
        val fixtureIndices = blueprint.fixtures.mapNotNull { it.colliderIndex }.toSet()
        for (placed in blueprint.sections) shelving(store, placed, fixtureIndices, out)
        for (placed in blueprint.sections) sectionSign(placed, layout, bounds.max.y, out)
        for (fixture in blueprint.fixtures) {
            when (fixture.kind) {
                FixtureKind.DOORWAY -> doorway(fixture, out)
                FixtureKind.CHECKOUT_COUNTER -> checkout(fixture, bounds.max.y, out)
                FixtureKind.RETURNS_CART -> cart(fixture, blueprint, out)
            }
        }
        val sections = arrayOfNulls<StoreSection>(layout.slots.size)
        for (placed in blueprint.sections) for (i in placed.slotRange) sections[i] = placed.section
        return StoreScene(
            room = SceneRoom(
                bounds,
                WALL_THICKNESS,
                blueprint.fixtures.firstOrNull { it.kind == FixtureKind.DOORWAY }?.box,
            ),
            boxes = layout.slots.mapIndexed { i, slot ->
                val size = slot.frame.size
                val sideways = abs(slot.facing.x) > abs(slot.facing.z)
                SceneBox(
                    itemId = slot.itemId,
                    slot = i,
                    center = slot.frame.center,
                    yaw = ShelfMap.yawToward(-slot.facing.x, -slot.facing.z),
                    width = if (sideways) size.z else size.x,
                    height = size.y,
                    depth = if (sideways) size.x else size.z,
                    section = sections[i] ?: StoreSection.CATALOG,
                )
            },
            fixtures = out.fixtures,
            parts = out.parts,
            signs = out.signs,
            lights = SceneLights(
                panels = panels,
                keyDirection = Vec3(3.5f, -5f, 2.5f).let { it * (1f / it.length) },
                keyColor = 0xFFF2DB,
                panelFalloff = 1.6f,
                contactReach = 0.30f,
            ),
            spawn = ScenePose(layout.spawnPosition, layout.spawnYaw, StoreController.FOV_WALK),
            contentHash = blueprint.contentHash,
        )
    }

    private class Out {
        val parts = ArrayList<ScenePart>()
        val fixtures = ArrayList<SceneFixture>()
        val signs = ArrayList<SceneSign>()
        val tops = HashMap<Int, Float>()

        fun add(surface: SceneSurface, min: Vec3, max: Vec3, bevel: Float = 0f, color: Int = surface.color) {
            parts.add(ScenePart(surface, Box3(min, max), color, bevel))
        }

        fun centered(
            surface: SceneSurface,
            w: Float, h: Float, d: Float,
            x: Float, y: Float, z: Float,
            bevel: Float = 0f,
        ) = add(
            surface,
            Vec3(x - w / 2, y - h / 2, z - d / 2),
            Vec3(x + w / 2, y + h / 2, z + d / 2),
            bevel,
        )
    }

    private fun room(b: Box3, out: Out) {
        val lo = b.min
        val hi = b.max
        val t = WALL_THICKNESS
        out.add(SceneSurface.CARPET, Vec3(lo.x - t, lo.y - 0.05f, lo.z - t), Vec3(hi.x + t, lo.y, hi.z + t))
        out.add(SceneSurface.CEILING, Vec3(lo.x - t, hi.y, lo.z - t), Vec3(hi.x + t, hi.y + 0.05f, hi.z + t))
        out.add(SceneSurface.WALL, Vec3(lo.x, lo.y, lo.z - t / 2), Vec3(hi.x, hi.y, lo.z + t / 2))
        out.add(SceneSurface.WALL, Vec3(lo.x, lo.y, hi.z - t / 2), Vec3(hi.x, hi.y, hi.z + t / 2))
        out.add(SceneSurface.WALL, Vec3(lo.x - t / 2, lo.y, lo.z), Vec3(lo.x + t / 2, hi.y, hi.z))
        out.add(SceneSurface.WALL, Vec3(hi.x - t / 2, lo.y, lo.z), Vec3(hi.x + t / 2, hi.y, hi.z))
    }

    /** Fluorescent panels on a regular grid. */
    private fun panels(b: Box3, out: Out): List<Vec3> {
        val centers = ArrayList<Vec3>()
        val columns = max(1, round(b.size.x / 3.0f).toInt())
        val rows = max(1, round(b.size.z / 2.4f).toInt())
        val stepX = b.size.x / columns
        val stepZ = b.size.z / rows
        val y = b.max.y
        for (c in 0 until columns) {
            for (r in 0 until rows) {
                val x = b.min.x + stepX * (c + 0.5f)
                val z = b.min.z + stepZ * (r + 0.5f)
                out.add(
                    SceneSurface.LAMP_FRAME,
                    Vec3(x - 0.64f, y - 0.012f, z - 0.34f), Vec3(x + 0.64f, y, z + 0.34f),
                )
                out.add(
                    SceneSurface.LAMP,
                    Vec3(x - 0.58f, y - 0.018f, z - 0.28f), Vec3(x + 0.58f, y - 0.008f, z + 0.28f), 0.004f,
                )
                centers.add(Vec3(x, y, z))
            }
        }
        return centers
    }

    /** A bay's own axes: along the run, out of the shelf face, and up. */
    private class BayFrame(val box: Box3, val facing: Vec3) {
        val lateral = if (abs(facing.x) > abs(facing.z)) Vec3(0f, 0f, 1f) else Vec3(1f, 0f, 0f)
        val width = abs(box.size dot lateral)
        val depth = abs(box.size dot facing)
        private val face = (box.center + facing * (depth / 2)).let { Vec3(it.x, box.min.y, it.z) }

        fun piece(lat0: Float, lat1: Float, out0: Float, out1: Float, y0: Float, y1: Float): Pair<Vec3, Vec3> {
            val a = face + lateral * lat0 + facing * out0 + Vec3(0f, y0, 0f)
            val b = face + lateral * lat1 + facing * out1 + Vec3(0f, y1, 0f)
            return Vec3(min(a.x, b.x), min(a.y, b.y), min(a.z, b.z)) to
                Vec3(max(a.x, b.x), max(a.y, b.y), max(a.z, b.z))
        }
    }

    private fun shelving(store: VideoStore, placed: PlacedSection, fixtureIndices: Set<Int>, out: Out) {
        val layout = store.blueprint.layout
        val byBay = placed.slotRange.groupBy { store.bayOf(placed, it) }
        for ((n, bayIndex) in placed.bayIndices.withIndex()) {
            if (bayIndex in fixtureIndices) continue
            val slots = byBay[n] ?: continue
            val frame = BayFrame(layout.colliders[bayIndex], layout.slots[slots[0]].facing)
            val shelves = slots.map { round(layout.slots[it].frame.min.y * 100f) / 100f }.distinct().sorted()
            val contentTop = slots.maxOf { layout.slots[it].frame.max.y }
            val top = shelvingUnit(frame, shelves, contentTop, placed.section, out)
            out.tops[bayIndex] = top
            out.fixtures.add(
                SceneFixture(SceneFixtureKind.SHELVING, frame.box, frame.facing, placed.section, shelves, top),
            )
        }
    }

    private fun shelvingUnit(
        f: BayFrame,
        shelves: List<Float>,
        contentTop: Float,
        section: StoreSection,
        out: Out,
    ): Float {
        val half = f.width / 2
        val u = UPRIGHT
        val h = max(f.box.size.y, contentTop + 0.03f + HEADER)
        val back = -f.depth

        fun add(
            surface: SceneSurface,
            lat0: Float, lat1: Float, out0: Float, out1: Float, y0: Float, y1: Float,
            bevel: Float = 0f, color: Int = surface.color,
        ) {
            val (lo, hi) = f.piece(lat0, lat1, out0, out1, y0, y1)
            out.add(surface, lo, hi, bevel, color)
        }

        add(SceneSurface.SLATWALL, -(half - u), half - u, back, 0f, KICK, h - HEADER)
        add(SceneSurface.WOOD_UPRIGHT, -half, -half + u, back, SHELF_DEPTH + 0.02f, 0f, h, 0.008f)
        add(SceneSurface.WOOD_UPRIGHT, half - u, half, back, SHELF_DEPTH + 0.02f, 0f, h, 0.008f)
        add(SceneSurface.CHARCOAL, -(half - u), half - u, back, SHELF_DEPTH - 0.05f, 0f, KICK, 0.004f)
        add(SceneSurface.WOOD, -half, half, back, SHELF_DEPTH + 0.03f, h - HEADER, h, 0.01f)
        add(
            SceneSurface.ACCENT, -(half - 0.06f), half - 0.06f,
            SHELF_DEPTH + 0.03f, SHELF_DEPTH + 0.036f, h - 0.105f, h - 0.055f,
            color = StorePalette.sign(section),
        )
        for (y in shelves) {
            // The board stops behind the lip; coplanar fronts flicker.
            add(SceneSurface.WOOD, -(half - u), half - u, -0.01f, SHELF_DEPTH - 0.012f, y - 0.022f, y, 0.005f)
            add(
                SceneSurface.CHARCOAL, -(half - u), half - u,
                SHELF_DEPTH - 0.012f, SHELF_DEPTH, y - 0.022f, y + 0.028f, 0.003f,
            )
        }
        val lowest = shelves.first()
        if (lowest >= 0.55f) {
            add(SceneSurface.WOOD, -(half - u), half - u, 0f, SHELF_DEPTH - 0.012f, KICK, lowest - 0.022f, 0.006f)
        }
        return h
    }

    private fun sectionSign(placed: PlacedSection, layout: StoreLayout, ceiling: Float, out: Out) {
        val firstBay = placed.bayIndices.first()
        val height = 0.36f
        val y = max(placed.signPosition.y, out.tops[firstBay] ?: layout.colliders[firstBay].max.y) + 0.08f + height / 2
        val name = placed.section.displayName
        sign(
            text = if (placed.section == StoreSection.NEW_RELEASES) "★ $name ★" else name,
            color = StorePalette.sign(placed.section),
            center = Vec3(placed.signPosition.x, y, placed.signPosition.z),
            facing = layout.slots[placed.slotRange.first].facing,
            width = 1.6f, height = height,
            section = placed.section, hangTo = ceiling, out = out,
        )
    }

    private fun sign(
        text: String, color: Int, center: Vec3, facing: Vec3, width: Float, height: Float,
        section: StoreSection?, hangTo: Float?, out: Out,
    ) {
        out.signs.add(SceneSign(text, color, center, facing, width, height, SIGN_DEPTH, section, hangTo))
        val lateral = if (abs(facing.x) > abs(facing.z)) Vec3(0f, 0f, 1f) else Vec3(1f, 0f, 0f)
        val half = lateral * (width / 2) + facing.absolute() * (SIGN_DEPTH / 2) + Vec3(0f, height / 2, 0f)
        out.add(SceneSurface.CHARCOAL, center - half, center + half, 0.012f)
        if (hangTo == null) return
        for (side in -1..1 step 2) {
            val rod = center + lateral * (side * (width / 2 - 0.18f))
            out.add(
                SceneSurface.DARK_METAL,
                Vec3(rod.x - 0.006f, center.y + height / 2, rod.z - 0.006f),
                Vec3(rod.x + 0.006f, hangTo, rod.z + 0.006f),
            )
        }
    }

    private fun doorway(fixture: PlacedFixture, out: Out) {
        val b = fixture.box
        val c = b.center
        val w = b.size.x
        val h = b.size.y
        val wall = b.max.z
        val proud = wall - WALL_THICKNESS / 2 - 0.03f
        out.fixtures.add(SceneFixture(SceneFixtureKind.DOORWAY, b, fixture.facing, null, emptyList(), b.max.y))
        out.centered(
            SceneSurface.NIGHT, w - 0.12f, h - 0.08f, 0.004f,
            c.x, (h - 0.08f) / 2, wall - WALL_THICKNESS / 2 - 0.004f,
        )
        out.centered(SceneSurface.GLASS, w - 0.12f, h - 0.08f, 0.012f, c.x, (h - 0.08f) / 2, proud)
        out.centered(SceneSurface.DARK_METAL, 0.08f, h, 0.10f, b.min.x + 0.04f, h / 2, proud, 0.01f)
        out.centered(SceneSurface.DARK_METAL, 0.08f, h, 0.10f, b.max.x - 0.04f, h / 2, proud, 0.01f)
        out.centered(SceneSurface.DARK_METAL, w, 0.10f, 0.10f, c.x, h - 0.05f, proud, 0.01f)
        out.centered(SceneSurface.DARK_METAL, 0.06f, h - 0.08f, 0.10f, c.x, (h - 0.08f) / 2, proud, 0.01f)
        val leaf = (w - 0.21f) / 2
        for (side in -1..1 step 2) {
            out.centered(
                SceneSurface.METAL, leaf - 0.14f, 0.04f, 0.05f,
                c.x + side * (leaf / 2 + 0.02f), 0.98f, proud - 0.07f, 0.015f,
            )
        }
        out.centered(SceneSurface.CHARCOAL, w - 0.1f, 0.012f, 1.0f, c.x, 0.006f, wall - 0.6f, 0.004f)
        sign(
            "Be Kind · Rewind", StorePalette.MAROON, Vec3(c.x, h + 0.32f, proud - 0.04f), Vec3(0f, 0f, -1f),
            1.6f, 0.36f, null, null, out,
        )
    }

    private fun checkout(fixture: PlacedFixture, ceiling: Float, out: Out) {
        val b = fixture.box
        val c = b.center
        val s = b.size
        val f = fixture.facing.z
        val front = c.z + f * (s.z / 2)
        out.fixtures.add(SceneFixture(SceneFixtureKind.CHECKOUT, b, fixture.facing, null, emptyList(), b.max.y))
        out.centered(
            SceneSurface.LAMINATE, s.x, s.y - 0.16f, s.z - 0.06f, c.x, 0.10f + (s.y - 0.16f) / 2, c.z, 0.012f,
        )
        out.centered(SceneSurface.WOOD, s.x + 0.10f, 0.06f, s.z + 0.12f, c.x, s.y - 0.03f, c.z, 0.012f)
        out.centered(SceneSurface.CHARCOAL, s.x - 0.04f, 0.10f, s.z - 0.12f, c.x, 0.05f, c.z, 0.004f)
        out.centered(SceneSurface.WOOD, s.x - 0.06f, 0.05f, 0.012f, c.x, s.y * 0.62f, front + f * 0.006f)
        val x = c.x - s.x / 4
        out.centered(SceneSurface.CHARCOAL, 0.36f, 0.10f, 0.32f, x, s.y + 0.05f, c.z, 0.015f)
        out.centered(SceneSurface.CHARCOAL, 0.30f, 0.20f, 0.06f, x, s.y + 0.20f, c.z - f * 0.08f, 0.012f)
        out.centered(SceneSurface.SCREEN, 0.24f, 0.14f, 0.002f, x, s.y + 0.20f, c.z - f * 0.08f + f * 0.031f)
        sign(
            "Checkout", StorePalette.TEAL, Vec3(c.x, 2.35f, front + f * 0.15f), fixture.facing,
            1.4f, 0.34f, null, ceiling, out,
        )
    }

    private fun cart(fixture: PlacedFixture, blueprint: StoreBlueprint, out: Out) {
        val b = fixture.box
        val c = b.center
        val s = b.size
        val f = fixture.facing.z
        val stocked = blueprint.sections.any { it.section == StoreSection.RETURNS }
        out.fixtures.add(
            SceneFixture(
                SceneFixtureKind.RETURNS_CART, b, fixture.facing,
                if (stocked) StoreSection.RETURNS else null, listOf(0.10f, 0.30f, 0.70f), b.max.y,
            ),
        )
        for (dx in -1..1 step 2) {
            for (dz in -1..1 step 2) {
                out.centered(
                    SceneSurface.METAL, 0.04f, s.y - 0.08f, 0.04f,
                    c.x + dx * (s.x / 2 - 0.03f), 0.08f + (s.y - 0.08f) / 2, c.z + dz * (s.z / 2 - 0.03f), 0.015f,
                )
                out.centered(
                    SceneSurface.CHARCOAL, 0.06f, 0.07f, 0.06f,
                    c.x + dx * (s.x / 2 - 0.06f), 0.035f, c.z + dz * (s.z / 2 - 0.06f), 0.02f,
                )
            }
        }
        for (y in floatArrayOf(0.10f, 0.30f, 0.70f)) {
            out.centered(SceneSurface.METAL, s.x - 0.04f, 0.02f, s.z - 0.04f, c.x, y, c.z, 0.006f)
        }
        for (dz in -1..1 step 2) {
            out.centered(
                SceneSurface.METAL, s.x, 0.03f, 0.03f,
                c.x, s.y - 0.015f, c.z + dz * (s.z / 2 - 0.02f), 0.012f,
            )
        }
        sign(
            "Returns", StorePalette.sign(StoreSection.RETURNS),
            Vec3(c.x, s.y - 0.14f, c.z + f * (s.z / 2 + 0.02f)), fixture.facing,
            0.7f, 0.18f, null, null, out,
        )
    }
}
