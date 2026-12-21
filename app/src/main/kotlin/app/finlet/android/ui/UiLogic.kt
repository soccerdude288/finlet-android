package app.finlet.android.ui

import app.finlet.android.AppGraph
import app.finlet.android.HomeRow
import app.finlet.android.download.SaveMark
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import kotlin.math.roundToInt

/*
 * Pure presentation rules shared by the screens. Nothing here draws; the
 * JVM tests in app/src/test/.../ui pin this behaviour.
 */

enum class ShellTab(val label: String) {
    HOME("Home"),
    BROWSE("Browse"),
    LIVE_TV("Live TV"),
    SEARCH("Search"),
    SAVED("Saved"),
    SETTINGS("Settings"),
}

// —— Cards ——

internal data class PosterCardAnnouncement(val label: String, val state: String?)

data class PosterCardCaption(
    val title: String,
    val subText: String? = null,
    /** What TalkBack says instead, where the caption abbreviates. */
    val spoken: String? = null,
) {
    val accessibilityLabel: String
        get() = spoken ?: listOfNotNull(title, subText).joinToString(", ")
}

/** Keep episode context in the same two-line order as the shared iOS card. */
fun posterCardCaption(item: MediaItem): PosterCardCaption {
    if (item.type != JellyfinItemType.EPISODE) return PosterCardCaption(item.name)

    val series = item.seriesName?.trim()?.takeIf { it.isNotEmpty() }
    val numberedName = item.indexNumber?.let { "$it. ${item.name}" } ?: item.name
    if (series == null) return PosterCardCaption(numberedName)

    val subText = item.runtimeMinutes?.let { "$numberedName · $it min" } ?: numberedName
    return PosterCardCaption(series, subText)
}

/** Text spoken for the card's single focus target. */
internal fun posterCardAnnouncement(
    title: String,
    played: Boolean,
    resumeFraction: Double?,
    unavailableOffline: Boolean,
    isNew: Boolean = false,
    detail: String? = null,
    save: SaveMark? = null,
): PosterCardAnnouncement {
    val states = buildList {
        // A runtime, or "12 titles": what the label leaves out.
        detail?.let(::add)
        // Watched wins: a watched title is not new to the viewer.
        if (played) add("Watched") else if (isNew) add("New")
        if (resumeFraction != null && resumeFraction > 0.0) {
            val percent = (resumeFraction.coerceIn(0.0, 1.0) * 100).roundToInt().coerceAtLeast(1)
            add("Resume at $percent percent")
        }
        save?.let { add(it.spoken) }
        if (unavailableOffline) add("Unavailable offline")
    }
    return PosterCardAnnouncement(title, states.takeIf { it.isNotEmpty() }?.joinToString(", "))
}

internal fun personTileAnnouncement(person: app.finlet.core.jellyfin.PersonInfo): String =
    listOfNotNull(person.name, person.roleLabel).joinToString(", ")

// —— Prefetch ——

private const val HOME_PREFETCH_WINDOW = 8

/** Select a bounded window around the focused card and the start of the next nonempty row. */
internal fun homePrefetchItems(
    rows: List<HomeRow>,
    rowIndex: Int,
    focusedItemId: String? = null,
): List<MediaItem> = homePrefetchCards(rows, rowIndex, focusedItemId).map { it.second }

/** [homePrefetchItems] with the row each card sits in, which decides its art. */
internal fun homePrefetchCards(
    rows: List<HomeRow>,
    rowIndex: Int,
    focusedItemId: String? = null,
): List<Pair<HomeRow, MediaItem>> {
    if (rowIndex !in rows.indices) return emptyList()
    val currentIndex = (rowIndex until rows.size).firstOrNull { rows[it].items.isNotEmpty() }
        ?: return emptyList()
    val currentItems = rows[currentIndex].items
    val focusedIndex = focusedItemId?.let { id -> currentItems.indexOfFirst { it.id == id } }
        ?.takeIf { it >= 0 } ?: 0
    val start = (focusedIndex - 3).coerceIn(0, (currentItems.size - HOME_PREFETCH_WINDOW).coerceAtLeast(0))
    val next = rows.drop(currentIndex + 1).firstOrNull { it.items.isNotEmpty() }
    return currentItems.drop(start).take(HOME_PREFETCH_WINDOW).map { rows[currentIndex] to it } +
        next?.items.orEmpty().take(HOME_PREFETCH_WINDOW).map { next!! to it }
}

/** Visible page plus one page ahead, bounded to the current grid items. */
internal fun gridPrefetchWindow(itemCount: Int, visibleRange: IntRange?): IntRange {
    if (itemCount <= 0 || visibleRange == null || visibleRange.isEmpty()) return IntRange.EMPTY
    if (visibleRange.last < 0 || visibleRange.first >= itemCount) return IntRange.EMPTY

    val first = visibleRange.first.coerceAtLeast(0)
    val last = visibleRange.last.coerceAtMost(itemCount - 1)
    val pageSize = last - first + 1
    val endExclusive = minOf(itemCount.toLong(), first.toLong() + pageSize.toLong() * 2)
    return first until endExclusive.toInt()
}

internal fun <T> enqueueGridPrefetchUrls(
    items: List<T>,
    visibleRange: IntRange?,
    enqueuedUrls: MutableSet<String>,
    imageUrl: (T) -> String?,
    enqueue: (String) -> Unit,
) {
    for (index in gridPrefetchWindow(items.size, visibleRange)) {
        val url = imageUrl(items[index])
        if (url != null && enqueuedUrls.add(url)) enqueue(url)
    }
}

