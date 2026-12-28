package app.finlet.core.playback

import app.finlet.core.jellyfin.ChapterInfo
import kotlin.math.max

// Chapters (cheap version)
//
// The full item dto carries `Chapters` (name + start ticks). The players
// render tick marks on the scrubber and a simple jump list. Pure helpers
// here; no images, no fancy UI.

/** One renderable chapter marker. */
data class ChapterMarker(
    /**
     * Position within the chronologically sorted marker list (not the
     * dto's chapter-array order — don't use it to address back into the
     * dto, e.g. for chapter-image ImageIndex URLs).
     */
    val index: Int,
    val name: String,
    val startSeconds: Double,
)

object Chapters {

    /**
     * Markers from the dto's chapter list, sorted by start time. Unnamed
     * chapters fall back to "Chapter N" numbered by chronological position.
     * Items with 0–1 chapters yield [] — a single chapter at 0:00 marks
     * nothing.
     */
    fun markers(from: List<ChapterInfo>?): List<ChapterMarker> {
        if (from == null || from.size <= 1) return emptyList()
        return from
            .sortedBy { it.startSeconds }
            .mapIndexed { offset, chapter ->
                ChapterMarker(
                    index = offset,
                    name = chapter.name?.takeIf { it.isNotBlank() } ?: "Chapter ${offset + 1}",
                    startSeconds = max(0.0, chapter.startSeconds),
                )
            }
    }

    /**
     * Markers worth a tick on a scrubber: skips starts within the first
     * second (they mark nothing useful and crowd the track edge) and
     * anything at or past the end of the track. Both players share this
     * rule so scrubbers can't drift across platforms.
     */
    fun tickMarkers(markers: List<ChapterMarker>, duration: Double): List<ChapterMarker> {
        if (duration <= 0) return emptyList()
        return markers.filter { it.startSeconds > 1 && it.startSeconds < duration }
    }

    /**
     * The chapter playing at [seconds] — the last marker that starts at or
     * before the position. Null before the first marker or with no markers.
     */
    fun current(at: Double, markers: List<ChapterMarker>): ChapterMarker? =
        markers.lastOrNull { it.startSeconds <= at }
}
