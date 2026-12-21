package app.finlet.core.playback

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// Scrubbing math (Phase 6a.2 — better scrubbing)
//
// Pure helpers behind the improved scrubbers:
// - Touch: vertical-offset fine scrub (drag below the track to slow the rate)
//   and chapter-tick snapping.
// - TV: sustained-input step acceleration (10s → 60s → 120s → 300s) and
//   long-press chapter jumps.

object ScrubMath {

    // MARK: Touch fine scrub

    /**
     * Drag-rate for a vertical offset below the scrubber track (in points):
     * >40pt = half speed, >80pt = quarter speed. Dragging on or above the
     * track scrubs at full speed.
     */
    fun fineScrubRate(verticalOffset: Double): Double {
        if (verticalOffset > 80) return 0.25
        if (verticalOffset > 40) return 0.5
        return 1.0
    }

    /** One drag sample of the fine-scrub state machine. */
    data class FineScrubSample(val rate: Double, val latched: Boolean)

    /**
     * One drag sample of the fine-scrub state machine. A drag LATCHES into
     * relative mode the first time any sample dips below full speed, and
     * stays latched for the remainder of the drag: returning above the
     * 40pt line restores full SPEED (delta × 1.0) but never the absolute
     * finger→track mapping — which would teleport the thumb away from the
     * carefully fine-tuned position.
     */
    fun fineScrubSample(verticalOffset: Double, alreadyLatched: Boolean): FineScrubSample {
        val rate = fineScrubRate(verticalOffset)
        return FineScrubSample(rate, alreadyLatched || rate < 1)
    }

    // MARK: Chapter-tick snapping

    /**
     * Snaps a proposed scrub position onto the nearest chapter tick when the
     * finger is within [tolerancePoints] of it on screen. No chapters (or a
     * degenerate track) → the proposal passes through unchanged.
     */
    fun snappedSeconds(
        proposed: Double,
        duration: Double,
        trackWidth: Double,
        chapters: List<ChapterMarker>,
        tolerancePoints: Double = 4.0,
    ): Double {
        if (duration <= 0 || trackWidth <= 0 || chapters.isEmpty()) return proposed
        val pointsPerSecond = trackWidth / duration
        val nearest = chapters.minByOrNull { abs(it.startSeconds - proposed) } ?: return proposed
        if (abs(nearest.startSeconds - proposed) * pointsPerSecond <= tolerancePoints) {
            return nearest.startSeconds
        }
        return proposed
    }

    // MARK: TV step acceleration

    /** The acceleration ladder for repeated ←/→ presses. */
    val tvScrubSteps: List<Double> = listOf(10.0, 60.0, 120.0, 300.0)

    /** How many consecutive same-direction rapid presses climb one rung. */
    const val tvPressesPerTier: Int = 6

    /**
     * The gap (seconds) that resets the ladder — pausing input for longer
     * than this drops back to the 10s step.
     */
    const val tvScrubResetInterval: Double = 1.0

    /**
     * The step for the Nth consecutive same-direction press (0-based).
     * 0–5 → 10s, 6–11 → 60s, 12–17 → 120s, 18+ → 300s.
     */
    fun tvScrubStep(consecutivePresses: Int): Double {
        val tier = min(tvScrubSteps.size - 1, max(0, consecutivePresses) / tvPressesPerTier)
        return tvScrubSteps[tier]
    }

    /**
     * Whether a new press continues the ladder or resets it: a direction
     * change or a pause longer than [tvScrubResetInterval] starts over.
     */
    fun tvLadderContinues(sameDirection: Boolean, secondsSinceLastPress: Double): Boolean =
        sameDirection && secondsSinceLastPress <= tvScrubResetInterval

    // MARK: Long-press chapter jump

    /** Fallback jump distance when there is no chapter to land on (±5 min). */
    const val chapterJumpFallbackSeconds: Double = 300.0

    /**
     * Where a long-press ←/→ lands: the previous/next chapter start when
     * one exists in that direction, else ±5 minutes (clamped to the
     * timeline). "Previous" uses a 2s grace so a jump right after a chapter
     * boundary goes to the chapter BEFORE it, not back to where you are.
     */
    fun chapterJumpTarget(
        from: Double,
        direction: Int,
        chapters: List<ChapterMarker>,
        duration: Double,
    ): Double {
        val upperBound = if (duration > 0) max(0.0, duration - 1) else Double.MAX_VALUE
        if (direction >= 0) {
            val next = chapters
                .filter { it.startSeconds > from + 1 }
                .minByOrNull { it.startSeconds }
            if (next != null) return min(upperBound, next.startSeconds)
            return min(upperBound, from + chapterJumpFallbackSeconds)
        }
        val previous = chapters
            .filter { it.startSeconds < from - 2 }
            .maxByOrNull { it.startSeconds }
        if (previous != null) return max(0.0, previous.startSeconds)
        // Before the first chapter (or none behind): the fallback, floored
        // at the start of the video.
        return max(0.0, from - chapterJumpFallbackSeconds)
    }
}
