package app.finlet.android.ui.store

import app.finlet.core.store.Box3
import app.finlet.core.store.SceneBox
import app.finlet.core.store.SceneFixture
import app.finlet.core.store.SceneFixtureKind
import app.finlet.core.store.SceneSign
import app.finlet.core.store.StoreLayoutSolver
import app.finlet.core.store.StorePalette
import app.finlet.core.store.StoreScene
import app.finlet.core.store.Vec3
import app.finlet.core.store.VideoStore
import app.finlet.store3d.Box
import app.finlet.store3d.CeilingLight
import app.finlet.store3d.Fixture
import app.finlet.store3d.FixtureKind
import app.finlet.store3d.Room
import app.finlet.store3d.Shelf
import app.finlet.store3d.Sign
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * core's scene -> the renderer's. Box i stays box i, so a layout slot is a
 * renderer handle. The core scene places cases flat against the bay; here they
 * lean back on their boards, and the shop gets its windows and plants, which
 * the layout knows nothing about and nobody can walk into.
 */
internal object StoreSceneAdapter {
    private const val SHELF_DEPTH = 0.20f
    private const val SEAM = 0.01f

    /** Low shelves lean further back, to face whoever stands over them. */
    private const val LEAN_HIGH = 0.06f
    private const val LEAN_LOW = 0.30f

    /** The cart's boards end at its sides: its cases stand inside, not in front. */
    private const val CART_SET_BACK = 0.12f

    fun adapt(store: VideoStore): app.finlet.store3d.StoreScene = adapt(store.scene) { store.entry(it)?.title.orEmpty() }

    fun adapt(scene: StoreScene, title: (slot: Int) -> String): app.finlet.store3d.StoreScene {
        val bays = scene.fixtures.filter { it.kind == SceneFixtureKind.SHELVING }
        val cart = scene.fixtures.firstOrNull { it.kind == SceneFixtureKind.RETURNS_CART }
        val b = scene.room.bounds
        return app.finlet.store3d.StoreScene(
            room = Room(b.min.x, b.min.z, b.max.x, b.max.z, b.max.y),
            shelves = bays.map(::shelf),
            boxes = scene.boxes.map { box -> box(box, bays, cart, title(box.slot)) },
            signs = scene.signs.map(::sign),
            fixtures = scene.fixtures.mapNotNull(::fixture) + dressing(scene),
            lights = scene.lights.panels.map { CeilingLight(it.x, it.z, 1.16f, 0.56f) },
        )
    }

    private fun yawOf(facing: Vec3): Float = atan2(facing.x, facing.z)

    private fun shelf(f: SceneFixture): Shelf {
        val face = face(f.bounds, f.facing)
        val sideways = abs(f.facing.x) > abs(f.facing.z)
        return Shelf(
            x = face.x,
            z = face.z,
            yaw = yawOf(f.facing),
            // Up to the next bay: a run of them is one long case.
            width = (if (sideways) f.bounds.size.z else f.bounds.size.x) + StoreLayoutSolver.WALL_GAP - SEAM,
            height = f.bounds.size.y,
            depth = if (sideways) f.bounds.size.x else f.bounds.size.z,
            shelfDepth = SHELF_DEPTH,
            boards = f.shelves,
            accent = f.section?.let(StorePalette::sign) ?: 0,
        )
    }

    /** The middle of a fixture's display face, on the floor. */
    private fun face(b: Box3, facing: Vec3): Vec3 {
        val c = b.center
        return Vec3(c.x + facing.x * b.size.x / 2, b.min.y, c.z + facing.z * b.size.z / 2)
    }

    private fun box(box: SceneBox, bays: List<SceneFixture>, cart: SceneFixture?, title: String): Box {
        val out = Vec3(sin(box.yaw), 0f, cos(box.yaw))
        val bay = bays.indexOfFirst { rests(box, out, it) }
        val onCart = bay < 0 && cart != null && rests(box, out, cart)
        val lean = lean(box.center.y)
        val half = box.height / 2
        // Stood on its bottom front edge, with the top resting on the panel.
        val reach = half * sin(lean) + box.depth / 2 * cos(lean) + 0.006f
        val base = box.center.y - half
        val away = if (onCart) -CART_SET_BACK else reach - box.depth / 2
        return Box(
            id = box.itemId,
            title = title,
            x = box.center.x + out.x * away,
            y = base + half * cos(lean) + box.depth / 2 * sin(lean),
            z = box.center.z + out.z * away,
            yaw = box.yaw,
            shelf = bay,
            width = box.width,
            height = box.height,
            depth = box.depth,
            lean = lean,
        )
    }

