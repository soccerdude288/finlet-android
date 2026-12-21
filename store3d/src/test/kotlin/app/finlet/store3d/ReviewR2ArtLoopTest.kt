package app.finlet.store3d

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Review R2: the store asked for a larger cover for a box it would not give a large slot to, for ever.
 *
 * ArtPipeline needs Android, so its rules are [ArtPlan], and this drives that: the real asking, the real slots.
 */
class ReviewR2ArtLoopTest {
    private class Model(boxes: List<Box>, val coverWidth: Int = 256) : ArtPlan.Work {
        val plan = ArtPlan(boxes, TextureBudget(boxes.size, 256, 40 * 1024 * 1024))
        val wanted = ArrayList<Int>()
        var asks = 0
        var uploads = 0
        var time = 1_000L

        override val room get() = true
        override val open get() = true

        override fun placeholder(box: Int, slot: Int, evicted: Int) {
            uploads++
        }

        override fun ask(box: Int, width: Int) {
            wanted.add(box)
        }

        fun look(x: Float, z: Float, yaw: Float) = plan.look(x, z, yaw)

        /** One tick, every cover asked for delivered and accepted before the next. */
        fun tick() {
            time += 120
            plan.tick(time, this, asks = true)
            asks += wanted.size
            for (box in wanted) plan.accept(box, coverWidth) { _, _, _ -> uploads++ }
            wanted.clear()
        }
    }

    private fun box(i: Int, x: Float, z: Float, yaw: Float) = Box("b$i", "Title $i", x, 1f, z, yaw, -1)

    /** One aisle of a big shop: five rows of cases every 35 cm, both sides. */
    private fun aisle(): List<Box> = buildList {
        for (side in intArrayOf(-1, 1)) for (c in 0 until 60) for (row in 0 until 5) {
            add(box(size, side * 1.0f, -c * 0.35f, if (side < 0) (Math.PI / 2).toFloat() else (-Math.PI / 2).toFloat()))
        }
    }

    @Test fun `standing still in a full aisle stops asking for covers`() {
        val m = Model(aisle())
        // Walk down the aisle, then stand.
        for (step in 0..40) {
            m.look(0f, -2f - step * 0.2f, 0f)
            m.tick()
        }
        repeat(300) { m.tick() }
        m.asks = 0
        m.uploads = 0
        // A minute of standing still: 120 ms a tick.
        repeat(500) { m.tick() }
        assertEquals("asked for (and uploaded ${m.uploads}) in a minute of standing still", 0, m.asks)
        assertEquals("uploaded in a minute of standing still", 0, m.uploads)
    }

    @Test fun `a poster under 200 pixels wide is asked for once`() {
        val m = Model(listOf(box(0, 0f, -1f, 0f)), coverWidth = 180)
        m.look(0f, 0f, 0f)
        repeat(50) { m.tick() }
        assertEquals(1, m.asks)
    }
}
