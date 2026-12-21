package app.finlet.storelab

import app.finlet.store3d.Box
import app.finlet.store3d.Fixture
import app.finlet.store3d.FixtureKind
import app.finlet.store3d.Room
import app.finlet.store3d.Shelf
import app.finlet.store3d.Sign
import app.finlet.store3d.StoreScene
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** A demo store with the Swift solver's shape and sizes: wall runs, gondolas, a front wall. */
class LabLayout(count: Int, frontless: Boolean = false) {
    val scene: StoreScene
    /** Places the flythrough passes through: x, z. */
    val path: List<FloatArray>
    val spawn: FloatArray
    val solids = ArrayList<FloatArray>()
    val titles: List<String>

    private class Section(val name: String, val color: Int)

    private val sections = listOf(
        Section("Kids Corner", 0xF09A28), Section("Action", 0xDB4B22), Section("Comedy", 0xE5B321),
        Section("Horror", 0xA32033), Section("Sci-Fi & Fantasy", 0x4A63D6), Section("Thriller", 0x7A4FB8),
        Section("Romance", 0xE0608F), Section("Drama", 0x229A94), Section("Documentary", 0x5C9C5A),
        Section("Classics", 0xB9924F), Section("TV Shows", 0x2FA4D4), Section("Staff Picks", 0x9D5BD0),
    )

