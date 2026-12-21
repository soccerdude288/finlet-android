package app.finlet.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Stall watchdog (player resilience)
// Deterministic: every test feeds a synthetic sample stream with injected
// wall clocks — no system time, no timers, no player. Cadence is 1s unless a
// test needs sub-second blips.

class PlaybackWatchdogTest {

    private fun sample(
        wall: Double,
        media: Double,
        tc: PlayerTimeControl = PlayerTimeControl.PLAYING,
        ready: Boolean = true,
        wantsPlay: Boolean = true,
        inSeek: Boolean = false,
    ) = PlaybackSample(
        wallClock = wall, mediaTime = media, timeControl = tc,
        itemReady = ready, bufferAheadSeconds = null,
        wantsPlay = wantsPlay, inSeek = inSeek,
    )

    // Class 1 — frozen while playing

    @Test
    fun `frozen triggers at threshold not before`() {
        val dog = PlaybackWatchdog()
        for (t in 0..5) {
            assertEquals("t=$t", WatchdogAction.NONE, dog.ingest(sample(t.toDouble(), media = 100.0)))
        }
        assertEquals(WatchdogAction.NUDGE, dog.ingest(sample(6.0, media = 100.0)))
    }

    @Test
    fun `frozen climbs ladder in order with cooldown spacing`() {
        val dog = PlaybackWatchdog()
        val fired = mutableListOf<Pair<Double, WatchdogAction>>()
        for (t in 0..30) {
            val action = dog.ingest(sample(t.toDouble(), media = 100.0))
            if (action != WatchdogAction.NONE) {
                fired.add(t.toDouble() to action)
                dog.noteInterventionExecuted(action, at = t.toDouble())
            }
        }
        assertEquals(
            listOf(
                WatchdogAction.NUDGE, WatchdogAction.FLUSH_SEEK,
                WatchdogAction.FRESH_RESOLVE, WatchdogAction.SURFACE_PANEL,
            ),
            fired.map { it.second },
        )
        assertEquals(listOf(6.0, 13.0, 20.0, 27.0), fired.map { it.first })
        for ((earlier, later) in fired.zip(fired.drop(1))) {
            assertTrue("cooldown spacing", later.first - earlier.first >= 6.0)
        }
    }

    @Test
    fun `emitted action blocks further firing until executed`() {
        val dog = PlaybackWatchdog()
        for (t in 0..5) dog.ingest(sample(t.toDouble(), media = 100.0))
        assertEquals(WatchdogAction.NUDGE, dog.ingest(sample(6.0, media = 100.0)))
        // The host hasn't executed it yet — the watchdog must hold fire, not
        // spam the same (or the next) rung.
        for (t in 7..30) {
            assertEquals("t=$t", WatchdogAction.NONE, dog.ingest(sample(t.toDouble(), media = 100.0)))
        }
        dog.noteInterventionExecuted(WatchdogAction.NUDGE, at = 31.0)
        // Fresh evidence + cooldown: re-anchors at 32, next rung at 38.
        for (t in 32..37) {
            assertEquals("t=$t", WatchdogAction.NONE, dog.ingest(sample(t.toDouble(), media = 100.0)))
        }
        assertEquals(WatchdogAction.FLUSH_SEEK, dog.ingest(sample(38.0, media = 100.0)))
    }

    // Class 3 — waiting

    @Test
    fun `waiting triggers at accumulated threshold not before`() {
        val dog = PlaybackWatchdog()
        for (t in 0..11) {
            assertEquals(
                "t=$t", WatchdogAction.NONE,
                dog.ingest(sample(t.toDouble(), media = 50.0, tc = PlayerTimeControl.WAITING)),
            )
        }
        assertEquals(
            WatchdogAction.NUDGE,
            dog.ingest(sample(12.0, media = 50.0, tc = PlayerTimeControl.WAITING)),
        )
    }

