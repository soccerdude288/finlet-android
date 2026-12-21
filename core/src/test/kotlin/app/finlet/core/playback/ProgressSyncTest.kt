package app.finlet.core.playback

import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of MovieTimeTests/PlaybackCorrectnessTests resume-merge cases plus
 * the pending-progress queue order rule Phase 9 pins.
 */
class ProgressSyncTest {

    private val older: Instant = Instant.ofEpochSecond(1_000)
    private val newer: Instant = Instant.ofEpochSecond(2_000)

    @Test
    fun mergeNewerServerWins() {
        val local = ResumeState.of(100.0, 1_000.0, older)
        val merged = ProgressSync.mergedResume(
            local = local,
            serverPositionSeconds = 400.0,
            serverDurationSeconds = 1_000.0,
            serverLastPlayed = newer,
        )
        assertEquals(400.0, merged!!.positionSeconds, 0.0)
        assertEquals(newer, merged.updatedAt)
    }

    @Test
    fun mergeNewerLocalWins() {
        val local = ResumeState.of(700.0, 1_000.0, newer)
        val merged = ProgressSync.mergedResume(
            local = local,
            serverPositionSeconds = 400.0,
            serverDurationSeconds = 1_000.0,
            serverLastPlayed = older,
        )
        assertEquals(700.0, merged!!.positionSeconds, 0.0)
    }

    @Test
    fun mergeMissingLocalTakesServer() {
        val merged = ProgressSync.mergedResume(
            local = null,
            serverPositionSeconds = 250.0,
            serverDurationSeconds = 900.0,
            serverLastPlayed = newer,
        )
        assertEquals(250.0, merged!!.positionSeconds, 0.0)
        assertEquals(900.0, merged.durationSeconds, 0.0)
    }

    @Test
    fun mergeMissingServerKeepsLocal() {
        val local = ResumeState.of(300.0, 1_000.0, older)
        val merged = ProgressSync.mergedResume(
            local = local,
            serverPositionSeconds = null,
            serverDurationSeconds = null,
            serverLastPlayed = null,
        )
        assertEquals(300.0, merged!!.positionSeconds, 0.0)
    }

    @Test
    fun mergeServerWithoutDateCannotBeatLocal() {
        val local = ResumeState.of(300.0, 1_000.0, older)
        val merged = ProgressSync.mergedResume(
            local = local,
            serverPositionSeconds = 900.0,
            serverDurationSeconds = 1_000.0,
            serverLastPlayed = null,
        )
        assertEquals(300.0, merged!!.positionSeconds, 0.0)
    }

    @Test
    fun mergeNewerServerWithNoPositionClearsLocal() {
        val local = ResumeState.of(300.0, 1_000.0, older)
        val merged = ProgressSync.mergedResume(
            local = local,
            serverPositionSeconds = 0.0,
            serverDurationSeconds = 1_000.0,
            serverLastPlayed = newer,
        )
        assertNull(merged)
    }

    @Test
    fun mergeNothingOnEitherSideIsNull() {
        assertNull(
            ProgressSync.mergedResume(
                local = null,
                serverPositionSeconds = null,
                serverDurationSeconds = null,
                serverLastPlayed = null,
            )
        )
    }

    @Test
    fun mergeSkipsServerEntryWithUnknownDuration() {
        assertNull(
            ProgressSync.mergedResume(
                local = null,
                serverPositionSeconds = 250.0,
                serverDurationSeconds = null,
                serverLastPlayed = newer,
            )
        )
        val local = ResumeState.of(300.0, 1_000.0, older)
        val backfilled = ProgressSync.mergedResume(
            local = local,
            serverPositionSeconds = 400.0,
            serverDurationSeconds = null,
            serverLastPlayed = newer,
        )
        assertEquals(400.0, backfilled!!.positionSeconds, 0.0)
        assertEquals(1_000.0, backfilled.durationSeconds, 0.0)

        val durationless = ResumeState.of(300.0, 0.0, older)
        val kept = ProgressSync.mergedResume(
            local = durationless,
            serverPositionSeconds = 400.0,
            serverDurationSeconds = null,
            serverLastPlayed = newer,
        )
        assertEquals(300.0, kept!!.positionSeconds, 0.0)
    }

    @Test
    fun mergeToleratesSmallClockSkew() {
        val base = Instant.ofEpochSecond(10_000)
        val local = ResumeState.of(300.0, 1_000.0, base)
        val withinSkew = ProgressSync.mergedResume(
            local = local,
            serverPositionSeconds = 700.0,
            serverDurationSeconds = 1_000.0,
            serverLastPlayed = base.plusSeconds(1),
        )
        assertEquals(300.0, withinSkew!!.positionSeconds, 0.0)

        val pastSkew = ProgressSync.mergedResume(
            local = local,
            serverPositionSeconds = 700.0,
            serverDurationSeconds = 1_000.0,
            serverLastPlayed = base.plusSeconds(3),
        )
        assertEquals(700.0, pastSkew!!.positionSeconds, 0.0)

        assertEquals(
            Duration.ofSeconds(2),
            ProgressSync.SERVER_RESUME_CLOCK_SKEW_TOLERANCE,
        )
    }

