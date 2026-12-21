package app.finlet.store3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteOrder
import kotlin.math.PI

class StoreBakerTest {
    private fun scene(boxes: Int = 8): StoreScene {
        val shelf = Shelf(3f, 0.4f, 0f, 1.8f, 2.2f, 0.4f, 0.2f, listOf(0.4f, 1.2f), 0xFF8800)
        return StoreScene(
            Room(0f, 0f, 6f, 5f, 3f), listOf(shelf),
            List(boxes) { i ->
                Box("b$i", "Title $i", 2.4f + (i % 4) * 0.4f, (if (i < 4) 0.4f else 1.2f) + 0.2f, 0.45f, 0f, 0)
            },
            listOf(Sign("Action", 3f, 2.5f, 0.6f, 0f, 1.6f, 0.3f, 0xCC3322), Sign("Action", 5f, 2.5f, 0.6f, 0f, 1.6f, 0.3f, 0xCC3322)),
            listOf(
                Fixture(FixtureKind.DOORWAY, 2f, 0f, 5f, PI.toFloat(), 1.6f, 2.2f, 0.1f),
                Fixture(FixtureKind.CHECKOUT, 4.5f, 0f, 4f, PI.toFloat(), 1.6f, 1f, 0.5f),
            ),
        )
    }

    @Test fun `buffers are whole and every index is in range`() {
        val b = StoreBaker(scene()).bake()!!
        assertEquals(0, b.vertices.capacity() % MeshBuilder.STRIDE)
        val count = b.vertices.capacity() / MeshBuilder.STRIDE
        val ints = b.indices.duplicate().order(ByteOrder.nativeOrder()).asIntBuffer()
        assertEquals(0, ints.capacity() % 3)
        while (ints.hasRemaining()) assertTrue(ints.get() in 0 until count)
        // Groups cover the index buffer without gaps or overlap.
        var at = 0
        for (g in b.groupStart.indices) if (b.groupCount[g] > 0) {
            assertEquals(at, b.groupStart[g])
            at += b.groupCount[g]
        }
        assertEquals(at, b.shellStart)
        assertEquals(b.indices.capacity() / 4, b.shellStart + b.shellCount)
    }

