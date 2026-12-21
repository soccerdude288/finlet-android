package app.finlet.android.ui.home

import app.finlet.android.ui.PosterCardCaption
import app.finlet.core.connection.ServerRecord
import app.finlet.core.connection.UnreachableCopy as CoreCopy
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import java.time.Instant
import kotlin.math.roundToInt

/** The words on the billboard (`FinletTVHeroCopy`). */
object HeroCopy {
    /**
     * "2019 · PG · 1 hr 42 min · Ends at 9:41 PM" for a movie, "2004 · TV-Y ·
     * 3 Seasons" for a show, "S1 · E6 · TV-Y · 7 min" for an episode. [time]
     * writes a clock time the way the device does.
     */
    fun metaLine(item: MediaItem, now: Instant, time: (Instant) -> String): String = buildList {
        val code = episodeCode(item)
        if (code != null) add(code) else item.productionYear?.let { add(it.toString()) }
        item.officialRating?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
        if (item.isSeries) {
            item.childCount?.takeIf { it > 0 }?.let { add(if (it == 1) "1 Season" else "$it Seasons") }
        } else {
            runtimeText(item)?.let(::add)
        }
        item.endsAt(now)?.let { add("Ends at ${time(it)}") }
    }.joinToString(" · ")

    /** "1 hr 42 min" / "48 min"; null without a runtime. */
    fun runtimeText(item: MediaItem): String? = item.runtimeMinutes?.takeIf { it > 0 }?.let(::minutesText)

    /** "S1 · E6" (or "E6", or null) for an episode. */
    fun episodeCode(item: MediaItem): String? {
        if (item.type != JellyfinItemType.EPISODE) return null
        val episode = item.indexNumber ?: return null
        return item.parentIndexNumber?.let { "S$it · E$episode" } ?: "E$episode"
    }

    /** The tagline, else the overview's first sentence: one quiet line. */
    fun blurb(item: MediaItem): String? {
        item.tagline?.let { return it }
        val overview = item.overview?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val end = overview.indexOfFirst { it in ".!?" }
        // A full stop this early is "Mr." or "St.", not a sentence.
        return if (end >= 20) overview.substring(0, end + 1) else overview
    }

    /** A show's name for its episode (the logo is the show's), else the title. */
    fun displayTitle(item: MediaItem): String = namedSeries(item) ?: item.name

    internal fun namedSeries(item: MediaItem): String? =
        item.seriesName?.trim()?.takeIf { item.type == JellyfinItemType.EPISODE && it.isNotEmpty() }

    internal fun minutesText(minutes: Int): String {
        if (minutes < 60) return "$minutes min"
        val rest = minutes % 60
        return if (rest == 0) "${minutes / 60} hr" else "${minutes / 60} hr $rest min"
    }
}

/** What a wide Home card says (`FinletTVShelfCaption`). */
object ShelfCaption {
    fun of(item: MediaItem, resumeFraction: Double?): PosterCardCaption = PosterCardCaption(
        title = HeroCopy.displayTitle(item),
        subText = subtitle(item, resumeFraction),
        spoken = spokenLabel(item),
    )

    /** "S1 · E6 · Muddy Puddles", then what's left ("12 min left") or the runtime. */
    fun subtitle(item: MediaItem, resumeFraction: Double?): String? = buildList {
        if (item.type == JellyfinItemType.EPISODE) {
            HeroCopy.episodeCode(item)?.let(::add)
            if (HeroCopy.namedSeries(item) != null) add(item.name)
        }
        (timeLeft(item, resumeFraction) ?: HeroCopy.runtimeText(item))?.let(::add)
    }.joinToString(" · ").ifEmpty { null }

    /** "12 min left" while partway through; null otherwise. */
    fun timeLeft(item: MediaItem, resumeFraction: Double?): String? {
        if (resumeFraction == null || resumeFraction <= 0.01 || resumeFraction >= 0.98) return null
        val minutes = item.runtimeMinutes?.takeIf { it > 0 } ?: return null
        val left = (minutes * (1 - resumeFraction)).roundToInt().coerceAtLeast(1)
        return "${HeroCopy.minutesText(left)} left"
    }

    /** TalkBack's version: "Peppa Pig, Season 1, Episode 6, Muddy Puddles". */
    fun spokenLabel(item: MediaItem): String {
        if (item.type != JellyfinItemType.EPISODE) return item.name
        val series = HeroCopy.namedSeries(item)
            ?: return item.indexNumber?.let { "Episode $it, ${item.name}" } ?: item.name
        return listOfNotNull(
            series,
            item.parentIndexNumber?.let { "Season $it" },
            item.indexNumber?.let { "Episode $it" },
            item.name,
        ).joinToString(", ")
    }
}

/** Home's buttons for the server-unreachable state; the words are the app's ([CoreCopy]). */
object UnreachableCopy {
    const val TRY_AGAIN = "Try Again"
    const val CHECKING = CoreCopy.CHECKING
    const val CHANGE_SERVER = "Change Server"

    fun title(serverName: String?): String = CoreCopy.title(serverName)

    /** Home still shows the shelves saved last time. */
    fun banner(serverName: String?, hasSaved: Boolean = false): String =
        CoreCopy.bannerTitle(serverName) + if (hasSaved) " Saved titles still play." else ""

    fun hint(address: String?, hasSaved: Boolean = false): String = CoreCopy.hint(address, hasSaved)

    /** Opens the Saved tab. */
    fun watchSaved(kid: Boolean): String = if (kid) "Watch my saved shows" else "Watch saved"

    /** "media-server.local:8096": what someone would type, not a full URL. */
    fun address(server: ServerRecord?): String? = CoreCopy.addressText(server)
}
