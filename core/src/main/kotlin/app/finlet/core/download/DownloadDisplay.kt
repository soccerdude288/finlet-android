package app.finlet.core.download

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.parental.ParentalRating
import app.finlet.core.playback.ByteFormat

/**
 * How a saved title is NAMED: an episode leads with its own title, and its
 * series and code follow (port of DownloadDisplay.swift).
 */
object DownloadDisplay {

    fun title(item: MediaItem): String {
        val name = item.name.trim()
        if (item.type == JellyfinItemType.EPISODE && name.isEmpty()) {
            return item.indexNumber?.let { "Episode $it" } ?: item.seriesName ?: "Episode"
        }
        return name
    }

    /** "S2 · E5"; "Special 1" for season 0; null with no number. */
    fun episodeCode(item: MediaItem): String? {
        if (item.type != JellyfinItemType.EPISODE) return null
        val index = item.indexNumber ?: return null
        val season = item.parentIndexNumber ?: return "E$index"
        return if (season == 0) "Special $index" else "S$season · E$index"
    }

    /** "Bluey · S1 · E5" under an episode; null for anything else. */
    fun subtitle(item: MediaItem): String? {
        if (item.type != JellyfinItemType.EPISODE) return null
        return listOfNotNull(item.seriesName?.takeIf { it.isNotEmpty() }, episodeCode(item))
            .takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    /** "S1 · E5 · 7 min · 120 MB", where the series is already the heading. */
    fun detailLine(item: MediaItem, bytes: Long?): String = listOfNotNull(
        episodeCode(item),
        item.runtimeMinutes?.let { "$it min" },
        bytes?.takeIf { it > 0 }?.let(ByteFormat::string),
    ).joinToString(" · ")

    /** Season, then episode; unnumbered ones last, by name. */
    val episodeOrder: Comparator<DownloadRecord> = compareBy<DownloadRecord> { it.item.parentIndexNumber ?: Int.MAX_VALUE }
        .thenBy { it.item.indexNumber ?: Int.MAX_VALUE }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.item.name }
}

/** What a series' (or box set's) downloads add up to. */
data class GroupDownloadSummary(
    val saved: Int = 0,
    val inFlight: Int = 0,
    val paused: Int = 0,
    val failed: Int = 0,
) {
    /** Everything "Stop" would cancel. */
    val unfinished: Int get() = inFlight + paused + failed

    companion object {
        fun of(records: Collection<DownloadRecord>): GroupDownloadSummary = GroupDownloadSummary(
            saved = records.count { it.phase == DownloadPhase.DONE },
            inFlight = records.count { it.phase == DownloadPhase.QUEUED || it.phase == DownloadPhase.DOWNLOADING },
            paused = records.count { it.phase == DownloadPhase.PAUSED },
            failed = records.count { it.phase == DownloadPhase.FAILED },
        )
    }
}

/**
 * The phase rules as pure functions (port of FinletDownloadsLogic.swift, with
 * the removal copy of FinletTVDetailDownload.swift). Every list passed in is
 * already filtered for the profile.
 */
object DownloadsLogic {
    data class Slices(
        /** Queued, downloading, paused, failed; oldest first. */
        val active: List<DownloadRecord>,
        /** Saved; newest first. */
        val done: List<DownloadRecord>,
    ) {
        val isEmpty: Boolean get() = active.isEmpty() && done.isEmpty()
    }

    /** A saved title, or a series whose episodes collapsed into one tile. */
    data class OfflineTile(
        val id: String,
        val item: MediaItem,
        val isSeries: Boolean,
        /** Whose picture to look up. */
        val posterItem: MediaItem,
        val newestAt: Long,
    )

    fun slice(records: Collection<DownloadRecord>): Slices {
        val order = compareBy<DownloadRecord>({ it.createdAt }, { it.itemId })
        return Slices(
            active = records.filter { it.isUnfinished }.sortedWith(order),
            done = records.filter { !it.isUnfinished }.sortedWith(order.reversed()),
        )
    }

    /** Episodes of one series collapse into one tile; newest saves first. */
    fun offlineTiles(
        done: Collection<DownloadRecord>,
        group: (String) -> MediaItem? = { null },
    ): List<OfflineTile> {
        val (episodes, singles) = done.partition { seriesId(it) != null }
        val tiles = singles.map { OfflineTile(it.itemId, it.item, false, it.item, it.createdAt) } +
            episodes.groupBy { seriesId(it)!! }.mapNotNull { (id, records) ->
                val series = offlineSeriesItem(id, records, saved = group(id)) ?: return@mapNotNull null
                OfflineTile(
                    id = id,
                    item = series,
                    isSeries = true,
                    posterItem = group(id) ?: records.minWith(DownloadDisplay.episodeOrder).item,
                    newestAt = records.maxOf { it.createdAt },
                )
            }
        return tiles.sortedWith(compareByDescending<OfflineTile> { it.newestAt }.thenBy { it.id })
    }

