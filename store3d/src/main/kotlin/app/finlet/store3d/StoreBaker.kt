package app.finlet.store3d

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** A scene turned into buffers, ready to upload. Made off the GL thread; immutable after. */
internal class BakedStore(
    val scene: StoreScene,
    val vertices: ByteBuffer,
    val indices: ByteBuffer,
    /** First index and count of each culling group; shelves come first, in scene order. */
    val groupStart: IntArray,
    val groupCount: IntArray,
    val shellStart: Int,
    val shellCount: Int,
    val culler: BayCuller,
    /** Boxes sorted by group: group g owns boxOrder[boxStart[g] until boxStart[g + 1]]. */
    val boxOrder: IntArray,
    val boxStart: IntArray,
    /** [BOX_FLOATS] floats a box, in the instance layout. */
    val boxData: FloatArray,
    val floorLight: ByteBuffer,
    val floorWidth: Int,
    val floorHeight: Int,
    val signQuads: FloatArray,
    val signCount: Int,
    /** Distinct sign faces: indexes into scene.signs. */
    val signFaces: IntArray,
    val halos: FloatArray,
    val haloCount: Int,
    val backdrops: FloatArray,
    val backdropCount: Int,
    val glass: FloatArray,
    val glassCount: Int,
) {
    val triangleCount: Int get() = indices.capacity() / 12
    val bytes: Int get() = vertices.capacity() + indices.capacity()

    companion object {
        const val BOX_FLOATS = 12
        /** x y z u v layer */
        const val SIGN_FLOATS = 6
        /** x y z u v r g b */
        const val HALO_FLOATS = 8
        /** x y z u v */
        const val BACKDROP_FLOATS = 5
    }
}