// —— Browse ——

/**
 * Known library collection types, matching FinletTVBrowseScreen (includes
 * boxsets). Live TV is a tab of its own for those who may have it, never a tile.
 */
internal fun browseLibraries(views: List<MediaItem>): List<MediaItem> {
    val known = views.filter {
        it.collectionType in BROWSE_LIBRARY_TYPES
    }
    // Live TV is its own tab, and only for grown-ups.
    return known.ifEmpty { views.filter { it.collectionType != "livetv" } }
}

private val BROWSE_LIBRARY_TYPES = setOf("movies", "tvshows", "homevideos", "boxsets")

internal enum class BrowseEntryKind { Everything, Favorites, Library, Genre, Topic, Playlist }

internal data class BrowseEntryAvailability(
    val canOpen: Boolean,
    val canFocus: Boolean,
    val explanation: String?,
) {
    fun open(onClick: () -> Unit) {
        if (canOpen) onClick()
    }
}

/**
 * Offline a grid lists what is saved on this TV, when [hasSaved]. A playlist's
 * titles are known only to the server.
 */
internal fun browseEntryAvailability(
    kind: BrowseEntryKind,
    offline: Boolean,
    hasSaved: Boolean = false,
): BrowseEntryAvailability =
    when {
        !offline -> BrowseEntryAvailability(canOpen = true, canFocus = true, explanation = null)
        hasSaved && kind != BrowseEntryKind.Playlist ->
            BrowseEntryAvailability(canOpen = true, canFocus = true, explanation = null)
        else -> BrowseEntryAvailability(canOpen = false, canFocus = false, explanation = "Connect to browse")
    }

// —— Artwork URLs ——

/** Backdrop for billboards; falls back to the series backdrop, then the poster. */
fun heroImageUrl(item: MediaItem, maxWidth: Int = 1920): String? {
    val hasBackdrop = item.backdropImageTags?.isNotEmpty() == true ||
        item.imageTags?.get("Backdrop")?.isNotEmpty() == true
    val kind = if (hasBackdrop) ImageKind.BACKDROP else ImageKind.PRIMARY
    val swappedToSeries = item.type == JellyfinItemType.EPISODE &&
        !hasBackdrop &&
        item.seriesId != null
    val imageItemId = if (swappedToSeries) item.seriesId else item.id
    // Episode Primary tag is not the series' tag — null lets Coil key on id.
    val tag = when {
        swappedToSeries -> null
        kind == ImageKind.PRIMARY -> item.imageTags?.get("Primary")
        else -> null
    }
    return AppGraph.client.imageUrl(
        itemId = imageItemId ?: item.id,
        kind = kind,
        tag = tag,
        maxWidth = maxWidth,
    )
}

fun posterImageUrl(item: MediaItem, maxWidth: Int = 300): String? =
    AppGraph.client.imageUrl(
        itemId = item.id,
        kind = ImageKind.PRIMARY,
        tag = item.imageTags?.get("Primary"),
        maxWidth = maxWidth,
    )

/**
 * 16:9 art for wide cards: an episode's own still, else a Thumb, else the
 * backdrop (own or series).
 */
fun landscapeImageUrl(item: MediaItem, maxWidth: Int = 520): String? {
    val tags = item.imageTags.orEmpty()
    return when {
        item.type == JellyfinItemType.EPISODE && tags["Primary"] != null ->
            AppGraph.client.imageUrl(item.id, ImageKind.PRIMARY, tags["Primary"], maxWidth)
        tags["Thumb"] != null ->
            AppGraph.client.imageUrl(item.id, ImageKind.THUMB, tags["Thumb"], maxWidth)
        else -> heroImageUrl(item, maxWidth)
    }
}

/** The title-treatment logo, when the server has one. */
fun logoImageUrl(item: MediaItem, maxWidth: Int = 800): String? {
    val own = item.imageTags?.get("Logo")
    return when {
        own != null -> AppGraph.client.imageUrl(item.id, ImageKind.LOGO, own, maxWidth)
        else -> null
    }
}

/** "PG · 2005 · 93 min" — the line under a title. */
fun metaLine(item: MediaItem): String =
    buildList {
        item.officialRating?.takeIf { it.isNotEmpty() }?.let(::add)
        item.productionYear?.let { add(it.toString()) }
        item.runtimeMinutes?.let { add("$it min") }
    }.joinToString(" · ")

/** Google's voice search on a TV, then on a phone. */
private val KNOWN_RECOGNIZERS = listOf("com.google.android.katniss", "com.google.android.googlequicksearchbox")

/**
 * Which app of [found] takes voice search: the viewer's own default (a
 * [preferred] that isn't one of them is Android's chooser), else Google's,
 * else the first.
 */
internal fun voiceRecognizer(found: List<String>, preferred: String?): String? =
    preferred?.takeIf { it in found }
        ?: KNOWN_RECOGNIZERS.firstOrNull { it in found }
        ?: found.firstOrNull()

/**
 * The search text from a speech recognizer's ranked guesses: the first
 * non-blank one, trimmed. Null when it heard nothing (cancelled, silence).
 */
internal fun voiceSearchQuery(results: List<String>?): String? =
    results.orEmpty().map { it.trim() }.firstOrNull { it.isNotEmpty() }