    @Test
    fun `playing blip does not reset waiting budget`() {
        val dog = PlaybackWatchdog()
        var media = 50.0
        assertEquals(WatchdogAction.NONE, dog.ingest(sample(0.0, media = media, tc = PlayerTimeControl.WAITING)))
        var t = 1.0
        while (t <= 5.0) {
            assertEquals(WatchdogAction.NONE, dog.ingest(sample(t, media = media, tc = PlayerTimeControl.WAITING)))
            t += 1.0
        }
        // A half-second genuine PLAYING blip — the old flat timer would have
        // started over from zero here.
        media += 0.5
        assertEquals(WatchdogAction.NONE, dog.ingest(sample(5.5, media = media, tc = PlayerTimeControl.PLAYING)))
        var firedAt: Double? = null
        t = 6.5
        while (t <= 24.0) {
            if (dog.ingest(sample(t, media = media, tc = PlayerTimeControl.WAITING)) != WatchdogAction.NONE) {
                firedAt = t
                break
            }
            t += 1.0
        }
        // 5s before the blip + 7s after = 12s budget. A full reset would have
        // pushed the trigger out to 17.5.
        assertEquals(12.5, firedAt)
    }

    @Test
    fun `silent pause with play intent counts as starvation`() {
        // The player dropped to PAUSED without the user asking — evades the
        // frozen and waiting states literally, but is starvation all the same.
        val dog = PlaybackWatchdog()
        for (t in 0..11) {
            assertEquals(
                "t=$t", WatchdogAction.NONE,
                dog.ingest(sample(t.toDouble(), media = 50.0, tc = PlayerTimeControl.PAUSED, wantsPlay = true)),
            )
        }
        assertEquals(
            WatchdogAction.NUDGE,
            dog.ingest(sample(12.0, media = 50.0, tc = PlayerTimeControl.PAUSED, wantsPlay = true)),
        )
    }

    @Test
    fun `sustained progress resets waiting budget`() {
        val dog = PlaybackWatchdog()
        var media = 50.0
        for (t in 0..8) {
            assertEquals(WatchdogAction.NONE, dog.ingest(sample(t.toDouble(), media = media, tc = PlayerTimeControl.WAITING)))
        }
        // 12s of genuine real-rate playback (> sustainedProgressSeconds).
        for (t in 9..20) {
            media += 1
            assertEquals(WatchdogAction.NONE, dog.ingest(sample(t.toDouble(), media = media, tc = PlayerTimeControl.PLAYING)))
        }
        // Budget was wiped — the new stall needs the full 12s again.
        var firedAt: Double? = null
        for (t in 21..40) {
            if (dog.ingest(sample(t.toDouble(), media = media, tc = PlayerTimeControl.WAITING)) != WatchdogAction.NONE) {
                firedAt = t.toDouble()
                break
            }
        }
        assertEquals(32.0, firedAt) // 12 fresh seconds after t=20, not 8+4
    }

    // Class 2 — flapping / slow crawl

    @Test
    fun `flapping escalates within two windows`() {
        // 1s play / 15s wait cycles — the class the old flat 20s timer never
        // caught. Waiting is pushed out of reach to isolate the window class.
        val config = PlaybackWatchdog.Config(waitingSeconds = Double.POSITIVE_INFINITY)
        val dog = PlaybackWatchdog(config)
        var media = 0.0
        val fired = mutableListOf<Pair<Double, WatchdogAction>>()
        for (t in 0..120) {
            val playing = t % 16 == 0
            if (playing) media += 1
            val action = dog.ingest(
                sample(t.toDouble(), media = media, tc = if (playing) PlayerTimeControl.PLAYING else PlayerTimeControl.WAITING)
            )
            if (action != WatchdogAction.NONE) {
                fired.add(t.toDouble() to action)
                dog.noteInterventionExecuted(action, at = t.toDouble())
            }
        }
        assertEquals("needs one full window of evidence, no sooner", 60.0, fired.first().first, 0.0)
        assertEquals(
            listOf(
                WatchdogAction.NUDGE, WatchdogAction.FLUSH_SEEK,
                WatchdogAction.FRESH_RESOLVE, WatchdogAction.SURFACE_PANEL,
            ),
            fired.map { it.second },
        )
        assertTrue("full ladder within ~2 windows", (fired.lastOrNull()?.first ?: Double.POSITIVE_INFINITY) <= 120.0)
    }

