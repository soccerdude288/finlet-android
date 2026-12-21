package app.finlet.core.playback

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Sleep timer (Phase 6a.2 bedtime tool)
// Pure state-machine rules. The timer lives in the app store so it survives
// Up Next chaining — the "across a chain" tests pin exactly that.

class SleepTimerTest {

    private val t0: Instant = Instant.ofEpochSecond(1_000_000)

    private fun Instant.plusSecondsD(seconds: Long): Instant = this.plusSeconds(seconds)

    // MARK: Mode transitions

    @Test
    fun optionToModeTransitions() {
        assertEquals(SleepTimer.Mode.Off, SleepTimer.mode(SleepTimer.Option.Off, now = t0))
        assertEquals(
            SleepTimer.Mode.AfterThisEpisode,
            SleepTimer.mode(SleepTimer.Option.AfterThisEpisode, now = t0),
        )
        assertEquals(
            SleepTimer.Mode.Timed(endsAt = t0.plusSecondsD(30 * 60)),
            SleepTimer.mode(SleepTimer.Option.Minutes(30), now = t0),
        )
        assertEquals(
            SleepTimer.Mode.Timed(endsAt = t0.plusSecondsD(60 * 60)),
            SleepTimer.mode(SleepTimer.Option.Minutes(60), now = t0),
        )
    }

    /**
     * One coherence test instead of restating the constants: every listed
     * menu row must be distinct (checkmark identity), include an "Off" row,
     * and arm a mode whose behavior matches what the row promises — active
     * exactly when it isn't "Off", and a JUST-armed timer never fires or
     * suppresses the chain immediately.
     */
    @Test
    fun menuOptionsMapToCoherentModes() {
        assertTrue(SleepTimer.menuOptions.contains(SleepTimer.Option.Off))
        for ((index, option) in SleepTimer.menuOptions.withIndex()) {
            for (other in SleepTimer.menuOptions.drop(index + 1)) {
                assertNotEquals("duplicate menu row breaks checkmarks", option, other)
            }
            val mode = SleepTimer.mode(option, now = t0)
            assertEquals(option != SleepTimer.Option.Off, SleepTimer.isActive(mode))
            assertEquals(
                "a just-armed timer must only stop the chain for after-this-episode",
                option == SleepTimer.Option.AfterThisEpisode,
                SleepTimer.suppressesUpNext(mode, now = t0),
            )
            assertFalse(SleepTimer.timedFired(mode, now = t0))
        }
    }

    // MARK: Timed firing

    @Test
    fun timedFiresOnlyAtDeadline() {
        val mode = SleepTimer.mode(SleepTimer.Option.Minutes(30), now = t0)
        assertFalse(SleepTimer.timedFired(mode, now = t0))
        assertFalse(SleepTimer.timedFired(mode, now = t0.plusSecondsD(29 * 60)))
        assertTrue(SleepTimer.timedFired(mode, now = t0.plusSecondsD(30 * 60)))
        assertTrue(SleepTimer.timedFired(mode, now = t0.plusSecondsD(31 * 60)))
    }

    @Test
    fun nonTimedModesNeverTimeFire() {
        val distantFuture = Instant.ofEpochSecond(64_092_211_200L)
        assertFalse(SleepTimer.timedFired(SleepTimer.Mode.Off, now = distantFuture))
        assertFalse(SleepTimer.timedFired(SleepTimer.Mode.AfterThisEpisode, now = distantFuture))
    }

    // MARK: Up Next suppression (the chain-stopping rule)

    @Test
    fun afterThisEpisodeAlwaysSuppressesUpNext() {
        assertTrue(SleepTimer.suppressesUpNext(SleepTimer.Mode.AfterThisEpisode, now = t0))
    }

    /**
     * A 30-minute timer set during ep 3 must let the chain continue into
     * ep 4 when the boundary comes early — and then fire mid-ep-4. The
     * deadline is absolute, so a fresh player reading the same store mode
     * gets the same answer.
     */
    @Test
    fun timedTimerCountsAcrossTheChain() {
        val mode = SleepTimer.mode(SleepTimer.Option.Minutes(30), now = t0)
        val ep3End = t0.plusSecondsD(22 * 60)
        // Boundary before the deadline: chain proceeds.
        assertFalse(SleepTimer.suppressesUpNext(mode, now = ep3End))
        assertFalse(SleepTimer.timedFired(mode, now = ep3End))
        // Mid-episode-4, deadline passes: the (new) player's tick fires it.
        val midEp4 = t0.plusSecondsD(31 * 60)
        assertTrue(SleepTimer.timedFired(mode, now = midEp4))
    }

    /**
     * A timed deadline that lapses DURING the credits (no playing tick left
     * to fire it) still stops the chain at the boundary.
     */
    @Test
    fun timedDeadlineLapsedAtBoundarySuppressesUpNext() {
        val mode = SleepTimer.mode(SleepTimer.Option.Minutes(30), now = t0)
        val lateBoundary = t0.plusSecondsD(30 * 60 + 5)
        assertTrue(SleepTimer.suppressesUpNext(mode, now = lateBoundary))
    }

    @Test
    fun secondsRemaining() {
        val mode = SleepTimer.mode(SleepTimer.Option.Minutes(30), now = t0)
        assertEquals(30.0 * 60, SleepTimer.secondsRemaining(mode, now = t0)!!, 0.0)
        assertEquals(
            0.0,
            SleepTimer.secondsRemaining(mode, now = t0.plusSecondsD(31 * 60))!!,
            0.0,
        )
        assertNull(SleepTimer.secondsRemaining(SleepTimer.Mode.AfterThisEpisode, now = t0))
        assertNull(SleepTimer.secondsRemaining(SleepTimer.Mode.Off, now = t0))
    }

    // MARK: Minute floor

    @Test
    fun minutesFloorAtOne() {
        // Defensive: a zero/negative minute pick still arms at least 1 minute.
        assertEquals(
            SleepTimer.Mode.Timed(endsAt = t0.plusSecondsD(60)),
            SleepTimer.mode(SleepTimer.Option.Minutes(0), now = t0),
        )
        assertEquals(
            SleepTimer.Mode.Timed(endsAt = t0.plusSecondsD(60)),
            SleepTimer.mode(SleepTimer.Option.Minutes(-5), now = t0),
        )
    }
}
