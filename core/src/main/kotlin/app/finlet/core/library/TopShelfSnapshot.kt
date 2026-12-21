package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.parental.KidRating
import app.finlet.core.parental.ParentalRating
import app.finlet.core.playback.ResumeState
import java.time.Instant

/**
 * Kid-safe home-screen preview payload — port of
 * `MovieTime/Core/TopShelf/TopShelfSnapshot.swift`. On tvOS this is written
 * to an App Group JSON file for the Top Shelf extension; on Android TV the
 * same sections feed Watch Next and the Recently Added channel, written by
 * the publishers in `:app` as [HomeProgramPlan] says.
 *
 * [updatedAt] is ISO-8601 wall time (iOS encodes with `.iso8601`).
 */
data class TopShelfSnapshot(
    val sections: List<Section>,
    val updatedAt: Instant,
) {
    data class Item(
        val id: String,
        val title: String,
        val imageURL: String? = null,
        /** Deep link back into the app, e.g. `finlet://item/<id>`. */
        val displayURL: String,
        /** Deep link that starts playback, e.g. `finlet://play/<id>`. */
        val playURL: String? = null,
        /** What the TV's home screen draws beside the art. */
        val kind: ItemKind = ItemKind.MOVIE,
        val seriesTitle: String? = null,
        val seasonNumber: Int? = null,
        val episodeNumber: Int? = null,
        val posterShape: PosterShape = PosterShape.POSTER,
        val positionMillis: Long? = null,
        val durationMillis: Long? = null,
        /** When the viewer last watched it, anywhere; null when they haven't. */
        val lastEngagementMillis: Long? = null,
    )

    enum class ItemKind { MOVIE, EPISODE, SERIES, CLIP }

    enum class PosterShape { POSTER, SQUARE, STANDARD, WIDE }

    /** Which home-screen row a section becomes. */
    enum class SectionKind { CONTINUE, NEXT, RECENT }

    data class Section(
        val title: String,
        val items: List<Item>,
        val kind: SectionKind = SectionKind.RECENT,
    )

    /**
     * First non-empty section's items, capped — the iOS widget pick. The
     * snapshot is already kid-safe, so callers never re-filter.
     */
    fun widgetItems(limit: Int): List<Item> {
        if (limit <= 0) return emptyList()
        val section = sections.firstOrNull { it.items.isNotEmpty() } ?: return emptyList()
        return section.items.take(limit)
    }

    companion object {
        /** Shared-shelf clamp when the kid roster can't be determined. */
        val FALLBACK_CAP: KidRating = KidRating.PG

        /**
         * Tightest configured rating cap across this server's known kid
         * profiles; null when none are known (hidden-users servers).
         */
        fun strictestKidRatingCap(
            users: List<JellyfinUser>,
            kidRatings: Map<String, KidRating>,
        ): KidRating? {
            val kids = users.filter { !it.isGrownUp }
            if (kids.isEmpty()) return null
            return kids
                .map { kidRatings[it.id] ?: KidRating.PG }
                .minByOrNull { it.rank }
        }

        /**
         * Items safe to surface on the shared home-screen shelf. An active
         * kid uses [visibleForProfile]; a grown-up or missing profile is
         * additionally clamped to the strictest kid cap (PG fallback) so the
         * family Home Screen never fails open. [isBlocked] is the item-level
         * gate at an explicit cap, so episodes are judged by their series,
         * box sets by their members, and Live TV never passes.
         */
        fun filterItems(
            items: List<MediaItem>,
            profile: JellyfinUser?,
            visibleForProfile: List<MediaItem>,
            users: List<JellyfinUser>,
            kidRatings: Map<String, KidRating>,
            isBlocked: (MediaItem, KidRating) -> Boolean = { item, limit ->
                ParentalRating.isBlocked(item, seriesRating = null, limit = limit)
            },
        ): List<MediaItem> {
            if (profile != null && !profile.isGrownUp) return visibleForProfile
            val cap = strictestKidRatingCap(users, kidRatings) ?: FALLBACK_CAP
            return visibleForProfile.filter { !isBlocked(it, cap) }
        }

        const val RECENT_LIMIT = 16

        /** Next episodes sit beside Keep Watching, so only the first few. */
        const val NEXT_LIMIT = 8

        /**
         * The rows, in order, without empty ones. Every list is already safe
         * to show ([filterItems]); nothing is added here. A show someone is
         * part-way through is not also offered as a next episode.
         */
        fun sections(
            keepWatching: List<MediaItem>,
            nextUp: List<MediaItem>,
            recentlyAdded: List<MediaItem>,
            item: (MediaItem) -> Item,
        ): List<Section> {
            val ids = keepWatching.mapTo(HashSet()) { it.id }
            val shows = keepWatching.mapNotNullTo(HashSet()) { it.seriesId }
            val next = nextUp.filter { it.id !in ids && it.seriesId !in shows }.take(NEXT_LIMIT)
            return listOf(
                Section("Keep Watching", keepWatching.map(item), SectionKind.CONTINUE),
                Section("Next Up", next.map(item), SectionKind.NEXT),
                Section("Recently Added", recentlyAdded.take(RECENT_LIMIT).map(item), SectionKind.RECENT),
            ).filter { it.items.isNotEmpty() }
        }

        /** [resume] is this device's own position, newer than the listing's. */
        fun item(
            media: MediaItem,
            imageURL: String? = null,
            resume: ResumeState? = null,
        ): Item {
            val episode = media.type == JellyfinItemType.EPISODE
            val runtime = media.runTimeTicks?.takeIf { it > 0 }?.let(JellyfinTicks::seconds)
            val duration = runtime ?: resume?.durationSeconds?.takeIf { it > 0 }
            val position = resume?.positionSeconds
                ?: media.userData?.playbackPositionTicks?.let(JellyfinTicks::seconds)
            return Item(
                id = media.id,
                title = media.name,
                imageURL = imageURL,
                displayURL = "finlet://item/${media.id}",
                playURL = "finlet://play/${media.id}",
                kind = when {
                    episode -> ItemKind.EPISODE
                    media.isSeries || media.type == JellyfinItemType.SEASON -> ItemKind.SERIES
                    media.type == JellyfinItemType.MOVIE || media.isCollection -> ItemKind.MOVIE
                    else -> ItemKind.CLIP
                },
                seriesTitle = media.seriesName?.takeIf { episode && it.isNotEmpty() },
                seasonNumber = media.parentIndexNumber?.takeIf { episode },
                episodeNumber = media.indexNumber?.takeIf { episode },
                posterShape = posterShape(media),
                positionMillis = position?.takeIf { it > 0 }?.let { p -> millis(duration?.let { minOf(p, it) } ?: p) },
                durationMillis = duration?.let(::millis),
                lastEngagementMillis = resume?.updatedAtEpochMillis ?: media.userData?.lastPlayed?.toEpochMilli(),
            )
        }

        private fun millis(seconds: Double): Long = (seconds * 1000).toLong()

        /** The shape of the Primary image the art URL serves. */
        private fun posterShape(media: MediaItem): PosterShape {
            val ratio = media.primaryImageAspectRatio
                ?: return if (media.type == JellyfinItemType.EPISODE) PosterShape.WIDE else PosterShape.POSTER
            return when {
                ratio < 0.85 -> PosterShape.POSTER
                ratio < 1.15 -> PosterShape.SQUARE
                ratio < 1.5 -> PosterShape.STANDARD
                else -> PosterShape.WIDE
            }
        }
    }
}

/**
 * Write-skip memo for Top Shelf / Watch Next updates. Compares section
 * content only — [TopShelfSnapshot.updatedAt] changing alone must not force
 * a rewrite (iOS `lastTopShelfSections`).
 */
class TopShelfWriteGate {
    private var lastSections: List<TopShelfSnapshot.Section>? = null

    /** True when [sections] differ from the last accepted write. */
    fun shouldWrite(sections: List<TopShelfSnapshot.Section>): Boolean {
        if (sections == lastSections) return false
        lastSections = sections
        return true
    }

    fun clear() {
        lastSections = null
    }
}
