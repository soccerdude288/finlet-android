package app.finlet.core.livetv

import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class LiveTvGuideState(
    val channels: List<LiveTvChannel> = emptyList(),
    val programsByChannel: Map<String, List<LiveTvProgram>> = emptyMap(),
    /** Left edge of the guide: the half hour it was last loaded in. */
    val windowStart: Instant = Instant.EPOCH,
    /** Right edge of the loaded guide. */
    val loadedThrough: Instant = Instant.EPOCH,
    val loading: Boolean = false,
    /** Why the channel list is empty, when loading it failed. */
    val error: String? = null,
) {
    /** At least two hours, so a guide without listings still draws. */
    val windowEnd: Instant get() = maxOf(loadedThrough, windowStart + LiveTvSchedule.slot.multipliedBy(4))

    fun programs(channelId: String): List<LiveTvProgram> = programsByChannel[channelId].orEmpty()

    fun nowAndNext(channelId: String, at: Instant): LiveTvSchedule.NowAndNext =
        LiveTvSchedule.nowAndNext(programs(channelId), at)

    fun cells(channelId: String): List<LiveTvGuideCell> =
        LiveTvGuideLayout.cells(channelId, programs(channelId), windowStart, windowEnd)
}

/**
 * The guide's data, one instance for the app's life so coming back to the
 * tab shows it at once. Loads channels, then the first page of every
 * channel's programmes in parallel chunks, and pages right as focus nears
 * the edge of what is loaded. Call it from one thread (the app uses main).
 */
class LiveTvGuideModel(
    private val api: LiveTvApi,
    private val clock: () -> Instant = Instant::now,
    /** Waits before each attempt at the channel list. */
    private val channelRetryDelaysMillis: List<Long> = listOf(0, 1_000, 2_000),
) {
    companion object {
        /** Channels rarely change; they are fetched again after this. */
        val channelsTtl: Duration = Duration.ofHours(1)

        /** Page right once focus is this close to the loaded edge. */
        val extendMargin: Duration = Duration.ofHours(2)
    }

    private val mutableState = MutableStateFlow(emptyState())
    val state: StateFlow<LiveTvGuideState> = mutableState.asStateFlow()

    var sessionKey: String? = null
        private set
    private var channelsLoadedAt: Instant? = null
    private var extending = false

    private fun emptyState(): LiveTvGuideState {
        val start = LiveTvSchedule.slotStart(clock())
        return LiveTvGuideState(windowStart = start, loadedThrough = start)
    }

    /** Drops everything, so one profile's guide is never shown to another. */
    fun reset() {
        sessionKey = null
        channelsLoadedAt = null
        extending = false
        mutableState.value = emptyState()
    }

    /**
     * Shows what is cached for this session at once and fetches only what is
     * missing or stale. [force] (Try again) fetches everything.
     */
    suspend fun load(key: String, force: Boolean = false) {
        if (key != sessionKey) {
            reset()
            sessionKey = key
        }
        val now = clock()
        val current = LiveTvSchedule.slotStart(now)
        val fresh = channelsLoadedAt?.let { Duration.between(it, now) < channelsTtl } == true
        if (!force && fresh && state.value.channels.isNotEmpty()) {
            rollForward(current)
            if (Duration.between(now, state.value.loadedThrough) < extendMargin + LiveTvSchedule.page.dividedBy(2)) {
                extend()
            }
            return
        }
        mutableState.value = state.value.copy(loading = true, error = null)
        val fetched = fetchChannels(key) ?: return
        channelsLoadedAt = clock()
        mutableState.value = LiveTvGuideState(channels = fetched, windowStart = current, loadedThrough = current)
        fetchPage(current, current + LiveTvSchedule.page, key)
    }

    /** Moves the left edge to the current half hour and drops what has ended. */
    private fun rollForward(current: Instant) {
        val held = state.value
        if (current <= held.windowStart) return
        mutableState.value = held.copy(
            windowStart = current,
            programsByChannel = held.programsByChannel.mapValues { (_, list) -> list.filter { it.end > current } },
        )
    }

    /**
     * Retried quietly before failing: on a cold launch the screen can ask a
     * moment before the session has its user, and a Wi-Fi blip shouldn't put
     * up an error either. Null when it failed or the session changed.
     */
    private suspend fun fetchChannels(key: String): List<LiveTvChannel>? {
        channelRetryDelaysMillis.forEach { wait ->
            if (wait > 0) delay(wait)
            if (key != sessionKey) return null
            try {
                val channels = LiveTvChannel.guideOrder(api.channels())
                return channels.takeIf { key == sessionKey }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (key != sessionKey) return null
            }
        }
        mutableState.value = state.value.let {
            it.copy(
                loading = false,
                error = if (it.channels.isEmpty()) "Couldn't load channels from the server." else null,
            )
        }
        return null
    }

    /** True when [focusDate] is near enough the loaded edge to page right. */
    fun needsExtending(focusDate: Instant): Boolean =
        !extending && Duration.between(focusDate, state.value.loadedThrough) < extendMargin

    suspend fun extend() {
        val key = sessionKey ?: return
        val held = state.value
        val horizon = held.windowStart + LiveTvSchedule.horizon
        if (extending || held.channels.isEmpty() || held.loadedThrough >= horizon) return
        extending = true
        try {
            fetchPage(held.loadedThrough, minOf(held.loadedThrough + LiveTvSchedule.page, horizon), key)
        } finally {
            if (key == sessionKey) extending = false
        }
    }

    /** One time page for every channel; chunks run together and publish as they land. */
    private suspend fun fetchPage(from: Instant, to: Instant, key: String) {
        var anySucceeded = false
        coroutineScope {
            LiveTvSchedule.chunks(state.value.channels.map { it.id }).forEach { ids ->
                launch {
                    val programs = try {
                        api.programs(ids, from, to)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        return@launch
                    }
                    if (key != sessionKey) return@launch
                    anySucceeded = true
                    absorb(programs)
                }
            }
        }
        if (key != sessionKey) return
        // Channels without a guide still tune, so a page that failed outright
        // counts as loaded when there is nothing to show beside it.
        if (anySucceeded || state.value.programsByChannel.isEmpty()) {
            mutableState.value = state.value.let { it.copy(loadedThrough = maxOf(it.loadedThrough, to)) }
        }
    }

    private fun absorb(programs: List<LiveTvProgram>) {
        val held = state.value
        val next = held.programsByChannel.toMutableMap()
        programs.groupBy { it.channelId }.forEach { (channelId, incoming) ->
            next[channelId] = LiveTvSchedule.merge(next[channelId].orEmpty(), incoming, held.windowStart)
        }
        mutableState.value = held.copy(programsByChannel = next)
    }
}
