package app.finlet.core.livetv

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class LiveTvTrack(val id: String, val name: String, val selected: Boolean)

/** What decodes and draws the picture (ExoPlayer in the app, a fake in tests). */
interface LiveTvStream {
    var listener: Listener?
    fun play(plan: LiveTvPlaybackPlan)
    fun stop()
    fun setPaused(paused: Boolean)

    /** Moves while the picture does; only differences matter. */
    val positionMillis: Long

    /** Standing still on purpose (paused, or audio focus lent out), so not a stall. */
    val isHeld: Boolean

    fun selectAudio(id: String)

    /** Null turns captions off. */
    fun selectCaptions(id: String?)

    interface Listener {
        fun onFirstFrame()
        fun onBuffering(buffering: Boolean)

        /** The stream errored, or ended (a live stream never ends by itself). */
        fun onDropped()

        /** The decoders or the extractor can't handle this stream. */
        fun onUnsupported()

        /** Paused or resumed from outside: audio focus, headphones, the media session. */
        fun onPausedChanged(paused: Boolean)
        fun onTracks(audio: List<LiveTvTrack>, captions: List<LiveTvTrack>)
    }
}

sealed interface LiveTvPhase {
    data object Idle : LiveTvPhase
    data class Tuning(val channel: LiveTvChannel) : LiveTvPhase
    data object Playing : LiveTvPhase
    data class Failed(val error: LiveTvTuneError) : LiveTvPhase
}

data class LiveTvPlaybackState(
    val phase: LiveTvPhase = LiveTvPhase.Idle,
    val channel: LiveTvChannel? = null,
    val plan: LiveTvPlaybackPlan? = null,
    /** From the press to the first frame, for the last tune. */
    val lastTuneMillis: Long? = null,
    val isPaused: Boolean = false,
    /** Playing, but waiting on the network (a stall or a reconnect). */
    val isBuffering: Boolean = false,
    val audioTracks: List<LiveTvTrack> = emptyList(),
    val captionTracks: List<LiveTvTrack> = emptyList(),
) {
    /** "playing 2.1 KUTV2 · tuned 4.8s · DirectStream · mpeg2video/ac3", for the log. */
    val summary: String
        get() = when (phase) {
            LiveTvPhase.Idle -> "idle"
            is LiveTvPhase.Tuning -> "tuning ${LiveTvFormat.channelLine(phase.channel)}"
            is LiveTvPhase.Failed -> "failed ${phase.error}"
            LiveTvPhase.Playing -> listOf(
                "playing ${channel?.let(LiveTvFormat::channelLine).orEmpty()}",
                "tuned ${lastTuneMillis?.let { "${it / 1000}.${it % 1000 / 100}s" } ?: "?"}",
                plan?.playMethod ?: "?",
                plan?.sourceCodecs.orEmpty(),
            ).joinToString(" · ")
        }
}

/**
 * Opens and releases tuners one at a time, in the order asked, across every
 * player the app ever shows. With two tuners in the house, opening one
 * before the last is back is how a channel change fails as "busy".
 */
class LiveTvTunerLane {
    private val mutex = Mutex() // fair: first asked, first served
    suspend fun <T> run(block: suspend () -> T): T = mutex.withLock { block() }
}

/**
 * Live TV's playback engine, apart from the VOD player: a channel has no
 * resume, no segments and no Up Next, and holds a TUNER that must be given
 * back. Call it from the main thread.
 *
 * [scope] must outlive the player screen. Opening a tuner is never cancelled,
 * because the server would open it anyway and nobody would release it; a
 * tune that is no longer wanted hands its tuner straight back instead.
 */
