package app.finlet.core.playback

import kotlin.math.max
import kotlin.math.min

// Stall watchdog (player resilience)
//
// A pure, deterministic state machine that watches a stream of PlaybackSamples
// from the player and decides when — and how hard — to intervene in a stalled
// session. Time is INJECTED via sample.wallClock (never system time), so the
// whole machine is unit-testable with synthetic streams.
//
// Stall classes it must catch:
//   1. FROZEN     — timeControl claims PLAYING but mediaTime is pinned.
//   2. FLAPPING   — timeControl flaps playing/waiting so no single continuous
//                   timer ever fires, yet total progress over a rolling window
//                   is negligible (also catches slow-crawl playback).
//   3. WAITING    — accumulated WAITING time; blip-tolerant, because a
//                   sub-second PLAYING flicker must not reset the budget.
//   4. INITIAL LOAD — the item never becomes ready at all.
//
// Escalation ladder: nudge → flushSeek → freshResolve → surfacePanel, one
// rung per detection, with a cooldown after each EXECUTED intervention before
// the next rung may fire. Sustained genuine progress is the sole recovery
// signal: it resets the ladder to the bottom and wipes accumulated evidence.
// surfacePanel is terminal until reset() or recovery.

/** Platform-neutral equivalent of AVPlayer's timeControlStatus. */
enum class PlayerTimeControl {
    PLAYING, PAUSED, WAITING
}

/**
 * One observation of the player, taken by the host on its own cadence
 * (typically a periodic position poll, ~0.5–1s). All decisions are made
 * from these samples alone.
 *
 * @property wallClock seconds, monotonic, injected
 * @property mediaTime player current position in seconds
 * @property itemReady the media item reached its ready-to-play state
 * @property bufferAheadSeconds buffered range ahead of the playhead; null unknown
 * @property wantsPlay user intent: not user-paused
 * @property inSeek seek/scrub/stream-switch in flight
 */
data class PlaybackSample(
    val wallClock: Double,
    val mediaTime: Double,
    val timeControl: PlayerTimeControl,
    val itemReady: Boolean,
    val bufferAheadSeconds: Double? = null,
    val wantsPlay: Boolean = true,
    val inSeek: Boolean = false,
)

enum class WatchdogAction {
    NONE, NUDGE, FLUSH_SEEK, FRESH_RESOLVE, SURFACE_PANEL
}

class PlaybackWatchdog(private val config: Config = Config()) {

    // Config

    /**
     * All tunables, injectable so tests can isolate one stall class by
     * pushing the others out of reach.
     *
     * @property frozenEpsilon Media progress below this across [frozenSeconds]
     *   of PLAYING wall time counts as frozen (class 1).
     * @property frozenSeconds How long mediaTime must be pinned while PLAYING
     *   before escalating.
     * @property windowSeconds Span of the rolling evidence window (classes 2
     *   and 3), measured in ELIGIBLE seconds — see the pruning comment in
     *   `accumulate`.
     * @property progressFloorSeconds Total media progress below this over a
     *   full window escalates (class 2), even when timeControl flaps
     *   playing/waiting.
     * @property sustainedProgressSeconds Continuous genuine (≥ real-rate ×
     *   [progressRateFloor]) playback required before the ladder resets and
     *   evidence is wiped. Momentary PLAYING blips never reach this, so they
     *   cannot drain the budget.
     * @property waitingSeconds Accumulated WAITING time in the window that
     *   escalates (class 3).
     * @property loadTimeoutSeconds Deadline armed by [noteItemCreated]: no
     *   itemReady sample before it jumps the ladder straight to FRESH_RESOLVE
     *   (class 4).
     * @property interRungCooldownSeconds Quiet period after each executed
     *   intervention before the next rung may fire — gives the intervention a
     *   chance to take effect.
     * @property windowWallCapSeconds Hard wall-clock bound on window history.
     *   Suppressed spans (seeks, user pauses) cost no eligible time, so
     *   evidence survives a short pause — but a pause longer than this ages
     *   everything out and evidence restarts from scratch.
     * @property progressRateFloor Fraction of real-time rate that still counts
     *   as "genuine progress" for the recovery run (0.5 = half speed).
     */
    data class Config(
        var frozenEpsilon: Double = 0.1,
        var frozenSeconds: Double = 6.0,
        var windowSeconds: Double = 60.0,
        var progressFloorSeconds: Double = 5.0,
        var sustainedProgressSeconds: Double = 10.0,
        var waitingSeconds: Double = 12.0,
        var loadTimeoutSeconds: Double = 18.0,
        var interRungCooldownSeconds: Double = 6.0,
        var windowWallCapSeconds: Double = 180.0,
        var progressRateFloor: Double = 0.5,
    )

    // State

    private var previous: PlaybackSample? = null