    @Test
    fun `flapping with defaults is caught early by waiting budget`() {
        // Same flap pattern under the default config: the waiting budget
        // (which the flapping never drains) catches it long before the window.
        val dog = PlaybackWatchdog()
        var media = 0.0
        var firedAt: Double? = null
        for (t in 0..30) {
            val playing = t % 16 == 0
            if (playing) media += 1
            val action = dog.ingest(
                sample(t.toDouble(), media = media, tc = if (playing) PlayerTimeControl.PLAYING else PlayerTimeControl.WAITING)
            )
            if (action != WatchdogAction.NONE) {
                firedAt = t.toDouble()
                break
            }
        }
        assertEquals(12.0, firedAt)
    }

    @Test
    fun `slow crawl evades frozen but not flapping`() {
        // Media advancing at 0.05× real time: too fast for the frozen class
        // (≥ epsilon per couple of seconds), never WAITING — only the
        // rolling-window progress floor sees it.
        val dog = PlaybackWatchdog()
        for (t in 0..59) {
            assertEquals("t=$t", WatchdogAction.NONE, dog.ingest(sample(t.toDouble(), media = t * 0.05)))
        }
        assertEquals(WatchdogAction.NUDGE, dog.ingest(sample(60.0, media = 3.0)))
    }

    // Suppression — seeks and user pauses

    @Test
    fun `inSeek holds fire and accrues no evidence`() {
        val dog = PlaybackWatchdog()
        for (t in 0..20) {
            assertEquals("t=$t", WatchdogAction.NONE, dog.ingest(sample(t.toDouble(), media = 100.0, inSeek = true)))
        }
        // Seek ends; the frozen timer starts fresh from here (media positions
        // spanning a seek are not comparable evidence).
        for (t in 21..26) {
            assertEquals("t=$t", WatchdogAction.NONE, dog.ingest(sample(t.toDouble(), media = 100.0)))
        }
        assertEquals(WatchdogAction.NUDGE, dog.ingest(sample(27.0, media = 100.0)))
    }

    @Test
    fun `stall evidence survives a user pause`() {
        val dog = PlaybackWatchdog()
        // 8s of starvation…
        for (t in 0..8) {
            assertEquals(WatchdogAction.NONE, dog.ingest(sample(t.toDouble(), media = 50.0, tc = PlayerTimeControl.WAITING)))
        }
        // …then the user pauses for 30s: hold fire, accumulate nothing.
        for (t in 9..38) {
            assertEquals(
                "t=$t", WatchdogAction.NONE,
                dog.ingest(sample(t.toDouble(), media = 50.0, tc = PlayerTimeControl.PAUSED, wantsPlay = false)),
            )
        }
        // On resume the stall continues: only ~4 more seconds needed, because
        // the pre-pause evidence was kept (window prunes by eligible time).
        for (t in 39..41) {
            assertEquals(
                "t=$t", WatchdogAction.NONE,
                dog.ingest(sample(t.toDouble(), media = 50.0, tc = PlayerTimeControl.WAITING)),
            )
        }
        assertEquals(WatchdogAction.NUDGE, dog.ingest(sample(42.0, media = 50.0, tc = PlayerTimeControl.WAITING)))
    }

    // Class 4 — initial load

    @Test
    fun `initial load timeout emits freshResolve directly`() {
        val dog = PlaybackWatchdog()
        dog.noteItemCreated(at = 0.0)
        for (t in 0..17) {
            assertEquals(
                "t=$t", WatchdogAction.NONE,
                dog.ingest(sample(t.toDouble(), media = 0.0, tc = PlayerTimeControl.WAITING, ready = false)),
            )
        }
        // Straight to freshResolve — a nudge cannot help an item that never
        // became ready.
        assertEquals(
            WatchdogAction.FRESH_RESOLVE,
            dog.ingest(sample(18.0, media = 0.0, tc = PlayerTimeControl.WAITING, ready = false)),
        )
        dog.noteInterventionExecuted(WatchdogAction.FRESH_RESOLVE, at = 18.0)
        // The fresh resolve creates a new item; if that one times out too,
        // the ladder has climbed past freshResolve — surface the panel.
        dog.noteItemCreated(at = 18.0)
        for (t in 19..35) {
            assertEquals(
                "t=$t", WatchdogAction.NONE,
                dog.ingest(sample(t.toDouble(), media = 0.0, tc = PlayerTimeControl.WAITING, ready = false)),
            )
        }
        assertEquals(
            WatchdogAction.SURFACE_PANEL,
            dog.ingest(sample(36.0, media = 0.0, tc = PlayerTimeControl.WAITING, ready = false)),
        )
    }

