package app.finlet.core.store

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Digests the Swift code itself produced (from the Apple TV app, built on Linux
 * with a simd shim): every float of the layout, sections, fixtures and walk
 * graph, bit for bit. A library lays out here exactly as on Apple TV.
 */
class StoreGoldenTest {
    private val plain = mapOf(
        0 to 0x6cf25b4fd30fddbuL, 1 to 0x5f2e22654f874a93uL, 12 to 0xf9af431c61119833uL,
        60 to 0x52a03c588d7576feuL, 61 to 0xad999fa71eca1868uL, 137 to 0x76e931ee9dfa9a4duL,
        180 to 0xf59c610254a2ada1uL, 400 to 0x62bb4a781e2f190buL, 1200 to 0xcfb7484c4e2c540fuL,
        1500 to 0xd13505b47b94f979uL, 3000 to 0x6bf9c68136b512cfuL, 5000 to 0xb8abd4a92b1a0872uL,
    )
    private val feature = mapOf(
        0 to 0xb493aa4007640744uL, 1 to 0x2bf0650d61dd6e66uL, 12 to 0x3ae3c36de931ad3euL,
        60 to 0xe8d160abd2f4c0a2uL, 61 to 0xdea2f542e4daf8ecuL, 137 to 0x607e3949ea244a6fuL,
        180 to 0x223872b230e6b15cuL, 400 to 0xec504e82abe309e6uL, 1200 to 0x4ada424791e666efuL,
        1500 to 0x5c5f61976f39498cuL, 3000 to 0xec21429ce7b83115uL, 5000 to 0x673cc3f29ca69827uL,
    )
    private val library = mapOf(
        5 to 0x68b1aaa93454515cuL, 40 to 0xb903da9d6427c460uL, 250 to 0x8afaf50591fc6af5uL,
        1500 to 0x942a7cf73520760uL, 5000 to 0x3643a627bccfe689uL,
    )

    @Test
    fun solvedCatalogsMatchSwift() {
        for ((n, digest) in plain) {
            val b = StoreLayoutSolver.solve(StoreTestSupport.catalog(n), 5uL)
            assertEquals("plain $n", digest, StoreTestSupport.digest(b))
        }
        for ((n, digest) in feature) {
            val b = StoreLayoutSolver.solve(StoreTestSupport.featureCatalog(n), 5uL)
            assertEquals("feature $n", digest, StoreTestSupport.digest(b))
        }
    }

    /** Through the section mapping as well: sorting, folding and feature shelves. */
    @Test
    fun wholeLibrariesMatchSwift() {
        for ((n, digest) in library) {
            assertEquals("library $n", digest, StoreTestSupport.digest(StoreTestSupport.store(n).blueprint))
        }
    }

    /** 30 s of walking and turning in a real store, against the Swift walk. */
    @Test
    fun walkTraceMatchesSwift() {
        val store = StoreTestSupport.featureStore(400)
        val spawn = store.blueprint.layout.spawnPosition
        val w = Walker(spawn.x, spawn.z, store.blueprint.layout.spawnYaw)
        val rng = SplitMix64(2026uL)
        var turn = 0f
        var move = 1f
        val expected = mapOf(
            224 to floatArrayOf(1.1068348f, 13.632788f, 1.3415945f),
            449 to floatArrayOf(0.35f, 11.950001f, 1.3415945f),
            674 to floatArrayOf(0.85f, 8.56014f, -1.6584035f),
            899 to floatArrayOf(4.3954406f, 8.197611f, -1.0584041f),
            1124 to floatArrayOf(6.7784677f, 10.041547f, 0.14159562f),
            1349 to floatArrayOf(6.785392f, 13.132788f, -1.3415935f),
            1574 to floatArrayOf(5.982114f, 12.125038f, 1.6584046f),
            1799 to floatArrayOf(4.1044116f, 13.023098f, -2.8247821f),
        )
        for (k in 0 until 1800) {
            if (k % 45 == 0) {
                turn = (rng.next() % 5uL).toInt().toFloat() / 2 - 1
                move = if (rng.next() % 4uL == 0uL) -1f else 1f
            }
            StoreWalkMath.step(w, 0f, move, turn, 1f / 60, store.world)
            expected[k]?.let {
                assertEquals("x at $k", it[0], w.x, 1e-3f)
                assertEquals("z at $k", it[1], w.z, 1e-3f)
                assertEquals("yaw at $k", it[2], w.yaw, 1e-4f)
            }
            if (k == 899) {
                val fan = StorePicking.fanColumn(
                    store.blueprint.layout, Vec3(w.x, StoreWalkParams.EYE_HEIGHT, w.z), w.yaw, coneDegrees = 5f,
                )
                assertEquals(listOf("item-0005", "item-0037"), fan.map { it.itemId })
            }
        }
        val pick = StorePicking.gazePick(
            store.world, w.x, StoreWalkParams.EYE_HEIGHT, w.z, w.forwardX, 0f, w.forwardZ,
        )
        assertEquals("item-10001", store.blueprint.layout.slots[pick].itemId)
    }
}
