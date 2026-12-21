package app.finlet.core.store

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

enum class StoreDensity {
    /** As on Apple TV, bit for bit: few boxes a bay until the library is large. */
    GALLERY,

    /** Full shelves at any size. */
    SHOP,
}

/**
 * Catalog -> solved store. A port of the Swift `StoreLayoutSolver`, float
 * operation for float operation: the same sections and seed give bit-identical
 * geometry (`StoreGoldenTest` holds digests the Swift code produced).
 *
 * Floor plan (top view; z grows toward the front, yaw 0 faces -Z):
 *
 *      back wall - The Wall (catalog), facing +Z
 * west wall - walk start: Kids Corner FRONT-LEFT, run continues to back
 * east wall - run continues back -> front
 *    center - double-sided gondola rows, front-most first in walk order
 * front wall - door west, the New Releases run, the returns cart, checkout
 * front zone - 2.4 m open entry strip
 *
 * Density ladder (bay = 1.8w x 2.2h x 0.5d):
 *
 *   tier | entries    | shelf heights (y)        | slots/shelf | per bay
 *   S    | ..60       | 0.9, 1.5                 | 2           | 4
 *   M    | 61..300    | 0.9, 1.5                 | 2           | 4
 *   L    | 301..1200  | 0.4, 1.2, 1.8            | 4           | 12
 *   XL   | 1201..     | 0.4, 1.2, 1.8            | 4           | 12
 *   ovfA | (overflow) | 0.25, 0.75, 1.25, 1.75   | 5           | 20
 *   ovfB | (overflow) | 0.2, 0.6, 1.0, 1.4, 1.8  | 6           | 30
 *
 * A room is filled (and its shelves made denser) before it grows. Growth caps
 * at 30 x 18 m; only a library past about 3,600 titles goes deeper.
 */
object StoreLayoutSolver {
    const val BAY_WIDTH = 1.8f
    const val BAY_HEIGHT = 2.2f
    const val BAY_DEPTH = 0.5f
    const val BOX_WIDTH = 0.28f
    const val BOX_HEIGHT = 0.4f
    const val BOX_DEPTH = 0.05f

    /** Gap between neighbouring bays along a run. */
    const val WALL_GAP = 0.3f
    private const val PITCH = BAY_WIDTH + WALL_GAP
    const val FRONT_ZONE = 2.4f
    private const val BACK_ZONE = 2.4f
    private const val CORNER_MARGIN = 1.2f
    private const val SIDE_AISLE = 2.4f
    private const val ROW_PITCH = 3.0f
    const val MIN_AISLE = 1.8f
    const val ROOM_HEIGHT = 3.0f
    const val MAX_WIDTH = 30f
    const val MAX_DEPTH = 18f
    private const val WAYPOINT_SPACING = 1.2f
    private const val BAY_NODE_OFFSET = 0.7f

    /** Spawn and section stops sit this far off the box they face. */
    const val SPAWN_OFFSET = 0.95f
    private const val SIGN_OFFSET = 0.15f

    private const val DOOR_WIDTH = 2.0f
    private const val FIXTURE_GAP = 0.3f
    private const val CHECKOUT_WIDTH = 2.2f
    private const val CHECKOUT_DEPTH = 0.55f
    private const val CHECKOUT_HEIGHT = 1.0f
    private const val CART_WIDTH = 1.2f
    private const val CART_DEPTH = 0.55f
    private const val CART_HEIGHT = 1.0f

    internal class DensityRung(val shelfHeights: FloatArray, val slotsPerShelf: Int) {
        val capacity: Int get() = shelfHeights.size * slotsPerShelf

        /**
         * Shelves fill eye-line first, lower shelf on ties. Every rung has a
         * shelf that straddles eye height, so any stocked store has an
         * eye-level box to spawn in front of.
         */
        val fillOrder: List<Float> = shelfHeights.sortedWith { a, b ->
            val da = abs(a + BOX_HEIGHT / 2 - StoreWalkParams.EYE_HEIGHT)
            val db = abs(b + BOX_HEIGHT / 2 - StoreWalkParams.EYE_HEIGHT)
            if (da == db) a.compareTo(b) else da.compareTo(db)
        }
    }

