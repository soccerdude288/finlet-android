package app.finlet.core.livetv

import app.finlet.core.jellyfin.JellyfinException
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports FinletLiveTVGuideModelTests. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvGuideModelTest {

    private fun stub() = LiveTvStubApi().fill()

    private fun <T : LiveTvStubApi> T.fill(): T = apply {
        channels = (1..90).map { LiveTvChannel("c$it", "Ch $it", "$it.1") }
        programs = channels.flatMap { channel ->
            (0 until 40L).map { program("${channel.id}-$it", channel.id, it * 30, 30) }
        }
    }

    private var now: Instant = t0

    private fun model(api: LiveTvApi) = LiveTvGuideModel(api, clock = { now })

    @Test
    fun `loads channels then the first page in chunks`() = runTest {
        val api = stub()
        now = minutes(10)
        val model = model(api)
        model.load("s|u")
        val state = model.state.value
        assertEquals(90, state.channels.size)
        assertNull(state.error)
        assertFalse(state.loading)
        assertEquals(1, api.channelCalls)
        assertEquals("90 channels in chunks of 40", listOf(40, 40, 10), api.programCalls.map { it.first.size })
        assertEquals(t0, state.windowStart)
        assertEquals(t0 + LiveTvSchedule.page, state.loadedThrough)
        assertEquals("c1-0", state.nowAndNext("c1", minutes(10)).now?.id)
    }

    @Test
    fun `a second visit is served from the cache`() = runTest {
        val api = stub()
        val model = model(api)
        model.load("s|u")
        val calls = api.programCalls.size
        model.load("s|u")
        assertEquals(1, api.channelCalls)
        assertEquals(calls, api.programCalls.size)
    }

    @Test
    fun `a later visit rolls the window, drops what ended and tops up the edge`() = runTest {
        val api = stub()
        val model = model(api)
        model.load("s|u")
        now = minutes(59)
        model.load("s|u")
        val state = model.state.value
        assertEquals(1, api.channelCalls)
        assertEquals(minutes(30), state.windowStart)
        assertEquals("c1-1", state.programs("c1").first().id)
        assertEquals(t0 + LiveTvSchedule.page, state.loadedThrough)
    }

    @Test
    fun `channels are fetched again after an hour`() = runTest {
        val api = stub()
        val model = model(api)
        model.load("s|u")
        now = t0 + Duration.ofMinutes(61)
        model.load("s|u")
        assertEquals(2, api.channelCalls)
    }

    @Test
    fun `a new session starts clean`() = runTest {
        val api = stub()
        val model = model(api)
        model.load("s|grownup")
        model.load("s|other")
        assertEquals(2, api.channelCalls)
        assertEquals("s|other", model.sessionKey)
    }

    @Test
    fun `an answer for a session that was left is thrown away`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val api = object : LiveTvStubApi() {
            override suspend fun channels(): List<LiveTvChannel> {
                val answer = super.channels()
                if (channelCalls == 1) gate.await()
                return answer
            }
        }.fill()
        val model = model(api)
        val first = launch { model.load("s|grownup") }
        runCurrent()
        model.reset()
        gate.complete(Unit)
        first.join()
        assertTrue(model.state.value.channels.isEmpty())
        assertTrue(api.programCalls.isEmpty())
    }

    @Test
    fun `pages right near the loaded edge`() = runTest {
        val api = stub()
        val model = model(api)
        model.load("k")
        val before = api.programCalls.size
        assertFalse(model.needsExtending(t0))
        assertTrue(model.needsExtending(t0 + Duration.ofHours(5)))
        model.extend()
        assertEquals(before + 3, api.programCalls.size)
        assertEquals(t0 + LiveTvSchedule.page.multipliedBy(2), model.state.value.loadedThrough)
        assertEquals(t0 + LiveTvSchedule.page, api.programCalls.last().second)
    }

    @Test
    fun `paging stops at seven days`() = runTest {
        val model = model(stub())
        model.load("k")
        repeat(40) { model.extend() }
        assertEquals(t0 + LiveTvSchedule.horizon, model.state.value.loadedThrough)
    }

    @Test
    fun `a page that fails can be asked for again`() = runTest {
        var failing = false
        val api = object : LiveTvStubApi() {
            override suspend fun programs(channelIds: List<String>, from: Instant, to: Instant): List<LiveTvProgram> {
                if (failing) throw JellyfinException.Http(500)
                return super.programs(channelIds, from, to)
            }
        }.fill()
        val model = model(api)
        model.load("k")
        failing = true
        model.extend()
        assertEquals(t0 + LiveTvSchedule.page, model.state.value.loadedThrough)
        failing = false
        model.extend()
        assertEquals(t0 + LiveTvSchedule.page.multipliedBy(2), model.state.value.loadedThrough)
    }

    @Test
    fun `two pages are never fetched at once`() = runTest {
        val api = stub()
        val model = model(api)
        model.load("k")
        val before = api.programCalls.size
        listOf(async { model.extend() }, async { model.extend() }).forEach { it.await() }
        assertTrue(api.programCalls.size - before in listOf(3, 6))
        assertEquals(api.programCalls.toSet().size, api.programCalls.size)
    }

    @Test
    fun `a failed channel load says so after its retries`() = runTest {
        var calls = 0
        val api = object : LiveTvStubApi() {
            override suspend fun channels(): List<LiveTvChannel> {
                calls++
                throw JellyfinException.Http(500)
            }
        }
        val model = model(api)
        model.load("k")
        assertEquals(3, calls)
        assertNotNull(model.state.value.error)
        assertFalse(model.state.value.loading)
    }

    /** A cold launch can ask before the client has its user. */
    @Test
    fun `channel load retries before failing`() = runTest {
        var failed = false
        val api = object : LiveTvStubApi() {
            override suspend fun channels(): List<LiveTvChannel> {
                if (!failed) {
                    failed = true
                    throw JellyfinException.NotConnected()
                }
                return super.channels()
            }
        }
        api.channels = listOf(LiveTvChannel("c1", "Ch 1", "1.1"))
        val model = model(api)
        model.load("k")
        assertNull(model.state.value.error)
        assertEquals(1, model.state.value.channels.size)
        assertEquals(1, api.channelCalls)
    }

    @Test
    fun `channels without a guide still show`() = runTest {
        val api = stub().apply { programs = emptyList() }
        val model = model(api)
        model.load("k")
        advanceUntilIdle()
        val cells = model.state.value.cells("c1")
        assertNull(cells.single().program)
        assertEquals(LiveTvSchedule.page.seconds, cells.single().durationSeconds)
    }
}
