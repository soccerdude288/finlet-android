package app.finlet.core.parental

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Parental-rating rules — port of iOS `KidRating` / `ParentalRating`
 * (MovieTime/Core/AppModels.swift).
 */

/** The per-kid max-rating choices exposed in Settings (TV-Y / TV-Y7 / PG). */
@Serializable
enum class KidRating(val label: String) {
    @SerialName("TV-Y") TV_Y("TV-Y"),
    @SerialName("TV-Y7") TV_Y7("TV-Y7"),
    @SerialName("PG") PG("PG");

    /** Rank on the shared parental-rating scale. */
    val rank: Int get() = ParentalRating.rank(label) ?: 0
}

object ParentalRating {
    /**
     * Ordering for common US ratings; unknown ratings are treated as
     * most-restricted (blocked when a limit is on).
     */
    private val ranks: Map<String, Int> = mapOf(
        "TV-Y" to 0,
        "TV-Y7" to 1, "TV-Y7-FV" to 1,
        "G" to 2, "TV-G" to 2,
        "PG" to 3, "TV-PG" to 3,
        "PG-13" to 4, "TV-14" to 4,
        "R" to 5, "TV-MA" to 5, "NC-17" to 6,
    )

    fun rank(rating: String): Int? = ranks[rating.uppercase(Locale.ROOT)]

    /**
     * True when a title rated [itemRating] must be hidden from a kid capped
     * at [limit]: a rating above the cap, an unknown string ("NR", "13+"), or
     * NO rating at all.
     *
     * Owner decision 2026-11-08 (PR-01): kids never see unrated titles.
     * Callers that know the item use the [MediaItem] overload, which lets an
     * episode or season borrow its series' rating and exempts containers.
     */
    fun isBlocked(itemRating: String?, limit: KidRating): Boolean {
        val rating = normalized(itemRating) ?: return true
        val itemRank = rank(rating) ?: return true
        return itemRank > limit.rank
    }

    /**
     * The kid gate for one item:
     * - its own rating decides when it has one;
     * - an episode or season without one is judged by its series' rating
     *   ([seriesRating]; null when not known yet, "" when known unrated);
     * - containers ([exemptsUnrated]) without a rating stay visible, because
     *   their members are gated one by one. An unrated box set is NOT exempt:
     *   the app's gate lets one through only once a member is known visible;
     * - anything else with no usable rating is hidden, and so is Live TV,
     *   whatever its rating.
     */
    fun isBlocked(item: MediaItem, seriesRating: String?, limit: KidRating): Boolean {
        if (LiveTvPolicy.isLiveTv(item.type)) return true
        val rating = effectiveRating(item, seriesRating) ?: return !exemptsUnrated(item.type)
        return isBlocked(rating, limit)
    }

    /** The rating the gate judges [item] by: its own, else its series'. */
    fun effectiveRating(item: MediaItem, seriesRating: String?): String? =
        normalized(item.officialRating)
            ?: if (inheritsSeriesRating(item.type)) normalized(seriesRating) else null

    /** Types whose rating, when missing, is their series'. */
    fun inheritsSeriesRating(type: JellyfinItemType): Boolean =
        type == JellyfinItemType.EPISODE || type == JellyfinItemType.SEASON

    /** Grouping containers Jellyfin doesn't rate; their members are gated. */
    fun exemptsUnrated(type: JellyfinItemType): Boolean =
        type == JellyfinItemType.PLAYLIST || type == JellyfinItemType.COLLECTION_FOLDER

    /** Trimmed rating, null when blank. */
    fun normalized(rating: String?): String? = rating?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * Live TV is a grown-up surface by profile identity: programmes carry no
 * reliable rating, so the rating filter alone can never keep a kid out.
 */
object LiveTvPolicy {
    val itemTypes: Set<JellyfinItemType> = setOf(
        JellyfinItemType.TV_CHANNEL,
        JellyfinItemType.LIVE_TV_CHANNEL,
        JellyfinItemType.PROGRAM,
        JellyfinItemType.LIVE_TV_PROGRAM,
        JellyfinItemType.RECORDING,
    )

    fun isLiveTv(type: JellyfinItemType): Boolean = type in itemTypes

    /** Only for a grown-up on a server that offers this user a Live TV view. */
    fun isAvailable(views: List<MediaItem>, profileIsGrownUp: Boolean): Boolean =
        profileIsGrownUp && views.any { it.collectionType == "livetv" }
}