    private val nrRung = DensityRung(floatArrayOf(0.75f, 1.35f), 3)
    private val cartRung = DensityRung(floatArrayOf(0.32f, 0.72f), 4)
    private val rungs = listOf(
        DensityRung(floatArrayOf(0.9f, 1.5f), 2),
        DensityRung(floatArrayOf(0.4f, 1.2f, 1.8f), 4),
        DensityRung(floatArrayOf(0.25f, 0.75f, 1.25f, 1.75f), 5),
        DensityRung(floatArrayOf(0.2f, 0.6f, 1.0f, 1.4f, 1.8f), 6),
    )

    /** Densest rung the planner reaches for before growing the room. */
    private const val MAX_PREFERRED_RUNG = 2

    /**
     * [StoreDensity.SHOP]: a full case of shelves from the first title. A house
     * library of a hundred films looks like a shop, not a gallery, and is fewer
     * steps to walk.
     */
    private val shopRungs = listOf(
        DensityRung(floatArrayOf(0.42f, 0.94f, 1.46f), 5),
        DensityRung(floatArrayOf(0.25f, 0.75f, 1.25f, 1.75f), 5),
        DensityRung(floatArrayOf(0.25f, 0.75f, 1.25f, 1.75f), 6),
        DensityRung(floatArrayOf(0.2f, 0.6f, 1.0f, 1.4f, 1.8f), 6),
    )

    /**
     * [all]: every size of store may use every rung. [spread]: the length of
     * run a bay's boxes share, its own width when null; a whole [PITCH] spaces
     * them evenly across bays, whose boards are then one long shelf.
     */
    private class Shelving(
        val rungs: List<DensityRung>,
        val newReleases: DensityRung,
        val all: Boolean,
        val spread: Float?,
    )

    private fun shelving(density: StoreDensity) = when (density) {
        StoreDensity.GALLERY -> Shelving(rungs, nrRung, all = false, spread = null)
        StoreDensity.SHOP -> Shelving(shopRungs, shopRungs[0], all = true, spread = PITCH)
    }

    private enum class Tier(val width: Float, val depth: Float, val rowCap: Int, val rungIndices: List<Int>) {
        S(10f, 8f, 0, listOf(0, 1, 2, 3)),
        M(14f, 10f, 2, listOf(0, 1, 2, 3)),
        L(22f, 14f, Int.MAX_VALUE, listOf(1, 2, 3)),
        XL(30f, 18f, Int.MAX_VALUE, listOf(1, 2, 3)),
        ;

        companion object {
            fun forCount(n: Int): Tier = when {
                n <= 60 -> S
                n <= 300 -> M
                n <= 1200 -> L
                else -> XL
            }
        }
    }

    private class Stock(val section: StoreSection, val entries: List<CatalogEntry>)

    private class FloorPlan(
        val width: Float,
        val depth: Float,
        val rows: Int,
        val wallCap: Int,
        val rowCapPerSide: Int,
        val backCap: Int,
        val frontCap: Int,
        val rung: DensityRung,
    )

    private class BayNeeds(val catalog: Int, val newReleases: Int, val other: Int)

    /** [lateral] is the walk direction along the run; slot order follows it. */
    private class BayPosition(val box: Box3, val facing: Vec3, val lateral: Vec3)