/** Builds a [BakedStore]. [cancelled] is asked between pieces so a closed store stops working. */
internal class StoreBaker private constructor(
    private val scene: StoreScene,
    private val rig: LightRig,
    private val cancelled: () -> Boolean,
) {
    constructor(scene: StoreScene, cancelled: () -> Boolean = { false }) : this(scene, LightRig(scene), cancelled)

    private val mesh = MeshBuilder(rig)
    private val room = scene.room
    private val palette = scene.palette
    private val light = FloatArray(3)

    private val wood = Piece.Look(Materials.WOOD, palette.wood, 1.2f, 0.4f)
    private val woodUp = Piece.Look(Materials.WOOD, palette.wood, 1.2f, 0.4f, turned = true)
    private val slat = Piece.Look(Materials.SLAT, palette.panel, 0.5f, 0.4f)
    private val trim = Piece.Look(Materials.PLASTER, palette.trim)
    private val ticket = Piece.Look(Materials.PLASTER, 0xCDBB98)
    private val steel = Piece.Look(Materials.PLASTER, 0xB4AEA6)

    private val halos = ArrayList<Float>()
    private val signs = ArrayList<Float>()
    private val backdrops = ArrayList<Float>()
    private val glass = ArrayList<Float>()

    /** A run of shelves, baked by one worker. */
    private class Part(val from: Int, val mesh: MeshBuilder, val start: IntArray, val count: IntArray, val top: FloatArray)

    private fun shelves(from: Int, to: Int, boxes: Array<ArrayList<Box>>): Part? {
        val n = to - from
        val part = Part(from, mesh, IntArray(n), IntArray(n), FloatArray(n))
        for (k in 0 until n) {
            if (cancelled()) return null
            part.start[k] = mesh.indexCount
            part.top[k] = shelf(scene.shelves[from + k], boxes[from + k])
            part.count[k] = mesh.indexCount - part.start[k]
        }
        return part
    }

    /** null when cancelled. With a [pool] the shelves and the floor are shared out over its threads. */
    fun bake(pool: ExecutorService? = null): BakedStore? {
        val run: (Callable<Part?>) -> Future<Part?> = { task ->
            pool?.submit(task) ?: FutureTask(task).also { it.run() }
        }
        val shelfBoxes = Array(scene.shelves.size) { ArrayList<Box>() }
        for (b in scene.boxes) if (b.shelf >= 0) shelfBoxes[b.shelf].add(b)
        val fw = min(512, max(8, ((room.maxX - room.minX) * FLOOR_TEXELS).toInt()))
        val fh = min(512, max(8, ((room.maxZ - room.minZ) * FLOOR_TEXELS).toInt()))
        val floor = ByteBuffer.allocateDirect(fw * fh * 4).order(ByteOrder.nativeOrder())

        val parts = ArrayList<Future<Part?>>()
        for (from in scene.shelves.indices step SHELVES_A_PART) {
            val to = min(scene.shelves.size, from + SHELVES_A_PART)
            parts.add(run { StoreBaker(scene, rig, cancelled).shelves(from, to, shelfBoxes) })
        }
        val floors = List(3) { k ->
            run {
                StoreBaker(scene, rig, cancelled).floorLight(floor, fw, fh, fh * k / 3, fh * (k + 1) / 3)
                null
            }
        }

        // Group ids: one per shelf, one per fixture, then one for loose boxes.
        val groups = scene.shelves.size + scene.fixtures.size + 1
        val start = IntArray(groups)
        val count = IntArray(groups)
        val culler = BayCuller(groups, BOX_RANGE)

        // This thread makes the fixtures and the shell, then joins the parts in front of them.
        for ((k, f) in scene.fixtures.withIndex()) {
            if (cancelled()) return null
            val g = scene.shelves.size + k
            start[g] = mesh.indexCount
            fixture(f)
            count[g] = mesh.indexCount - start[g]
        }
        val shellStart = mesh.indexCount
        walls()
        if (cancelled()) return null
        ceiling()
        signCasings()
        val shellCount = mesh.indexCount - shellStart
        val whole = MeshBuilder(rig)
        for (p in parts) {
            val part = p.get() ?: return null
            for (k in part.start.indices) {
                start[part.from + k] = whole.indexCount + part.start[k]
                count[part.from + k] = part.count[k]
                val s = scene.shelves[part.from + k]
                addOriented(culler, s.x, 0f, s.z, s.yaw, s.width / 2, -s.depth, s.shelfDepth + 0.04f, part.top[k])
                culler.setFace(part.from + k, s.x, s.z, s.yaw)
            }
            whole.append(part.mesh)
        }
        for (f in floors) f.get()
        if (cancelled()) return null
        val shift = whole.indexCount
        for (g in scene.shelves.size until groups) start[g] += shift
        whole.append(mesh)
        for (f in scene.fixtures) {
            val reach = f.depth / 2 + 0.6f
            addOriented(culler, f.x, f.y, f.z, f.yaw, f.width / 2 + 0.2f, -reach, reach, f.height + 0.6f)
        }
        val loose = groups - 1
        culler.add(0f, 0f, 0f, 0f, 0f, 0f)
        var looseAny = false

        // Boxes, grouped.
        val n = scene.boxes.size
        val boxData = FloatArray(n * BakedStore.BOX_FLOATS)
        val groupOf = IntArray(n)
        val boxStart = IntArray(groups + 1)
        for ((i, b) in scene.boxes.withIndex()) {
            val g = if (b.shelf >= 0) b.shelf else loose
            groupOf[i] = g
            boxStart[g + 1]++
            box(b, boxData, i * BakedStore.BOX_FLOATS)
            val r = max(b.width, b.depth) / 2 + 0.03f
            val h = b.height / 2 + 0.03f
            if (g == loose && !looseAny) {
                looseAny = true
                culler.reset(loose, b.x - r, b.y - h, b.z - r, b.x + r, b.y + h, b.z + r)
            } else {
                culler.include(g, b.x - r, b.y - h, b.z - r, b.x + r, b.y + h, b.z + r)
            }
        }
        for (g in 0 until groups) boxStart[g + 1] += boxStart[g]
        val next = boxStart.copyOf()
        val boxOrder = IntArray(n)
        for (i in 0 until n) boxOrder[next[groupOf[i]]++] = i

        val (faces, layers) = signFaces(scene)
        for ((i, s) in scene.signs.withIndex()) signFace(s, layers[i])

        lampHalos()
        return BakedStore(
            scene, whole.vertexBytes(), whole.indexBytes(), start, count, shift + shellStart, shellCount, culler,
            boxOrder, boxStart, boxData, floor, fw, fh,
            signs.toFloatArray(), signs.size / BakedStore.SIGN_FLOATS / 4, faces,
            halos.toFloatArray(), halos.size / BakedStore.HALO_FLOATS / 4,
            backdrops.toFloatArray(), backdrops.size / BakedStore.BACKDROP_FLOATS / 4,
            glass.toFloatArray(), glass.size / BakedStore.HALO_FLOATS / 4,
        )
    }

    private fun addOriented(
        culler: BayCuller, x: Float, y: Float, z: Float, yaw: Float,
        half: Float, out0: Float, out1: Float, height: Float,
    ) {
        val sx = abs(cos(yaw)) * half; val sz = abs(sin(yaw)) * half
        val ax = sin(yaw) * out0; val az = cos(yaw) * out0
        val bx = sin(yaw) * out1; val bz = cos(yaw) * out1
        culler.add(
            x + min(ax, bx) - sx, y, z + min(az, bz) - sz,
            x + max(ax, bx) + sx, y + height, z + max(az, bz) + sz,
        )
    }

    // Boxes

    private fun box(b: Box, out: FloatArray, o: Int) {
        val fx = sin(b.yaw); val fz = cos(b.yaw)
        // A cover faces the aisle and leans up a little; light it as if it did,
        // and never let a dark corner hide it.
        rig.shade(b.x + fx * 0.12f, b.y, b.z + fz * 0.12f, fx * 0.88f, 0.47f, fz * 0.88f, 1f, light)
        out[o] = b.x; out[o + 1] = b.y; out[o + 2] = b.z; out[o + 3] = b.width
        out[o + 4] = cos(b.yaw); out[o + 5] = sin(b.yaw); out[o + 6] = b.lean; out[o + 7] = b.height
        for (k in 0..2) out[o + 8 + k] = (light[k] * 1.04f).coerceIn(0.5f, 1.25f)
        out[o + 11] = b.depth
    }

    // Shelving

    /** Returns the unit's top. */
    private fun shelf(s: Shelf, boxes: List<Box>): Float {
        val p = Piece(mesh, s.x, 0f, s.z, s.yaw)
        val half = s.width / 2
        val u = 0.032f
        val inner = half - u
        val deep = s.shelfDepth
        val lateral = { b: Box -> (b.x - s.x) * cos(s.yaw) - (b.z - s.z) * sin(s.yaw) }
        val tops = boxes.maxOfOrNull { it.y + it.height / 2 } ?: 0f
        val h = max(s.height, tops + 0.05f + HEADER)
        val boards = s.boards.sorted()
        val headerBottom = h - HEADER

        // Uprights: edges catch light, inner faces fall off towards the back.
        val upAo = Occlusion { _, v -> 0.72f + 0.28f * v }
        val thirds = MeshBuilder.lines(4)
        for (side in intArrayOf(-1, 1)) {
            val a = if (side < 0) -half else inner
            p.front(a, a + u, 0f, h, deep + 0.015f, woodUp, vs = thirds, ao = upAo)
            p.right(a + u, -s.depth, deep + 0.015f, 0f, h, woodUp, thirds, upAo)
            p.left(a, -s.depth, deep + 0.015f, 0f, h, woodUp, thirds, upAo)
        }
        // Kick, header, cap, back.
        p.front(-inner, inner, 0f, KICK, deep - 0.05f, trim)
        p.front(-half, half, headerBottom, h, deep + 0.022f, wood, us = thirds)
        p.bottom(-half, half, 0f, deep + 0.022f, headerBottom, wood) { _, _ -> 0.45f }
        p.top(-half, half, -s.depth, deep + 0.022f, h, wood)
        p.left(-half, deep + 0.014f, deep + 0.022f, headerBottom, h, wood)
        p.right(half, deep + 0.014f, deep + 0.022f, headerBottom, h, wood)
        p.back(-half, half, 0f, h, -s.depth, slat)
        val accent = if (s.accent != 0) s.accent else palette.glow
        val line = Piece.Look(Materials.PLASTER, accent, glow = 1.5f)
        p.front(-half + 0.05f, half - 0.05f, headerBottom + 0.062f, headerBottom + 0.088f, deep + 0.024f, line)
        // The line's own light on the header around it, faked with a paler band each side.
        val spill = Piece.Look(Materials.PLASTER, blend(palette.wood, accent, 0.5f), glow = 0.5f)
        p.front(-half + 0.05f, half - 0.05f, headerBottom + 0.088f, headerBottom + 0.115f, deep + 0.0235f, spill) { _, v -> 1f - 0.5f * v }
        p.front(-half + 0.05f, half - 0.05f, headerBottom + 0.035f, headerBottom + 0.062f, deep + 0.0235f, spill) { _, v -> 0.5f + 0.5f * v }

        // Below the first board: an open plinth, or a cabinet when there is room for one.
        val lowest = boards.firstOrNull() ?: headerBottom
        if (lowest > 0.5f) {
            p.front(-inner, inner, KICK, lowest - BOARD, deep - 0.02f, woodUp, us = thirds, vs = MeshBuilder.lines(2)) { _, v ->
                if (v > 0.9f) 0.55f else 0.9f
            }
            // Door shadow lines.
            p.front(-0.004f, 0.004f, KICK + 0.03f, lowest - BOARD - 0.03f, deep - 0.019f, trim)
        }

        for ((i, y) in boards.withIndex()) {
            val ceiling = if (i + 1 < boards.size) boards[i + 1] - BOARD else headerBottom
            val here = boxes.filter { val b = it.y - it.height / 2; b > y - 0.06f && b < ceiling - 0.05f }
            compartment(p, s, y, ceiling, here.map { lateral(it) to it }, inner)
            // The board: lit nosing, a ticket rail, a dark underside.
            p.front(-inner, inner, y - BOARD, y + 0.004f, deep, wood, us = thirds)
            p.front(-inner, inner, y - BOARD - 0.022f, y - BOARD + 0.012f, deep + 0.004f, ticket, us = thirds)
            p.bottom(-inner, inner, 0f, deep, y - BOARD, wood) { _, _ -> 0.36f }
            p.bottom(-inner, inner, deep - 0.004f, deep + 0.004f, y - BOARD - 0.022f, trim)
        }
        return h
    }

    /**
     * The back panel and board around one row of cases. The grid is cut at each
     * case's edges, and the case's soft shadow is baked into those vertices.
     */
    private fun compartment(p: Piece, s: Shelf, y0: Float, y1: Float, boxes: List<Pair<Float, Box>>, inner: Float) {
        val soft = 0.07f
        val span = inner * 2
        val cuts = ArrayList<Float>()
        cuts.add(0f); cuts.add(1f)
        var caseTop = 0f
        var caseDepth = 0f
        for ((lat, b) in boxes) {
            val l = lat - b.width / 2; val r = lat + b.width / 2
            for (c in floatArrayOf(l - soft, l + 0.02f, r - 0.02f, r + soft)) {
                val t = (c + inner) / span
                if (t > 0.002f && t < 0.998f) cuts.add(t)
            }
            caseTop = max(caseTop, b.y + b.height / 2 - y0)
            caseDepth = max(caseDepth, b.depth + b.height * sin(b.lean))
        }
        if (boxes.isEmpty()) for (k in 1..3) cuts.add(k / 4f)
        val us = cuts.sorted().distinctBy { Math.round(it * 400) }.toFloatArray()
        val height = y1 - y0
        if (height <= 0.02f) return
        val rows = ArrayList<Float>()
        rows.add(0f); rows.add(1f)
        if (caseTop > 0f) {
            rows.add((caseTop / height).coerceIn(0f, 1f))
            rows.add(((caseTop + soft) / height).coerceIn(0f, 1f))
            rows.add((caseTop * 0.5f / height).coerceIn(0f, 1f))
        }
        rows.add(((height - 0.16f) / height).coerceIn(0f, 1f))
        val vs = rows.sorted().distinctBy { Math.round(it * 200) }.toFloatArray()

        fun caseShadow(lat: Float, y: Float): Float {
            var k = 1f
            for ((c, b) in boxes) {
                val dx = max(0f, abs(lat - c) - b.width / 2)
                val top = b.y + b.height / 2 - y0
                val dy = max(0f, y - top)
                val d = sqrt(dx * dx + dy * dy) / soft
                if (d < 1f) k = min(k, 0.34f + 0.66f * d * d * (3 - 2 * d))
            }
            return k
        }
        p.front(-inner, inner, y0, y1, 0f, slat, us, vs) { u, v ->
            val y = v * height
            // Shadow of the board above, and a darker foot.
            val under = 0.42f + 0.58f * ((height - y) / 0.22f).coerceIn(0f, 1f)
            val corner = 0.72f + 0.28f * (min(u, 1 - u) * span / 0.14f).coerceIn(0f, 1f)
            min(under, 1f) * corner * caseShadow(-inner + u * span, y)
        }
        val deep = s.shelfDepth
        val outs = ArrayList<Float>()
        outs.add(0f); outs.add(1f)
        if (caseDepth > 0f && caseDepth + 0.06f < deep) {
            outs.add(1f - (caseDepth + 0.004f) / deep)
            outs.add(1f - (caseDepth + 0.055f) / deep)
        }
        val ds = outs.sorted().toFloatArray()
        p.top(-inner, inner, 0f, deep, y0, wood, us, ds) { u, v ->
            val lat = -inner + u * span
            val out = (1 - v) * deep
            var k = 0.62f + 0.38f * (out / deep)
            for ((c, b) in boxes) {
                val dx = max(0f, abs(lat - c) - b.width / 2)
                val dz = max(0f, out - caseDepth)
                val d = sqrt(dx * dx + dz * dz) / 0.055f
                if (d < 1f) k = min(k, 0.30f + 0.70f * d)
            }
            k
        }
    }

    // The room

    private fun walls() {
        val w = room.maxX - room.minX
        val d = room.maxZ - room.minZ
        val cx = (room.minX + room.maxX) / 2
        val cz = (room.minZ + room.maxZ) / 2
        val pi = Math.PI.toFloat()
        wall(cx, room.minZ, 0f, w)
        wall(cx, room.maxZ, pi, w)
        wall(room.minX, cz, pi / 2, d)
        wall(room.maxX, cz, -pi / 2, d)
    }

    /** A wall facing into the room, cut around the openings that lie on it. */
    private fun wall(x: Float, z: Float, yaw: Float, length: Float) {
        val p = Piece(mesh, x, 0f, z, yaw)
        val nx = sin(yaw); val nz = cos(yaw)
        val rx = cos(yaw); val rz = -sin(yaw)
        class Hole(val l: Float, val r: Float, val b: Float, val t: Float)
        val holes = scene.fixtures.filter {
            (it.kind == FixtureKind.DOORWAY || it.kind == FixtureKind.WINDOW) &&
                sin(it.yaw) * nx + cos(it.yaw) * nz > 0.9f &&
                abs((it.x - x) * nx + (it.z - z) * nz) < 0.3f
        }.map {
            val c = (it.x - x) * rx + (it.z - z) * rz
            Hole(c - it.width / 2, c + it.width / 2, it.y, it.y + it.height)
        }
        val half = length / 2
        val h = room.height
        val bands = listOf(0f, 0.11f, 0.95f, 1.0f, 1.7f, h - 0.62f, h - 0.5f, h - 0.46f, h - 0.40f, h)
        val ys = (bands + holes.flatMap { listOf(it.b, it.t) }).filter { it in 0f..h }
            .sorted().distinctBy { Math.round(it * 200) }
        val steps = max(1, Math.round(length / 0.7f))
        val xs = (List(steps + 1) { -half + it * length / steps } + holes.flatMap { listOf(it.l, it.r) })
            .filter { it in -half..half }.sorted().distinctBy { Math.round(it * 200) }
        val corner = { lat: Float -> 0.70f + 0.30f * ((half - abs(lat)) / 0.5f).coerceIn(0f, 1f) }
        for (j in 0 until ys.size - 1) {
            val y0 = ys[j]; val y1 = ys[j + 1]
            val mid = (y0 + y1) / 2
            val look = when {
                mid < 0.11f -> trim
                mid < 0.95f -> Piece.Look(Materials.BEAD, palette.wainscot, 0.5f, 0.5f)
                mid < 1.0f -> wood
                mid > h - 0.62f && mid < h - 0.5f -> Piece.Look(Materials.PLASTER, palette.stripeA)
                mid > h - 0.46f && mid < h - 0.40f -> Piece.Look(Materials.PLASTER, palette.stripeB)
                else -> Piece.Look(Materials.PLASTER, palette.paint, 1.5f, 1.5f)
            }
            for (i in 0 until xs.size - 1) {
                val x0 = xs[i]; val x1 = xs[i + 1]
                val mx = (x0 + x1) / 2
                if (holes.any { mx > it.l && mx < it.r && mid > it.b && mid < it.t }) continue
                p.front(x0, x1, y0, y1, 0f, look) { u, v ->
                    val y = y0 + (y1 - y0) * v
                    val foot = 0.55f + 0.45f * (y / 0.45f).coerceIn(0f, 1f)
                    val head = 0.68f + 0.32f * ((h - y) / 0.5f).coerceIn(0f, 1f)
                    corner(x0 + (x1 - x0) * u) * foot * head
                }
            }
        }
        for (hole in holes) {
            // The wall's thickness in the opening.
            val reveal = Piece.Look(Materials.PLASTER, palette.paint)
            p.right(hole.l, -0.16f, 0f, hole.b, hole.t, reveal)
            p.left(hole.r, -0.16f, 0f, hole.b, hole.t, reveal)
            p.bottom(hole.l, hole.r, -0.16f, 0f, hole.t, reveal)
            if (hole.b > 0.05f) p.top(hole.l, hole.r, -0.16f, 0f, hole.b, reveal)
        }
        if (holes.isNotEmpty()) {
            val l = holes.minOf { it.l } - 9f
            val r = holes.maxOf { it.r } + 9f
            val far = -7.5f
            val y0 = -0.6f; val y1 = 6.2f
            fun corner(lat: Float, y: Float, u: Float, v: Float) {
                backdrops.add(x + rx * lat + nx * far); backdrops.add(y); backdrops.add(z + rz * lat + nz * far)
                backdrops.add(u); backdrops.add(v)
            }
            val repeat = (r - l) / 13.6f
            corner(l, y0, 0f, 1f); corner(r, y0, repeat, 1f); corner(r, y1, repeat, 0f); corner(l, y1, 0f, 0f)
            // Pavement, kerb and road, going dark towards the far side.
            val ground = { tint: Int -> Piece.Look(Materials.PLASTER, tint, 0.6f, 0.6f, glow = 0.8f) }
            p.top(l, r, -2.6f, -0.02f, -0.02f, ground(0x4A3B52), vs = MeshBuilder.lines(3)) { _, v -> 1.35f - 0.75f * v }
            p.top(l, r, far, -2.6f, -0.12f, ground(0x221C30))
            p.front(l, r, -0.12f, -0.02f, -2.6f, ground(0x6B5A66))
        }
    }

    private fun ceiling() {
        val w = room.maxX - room.minX
        val d = room.maxZ - room.minZ
        mesh.grid(
            room.minX, room.height, room.minZ, w, 0f, 0f, 0f, 0f, d,
            MeshBuilder.lines(max(2, Math.round(w / 0.6f))), MeshBuilder.lines(max(2, Math.round(d / 0.6f))),
            Materials.CEILING, 0.6f, 0.6f, palette.ceiling, bounce = 0.50f,
        )
        val frame = Piece.Look(Materials.PLASTER, 0x6E6154)
        for (l in rig.lamps) {
            val p = Piece(mesh, l.x, room.height, l.z, 0f)
            val hw = l.width / 2; val hd = l.depth / 2
            p.block(-hw - 0.04f, hw + 0.04f, -hd - 0.04f, hd + 0.04f, -0.05f, 0f, frame, Piece.ALL - Piece.TOP)
            mesh.grid(
                l.x - hw, room.height - 0.052f, l.z - hd, l.width, 0f, 0f, 0f, 0f, l.depth,
                MeshBuilder.lines(4), MeshBuilder.lines(2), Materials.PLASTER, 1f, 1f, 0xFFDDA6, glow = 1.28f,
                occlusion = { u, v -> 0.86f + 0.14f * min(1f, min(min(u, 1 - u), min(v, 1 - v)) * 8f) },
            )
        }
    }

    private fun lampHalos() {
        for (l in rig.lamps) {
            val w = l.width / 2 + 0.75f; val d = l.depth / 2 + 0.75f
            val y = room.height - 0.06f
            val r = 0.46f * l.strength; val g = 0.31f * l.strength; val b = 0.14f * l.strength
            halo(l.x - w, y, l.z - d, 2 * w, 0f, 0f, 0f, 0f, 2 * d, r, g, b)
        }
    }

    private fun halo(
        px: Float, py: Float, pz: Float, ux: Float, uy: Float, uz: Float,
        vx: Float, vy: Float, vz: Float, r: Float, g: Float, b: Float,
    ) {
        for (k in 0..3) {
            val u = if (k == 1 || k == 2) 1f else 0f
            val v = if (k >= 2) 1f else 0f
            halos.add(px + ux * u + vx * v); halos.add(py + uy * u + vy * v); halos.add(pz + uz * u + vz * v)
            halos.add(u * 2 - 1); halos.add(v * 2 - 1)
            halos.add(r); halos.add(g); halos.add(b)
        }
    }

    // Signs

    private fun signCasings() {
        for (s in scene.signs) {
            val p = Piece(mesh, s.x, s.y, s.z, s.yaw)
            val hw = s.width / 2; val hh = s.height / 2
            p.block(-hw, hw, -0.04f, 0.04f, -hh, hh, trim)
            if (s.rods) {
                for (side in floatArrayOf(-hw + 0.2f, hw - 0.2f)) {
                    p.block(side - 0.007f, side + 0.007f, -0.007f, 0.007f, hh, room.height - s.y, steel, Piece.ALL - Piece.TOP - Piece.BOTTOM)
                }
            }
        }
    }

    private fun signFace(s: Sign, layer: Int) {
        val sides = if (s.twoSided) 2 else 1
        for (k in 0 until sides) {
            val yaw = if (k == 0) s.yaw else s.yaw + Math.PI.toFloat()
            val rx = cos(yaw); val rz = -sin(yaw)
            val nx = sin(yaw); val nz = cos(yaw)
            val hw = s.width / 2 - 0.018f; val hh = s.height / 2 - 0.018f
            for (c in 0..3) {
                val right = c == 1 || c == 2
                val top = c >= 2
                val lat = if (right) hw else -hw
                signs.add(s.x + rx * lat + nx * 0.043f)
                signs.add(s.y + if (top) hh else -hh)
                signs.add(s.z + rz * lat + nz * 0.043f)
                signs.add(if (right) 1f else 0f); signs.add(if (top) 0f else 1f); signs.add(layer.toFloat())
            }
            val w = s.width / 2 + 0.42f; val h = s.height / 2 + 0.38f
            val o = 0.05f
            val r = ((s.color shr 16) and 255) / 255f; val g = ((s.color shr 8) and 255) / 255f; val b = (s.color and 255) / 255f
            halo(
                s.x - rx * w + nx * o, s.y - h, s.z - rz * w + nz * o,
                rx * 2 * w, 0f, rz * 2 * w, 0f, 2 * h, 0f, r * 0.30f + 0.02f, g * 0.30f + 0.015f, b * 0.30f,
            )
        }
    }

    // Furniture

    private fun fixture(f: Fixture) {
        val p = Piece(mesh, f.x, f.y, f.z, f.yaw)
        when (f.kind) {
            FixtureKind.DOORWAY -> doorway(p, f)
            FixtureKind.WINDOW -> window(p, f)
            FixtureKind.CHECKOUT -> checkout(p, f)
            FixtureKind.CART -> cart(p, f)
            FixtureKind.TELEVISION -> television(p, f)
            FixtureKind.GUMBALL -> gumball(p)
            FixtureKind.PLANT -> plant(p, f)
            FixtureKind.MAT -> {
                val mat = Piece.Look(Materials.BEAD, 0x2B2430, 0.2f, 0.2f)
                p.block(-f.width / 2, f.width / 2, -f.depth / 2, f.depth / 2, 0f, 0.012f, mat, Piece.ALL - Piece.BOTTOM)
            }
        }
    }

    private val frame = Piece.Look(Materials.PLASTER, 0x3B3138)

    private fun pane(f: Fixture, l: Float, r: Float, y0: Float, y1: Float) {
        val rx = cos(f.yaw); val rz = -sin(f.yaw)
        val nx = sin(f.yaw); val nz = cos(f.yaw)
        for (k in 0..3) {
            val u = if (k == 1 || k == 2) 1f else 0f
            val v = if (k >= 2) 1f else 0f
            val lat = l + (r - l) * u
            glass.add(f.x + rx * lat - nx * 0.06f); glass.add(f.y + y0 + (y1 - y0) * v); glass.add(f.z + rz * lat - nz * 0.06f)
            glass.add(lat * 0.5f + (y0 + (y1 - y0) * v) * 0.28f); glass.add(0f)
            glass.add(0.10f); glass.add(0.085f); glass.add(0.09f)
        }
    }

    private fun doorway(p: Piece, f: Fixture) {
        val hw = f.width / 2
        val t = 0.07f
        p.block(-hw, -hw + t, -0.10f, 0.03f, 0f, f.height, frame)
        p.block(hw - t, hw, -0.10f, 0.03f, 0f, f.height, frame)
        p.block(-hw, hw, -0.10f, 0.035f, f.height - t, f.height, frame)
        p.block(-0.045f, 0.045f, -0.10f, 0.02f, 0f, f.height - t, frame)
        // Kick plates and push bars on both leaves.
        for (side in intArrayOf(-1, 1)) {
            val a = if (side < 0) -hw + t else 0.045f
            val b = if (side < 0) -0.045f else hw - t
            p.block(a, b, -0.09f, 0f, 0f, 0.16f, frame)
            p.block(a + 0.06f, b - 0.06f, 0.035f, 0.06f, 1.0f, 1.035f, steel)
            p.block(a + 0.08f, a + 0.10f, 0f, 0.035f, 1.0f, 1.035f, steel)
            p.block(b - 0.10f, b - 0.08f, 0f, 0.035f, 1.0f, 1.035f, steel)
            pane(f, a, b, 0.16f, f.height - t)
        }
    }

    private fun window(p: Piece, f: Fixture) {
        val hw = f.width / 2
        val t = 0.05f
        p.block(-hw, -hw + t, -0.10f, 0.025f, 0f, f.height, frame)
        p.block(hw - t, hw, -0.10f, 0.025f, 0f, f.height, frame)
        p.block(-hw, hw, -0.10f, 0.025f, f.height - t, f.height, frame)
        p.block(-hw - 0.05f, hw + 0.05f, -0.12f, 0.09f, -0.03f, 0.03f, wood)
        val panes = max(1, Math.round(f.width / 1.3f))
        for (i in 1 until panes) {
            val c = -hw + f.width * i / panes
            p.block(c - 0.02f, c + 0.02f, -0.08f, 0.01f, 0f, f.height, frame)
        }
        pane(f, -hw + t, hw - t, 0.03f, f.height - t)
    }

    private fun checkout(p: Piece, f: Fixture) {
        val hw = f.width / 2; val hd = f.depth / 2; val h = f.height
        val body = Piece.Look(Materials.BEAD, palette.counter, 0.4f, 0.5f)
        val six = MeshBuilder.lines(6)
        p.front(-hw + 0.04f, hw - 0.04f, 0.1f, h - 0.05f, hd - 0.05f, body, us = six, vs = MeshBuilder.lines(2)) { _, v -> 0.6f + 0.4f * v }
        p.left(-hw + 0.04f, -hd, hd - 0.05f, 0.1f, h - 0.05f, body)
        p.right(hw - 0.04f, -hd, hd - 0.05f, 0.1f, h - 0.05f, body)
        p.back(-hw + 0.04f, hw - 0.04f, 0f, h - 0.05f, -hd, body)
        p.block(-hw + 0.06f, hw - 0.06f, -hd, hd - 0.09f, 0f, 0.1f, trim, Piece.FRONT or Piece.LEFT or Piece.RIGHT)
        // Two painted bands and a lit edge under the top.
        p.front(-hw + 0.04f, hw - 0.04f, h * 0.62f, h * 0.70f, hd - 0.047f, Piece.Look(Materials.PLASTER, palette.stripeA), us = six)
        p.front(-hw + 0.04f, hw - 0.04f, h * 0.55f, h * 0.585f, hd - 0.047f, Piece.Look(Materials.PLASTER, palette.stripeB), us = six)
        p.front(-hw + 0.04f, hw - 0.04f, h - 0.075f, h - 0.05f, hd - 0.046f, Piece.Look(Materials.PLASTER, palette.glow, glow = 1.4f))
        val us = MeshBuilder.lines(6)
        p.top(-hw, hw, -hd, hd, h, wood, us = us)
        p.front(-hw, hw, h - 0.05f, h, hd, wood, us = us)
        p.bottom(-hw, hw, hd - 0.05f, hd, h - 0.05f, trim)
        p.left(-hw, -hd, hd, h - 0.05f, h, wood)
        p.right(hw, -hd, hd, h - 0.05f, h, wood)
        // Register, with its display towards the customer.
        val c = -hw * 0.45f
        val putty = Piece.Look(Materials.PLASTER, 0xB9AC93)
        p.block(c - 0.2f, c + 0.2f, -0.16f, 0.17f, h, h + 0.11f, putty)
        p.block(c - 0.17f, c + 0.17f, -0.14f, 0.02f, h + 0.11f, h + 0.22f, putty)
        p.block(c - 0.03f, c + 0.03f, -0.10f, -0.05f, h + 0.22f, h + 0.30f, trim)
        p.block(c - 0.11f, c + 0.11f, -0.12f, -0.02f, h + 0.30f, h + 0.39f, trim)
        p.front(c - 0.09f, c + 0.09f, h + 0.315f, h + 0.375f, -0.018f, Piece.Look(Materials.PLASTER, 0x59E0A0, glow = 1.1f))
        // Monitor.
        val m = hw * 0.28f
        p.block(m - 0.2f, m + 0.2f, -0.2f, 0.12f, h + 0.06f, h + 0.42f, putty)
        p.block(m - 0.1f, m + 0.1f, -0.1f, 0.08f, h, h + 0.06f, putty)
        p.front(m - 0.155f, m + 0.155f, h + 0.11f, h + 0.375f, 0.122f, Piece.Look(Materials.PLASTER, 0x2C6B8F, glow = 1.2f), us = MeshBuilder.lines(2), vs = MeshBuilder.lines(2)) { u, v ->
            if (near(u, 0.5f) && near(v, 0.5f)) 1.25f else 0.75f
        }
        // A jar of sweets and a stack of returns, for life.
        p.lathe(hw * 0.68f, 0.06f, floatArrayOf(0.0f + h, 0.07f, h + 0.13f, 0.075f, h + 0.15f, 0.05f, h + 0.17f, 0.055f, h + 0.19f, 0.0f), 8, Piece.Look(Materials.PLASTER, 0xD8574A))
        val covers = intArrayOf(0x2C2A38, 0x8C3B3B, 0x2E5E7A, 0x3B3340, 0x9A7A35)
        for ((i, color) in covers.withIndex()) {
            val shift = ((i * 37) % 5 - 2) * 0.008f
            p.block(-hw * 0.9f + shift, -hw * 0.9f + 0.28f + shift, -0.1f, 0.12f, h + i * 0.03f, h + (i + 1) * 0.03f - 0.002f, Piece.Look(Materials.PLASTER, color))
        }
    }

    private fun cart(p: Piece, f: Fixture) {
        val hw = f.width / 2; val hd = f.depth / 2; val h = f.height
        for (lat in floatArrayOf(-hw, hw - 0.03f)) for (out in floatArrayOf(-hd, hd - 0.03f)) {
            p.block(lat, lat + 0.03f, out, out + 0.03f, 0.07f, h, steel)
            p.block(lat - 0.01f, lat + 0.04f, out - 0.01f, out + 0.04f, 0f, 0.07f, trim)
        }
        val panel = Piece.Look(Materials.PLASTER, palette.stripeA)
        for (y in floatArrayOf(0.12f, 0.30f, 0.70f)) {
            p.block(-hw, hw, -hd, hd, y - 0.02f, y, steel)
            p.front(-hw, hw, y - 0.03f, y + 0.045f, hd + 0.002f, panel, us = MeshBuilder.lines(3))
        }
        p.left(-hw + 0.012f, -hd, hd, 0.30f, h - 0.04f, panel)
        p.right(hw - 0.012f, -hd, hd, 0.30f, h - 0.04f, panel)
        p.right(-hw + 0.014f, -hd, hd, 0.30f, h - 0.04f, panel)
        p.left(hw - 0.014f, -hd, hd, 0.30f, h - 0.04f, panel)
        p.front(-hw, hw, 0.12f, h - 0.04f, -hd + 0.02f, slat, us = MeshBuilder.lines(3)) { _, _ -> 0.7f }
        p.block(-hw, hw, hd - 0.02f, hd + 0.01f, h - 0.03f, h, steel)
    }

    private fun television(p: Piece, f: Fixture) {
        val hw = f.width / 2; val hd = f.depth / 2; val h = f.height
        val shell = Piece.Look(Materials.PLASTER, 0x2E2830)
        p.block(-hw, hw, -hd * 0.2f, hd, 0f, h, shell)
        p.block(-hw * 0.7f, hw * 0.7f, -hd, -hd * 0.2f, h * 0.12f, h * 0.88f, shell)
        p.block(-0.02f, 0.02f, -0.02f, 0.02f, h, room.height - f.y, steel, Piece.ALL - Piece.TOP)
        val two = MeshBuilder.lines(4)
        p.front(-hw * 0.84f, hw * 0.84f, h * 0.17f, h * 0.9f, hd + 0.003f, Piece.Look(Materials.PLASTER, 0x6FB7E8, glow = 1.15f), us = two, vs = two) { u, v ->
            val x = u - 0.5f; val y = v - 0.55f
            1.25f - 1.5f * (x * x + y * y)
        }
        p.front(-hw * 0.8f, -hw * 0.2f, h * 0.05f, h * 0.10f, hd + 0.003f, trim)
        p.front(hw * 0.6f, hw * 0.7f, h * 0.05f, h * 0.10f, hd + 0.004f, Piece.Look(Materials.PLASTER, 0xFF5A40, glow = 1.2f))
    }

    private fun gumball(p: Piece) {
        val red = Piece.Look(Materials.PLASTER, 0xC23A34)
        p.lathe(0f, 0f, floatArrayOf(0f, 0.17f, 0.04f, 0.17f, 0.06f, 0.05f, 0.62f, 0.05f, 0.64f, 0.13f, 0.86f, 0.15f, 0.88f, 0.12f), 10, red)
        val globe = floatArrayOf(0.88f, 0.12f, 0.94f, 0.17f, 1.02f, 0.19f, 1.10f, 0.17f, 1.16f, 0.11f)
        p.lathe(0f, 0f, globe, 10, Piece.Look(Materials.CARPET, 0xFFFFFF, glow = 1.5f))
        p.lathe(0f, 0f, floatArrayOf(1.16f, 0.11f, 1.19f, 0.11f, 1.22f, 0.04f, 1.25f, 0.0f), 10, red)
        p.block(-0.03f, 0.03f, 0.13f, 0.16f, 0.70f, 0.78f, steel)
    }

    private fun plant(p: Piece, f: Fixture) {
        p.lathe(0f, 0f, floatArrayOf(0f, 0.13f, 0.30f, 0.18f, 0.33f, 0.18f, 0.33f, 0.15f, 0.30f, 0.0f), 10, Piece.Look(Materials.PLASTER, 0xB5643C))
        val random = java.util.Random(7)
        val h = f.height
        for (i in 0 until 16) {
            val a = i * 2.399f
            val reach = 0.16f + 0.24f * random.nextFloat()
            val tall = h * (0.62f + 0.38f * random.nextFloat())
            val green = blend(0x2E5C34, 0x6E9A4A, random.nextFloat())
            leaf(f, a, 0.30f, 0.03f, tall * 0.72f, reach * 0.55f, 0.05f, green)
            leaf(f, a, tall * 0.72f, reach * 0.55f, tall, reach, 0.045f, green)
        }
    }

    private fun leaf(f: Fixture, a: Float, y0: Float, r0: Float, y1: Float, r1: Float, half: Float, tint: Int) {
        val dx = sin(a); val dz = cos(a)
        val tx = dz; val tz = -dx
        for (side in intArrayOf(1, -1)) {
            val w = half * side
            mesh.grid(
                f.x + dx * r0 - tx * w, f.y + y0, f.z + dz * r0 - tz * w,
                tx * 2 * w, 0f, tz * 2 * w, dx * (r1 - r0), y1 - y0, dz * (r1 - r0),
                MeshBuilder.ENDS, MeshBuilder.ENDS, Materials.PLASTER, 1f, 1f, tint,
                occlusion = { _, v -> 0.6f + 0.4f * v },
            )
        }
    }

    // The floor

    /** Fills rows [from] until [to] of the floor's light map. */
    private fun floorLight(out: ByteBuffer, w: Int, h: Int, from: Int, to: Int) {
        val sizeX = room.maxX - room.minX
        val sizeZ = room.maxZ - room.minZ

        class Foot(val x: Float, val z: Float, val c: Float, val s: Float, val half: Float, val out0: Float, val out1: Float, val reach: Float)
        val feet = scene.shelves.map {
            Foot(it.x, it.z, cos(it.yaw), sin(it.yaw), it.width / 2, -it.depth, it.shelfDepth - 0.04f, it.width / 2 + it.depth + 1.1f)
        } + scene.fixtures.filter {
            it.kind != FixtureKind.DOORWAY && it.kind != FixtureKind.WINDOW && it.kind != FixtureKind.MAT && it.y < 0.5f
        }.map {
            Foot(it.x, it.z, cos(it.yaw), sin(it.yaw), it.width / 2, -it.depth / 2, it.depth / 2, it.width / 2 + it.depth + 1.1f)
        }
        // Feet by 2 m cells, so a texel only asks its neighbours.
        val cols = (sizeX / 2f).toInt() + 1
        val rows = (sizeZ / 2f).toInt() + 1
        val cells = Array(cols * rows) { ArrayList<Foot>() }
        for (f in feet) {
            val c0 = ((f.x - f.reach - room.minX) / 2f).toInt().coerceIn(0, cols - 1)
            val c1 = ((f.x + f.reach - room.minX) / 2f).toInt().coerceIn(0, cols - 1)
            val r0 = ((f.z - f.reach - room.minZ) / 2f).toInt().coerceIn(0, rows - 1)
            val r1 = ((f.z + f.reach - room.minZ) / 2f).toInt().coerceIn(0, rows - 1)
            for (r in r0..r1) for (c in c0..c1) cells[r * cols + c].add(f)
        }
        for (j in from until to) {
            if (cancelled()) return
            val z = room.minZ + (j + 0.5f) * sizeZ / h
            for (i in 0 until w) {
                val x = room.minX + (i + 0.5f) * sizeX / w
                var ao = 1f
                val here = cells[((z - room.minZ) / 2f).toInt().coerceIn(0, rows - 1) * cols + ((x - room.minX) / 2f).toInt().coerceIn(0, cols - 1)]
                for (k in here.indices) {
                    val f = here[k]
                    val dx = x - f.x; val dz = z - f.z
                    val lat = abs(dx * f.c - dz * f.s)
                    val o = dx * f.s + dz * f.c
                    val a = max(0f, lat - f.half)
                    val b = max(0f, max(f.out0 - o, o - f.out1))
                    val d = sqrt(a * a + b * b)
                    if (d < 0.85f) {
                        val t = 1f - d / 0.85f
                        ao *= 1f - 0.50f * t * t * t - 0.16f * t
                    }
                }
                val wall = min(min(x - room.minX, room.maxX - x), min(z - room.minZ, room.maxZ - z))
                if (wall < 0.5f) ao *= 0.72f + 0.28f * wall / 0.5f
                rig.shade(x, 0.01f, z, 0f, 1f, 0f, max(0.1f, ao), light)
                val at = (j * w + i) * 4
                for (k in 0..2) out.put(at + k, (light[k] * 1.42f * 127.5f).toInt().coerceIn(0, 255).toByte())
                out.put(at + 3, -1)
            }
        }
    }

    companion object {
        /** The distinct sign faces (indexes into the scene's signs), and which one each sign shows. */
        fun signFaces(scene: StoreScene): Pair<IntArray, IntArray> {
            val faces = ArrayList<Int>()
            val seen = HashMap<String, Int>()
            val layers = IntArray(scene.signs.size) { i ->
                val s = scene.signs[i]
                seen.getOrPut("${s.text}|${s.color}|${Math.round(s.width / s.height * 10)}") { faces.add(i); faces.size - 1 }
            }
            return faces.toIntArray() to layers
        }

        private const val SHELVES_A_PART = 8
        const val HEADER = 0.15f
        const val KICK = 0.10f
        const val BOARD = 0.022f
        const val FLOOR_TEXELS = 9f
        /** Cases farther than this are too small to see. */
        const val BOX_RANGE = 24f

        fun blend(a: Int, b: Int, t: Float): Int {
            val k = t.coerceIn(0f, 1f)
            fun c(shift: Int): Int {
                val x = (a shr shift) and 255; val y = (b shr shift) and 255
                return (x + (y - x) * k).toInt() shl shift
            }
            return c(16) or c(8) or c(0)
        }
    }
}
