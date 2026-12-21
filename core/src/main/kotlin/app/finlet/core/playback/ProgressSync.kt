package app.finlet.core.playback

import java.time.Duration
import java.time.Instant
import kotlinx.serialization.Serializable

/**
 * Local resume + offline progress queue — port of AppStore's
 * `mergedResume` / `pendingProgressSync` / `continueStates` rules.
 *
 * Positions are seconds. Which of two is newer, in this order:
 * 1. The server's `LastPlayedDate` for the title is what it was when this TV
 *    last heard ([ResumeState.basedOnEpochMillis]): nothing happened
 *    elsewhere, so the position here is the newer. No clock is asked.
 * 2. Otherwise by date, both in the SERVER's time: its `LastPlayedDate` is,
 *    and a position made here is stamped by `ServerClock`, never by this TV's
 *    own clock. The 2 s tolerance is `AppStore.serverResumeClockSkewTolerance`
 *    and covers what that clock can't know (whole seconds, the round trip).
 * 3. A server that proves no date proves nothing: the position here stays.
 *
 * A finish is no position. It is told to the server unless the server shows
 * the title played already, whichever is newer.
 */
@Serializable
data class ResumeState(
    val positionSeconds: Double,
    val durationSeconds: Double,
    /** Unix epoch millis, in the server's time — device-local persistence only. */
    val updatedAtEpochMillis: Long = System.currentTimeMillis(),
    /** Watched to the end at some point while waiting to be sent, whatever came after. */
    val finished: Boolean = false,
    /** The server's `LastPlayedDate` for the title as this TV knew it then; null = it knew none. */
    val basedOnEpochMillis: Long? = null,
) {
    /** The server must be told it was watched. */
    val isFinished: Boolean get() = finished || fraction >= FINISHED_FRACTION

    val updatedAt: Instant get() = Instant.ofEpochMilli(updatedAtEpochMillis)

    val fraction: Double
        get() {
            if (durationSeconds <= 0) return 0.0
            return (positionSeconds / durationSeconds).coerceIn(0.0, 1.0)
        }

    companion object {
        const val FINISHED_FRACTION = 0.95

        fun of(
            positionSeconds: Double,
            durationSeconds: Double,
            updatedAt: Instant = Instant.now(),
            basedOn: Instant? = null,
        ): ResumeState = ResumeState(
            positionSeconds = positionSeconds,
            durationSeconds = durationSeconds,
            updatedAtEpochMillis = updatedAt.toEpochMilli(),
            basedOnEpochMillis = basedOn?.toEpochMilli(),
        )
    }
}

object ProgressSync {
    /** How much newer the server's LastPlayedDate must be to beat local. */
    val SERVER_RESUME_CLOCK_SKEW_TOLERANCE: Duration = Duration.ofSeconds(2)

    /**
     * Pure merge rule (see `AppStore.mergedResume`):
     * - No local → server position when position and duration are usable.
     * - No proving server date → local.
     * - The server's date is the one local was made after → local.
     * - Server newer than local + skew → server position, or clear when
     *   finished elsewhere (position ≤ 0); duration-less newer server keeps
     *   local rather than deleting.
     */
    fun mergedResume(
        local: ResumeState?,
        serverPositionSeconds: Double?,
        serverDurationSeconds: Double?,
        serverLastPlayed: Instant?,
    ): ResumeState? {
        val serverState: ResumeState? = serverPositionSeconds?.let { position ->
            val duration = serverDurationSeconds
                ?: local?.durationSeconds?.takeIf { it > 0 }
                ?: 0.0
            if (position <= 0 || duration <= 0) return@let null
            ResumeState.of(
                positionSeconds = position,
                durationSeconds = duration,
                updatedAt = serverLastPlayed ?: Instant.EPOCH,
            )
        }
        if (local == null) return serverState
        if (serverLastPlayed == null) return local
        val basedOn = local.basedOnEpochMillis
        if (basedOn != null && serverLastPlayed.toEpochMilli() <= basedOn) return local
        val localThreshold = local.updatedAt.plus(SERVER_RESUME_CLOCK_SKEW_TOLERANCE)
        if (!serverLastPlayed.isAfter(localThreshold)) return local
        if (serverPositionSeconds != null && serverPositionSeconds > 0) {
            // Newer server position but no usable duration → keep local.
            return serverState ?: local
        }
        return null
    }

    /**
     * [mergedResume] against UserData this device has just fetched.
     *
     * The plain merge can't see a title the server finished: it stamps
     * `LastPlayedDate` when playback STARTS, so a local stop at 92 % always
     * looks newer than the "played, position 0" the server derived from it,
     * and Play jumped back into the credits. A fresh answer saying "played,
     * no position" therefore clears the local entry, unless that entry is
     * still waiting to be sent ([pendingSync], the server can't know it) or is
     * newer than the fetch.
     */
    fun reconciledResume(
        local: ResumeState?,
        serverPositionSeconds: Double?,
        serverDurationSeconds: Double?,
        serverLastPlayed: Instant?,
        serverPlayed: Boolean,
        pendingSync: Boolean,
        fetchStartedAt: Instant,
    ): ResumeState? {
        val finishedOnServer = serverPlayed && (serverPositionSeconds ?: 0.0) <= 0.0
        if (local != null && finishedOnServer && !pendingSync && !local.updatedAt.isAfter(fetchStartedAt)) return null
        return mergedResume(local, serverPositionSeconds, serverDurationSeconds, serverLastPlayed)
    }

    /**
     * Last-write-wins enqueue: same item id replaces the prior entry and
     * moves to the end so flush order follows the most recent update. Except
     * that a finish stays one: starting again doesn't unwatch it.
     */
    fun enqueue(
        pending: Map<String, ResumeState>,
        itemId: String,
        state: ResumeState,
    ): Map<String, ResumeState> {
        val next = LinkedHashMap(pending)
        val finished = next.remove(itemId)?.isFinished == true
        next[itemId] = if (finished) state.copy(finished = true) else state
        return next
    }

    /**
     * Whether the server knows something newer than [local], which was queued
     * here: sending it would take the title back to where it was then.
     */
    fun serverIsNewer(
        local: ResumeState,
        serverPositionSeconds: Double?,
        serverDurationSeconds: Double?,
        serverLastPlayed: Instant?,
    ): Boolean = mergedResume(local, serverPositionSeconds, serverDurationSeconds, serverLastPlayed) != local

    /** What is left to do about a queued [ResumeState] once the server has said where the title is. */
    enum class Flush {
        SEND,

        /** The server is further on, and doesn't know it was watched to the end: the mark only, its position kept. */
        MARK_WATCHED,

        /** Nothing: the server has all of it, or newer. */
        DROP,
    }

    fun flush(
        local: ResumeState,
        serverPositionSeconds: Double?,
        serverDurationSeconds: Double?,
        serverLastPlayed: Instant?,
        serverPlayed: Boolean,
    ): Flush = when {
        !serverIsNewer(local, serverPositionSeconds, serverDurationSeconds, serverLastPlayed) -> Flush.SEND
        local.isFinished && !serverPlayed -> Flush.MARK_WATCHED
        else -> Flush.DROP
    }

    /** Snapshot for flush — insertion order, then clear the caller's map. */
    fun drain(pending: Map<String, ResumeState>): List<Pair<String, ResumeState>> =
        pending.entries.map { it.key to it.value }
}
