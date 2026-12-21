package app.finlet.core.livetv

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvSurferTest {
    private val channels = listOf("a", "b", "c", "d").map { LiveTvChannel(it, it) }
    private val tuned = mutableListOf<String>()
    private var current = "a"

    private fun TestScope.surfer(list: List<LiveTvChannel> = channels) =
        LiveTvSurfer(backgroundScope, { list }, { current }) { tuned += it.id }

    @Test
    fun `flicking past channels tunes the last one once`() = runTest {
        val surfer = surfer()
        repeat(3) {
            assertTrue(surfer.step(1))
            advanceTimeBy(500)
        }
        assertEquals("d", surfer.pending.value?.id)
        assertTrue(tuned.isEmpty())
        advanceTimeBy(500)
        assertEquals(listOf("d"), tuned)
        assertNull(surfer.pending.value)
    }

    @Test
    fun `select tunes the shown channel at once`() = runTest {
        val surfer = surfer()
        assertFalse(surfer.commit())
        surfer.step(-1)
        assertTrue(surfer.commit())
        advanceTimeBy(2_000)
        assertEquals(listOf("d"), tuned)
    }

    @Test
    fun `leaving drops the pending tune`() = runTest {
        val surfer = surfer()
        surfer.step(1)
        surfer.cancel()
        advanceTimeBy(2_000)
        assertTrue(tuned.isEmpty())
        assertFalse("one channel has nowhere to go", surfer(channels.take(1)).step(1))
    }
}