    init {
        val width: Float; val depth: Float; val rungs: FloatArray; val lanes: Int
        when {
            count <= 60 -> { width = 10f; depth = 8f; rungs = floatArrayOf(0.5f, 1.0f, 1.5f); lanes = 4 }
            count <= 350 -> { width = 14f; depth = 10f; rungs = floatArrayOf(0.4f, 0.95f, 1.5f); lanes = 4 }
            count <= 900 -> { width = 20f; depth = 13f; rungs = floatArrayOf(0.25f, 0.75f, 1.25f, 1.75f); lanes = 5 }
            else -> { width = 26f; depth = 18f; rungs = floatArrayOf(0.25f, 0.75f, 1.25f, 1.75f); lanes = 5 }
        }
        val h = 3f
        val bayW = 1.8f
        val gap = 0.12f
        val pitch = bayW + gap
        val pi = PI.toFloat()
        class Bay(val x: Float, val z: Float, val yaw: Float, val face: Boolean)
        val bays = ArrayList<Bay>()
        val bd = 0.35f
        fun run(length: Float) = ((length + gap) / pitch).toInt()
        // West wall front to back, back wall, east wall back to front.
        val wallRun = run(depth - 4.2f)
        for (i in 0 until wallRun) bays.add(Bay(bd, depth - 2.6f - bayW / 2 - i * pitch, pi / 2, false))
        val backRun = run(width - 2.0f)
        val backStart = (width - backRun * pitch + gap) / 2
        for (i in 0 until backRun) bays.add(Bay(backStart + bayW / 2 + i * pitch, bd, 0f, false))
        for (i in 0 until wallRun) bays.add(Bay(width - bd, 1.9f + bayW / 2 + i * pitch, -pi / 2, false))
        val rowLen = run(width - 4.8f)
        val rowStart = (width - rowLen * pitch + gap) / 2
        val rows = max(0, ((depth - 2.4f - 2.8f - 0.7f) / 2.7f).toInt() + 1)
        for (r in rows - 1 downTo 0) {
            val z = 2.5f + r * 2.7f + 0.35f
            for (i in 0 until rowLen) bays.add(Bay(rowStart + bayW / 2 + i * pitch, z + bd, 0f, false))
            for (i in rowLen - 1 downTo 0) bays.add(Bay(rowStart + bayW / 2 + i * pitch, z - bd, pi, false))
            solids.add(floatArrayOf(rowStart - 0.1f, z - 0.6f, rowStart + rowLen * pitch, z + 0.6f))
        }
        val perBay = rungs.size * lanes
        val shelves = ArrayList<Shelf>()
        val boxes = ArrayList<Box>()
        val signs = ArrayList<Sign>()
        val fixtures = ArrayList<Fixture>()
        val names = ArrayList<String>()

        // The front wall: a door, New Releases, window, cart, checkout.
        val doorX = 2.2f
        fixtures.add(Fixture(FixtureKind.DOORWAY, doorX, 0f, depth, pi, 2f, 2.25f, 0.1f))
        fixtures.add(Fixture(FixtureKind.MAT, doorX, 0f, depth - 0.75f, pi, 1.8f, 0.02f, 1.1f))
        signs.add(Sign("Be kind, rewind", doorX, 2.55f, depth - 0.06f, pi, 1.7f, 0.34f, 0x9C2F46, rods = false))
        val nrRun = if (frontless) 0 else run(width - 3.6f - 4.6f).coerceAtMost(4)
        var x = 3.75f
        val front = ArrayList<Bay>()
        for (i in 0 until nrRun) {
            front.add(Bay(x + bayW / 2, depth - bd, pi, true))
            x += pitch
        }
        if (nrRun > 0) {
            // High windows over the New Releases wall.
            fixtures.add(Fixture(FixtureKind.WINDOW, 3.75f + nrRun * pitch / 2, 2.28f, depth, pi, nrRun * pitch - 0.3f, 0.5f, 0.1f))
        }
        val right = width - 0.9f
        val counterW = 2.2f
        val cartX = right - counterW - 1.1f
        fixtures.add(Fixture(FixtureKind.CHECKOUT, right - counterW / 2, 0f, depth - 1.25f, pi, counterW, 1.0f, 0.55f))
        solids.add(floatArrayOf(right - counterW, depth - 1.55f, right, depth - 0.95f))
        signs.add(Sign("Checkout", right - counterW / 2, 2.4f, depth - 1.1f, pi, 1.4f, 0.32f, 0x1F8A86))
        fixtures.add(Fixture(FixtureKind.CART, cartX, 0f, depth - 0.45f, pi, 1.2f, 1.0f, 0.55f))
        signs.add(Sign("Returns", cartX, 0.86f, depth - 0.45f - 0.31f, pi, 0.62f, 0.15f, 0x6A7386, rods = false))
        fixtures.add(Fixture(FixtureKind.WINDOW, right - 1.5f, 1.1f, depth, pi, 2.9f, 1.3f, 0.1f))
        fixtures.add(Fixture(FixtureKind.GUMBALL, doorX + 1.25f, 0f, depth - 0.3f, pi, 0.4f, 1.25f, 0.4f))
        fixtures.add(Fixture(FixtureKind.PLANT, 0.45f, 0f, depth - 0.5f, pi, 0.5f, 1.35f, 0.5f))
        fixtures.add(Fixture(FixtureKind.PLANT, width - 0.45f, 0f, 0.5f, 0f, 0.5f, 1.35f, 0.5f))
        fixtures.add(Fixture(FixtureKind.TELEVISION, width - 1.1f, 2.15f, depth - 2.2f, -pi * 0.72f, 0.62f, 0.5f, 0.5f))

        var made = 0
        fun fill(bay: Bay, boards: FloatArray, perShelf: Int, color: Int, order: IntArray) {
            val sx = cos(bay.yaw); val sz = -sin(bay.yaw)
            val ox = sin(bay.yaw); val oz = cos(bay.yaw)
            val s = shelves.size
            shelves.add(Shelf(bay.x, bay.z, bay.yaw, bayW, 2.2f, bd, 0.17f, boards.toList(), color))
            for (b in order) for (lane in 0 until perShelf) {
                if (made >= count) return
                val lat = (lane + 0.5f) * (bayW - 0.08f) / perShelf - (bayW - 0.08f) / 2
                val lean = 0.10f
                val out = 0.025f + 0.4f * sin(lean) / 2 + 0.01f
                val title = LabArt.title(made)
                names.add(title)
                boxes.add(
                    Box(
                        "demo-$made", title, bay.x + sx * lat + ox * out, boards[b] + 0.2f + 0.002f,
                        bay.z + sz * lat + oz * out, bay.yaw, s, lean = lean,
                    ),
                )
                made++
            }
        }
        val eyeFirst = rungs.indices.sortedBy { abs(rungs[it] + 0.2f - 1.5f) }.toIntArray()
        for (b in front) fill(b, floatArrayOf(0.75f, 1.35f), 4, 0xE2352B, intArrayOf(1, 0))
        if (front.isNotEmpty()) {
            signs.add(Sign("★ New Releases ★", front[0].x + (front.size - 1) * pitch / 2, 2.46f + 0.02f, depth - 0.62f, pi, 2.0f, 0.36f, 0xDC2F28))
        }
        val general = bays.size
        val left = count - made
        val used = minOf(general, (left + perBay - 1) / perBay)
        val per = max(1, (used + sections.size - 1) / sections.size)
        for ((i, b) in bays.withIndex()) {
            val sec = sections[(i / per).coerceAtMost(sections.size - 1)]
            fill(b, rungs, lanes, sec.color, eyeFirst)
            if (i % per == 0 && i / per < sections.size && i < used) {
                val ox = sin(b.yaw); val oz = cos(b.yaw)
                signs.add(Sign(sec.name, b.x + ox * 0.24f, 2.46f, b.z + oz * 0.24f, b.yaw, 1.6f, 0.34f, sec.color))
            }
        }
        scene = StoreScene(Room(0f, 0f, width, depth, h), shelves, boxes, signs, fixtures)
        titles = names
        spawn = floatArrayOf(doorX + 0.6f, depth - 1.6f, -0.35f)
        // Up one side, through every aisle, back along the front.
        val west = 1.35f; val east = width - 1.35f
        val p = ArrayList<FloatArray>()
        p.add(floatArrayOf(doorX, depth - 1.5f))
        var atWest = true
        for (r in rows downTo 0) {
            val z = if (r == rows) 2.5f + (rows - 1) * 2.7f + 0.35f + 1.35f else 2.5f + r * 2.7f + 0.35f - 1.35f
            val zz = z.coerceIn(1.2f, depth - 1.5f)
            p.add(floatArrayOf(if (atWest) west else east, zz))
            p.add(floatArrayOf(if (atWest) east else west, zz))
            atWest = !atWest
        }
        p.add(floatArrayOf(if (atWest) west else east, depth - 1.6f))
        p.add(floatArrayOf(doorX, depth - 1.5f))
        path = p
    }
}