    fun solve(
        sectioned: SectionedCatalog,
        seed: ULong,
        density: StoreDensity = StoreDensity.GALLERY,
    ): StoreBlueprint {
        val shelving = shelving(density)
        val stock = StoreSection.entries.mapNotNull { section ->
            sectioned.placements[section]?.takeIf { it.isNotEmpty() }?.let { Stock(section, it) }
        }
        val total = stock.sumOf { it.entries.size }
        val hashes = ArrayList<ULong>(total + 1)
        hashes.add(seed)
        for (s in stock) for (entry in s.entries) hashes.add(StableHash.hash(entry.id))
        val contentHash = StableHash.combine(hashes)
        if (total == 0) return emptyBlueprint(contentHash)

        val plan = floorPlan(Tier.forCount(total), stock, shelving)
        val general = generalPositions(plan)
        val backWall = backPositions(plan)
        val frontWall = frontPositions(plan)

        var generalNext = 0
        var backNext = 0
        var frontNext = 0
        val bays = ArrayList<BayPosition>()
        val placed = ArrayList<PlacedSection>()
        val slots = ArrayList<BoxSlot>(total)
        var cartIndex = -1
        for (s in stock) {
            val rung = rungFor(s.section, plan, shelving)
            val fillShelves = rung.fillOrder
            val mine = ArrayList<BayPosition>()
            val entries = s.entries
            if (s.section == StoreSection.RETURNS) {
                // SectionMapping caps the cart's contents at its capacity.
                require(entries.size <= rung.capacity) { "returns cart overfilled" }
                cartIndex = bays.size
                mine.add(cartPosition(plan))
            } else {
                val need = bayCount(entries.size, rung)
                if (s.section == StoreSection.CATALOG) {
                    while (mine.size < need && backNext < backWall.size) mine.add(backWall[backNext++])
                }
                if (s.section == StoreSection.NEW_RELEASES) {
                    while (mine.size < need && frontNext < frontWall.size) mine.add(frontWall[frontNext++])
                }
                while (mine.size < need && generalNext < general.size) mine.add(general[generalNext++])
                check(mine.size == need) { "floor plan under-allocated ${s.section}" }
            }
            val firstBay = bays.size
            val firstSlot = slots.size
            bays.addAll(mine)
            entries.forEachIndexed { i, entry ->
                val within = i % rung.capacity
                slots.add(
                    slot(
                        entry.id,
                        mine[i / rung.capacity],
                        fillShelves[within / rung.slotsPerShelf],
                        within % rung.slotsPerShelf,
                        rung.slotsPerShelf,
                        shelving.spread?.takeIf { s.section != StoreSection.RETURNS },
                    ),
                )
            }
            placed.add(
                PlacedSection(
                    s.section,
                    (firstBay until firstBay + mine.size).toList(),
                    signPosition(mine[0]),
                    firstSlot until slots.size,
                ),
            )
        }

        // The checkout always stands; so does the cart, if only empty.
        val checkout = checkoutPosition(plan)
        val checkoutIndex = bays.size
        bays.add(checkout)
        if (cartIndex < 0) {
            cartIndex = bays.size
            bays.add(cartPosition(plan))
        }
        val cart = bays[cartIndex]
        val door = Box3(
            Vec3(CORNER_MARGIN, 0f, plan.depth - WALL_GAP / 2),
            Vec3(CORNER_MARGIN + DOOR_WIDTH, BAY_HEIGHT, plan.depth),
        )
        val fixtures = listOf(
            PlacedFixture(FixtureKind.DOORWAY, door, Vec3(0f, 0f, -1f), null),
            PlacedFixture(FixtureKind.CHECKOUT_COUNTER, checkout.box, checkout.facing, checkoutIndex),
            PlacedFixture(FixtureKind.RETURNS_CART, cart.box, cart.facing, cartIndex),
        )

        // Spawn faces the first eye-level box in walk order, so walking
        // straight in reaches a highlight.
        val eye = StoreWalkParams.EYE_HEIGHT
        val anchor = slots.firstOrNull { it.frame.min.y < eye && eye < it.frame.max.y } ?: slots[0]
        val spawn = anchor.frame.center + anchor.facing * SPAWN_OFFSET

        return StoreBlueprint(
            layout = StoreLayout(
                roomBounds = Box3(Vec3.ZERO, Vec3(plan.width, ROOM_HEIGHT, plan.depth)),
                colliders = bays.map { it.box },
                slots = slots,
                spawnPosition = Vec3(spawn.x, eye, spawn.z),
                spawnYaw = atan2(anchor.facing.x, anchor.facing.z),
            ),
            sections = placed,
            fixtures = fixtures,
            walkGraph = walkGraph(plan, bays),
            contentHash = contentHash,
        )
    }

