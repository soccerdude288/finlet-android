package app.finlet.core.store

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the Swift `StoreLayoutTests`, with 5,000 titles on the ladder. */
class StoreLayoutSolverTest {
    private val counts = listOf(0, 1, 12, 60, 61, 137, 400, 1200, 3000, 5000)

    private fun solve(n: Int) = StoreLayoutSolver.solve(StoreTestSupport.catalog(n), 5uL)

    private fun overlaps(a: Box3, b: Box3) =
        a.min.x < b.max.x && b.min.x < a.max.x && a.min.y < b.max.y && b.min.y < a.max.y &&
            a.min.z < b.max.z && b.min.z < a.max.z

    private fun inside(b: Box3, room: Box3, e: Float = 1e-4f) =
        b.min.x >= room.min.x - e && b.max.x <= room.max.x + e && b.min.y >= room.min.y - e &&
            b.max.y <= room.max.y + e && b.min.z >= room.min.z - e && b.max.z <= room.max.z + e

    private fun Vec3.axis(i: Int) = when (i) { 0 -> x; 1 -> y; else -> z }

    private fun rayHits(box: Box3, o: Vec3, d: Vec3): Boolean {
        var t0 = 0f
        var t1 = 1000f
        for (i in 0..2) {
            if (abs(d.axis(i)) < 1e-6f) {
                if (o.axis(i) < box.min.axis(i) || o.axis(i) > box.max.axis(i)) return false
            } else {
                val a = (box.min.axis(i) - o.axis(i)) / d.axis(i)
                val b = (box.max.axis(i) - o.axis(i)) / d.axis(i)
                t0 = max(t0, min(a, b))
                t1 = min(t1, max(a, b))
            }
        }
        return t0 <= t1
    }

    private fun isConnected(graph: WalkGraph): Boolean {
        if (graph.nodes.isEmpty()) return false
        val next = List(graph.nodes.size) { ArrayList<Int>() }
        for (e in graph.edges) { next[e.a].add(e.b); next[e.b].add(e.a) }
        val seen = BooleanArray(graph.nodes.size)
        val queue = ArrayDeque(listOf(0))
        seen[0] = true
        while (queue.isNotEmpty()) for (m in next[queue.removeFirst()]) if (!seen[m]) { seen[m] = true; queue.add(m) }
        return seen.all { it }
    }

    /** Per-collider facing, recovered from a slot resting against it. */
    private fun bayFacings(layout: StoreLayout): List<Vec3?> {
        val out = arrayOfNulls<Vec3>(layout.colliders.size)
        for (slot in layout.slots) {
            val probe = slot.frame.center -
                slot.facing * (StoreLayoutSolver.BOX_DEPTH / 2 + StoreLayoutSolver.BAY_DEPTH / 2)
            val i = layout.colliders.indexOfFirst { it.contains(probe) }
            if (i >= 0) out[i] = slot.facing
        }
        return out.toList()
    }

    // Seeded utilities

    @Test
    fun splitMix64ReferenceVectors() {
        val rng = SplitMix64(0uL)
        assertEquals(0xe220a8397b1dcdafuL, rng.next())
        assertEquals(0x6e789e6aa1b965f4uL, rng.next())
        assertEquals(0x06c45d188009454fuL, rng.next())
        val a = SplitMix64(1234uL)
        val b = SplitMix64(1234uL)
        assertEquals(List(10) { a.next() }, List(10) { b.next() })
        assertNotEquals(SplitMix64(1235uL).next(), SplitMix64(1234uL).next())
    }

    @Test
    fun stableHashReferenceVectors() {
        assertEquals(0xcbf29ce484222325uL, StableHash.hash(""))
        assertEquals(0xaf63dc4c8601ec8cuL, StableHash.hash("a"))
        assertEquals(0xa430d84680aabd0buL, StableHash.hash("hello"))
    }

    @Test
    fun stableHashCombiningIsOrderSensitive() {
        assertEquals(StableHash.hash(""), StableHash.combine(emptyList()))
        assertEquals(StableHash.combine(listOf(1uL, 2uL)), StableHash.combine(listOf(1uL, 2uL)))
        assertNotEquals(StableHash.combine(listOf(1uL, 2uL)), StableHash.combine(listOf(2uL, 1uL)))
        assertNotEquals(StableHash.combine(listOf(1uL)), StableHash.combine(listOf(1uL, 0uL)))
    }

    // Determinism