    @Test
    fun `initial load disarms when item becomes ready`() {
        val dog = PlaybackWatchdog()
        dog.noteItemCreated(at = 0.0)
        var media = 0.0
        for (t in 0..10) {
            assertEquals(
                WatchdogAction.NONE,
                dog.ingest(sample(t.toDouble(), media = 0.0, tc = PlayerTimeControl.WAITING, ready = false)),
            )
        }
        for (t in 11..40) {
            media += 1
            assertEquals(
                "t=$t", WatchdogAction.NONE,
                dog.ingest(sample(t.toDouble(), media = media, tc = PlayerTimeControl.PLAYING, ready = true)),
            )
        }
    }

    // Recovery and terminal states

    @Test
    fun `recovery resets ladder to bottom`() {
        val dog = PlaybackWatchdog()
        var media = 100.0
        val fired = mutableListOf<WatchdogAction>()
        // Climb two rungs on a frozen stall…
        for (t in 0..13) {
            val action = dog.ingest(sample(t.toDouble(), media = media))
            if (action != WatchdogAction.NONE) {
                fired.add(action)
                dog.noteInterventionExecuted(action, at = t.toDouble())
            }
        }
        assertEquals(listOf(WatchdogAction.NUDGE, WatchdogAction.FLUSH_SEEK), fired)
        // …then recover with 12s of genuine playback…
        for (t in 14..25) {
            media += 1
            assertEquals(WatchdogAction.NONE, dog.ingest(sample(t.toDouble(), media = media)))
        }
        // …and a new stall starts back at the bottom rung.
        for (t in 26..30) {
            assertEquals("t=$t", WatchdogAction.NONE, dog.ingest(sample(t.toDouble(), media = media)))
        }
        assertEquals(WatchdogAction.NUDGE, dog.ingest(sample(31.0, media = media)))
    }

    @Test
    fun `surfacePanel is terminal until reset`() {
        val dog = PlaybackWatchdog()
        for (t in 0..27) {
            val action = dog.ingest(sample(t.toDouble(), media = 100.0))
            if (action != WatchdogAction.NONE) dog.noteInterventionExecuted(action, at = t.toDouble())
        }
        // The panel is up (executed at t=27). The stall persists — silence.
        for (t in 28..60) {
            assertEquals("t=$t", WatchdogAction.NONE, dog.ingest(sample(t.toDouble(), media = 100.0)))
        }
        dog.reset()
        // A fresh item stalls again: back to the bottom of the ladder.
        for (t in 61..66) {
            assertEquals("t=$t", WatchdogAction.NONE, dog.ingest(sample(t.toDouble(), media = 100.0)))
        }
        assertEquals(WatchdogAction.NUDGE, dog.ingest(sample(67.0, media = 100.0)))
    }

    @Test
    fun `reset clears accumulated evidence`() {
        val dog = PlaybackWatchdog()
        for (t in 0..11) dog.ingest(sample(t.toDouble(), media = 50.0, tc = PlayerTimeControl.WAITING))
        dog.reset()
        // The 11s of pre-reset starvation are gone: full budget required.
        for (t in 12..23) {
            assertEquals(
                "t=$t", WatchdogAction.NONE,
                dog.ingest(sample(t.toDouble(), media = 50.0, tc = PlayerTimeControl.WAITING)),
            )
        }
        assertEquals(WatchdogAction.NUDGE, dog.ingest(sample(24.0, media = 50.0, tc = PlayerTimeControl.WAITING)))
    }
}
