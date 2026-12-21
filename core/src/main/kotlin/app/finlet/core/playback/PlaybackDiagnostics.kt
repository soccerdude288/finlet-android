package app.finlet.core.playback

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Playback diagnostics recorder
//
// A small in-memory flight recorder for the player: resolution decisions,
// stalls, watchdog interventions, network flaps — anything worth seeing when
// "the movie froze" gets reported after the fact. Lives outside the player
// view-model on purpose: player models are rebuilt per episode, but the
// interesting history usually spans that boundary (the stall that killed
// episode 3 started during the seek at the end of episode 2). `shared`
// survives those rebuilds; beginSession() only drops a marker, never the
// tail.
//
// Timestamps come from an injected monotonic clock (production: nanoTime) so
// deltas stay honest across wall-clock changes (NTP jumps, midnight DST).
// beginSession captures one wall Instant so the report can still print an
// absolute anchor time.

@Serializable
enum class PlaybackDiagKind(val raw: String) {
    @SerialName("resolve") RESOLVE("resolve"),
    @SerialName("timeControl") TIME_CONTROL("timeControl"),
    @SerialName("stallDetected") STALL_DETECTED("stallDetected"),
    @SerialName("intervention") INTERVENTION("intervention"),
    @SerialName("recovered") RECOVERED("recovered"),
    @SerialName("error") ERROR("error"),
    @SerialName("network") NETWORK("network"),
    @SerialName("addressChange") ADDRESS_CHANGE("addressChange"),
    @SerialName("seek") SEEK("seek"),
    @SerialName("lifecycle") LIFECYCLE("lifecycle"),
    @SerialName("accessLog") ACCESS_LOG("accessLog"),
}

@Serializable
data class PlaybackDiagEvent(
    /** Monotonic seconds (injected clock) at record time. */
    val wallClock: Double,
    val kind: PlaybackDiagKind,
    val detail: String,
)

class PlaybackDiagnostics(
    // Clocks are injected so tests are deterministic; production uses the
    // real monotonic clock via `shared`.
    private val uptime: () -> Double = { System.nanoTime() / 1_000_000_000.0 },
    private val now: () -> Instant = Instant::now,
) {

    companion object {
        /** Process-wide recorder — survives per-episode player rebuilds. */
        val shared = PlaybackDiagnostics()

        /**
         * Oldest events are dropped past this; 400 events at ~1/s of activity
         * covers several minutes of trouble without unbounded growth.
         */
        const val CAPACITY = 400
    }

    /**
     * Optional mirror to the platform logger (Android Log/Timber), set by the
     * platform layer — the equivalent of the iOS os.log mirror. The detail is
     * intentionally not redacted: this is the user's own self-hosted
     * diagnostics, not third-party telemetry, so redaction would only hide
     * the data from its owner.
     */
    var logMirror: ((String) -> Unit)? = null

    private val events = ArrayDeque<PlaybackDiagEvent>()

    /** Uptime at the most recent beginSession — the report's zero point. */
    private var sessionStartUptime: Double? = null

    /** Wall instant captured at the same moment, purely for display. */
    private var sessionStartDate: Instant? = null
    private var sessionContext: String = ""

    /** Records one event, stamping the monotonic clock itself. */
    @Synchronized
    fun record(kind: PlaybackDiagKind, detail: String) {
        append(PlaybackDiagEvent(wallClock = uptime(), kind = kind, detail = detail))
    }

    /**
     * Marks a new playback session (item/method/host in [context]). The
     * ring is continuous — the previous session's tail is kept so
     * cross-episode failures stay visible — but the zero point and header
     * context move here.
     */
    @Synchronized
    fun beginSession(context: String) {
        val start = uptime()
        sessionStartUptime = start
        sessionStartDate = now()
        sessionContext = context
        append(
            PlaybackDiagEvent(
                wallClock = start,
                kind = PlaybackDiagKind.LIFECYCLE,
                detail = "beginSession: $context",
            )
        )
    }

    /**
     * Human-readable full report — the string shown in the diagnostics panel
     * and shipped via uploadClientLog. [context] is supplied by the caller
     * (app build / device / item / method / host) because those live in
     * UI-layer state this core module must not import. [playerErrorLogTail]
     * is the platform player's own error-log tail (the AVPlayerItemErrorLog
     * equivalent), appended verbatim when provided.
     */
    @Synchronized
    fun report(context: String, playerErrorLogTail: String? = null): String {
        // Offsets are relative to session start; without a session yet, the
        // first event anchors so offsets still start near +0.0s.
        val zero = sessionStartUptime ?: events.firstOrNull()?.wallClock ?: 0.0
        val lines = mutableListOf<String>()
        lines.add("=== Finlet playback diagnostics ===")
        lines.add(context)
        val date = sessionStartDate
        if (date != null) {
            lines.add("Session start: ${formatDate(date)} — $sessionContext")
        } else {
            lines.add("Session start: (no session begun)")
        }
        lines.add("Events: ${events.size} (oldest first; +s relative to session start)")
        for (event in events) {
            val offset = String.format(Locale.ROOT, "%+.1fs", event.wallClock - zero)
            lines.add("$offset [${event.kind.raw}] ${event.detail}")
        }
        if (playerErrorLogTail != null) {
            lines.add("--- player error log tail ---")
            lines.add(playerErrorLogTail)
        }
        return lines.joinToString("\n")
    }

    /** The most recent [limit] events, oldest first. */
    @Synchronized
    fun recentEvents(limit: Int): List<PlaybackDiagEvent> {
        if (limit <= 0) return emptyList()
        return events.takeLast(limit)
    }

    // Internals

    private fun append(event: PlaybackDiagEvent) {
        events.addLast(event)
        while (events.size > CAPACITY) {
            events.removeFirst()
        }
        logMirror?.invoke("[diag] ${event.kind.raw}: ${event.detail}")
    }

    /** ISO-8601 with whole seconds, matching the iOS internet-date-time form. */
    private fun formatDate(instant: Instant): String =
        instant.truncatedTo(ChronoUnit.SECONDS).toString()
}
