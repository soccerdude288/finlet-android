package app.finlet.core.playback

import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.MediaSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSegmentsLogicTest {

    private fun segment(
        id: String = "seg-1",
        type: MediaSegment.SegmentType = MediaSegment.SegmentType.INTRO,
        start: Double,
        end: Double,
    ): MediaSegment = MediaSegment(
        id = id,
        type = type,
        startTicks = JellyfinTicks.ticks(start),
        endTicks = JellyfinTicks.ticks(end),
    )

    // MARK: Active-segment lookup as the position moves

    @Test
    fun activeSegmentLookup() {
        val segments = listOf(
            segment(id = "intro", type = MediaSegment.SegmentType.INTRO, start = 5.0, end = 35.0),
            segment(id = "credits", type = MediaSegment.SegmentType.OUTRO, start = 600.0, end = 660.0),
        )

        // Before the intro.
        assertNull(MediaSegments.activeSegment(at = 0.0, segments = segments))
        assertEquals("intro", MediaSegments.activeSegment(at = 5.0, segments = segments)?.id)
        assertEquals("intro", MediaSegments.activeSegment(at = 20.0, segments = segments)?.id)
        // Nearly over — not worth showing the pill.
        assertNull(MediaSegments.activeSegment(at = 34.9, segments = segments))
        // Past the intro.
        assertNull(MediaSegments.activeSegment(at = 35.0, segments = segments))
        // Mid-episode.
        assertNull(MediaSegments.activeSegment(at = 300.0, segments = segments))
        assertEquals("credits", MediaSegments.activeSegment(at = 610.0, segments = segments)?.id)
        assertNull(MediaSegments.activeSegment(at = 660.0, segments = segments))
    }

    @Test
    fun tinySegmentsAreIgnored() {
        val blip = listOf(segment(start = 10.0, end = 12.0))
        assertNull(MediaSegments.activeSegment(at = 11.0, segments = blip))
    }

    @Test
    fun unknownTypeSegmentsAreNotSkippable() {
        val segments = listOf(
            segment(type = MediaSegment.SegmentType.UNKNOWN, start = 0.0, end = 60.0)
        )
        assertNull(MediaSegments.activeSegment(at = 30.0, segments = segments))
    }

    @Test
    fun recapPreviewCommercialActLikeIntros() {
        for (type in listOf(
            MediaSegment.SegmentType.RECAP,
            MediaSegment.SegmentType.PREVIEW,
            MediaSegment.SegmentType.COMMERCIAL,
        )) {
            assertEquals("$type", MediaSegments.SkipKind.INTRO, MediaSegments.skipKind(type))
        }
        assertEquals(
            MediaSegments.SkipKind.INTRO,
            MediaSegments.skipKind(MediaSegment.SegmentType.INTRO),
        )
        assertEquals(
            MediaSegments.SkipKind.CREDITS,
            MediaSegments.skipKind(MediaSegment.SegmentType.OUTRO),
        )
        assertNull(MediaSegments.skipKind(MediaSegment.SegmentType.UNKNOWN))
    }

    // MARK: Auto-skip decision

    @Test
    fun autoSkipOnlyWhenEnabledOnlyIntrosOnlyOnce() {
        val intro = segment(id = "i", type = MediaSegment.SegmentType.INTRO, start = 0.0, end = 30.0)
        val credits = segment(id = "o", type = MediaSegment.SegmentType.OUTRO, start = 600.0, end = 660.0)

        assertTrue(
            MediaSegments.shouldAutoSkip(intro, autoSkipEnabled = true, alreadySkipped = emptySet())
        )
        // Setting off → show the button instead.
        assertFalse(
            MediaSegments.shouldAutoSkip(intro, autoSkipEnabled = false, alreadySkipped = emptySet())
        )
        // Seeking back into a skipped intro must not bounce the user out again.
        assertFalse(
            MediaSegments.shouldAutoSkip(intro, autoSkipEnabled = true, alreadySkipped = setOf("i"))
        )
        // Credits are never auto-skipped — Up Next owns that flow.
        assertFalse(
            MediaSegments.shouldAutoSkip(credits, autoSkipEnabled = true, alreadySkipped = emptySet())
        )
    }
}
