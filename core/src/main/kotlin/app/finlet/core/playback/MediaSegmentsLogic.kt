package app.finlet.core.playback

import app.finlet.core.jellyfin.MediaSegment

// Media segments (intro/credits skip, Jellyfin 10.10+)
//
// GET /MediaSegments/{itemId} returns typed time ranges (Intro, Outro,
// Recap, Preview, Commercial) — the DTOs live in
// app.finlet.core.jellyfin.JellyfinModels. The player shows a "Skip intro"/
// "Skip credits" pill while inside one — or auto-seeks when the setting is
// on. All decision logic is pure and lives here.

object MediaSegments {

    /** What the player does about a segment. */
    enum class SkipKind {
        /** "Skip intro" → seek to the segment's end. */
        INTRO,

        /**
         * "Skip credits" → fast-path to Up Next when a next episode exists,
         * otherwise seek to the segment's end (which finishes playback).
         */
        CREDITS,
    }

    /**
     * Segments too short to bother skipping (also avoids pill flicker on
     * chapter-marker-style zero-length segments).
     */
    const val minimumSkippableSeconds: Double = 3.0

    /**
     * Don't show the pill (or auto-skip) when the segment is nearly over —
     * seeking 1s forward is just noise.
     */
    const val minimumRemainingSeconds: Double = 1.5

    fun skipKind(type: MediaSegment.SegmentType): SkipKind? = when (type) {
        MediaSegment.SegmentType.INTRO,
        MediaSegment.SegmentType.RECAP,
        MediaSegment.SegmentType.PREVIEW,
        MediaSegment.SegmentType.COMMERCIAL,
        -> SkipKind.INTRO

        MediaSegment.SegmentType.OUTRO -> SkipKind.CREDITS
        MediaSegment.SegmentType.UNKNOWN -> null
    }

    /**
     * The skippable segment containing [seconds], if any. Segments that are
     * not skippable types, too short, or almost over yield null.
     */
    fun activeSegment(at: Double, segments: List<MediaSegment>): MediaSegment? =
        segments.firstOrNull { segment ->
            skipKind(segment.type) != null &&
                segment.endSeconds - segment.startSeconds >= minimumSkippableSeconds &&
                at >= segment.startSeconds &&
                at < segment.endSeconds - minimumRemainingSeconds
        }

    /**
     * Whether the player should auto-seek past [segment] without asking:
     * only intros (never credits — that would eat the episode's ending
     * moment and the Up Next flow handles it), only when the setting is on,
     * and only once per segment per playback ([alreadySkipped]).
     */
    fun shouldAutoSkip(
        segment: MediaSegment,
        autoSkipEnabled: Boolean,
        alreadySkipped: Set<String>,
    ): Boolean {
        if (!autoSkipEnabled) return false
        if (skipKind(segment.type) != SkipKind.INTRO) return false
        return segment.id !in alreadySkipped
    }
}
