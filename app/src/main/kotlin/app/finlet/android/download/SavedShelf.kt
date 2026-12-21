package app.finlet.android.download

import app.finlet.android.AppViewModel
import app.finlet.core.download.DownloadDisplay
import app.finlet.core.download.DownloadFailureReason
import app.finlet.core.download.DownloadPhase
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.DownloadsLogic
import app.finlet.core.download.GroupDownloadSummary
import app.finlet.core.download.StorageBudget
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/** What a card says about saving. */
enum class SaveMark(val spoken: String) {
    SAVED("Saved"),

    /** A series or box set: a card can't know whether that is all of it. */
    SOME_SAVED("Some saved"),
    SAVING("Saving"),
    WAITING("Waiting to save"),
    PAUSED("Saving paused"),
    FAILED("Couldn't save"),
}

/**
 * The visible records by id, groups included, without anything that moves
 * while a save runs: what cards recompose for.
 */
data class SavedIndex(
    val marks: Map<String, SaveMark> = emptyMap(),
    /** Opening or playing these offline leads to a saved copy. */
    val playable: Set<String> = emptySet(),
) {
    companion object {
        /** [visible] is one profile's, already gated. */
        fun of(visible: Collection<DownloadRecord>): SavedIndex {
            if (visible.isEmpty()) return SavedIndex()
            val marks = HashMap<String, SaveMark>()
            groups(visible).forEach { (id, records) -> groupMark(records)?.let { marks[id] = it } }
            visible.forEach { marks[it.itemId] = mark(it.phase) }
            val done = visible.filter { it.phase == DownloadPhase.DONE }
            return SavedIndex(marks, done.mapTo(HashSet()) { it.itemId } + groups(done).keys)
        }

        private fun mark(phase: DownloadPhase): SaveMark = when (phase) {
            DownloadPhase.DONE -> SaveMark.SAVED
            DownloadPhase.DOWNLOADING -> SaveMark.SAVING
            DownloadPhase.QUEUED -> SaveMark.WAITING
            DownloadPhase.PAUSED -> SaveMark.PAUSED
            DownloadPhase.FAILED -> SaveMark.FAILED
        }

        private fun groupMark(records: List<DownloadRecord>): SaveMark? {
            val summary = GroupDownloadSummary.of(records)
            return when {
                summary.inFlight > 0 -> SaveMark.SAVING
                summary.paused > 0 -> SaveMark.PAUSED
                // One episode that failed doesn't hide the ones that can be watched.
                summary.saved > 0 -> SaveMark.SOME_SAVED
                summary.failed > 0 -> SaveMark.FAILED
                else -> null
            }
        }
    }
}

/** A record can belong to its series and to the box set it was saved with. */
private fun groups(records: Collection<DownloadRecord>): Map<String, List<DownloadRecord>> {
    val groups = HashMap<String, MutableList<DownloadRecord>>()
    for (record in records) {
        groupsOf(record).forEach { groups.getOrPut(it) { mutableListOf() } += record }
    }
    return groups
}

private fun groupsOf(record: DownloadRecord): List<String> =
    setOfNotNull(DownloadsLogic.seriesId(record), record.groupId).filter { it.isNotEmpty() && it != record.itemId }

/** [fraction] stays 0 while the server can't say how long the file will be; [written] always moves. */
data class SaveProgress(val fraction: Float, val written: Long)

/** How far each unfinished save is; a group's children add up. */
internal fun saveProgress(visible: Collection<DownloadRecord>): Map<String, SaveProgress> {
    val unfinished = visible.filter { it.isUnfinished }
    if (unfinished.isEmpty()) return emptyMap()
    fun of(record: DownloadRecord) = if (record.phase == DownloadPhase.DONE) 1.0 else record.progress
    val progress = HashMap<String, SaveProgress>()
    // Asked several times a second: only the groups something is moving in.
    for (id in unfinished.flatMapTo(HashSet(), ::groupsOf)) {
        val records = visible.filter { it.itemId != id && it.belongsTo(id) }
        progress[id] = SaveProgress((records.sumOf(::of) / records.size).toFloat(), records.sumOf { it.bytesWritten })
    }
    unfinished.forEach { progress[it.itemId] = SaveProgress(it.progress.toFloat(), it.bytesWritten) }
    return progress
}

