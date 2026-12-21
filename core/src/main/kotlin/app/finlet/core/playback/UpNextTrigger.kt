package app.finlet.core.playback

import app.finlet.core.jellyfin.MediaSegment
import kotlin.math.max
import kotlin.math.min

// When Up Next should rise BEFORE the file ends, so the viewer sees the next
// episode over the credits instead of on a black screen after them. Pure:
// the player asks once it knows the duration, the media segments and the
// chapters, and the answer is the playhead second to raise the panel at.
//
// The order of evidence, strongest first:
//   1. An Outro media segment: the server says where the credits start.
//   2. A chapter whose name says credits. Generic names say nothing.
//   3. A time rule: 30 s before the end, growing to 2 % of the runtime and
//      capped at 90 s.
//
// A marker in the first half is not the credits (a mislabelled chapter), so
// it falls through to the next rule rather than raising Up Next mid-episode.

object UpNextTrigger {
    /** Items shorter than this have no meaningful "before the end". */
    const val MINIMUM_DURATION = 60.0
    const val FALLBACK_LEAD_SECONDS = 30.0
    const val FALLBACK_LEAD_FRACTION = 0.02
    const val MAXIMUM_LEAD_SECONDS = 90.0

    /** A credits marker must fall in the back half of the item. */
    const val EARLIEST_FRACTION = 0.5

    enum class Source { OUTRO_SEGMENT, CREDITS_CHAPTER, TIME_BEFORE_END }

    data class Trigger(val seconds: Double, val source: Source)

    fun trigger(
        duration: Double,
        segments: List<MediaSegment>,
        chapters: List<ChapterMarker>,
    ): Trigger? {
        if (!duration.isFinite() || duration < MINIMUM_DURATION) return null
        // Leave time for at least a beat of the panel before the file ends.
        val range = (duration * EARLIEST_FRACTION)..(duration - 5)

        segments
            .filter {
                it.type == MediaSegment.SegmentType.OUTRO &&
                    it.endSeconds - it.startSeconds >= MediaSegments.minimumSkippableSeconds &&
                    it.startSeconds in range
            }
            .minOfOrNull { it.startSeconds }
            ?.let { return Trigger(it, Source.OUTRO_SEGMENT) }

        chapters
            .filter { isCreditsChapter(it.name) && it.startSeconds in range }
            .minOfOrNull { it.startSeconds }
            ?.let { return Trigger(it, Source.CREDITS_CHAPTER) }

        val lead = min(MAXIMUM_LEAD_SECONDS, max(FALLBACK_LEAD_SECONDS, duration * FALLBACK_LEAD_FRACTION))
        return Trigger(duration - lead, Source.TIME_BEFORE_END)
    }

    /** "Credits", "End Credits", "Closing credits", "Outro", "End titles". */
    fun isCreditsChapter(name: String): Boolean {
        val lowered = name.lowercase(java.util.Locale.ROOT)
        return "credit" in lowered || "outro" in lowered || "end title" in lowered
    }
}

/**
 * Fires once when the playhead CROSSES the trigger, by playing or by
 * scrubbing. A resume that starts inside the credits does not fire (that
 * viewer is there on purpose; the end-of-file Up Next still follows), and
 * seeking back before the trigger re-arms it.
 */
class EarlyUpNext {
    private var fired = false
    private var lastPosition: Double? = null

    /**
     * One observation. [canRaise] is the host's gate (wants to play, no panel
     * up); a crossing seen while it is false is lost, and the end-of-file Up
     * Next covers it.
     */
    fun shouldRaise(
        position: Double,
        duration: Double,
        trigger: UpNextTrigger.Trigger?,
        canRaise: Boolean,
    ): Boolean {
        val previous = lastPosition
        lastPosition = position
        if (trigger == null) return false
        if (fired) {
            if (position < trigger.seconds - 1) fired = false
            return false
        }
        if (previous == null || previous >= trigger.seconds) return false
        if (!canRaise || position < trigger.seconds || position >= duration - 2) return false
        fired = true
        return true
    }
}