    /**
     * Rolling evidence: one entry per ingested interval. [eligible] is the
     * wall time that counts toward the window span (zero while suppressed or
     * pre-ready), [waiting] the portion of it spent starved, [progress] the
     * media advance across it (zero across seeks).
     */
    private data class WindowEntry(
        val wall: Double,
        val eligible: Double,
        val waiting: Double,
        val progress: Double,
    )

    private val window = ArrayDeque<WindowEntry>()
    private var eligibleSum = 0.0
    private var progressSum = 0.0

    /**
     * Frozen-class anchor: where mediaTime last made ≥ epsilon of progress
     * while PLAYING. null while the class is inapplicable (not playing,
     * suppressed, or just after an intervention).
     */
    private data class Anchor(val wall: Double, val media: Double)
    private var frozenAnchor: Anchor? = null

    /** Length of the current run of continuous genuine progress. */
    private var progressRunSeconds = 0.0

    private var rung = 0

    /**
     * An emitted-but-not-yet-executed action blocks all further emissions —
     * the host owns execution timing and reports back via
     * [noteInterventionExecuted] (or recovery clears it).
     */
    private var pending: WatchdogAction? = null
    private var lastExecutedWall: Double? = null
    private var surfaced = false

    /**
     * Initial-load deadline; null when disarmed (item went ready, timeout
     * already fired, or never armed).
     */
    private var loadDeadline: Double? = null

    // Ingest

    fun ingest(sample: PlaybackSample): WatchdogAction {
        try {
            // The initial-load watchdog disarms the moment the item is ready,
            // regardless of any other gating.
            if (sample.itemReady) loadDeadline = null

            val suppressed = sample.inSeek || !sample.wantsPlay

            val prev = previous
            if (prev != null) {
                // A non-advancing wall clock carries no new information.
                if (sample.wallClock <= prev.wallClock) return WatchdogAction.NONE
                accumulate(sample, prev, suppressed)
            }

            // Sustained genuine progress is the one recovery signal: it resets
            // the ladder, un-terminals surfacePanel, and wipes stall evidence.
            // Checked BEFORE the frozen anchor updates so the current (still
            // progressing) sample becomes the fresh post-recovery baseline.
            if (progressRunSeconds >= config.sustainedProgressSeconds) {
                recover()
            }
            updateFrozenAnchor(sample, suppressed)

            // Hold-fire gates.
            if (surfaced) return WatchdogAction.NONE        // terminal until reset()/recovery
            if (pending != null) return WatchdogAction.NONE // an intervention is in flight
            if (suppressed) return WatchdogAction.NONE      // seeks and user pauses
            val last = lastExecutedWall
            if (last != null && sample.wallClock - last < config.interRungCooldownSeconds) {
                return WatchdogAction.NONE
            }

            // Class 4 — initial load. Skips the lower rungs: a nudge cannot
            // help an item that never became ready, so jump straight to
            // freshResolve (or surfacePanel, if a fresh resolve already
            // failed once).
            val deadline = loadDeadline
            if (deadline != null && !sample.itemReady && sample.wallClock >= deadline) {
                rung = max(rung, FRESH_RESOLVE_RUNG)
                loadDeadline = null // re-armed by the next noteItemCreated
                return emitCurrentRung()
            }

            // Classes 1–3.
            if (frozenDetected(sample) || waitingDetected() || flappingDetected(sample)) {
                return emitCurrentRung()
            }
            return WatchdogAction.NONE
        } finally {
            previous = sample
        }
    }

    // Host callbacks

    /**
     * The host reports here AFTER actually performing an intervention; the
     * cooldown runs from this wall clock, and the ladder advances one rung.
     */
    fun noteInterventionExecuted(action: WatchdogAction, at: Double) {
        if (action == WatchdogAction.NONE) return
        pending = null
        lastExecutedWall = at
        val index = LADDER.indexOf(action)
        if (index >= 0) {
            rung = min(LADDER.size - 1, max(rung, index + 1))
        }
        if (action == WatchdogAction.SURFACE_PANEL) surfaced = true
        // Give the intervention a clean slate on the continuous frozen timer.
        // The rolling window keeps its history — but waiting evidence only
        // counts entries recorded after this instant (see waitingDetected),
        // so a fixed stall cannot re-trigger from pre-intervention starvation.
        frozenAnchor = null
    }

    /**
     * Arms the initial-load watchdog for a freshly created player item.
     * Deliberately does NOT touch the ladder: a fresh item created by our
     * own freshResolve intervention must keep its escalation history.
     */
    fun noteItemCreated(at: Double) {
        loadDeadline = at + config.loadTimeoutSeconds
    }

    /** New item/episode: forget everything. */
    fun reset() {
        recover()
        previous = null
        progressRunSeconds = 0.0
        loadDeadline = null
    }

    // Evidence accumulation

