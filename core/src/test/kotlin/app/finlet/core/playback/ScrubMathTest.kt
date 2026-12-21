package app.finlet.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Scrubbing math (Phase 6a.2 — better scrubbing)
// Touch fine-scrub rates + chapter snapping, and the TV acceleration ladder
// + long-press chapter jumps. All pure.

class ScrubMathTest {

    private val chapters = listOf(
        ChapterMarker(index = 0, name = "Opening", startSeconds = 0.0),
        ChapterMarker(index = 1, name = "The Cave", startSeconds = 300.0),
        ChapterMarker(index = 2, name = "The Storm", startSeconds = 900.0),
        ChapterMarker(index = 3, name = "Home Again", startSeconds = 1500.0),
    )

    // MARK: Fine-scrub rate

    @Test
    fun fineScrubRateTable() {
        assertEquals(1.0, ScrubMath.fineScrubRate(-120.0), 0.0) // above the track
        assertEquals(1.0, ScrubMath.fineScrubRate(0.0), 0.0)
        assertEquals(1.0, ScrubMath.fineScrubRate(40.0), 0.0) // boundary stays full
        assertEquals(0.5, ScrubMath.fineScrubRate(41.0), 0.0)
        assertEquals(0.5, ScrubMath.fineScrubRate(80.0), 0.0)
        assertEquals(0.25, ScrubMath.fineScrubRate(81.0), 0.0)
        assertEquals(0.25, ScrubMath.fineScrubRate(500.0), 0.0)
    }

    // MARK: Fine-scrub mode latch

    @Test
    fun fineScrubNeverLatchesWhileAboveTheLine() {
        var latched = false
        for (offset in listOf(-120.0, 0.0, 20.0, 40.0)) {
            val sample = ScrubMath.fineScrubSample(offset, alreadyLatched = latched)
            latched = sample.latched
            assertEquals(1.0, sample.rate, 0.0)
        }
        assertFalse(latched)
    }

    @Test
    fun fineScrubLatchesOnFirstFineSampleAndStaysLatched() {
        // Dip into fine territory…
        val fine = ScrubMath.fineScrubSample(60.0, alreadyLatched = false)
        assertEquals(0.5, fine.rate, 0.0)
        assertTrue(fine.latched)
        // …then return above the 40pt line: the LATCH persists (the drag
        // stays relative — no thumb teleport), only the SPEED goes back
        // to full.
        val back = ScrubMath.fineScrubSample(0.0, alreadyLatched = fine.latched)
        assertEquals(1.0, back.rate, 0.0)
        assertTrue(back.latched)
    }

    @Test
    fun fineScrubLatchedRateStillFollowsTheOffsetTable() {
        val quarter = ScrubMath.fineScrubSample(90.0, alreadyLatched = true)
        assertEquals(0.25, quarter.rate, 0.0)
        assertTrue(quarter.latched)
        val half = ScrubMath.fineScrubSample(50.0, alreadyLatched = true)
        assertEquals(0.5, half.rate, 0.0)
        assertTrue(half.latched)
    }

    // MARK: Chapter-tick snapping

    @Test
    fun snapsWithinTolerance() {
        // 1800s across 600pt → 3 s/pt; 4pt tolerance = 12s.
        val snapped = ScrubMath.snappedSeconds(
            proposed = 310.0, duration = 1800.0, trackWidth = 600.0, chapters = chapters,
        )
        assertEquals(300.0, snapped, 0.0)
    }

    @Test
    fun doesNotSnapOutsideTolerance() {
        val snapped = ScrubMath.snappedSeconds(
            proposed = 330.0, duration = 1800.0, trackWidth = 600.0, chapters = chapters,
        )
        assertEquals(330.0, snapped, 0.0)
    }

    @Test
    fun snapNoChaptersPassesThrough() {
        assertEquals(
            123.0,
            ScrubMath.snappedSeconds(
                proposed = 123.0, duration = 1800.0, trackWidth = 600.0, chapters = emptyList(),
            ),
            0.0,
        )
    }

    @Test
    fun snapDegenerateTrackPassesThrough() {
        assertEquals(
            123.0,
            ScrubMath.snappedSeconds(
                proposed = 123.0, duration = 0.0, trackWidth = 600.0, chapters = chapters,
            ),
            0.0,
        )
        assertEquals(
            123.0,
            ScrubMath.snappedSeconds(
                proposed = 123.0, duration = 1800.0, trackWidth = 0.0, chapters = chapters,
            ),
            0.0,
        )
    }

