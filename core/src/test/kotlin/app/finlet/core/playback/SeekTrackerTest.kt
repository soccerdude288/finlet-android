package app.finlet.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeekTrackerTest {
    @Test fun aSeekLastsUntilThePlayerIsReady() {
        val tracker = SeekTracker()
        assertFalse(tracker.inSeek(0.0))
        tracker.seekIssued(0.0, playerIdle = false)
        assertTrue(tracker.inSeek(1.0))
        tracker.playerReady()
        assertFalse(tracker.inSeek(1.0))
    }

    /** The frozen player of the Sony audit: a seek after an error stuck for ever. */
    @Test fun aSeekIntoAFailedPlayerIsNotASeekInFlight() {
        val tracker = SeekTracker()
        tracker.seekIssued(0.0, playerIdle = false)
        tracker.playerFailed()
        assertFalse(tracker.inSeek(1.0))
        tracker.seekIssued(2.0, playerIdle = true)
        assertFalse(tracker.inSeek(2.0))
    }

    @Test fun aSeekThatNeverLandsTimesOut() {
        val tracker = SeekTracker()
        tracker.seekIssued(0.0, playerIdle = false)
        assertTrue(tracker.inSeek(9.9))
        assertFalse(tracker.inSeek(10.0))
    }

    @Test fun endsAt() {
        assertEquals(61_000L, TimeText.endsAtMillis(1_000, 60.0, 1.0))
        assertEquals(41_000L, TimeText.endsAtMillis(1_000, 60.0, 1.5))
        assertNull(TimeText.endsAtMillis(1_000, 0.0, 1.0))
        assertNull(TimeText.endsAtMillis(1_000, Double.NaN, 1.0))
    }
}
