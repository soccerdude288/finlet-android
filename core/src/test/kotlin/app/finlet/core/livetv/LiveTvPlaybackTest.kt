package app.finlet.core.livetv

import app.finlet.core.jellyfin.JellyfinException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports the engine half of FinletLiveTVGuideModelTests, plus what only Android's engine does. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvPlaybackTest {

    private class FakeStream : LiveTvStream {
        override var listener: LiveTvStream.Listener? = null
        override var positionMillis = 0L
        override var isHeld = false
        val played = mutableListOf<LiveTvPlaybackPlan>()
        var running = false
        override fun play(plan: LiveTvPlaybackPlan) {
            played += plan
            running = true
        }
        override fun stop() {
            running = false
        }
        override fun setPaused(paused: Boolean) {
            isHeld = paused
        }
        override fun selectAudio(id: String) = Unit
        override fun selectCaptions(id: String?) = Unit
    }

    private val api = LiveTvStubApi()
    private val stream = FakeStream()
    private val lane = LiveTvTunerLane()
    private var allowed = true
    private val a = LiveTvChannel("a", "A")
    private val b = LiveTvChannel("b", "B")
    private val c = LiveTvChannel("c", "C")

    private fun TestScope.engine() = LiveTvPlayback(
        api = api,
        stream = stream,
        lane = lane,
        scope = backgroundScope,
        isAllowed = { allowed },
        clockMillis = { testScheduler.currentTime },
    )

    private fun TestScope.playing(channel: LiveTvChannel = a): LiveTvPlayback = engine().also {
        it.tune(channel)
        runCurrent()
        stream.listener!!.onFirstFrame()
        runCurrent()
        assertEquals(LiveTvPhase.Playing, it.state.value.phase)
    }

    /** The picture keeps moving for [millis]. */
    private fun TestScope.watch(millis: Long) {
        repeat((millis / 1_000).toInt()) {
            stream.positionMillis += 1_000
            advanceTimeBy(1_000)
        }
        runCurrent()
    }

    private val error: (LiveTvPlayback) -> LiveTvTuneError? = { (it.state.value.phase as? LiveTvPhase.Failed)?.error }

    @Test
    fun `a kid's playback refuses to tune`() = runTest {
        allowed = false
        val playback = engine()
        playback.tune(a)
        runCurrent()
        assertEquals(LiveTvTuneError.NOT_ALLOWED, error(playback))
        assertTrue(api.log.isEmpty())
        assertTrue(stream.played.isEmpty())
    }

    @Test
    fun `a profile that loses Live TV mid-tune never sees the stream`() = runTest {
        val gate = CompletableDeferred<Unit>()
        api.tuneGates["a"] = gate
        val playback = engine()
        playback.tune(a)
        runCurrent()
        allowed = false
        gate.complete(Unit)
        runCurrent()
        assertEquals(LiveTvTuneError.NOT_ALLOWED, error(playback))
        assertEquals(listOf("open a", "stop a"), api.log)
        assertTrue(stream.played.isEmpty())
    }

    @Test
    fun `changing channel while no longer allowed gives the old tuner back`() = runTest {
        val playback = playing()
        allowed = false
        playback.tune(b)
        runCurrent()
        assertEquals(LiveTvTuneError.NOT_ALLOWED, error(playback))
        assertFalse(stream.running)
        assertEquals(listOf("open a", "start a", "stop a"), api.log)
    }

    @Test
    fun `a channel change releases the old tuner first`() = runTest {
        val playback = playing()
        playback.tune(b)
        assertFalse("the old picture stops at once", stream.running)
        runCurrent()
        assertEquals("b", playback.state.value.plan?.channelId)
        playback.stop()
        runCurrent()
        assertEquals(listOf("open a", "start a", "stop a", "open b", "start b", "stop b"), api.log)
        assertEquals(LiveTvPhase.Idle, playback.state.value.phase)
        playback.stop()
        runCurrent()
        assertEquals("stopping twice reports once", 6, api.log.size)
    }

    @Test
    fun `a superseded tune hands its tuner back before the next opens`() = runTest {
        val gate = CompletableDeferred<Unit>()
        api.tuneGates["a"] = gate
        val playback = engine()
        playback.tune(a)
        runCurrent()
        playback.tune(b)
        playback.tune(c)
        runCurrent()
        assertEquals("nothing opens while the first tuner is still opening", listOf("open a"), api.log)
        gate.complete(Unit)
        runCurrent()
        assertEquals("b was never opened", listOf("open a", "stop a", "open c", "start c"), api.log)
        assertEquals(listOf("c"), stream.played.map { it.channelId })
    }

    @Test
    fun `closing during a tune hands the tuner back`() = runTest {
        val gate = CompletableDeferred<Unit>()
        api.tuneGates["a"] = gate
        val playback = engine()
        playback.tune(a)
        runCurrent()
        playback.stop()
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("open a", "stop a"), api.log)
        assertEquals(LiveTvPhase.Idle, playback.state.value.phase)
    }

    /** Leave the player and pick another channel at once: a new engine, the same two tuners. */
    @Test
    fun `the next player waits for the last one's tuner`() = runTest {
        playing().stop()
        engine().tune(b)
        runCurrent()
        assertEquals(listOf("open a", "start a", "stop a", "open b", "start b"), api.log)
    }

    @Test
    fun `a busy tuner fails with nothing to release`() = runTest {
        api.tuneError = JellyfinException.Http(500)
        val playback = engine()
        playback.tune(a)
        runCurrent()
        assertEquals(LiveTvTuneError.TUNER_UNAVAILABLE, error(playback))
        assertEquals(listOf("open a"), api.log)
        api.tuneError = null
        playback.retry()
        runCurrent()
        assertEquals(LiveTvPhase.Tuning(a), playback.state.value.phase)
        assertEquals("a", playback.state.value.plan?.channelId)
    }

    @Test
    fun `the first frame ends the tune and is timed`() = runTest {
        val playback = engine()
        playback.tune(a)
        runCurrent()
        advanceTimeBy(4_800)
        stream.listener!!.onFirstFrame()
        assertEquals(LiveTvPhase.Playing, playback.state.value.phase)
        assertEquals(4_800L, playback.state.value.lastTuneMillis)
        assertEquals("playing A · tuned 4.8s · DirectStream · ", playback.state.value.summary)
    }

    @Test
    fun `no first frame fails and gives the tuner back`() = runTest {
        val playback = engine()
        playback.tune(a)
        advanceTimeBy(19_000)
        assertEquals(LiveTvPhase.Tuning(a), playback.state.value.phase)
        advanceTimeBy(4_000)
        runCurrent()
        assertEquals(LiveTvTuneError.PLAYBACK_FAILED, error(playback))
        assertEquals("stop a", api.log.last())
    }

    @Test
    fun `an error before the first frame fails at once`() = runTest {
        val playback = engine()
        playback.tune(a)
        runCurrent()
        stream.listener!!.onDropped()
        runCurrent()
        assertEquals(LiveTvTuneError.PLAYBACK_FAILED, error(playback))
        assertEquals("stop a", api.log.last())
    }

    @Test
    fun `progress is reported every thirty seconds`() = runTest {
        playing()
        watch(61_000)
        assertEquals(2, api.log.count { it == "progress a" })
    }

    @Test
    fun `a dropout reconnects, then tunes afresh, then says so`() = runTest {
        val playback = playing()
        stream.listener!!.onDropped()
        assertTrue(playback.state.value.isBuffering)
        advanceTimeBy(1_100)
        assertEquals("the same stream again", 2, stream.played.size)
        assertEquals(stream.played[0], stream.played[1])

        stream.listener!!.onDropped()
        stream.listener!!.onDropped()
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals("a fresh tune", listOf("open a", "start a", "stop a", "open a", "start a"), api.log)
        assertEquals(3, stream.played.size)
        assertEquals("the picture is not replaced by the tuning card", LiveTvPhase.Playing, playback.state.value.phase)

        stream.listener!!.onDropped()
        runCurrent()
        assertEquals(LiveTvTuneError.PLAYBACK_FAILED, error(playback))
        assertEquals("stop a", api.log.last())
    }

    @Test
    fun `dropouts a minute apart are separate`() = runTest {
        val playback = playing()
        repeat(4) {
            stream.listener!!.onDropped()
            advanceTimeBy(1_100)
            stream.listener!!.onFirstFrame()
            watch(65_000)
        }
        assertEquals(LiveTvPhase.Playing, playback.state.value.phase)
        assertEquals("never needed a fresh tune", 1, api.log.count { it == "open a" })
    }

    @Test
    fun `a stall reconnects`() = runTest {
        playing()
        watch(10_000)
        advanceTimeBy(17_000)
        assertEquals(2, stream.played.size)
    }

    @Test
    fun `standing still on purpose is not a stall`() = runTest {
        val playback = playing()
        playback.togglePause()
        advanceTimeBy(25_000)
        assertEquals(1, stream.played.size)
        playback.togglePause()
        assertFalse(stream.isHeld)
        assertEquals("a short pause carries on where it was", 1, stream.played.size)
        // Audio focus lent out for a moment.
        stream.isHeld = true
        advanceTimeBy(25_000)
        assertEquals(1, stream.played.size)
    }

    @Test
    fun `a long pause rejoins live`() = runTest {
        val playback = playing()
        playback.togglePause()
        advanceTimeBy(31_000)
        playback.togglePause()
        runCurrent()
        assertEquals(2, stream.played.size)
        assertTrue(playback.state.value.isBuffering)
        stream.listener!!.onFirstFrame()
        assertFalse(playback.state.value.isBuffering)
        assertFalse(playback.state.value.isPaused)
    }

    /** Jellyfin closes a direct stream with no reader, so the old address may be dead. */
    @Test
    fun `rejoining a closed stream tunes afresh`() = runTest {
        val playback = playing()
        playback.togglePause()
        advanceTimeBy(31_000)
        playback.togglePause()
        stream.listener!!.onDropped()
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(2, api.log.count { it == "open a" })
        assertEquals("a-2", stream.played.last().url.substringAfterLast('/').removeSuffix(".ts"))
    }

    @Test
    fun `a pause from outside is shown and reported`() = runTest {
        val playback = playing()
        stream.isHeld = true
        stream.listener!!.onPausedChanged(true)
        runCurrent()
        assertTrue(playback.state.value.isPaused)
        assertEquals("progress a", api.log.last())
        stream.listener!!.onPausedChanged(false)
        assertFalse(playback.state.value.isPaused)
        assertEquals(1, stream.played.size)
    }

    @Test
    fun `leaving the app gives the tuner back and returning tunes again`() = runTest {
        val playback = playing()
        playback.suspend()
        runCurrent()
        assertEquals("stop a", api.log.last())
        assertFalse(stream.running)
        playback.resumeIfSuspended()
        runCurrent()
        assertEquals(LiveTvPhase.Tuning(a), playback.state.value.phase)
        assertEquals("start a", api.log.last())
        playback.resumeIfSuspended()
        runCurrent()
        assertEquals("only once", 2, api.log.count { it == "open a" })
    }

    @Test
    fun `a player that was closed has nothing to resume`() = runTest {
        val playback = playing()
        playback.stop()
        playback.suspend()
        playback.resumeIfSuspended()
        runCurrent()
        assertEquals(1, api.log.count { it == "open a" })
    }

    @Test
    fun `a stream the decoders refuse is asked for as HLS once`() = runTest {
        val playback = engine()
        playback.tune(a)
        runCurrent()
        stream.listener!!.onUnsupported()
        runCurrent()
        assertEquals(listOf("open a", "start a", "stop a", "open a hls", "start a"), api.log)
        assertEquals(LiveTvPhase.Tuning(a), playback.state.value.phase)
        stream.listener!!.onUnsupported()
        runCurrent()
        assertEquals(LiveTvTuneError.NO_PLAYABLE_STREAM, error(playback))
        assertEquals("stop a", api.log.last())
    }

    @Test
    fun `tracks belong to the channel that is on`() = runTest {
        val playback = playing()
        val english = LiveTvTrack("1", "English", true)
        stream.listener!!.onTracks(listOf(english), emptyList())
        assertEquals(listOf(english), playback.state.value.audioTracks)
        playback.stop()
        assertTrue(playback.state.value.audioTracks.isEmpty())
        stream.listener!!.onTracks(listOf(english), emptyList())
        assertTrue("a late callback changes nothing", playback.state.value.audioTracks.isEmpty())
        assertNull(playback.state.value.plan)
    }
}