    private fun accumulate(sample: PlaybackSample, prev: PlaybackSample, suppressed: Boolean) {
        val wallDelta = sample.wallClock - prev.wallClock

        // Media deltas spanning a seek are meaningless (the playhead
        // teleports), and backwards motion is a seek by definition — zero.
        val seekTainted = sample.inSeek || prev.inSeek
        val mediaDelta = if (seekTainted) 0.0 else max(0.0, sample.mediaTime - prev.mediaTime)

        // Each interval is attributed to the CURRENT sample's flags. Eligible
        // evidence time requires intent to play, no seek in flight, and a
        // ready item — pre-ready time belongs to the initial-load watchdog,
        // which would otherwise lose the race to the waiting class.
        val eligible = !suppressed && sample.itemReady
        // PAUSED while wantsPlay is a stall symptom too: the player can drop
        // to paused after a failed resume, which would otherwise evade every
        // class. It counts toward the waiting budget.
        val starved = sample.timeControl == PlayerTimeControl.WAITING ||
            (sample.timeControl == PlayerTimeControl.PAUSED && sample.wantsPlay)
        val entry = WindowEntry(
            wall = sample.wallClock,
            eligible = if (eligible) wallDelta else 0.0,
            waiting = if (eligible && starved) wallDelta else 0.0,
            progress = if (eligible) mediaDelta else 0.0,
        )
        window.addLast(entry)
        eligibleSum += entry.eligible
        progressSum += entry.progress

        // Prune by ELIGIBLE time, not wall time: suppressed spans cost
        // nothing, so a stall spanning a short user pause keeps its pre-pause
        // evidence instead of starting from scratch. The wall cap bounds that
        // courtesy — after a pause longer than the cap, history ages out.
        while (true) {
            val first = window.firstOrNull() ?: break
            val prune = eligibleSum - first.eligible >= config.windowSeconds ||
                first.wall < sample.wallClock - config.windowWallCapSeconds
            if (!prune) break
            eligibleSum -= first.eligible
            progressSum -= first.progress
            window.removeFirst()
        }

        // The recovery run: continuous playback at (at least) a meaningful
        // fraction of real time. Anything else — waiting, seeking, pausing,
        // sub-rate crawl — snaps the run back to zero, which is exactly why a
        // momentary PLAYING blip cannot drain the escalation budget.
        val genuine = !seekTainted && !suppressed &&
            sample.timeControl == PlayerTimeControl.PLAYING &&
            sample.mediaTime - prev.mediaTime >= config.progressRateFloor * wallDelta
        progressRunSeconds = if (genuine) progressRunSeconds + wallDelta else 0.0
    }

    private fun updateFrozenAnchor(sample: PlaybackSample, suppressed: Boolean) {
        // The frozen class only runs while the player CLAIMS to be playing;
        // waiting/paused states are the other classes' business.
        if (sample.timeControl != PlayerTimeControl.PLAYING || suppressed) {
            frozenAnchor = null
            return
        }
        val anchor = frozenAnchor
        if (anchor == null) {
            frozenAnchor = Anchor(sample.wallClock, sample.mediaTime)
            return
        }
        // Real progress re-anchors; so does backwards motion (an unflagged
        // seek). The frozen timer only runs while media is pinned in place.
        if (sample.mediaTime - anchor.media >= config.frozenEpsilon ||
            sample.mediaTime < anchor.media
        ) {
            frozenAnchor = Anchor(sample.wallClock, sample.mediaTime)
        }
    }

    // Detection

    private fun frozenDetected(sample: PlaybackSample): Boolean {
        val anchor = frozenAnchor ?: return false
        return sample.wallClock - anchor.wall >= config.frozenSeconds
    }

    private fun waitingDetected(): Boolean {
        // Only starvation observed AFTER the last executed intervention
        // counts — otherwise a stall the intervention just fixed would keep
        // escalating off stale evidence for a full window.
        val floor = lastExecutedWall ?: Double.NEGATIVE_INFINITY
        var sum = 0.0
        for (entry in window) {
            if (entry.wall > floor) sum += entry.waiting
        }
        return sum >= config.waitingSeconds
    }

    private fun flappingDetected(sample: PlaybackSample): Boolean {
        // Requires a FULL window of eligible time so startup can't trigger it.
        // Unlike waiting, this is not gated on the last intervention: genuine
        // recovery adds progress fast enough to clear the floor within a
        // cooldown, while a persisting flap keeps the ladder climbing.
        return sample.itemReady &&
            eligibleSum >= config.windowSeconds &&
            progressSum < config.progressFloorSeconds
    }

    private fun emitCurrentRung(): WatchdogAction {
        val action = LADDER[min(rung, LADDER.size - 1)]
        pending = action
        return action
    }

    // Recovery

    private fun recover() {
        rung = 0
        surfaced = false
        pending = null
        lastExecutedWall = null
        frozenAnchor = null
        window.clear()
        eligibleSum = 0.0
        progressSum = 0.0
    }

    private companion object {
        val LADDER = listOf(
            WatchdogAction.NUDGE,
            WatchdogAction.FLUSH_SEEK,
            WatchdogAction.FRESH_RESOLVE,
            WatchdogAction.SURFACE_PANEL,
        )
        const val FRESH_RESOLVE_RUNG = 2
    }
}