    /** The series an episode record belongs to; null for anything else. */
    fun seriesId(record: DownloadRecord): String? =
        if (record.item.type == JellyfinItemType.EPISODE) {
            (record.item.seriesId ?: record.groupId)?.takeIf { it.isNotEmpty() }
        } else {
            null
        }

    /**
     * Every title the server must be willing to show a kid before they may
     * see [record]: itself, an episode's series, and the title an extra
     * borrowed its rating from.
     */
    fun judgedBy(record: DownloadRecord): List<String> =
        listOfNotNull(record.itemId, seriesId(record), record.item.ratingLentBy)

    /**
     * The series tile for saved episodes. It carries the series' rating so the
     * kid gate can judge it: [rating] when the caller knows it, else the one
     * saved with the records. [saved] is the series as it was saved, for the
     * rest of its page; its rating is never the one used.
     */
    fun offlineSeriesItem(
        id: String,
        records: Collection<DownloadRecord>,
        rating: String? = null,
        saved: MediaItem? = null,
    ): MediaItem? {
        val episodes = records.filter { seriesId(it) == id }.sortedWith(DownloadDisplay.episodeOrder)
        if (episodes.isEmpty()) return null
        val base = saved ?: MediaItem(
            id = id,
            name = episodes.firstNotNullOfOrNull { it.item.seriesName } ?: "Series",
            type = JellyfinItemType.SERIES,
        )
        return base.copy(
            childCount = episodes.size,
            officialRating = ParentalRating.normalized(rating ?: savedSeriesRating(id, episodes)),
        )
    }

    /**
     * The series rating saved with its episodes, strictest first: if two saves
     * disagree the one that hides more wins. "" = known unrated, null = unknown.
     */
    fun savedSeriesRating(seriesId: String, records: Collection<DownloadRecord>): String? {
        val ratings = records.filter { seriesId(it) == seriesId }.mapNotNull { it.seriesRating?.trim() }
        if (ratings.isEmpty()) return null
        return ratings.maxByOrNull { rating ->
            if (rating.isEmpty()) Int.MAX_VALUE else ParentalRating.rank(rating) ?: (Int.MAX_VALUE - 1)
        }
    }

    /** An episode is meaningless without its series in a flat list. */
    fun title(item: MediaItem): String =
        if (item.type == JellyfinItemType.EPISODE && !item.seriesName.isNullOrEmpty()) {
            "${item.seriesName} · ${item.name}"
        } else {
            item.name
        }

    /** The server is transcoding and can't say how far along it is. */
    fun isIndeterminate(record: DownloadRecord): Boolean =
        record.phase == DownloadPhase.DOWNLOADING && record.progress <= 0

    fun showsProgressBar(record: DownloadRecord): Boolean = when (record.phase) {
        DownloadPhase.DOWNLOADING -> !isIndeterminate(record)
        DownloadPhase.PAUSED -> true
        else -> false
    }

    fun statusCaption(record: DownloadRecord): String = when (record.phase) {
        DownloadPhase.QUEUED -> "Waiting"
        DownloadPhase.DOWNLOADING -> if (record.progress > 0) "${percent(record.progress)}%" else "Saving…"
        DownloadPhase.PAUSED -> if (record.progress > 0) "Paused · ${percent(record.progress)}%" else "Paused"
        DownloadPhase.FAILED -> "Couldn't save"
        DownloadPhase.DONE -> ""
    }

    /** Rounded down, so a running save never claims 100 %. */
    fun percent(progress: Double): Int = (progress.coerceIn(0.0, 1.0) * 100).toInt()

    fun sizeCaption(record: DownloadRecord): String? =
        record.totalBytes?.takeIf { it > 0 }?.let(ByteFormat::string)

    fun canPause(record: DownloadRecord): Boolean =
        record.phase == DownloadPhase.DOWNLOADING || record.phase == DownloadPhase.QUEUED

    fun canResume(record: DownloadRecord): Boolean = record.phase == DownloadPhase.PAUSED

    fun canRetry(record: DownloadRecord): Boolean = record.phase == DownloadPhase.FAILED

    /** A failed save holds nothing anyone would mourn; everything else asks first. */
    fun deletesWithoutConfirmation(record: DownloadRecord): Boolean = record.phase == DownloadPhase.FAILED

