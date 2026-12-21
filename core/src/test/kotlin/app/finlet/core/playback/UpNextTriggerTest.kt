package app.finlet.core.playback

import app.finlet.core.jellyfin.MediaSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the Up Next half of `FinletTVPlayerBehaviourTests`, plus the crossing rule. */
class UpNextTriggerTest {

    private fun segment(type: MediaSegment.SegmentType, start: Double, end: Double) = MediaSegment(
        id = "${type.wire}-$start",
        type = type,
        startTicks = (start * 10_000_000).toLong(),
        endTicks = (end * 10_000_000).toLong(),
    )

    private fun chapter(index: Int, name: String, start: Double) = ChapterMarker(index, name, start)

    @Test fun outroSegmentWins() {
        val trigger = UpNextTrigger.trigger(
            duration = 1320.0,
            segments = listOf(
                segment(MediaSegment.SegmentType.INTRO, 30.0, 90.0),
                segment(MediaSegment.SegmentType.OUTRO, 1270.0, 1318.0),
            ),
            chapters = listOf(chapter(0, "End Credits", 1250.0)),
        )
        assertEquals(UpNextTrigger.Trigger(1270.0, UpNextTrigger.Source.OUTRO_SEGMENT), trigger)
    }

    @Test fun creditsChapterWhenNoOutro() {
        val trigger = UpNextTrigger.trigger(
            duration = 1320.0,
            segments = listOf(segment(MediaSegment.SegmentType.INTRO, 30.0, 90.0)),
            chapters = listOf(chapter(0, "Chapter 1", 0.0), chapter(1, "End Credits", 1265.0)),
        )
        assertEquals(UpNextTrigger.Trigger(1265.0, UpNextTrigger.Source.CREDITS_CHAPTER), trigger)
    }

    @Test fun genericChaptersFallBackToTime() {
        val trigger = UpNextTrigger.trigger(1320.0, emptyList(), listOf(chapter(0, "Chapter 12", 1200.0)))
        assertEquals(UpNextTrigger.Trigger(1290.0, UpNextTrigger.Source.TIME_BEFORE_END), trigger)
    }

    @Test fun earlyMarkersAreIgnored() {
        val trigger = UpNextTrigger.trigger(
            duration = 1320.0,
            segments = listOf(segment(MediaSegment.SegmentType.OUTRO, 100.0, 160.0)),
            chapters = listOf(chapter(0, "Credits", 200.0)),
        )
        assertEquals(UpNextTrigger.Source.TIME_BEFORE_END, trigger?.source)
    }

    @Test fun tooShortOutroIsIgnored() {
        val trigger = UpNextTrigger.trigger(
            1320.0, listOf(segment(MediaSegment.SegmentType.OUTRO, 1300.0, 1301.0)), emptyList(),
        )
        assertEquals(UpNextTrigger.Source.TIME_BEFORE_END, trigger?.source)
    }

    @Test fun fallbackLeadGrowsWithRuntimeAndIsCapped() {
        assertEquals(2646.0, UpNextTrigger.trigger(2700.0, emptyList(), emptyList())!!.seconds, 1e-9)
        assertEquals(7110.0, UpNextTrigger.trigger(7200.0, emptyList(), emptyList())!!.seconds, 1e-9)
    }

    @Test fun shortOrUnknownDurationHasNoTrigger() {
        assertNull(UpNextTrigger.trigger(0.0, emptyList(), emptyList()))
        assertNull(UpNextTrigger.trigger(45.0, emptyList(), emptyList()))
        assertNull(UpNextTrigger.trigger(Double.NaN, emptyList(), emptyList()))
    }

    @Test fun creditsChapterNames() {
        for (name in listOf("Credits", "End Credits", "closing credits", "Outro", "End Titles")) {
            assertTrue(name, UpNextTrigger.isCreditsChapter(name))
        }
        for (name in listOf("Chapter 3", "Intro", "Finale", "Opening")) {
            assertFalse(name, UpNextTrigger.isCreditsChapter(name))
        }
    }

    // Crossing

    private val trigger = UpNextTrigger.Trigger(1290.0, UpNextTrigger.Source.TIME_BEFORE_END)

    private fun EarlyUpNext.at(position: Double, canRaise: Boolean = true) =
        shouldRaise(position, 1320.0, trigger, canRaise)

    @Test fun firesOnceWhenThePlayheadCrosses() {
        val early = EarlyUpNext()
        assertFalse(early.at(1288.0))
        assertTrue(early.at(1290.0))
        assertFalse(early.at(1291.0))
    }

    @Test fun scrubbingIntoTheCreditsFires() {
        val early = EarlyUpNext()
        early.at(200.0)
        assertTrue(early.at(1300.0))
    }

    @Test fun resumingInsideTheCreditsDoesNotFire() {
        val early = EarlyUpNext()
        assertFalse(early.at(1300.0))
        assertFalse(early.at(1301.0))
    }

    @Test fun seekingBackReArms() {
        val early = EarlyUpNext()
        early.at(1289.0)
        assertTrue(early.at(1290.0))
        early.at(1100.0)
        assertTrue(early.at(1290.5))
    }

    @Test fun aBlockedCrossingIsLostAndTheLastSecondsNeverFire() {
        val early = EarlyUpNext()
        early.at(1289.0)
        assertFalse(early.at(1290.0, canRaise = false))
        assertFalse(early.at(1291.0))
        val late = EarlyUpNext()
        late.at(1200.0)
        assertFalse(late.at(1319.0))
    }

    @Test fun noTriggerNeverFires() {
        val early = EarlyUpNext()
        early.shouldRaise(10.0, 30.0, null, true)
        assertFalse(early.shouldRaise(29.0, 30.0, null, true))
    }
}