/** One card of "Saving now". */
data class SavingCard(
    val id: String,
    val item: MediaItem,
    val phase: DownloadPhase,
    val failureReason: DownloadFailureReason? = null,
    /** The file's size, or the best guess at it. */
    val bytes: Long? = null,
    /** "Waiting for Dad to sign in", when that is what it takes. */
    val waitingFor: String? = null,
)

/** One title of the Saved page, or a series whose saved episodes it stands for. */
data class SavedTile(
    val item: MediaItem,
    /** Whose picture to use when the title has none of its own saved. */
    val fallbackArt: MediaItem? = null,
    val episodes: Int = 0,
    val bytes: Long = 0,
) {
    val id: String get() = item.id
}

/** The Saved page, without anything that moves while a save runs. */
data class SavedLayout(
    val serverId: String?,
    val profileId: String?,
    val saving: List<SavingCard> = emptyList(),
    val tiles: List<SavedTile> = emptyList(),
) {
    val isEmpty: Boolean get() = saving.isEmpty() && tiles.isEmpty()

    /** This profile's own: what others saved is not even a number here. */
    val usedBytes: Long get() = tiles.sumOf { it.bytes }

    companion object {
        /** [tiles] are the saved titles as a grid shows them, newest first (`SavedTitles.everything`). */
        fun of(
            serverId: String?,
            profileId: String?,
            visible: Collection<DownloadRecord>,
            tiles: List<MediaItem>,
            waitingFor: (DownloadRecord) -> String? = { null },
        ): SavedLayout {
            val slices = DownloadsLogic.slice(visible)
            val bySeries = slices.done.groupBy { DownloadsLogic.seriesId(it) }
            val byId = slices.done.associateBy { it.itemId }
            return SavedLayout(
                serverId = serverId,
                profileId = profileId,
                saving = slices.active.map { record ->
                    SavingCard(
                        record.itemId, record.item, record.phase, record.failureReason,
                        record.totalBytes ?: record.estimatedBytes, waitingFor(record),
                    )
                },
                tiles = tiles.mapNotNull { item ->
                    if (item.isSeries) {
                        val episodes = bySeries[item.id] ?: return@mapNotNull null
                        SavedTile(
                            item = item,
                            fallbackArt = episodes.minWith(DownloadDisplay.episodeOrder).item,
                            episodes = episodes.size,
                            bytes = episodes.sumOf { it.totalBytes ?: 0 },
                        )
                    } else {
                        SavedTile(item, bytes = byId[item.id]?.totalBytes ?: return@mapNotNull null)
                    }
                },
            )
        }
    }
}