    private fun rungFor(section: StoreSection, plan: FloorPlan, shelving: Shelving): DensityRung = when (section) {
        StoreSection.NEW_RELEASES -> shelving.newReleases
        StoreSection.RETURNS -> cartRung
        else -> plan.rung
    }

    // Floor-plan sizing

    private fun bayCount(entries: Int, rung: DensityRung): Int = (entries + rung.capacity - 1) / rung.capacity

    /** Bays that fit along a run of this free length. */
    private fun runCount(length: Float): Int = maxOf(0, floor((length + WALL_GAP + 0.001f) / PITCH).toInt())

    /** Gondola rows that fit between the back and front zones. */
    private fun maxRows(depth: Float): Int {
        val free = depth - BACK_ZONE - FRONT_ZONE - 2 * BAY_DEPTH
        if (free < -0.001f) return 0
        return floor((free + 0.001f) / ROW_PITCH).toInt() + 1
    }

    private fun nrRunStartX(): Float = CORNER_MARGIN + DOOR_WIDTH + FIXTURE_GAP

    private fun cartMinX(width: Float): Float =
        width - CORNER_MARGIN - CHECKOUT_WIDTH - FIXTURE_GAP - CART_WIDTH

    private fun frontCap(width: Float): Int = runCount(cartMinX(width) - FIXTURE_GAP - nrRunStartX())

    /** Returns is absent: the cart is a fixed fixture. */
    private fun bayNeeds(stock: List<Stock>, rung: DensityRung, newReleasesRung: DensityRung): BayNeeds {
        var catalog = 0
        var newReleases = 0
        var other = 0
        for (s in stock) {
            when (s.section) {
                StoreSection.RETURNS -> Unit
                StoreSection.NEW_RELEASES -> newReleases += bayCount(s.entries.size, newReleasesRung)
                StoreSection.CATALOG -> catalog += bayCount(s.entries.size, rung)
                else -> other += bayCount(s.entries.size, rung)
            }
        }
        return BayNeeds(catalog, newReleases, other)
    }

    /** Candidate rooms from the tier's base to the cap, keeping a store-ish aspect. */
    private fun dimsSchedule(tier: Tier): List<FloatArray> {
        var width = tier.width
        var depth = tier.depth
        val out = arrayListOf(floatArrayOf(width, depth))
        while (width < MAX_WIDTH - 0.01f || depth < MAX_DEPTH - 0.01f) {
            if (depth < MAX_DEPTH - 0.01f && (depth <= width * 0.62f || width >= MAX_WIDTH - 0.01f)) {
                depth = minOf(depth + PITCH, MAX_DEPTH)
            } else {
                width = minOf(width + PITCH, MAX_WIDTH)
            }
            out.add(floatArrayOf(width, depth))
        }
        return out
    }

    private fun tryFit(
        width: Float,
        depth: Float,
        rowStageCap: Int,
        needs: BayNeeds,
        rung: DensityRung,
    ): FloorPlan? {
        val wallCap = runCount(depth - FRONT_ZONE - BACK_ZONE)
        val backCap = runCount(width - 2 * CORNER_MARGIN)
        val front = frontCap(width)
        val rowSide = runCount(width - 2 * SIDE_AISLE)
        // The Wall is ALWAYS the back wall, and New Releases the front: the
        // room widens until they fit, and only the widest room may spill.
        if (needs.catalog > backCap && width < MAX_WIDTH - 0.01f) return null
        if (needs.newReleases > front && width < MAX_WIDTH - 0.01f) return null
        val generalNeed = needs.other + maxOf(0, needs.catalog - backCap) + maxOf(0, needs.newReleases - front)
        val deficit = generalNeed - 2 * wallCap
        val rows = if (deficit <= 0 || rowSide == 0) {
            0
        } else {
            minOf((deficit + 2 * rowSide - 1) / (2 * rowSide), rowStageCap, maxRows(depth))
        }
        if (2 * wallCap + rows * 2 * rowSide < generalNeed) return null
        return FloorPlan(width, depth, rows, wallCap, rowSide, backCap, front, rung)
    }