    /** Detail's Save button. */
    fun detailCaption(phase: DownloadPhase?, progress: Double, isGroup: Boolean): String = when (phase) {
        DownloadPhase.DONE -> "Saved"
        DownloadPhase.DOWNLOADING -> "${percent(progress)}%"
        DownloadPhase.QUEUED -> "Waiting"
        DownloadPhase.PAUSED -> "Paused"
        DownloadPhase.FAILED -> "Try again"
        null -> if (isGroup) "Save all" else "Save"
    }

    /**
     * One record standing for a whole group. [totalMembers], when known, keeps
     * one saved episode of twenty from reading as a saved series; null
     * (offline, not loaded) means the manifest is the whole list.
     */
    fun groupState(
        group: MediaItem,
        children: Collection<DownloadRecord>,
        totalMembers: Int? = null,
    ): DownloadRecord? {
        if (children.isEmpty()) return null
        val summary = GroupDownloadSummary.of(children)
        val progress = children.sumOf { if (it.phase == DownloadPhase.DONE) 1.0 else it.progress } / children.size
        fun state(phase: DownloadPhase, progress: Double) = DownloadRecord(
            serverId = children.first().serverId, itemId = group.id, phase = phase, progress = progress,
            item = group, groupId = group.id, createdAt = children.minOf { it.createdAt },
        )
        return when {
            summary.inFlight > 0 -> state(DownloadPhase.DOWNLOADING, progress)
            summary.paused > 0 -> state(DownloadPhase.PAUSED, progress)
            summary.failed > 0 -> state(DownloadPhase.FAILED, progress)
            totalMembers != null && totalMembers > children.size -> null
            else -> state(DownloadPhase.DONE, 1.0)
        }
    }
}

/** The question before a save is cancelled or removed. */
data class DownloadRemovalCopy(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val cancelLabel: String,
) {
    companion object {
        fun of(target: MediaItem, savedChildren: Int, isSaved: Boolean): DownloadRemovalCopy {
            val removes = if (target.isGroup) savedChildren > 0 else isSaved
            val noun = if (target.isSeries) "episode" else "video"
            val title = when {
                !target.isGroup -> if (removes) "Remove this saved video?" else "Stop saving this video?"
                savedChildren == 1 -> "Remove the saved $noun?"
                savedChildren > 1 -> "Remove all $savedChildren saved ${noun}s?"
                else -> "Stop saving these ${noun}s?"
            }
            return DownloadRemovalCopy(
                title = title,
                message = if (removes) {
                    "${target.name} won't be here to watch without the internet."
                } else {
                    "${target.name} will stop saving to this TV."
                },
                confirmLabel = if (removes) "Remove" else "Stop saving",
                cancelLabel = if (removes) "Keep it" else "Keep saving",
            )
        }
    }
}

/** What the app says about saving (`Copy.swift`, for a TV). */
class DownloadCopy(private val kid: Boolean) {
    fun finished(name: String): String = if (kid) "$name is saved" else "$name finished downloading"
    fun failed(name: String): String = if (kid) "We couldn't save $name" else "$name failed to download"
    fun paused(name: String): String = if (kid) "Paused saving $name" else "Paused downloading $name"
    fun resumed(name: String): String = if (kid) "Saving $name again" else "Resumed downloading $name"

    fun notEnoughStorage(name: String): String =
        if (kid) {
            "This TV is full — ask a grown-up to make room"
        } else {
            "Not enough storage to download $name. Free up space and try again."
        }

    val saveAllFailed: String
        get() = if (kid) {
            "We couldn't save those episodes — try again with wifi"
        } else {
            "Couldn't fetch the episode list. Check the connection and try again."
        }

    val needsConnection: String
        get() = if (kid) "Ask a grown-up for wifi to save shows" else "Connect to the internet to download titles."

    /** What a save is waiting for when it is somebody's sign-in. Null name: they are gone. */
    fun waitingFor(name: String?): String = "Waiting for ${name ?: "a grown-up"} to sign in"

    /** Why a save failed, for the row's own second line. */
    fun failure(record: DownloadRecord): String = when (record.failureReason) {
        DownloadFailureReason.INSUFFICIENT_STORAGE -> notEnoughStorage(DownloadDisplay.title(record.item))
        DownloadFailureReason.SERVER ->
            if (kid) "This one can't be saved right now" else "The server wouldn't send this file."
        DownloadFailureReason.NOT_ALLOWED ->
            if (kid) {
                "This one isn't allowed to be saved — ask a grown-up"
            } else {
                "Your server doesn't let this account download. Turn downloads on for it there, then try again."
            }
        DownloadFailureReason.INTERRUPTED, null ->
            if (kid) "The wifi got in the way — try again" else "The connection was lost too often. Try again."
    }

    companion object {
        /** Under the qualities, when this device doesn't say it decodes the file. */
        const val ORIGINAL_MAY_NOT_PLAY =
            "The original may not play on this TV without your server. A smaller copy will."
    }
}