    @Test
    fun solveIsDeterministic() {
        val c = StoreTestSupport.catalog(137)
        assertEquals(StoreLayoutSolver.solve(c, 42uL), StoreLayoutSolver.solve(c, 42uL))
    }

    @Test
    fun solveIgnoresMapOrder() {
        val forward = StoreTestSupport.catalog(137).placements
        val reversed = LinkedHashMap<StoreSection, List<CatalogEntry>>()
        for (s in StoreSection.entries.reversed()) forward[s]?.let { reversed[s] = it }
        assertEquals(
            StoreLayoutSolver.solve(SectionedCatalog(forward), 7uL),
            StoreLayoutSolver.solve(SectionedCatalog(reversed), 7uL),
        )
    }

    @Test
    fun seedOnlyAffectsTheContentHash() {
        val c = StoreTestSupport.catalog(60)
        val a = StoreLayoutSolver.solve(c, 1uL)
        val b = StoreLayoutSolver.solve(c, 2uL)
        assertNotEquals(a.contentHash, b.contentHash)
        assertEquals(a.copy(contentHash = 0uL), b.copy(contentHash = 0uL))
    }

    @Test
    fun contentHashFormula() {
        val c = StoreTestSupport.catalog(12)
        val expected = StableHash.combine(listOf(99uL) + StoreTestSupport.walkOrderedIds(c).map { StableHash.hash(it) })
        assertEquals(expected, StoreLayoutSolver.solve(c, 99uL).contentHash)
    }

    // Scaling

    @Test
    fun everyEntryGetsExactlyOneSlotInWalkOrder() {
        for (n in counts) {
            val c = StoreTestSupport.catalog(n)
            assertEquals(
                "n=$n", StoreTestSupport.walkOrderedIds(c),
                StoreLayoutSolver.solve(c, 5uL).layout.slots.map { it.itemId },
            )
        }
    }

    @Test
    fun noBaysOrBoxesOverlapAndEverythingIsInsideTheRoom() {
        for (n in counts) {
            val layout = solve(n).layout
            val bays = layout.colliders
            for (i in bays.indices) {
                assertTrue("n=$n bay $i outside", inside(bays[i], layout.roomBounds))
                for (j in i + 1 until bays.size) assertFalse("n=$n bays $i/$j", overlaps(bays[i], bays[j]))
            }
            for (slot in layout.slots) assertTrue("n=$n ${slot.itemId}", inside(slot.frame, layout.roomBounds))
            // Beyond the Swift test: boxes overlap neither each other nor a bay.
            if (n > 1500) continue
            for (i in layout.slots.indices) {
                val a = layout.slots[i].frame
                for (j in i + 1 until layout.slots.size) assertFalse("n=$n boxes $i/$j", overlaps(a, layout.slots[j].frame))
                val shrunk = Box3(a.min + Vec3(1e-3f, 1e-3f, 1e-3f), a.max - Vec3(1e-3f, 1e-3f, 1e-3f))
                for (bay in bays) assertFalse("n=$n box $i in a bay", overlaps(shrunk, bay))
            }
        }
    }

    @Test
    fun facingBayFrontsKeepTheAisle() {
        for (n in counts.filter { it > 0 }) {
            val blueprint = solve(n)
            val layout = blueprint.layout
            val fixtures = blueprint.fixtures.mapNotNull { it.colliderIndex }.toSet()
            val facings = bayFacings(layout)
            val bays = layout.colliders
            for (i in bays.indices) {
                val fi = facings[i]
                if (fi == null) {
                    assertTrue("n=$n bay $i has no slot", i in fixtures)
                    continue
                }
                for (j in i + 1 until bays.size) {
                    val fj = facings[j] ?: continue
                    if ((fi + fj).length >= 1e-4f) continue
                    val axis = if (abs(fi.x) > 0.5f) 0 else 2
                    val lateral = 2 - axis
                    if (!(bays[i].min.axis(lateral) < bays[j].max.axis(lateral) &&
                            bays[j].min.axis(lateral) < bays[i].max.axis(lateral))
                    ) {
                        continue
                    }
                    val frontI = if (fi.axis(axis) > 0) bays[i].max.axis(axis) else bays[i].min.axis(axis)
                    val frontJ = if (fj.axis(axis) > 0) bays[j].max.axis(axis) else bays[j].min.axis(axis)
                    val gap = if (fi.axis(axis) > 0) frontJ - frontI else frontI - frontJ
                    if (gap <= 0) continue // back to back
                    assertTrue("n=$n aisle $i/$j is $gap", gap >= StoreLayoutSolver.MIN_AISLE - 1e-3f)
                }
            }
        }
    }