    @Test fun `shared out over threads it bakes the same bytes`() {
        val shelves = List(30) { Shelf(1f + it % 5, 0.4f + it / 5, it * 0.1f, 1.8f, 2.2f, 0.4f, 0.2f, listOf(0.4f, 1.2f)) }
        val s = StoreScene(Room(0f, 0f, 8f, 8f, 3f), shelves, emptyList(), scene().signs, emptyList())
        val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
        try {
            val a = StoreBaker(s).bake()!!; val b = StoreBaker(s).bake(pool)!!
            assertEquals(a.vertices, b.vertices)
            assertEquals(a.indices, b.indices)
            assertEquals(a.floorLight, b.floorLight)
            assertEquals(a.groupStart.toList(), b.groupStart.toList())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun `every box is in exactly one group`() {
        val s = StoreScene(
            Room(0f, 0f, 6f, 5f, 3f), scene().shelves,
            scene().boxes + Box("loose", "Loose", 4f, 1f, 4f, 1f, -1),
        )
        val b = StoreBaker(s).bake()!!
        assertEquals((0..8).toList(), b.boxOrder.sorted())
        assertEquals(9, b.boxStart.last())
        assertEquals(8, b.boxStart[1] - b.boxStart[0])
    }

    @Test fun `identical sign faces share a texture`() {
        val b = StoreBaker(scene()).bake()!!
        assertEquals(1, b.signFaces.size)
        assertEquals(2, b.signCount)
    }

    @Test fun `an opening gets a street and a wall without one does not`() {
        assertEquals(1, StoreBaker(scene()).bake()!!.backdropCount)
        assertEquals(0, StoreBaker(StoreScene(Room(0f, 0f, 4f, 4f, 3f), emptyList(), emptyList())).bake()!!.backdropCount)
    }

    @Test fun `an empty room still bakes`() {
        val b = StoreBaker(StoreScene(Room(0f, 0f, 6f, 5f, 3f), emptyList(), emptyList())).bake()
        assertNotNull(b)
        assertTrue(b!!.triangleCount > 0)
    }

    @Test fun `closing while it bakes stops it`() {
        assertNull(StoreBaker(scene()) { true }.bake())
        var asked = 0
        assertNull(StoreBaker(scene()) { ++asked > 4 }.bake())
    }

    @Test fun `no cover is left in the dark or blown out`() {
        val b = StoreBaker(scene()).bake()!!
        for (i in 0 until 8) for (k in 8..10) {
            assertTrue(b.boxData[i * BakedStore.BOX_FLOATS + k] in 0.5f..1.25f)
        }
    }

    @Test fun `light pools under lamps and falls off`() {
        val room = Room(0f, 0f, 20f, 20f, 3f)
        val rig = LightRig(StoreScene(room, emptyList(), emptyList(), lights = listOf(CeilingLight(10f, 10f))))
        val under = FloatArray(3); val away = FloatArray(3)
        rig.shade(10f, 0f, 10f, 0f, 1f, 0f, 1f, under)
        rig.shade(17f, 0f, 10f, 0f, 1f, 0f, 1f, away)
        assertTrue(under[0] > away[0] * 1.25f)
        assertTrue("lamps are warm", under[0] > under[2])
        val dark = FloatArray(3)
        rig.shade(10f, 0f, 10f, 0f, 1f, 0f, 0.3f, dark)
        assertTrue(dark[0] < under[0])
    }

    @Test fun `the evening sun lands on the floor inside an opening`() {
        val room = Room(0f, 0f, 10f, 10f, 3f)
        val off = CeilingLight(0f, 0f, strength = 0f)
        val plain = LightRig(StoreScene(room, emptyList(), emptyList(), lights = listOf(off)))
        val lit = LightRig(StoreScene(room, emptyList(), emptyList(), fixtures = listOf(
            Fixture(FixtureKind.WINDOW, 5f, 0.5f, 10f, PI.toFloat(), 4f, 1.6f, 0.1f),
        ), lights = listOf(off)))
        val a = FloatArray(3); val b = FloatArray(3)
        var best = 0f
        for (x in 0..20) {
            plain.shade(x * 0.5f, 0f, 8.2f, 0f, 1f, 0f, 1f, a)
            lit.shade(x * 0.5f, 0f, 8.2f, 0f, 1f, 0f, 1f, b)
            best = maxOf(best, b[0] - a[0])
        }
        assertTrue("$best", best > 0.15f)
    }

    @Test fun `a scene rejects a box on a shelf that isn't there`() {
        try {
            StoreScene(Room(0f, 0f, 4f, 4f, 3f), emptyList(), listOf(Box("a", "A", 1f, 1f, 1f, 0f, 3)))
            error("accepted")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test fun `a box is found by id`() {
        assertEquals(5, scene().indexOfBox("b5"))
        assertEquals(-1, scene().indexOfBox("nope"))
    }

    @Test fun `case meshes face outward`() {
        for (m in listOf(CaseMesh.near(), CaseMesh.far())) {
            for (t in 0 until m.indices.size / 3) {
                val p = Array(3) { k ->
                    val o = m.indices[t * 3 + k] * CaseMesh.FLOATS
                    floatArrayOf(m.vertices[o], m.vertices[o + 1], m.vertices[o + 2])
                }
                val u = FloatArray(3) { p[1][it] - p[0][it] }
                val v = FloatArray(3) { p[2][it] - p[0][it] }
                val n = floatArrayOf(u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0])
                val middle = FloatArray(3) { (p[0][it] + p[1][it] + p[2][it]) / 3 }
                assertTrue("triangle $t", n[0] * middle[0] + n[1] * middle[1] + n[2] * middle[2] > 0f)
            }
        }
    }

    @Test fun `surfaces are opaque and use their whole layer`() {
        for (layer in 0 until Materials.COUNT) {
            val p = Materials.draw(layer)
            assertEquals(Materials.SIZE * Materials.SIZE, p.size)
            assertTrue(p.all { it ushr 24 == 255 })
            assertTrue("layer $layer is flat", p.toSet().size > 8)
        }
    }
}