    private fun floorPlan(tier: Tier, stock: List<Stock>, shelving: Shelving): FloorPlan {
        val rungs = shelving.rungs
        val rungIndices = if (shelving.all) rungs.indices.toList() else tier.rungIndices
        val schedule = dimsSchedule(tier)
        val rowStages =
            if (tier.rowCap == Int.MAX_VALUE) intArrayOf(Int.MAX_VALUE) else intArrayOf(tier.rowCap, Int.MAX_VALUE)
        val needsByRung = rungs.map { bayNeeds(stock, it, shelving.newReleases) }
        // Fill a room before growing it: at each size try the sparsest rung
        // first. The densest is a last resort (its boxes touch the board above).
        for (stageCap in rowStages) {
            for (dims in schedule) {
                for (i in rungIndices) {
                    if (i > MAX_PREFERRED_RUNG) continue
                    tryFit(dims[0], dims[1], stageCap, needsByRung[i], rungs[i])?.let { return it }
                }
            }
        }
        for (i in rungIndices) {
            if (i <= MAX_PREFERRED_RUNG) continue
            for (stageCap in rowStages) {
                for (dims in schedule) {
                    tryFit(dims[0], dims[1], stageCap, needsByRung[i], rungs[i])?.let { return it }
                }
            }
        }
        // Past about 3,600 titles: max density, and the room grows deeper.
        val last = rungIndices.last()
        var depth = MAX_DEPTH
        while (true) {
            depth += ROW_PITCH
            tryFit(MAX_WIDTH, depth, Int.MAX_VALUE, needsByRung[last], rungs[last])?.let { return it }
        }
    }

    // Bay positions

    /**
     * The serpentine chain in walk order: west wall front -> back, east wall
     * back -> front, then gondola rows front-most first (+Z face west -> east,
     * -Z face east -> west). Sections consume it contiguously.
     */
    private fun generalPositions(plan: FloorPlan): List<BayPosition> {
        val out = ArrayList<BayPosition>()
        for (i in 0 until plan.wallCap) {
            val zMax = plan.depth - FRONT_ZONE - i.toFloat() * PITCH
            out.add(
                BayPosition(
                    Box3(Vec3(0f, 0f, zMax - BAY_WIDTH), Vec3(BAY_DEPTH, BAY_HEIGHT, zMax)),
                    Vec3(1f, 0f, 0f),
                    Vec3(0f, 0f, -1f),
                ),
            )
        }
        for (i in 0 until plan.wallCap) {
            val zMin = BACK_ZONE + i.toFloat() * PITCH
            out.add(
                BayPosition(
                    Box3(
                        Vec3(plan.width - BAY_DEPTH, 0f, zMin),
                        Vec3(plan.width, BAY_HEIGHT, zMin + BAY_WIDTH),
                    ),
                    Vec3(-1f, 0f, 0f),
                    Vec3(0f, 0f, 1f),
                ),
            )
        }
        for (row in plan.rows - 1 downTo 0) {
            val zBack = BACK_ZONE + row.toFloat() * ROW_PITCH
            for (j in 0 until plan.rowCapPerSide) {
                val x0 = SIDE_AISLE + j.toFloat() * PITCH
                out.add(
                    BayPosition(
                        Box3(
                            Vec3(x0, 0f, zBack + BAY_DEPTH),
                            Vec3(x0 + BAY_WIDTH, BAY_HEIGHT, zBack + 2 * BAY_DEPTH),
                        ),
                        Vec3(0f, 0f, 1f),
                        Vec3(1f, 0f, 0f),
                    ),
                )
            }
            for (j in plan.rowCapPerSide - 1 downTo 0) {
                val x0 = SIDE_AISLE + j.toFloat() * PITCH
                out.add(
                    BayPosition(
                        Box3(Vec3(x0, 0f, zBack), Vec3(x0 + BAY_WIDTH, BAY_HEIGHT, zBack + BAY_DEPTH)),
                        Vec3(0f, 0f, -1f),
                        Vec3(-1f, 0f, 0f),
                    ),
                )
            }
        }
        return out
    }