    @Test
    fun spawnIsInsideTheRoomAlignedWithAnEyeLevelBox() {
        val eye = StoreWalkParams.EYE_HEIGHT
        for (n in counts.filter { it > 0 }) {
            val layout = solve(n).layout
            assertTrue("n=$n", layout.roomBounds.contains(layout.spawnPosition))
            assertTrue("n=$n", layout.colliders.none { it.contains(layout.spawnPosition) })
            val forward = Vec3(-sin(layout.spawnYaw), 0f, -cos(layout.spawnYaw))
            assertTrue(
                "n=$n: no eye-level box ahead",
                layout.slots.any {
                    it.frame.min.y < eye && eye < it.frame.max.y && rayHits(it.frame, layout.spawnPosition, forward)
                },
            )
        }
    }

    @Test
    fun walkGraphIsConnected() {
        for (n in counts.filter { it > 0 }) {
            val graph = solve(n).walkGraph
            for (e in graph.edges) assertTrue(e.a in graph.nodes.indices && e.b in graph.nodes.indices)
            assertTrue("n=$n", isConnected(graph))
        }
    }

    /** Swift's own ladder: past 3,000 the densest rung makes this non-monotone. */
    @Test
    fun bayCountIsMonotoneOnTheSwiftLadder() {
        var previous = -1
        for (n in counts.filter { it <= 3000 }) {
            val count = solve(n).layout.colliders.size
            assertTrue("n=$n: $count < $previous", count >= previous)
            previous = count
        }
    }

    @Test
    fun midSizeLibraryDensifiesBeforeGrowingTheRoom() {
        val layout = solve(180).layout
        assertTrue(layout.roomBounds.size.x < StoreLayoutSolver.MAX_WIDTH - 0.01f)
        assertTrue(layout.roomBounds.size.z < StoreLayoutSolver.MAX_DEPTH - 0.01f)
        assertTrue(layout.slots.map { Math.round(it.frame.min.y * 100) }.toSet().size >= 3)
    }

    // Sections

    @Test
    fun placedSectionsPartitionTheBaysAndTheSlots() {
        for (n in listOf(12, 137, 1200)) {
            val blueprint = solve(n)
            val claimed = HashSet<Int>()
            var nextSlot = 0
            for (placed in blueprint.sections) {
                assertTrue(placed.bayIndices.isNotEmpty())
                for (i in placed.bayIndices) assertTrue("bay $i claimed twice", claimed.add(i))
                val first = blueprint.layout.colliders[placed.bayIndices[0]]
                assertEquals(StoreLayoutSolver.BAY_HEIGHT, placed.signPosition.y, 1e-4f)
                val flat = Vec3(first.center.x, StoreLayoutSolver.BAY_HEIGHT, first.center.z)
                assertTrue((placed.signPosition - flat).length < 1f)
                assertEquals(nextSlot, placed.slotRange.first)
                nextSlot = placed.slotRange.last + 1
            }
            assertEquals(blueprint.layout.slots.size, nextSlot)
            val fixtures = blueprint.fixtures.mapNotNull { it.colliderIndex }
            assertEquals(blueprint.layout.colliders.indices.toSet(), claimed + fixtures)
            val order = blueprint.sections.map { it.section }
            assertEquals(StoreSection.entries.filter { it in order }, order)
        }
    }

    @Test
    fun kidsCornerIsFrontLeftAndTheWallIsAtTheBack() {
        for (n in listOf(60, 400, 1200)) {
            val blueprint = solve(n)
            val kids = blueprint.sections.first { it.section == StoreSection.KIDS }
            val bay = blueprint.layout.colliders[kids.bayIndices[0]]
            assertEquals(0f, bay.min.x, 1e-4f)
            assertTrue(bay.center.z > blueprint.layout.roomBounds.max.z / 2)
            for (i in blueprint.sections.first { it.section == StoreSection.CATALOG }.bayIndices) {
                assertEquals(0f, blueprint.layout.colliders[i].min.z, 1e-4f)
            }
        }
    }

    // Storefront

