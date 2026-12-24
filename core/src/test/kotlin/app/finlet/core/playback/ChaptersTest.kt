package app.finlet.core.playback

import app.finlet.core.jellyfin.ChapterInfo
import app.finlet.core.jellyfin.JellyfinTicks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChaptersTest {

    // MARK: Markers

    @Test
    fun markersSortAndNameFallback() {
        val markers = Chapters.markers(
            listOf(
                ChapterInfo(name = "Late", startPositionTicks = JellyfinTicks.ticks(100.0)),
                ChapterInfo(name = null, startPositionTicks = 0),
                ChapterInfo(name = "", startPositionTicks = JellyfinTicks.ticks(50.0)),
            )
        )
        assertEquals(listOf(0.0, 50.0, 100.0), markers.map { it.startSeconds })
        // Fallback names number by chronological position, not dto order.
        assertEquals(listOf("Chapter 1", "Chapter 2", "Late"), markers.map { it.name })
    }

    @Test
    fun blankNamesFallBackToo() {
        val markers = Chapters.markers(
            listOf(
                ChapterInfo(name = " ", startPositionTicks = 0),
                ChapterInfo(name = "Two", startPositionTicks = JellyfinTicks.ticks(50.0)),
            )
        )
        assertEquals(listOf("Chapter 1", "Two"), markers.map { it.name })
    }

    @Test
    fun noOrSingleChapterYieldsNoMarkers() {
        assertEquals(emptyList<ChapterMarker>(), Chapters.markers(null))
        assertEquals(emptyList<ChapterMarker>(), Chapters.markers(emptyList()))
        // A single chapter at 0:00 marks nothing.
        assertEquals(
            emptyList<ChapterMarker>(),
            Chapters.markers(listOf(ChapterInfo(name = "All of it", startPositionTicks = 0))),
        )
    }

    // MARK: Scrubber ticks

    @Test
    fun tickMarkersSkipTrackEdges() {
        val markers = Chapters.markers(
            listOf(
                ChapterInfo(name = "Opening", startPositionTicks = 0),
                ChapterInfo(name = "Middle", startPositionTicks = JellyfinTicks.ticks(60.0)),
                ChapterInfo(name = "At the end", startPositionTicks = JellyfinTicks.ticks(120.0)),
            )
        )
        // Starts in the first second and at/past the end get no tick.
        assertEquals(listOf("Middle"), Chapters.tickMarkers(markers, duration = 120.0).map { it.name })
        // Unknown duration draws nothing.
        assertEquals(emptyList<ChapterMarker>(), Chapters.tickMarkers(markers, duration = 0.0))
        assertEquals(
            listOf("Middle", "At the end"),
            Chapters.tickMarkers(markers, duration = 121.0).map { it.name },
        )
    }

    // MARK: Nearest-chapter lookup

    @Test
    fun currentChapterAtPosition() {
        val markers = Chapters.markers(
            listOf(
                ChapterInfo(name = "One", startPositionTicks = 0),
                ChapterInfo(name = "Two", startPositionTicks = JellyfinTicks.ticks(120.0)),
                ChapterInfo(name = "Three", startPositionTicks = JellyfinTicks.ticks(480.0)),
            )
        )
        assertEquals("One", Chapters.current(at = 0.0, markers = markers)?.name)
        assertEquals("One", Chapters.current(at = 119.9, markers = markers)?.name)
        assertEquals("Two", Chapters.current(at = 120.0, markers = markers)?.name)
        assertEquals("Three", Chapters.current(at = 9_999.0, markers = markers)?.name)
        assertNull(Chapters.current(at = 10.0, markers = emptyList()))
    }
}
