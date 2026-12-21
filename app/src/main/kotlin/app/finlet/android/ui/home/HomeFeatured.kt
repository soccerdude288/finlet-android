package app.finlet.android.ui.home

import app.finlet.android.HomeRow
import app.finlet.android.HomeRowKind
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import java.time.LocalDate

/** Which titles Home's billboard shows (`FinletTVHomeFeatured`). */
object HomeFeatured {
    const val MAX_COUNT = 5

    /** How long each title stays before the next one takes over. */
    const val ROTATION_MILLIS = 9_000L

    /**
     * Up to [count] titles from the discovery rows, only from what [visible]
     * lets the profile see: the kid filter runs first, always.
     *
     * Continue Watching and Next Up never feed it; they have their own shelves
     * right below. The order is a shuffle seeded by [seed] (profile and day),
     * so it holds all day. The lead comes from Recently Added when it has a
     * candidate, and a row's first card goes last, so the billboard is not a
     * copy of the card under it. With no candidate at all it falls back to the
     * first visible title, so a profile that watched everything still has one.
     */
    fun titles(
        rows: List<HomeRow>,
        visible: (List<MediaItem>) -> List<MediaItem>,
        isUnstarted: (MediaItem) -> Boolean,
        seed: String,
        count: Int = MAX_COUNT,
    ): List<MediaItem> {
        val seen = HashSet<String>()
        val recent = mutableListOf<MediaItem>()
        val others = mutableListOf<MediaItem>()
        val firstCards = HashSet<String>()
        for (row in rows) {
            val items = visible(row.items)
            items.firstOrNull()?.let { firstCards += it.id }
            if (!isDiscovery(row.kind)) continue
            for (item in items) {
                if (!isCandidate(item) || !isUnstarted(item) || !seen.add(item.id)) continue
                if (row.kind == HomeRowKind.RECENTLY_ADDED) recent += item else others += item
            }
        }

        val shuffledRecent = shuffled(recent, seed)
        val lead = shuffledRecent.firstOrNull { it.id !in firstCards } ?: shuffledRecent.firstOrNull()
        val recentIds = recent.mapTo(HashSet()) { it.id }
        val rest = (shuffledRecent + shuffled(others, seed)).filter { it.id != lead?.id }
        val (first, notFirst) = rest.partition { it.id in firstCards }
        val ordered = buildList {
            lead?.let(::add)
            // Interleaved, so the rotation isn't five titles from one row.
            addAll(interleave(notFirst.filter { it.id in recentIds }, notFirst.filter { it.id !in recentIds }))
            addAll(first)
        }
        return ordered.ifEmpty { listOfNotNull(fallback(rows, visible)) }.take(count)
    }

    /** "nina|2026-11-08", in the device's calendar. */
    fun daySeed(profileId: String?, today: LocalDate = LocalDate.now()): String = "${profileId ?: "-"}|$today"

    fun isDiscovery(kind: HomeRowKind): Boolean =
        kind != HomeRowKind.KEEP_WATCHING && kind != HomeRowKind.NEXT_UP

    /** Episodes belong to Next Up, and a billboard needs a backdrop. */
    fun isCandidate(item: MediaItem): Boolean = when (item.type) {
        JellyfinItemType.MOVIE, JellyfinItemType.SERIES,
        JellyfinItemType.VIDEO, JellyfinItemType.BOX_SET -> item.backdropImageSource != null
        else -> false
    }

    /** Neither the server nor this TV has a position or a watched mark for it. */
    fun isUnstarted(item: MediaItem, localFraction: Double?): Boolean {
        val data = item.userData
        return data?.played != true &&
            (localFraction ?: 0.0) <= 0.0 &&
            (data?.playbackPositionTicks ?: 0L) <= 0L &&
            (data?.playedPercentage ?: 0.0) <= 0.0
    }

    /** The next slide, wrapping. */
    fun next(after: Int, count: Int): Int = if (count > 0) (after + 1) % count else 0

    private fun fallback(rows: List<HomeRow>, visible: (List<MediaItem>) -> List<MediaItem>): MediaItem? {
        val preferred = listOf(HomeRowKind.KEEP_WATCHING, HomeRowKind.NEXT_UP, HomeRowKind.RECENTLY_ADDED)
            .mapNotNull { kind -> rows.firstOrNull { it.kind == kind } }
        return (preferred + rows).firstNotNullOfOrNull { visible(it.items).firstOrNull() }
    }

    private fun shuffled(items: List<MediaItem>, seed: String): List<MediaItem> =
        items.sortedWith(compareBy({ fnv1a("$seed|${it.id}") }, { it.id }))

    /** FNV-1a: the same order on every launch, and on the Apple TV. */
    internal fun fnv1a(text: String): ULong {
        var hash = 0xcbf29ce484222325uL
        for (byte in text.encodeToByteArray()) {
            hash = hash xor (byte.toLong() and 0xff).toULong()
            hash *= 0x00000100000001b3uL
        }
        return hash
    }

    private fun interleave(a: List<MediaItem>, b: List<MediaItem>): List<MediaItem> = buildList {
        for (i in 0 until maxOf(a.size, b.size)) {
            a.getOrNull(i)?.let(::add)
            b.getOrNull(i)?.let(::add)
        }
    }
}