    @Test
    fun storefrontFixturesAreAlwaysThere() {
        for (n in listOf(1, 137, 1200)) {
            val blueprint = solve(n)
            assertEquals(FixtureKind.entries.toSet(), blueprint.fixtures.map { it.kind }.toSet())
            assertEquals(3, blueprint.fixtures.size)
            for (f in blueprint.fixtures) {
                assertEquals(blueprint.layout.roomBounds.max.z, f.box.max.z, 1e-3f)
                val index = f.colliderIndex
                if (index == null) assertEquals(FixtureKind.DOORWAY, f.kind)
                else assertEquals(blueprint.layout.colliders[index], f.box)
            }
        }
    }

    @Test
    fun featureShelvesGetTheirFixtures() {
        val blueprint = StoreLayoutSolver.solve(StoreTestSupport.featureCatalog(137), 5uL)
        val room = blueprint.layout.roomBounds
        val nr = blueprint.sections.first { it.section == StoreSection.NEW_RELEASES }
        val door = blueprint.fixtures.first { it.kind == FixtureKind.DOORWAY }
        val cart = blueprint.fixtures.first { it.kind == FixtureKind.RETURNS_CART }
        for (i in nr.bayIndices) {
            val bay = blueprint.layout.colliders[i]
            assertEquals(room.max.z, bay.max.z, 1e-3f)
            assertTrue(bay.min.x > door.box.max.x)
            assertTrue(bay.max.x < cart.box.min.x)
        }
        val returns = blueprint.sections.first { it.section == StoreSection.RETURNS }
        assertEquals(listOf(cart.colliderIndex), returns.bayIndices)
        for (i in returns.slotRange) {
            val c = blueprint.layout.slots[i].frame.center
            assertTrue(abs(c.x - cart.box.center.x) < 1f)
            assertTrue(c.z > room.max.z - 2)
        }
        assertNotNull(blueprint.sections.firstOrNull { it.section == StoreSection.STAFF_PICKS })
    }

    @Test
    fun spawnFacesTheNewReleasesWall() {
        val layout = StoreLayoutSolver.solve(StoreTestSupport.featureCatalog(137), 5uL).layout
        val eye = StoreWalkParams.EYE_HEIGHT
        assertEquals("item-10000", layout.slots[0].itemId)
        assertTrue(layout.slots[0].frame.min.y < eye && layout.slots[0].frame.max.y > eye)
        assertTrue(layout.spawnPosition.z > layout.roomBounds.max.z - StoreLayoutSolver.FRONT_ZONE)
        assertTrue(layout.colliders.none { it.contains(layout.spawnPosition) })
    }

    @Test
    fun featureCatalogKeepsTheCoreInvariants() {
        for (n in listOf(12, 137, 1200)) {
            val c = StoreTestSupport.featureCatalog(n)
            val blueprint = StoreLayoutSolver.solve(c, 5uL)
            assertEquals(StoreTestSupport.walkOrderedIds(c), blueprint.layout.slots.map { it.itemId })
            val bays = blueprint.layout.colliders
            for (i in bays.indices) {
                assertTrue(inside(bays[i], blueprint.layout.roomBounds))
                for (j in i + 1 until bays.size) assertFalse("n=$n $i/$j", overlaps(bays[i], bays[j]))
            }
            assertTrue(isConnected(blueprint.walkGraph))
        }
    }

    @Test
    fun emptyStoreIsValid() {
        val blueprint = StoreLayoutSolver.solve(SectionedCatalog(emptyMap()), 11uL)
        assertTrue(blueprint.layout.slots.isEmpty())
        assertTrue(blueprint.layout.colliders.isEmpty())
        assertTrue(blueprint.sections.isEmpty())
        assertTrue(blueprint.layout.roomBounds.contains(blueprint.layout.spawnPosition))
        assertTrue(isConnected(blueprint.walkGraph))
        assertEquals(StableHash.combine(listOf(11uL)), blueprint.contentHash)
        assertEquals(
            blueprint,
            StoreLayoutSolver.solve(SectionedCatalog(mapOf(StoreSection.KIDS to emptyList())), 11uL),
        )
    }

    /** One title and one section, of every kind: no shape of small library breaks it. */
    @Test
    fun everySectionAloneSolves() {
        for (section in StoreSection.entries) {
            for (n in listOf(1, 3, 8)) {
                val c = SectionedCatalog(mapOf(section to (0 until n).map { StoreTestSupport.entry(it) }))
                val store = VideoStore(c, StoreLayoutSolver.solve(c, 1uL))
                assertEquals(n, store.blueprint.layout.slots.size)
                assertEquals(listOf(section), store.directory.map { it.section })
            }
        }
    }
}