    @Test
    fun snapPicksTheNearestTick() {
        // 895 is 5s from 900 and 595s from 300 — snaps to 900 (12s window).
        val snapped = ScrubMath.snappedSeconds(
            proposed = 895.0, duration = 1800.0, trackWidth = 600.0, chapters = chapters,
        )
        assertEquals(900.0, snapped, 0.0)
    }

    // MARK: TV acceleration ladder

    @Test
    fun tvScrubStepLadder() {
        // 6 presses per tier: 10 → 60 → 120 → 300, then holds.
        assertEquals(10.0, ScrubMath.tvScrubStep(0), 0.0)
        assertEquals(10.0, ScrubMath.tvScrubStep(5), 0.0)
        assertEquals(60.0, ScrubMath.tvScrubStep(6), 0.0)
        assertEquals(60.0, ScrubMath.tvScrubStep(11), 0.0)
        assertEquals(120.0, ScrubMath.tvScrubStep(12), 0.0)
        assertEquals(120.0, ScrubMath.tvScrubStep(17), 0.0)
        assertEquals(300.0, ScrubMath.tvScrubStep(18), 0.0)
        assertEquals(300.0, ScrubMath.tvScrubStep(500), 0.0)
        // Defensive: a negative count clamps to the first rung.
        assertEquals(10.0, ScrubMath.tvScrubStep(-3), 0.0)
    }

    @Test
    fun tvLadderResetRules() {
        // Continues: same direction, rapid.
        assertTrue(ScrubMath.tvLadderContinues(sameDirection = true, secondsSinceLastPress = 0.3))
        assertTrue(ScrubMath.tvLadderContinues(sameDirection = true, secondsSinceLastPress = 1.0))
        // Resets: pause > 1s.
        assertFalse(ScrubMath.tvLadderContinues(sameDirection = true, secondsSinceLastPress = 1.1))
        // Resets: direction change, no matter how fast.
        assertFalse(ScrubMath.tvLadderContinues(sameDirection = false, secondsSinceLastPress = 0.1))
    }

    // MARK: Long-press chapter jump

    @Test
    fun jumpForwardLandsOnNextChapter() {
        val target = ScrubMath.chapterJumpTarget(
            from = 350.0, direction = 1, chapters = chapters, duration = 1800.0,
        )
        assertEquals(900.0, target, 0.0)
    }

    @Test
    fun jumpBackLandsOnPreviousChapter() {
        val target = ScrubMath.chapterJumpTarget(
            from = 950.0, direction = -1, chapters = chapters, duration = 1800.0,
        )
        // 900 is outside the 2s grace (950 - 2 > 900) → 900.
        assertEquals(900.0, target, 0.0)
    }

    @Test
    fun jumpBackJustAfterBoundaryGoesToTheChapterBefore() {
        // 1s past "The Storm": the grace window skips 900 → "The Cave".
        val target = ScrubMath.chapterJumpTarget(
            from = 901.0, direction = -1, chapters = chapters, duration = 1800.0,
        )
        assertEquals(300.0, target, 0.0)
    }

    @Test
    fun jumpWithNoChaptersFallsBackToFiveMinutes() {
        assertEquals(
            900.0,
            ScrubMath.chapterJumpTarget(
                from = 600.0, direction = 1, chapters = emptyList(), duration = 1800.0,
            ),
            0.0,
        )
        assertEquals(
            300.0,
            ScrubMath.chapterJumpTarget(
                from = 600.0, direction = -1, chapters = emptyList(), duration = 1800.0,
            ),
            0.0,
        )
    }

    @Test
    fun jumpFallbackClampsToTimeline() {
        // Forward near the end clamps to duration − 1.
        assertEquals(
            1799.0,
            ScrubMath.chapterJumpTarget(
                from = 1700.0, direction = 1, chapters = emptyList(), duration = 1800.0,
            ),
            0.0,
        )
        // Backward near the start floors at 0.
        assertEquals(
            0.0,
            ScrubMath.chapterJumpTarget(
                from = 100.0, direction = -1, chapters = emptyList(), duration = 1800.0,
            ),
            0.0,
        )
    }

    @Test
    fun jumpForwardPastLastChapterUsesFallback() {
        val target = ScrubMath.chapterJumpTarget(
            from = 1600.0, direction = 1, chapters = chapters, duration = 1800.0,
        )
        assertEquals(1799.0, target, 0.0) // 1600 + 300 clamped to duration − 1
    }
}