    /** The Wall: back-wall run, west -> east. */
    private fun backPositions(plan: FloorPlan): List<BayPosition> = (0 until plan.backCap).map { j ->
        val x0 = CORNER_MARGIN + j.toFloat() * PITCH
        BayPosition(
            Box3(Vec3(x0, 0f, 0f), Vec3(x0 + BAY_WIDTH, BAY_HEIGHT, BAY_DEPTH)),
            Vec3(0f, 0f, 1f),
            Vec3(1f, 0f, 0f),
        )
    }

    /** New Releases: between the door and the cart, newest nearest the door. */
    private fun frontPositions(plan: FloorPlan): List<BayPosition> = (0 until plan.frontCap).map { j ->
        val x0 = nrRunStartX() + j.toFloat() * PITCH
        BayPosition(
            Box3(
                Vec3(x0, 0f, plan.depth - BAY_DEPTH),
                Vec3(x0 + BAY_WIDTH, BAY_HEIGHT, plan.depth),
            ),
            Vec3(0f, 0f, -1f),
            Vec3(1f, 0f, 0f),
        )
    }

    private fun cartPosition(plan: FloorPlan): BayPosition {
        val x0 = cartMinX(plan.width)
        return BayPosition(
            Box3(
                Vec3(x0, 0f, plan.depth - CART_DEPTH),
                Vec3(x0 + CART_WIDTH, CART_HEIGHT, plan.depth),
            ),
            Vec3(0f, 0f, -1f),
            Vec3(1f, 0f, 0f),
        )
    }

    private fun checkoutPosition(plan: FloorPlan): BayPosition {
        val x0 = plan.width - CORNER_MARGIN - CHECKOUT_WIDTH
        return BayPosition(
            Box3(
                Vec3(x0, 0f, plan.depth - CHECKOUT_DEPTH),
                Vec3(x0 + CHECKOUT_WIDTH, CHECKOUT_HEIGHT, plan.depth),
            ),
            Vec3(0f, 0f, -1f),
            Vec3(1f, 0f, 0f),
        )
    }

    private fun slot(itemId: String, bay: BayPosition, shelfY: Float, lane: Int, slotsPerShelf: Int, spread: Float?): BoxSlot {
        val unitWidth = spread ?: abs(bay.box.size dot bay.lateral)
        val unitDepth = abs(bay.box.size dot bay.facing)
        val along = (lane.toFloat() + 0.5f) * unitWidth / slotsPerShelf.toFloat()
        val flat = bay.box.center +
            bay.facing * (unitDepth / 2 + BOX_DEPTH / 2) +
            bay.lateral * (along - unitWidth / 2)
        val center = Vec3(flat.x, shelfY + BOX_HEIGHT / 2, flat.z)
        val half = bay.facing.absolute() * (BOX_DEPTH / 2) +
            bay.lateral.absolute() * (BOX_WIDTH / 2) +
            Vec3(0f, BOX_HEIGHT / 2, 0f)
        return BoxSlot(itemId, Box3(center - half, center + half), bay.facing)
    }

    private fun signPosition(bay: BayPosition): Vec3 {
        val unitDepth = abs(bay.box.size dot bay.facing)
        val p = bay.box.center + bay.facing * (unitDepth / 2 + SIGN_OFFSET)
        return Vec3(p.x, BAY_HEIGHT, p.z)
    }