    @Test
    fun enqueueLastWriteWinsAndFlushOrderFollowsUpdates() {
        var pending = emptyMap<String, ResumeState>()
        pending = ProgressSync.enqueue(
            pending, "a", ResumeState.of(10.0, 100.0, older),
        )
        pending = ProgressSync.enqueue(
            pending, "b", ResumeState.of(20.0, 100.0, older),
        )
        pending = ProgressSync.enqueue(
            pending, "a", ResumeState.of(50.0, 100.0, newer),
        )

        val drained = ProgressSync.drain(pending)
        assertEquals(listOf("b", "a"), drained.map { it.first })
        assertEquals(50.0, drained.last().second.positionSeconds, 0.0)
        assertTrue(drained.last().second.fraction < 0.95)
    }

    @Test
    fun finishedFractionIsAtLeastNinetyFivePercent() {
        val finished = ResumeState.of(950.0, 1_000.0)
        assertEquals(0.95, finished.fraction, 0.0)
        val short = ResumeState.of(949.0, 1_000.0)
        assertTrue(short.fraction < 0.95)
    }

    private fun reconcile(
        local: ResumeState?,
        position: Double = 0.0,
        played: Boolean = true,
        pending: Boolean = false,
        lastPlayed: String? = "2026-11-08T19:00:00Z",
        fetched: String = "2026-11-08T22:00:00Z",
    ) = ProgressSync.reconciledResume(
        local = local,
        serverPositionSeconds = position,
        serverDurationSeconds = 7200.0,
        serverLastPlayed = lastPlayed?.let(java.time.Instant::parse),
        serverPlayed = played,
        pendingSync = pending,
        fetchStartedAt = java.time.Instant.parse(fetched),
    )

    @Test
    fun aTitleTheServerFinishedNoLongerResumesFromItsCredits() {
        // Stopped at 92 % at 21:00. The server marked it played, and dates it
        // from when playback STARTED, so a plain merge keeps the local entry.
        val local = ResumeState.of(6600.0, 7200.0, java.time.Instant.parse("2026-11-08T21:00:00Z"))
        assertNull(reconcile(local))
        assertEquals("still unsent: ours is the truth", local, reconcile(local, pending = true))
        assertNull(
            "unsent, but finished elsewhere later",
            reconcile(local, pending = true, lastPlayed = "2026-11-08T21:30:00Z"),
        )
        assertEquals("a rewatch in progress", local, reconcile(local, played = false))
        assertEquals("newer than the answer", local, reconcile(local, fetched = "2026-11-08T20:59:00Z"))
        assertEquals("no date at all", null, reconcile(local, lastPlayed = null))
    }

    @Test
    fun reconcileOtherwiseFollowsTheMergeRule() {
        val local = ResumeState.of(100.0, 7200.0, java.time.Instant.parse("2026-11-08T18:00:00Z"))
        assertEquals(500.0, reconcile(local, position = 500.0, played = false)!!.positionSeconds, 0.0)
        assertEquals(500.0, reconcile(null, position = 500.0, played = false)!!.positionSeconds, 0.0)
        assertNull("unfinished elsewhere, but newer", reconcile(local, played = false))
    }

    // Review R

    @Test
    fun aFinishSurvivesStartingAgain() {
        val finished = ProgressSync.enqueue(emptyMap(), "m1", ResumeState.of(960.0, 1_000.0, older))
        val again = ProgressSync.enqueue(finished, "m1", ResumeState.of(12.0, 1_000.0, newer))
        assertTrue(again.getValue("m1").isFinished)
        assertEquals(12.0, again.getValue("m1").positionSeconds, 0.0)
        assertTrue("and once more", ProgressSync.enqueue(again, "m1", ResumeState.of(30.0, 1_000.0, newer)).getValue("m1").isFinished)
        assertEquals(false, ResumeState.of(12.0, 1_000.0).isFinished)
    }

    @Test
    fun theServerIsNewerOnlyWhenItProvesIt() {
        val local = ResumeState.of(100.0, 1_000.0, older)
        assertTrue(ProgressSync.serverIsNewer(local, 800.0, 1_000.0, newer))
        assertTrue("finished elsewhere", ProgressSync.serverIsNewer(local, 0.0, 1_000.0, newer))
        assertEquals(false, ProgressSync.serverIsNewer(local, 800.0, 1_000.0, null))
        assertEquals(false, ProgressSync.serverIsNewer(local, 800.0, 1_000.0, older.plusSeconds(1)))
        assertEquals(false, ProgressSync.serverIsNewer(ResumeState.of(100.0, 1_000.0, newer), 800.0, 1_000.0, older))
    }
}