    internal fun lean(centerY: Float): Float {
        val t = ((centerY - 0.5f) / 1.1f).coerceIn(0f, 1f)
        return LEAN_LOW + (LEAN_HIGH - LEAN_LOW) * t
    }

    /** In front of the fixture's face, and within its width. */
    private fun rests(box: SceneBox, out: Vec3, f: SceneFixture): Boolean {
        if (out dot f.facing < 0.9f) return false
        val face = face(f.bounds, f.facing)
        val dx = box.center.x - face.x
        val dz = box.center.z - face.z
        val ahead = dx * f.facing.x + dz * f.facing.z
        val along = abs(dx * f.facing.z - dz * f.facing.x)
        val half = (if (abs(f.facing.x) > abs(f.facing.z)) f.bounds.size.z else f.bounds.size.x) / 2
        return ahead > -0.05f && ahead < 0.15f && along <= half + StoreLayoutSolver.WALL_GAP / 2
    }

    private fun sign(s: SceneSign) = Sign(
        text = s.text,
        x = s.center.x,
        y = s.center.y,
        z = s.center.z,
        yaw = yawOf(s.facing),
        width = s.width,
        height = s.height,
        color = s.color,
        rods = s.hangTo != null,
        twoSided = s.hangTo != null,
    )

    private fun fixture(f: SceneFixture): Fixture? {
        val c = f.bounds.center
        val size = f.bounds.size
        val sideways = abs(f.facing.x) > abs(f.facing.z)
        val kind = when (f.kind) {
            SceneFixtureKind.SHELVING -> return null
            SceneFixtureKind.CHECKOUT -> FixtureKind.CHECKOUT
            SceneFixtureKind.RETURNS_CART -> FixtureKind.CART
            SceneFixtureKind.DOORWAY -> FixtureKind.DOORWAY
        }
        // A doorway lies on the wall itself.
        val z = if (kind == FixtureKind.DOORWAY) f.bounds.max.z else c.z
        return Fixture(
            kind, c.x, f.bounds.min.y, z, yawOf(f.facing),
            width = if (sideways) size.z else size.x, height = size.y,
            depth = if (sideways) size.x else size.z,
        )
    }

    /** What makes it a shop: the mat, the window, plants in the corners no one can stand in. */
    private fun dressing(scene: StoreScene): List<Fixture> {
        val door = scene.room.doorway ?: return emptyList()
        val b = scene.room.bounds
        val south = Math.PI.toFloat()
        val wall = b.max.z
        val out = ArrayList<Fixture>()
        out += Fixture(FixtureKind.MAT, door.center.x, 0f, wall - 0.75f, south, 1.8f, 0.02f, 1.1f)
        out += Fixture(FixtureKind.PLANT, b.min.x + 0.42f, 0f, wall - 0.42f, south, 0.5f, 1.35f, 0.5f)
        out += Fixture(FixtureKind.PLANT, b.max.x - 0.42f, 0f, b.min.z + 0.42f, 0f, 0.5f, 1.35f, 0.5f)
        out += Fixture(FixtureKind.PLANT, b.min.x + 0.42f, 0f, b.min.z + 0.42f, 0f, 0.5f, 1.2f, 0.5f)
        // Over the New Releases bays, where they leave wall to spare.
        val front = scene.fixtures.filter { it.kind == SceneFixtureKind.SHELVING && it.facing.z < -0.5f && it.bounds.max.z > wall - 0.05f }
        val taken = front.maxOfOrNull { it.top } ?: 0f
        if (front.isNotEmpty() && taken < 2.3f) {
            val x0 = front.minOf { it.bounds.min.x } + 0.1f
            val x1 = front.maxOf { it.bounds.max.x } - 0.1f
            out += Fixture(FixtureKind.WINDOW, (x0 + x1) / 2, 2.34f, wall, south, x1 - x0, 0.46f, 0.1f)
        }
        scene.fixtures.firstOrNull { it.kind == SceneFixtureKind.CHECKOUT }?.let { c ->
            out += Fixture(FixtureKind.WINDOW, c.bounds.center.x, 1.15f, wall, south, c.bounds.size.x, 1.1f, 0.1f)
            out += Fixture(FixtureKind.TELEVISION, b.max.x - 0.75f, 2.15f, wall - 2.0f, -south * 0.72f, 0.62f, 0.5f, 0.5f)
        }
        val cart = scene.fixtures.firstOrNull { it.kind == SceneFixtureKind.RETURNS_CART }
        if (cart != null) {
            out += Fixture(FixtureKind.GUMBALL, cart.bounds.max.x + 0.16f, 0f, wall - 0.26f, south, 0.4f, 1.25f, 0.4f)
        }
        return out
    }
}