/**
 * [SavedTitles] as the screens draw it: one gated list shared by every card,
 * split so that a running save redraws its own bar and nothing else.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SavedShelf internal constructor(
    private val vm: AppViewModel,
    private val downloads: SavedTitles,
    scope: CoroutineScope,
) {
    private val whileShown = SharingStarted.WhileSubscribed(KEEP_MILLIS)

    /** The active profile's records; null until the manifest is read. */
    private val records: StateFlow<List<DownloadRecord>?> = flow {
        downloads.awaitLoaded()
        emitAll(downloads.visibleRecords)
    }.stateIn(scope, whileShown, null)

    // Judged again here: the list may be a moment older than the profile.
    val index: StateFlow<SavedIndex> = records.distinctUntilChanged(::sameMarks)
        .map { SavedIndex.of(it.orEmpty().filter(downloads::isVisible)) }
        .distinctUntilChanged()
        .stateIn(scope, whileShown, SavedIndex())

    /** Read it where it is drawn: it changes a few times a second. */
    val progress: StateFlow<Map<String, SaveProgress>> = records.map { saveProgress(it.orEmpty()) }
        .distinctUntilChanged()
        .stateIn(scope, whileShown, emptyMap())

    /** The Saved page; null until the manifest is read. */
    val layout: Flow<SavedLayout> = records.filterNotNull()
        .distinctUntilChanged(::sameLayout)
        .transformLatest { records ->
            emit(layoutOf(records))
            // A rated episode never made anyone look up its series, and it is
            // the series' rating that the series' tile is judged by.
            vm.prepareForGate(records.filter { DownloadsLogic.seriesId(it) != null }.map { it.item.copy(officialRating = null) })
            emit(layoutOf(records))
        }
        .distinctUntilChanged()

    private fun layoutOf(records: List<DownloadRecord>): SavedLayout {
        // A whole series waits for one sign-in, and looking that up is not free.
        val waiting = HashMap<String?, String?>()
        return SavedLayout.of(
            vm.session.activeServerId.value, vm.session.profile.value?.id,
            records.filter(downloads::isVisible), downloads.everything(),
        ) { record ->
            when {
                record.phase != DownloadPhase.QUEUED -> null
                record.requestedBy in waiting -> waiting[record.requestedBy]
                else -> downloads.waitingFor(record).also { waiting[record.requestedBy] = it }
            }
        }
    }

    /** [SavedTitles.state] of one title, as it changes. */
    fun state(item: MediaItem, totalMembers: Int? = null): Flow<DownloadRecord?> =
        records.filterNotNull().map { downloads.stateAmong(it, item, totalMembers) }
            .distinctUntilChanged()

    /** What may still be saved, the reserve set aside; null when it can't be known. */
    fun room(): Long? = downloads.freeSpace()?.let { (it - StorageBudget.RESERVE_BYTES).coerceAtLeast(0) }

    /** What is saved on this TV, for a page that asks the server nothing. */
    suspend fun grid(filter: (MediaItem) -> Boolean): List<MediaItem> {
        downloads.awaitLoaded()
        return downloads.everything().filter(filter)
    }

    /**
     * Titles (a show standing for its episodes) and episodes matching [term].
     * A kid's results list no episodes: theirs lead to the show.
     */
    suspend fun search(term: String, kid: Boolean): List<MediaItem> {
        downloads.awaitLoaded()
        val needle = term.trim()
        if (needle.isEmpty()) return emptyList()
        fun String.matches() = contains(needle, ignoreCase = true)
        val matches = downloads.search(needle)
        val (episodes, titles) = matches.partition { it.type == JellyfinItemType.EPISODE }
        val ofEpisodes = if (kid) episodes.mapNotNullTo(HashSet()) { it.seriesId } else emptySet()
        val shows = downloads.everything().filter { show ->
            show.isSeries && (show.id in ofEpisodes || show.name.matches() || show.genres.orEmpty().any { it.matches() })
        }
        return if (kid) shows + titles else shows + matches
    }

    private companion object {
        /** Over a screen change, so the first frame after it isn't an empty one. */
        const val KEEP_MILLIS = 5_000L

        /** No card would say anything else. */
        fun sameMarks(a: List<DownloadRecord>?, b: List<DownloadRecord>?): Boolean =
            a === b || (a != null && b != null && a.size == b.size && a.indices.all { i ->
                a[i].key == b[i].key && a[i].phase == b[i].phase && a[i].item == b[i].item && a[i].groupId == b[i].groupId
            })

        /** Nothing but progress differs. */
        fun sameLayout(a: List<DownloadRecord>, b: List<DownloadRecord>): Boolean =
            a.size == b.size && a.indices.all { i ->
                val x = a[i]
                val y = b[i]
                x.key == y.key && x.phase == y.phase && x.item == y.item && x.failureReason == y.failureReason &&
                    x.requestedBy == y.requestedBy && x.createdAt == y.createdAt && x.artwork == y.artwork &&
                    (x.totalBytes ?: x.estimatedBytes) == (y.totalBytes ?: y.estimatedBytes)
            }
    }
}

/** Whether a person page (or a studio's) lists [item]. */
internal fun MediaItem.hasPerson(id: String): Boolean = people.orEmpty().any { it.id == id }

internal fun MediaItem.hasStudio(id: String): Boolean = studios.orEmpty().any { it.id == id }

/** Can it be saved at all? What Detail opens has a file of its own, or children that do. */
internal val MediaItem.isSavable: Boolean
    get() = isGroup || type == JellyfinItemType.MOVIE || type == JellyfinItemType.EPISODE || type == JellyfinItemType.VIDEO
