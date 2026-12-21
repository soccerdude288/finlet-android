package app.finlet.store3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A GL thread that throws takes the app with it. */
class GlSafetyTest {
    private class Host : StoreRenderer.Host {
        val failures = ArrayList<Throwable>()
        override fun requestFrame() = Unit
        override fun onFirstFrame() = Unit
        override fun onContext(epoch: Int, maxLayers: Int) = Unit
        override fun onSized(width: Int, height: Int) = Unit
        override fun onLevel(height: Int) = Unit
        override fun onHeldSettled(box: Int) = Unit
        override fun onFailed(error: Throwable) {
            failures.add(error)
        }
    }

    /** Every GL call throws here: there is no Android behind it. As bad as a GPU gets. */
    @Test fun `whatever GL does, the thread lives and the host hears of it once`() {
        val host = Host()
        val r = StoreRenderer(host)
        r.onSurfaceCreated(null, null)
        assertEquals(1, host.failures.size)
        r.onSurfaceChanged(null, 1920, 1080)
        repeat(5) { r.onDrawFrame(null) }
        assertEquals("told once", 1, host.failures.size)
        r.onSurfaceCreated(null, null)
        assertEquals("a new context is a new start", 2, host.failures.size)
    }

    @Test fun `a failing draw is told too`() {
        val host = Host()
        val r = StoreRenderer(host)
        r.onDrawFrame(null)
        r.onDrawFrame(null)
        assertEquals(1, host.failures.size)
    }

    @Test fun `a view that is leaving ends its thread at the next chance`() {
        val host = Host()
        val r = StoreRenderer(host)
        r.quit = true
        assertThrows(InterruptedException::class.java) { r.onDrawFrame(null) }
        assertTrue(host.failures.isEmpty())
    }

    @Test fun `memory running out is a failure like any other`() {
        val seen = ArrayList<Throwable>()
        val g = GlGuard { seen.add(it) }
        val oom = OutOfMemoryError()
        g.run { throw oom }
        g.run { throw IllegalStateException("after") }
        assertSame(oom, seen.single())
        assertTrue(g.failed)
        g.reset()
        g.run { throw GlOutOfMemory("load") }
        assertEquals(2, seen.size)
        var ran = false
        g.run { ran = true }
        assertTrue("nothing more is drawn", !ran)
    }

    /** GLSurfaceView's thread ends quietly on this exception, and on no other. */
    @Test fun `a device that won't go along is told, not thrown`() {
        for (boom in listOf(IllegalArgumentException("no config"), IllegalStateException("no context"), OutOfMemoryError())) {
            val seen = ArrayList<Throwable>()
            assertThrows(InterruptedException::class.java) { quietly<Unit>({ seen.add(it) }) { throw boom } }
            assertSame(boom, seen.single())
        }
        assertEquals(7, quietly({ throw it }) { 7 })
    }
}
