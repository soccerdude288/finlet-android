package app.finlet.core.store

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.parental.ParentalRating
import java.text.Normalizer
import java.time.Instant
import java.util.Locale

/**
 * The fixed section taxonomy, in canonical WALK ORDER around the store. A
 * stable order is a stable aisle identity: "Horror is back-left", every visit.
 * [raw] is the Swift case name; it goes into hashes and saved state.
 */
enum class StoreSection(val raw: String, val displayName: String) {
    NEW_RELEASES("newReleases", "New Releases"),
    RETURNS("returns", "Returns"),
    KIDS("kids", "Kids Corner"),
    ACTION("action", "Action"),
    COMEDY("comedy", "Comedy"),
    HORROR("horror", "Horror"),
    SCI_FI_FANTASY("sciFiFantasy", "Sci-Fi & Fantasy"),
    THRILLER("thriller", "Thriller"),
    ROMANCE("romance", "Romance"),
    DRAMA("drama", "Drama"),
    DOCUMENTARY("documentary", "Documentary"),
    CLASSICS("classics", "Classics"),
    TV_SHOWS("tvShows", "TV Shows"),
    STAFF_PICKS("staffPicks", "Staff Picks"),
    CATALOG("catalog", "The Wall"),
}

/** Coarse item kind. Series get the TV Shows wall (kid shows still make Kids). */
enum class CatalogKind { MOVIE, SERIES, OTHER }

/**
 * One title, digested for the pure pipeline. The caller builds these AFTER the
 * kid gate; the store never sees a blocked item.
 */
data class CatalogEntry(
    val id: String,
    val title: String,
    /** Article-stripped uppercase sort key ("The Iron Giant" -> "IRON GIANT"). */
    val sortTitle: String,
    val genres: List<String>,
    /**
     * [ParentalRating.rank]; null = unrated. Only feeds the kids PLACEMENT
     * rule, which is stricter than access: unrated never auto-places in Kids.
     */
    val ratingRank: Int?,
    val premiereYear: Int?,
    val isFavorite: Boolean,
    val blurHash: String?,
    val primaryImageTag: String?,
    val kind: CatalogKind = CatalogKind.MOVIE,
    /** When the server added it (seconds since 1970); null is never a new release. */
    val addedAt: Double? = null,
    /** This profile's last playback (seconds since 1970); feeds the Returns cart. */
    val lastPlayedAt: Double? = null,
)

/**
 * Which section every entry landed in. Lists are in final shelf order, every
 * entry is in exactly one section, and [merged] says which sparse sections
 * folded into which host.
 */
data class SectionedCatalog(
    val placements: Map<StoreSection, List<CatalogEntry>>,
    val merged: Map<StoreSection, StoreSection> = emptyMap(),
)

/** MediaItem -> CatalogEntry. Pure; input must already be gated by the caller. */
object StoreCatalog {
    /** The G/PG band on [ParentalRating]'s scale (PG is 3), for the Kids Corner. */
    const val KIDS_MAX_RANK = 3

    /** What the store stocks: the whole rentable library, never seasons or episodes. */
    private val stocked = setOf(JellyfinItemType.MOVIE, JellyfinItemType.SERIES, JellyfinItemType.VIDEO)

    /** Seed for a store: the same server and profile always get the same one. */
    fun seed(serverId: String, profileId: String): ULong = StableHash.hash("$serverId|$profileId")

    /** Drops types the store does not stock, and repeats of an id (first wins). */
    fun entries(items: List<MediaItem>, isFavorite: (MediaItem) -> Boolean): List<CatalogEntry> {
        val seen = HashSet<String>()
        return items.filter { it.type in stocked && seen.add(it.id) }
            .map { entry(it, isFavorite(it)) }
    }

    fun entry(item: MediaItem, isFavorite: Boolean) = CatalogEntry(
        id = item.id,
        title = item.name,
        sortTitle = sortTitle(item.name),
        genres = item.genres ?: emptyList(),
        ratingRank = item.officialRating?.let { ParentalRating.rank(it) },
        premiereYear = item.productionYear,
        isFavorite = isFavorite,
        blurHash = item.primaryBlurHash,
        primaryImageTag = item.imageTags?.get("Primary"),
        kind = when (item.type) {
            JellyfinItemType.MOVIE -> CatalogKind.MOVIE
            JellyfinItemType.SERIES -> CatalogKind.SERIES
            else -> CatalogKind.OTHER
        },
        addedAt = item.created?.epochSeconds(),
        lastPlayedAt = item.userData?.lastPlayed?.epochSeconds(),
    )

    /** Shelf order ignores leading articles, like a video store's hand-written dividers. */
    fun sortTitle(title: String): String {
        val upper = title.uppercase(Locale.ROOT)
        for (article in listOf("THE ", "AN ", "A ")) {
            if (upper.startsWith(article)) return upper.substring(article.length)
        }
        return upper
    }

    private fun Instant.epochSeconds(): Double = epochSecond + nano / 1e9
}

/**
 * Orders strings the way Swift's `<` does: canonically equivalent text is
 * equal, then Unicode scalar order. Kotlin compares UTF-16 units, which shelves
 * a decomposed "É" and anything outside the basic plane differently.
 */
internal object SwiftStringOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        if (isAscii(a) && isAscii(b)) return a.compareTo(b)
        val left = Normalizer.normalize(a, Normalizer.Form.NFC)
        val right = Normalizer.normalize(b, Normalizer.Form.NFC)
        var i = 0
        var j = 0
        while (i < left.length && j < right.length) {
            val x = left.codePointAt(i)
            val y = right.codePointAt(j)
            if (x != y) return x.compareTo(y)
            i += Character.charCount(x)
            j += Character.charCount(y)
        }
        return (left.length - i).compareTo(right.length - j)
    }

    private fun isAscii(s: String): Boolean {
        for (c in s) if (c.code > 0x7f) return false
        return true
    }
}
