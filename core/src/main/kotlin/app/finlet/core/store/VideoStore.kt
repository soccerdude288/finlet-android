package app.finlet.core.store

/** One line of the section directory, and where its traveller stands. */
data class SectionStop(
    val section: StoreSection,
    /** The sign's name. */
    val title: String,
    /** Sparse sections shelved here too. */
    val includes: List<StoreSection>,
    /** This section's slots, as a range of the layout's. */
    val slots: IntRange,
    /** The box faced on arrival. */
    val slot: Int,
    val x: Float,
    val z: Float,
    val yaw: Float,
) {
    val count: Int get() = slots.count()
}

/** One title in the list form of the shelves. Every number counts from 1. */
data class ShelfListItem(
    val itemId: String,
    val title: String,
    val slot: Int,
    /** Which bay of the section, and which shelf of it from the top. */
    val bay: Int,
    val shelf: Int,
    /** Which title of the section. */
    val position: Int,
)

/** The shelves as a list, for a screen reader: the same boxes in the same order. */
data class ShelfListSection(
    val section: StoreSection,
    val title: String,
    val includes: List<StoreSection>,
    val items: List<ShelfListItem>,
)

/**
 * A solved store and what is worked out from it once. Build it off the main
 * thread; it is immutable and safe to share afterwards.
 */
class VideoStore(val sectioned: SectionedCatalog, val blueprint: StoreBlueprint) {
    val world = StoreWorld(blueprint.layout)
    val shelves = ShelfMap(world)

    /** Sections with stock, in walk order. */
    val directory: List<SectionStop> = blueprint.sections.map { placed ->
        // The middle of its first bay's eye-level shelf: from the end one, half
        // the view would be the wall beside it.
        val shelf = placed.slotRange.filter { straddlesEye(it) && bayOf(placed, it) == 0 }
        val slot = shelf.getOrNull(shelf.size / 2) ?: placed.slotRange.first
        SectionStop(
            section = placed.section,
            title = placed.section.displayName,
            includes = includedIn(placed.section),
            slots = placed.slotRange,
            slot = slot,
            x = world.slotX(slot) + world.facingX(slot) * StoreLayoutSolver.SPAWN_OFFSET,
            z = world.slotZ(slot) + world.facingZ(slot) * StoreLayoutSolver.SPAWN_OFFSET,
            yaw = ShelfMap.yawToward(-world.facingX(slot), -world.facingZ(slot)),
        )
    }

    /**
     * Just inside the door, looking across the shop floor: where a first visit
     * starts. The layout's own spawn, a nose's length from a shelf, stands in
     * where there is no door or no room beside it.
     */
    val entrance: ScenePose = run {
        val layout = blueprint.layout
        val door = blueprint.fixtures.firstOrNull { it.kind == FixtureKind.DOORWAY }?.box
        val x = door?.center?.x ?: 0f
        val z = (door?.min?.z ?: 0f) - ENTRANCE_STEP
        if (door != null && world.isClear(x, z, StoreController.RADIUS)) {
            ScenePose(Vec3(x, StoreWalkParams.EYE_HEIGHT, z), ENTRANCE_YAW, StoreController.FOV_WALK)
        } else {
            ScenePose(layout.spawnPosition, layout.spawnYaw, StoreController.FOV_WALK)
        }
    }

    private val entriesById: Map<String, CatalogEntry> =
        sectioned.placements.values.flatten().associateBy { it.id }

    private val router by lazy { StoreRouter(world, blueprint.walkGraph) }

    fun entry(itemId: String): CatalogEntry? = entriesById[itemId]
    fun entry(slot: Int): CatalogEntry? = blueprint.layout.slots.getOrNull(slot)?.let { entriesById[it.itemId] }
    fun sectionOf(slot: Int): StoreSection? = blueprint.sections.firstOrNull { slot in it.slotRange }?.section

    /** A walkable path to a section (x, z pairs), or null. */
    fun route(fromX: Float, fromZ: Float, stop: SectionStop): FloatArray? =
        router.route(fromX, fromZ, stop.x, stop.z)

    /** Works out the route map now rather than at the first fast travel. */
    fun prepareRoutes() {
        router.nodeCount
    }

    /** The whole store as data for a renderer. */
    val scene: StoreScene by lazy { StoreSceneBuilder.build(this) }

    val shelfList: List<ShelfListSection> by lazy {
        blueprint.sections.map { placed ->
            val rows = placed.slotRange.groupBy { bayOf(placed, it) }
                .mapValues { (_, slots) -> slots.map { rowKey(it) }.distinct().sortedDescending() }
            ShelfListSection(
                placed.section,
                placed.section.displayName,
                includedIn(placed.section),
                placed.slotRange.mapIndexed { n, slot ->
                    val id = blueprint.layout.slots[slot].itemId
                    val bay = bayOf(placed, slot)
                    ShelfListItem(
                        itemId = id,
                        title = entriesById[id]?.title ?: id,
                        slot = slot,
                        bay = bay + 1,
                        shelf = rows.getValue(bay).indexOf(rowKey(slot)) + 1,
                        position = n + 1,
                    )
                },
            )
        }
    }

    internal fun rowKey(slot: Int): Int = Math.round(world.slotY(slot) * 100)

    /** Which of the section's bays a slot rests against. */
    internal fun bayOf(placed: PlacedSection, slot: Int): Int {
        val c = blueprint.layout.slots[slot].frame.center
        val index = placed.bayIndices.indexOfFirst {
            val b = blueprint.layout.colliders[it]
            c.x > b.min.x - REST && c.x < b.max.x + REST && c.z > b.min.z - REST && c.z < b.max.z + REST &&
                slotFacesOutOf(b, slot)
        }
        return maxOf(0, index)
    }

    private fun slotFacesOutOf(bay: Box3, slot: Int): Boolean {
        val c = bay.center
        return (world.slotX(slot) - c.x) * world.facingX(slot) + (world.slotZ(slot) - c.z) * world.facingZ(slot) > 0f
    }

    private fun straddlesEye(slot: Int): Boolean {
        val frame = blueprint.layout.slots[slot].frame
        return frame.min.y < StoreWalkParams.EYE_HEIGHT && StoreWalkParams.EYE_HEIGHT < frame.max.y
    }

    /** Follows the fold chain, so a section folded twice is listed at its final host. */
    private fun includedIn(host: StoreSection): List<StoreSection> = StoreSection.entries.filter { s ->
        var at = s
        while (true) at = sectioned.merged[at] ?: break
        at == host && s != host
    }

    companion object {
        private const val REST = 0.1f
        private const val ENTRANCE_STEP = 0.9f

        /** Along the front of the shop, the door being in its west corner: new releases on one hand, the aisles on the other. */
        private const val ENTRANCE_YAW = -(Math.PI * 5 / 12).toFloat()

        /** [entries] must already be gated: the store shows everything it is given. */
        fun build(
            entries: List<CatalogEntry>,
            seed: ULong,
            kidsMaxRank: Int = StoreCatalog.KIDS_MAX_RANK,
            density: StoreDensity = StoreDensity.GALLERY,
        ): VideoStore {
            val sectioned = SectionMapping.assign(entries, kidsMaxRank)
            return VideoStore(sectioned, StoreLayoutSolver.solve(sectioned, seed, density))
        }
    }
}
