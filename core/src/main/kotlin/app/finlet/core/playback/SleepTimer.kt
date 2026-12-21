package app.finlet.core.playback

import java.time.Instant
import kotlin.math.max

// Sleep timer (bedtime tool, Phase 6a.2)
//
// Pure state machine for the in-player sleep timer. The app store owns the
// active mode (it must survive Up Next chaining — the player engine is torn
// down and rebuilt per episode); the players consult these rules every tick
// and at the episode boundary. Session-scoped by design: nothing persists.
//
// Time is injected: every deadline rule takes `now` explicitly so the whole
// machine is unit-testable with synthetic clocks.

object SleepTimer {

    /** What the player menus offer. */
    sealed class Option {
        object Off : Option()
        object AfterThisEpisode : Option()
        data class Minutes(val minutes: Int) : Option()
    }

    /** The options the player menus list, in display order. */
    val menuOptions: List<Option> = listOf(
        Option.AfterThisEpisode, Option.Minutes(30), Option.Minutes(60), Option.Off,
    )

    /**
     * The active timer. [Mode.Timed] carries an absolute deadline so the
     * countdown keeps running across an Up Next chain (a fresh player for
     * the next episode reads the same wall-clock deadline).
     */
    sealed class Mode {
        object Off : Mode()
        object AfterThisEpisode : Mode()
        data class Timed(val endsAt: Instant) : Mode()
    }

    /** Mode transition for a menu pick. */
    fun mode(option: Option, now: Instant): Mode = when (option) {
        is Option.Off -> Mode.Off
        is Option.AfterThisEpisode -> Mode.AfterThisEpisode
        is Option.Minutes -> Mode.Timed(
            endsAt = now.plusSeconds(max(1, option.minutes).toLong() * 60)
        )
    }

    /** Whether any timer is armed (for menu checkmarks / status badges). */
    fun isActive(mode: Mode): Boolean = mode != Mode.Off

    /**
     * True when a timed deadline has passed — the player pauses and shows
     * the bedtime panel on its next tick.
     */
    fun timedFired(mode: Mode, now: Instant): Boolean =
        mode is Mode.Timed && !now.isBefore(mode.endsAt)

    /**
     * True when an ending episode must NOT chain into Up Next:
     * "after this episode" always stops the chain; a timed deadline that
     * passed during the credits (before a tick could fire it) stops it too.
     */
    fun suppressesUpNext(mode: Mode, now: Instant): Boolean = when (mode) {
        is Mode.Off -> false
        is Mode.AfterThisEpisode -> true
        is Mode.Timed -> !now.isBefore(mode.endsAt)
    }

    /** Seconds until a timed deadline (null for off / after-this-episode). */
    fun secondsRemaining(mode: Mode, now: Instant): Double? {
        if (mode !is Mode.Timed) return null
        return max(0.0, (mode.endsAt.toEpochMilli() - now.toEpochMilli()) / 1000.0)
    }
}