class LiveTvPlayback(
    private val api: LiveTvApi,
    private val stream: LiveTvStream,
    private val lane: LiveTvTunerLane,
    private val scope: CoroutineScope,
    /** Re-checked at every tune and again before the stream starts. */
    private val isAllowed: () -> Boolean,
    private val clockMillis: () -> Long,
) {
    companion object {
        /** No first frame this long after the server answered is a failed tune. */
        const val FIRST_FRAME_TIMEOUT_MILLIS = 20_000L

        /** No movement for this long while playing is a stall: reconnect. */
        const val STALL_TIMEOUT_MILLIS = 12_000L
        const val MAX_RECONNECTS = 2
        const val RECONNECT_DELAY_MILLIS = 1_000L

        /** Reconnects this far apart are separate incidents. */
        const val RECONNECT_WINDOW_MILLIS = 60_000L

        /** A pause longer than this resumes at the live edge, not where it was. */
        const val REJOIN_LIVE_AFTER_MILLIS = 30_000L
        const val PROGRESS_INTERVAL_MILLIS = 30_000L
        const val WATCHDOG_INTERVAL_MILLIS = 2_000L
    }

    private val mutableState = MutableStateFlow(LiveTvPlaybackState())
    val state: StateFlow<LiveTvPlaybackState> = mutableState.asStateFlow()

    private var generation = 0
    private var progressJob: Job? = null
    private var watchdogJob: Job? = null
    private var reconnectJob: Job? = null
    private var tuneStartedAt = 0L
    private var streamStartedAt = 0L
    private var lastMovedAt = 0L
    private var lastPosition = 0L
    private var pausedAt: Long? = null
    private var reconnects = 0
    private var lastReconnectAt: Long? = null

    /** Stopped because the app left the screen; tuned again on return. */
    private var suspendedChannel: LiveTvChannel? = null

    init {
        stream.listener = object : LiveTvStream.Listener {
            override fun onFirstFrame() = firstFrame()
            override fun onBuffering(buffering: Boolean) {
                if (state.value.phase == LiveTvPhase.Playing && reconnectJob == null) {
                    update { copy(isBuffering = buffering && !isPaused) }
                }
            }
            override fun onDropped() = dropped()
            override fun onUnsupported() = unsupported()
            override fun onPausedChanged(paused: Boolean) {
                if (state.value.phase == LiveTvPhase.Playing) applyPaused(paused, fromStream = true)
            }
            override fun onTracks(audio: List<LiveTvTrack>, captions: List<LiveTvTrack>) {
                if (state.value.plan != null) update { copy(audioTracks = audio, captionTracks = captions) }
            }
        }
    }

    private inline fun update(change: LiveTvPlaybackState.() -> LiveTvPlaybackState) {
        mutableState.value = mutableState.value.change()
    }

    // Tuning

    /** Tunes [channel]; the previous channel's tuner goes back first. */
    fun tune(channel: LiveTvChannel) {
        suspendedChannel = null
        reconnects = 0
        lastReconnectAt = null
        tuneStartedAt = clockMillis()
        open(channel, allowDirect = true, phase = LiveTvPhase.Tuning(channel))
    }

    fun retry() {
        state.value.channel?.let(::tune)
    }

    private fun open(channel: LiveTvChannel, allowDirect: Boolean, phase: LiveTvPhase) {
        val mine = ++generation
        val previous = state.value.plan
        val reopening = phase == LiveTvPhase.Playing
        stopTimers()
        stream.stop()
        pausedAt = null
        val allowed = isAllowed()
        update {
            copy(
                phase = if (allowed) phase else LiveTvPhase.Failed(LiveTvTuneError.NOT_ALLOWED),
                channel = channel,
                plan = null,
                isPaused = false,
                isBuffering = allowed && reopening,
                audioTracks = emptyList(),
                captionTracks = emptyList(),
            )
        }
        scope.launch {
            lane.run {
                if (previous != null) api.report(LiveTvPlaybackEvent.Stopped, previous)
                // Superseded, or closed, while waiting for the tuner: open nothing.
                if (!allowed || mine != generation) return@run
                val plan = try {
                    api.tune(channel.id, allowDirect)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (mine == generation) update { copy(phase = LiveTvPhase.Failed(LiveTvTuneError.from(e)), isBuffering = false) }
                    return@run
                }
                if (mine != generation) {
                    api.report(LiveTvPlaybackEvent.Stopped, plan)
                } else if (!isAllowed()) {
                    api.report(LiveTvPlaybackEvent.Stopped, plan)
                    update { copy(phase = LiveTvPhase.Failed(LiveTvTuneError.NOT_ALLOWED), isBuffering = false) }
                } else {
                    begin(plan)
                }
            }
        }
    }

    private fun begin(plan: LiveTvPlaybackPlan) {
        update { copy(plan = plan) }
        streamStartedAt = clockMillis()
        startStream(plan)
        report(LiveTvPlaybackEvent.Start, plan)
        startTimers()
    }

    private fun startStream(plan: LiveTvPlaybackPlan) {
        lastMovedAt = clockMillis()
        stream.play(plan)
        lastPosition = stream.positionMillis
    }

    /** Gives the tuner back. Called when the player closes; safe to call twice. */
    fun stop() {
        suspendedChannel = null
        halt(LiveTvPhase.Idle)
    }

    /**
     * The app left the screen: give the tuner back now (a TV on its home
     * screen must not hold one) and remember the channel.
     */
    fun suspend() {
        val channel = state.value.channel ?: return
        if (state.value.phase == LiveTvPhase.Idle) return
        stop()
        suspendedChannel = channel
    }

    fun resumeIfSuspended() {
        suspendedChannel?.let(::tune)
    }

    private fun halt(phase: LiveTvPhase) {
        generation++
        stopTimers()
        stream.stop()
        pausedAt = null
        state.value.plan?.let { report(LiveTvPlaybackEvent.Stopped, it) }
        update {
            copy(
                phase = phase,
                plan = null,
                isPaused = false,
                isBuffering = false,
                audioTracks = emptyList(),
                captionTracks = emptyList(),
            )
        }
    }

    /** Through the lane, so a late start can't follow its own stop to the server. */
    private fun report(event: LiveTvPlaybackEvent, plan: LiveTvPlaybackPlan) {
        scope.launch { lane.run { api.report(event, plan) } }
    }

    // Transport

    fun togglePause() = setPaused(!state.value.isPaused)

    fun setPaused(paused: Boolean) {
        if (state.value.phase == LiveTvPhase.Playing) applyPaused(paused, fromStream = false)
    }

    private fun applyPaused(paused: Boolean, fromStream: Boolean) {
        if (paused == state.value.isPaused) return
        val plan = state.value.plan
        val now = clockMillis()
        update { copy(isPaused = paused, isBuffering = false) }
        if (paused) {
            pausedAt = now
            if (!fromStream) stream.setPaused(true)
        } else {
            val away = pausedAt?.let { now - it } ?: 0
            pausedAt = null
            lastMovedAt = now
            if (away > REJOIN_LIVE_AFTER_MILLIS && plan != null) {
                // Far behind live: start again at the live edge. The server may
                // have closed the stream meanwhile, so a failure here goes
                // straight to a fresh tune.
                reconnects = 1
                lastReconnectAt = now
                restart(plan)
            } else if (!fromStream) {
                stream.setPaused(false)
            }
        }
        if (plan != null) report(LiveTvPlaybackEvent.Progress(isPaused = paused), plan)
    }

    fun selectAudio(id: String) = stream.selectAudio(id)

    fun selectCaptions(id: String?) = stream.selectCaptions(id)

    // Watching the stream

    private fun firstFrame() {
        if (state.value.plan == null) return
        lastMovedAt = clockMillis()
        if (state.value.phase is LiveTvPhase.Tuning) {
            update { copy(phase = LiveTvPhase.Playing, lastTuneMillis = clockMillis() - tuneStartedAt) }
        }
        update { copy(isBuffering = false) }
    }

    private fun startTimers() {
        stopTimers()
        progressJob = scope.launch {
            while (isActive) {
                delay(PROGRESS_INTERVAL_MILLIS)
                state.value.plan?.let { report(LiveTvPlaybackEvent.Progress(state.value.isPaused), it) }
            }
        }
        watchdogJob = scope.launch {
            while (isActive) {
                delay(WATCHDOG_INTERVAL_MILLIS)
                checkWatchdog()
            }
        }
    }

    private fun stopTimers() {
        progressJob?.cancel()
        watchdogJob?.cancel()
        reconnectJob?.cancel()
        progressJob = null
        watchdogJob = null
        reconnectJob = null
    }

    private fun checkWatchdog() {
        if (state.value.plan == null || reconnectJob != null) return
        val now = clockMillis()
        when (state.value.phase) {
            is LiveTvPhase.Tuning -> if (now - streamStartedAt > FIRST_FRAME_TIMEOUT_MILLIS) {
                halt(LiveTvPhase.Failed(LiveTvTuneError.PLAYBACK_FAILED))
            }
            LiveTvPhase.Playing -> {
                val position = stream.positionMillis
                if (position != lastPosition || stream.isHeld || state.value.isPaused) {
                    lastPosition = position
                    lastMovedAt = now
                } else if (now - lastMovedAt > STALL_TIMEOUT_MILLIS) {
                    dropped()
                }
            }
            else -> Unit
        }
    }

    /**
     * The stream errored, ended or stalled. While playing, try the same
     * stream again (its tuner is still open), then a fresh tune (Jellyfin
     * closes a direct stream when its last reader goes), then say so.
     */
    private fun dropped() {
        val plan = state.value.plan ?: return
        if (reconnectJob != null) return
        if (state.value.phase != LiveTvPhase.Playing) {
            halt(LiveTvPhase.Failed(LiveTvTuneError.PLAYBACK_FAILED))
            return
        }
        val now = clockMillis()
        lastReconnectAt?.let { if (now - it > RECONNECT_WINDOW_MILLIS) reconnects = 0 }
        if (reconnects >= MAX_RECONNECTS) {
            halt(LiveTvPhase.Failed(LiveTvTuneError.PLAYBACK_FAILED))
            return
        }
        reconnects++
        lastReconnectAt = now
        val attempt = reconnects
        update { copy(isBuffering = true, isPaused = false) }
        pausedAt = null
        stream.stop()
        reconnectJob = scope.launch {
            delay(RECONNECT_DELAY_MILLIS)
            reconnectJob = null
            if (attempt == 1) {
                restart(plan)
            } else {
                state.value.channel?.let { open(it, allowDirect = plan.isDirect, phase = LiveTvPhase.Playing) }
            }
        }
    }

    private fun restart(plan: LiveTvPlaybackPlan) {
        update { copy(isBuffering = true) }
        stream.stop()
        startStream(plan)
    }

    /**
     * The device claimed this codec and its decoder disagrees: ask the server
     * to convert the channel, once.
     */
    private fun unsupported() {
        val plan = state.value.plan ?: return
        val channel = state.value.channel
        if (plan.isDirect && channel != null) {
            open(channel, allowDirect = false, phase = LiveTvPhase.Tuning(channel))
        } else {
            halt(LiveTvPhase.Failed(LiveTvTuneError.NO_PLAYABLE_STREAM))
        }
    }
}
