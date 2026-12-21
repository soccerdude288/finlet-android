package app.finlet.android.download

import androidx.lifecycle.viewModelScope
import app.finlet.android.Announcer
import app.finlet.android.AppViewModel
import app.finlet.android.chosenVersion
import app.finlet.android.ui.ShellTab
import app.finlet.core.connection.ServerAddress
import app.finlet.core.download.DownloadCopy
import app.finlet.core.download.DownloadDisplay
import app.finlet.core.download.DownloadEstimates
import app.finlet.core.download.DownloadEvent
import app.finlet.core.download.DownloadFailureReason
import app.finlet.core.download.DownloadKey
import app.finlet.core.download.DownloadManager
import app.finlet.core.download.DownloadPhase
import app.finlet.core.download.DownloadPlanner
import app.finlet.core.download.DownloadQuality
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.DownloadRequest
import app.finlet.core.download.DownloadsLogic
import app.finlet.core.download.GroupDownloadSummary
import app.finlet.core.download.OfflineLibrary
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSourceInfo
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.parental.KidRating
import app.finlet.core.parental.ParentalRating
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import app.finlet.core.playback.MediaVersion
import app.finlet.core.playback.MediaVersions
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** One row of a Save menu. */
data class SaveOption(
    val quality: DownloadQuality,
    /** Exact for Original, a guess for the rest; null when it can't be known. */
    val bytes: Long?,
    /** Room on this TV for it, the reserve kept. True when the size is unknown. */
    val fits: Boolean,
)

/** [note] explains a menu with a single row. */
data class SaveOptions(val options: List<SaveOption>, val note: String?)

