package app.finlet.core.store

/** One box on a shelf: where it sits and which item it shows. */
data class BoxSlot(
    val itemId: String,
    val frame: Box3,
    /** Unit normal the cover faces, always ±X or ±Z. */
    val facing: Vec3,
)

/** The walkable world: room, solid geometry, shelved boxes and spawn. */
data class StoreLayout(
    /** Outer walls; the walker stays inside. */
    val roomBounds: Box3,
    /** Solid obstacles (shelf bays, the checkout counter, the cart). */
    val colliders: List<Box3>,
    /** In walk order: section by section, shelf order within. */
    val slots: List<BoxSlot>,
    /** The eye point. */
    val spawnPosition: Vec3,
    val spawnYaw: Float,
)

/** Undirected edge between two [WalkGraph] nodes. */
data class WalkEdge(val a: Int, val b: Int)

/** Aisle waypoints over the solved floor plan. */
data class WalkGraph(val nodes: List<Vec3>, val edges: List<WalkEdge>)

/** A section's real estate. */
data class PlacedSection(
    val section: StoreSection,
    /** Indices into [StoreLayout.colliders] for this section's bays. */
    val bayIndices: List<Int>,
    /** Where the sign hangs: top centre of the first bay. */
    val signPosition: Vec3,
    /** This section's slots, as a range of [StoreLayout.slots]. */
    val slotRange: IntRange,
)

enum class FixtureKind(val raw: String) {
    DOORWAY("doorway"),
    CHECKOUT_COUNTER("checkoutCounter"),
    RETURNS_CART("returnsCart"),
}

/**
 * Store furniture that is not shelving. The doorway is a marker on the front
 * wall with no collider; the checkout and the cart are solid.
 */
data class PlacedFixture(
    val kind: FixtureKind,
    val box: Box3,
    val facing: Vec3,
    /** Index into [StoreLayout.colliders] when solid. */
    val colliderIndex: Int?,
)

/** The full solved store. */
data class StoreBlueprint(
    val layout: StoreLayout,
    val sections: List<PlacedSection>,
    val fixtures: List<PlacedFixture>,
    val walkGraph: WalkGraph,
    /** Stable hash of the seed and the ids in shelf order. */
    val contentHash: ULong,
)
