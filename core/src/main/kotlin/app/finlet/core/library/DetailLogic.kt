package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.playback.ResumeRule
import app.finlet.core.playback.ResumeState
import java.time.Instant
import java.util.Locale
import kotlin.math.roundToInt

/** What a press on Detail's Play does right now. */
sealed interface PlayPress {
    data class Start(val item: MediaItem) : PlayPress

    /** Remember the press and [Start] when the children land. */
    data object Hold : PlayPress
}

/**
 * Detail's decisions — port of `FinletTVDetailLogic`. Pure: the screen passes
 * in what the view model knows.
 */
object DetailLogic {

    // Resume / Start Over

    /**
     * The position the player will honour, else null: a press on Play then
     * starts at the beginning, so the button must say "Play".
     */
    fun resumeSeconds(state: ResumeState?): Double? =
        state?.takeIf { it.durationSeconds > 0 && ResumeRule.resumes(it.positionSeconds, it.durationSeconds) }
            ?.positionSeconds

    /** "34:12", or "1:04:12" past an hour. */
    fun clock(seconds: Double): String {
        val total = if (seconds.isFinite()) seconds.toLong().coerceAtLeast(0) else 0L
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val secs = total % 60
        return if (hours > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, secs)
        } else {
            String.format(Locale.ROOT, "%d:%02d", minutes, secs)
        }
    }

    /** "S2 E5", "E5", "Special 3"; null when the episode has no index. */
    fun episodeCode(episode: MediaItem): String? {
        val index = episode.indexNumber ?: return null
        val season = episode.parentIndexNumber ?: return "E$index"
        return if (season == 0) "Special $index" else "S$season E$index"
    }

    /**
     * Play's title. A movie or episode with a usable position reads "Resume
     * 34:12"; a series names the episode Play starts ("Resume S2 E5").
     */
    fun playLabel(item: MediaItem, seriesTarget: MediaItem?, resume: (String) -> ResumeState?): String {
        if (item.isCollection) return "Play"
        if (item.isSeries) {
            val target = seriesTarget ?: return "Play"
            val verb = if (resumeSeconds(resume(target.id)) != null) "Resume" else "Play"
            return episodeCode(target)?.let { "$verb $it" } ?: verb
        }
        return resumeSeconds(resume(item.id))?.let { "Resume ${clock(it)}" } ?: "Play"
    }

    /** What Start Over plays from 0:00; null hides it (Play wouldn't resume). */
    fun startOverTarget(item: MediaItem, seriesTarget: MediaItem?, resume: (String) -> ResumeState?): MediaItem? {
        val target = when {
            item.isSeries -> seriesTarget
            item.isCollection -> null
            else -> item
        }
        return target?.takeIf { resumeSeconds(resume(it.id)) != null }
    }

    /**
     * A press on Play. [known] is false until the title itself has been
     * fetched and passed the kid gate; [target] is what a series or box set
     * would start, and [loading] means its children are on the way. A group
     * that loaded nothing plays as itself: the view model resolves it, and
     * says why if it can't.
     */
    fun playPress(item: MediaItem, known: Boolean, target: MediaItem?, loading: Boolean): PlayPress = when {
        !known -> PlayPress.Hold
        !item.isGroup -> PlayPress.Start(item)
        target != null -> PlayPress.Start(target)
        loading -> PlayPress.Hold
        else -> PlayPress.Start(item)
    }

    /**
     * [item] carrying the position Play would use, so a card's resume bar
     * agrees with the button. No saved state means no bar, whatever the
     * listing the card came from said.
     */
    fun withResume(item: MediaItem, state: ResumeState?): MediaItem {
        val ticks = state?.let { JellyfinTicks.ticks(it.positionSeconds) } ?: 0L
        if ((item.userData?.playbackPositionTicks ?: 0L) == ticks) return item
        return item.copy(userData = (item.userData ?: UserItemData()).copy(playbackPositionTicks = ticks))
    }

    // Ends at

    /**
     * When playback would end if Play were pressed [now], counted from the
     * position the player will honour. Null for groups (a series' runtime is
     * one episode's) and without a runtime.
     */
    fun endsAt(item: MediaItem, resume: ResumeState?, now: Instant): Instant? {
        val ticks = item.runTimeTicks?.takeIf { it > 0 && !item.isGroup } ?: return null
        val left = JellyfinTicks.seconds(ticks) - (resumeSeconds(resume) ?: 0.0)
        return if (left > 0) now.plusMillis((left * 1000).toLong()) else null
    }

    // Scores

    /** "7.4", null when absent or zero. */
    fun communityScore(item: MediaItem): String? =
        item.communityRating?.takeIf { it > 0 }?.let { String.format(Locale.ROOT, "%.1f", it) }

    /** "87%", null when absent. */
    fun criticScore(item: MediaItem): String? =
        item.criticRating?.takeIf { it > 0 }?.let { "${it.roundToInt()}%" }

    /** "Season 2 · Episode 5", "1992", "1 hr 30 min": the line under the title. */
    fun metaParts(item: MediaItem, episodeCount: Int, memberCount: Int): List<String> = buildList {
        if (item.type == JellyfinItemType.EPISODE) {
            val season = item.parentIndexNumber
            val index = item.indexNumber
            when {
                index == null -> Unit
                season == null -> add("Episode $index")
                season == 0 -> add("Specials · Episode $index")
                else -> add("Season $season · Episode $index")
            }
        }
        item.productionYear?.let { add(it.toString()) }
        when {
            item.isSeries -> (item.recursiveItemCount ?: episodeCount.takeIf { it > 0 })
                ?.let { add("$it episode" + if (it == 1) "" else "s") }
            // What this profile can open, once known: the server's count
            // includes members the kid gate hides.
            item.isCollection -> (memberCount.takeIf { it > 0 } ?: item.childCount ?: item.recursiveItemCount)
                ?.let { add("$it title" + if (it == 1) "" else "s") }
            else -> item.runtimeMinutes?.takeIf { it > 0 }?.let { add(runtimeLabel(it)) }
        }
    }

    /** [metaParts], then the first three genres: the page's fact line, for every kind of title. */
    fun factParts(item: MediaItem, episodeCount: Int, memberCount: Int): List<String> =
        metaParts(item, episodeCount, memberCount) +
            listOf(item.genres.orEmpty().take(3).joinToString(", ")).filter { it.isNotEmpty() }

    fun runtimeLabel(minutes: Int): String {
        val hours = minutes / 60
        val rest = minutes % 60
        return when {
            hours == 0 -> "$rest min"
            rest == 0 -> "$hours hr"
            else -> "$hours hr $rest min"
        }
    }

    // Series rail

    /**
     * The episode the rail opens on: the series' target when it is in the
     * season on screen, else the season's first.
     */
    fun railAnchor(displayed: List<MediaItem>, seriesTarget: MediaItem?): MediaItem? =
        displayed.firstOrNull { it.id == seriesTarget?.id } ?: displayed.firstOrNull()

    /** A series page's card leads with the episode: "6. Stumpfest". */
    fun episodeCardTitle(episode: MediaItem): String =
        episode.indexNumber?.let { "$it. ${episode.name}" } ?: episode.name

    // Details panel

    /** Longer than the three lines the page itself shows. */
    const val LONG_OVERVIEW = 200

    /** Whether the panel would say anything the page doesn't. */
    fun wantsDetails(item: MediaItem, isGrownUp: Boolean, mediaChips: List<String>): Boolean =
        (item.overview?.length ?: 0) > LONG_OVERVIEW ||
            (isGrownUp && (!item.tags.isNullOrEmpty() || mediaChips.isNotEmpty()))
}
