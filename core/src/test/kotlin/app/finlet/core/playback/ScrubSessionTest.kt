package app.finlet.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrubSessionTest {
    private val movie = 7_200.0

    private fun ScrubSession.tap(direction: Int, now: Long, position: Double = 100.0, duration: Double = movie) =
        press(direction, isRepeat = false, nowMs = now, positionSeconds = position, durationSeconds = duration)

    private fun ScrubSession.hold(now: Long) =
        press(1, isRepeat = true, nowMs = now, positionSeconds = 100.0, durationSeconds = movie)

    @Test fun pressesMoveAPendingPositionAndCommitOnce() {
        val scrub = ScrubSession()
        assertEquals(110.0, scrub.tap(1, 0)!!, 0.0)
        assertEquals(120.0, scrub.tap(1, 300)!!, 0.0)
        assertTrue(scrub.isActive)
        assertEquals(120.0, scrub.commit()!!, 0.0)
        assertFalse(scrub.isActive)
        assertNull(scrub.commit())
    }

    /** The position keeps coming from the pending one, not the playhead. */
    @Test fun laterPressesBuildOnThePendingPosition() {
        val scrub = ScrubSession()
        scrub.tap(1, 0, position = 100.0)
        assertEquals(120.0, scrub.tap(1, 100, position = 100.2)!!, 0.0)
    }

    @Test fun holdingClimbsTheLadderButNotOnEveryRepeat() {
        val scrub = ScrubSession()
        scrub.tap(1, 0)
        // 20 repeats a second for one second: far fewer steps than repeats.
        for (now in 50L..1_000L step 50) scrub.hold(now)
        // 1 tap + 6 accepted repeats: 6 × 10 s, then one 60 s step.
        assertEquals(100.0 + 60 + 60, scrub.targetSeconds!!, 0.0)
    }

    @Test fun aPauseOrADirectionChangeResetsTheLadder() {
        val scrub = ScrubSession()
        repeat(7) { scrub.tap(1, it * 100L) }
        val before = scrub.targetSeconds!!
        assertEquals(before - 10, scrub.tap(-1, 700)!!, 0.0)
        repeat(7) { scrub.tap(1, 800 + it * 100L) }
        val held = scrub.targetSeconds!!
        assertEquals(held + 10, scrub.tap(1, 5_000)!!, 0.0)
    }

    @Test fun clampsToTheTimelineAndIgnoresAnUnknownLength() {
        val scrub = ScrubSession()
        assertEquals(0.0, scrub.tap(-1, 0, position = 4.0)!!, 0.0)
        val end = ScrubSession()
        assertEquals(movie - 1, end.tap(1, 0, position = movie - 3)!!, 0.0)
        val unknown = ScrubSession()
        assertNull(unknown.tap(1, 0, duration = 0.0))
        assertFalse(unknown.isActive)
    }

    @Test fun shortEpisodesNeverTakeAFiveMinuteStep() {
        val scrub = ScrubSession()
        repeat(20) { scrub.tap(1, it * 100L, position = 0.0, duration = 420.0) }
        assertEquals(21.0, ScrubSession.maxStep(420.0), 1e-9)
        assertTrue(scrub.targetSeconds!! < 420.0)
        assertEquals(6 * 10 + 14 * 21.0, scrub.targetSeconds!!, 1e-6)
    }

    @Test fun cancelDropsThePendingPosition() {
        val scrub = ScrubSession()
        scrub.tap(1, 0)
        scrub.cancel()
        assertFalse(scrub.isActive)
        assertNull(scrub.commit())
    }
}