    // Walk graph

    /**
     * Aisle centrelines, then one node per bay attached to the nearest aisle
     * node. As in Swift, a bay edge is only a hint: in a room with few rows it
     * can cross a shelf. [StoreRouter] checks edges before it walks them.
     */
    private fun walkGraph(plan: FloorPlan, bays: List<BayPosition>): WalkGraph {
        val builder = GraphBuilder()
        val y = StoreWalkParams.EYE_HEIGHT
        val westX = BAY_DEPTH + (SIDE_AISLE - BAY_DEPTH) / 2
        val eastX = plan.width - westX
        val corridorZs = arrayListOf(BAY_DEPTH + (BACK_ZONE - BAY_DEPTH) / 2)
        for (row in 0 until maxOf(0, plan.rows - 1)) {
            corridorZs.add(BACK_ZONE + row.toFloat() * ROW_PITCH + 2 * BAY_DEPTH + 1.0f)
        }
        corridorZs.add(plan.depth - FRONT_ZONE / 2)

        builder.polyline(corridorZs.reversed().map { Vec3(westX, y, it) })
        for (z in corridorZs) builder.polyline(listOf(Vec3(westX, y, z), Vec3(eastX, y, z)))
        builder.polyline(corridorZs.map { Vec3(eastX, y, it) })

        val aisleNodeCount = builder.nodes.size
        for (bay in bays) {
            val p = bay.box.center + bay.facing * (BAY_DEPTH / 2 + BAY_NODE_OFFSET)
            builder.attach(Vec3(p.x, y, p.z), aisleNodeCount)
        }
        return WalkGraph(builder.nodes, builder.edges)
    }

    private class GraphBuilder {
        val nodes = ArrayList<Vec3>()
        val edges = ArrayList<WalkEdge>()
        private val index = HashMap<Long, Int>()

        private fun node(p: Vec3): Int {
            val key = ((p.x * 1000f).roundToInt().toLong() shl 32) or
                ((p.z * 1000f).roundToInt().toLong() and 0xffffffffL)
            index[key]?.let { return it }
            nodes.add(p)
            index[key] = nodes.size - 1
            return nodes.size - 1
        }

        fun polyline(points: List<Vec3>) {
            if (points.isEmpty()) return
            var previous = node(points[0])
            for (i in 1 until points.size) {
                val a = points[i - 1]
                val b = points[i]
                val steps = maxOf(1, ceil((b - a).length / WAYPOINT_SPACING).toInt())
                for (step in 1..steps) {
                    val next = node(a + (b - a) * (step.toFloat() / steps.toFloat()))
                    if (next != previous) edges.add(WalkEdge(previous, next))
                    previous = next
                }
            }
        }

        fun attach(point: Vec3, count: Int) {
            val added = node(point)
            var best = 0
            var bestDistance = Float.MAX_VALUE
            for (i in 0 until count) {
                val d = (nodes[i] - point).lengthSquared
                if (d < bestDistance) {
                    best = i
                    bestDistance = d
                }
            }
            if (added != best) edges.add(WalkEdge(added, best))
        }
    }

    /** Degenerate but valid: a small empty room the walker can stand in. */
    private fun emptyBlueprint(contentHash: ULong): StoreBlueprint {
        val plan = FloorPlan(6f, 5f, 0, 0, 0, 0, 0, rungs[0])
        return StoreBlueprint(
            layout = StoreLayout(
                roomBounds = Box3(Vec3.ZERO, Vec3(plan.width, ROOM_HEIGHT, plan.depth)),
                colliders = emptyList(),
                slots = emptyList(),
                spawnPosition = Vec3(plan.width / 2, StoreWalkParams.EYE_HEIGHT, plan.depth - FRONT_ZONE / 2),
                spawnYaw = 0f,
            ),
            sections = emptyList(),
            fixtures = emptyList(),
            walkGraph = walkGraph(plan, emptyList()),
            contentHash = contentHash,
        )
    }
}