/**
 * What the screens know about saving: every list here is for the ACTIVE server
 * and the ACTIVE profile. Profiles share files and never visibility, so each
 * read and each action goes through the kid gate; nothing becomes visible
 * because the server is away.
 *
 * Listing: [visibleRecords] (gated, updates as things move), with
 * `DownloadsLogic.slice` / `offlineTiles` to lay it out. One title or group:
 * [stateFlow] / [state], [hasOfflineContent], [artwork]. Acting: [request],
 * [pause], [resume], [cancelOrDelete], [stopUnfinished], [stopAll], [clearAll].
 * Menu: [saveOptions], [quality]. Storage: [storageUsed], [freeSpace]. A save
 * that ends is announced here and arrives in [events] for anything more.
 * Failures to queue go to `AppViewModel.error`, like every other message.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SavedTitles internal constructor(
    private val vm: AppViewModel,
    private val manager: DownloadManager,
    private val persistence: PersistenceStore,
    private val answers: SavedAnswers,
    private val io: CoroutineDispatcher,
) {
    private val session get() = vm.session
    private val client get() = vm.client
    private val gate get() = vm.gate

    private val happened = MutableSharedFlow<DownloadEvent>(extraBufferCapacity = 16)

    /** Saves that just ended, of titles this profile may see. */
    val events: SharedFlow<DownloadEvent> = happened.asSharedFlow()

    private val chosenQuality = MutableStateFlow(DownloadQuality.STANDARD)

    /** The download quality setting: what [request] uses when none is named. */
    val quality: StateFlow<DownloadQuality> get() = chosenQuality

    /** Save-alls that already said the TV is full. */
    private val storageAlerted = HashSet<String>()

    /** Something was saved that the kids of this TV may never have been asked about. */
    private val kidsToAsk = Channel<Unit>(Channel.CONFLATED)

    private val copy get() = DownloadCopy(kid = session.profile.value?.isGrownUp != true)

    internal fun start(storedQuality: String?) {
        DownloadQuality.fromName(storedQuality)?.let { chosenQuality.value = it }
        vm.viewModelScope.launch { manager.events.collect(::ended) }
        // A sign-in, an address or a server: whatever was waiting may go now.
        vm.viewModelScope.launch {
            combine(session.activeServerId, session.effectiveAddress, session.profile) { server, address, profile ->
                listOf(server, address?.url, profile?.id, profile?.isGrownUp)
            }.distinctUntilChanged().collect {
                answers.ready()
                readWatchState()
                manager.awaitLoaded()
                adoptOrphans()
                if (session.effectiveAddress.value != null) manager.wake()
            }
        }
        // A deleted profile never signs in again, and its queue would wait for it.
        session.onProfilesGone = { serverId, isGone ->
            vm.viewModelScope.launch {
                manager.awaitLoaded()
                manager.disown(serverId, isGone)
                adoptOrphans()
            }
        }
        vm.viewModelScope.launch { for (signal in kidsToAsk) askForKids() }
        // Its page lists what may have been re-rated since Home last asked.
        vm.viewModelScope.launch {
            vm.shellTab.collect { if (it == ShellTab.SAVED) refreshFromServer() }
        }
    }

    /** What was queued by someone who is gone goes on as the grown-up who is in; never as a kid. */
    private fun adoptOrphans() {
        val serverId = session.activeServerId.value ?: return
        val profile = session.profile.value?.takeIf { it.isGrownUp && !it.rightsUnconfirmed } ?: return
        manager.adopt(serverId, profile.id)
    }

    /** A session ended: nothing it was told or signed in with outlives it. */
    internal fun sessionCleared() {
        answers.drop()
        watchState = null
        manager.recheck()
    }

    /** The active profile turned out to be a kid: what they were shown as a grown-up doesn't count. */
    internal fun becameKid() = answers.forget()

    fun setQuality(quality: DownloadQuality) {
        chosenQuality.value = quality
        vm.persistSetting(QUALITY_SETTING, quality.name)
    }

    // Reading

    private fun key(itemId: String): DownloadKey? = session.activeServerId.value?.let { DownloadKey(it, itemId) }

    /** This server's records, ungated. Never hand these to a screen. */
    private fun all(): List<DownloadRecord> {
        val server = session.activeServerId.value ?: return emptyList()
        return manager.records.value.values.filter { it.serverId == server }
    }

    private fun record(itemId: String): DownloadRecord? = key(itemId)?.let { manager.records.value[it] }

    /**
     * May the active profile know about this record? Nobody signed in may not,
     * and a kid only once the server has shown it to them, online or not.
     */
    fun isVisible(record: DownloadRecord): Boolean =
        session.profile.value != null && record.serverId == session.activeServerId.value &&
            !isWithheld(record) && !vm.isBlocked(record.item)

    private fun isWithheld(record: DownloadRecord): Boolean = gate.activeCap != null && !answers.shows(record)

    private fun visible(): List<DownloadRecord> = all().filter(::isVisible)

    /** Nobody is signed in here as whoever asked for it. */
    private fun waitsForSignIn(record: DownloadRecord): Boolean {
        if (record.phase != DownloadPhase.QUEUED) return false
        val by = record.requestedBy ?: return true
        return (session.currentToken(record.serverId, by) ?: session.storedToken(record.serverId, by)) == null
    }

    /** "Waiting for Dad to sign in", when that is what [record] waits for and this profile may know of it. */
    fun waitingFor(record: DownloadRecord): String? =
        if (waitsForSignIn(record) && isVisible(record)) {
            copy.waitingFor(session.users.value.firstOrNull { it.id == record.requestedBy }?.name)
        } else {
            null
        }

    /** [waitingFor] of a title, or of the first of a group's that waits. */
    fun waitingFor(item: MediaItem): String? = targets(item).firstNotNullOfOrNull(::waitingFor)

    /** Another grown-up may go on with it as themselves. */
    fun canTakeOver(item: MediaItem): Boolean =
        !session.offline && session.profile.value?.isGrownUp == true && targets(item).any(::waitsForSignIn)

    fun takeOver(item: MediaItem) {
        if (!canTakeOver(item)) return
        val by = session.profile.value?.id ?: return
        // Not `any`, which would stop at the first.
        if (targets(item).count { manager.takeOver(it.key, by) } > 0) Announcer.say(copy.resumed(item.name))
    }

    /** Whom a verdict is for. Another one's is worth nothing. */
    private data class Viewer(
        val server: String?,
        val profile: JellyfinUser?,
        val caps: Map<String, KidRating>,
        val address: ServerAddress?,
        val answers: Int,
    )

    private fun viewer() = Viewer(
        session.activeServerId.value, session.profile.value, vm.kidRatings.value, session.effectiveAddress.value,
        answers.revision.value,
    )

    /** What [viewer] may see, judged only when something that matters to the gate has changed. */
    private class Verdict(val viewer: Viewer, val visible: Map<DownloadKey, DownloadRecord>) {
        /** Judged as it is now. */
        fun covers(record: DownloadRecord): Boolean =
            visible[record.key]?.let { it.item == record.item && it.seriesRating == record.seriesRating } == true
    }

    private fun verdict() = Verdict(viewer(), visible().associateBy { it.key })

    private val verdicts: Flow<Verdict> = flow {
        answers.ready()
        var prepared: Any? = null
        val viewers = combine(
            session.activeServerId, session.profile, vm.kidRatings, session.effectiveAddress, answers.revision,
        ) { _, _, _, _, _ -> viewer() }
        val changes = combine(manager.records.distinctUntilChanged(::onlyProgressDiffers), viewers) { _, viewer -> viewer }
        emitAll(
            changes.transformLatest { viewer ->
                val records = all()
                // At once and without asking anyone: a list for the last profile must not linger.
                emit(verdict())
                val wanted = viewer to records.mapTo(HashSet()) { it.itemId }
                if (wanted == prepared) return@transformLatest
                gate.prepare(records.map { it.item })
                prepared = wanted
                emit(verdict())
            }
        )
    }

    /**
     * This profile's records as they change. An episode the gate can't judge
     * yet appears once its series is known. A running save moves several times
     * a second and judges nothing again.
     */
    val visibleRecords: Flow<List<DownloadRecord>> = combine(verdicts, manager.records) { verdict, records ->
        // Judged for someone else, who is still being answered: nothing yet.
        if (verdict.viewer != viewer()) emptyList() else records.values.filter(verdict::covers)
    }.distinctUntilChanged()

    private fun onlyProgressDiffers(a: Map<DownloadKey, DownloadRecord>, b: Map<DownloadKey, DownloadRecord>): Boolean =
        a.size == b.size && a.all { (key, x) ->
            val y = b[key]
            y != null && x.phase == y.phase && x.item == y.item && x.seriesRating == y.seriesRating && x.groupId == y.groupId
        }

    /** What the active profile sees of [item]'s saving; a group's children add up. */
    fun state(item: MediaItem, totalMembers: Int? = null): DownloadRecord? =
        if (item.isGroup) {
            DownloadsLogic.groupState(item, children(item), totalMembers)
        } else {
            record(item.id)?.takeIf(::isVisible)
        }

    /** [state] out of a list that is already [visible]'s. */
    internal fun stateAmong(visible: List<DownloadRecord>, item: MediaItem, totalMembers: Int? = null): DownloadRecord? =
        if (item.isGroup) {
            DownloadsLogic.groupState(item, visible.filter { it.belongsTo(item.id) }, totalMembers)
        } else {
            visible.firstOrNull { it.itemId == item.id }
        }

    fun stateFlow(item: MediaItem, totalMembers: Int? = null): Flow<DownloadRecord?> =
        visibleRecords.map { stateAmong(it, item, totalMembers) }.distinctUntilChanged()

    /** The visible records saved with a series or box set. */
    fun children(group: MediaItem): List<DownloadRecord> = visible().filter { it.belongsTo(group.id) }

    fun summary(group: MediaItem): GroupDownloadSummary = GroupDownloadSummary.of(children(group))

    /** Opening [item] with no server shows this profile something that plays. */
    fun hasOfflineContent(item: MediaItem): Boolean = OfflineLibrary.hasContent(item, visible())

    /** The line for a title whose saved copy is another version; else null. */
    fun savedCopyNote(item: MediaItem, versions: List<MediaVersion>): String? {
        val saved = record(item.id)?.takeIf(::isVisible) ?: return null
        return MediaVersions.savedCopyNote(
            hasSavedCopy = saved.phase == DownloadPhase.DONE,
            savedSourceId = saved.mediaSourceId,
            selectedSourceId = vm.chosenVersion(item) ?: item.id,
            itemId = item.id,
            versions = versions,
        )
    }

    /**
     * The saved picture, the item's own or (backdrop, logo) its series'. Null
     * when there is none; the caller loads it from the server as before. Coil
     * takes the file as it is.
     */
    fun artwork(item: MediaItem, kind: ImageKind): File? {
        key(item.id)?.let { manager.localArtwork(it, kind) }?.let { return it }
        val inherits = kind == ImageKind.BACKDROP || kind == ImageKind.LOGO
        val series = item.seriesId?.takeIf { inherits && item.type == JellyfinItemType.EPISODE } ?: return null
        return key(series)?.let { manager.localArtwork(it, kind) }
    }

    // Lists for screens with no server. All gated.

    /** A title, series or box set as it was saved, with this profile's watch state. */
    fun savedItem(id: String): MediaItem? {
        record(id)?.takeIf { it.phase == DownloadPhase.DONE && isVisible(it) }?.let { return withWatchState(it.item) }
        val group = savedGroup(id) ?: OfflineLibrary.everything(visible(), ::savedGroup).firstOrNull { it.id == id }
        return group?.let(::rated)?.takeUnless { vm.isBlocked(it) || isGroupWithheld(it) }
    }

    /** A series or box set the server has not shown this kid, whatever it shows of its members. */
    private fun isGroupWithheld(item: MediaItem): Boolean =
        item.isGroup && gate.activeCap != null && answers.of(item.id) != true

    private fun savedGroup(id: String): MediaItem? = key(id)?.let { manager.groups.value[it] }?.item

    /** A saved series is judged by the gate's rating for it, never the copy's own. */
    private fun rated(item: MediaItem): MediaItem =
        if (item.isSeries) item.copy(officialRating = ParentalRating.normalized(gate.knownSeriesRating(item.id))) else item

    fun episodes(seriesId: String): List<MediaItem> =
        OfflineLibrary.episodes(seriesId, visible()).filter(::isPlayableHere).map(::withWatchState)

    fun members(boxSetId: String): List<MediaItem> =
        OfflineLibrary.members(boxSetId, visible()).filter(::isPlayableHere).map(::withWatchState)

    /** [episodes], once the manifest is read and the gate can judge them (it may have to ask). */
    suspend fun awaitEpisodes(seriesId: String): List<MediaItem> {
        awaitLoaded()
        gate.prepare(OfflineLibrary.episodes(seriesId, all()))
        return episodes(seriesId)
    }

    /** [members], likewise. */
    suspend fun awaitMembers(boxSetId: String): List<MediaItem> {
        awaitLoaded()
        gate.prepare(OfflineLibrary.members(boxSetId, all()))
        return members(boxSetId)
    }

    /** Everything, one tile per series; newest first. */
    fun everything(): List<MediaItem> = tiles(OfflineLibrary.everything(visible(), ::savedGroup))

    /** What a library holds of it ("movies", "tvshows", …). */
    fun library(collectionType: String?): List<MediaItem> =
        tiles(OfflineLibrary.library(collectionType, visible(), ::savedGroup))

    fun search(term: String): List<MediaItem> = OfflineLibrary.search(term, visible()).map(::withWatchState)

    private fun tiles(items: List<MediaItem>): List<MediaItem> =
        items.map { if (it.isSeries) rated(it) else withWatchState(it) }
            .filterNot { vm.isBlocked(it) || isGroupWithheld(it) }

    /** A finished copy is on this TV (the file, not just the record). */
    fun isPlayableHere(item: MediaItem): Boolean = key(item.id)?.let(manager::localVideo) != null

    /** Opening or playing [item] offline leads to a file. */
    fun canPlayOffline(item: MediaItem): Boolean = when {
        item.isSeries -> episodes(item.id).isNotEmpty()
        item.isCollection -> members(item.id).isNotEmpty()
        else -> isPlayableHere(item)
    }

    // Storage

    /** All of this TV's, as Settings shows it to a grown-up: nothing by title or profile. */
    val storageUsed: Long get() = manager.storageUsed

    /** [storageUsed] for a screen: it looks at the disk. */
    suspend fun measureStorage(): Long = withContext(io) { manager.storageUsed }

    fun freeSpace(): Long? = manager.freeSpace()

    fun estimatedBytes(item: MediaItem, quality: DownloadQuality, sourceSize: Long?): Long? =
        DownloadEstimates.estimate(item.runTimeTicks, quality, sourceSize)

    /** The Save menu for [item], sized from the version this profile chose. */
    suspend fun saveOptions(item: MediaItem): SaveOptions {
        val source = if (item.isGroup || vm.isBlocked(item)) null else source(item, vm.chosenVersion(item))
        val offered = DownloadEstimates.offeredQualities(item.runTimeTicks.takeUnless { item.isGroup }, source?.size)
        return SaveOptions(
            options = offered.map { quality ->
                val bytes = if (item.isGroup) null else size(item, quality, source)
                SaveOption(quality, bytes, fits = bytes == null || manager.hasCapacity(bytes))
            },
            note = listOfNotNull(
                DownloadEstimates.onlyOriginalNote(offered),
                // The server compared the file with what this device says it decodes.
                DownloadCopy.ORIGINAL_MAY_NOT_PLAY.takeIf { source?.supportsDirectPlay == false },
            ).joinToString(" ").ifEmpty { null },
        )
    }

    private fun size(item: MediaItem, quality: DownloadQuality, source: MediaSourceInfo?): Long? =
        if (source == null) DownloadEstimates.estimate(item.runTimeTicks, quality, null) else DownloadPlanner.size(item, quality, source)

    private suspend fun source(item: MediaItem, version: String?): MediaSourceInfo? = quietly {
        val sources = client.playbackInfo(
            item.id, profile = vm.deviceProfileFactory(client.maxStreamingBitrate), mediaSourceId = version,
        ).mediaSources
        MediaVersions.select(sources, version)
    }

    // Saving

    fun request(item: MediaItem, quality: DownloadQuality? = null) {
        vm.viewModelScope.launch { requestNow(item, quality) }
    }

    /** Queues a title, every episode of a series, or every member of a box set. */
    internal suspend fun requestNow(item: MediaItem, quality: DownloadQuality? = null) {
        val serverId = session.activeServerId.value ?: return
        val profileId = session.profile.value?.id ?: return
        fun isStillHere() = session.activeServerId.value == serverId && session.profile.value?.id == profileId
        if (session.offline) {
            vm.error.value = copy.needsConnection
            return
        }
        awaitLoaded()
        gate.prepare(listOf(item))
        if (!isStillHere() || vm.isBlocked(item)) return
        val wanted = quality ?: chosenQuality.value
        when {
            item.isSeries -> {
                storageAlerted -= item.id
                val episodes = quietly { client.episodes(item.id) }
                    ?.filter { it.type == JellyfinItemType.EPISODE && !it.isVirtual }
                if (episodes == null) {
                    if (isStillHere()) vm.error.value = copy.saveAllFailed
                    return
                }
                gate.prepare(listOf(item) + episodes)
                if (!isStillHere()) return
                val rating = seriesRating(item.id) ?: ParentalRating.normalized(item.officialRating)
                saveAll(item, episodes, wanted, serverId, profileId, rating, ::isStillHere)
            }
            item.isCollection -> {
                storageAlerted -= item.id
                val members = vm.collections.members(item, reload = true).orEmpty()
                gate.prepare(members)
                if (!isStillHere()) return
                if (members.isEmpty()) {
                    vm.error.value = copy.saveAllFailed
                    return
                }
                saveAll(item, members.filter { !it.isGroup }, wanted, serverId, profileId, null, ::isStillHere)
            }
            else -> saveOne(item, wanted, serverId, profileId, ::isStillHere)
        }
    }

    private suspend fun saveAll(
        group: MediaItem,
        items: List<MediaItem>,
        quality: DownloadQuality,
        serverId: String,
        profileId: String,
        seriesRating: String?,
        isStillHere: () -> Boolean,
    ) {
        // A list says too little about what a kid may see: each is asked for.
        val asked = if (gate.activeCap == null) {
            null
        } else {
            askEach((listOf(group) + items.filterNot(vm::isBlocked)).flatMap(::judgedBy).distinct(), isStillHere) { client.item(it) }
        }
        // A failed one is tried again, one that waits for someone else goes on
        // as this profile; everything else that exists is left alone.
        val eligible = items.filter { item ->
            !vm.isBlocked(item) && asked?.refuses(item) != true &&
                record(item.id).let { it == null || it.phase == DownloadPhase.FAILED || waitsForSignIn(it) }
        }
        val permits = Semaphore(SIZING_CONCURRENCY)
        val sized = coroutineScope {
            eligible.map { item ->
                async { item to permits.withPermit { size(item, quality, source(item, null)) } }
            }.awaitAll()
        }
        // The profile may have changed while the server was sizing them.
        if (!isStillHere()) return
        val known = sized.sumOf { it.second ?: 0L }
        if (!manager.hasCapacity(known)) {
            vm.error.value = copy.notEnoughStorage(group.name)
            return
        }
        asked?.let { answers.note(it.answers) }
        for ((item, bytes) in sized) {
            if (vm.isBlocked(item)) continue
            manager.enqueue(
                DownloadRequest(
                    serverId = serverId, item = item, quality = quality, groupId = group.id,
                    seriesRating = seriesRating, requestedBy = profileId, estimatedBytes = bytes,
                )
            )
        }
    }

    private suspend fun saveOne(
        item: MediaItem,
        quality: DownloadQuality,
        serverId: String,
        profileId: String,
        isStillHere: () -> Boolean,
    ) {
        storageAlerted -= item.seriesId ?: item.id
        // Cards carry trimmed metadata, and the record is what offline shows.
        val opened = askEach(listOf(item.id), isStillHere) { client.item(it) }
        if (!isStillHere()) return
        if (gate.activeCap != null) answers.note(opened.answers)
        if (gate.activeCap != null && opened.answers[item.id] == false) return
        val fresh = opened.items.firstOrNull()
        val full = when {
            fresh == null -> item
            // An extra keeps the rating its title lent it; a title that lost its own has none.
            ParentalRating.normalized(fresh.officialRating) == null && item.ratingLentBy != null ->
                fresh.copy(officialRating = item.officialRating, ratingLentBy = item.ratingLentBy)
            else -> fresh
        }
        gate.prepare(listOf(full))
        val seriesId = full.seriesId?.takeIf { full.type == JellyfinItemType.EPISODE && it.isNotEmpty() }
        var rating = seriesId?.let(::seriesRating)
        if (seriesId != null && rating == null) {
            quietly { client.item(seriesId) }?.let { series ->
                if (isStillHere()) gate.noteSeriesRatings(listOf(series))
                rating = ParentalRating.normalized(series.officialRating).orEmpty()
            }
        }
        val version = vm.chosenVersion(item)
        val bytes = size(full, quality, source(full, version))
        if (!isStillHere() || vm.isBlocked(full)) return
        if (bytes != null && !manager.hasCapacity(bytes) && record(full.id)?.phase != DownloadPhase.DONE) {
            vm.error.value = copy.notEnoughStorage(DownloadDisplay.title(full))
            return
        }
        if (gate.activeCap != null) {
            // Everything it is judged by, and not by way of a list.
            val asked = askEach(judgedBy(full) - full.id, isStillHere) { client.item(it) }
            if (!isStillHere()) return
            answers.note(asked.answers)
            if (asked.refuses(full)) return
        }
        manager.enqueue(
            DownloadRequest(
                serverId = serverId, item = full, quality = quality, groupId = seriesId, seriesRating = rating,
                mediaSourceId = version, requestedBy = profileId, estimatedBytes = bytes,
            )
        )
    }

    /** [DownloadsLogic.judgedBy] of a title there is no record of yet. */
    private fun judgedBy(item: MediaItem): List<String> =
        listOfNotNull(item.id, item.seriesId?.takeIf { item.type == JellyfinItemType.EPISODE && it.isNotEmpty() }, item.ratingLentBy)

    private fun Asked.refuses(item: MediaItem): Boolean = judgedBy(item).any { answers[it] == false }

    private fun seriesRating(seriesId: String): String? = gate.knownSeriesRating(seriesId)

    /** Pauses a title, or a group's running children; nothing is lost. */
    fun pause(item: MediaItem) {
        val running = targets(item).filter(DownloadsLogic::canPause)
        running.forEach { manager.pause(it.key) }
        if (running.isNotEmpty()) Announcer.say(copy.paused(item.name))
    }

    /** Carries on with what is paused and tries again what failed. */
    fun resume(item: MediaItem) {
        val by = session.profile.value?.id
        var any = false
        for (record in targets(item)) {
            any = when (record.phase) {
                DownloadPhase.PAUSED -> manager.resume(record.key, by)
                DownloadPhase.FAILED -> manager.retry(record.key, by)
                else -> false
            } || any
        }
        if (any) Announcer.say(copy.resumed(item.name))
    }

    /** Stops what is running and removes what is saved; a group's whole lot. Ask first. */
    fun cancelOrDelete(item: MediaItem) = targets(item).forEach { manager.delete(it.key) }

    /** "Stop downloading the rest": a group's unfinished children go, saved ones stay. */
    fun stopUnfinished(group: MediaItem) = targets(group).filter { it.isUnfinished }.forEach { manager.delete(it.key) }

    /** Everything unfinished this profile can see. */
    fun stopAll() = visible().filter { it.isUnfinished }.forEach { manager.delete(it.key) }

    /**
     * Everything saved on this TV, every server and profile. For Settings, after
     * its parent proof and its question; refused when Settings is locked.
     */
    fun clearAll(): Boolean {
        if (!session.settingsAccessGranted) return false
        manager.deleteAll()
        return true
    }

    /** Only what this profile can see: a kid's "remove" never reaches what they can't. */
    private fun targets(item: MediaItem): List<DownloadRecord> =
        if (item.isGroup) children(item) else listOfNotNull(record(item.id)?.takeIf(::isVisible))

    private fun ended(event: DownloadEvent) {
        val record = event.record
        if (event is DownloadEvent.Completed) kidsToAsk.trySend(Unit)
        // What another profile saved is not announced to this one, nor
        // anything to whoever is looking at the profile picker.
        if (!session.sessionOnScreen || !isVisible(record)) return
        val name = DownloadDisplay.title(record.item)
        when (event) {
            is DownloadEvent.Completed -> Announcer.say(copy.finished(name))
            is DownloadEvent.Failed -> {
                Announcer.say(copy.failed(name))
                val full = record.failureReason == DownloadFailureReason.INSUFFICIENT_STORAGE
                // Once for a whole save-all, not once per episode.
                if (full && storageAlerted.add(record.groupId ?: record.itemId)) vm.error.value = copy.notEnoughStorage(name)
            }
        }
        happened.tryEmit(event)
    }

    // Playback

    /** The finished copy of [item] on this TV, whoever saved it. The caller gates. */
    internal fun localCopy(item: MediaItem): DownloadRecord? = record(item.id)?.takeIf { manager.localVideo(it.key) != null }

    /**
     * The copy that may stand in for [item]: the chosen version, except offline,
     * where another version beats a dead Play button.
     */
    internal suspend fun playableCopy(item: MediaItem): DownloadRecord? {
        awaitLoaded()
        val saved = localCopy(item) ?: return null
        val matches = MediaVersions.savedCopyMatches(saved.mediaSourceId, vm.chosenVersion(item), item.id)
        return saved.takeIf { session.offline || matches }
    }

    internal fun videoFile(record: DownloadRecord): File? = manager.localVideo(record.key)

    internal fun subtitleFile(record: DownloadRecord, index: Int): File? =
        record.subtitles.firstOrNull { it.index == index }?.let { manager.subtitleFile(record, it) }

    /** The manifest is read, and what the active profile was answered about it. */
    internal suspend fun awaitLoaded() {
        manager.awaitLoaded()
        answers.ready()
    }

    // Watch state and ratings, kept current while the server can be asked

    private val watchStateSerializer = MapSerializer(String.serializer(), UserItemData.serializer())

    /** Whose it is, and it: never one without the other. */
    @Volatile private var watchState: Pair<String, Map<String, UserItemData>>? = null
    private val refreshing = Mutex()

    private fun userKey(): String? {
        val server = session.activeServerId.value ?: return null
        val profile = session.profile.value?.id ?: return null
        return PersistenceKeys.userKey(PersistenceKeys.SAVED_WATCH_STATE, server, profile)
    }

    private fun loadWatchState(): Map<String, UserItemData> {
        val key = userKey() ?: return emptyMap()
        watchState?.let { (owner, state) -> if (owner == key) return state }
        return (persistence.load(key, watchStateSerializer) ?: emptyMap()).also { watchState = key to it }
    }

    /** [loadWatchState], before anything on Main asks for it. */
    private suspend fun readWatchState() {
        val key = userKey() ?: return
        if (watchState?.first == key) return
        val stored = withContext(io) { persistence.load(key, watchStateSerializer) } ?: emptyMap()
        if (watchState?.first != key && userKey() == key) watchState = key to stored
    }

    /**
     * A saved item as THIS profile left it. Records carry no one's watch state;
     * this is what the server last said about this profile, with what they have
     * finished here and not yet reported on top.
     */
    internal fun withWatchState(item: MediaItem): MediaItem {
        val known = loadWatchState()[item.id]
        val finishedHere = vm.pendingProgressSync[item.id]?.isFinished == true
        val data = if (finishedHere) (known ?: UserItemData()).copy(played = true, playbackPositionTicks = 0) else known
        return item.copy(userData = data)
    }

    /**
     * Asks the server again about everything saved: a title re-rated since must
     * not stay visible because it is on this TV, and the offline pages need this
     * profile's watched marks. What it refuses a kid is kept too, so that it
     * stays refused offline; a question without an answer changes nothing.
     */
    internal suspend fun refreshFromServer() {
        awaitLoaded()
        refreshing.withLock { refreshNow() }
        kidsToAsk.trySend(Unit)
    }

    private suspend fun refreshNow() {
        val key = userKey() ?: return
        if (session.offline) return
        val serverId = session.activeServerId.value ?: return
        val records = all()
        if (records.isEmpty()) return
        val isKid = gate.activeCap != null
        fun isStillHere() = userKey() == key && !session.offline && (gate.activeCap != null) == isKid
        val ids = idsOf(records).toList()
        val asked = if (isKid) askEach(ids, ::isStillHere) { client.item(it) } else null
        val answered = asked?.items ?: listed(ids, records, ::isStillHere) ?: return
        if (userKey() != key || (gate.activeCap != null) != isKid) return
        val series = answered.filter { it.isSeries }
        gate.noteSeriesRatings(series)
        manager.applyRatings(serverId, answered, series.associate { it.id to ParentalRating.normalized(it.officialRating).orEmpty() })
        val current = all()
        // A grown-up's answers would gate nothing, and they are out of a list.
        asked?.let { answers.note(it.answers, keep = idsOf(current)::contains) }
        val saved = current.mapTo(HashSet()) { it.itemId }
        val next = loadWatchState().filterKeys { it in saved } +
            answered.filter { it.id in saved }.mapNotNull { item -> item.userData?.let { item.id to it } }
        watchState = key to next
        persistence.save(key, watchStateSerializer, next)
    }

    private fun idsOf(records: List<DownloadRecord>): Set<String> =
        records.flatMapTo(LinkedHashSet()) { DownloadsLogic.judgedBy(it) + listOfNotNull(it.groupId) }.apply { remove("") }

    /** What the server says of [ids] in lists; null when it didn't. Enough for ratings and watched marks, not to show a kid by. */
    private suspend fun listed(ids: List<String>, records: List<DownloadRecord>, isStillHere: () -> Boolean): List<MediaItem>? {
        val listed = mutableListOf<MediaItem>()
        for (chunk in ids.chunked(FETCH_CHUNK)) {
            listed += quietly { client.items(ItemQuery(recursive = true, ids = chunk)) } ?: return null
            if (!isStillHere()) return null
        }
        // A list by ids may leave extras out; only then is each one asked for by itself.
        val found = listed.mapTo(HashSet()) { it.id }
        val extras = records.filter { it.item.type == JellyfinItemType.VIDEO && it.itemId !in found }.map { it.itemId }
        return listed + askEach(extras, isStillHere) { client.item(it) }.items
    }

    /** What the server said, title by title: shown (true) or refused (false); absent when it said nothing. */
    private class Asked(val items: List<MediaItem>, val answers: Map<String, Boolean>)

    /**
     * Asks for each of [ids] by itself, a few at a time. A list by ids won't
     * do: Jellyfin 12.4 puts into one what is in a library this account may
     * not open. Only a 403 or 404 is a refusal. Where the server goes away,
     * the rest isn't asked.
     */
    private suspend fun askEach(
        ids: List<String>,
        isStillHere: () -> Boolean,
        ask: suspend (id: String) -> MediaItem,
    ): Asked = coroutineScope {
        val permits = Semaphore(ASK_CONCURRENCY)
        val away = AtomicBoolean(false)
        val answers = ids.map { id ->
            async {
                permits.withPermit {
                    if (away.get() || !isStillHere()) return@withPermit null
                    try {
                        val item = ask(id)
                        Triple(id, item.takeIf { it.id == id }, true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: JellyfinException.Http) {
                        Triple(id, null, false).takeIf { e.status == 403 || e.status == 404 }
                    } catch (_: IOException) {
                        away.set(true)
                        null
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull()
        Asked(answers.mapNotNull { it.second }, answers.associate { it.first to it.third })
    }

    /**
     * What somebody else saved stays hidden from a kid offline until the
     * server has shown it to them, and a kid may not be in again before the
     * server is away. So each kid with a sign-in kept on this TV is asked for
     * now, with that sign-in and for what they were never answered, and the
     * answers are theirs alone. It widens nothing: the cap still judges what
     * the server shows them, and their own next refresh asks it all again.
     */
    private suspend fun askForKids() {
        val serverId = session.activeServerId.value ?: return
        val base = session.connectedAddress(serverId) ?: return
        val ids = idsOf(all().filter { it.phase == DownloadPhase.DONE })
        for (user in session.users.value) {
            // The one who is in asks for themselves.
            if (user.isGrownUp || user.id == session.profile.value?.id) continue
            val token = session.storedToken(serverId, user.id) ?: continue
            val unasked = withContext(io) { ids - answers.stored(serverId, user.id).keys }
            fun isStillHere() = session.connectedAddress(serverId) == base && session.storedToken(serverId, user.id) == token
            val asked = askEach(unasked.toList(), ::isStillHere) { client.itemAs(it, user.id, token, base) }
            if (asked.answers.isNotEmpty() && isStillHere()) {
                withContext(io) { answers.fillIn(serverId, user.id, asked.answers) }
            }
        }
    }

    /** The server's word on one title, met in passing; kept only for what is saved. */
    internal fun noteAnswer(id: String, shown: Boolean) {
        // Nobody asks what a grown-up was answered.
        if (gate.activeCap == null) return
        if (all().any { id in DownloadsLogic.judgedBy(it) || it.groupId == id }) answers.note(mapOf(id to shown))
    }

    /** The server has said no to the active kid about [record] or what it is judged by. */
    internal fun isRefused(record: DownloadRecord): Boolean = gate.activeCap != null && answers.refuses(record)

    /** A kid may not be given this copy: refused, or never answered for. */
    internal fun isCopyWithheld(record: DownloadRecord): Boolean = isWithheld(record)

    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        internal const val QUALITY_SETTING = "downloadQuality"
        private const val FETCH_CHUNK = 50
        private const val SIZING_CONCURRENCY = 6
        private const val ASK_CONCURRENCY = 4
    }
}
