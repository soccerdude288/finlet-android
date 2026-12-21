package app.finlet.core.download

import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.parental.ParentalRating
import app.finlet.core.playback.MediaVersions
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One title to save. [item] carries no one's watch state by the time it is stored. */
data class DownloadRequest(
    val serverId: String,
    val item: MediaItem,
    val quality: DownloadQuality,
    val groupId: String? = null,
    val seriesRating: String? = null,
    val mediaSourceId: String? = null,
    val requestedBy: String? = null,
    val estimatedBytes: Long? = null,
)

/**
 * The offline engine: the manifest, the queue and the state machine (port of
 * DownloadManager.swift). One transfer at a time, oldest request first: these
 * TVs have little storage and the server transcodes on the fly.
 *
 * A process that dies leaves its queue in the manifest and its bytes in the
 * partial file; [start] puts both back to work.
 *
 * Knows nothing about profiles. Who may see a record is the gate's business,
 * and every caller must ask it.
 */
class DownloadManager(
    private val store: DownloadStore,
    private val root: File,
    private val transfer: DownloadTransfer,
    private val scope: CoroutineScope,
    /** Null = can't be known. A full disk is 0, and that is not the same. */
    private val freeBytes: () -> Long? = { if (root.exists()) root.usableSpace else null },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val all = MutableStateFlow<Map<DownloadKey, DownloadRecord>>(emptyMap())
    private val savedGroups = MutableStateFlow<Map<DownloadKey, SavedGroup>>(emptyMap())
    private val happened =
        MutableSharedFlow<DownloadEvent>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val transferring = MutableStateFlow(false)
    private val loaded = CompletableDeferred<Unit>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val saves = Channel<Unit>(Channel.CONFLATED)

    private var running: Pair<DownloadKey, Job>? = null
    private var started = false

    /** The manifest named everything in [root], so what no record names is rubbish. */
    private var trusted = true

    /** The file on disk holds no more than was read; else it is set aside before a save. */
    private var intact = true
    private var lastSalt = 0L

    /** Waiting for something outside to change; tried again after [wake]. */
    private val parked = HashSet<DownloadKey>()

    /** Every record on this TV, all servers, unfiltered. */
    val records: StateFlow<Map<DownloadKey, DownloadRecord>> = all.asStateFlow()

    /** Saved series and box sets, for their own pages. */
    val groups: StateFlow<Map<DownloadKey, SavedGroup>> = savedGroups.asStateFlow()

    val events: SharedFlow<DownloadEvent> = happened.asSharedFlow()

    /** A transfer is under way, so the process must be kept alive. */
    val isTransferring: StateFlow<Boolean> = transferring.asStateFlow()

    /** Reads the manifest and starts working. Safe to call more than once. */
    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
        }
        scope.launch {
            reconcile()
            loaded.complete(Unit)
            launch { for (signal in saves) persist() }
            // Nothing changed yet; a manifest that couldn't be read may be readable next time.
            if (intact) save()
            work()
        }
    }

    /** The manifest has been read; before this [records] is empty. */
    suspend fun awaitLoaded() = loaded.await()

    /** Something changed outside (a network, a sign-in): try what was waiting. */
    fun wake() {
        wake.trySend(Unit)
    }

    /**
     * A sign-in may be gone: a transfer that may no longer run is stopped and
     * waits, with what it has.
     */
    fun recheck() {
        val (key, job) = synchronized(lock) { running } ?: return
        val record = all.value[key] ?: return
        if (transfer.canRun(record)) return
        requeueStopped(key)
        job.cancel()
    }

    // Storage

    fun freeSpace(): Long? = freeBytes()

    /** Room for [bytes] more, beyond what is already promised to the queue. */
    fun hasCapacity(bytes: Long): Boolean =
        StorageBudget.fits(bytes, freeBytes(), all.value.values.sumOf(StorageBudget::remaining))

    /**
     * Everything here, all servers: what is saved, what is half-way, pictures,
     * and folders nothing names any more. Looks at the disk: not on Main.
     */
    val storageUsed: Long
        get() {
            val done = all.value.values.filter { it.phase == DownloadPhase.DONE }
            val onDisk = root.walkBottomUp().filter { it.isFile && it.parentFile != root }.sumOf { it.length() }
            // A finished file counts as what it was saved as.
            return onDisk + done.sumOf { record ->
                val length = videoFile(record)?.length() ?: 0L
                (record.totalBytes ?: length) - length
            }
        }

    // Files

    fun localVideo(key: DownloadKey): File? =
        all.value[key]?.takeIf { it.phase == DownloadPhase.DONE }?.let(::videoFile)?.takeIf { it.isFile }

    /** The picture saved for a title, series or box set; null when there is none. */
    fun localArtwork(key: DownloadKey, kind: ImageKind): File? {
        val record = all.value[key]
        val group = savedGroups.value[key]
        val folder = when {
            record?.hasArtwork(kind) == true -> record.folder
            group != null && kind.wire in group.artwork -> group.folder
            else -> return null
        }
        return File(folderFile(folder) ?: return null, DownloadNames.artwork(kind)).takeIf { it.isFile }
    }

    fun subtitleFile(record: DownloadRecord, track: SavedTrack): File? {
        val name = DownloadNames.checked(track.fileName) ?: return null
        return folderFile(record.folder)?.let { File(it, name) }?.takeIf { it.isFile }
    }

    private fun folderFile(folder: String): File? = DownloadNames.checked(folder)?.let { File(root, it) }

    private fun videoFile(record: DownloadRecord): File? {
        val name = DownloadNames.checked(record.fileName) ?: return null
        return folderFile(record.folder)?.let { File(it, name) }
    }

    private fun partial(record: DownloadRecord): File? =
        folderFile(record.folder)?.let { File(it, DownloadNames.PARTIAL) }

    // Requests

    /**
     * Queues [request], visible at once. A title that is already saved or on
     * its way is left alone, unless the OTHER version of it is wanted: one
     * saved copy per title. One that waits for somebody who isn't signed in
     * goes on as whoever asks for it now.
     */
    fun enqueue(request: DownloadRequest) {
        val key = DownloadKey(request.serverId, request.item.id)
        synchronized(lock) {
            val existing = all.value[key]
            var keeping: DownloadRecord? = null
            if (existing != null) {
                val sameVersion =
                    MediaVersions.savedCopyMatches(existing.mediaSourceId, request.mediaSourceId, key.itemId)
                when (existing.phase) {
                    DownloadPhase.QUEUED, DownloadPhase.DOWNLOADING -> {
                        if (sameVersion) {
                            takeOver(existing, request.requestedBy)
                            return
                        }
                        delete(key)
                    }
                    DownloadPhase.DONE -> {
                        if (sameVersion && localVideo(key) != null) return
                        delete(key)
                    }
                    DownloadPhase.FAILED, DownloadPhase.PAUSED ->
                        // What is on disk belongs to the copy that made it.
                        if (sameVersion && existing.quality == request.quality) keeping = existing else delete(key)
                }
            }
            val record = DownloadRecord(
                serverId = request.serverId,
                itemId = request.item.id,
                phase = DownloadPhase.QUEUED,
                item = snapshot(request.item),
                groupId = request.groupId,
                seriesRating = request.seriesRating,
                createdAt = now(),
                quality = request.quality,
                mediaSourceId = request.mediaSourceId,
                requestedBy = request.requestedBy,
                estimatedBytes = request.estimatedBytes,
                folder = DownloadNames.folder(request.serverId, request.item.id, salt()),
            )
            parked -= key
            all.value += key to if (keeping == null) {
                record
            } else {
                record.copy(
                    folder = keeping.folder, progress = keeping.progress, bytesWritten = keeping.bytesWritten,
                    totalBytes = keeping.totalBytes, validator = keeping.validator, artwork = keeping.artwork,
                    estimatedBytes = request.estimatedBytes ?: keeping.estimatedBytes,
                    groupId = request.groupId ?: keeping.groupId,
                    seriesRating = request.seriesRating ?: keeping.seriesRating,
                )
            }
        }
        save()
        wake()
    }

    /** Stops a transfer and keeps its bytes. */
    fun pause(key: DownloadKey) {
        val job = synchronized(lock) {
            val record = all.value[key] ?: return
            if (record.phase != DownloadPhase.QUEUED && record.phase != DownloadPhase.DOWNLOADING) return
            all.value += key to record.copy(phase = DownloadPhase.PAUSED)
            running?.takeIf { it.first == key }?.second
        }
        job?.cancel()
        save()
        wake()
    }

    /** Carries on with a paused download. False when it wasn't paused. */
    fun resume(key: DownloadKey, requestedBy: String? = null): Boolean = requeue(key, DownloadPhase.PAUSED, requestedBy)

    /** Tries a failed download again. False when it hadn't failed. */
    fun retry(key: DownloadKey, requestedBy: String? = null): Boolean = requeue(key, DownloadPhase.FAILED, requestedBy)

    private fun requeue(key: DownloadKey, from: DownloadPhase, requestedBy: String?): Boolean {
        synchronized(lock) {
            val record = all.value[key]?.takeIf { it.phase == from } ?: return false
            parked -= key
            all.value += key to record.copy(
                phase = DownloadPhase.QUEUED,
                failureReason = null,
                requestedBy = requestedBy ?: record.requestedBy,
            )
        }
        save()
        wake()
        return true
    }

    /** Makes a waiting save [by]'s own, when it can't go on as it is and could as theirs. */
    fun takeOver(key: DownloadKey, by: String): Boolean =
        all.value[key]?.takeIf { it.phase == DownloadPhase.QUEUED }?.let { takeOver(it, by) } == true

    private fun takeOver(record: DownloadRecord, by: String?): Boolean {
        if (by == null || by == record.requestedBy) return false
        val theirs = record.copy(requestedBy = by)
        if (transfer.canRun(record) || !transfer.canRun(theirs)) return false
        synchronized(lock) {
            val current = all.value[record.key]?.takeIf { it.phase == DownloadPhase.QUEUED && it.folder == record.folder } ?: return false
            parked -= record.key
            all.value += record.key to current.copy(requestedBy = by)
        }
        save()
        wake()
        return true
    }

    /** Whoever [isGone] says was deleted on [serverId]: nobody will ever sign in as them, so their saves are no one's. */
    fun disown(serverId: String, isGone: (requestedBy: String) -> Boolean) =
        changeRequester(serverId) { by -> if (by != null && isGone(by)) null else by }

    /** [by] looks after the saves on [serverId] that are no one's. */
    fun adopt(serverId: String, by: String) {
        if (changeRequester(serverId) { it ?: by }) wake()
    }

    private fun changeRequester(serverId: String, change: (String?) -> String?): Boolean {
        synchronized(lock) {
            val next = all.value.mapValues { (key, record) ->
                val by = if (key.serverId == serverId && record.isUnfinished) change(record.requestedBy) else record.requestedBy
                if (by == record.requestedBy) record else record.copy(requestedBy = by).also { parked -= key }
            }
            if (next == all.value) return false
            all.value = next
        }
        save()
        return true
    }

    /** Cancels an unfinished download or removes a saved one, with its files. */
    fun delete(key: DownloadKey) {
        val (record, job) = synchronized(lock) {
            val record = all.value[key] ?: return
            all.value -= key
            record to running?.takeIf { it.first == key }?.second
        }
        job?.cancel()
        removeFolder(record.folder)
        dropUnusedGroups()
        save()
        wake()
    }

    /** Everything, every server. */
    fun deleteAll() {
        val (removed, job, unknownFolders) = synchronized(lock) {
            val folders = all.value.values.map { it.folder } + savedGroups.value.values.map { it.folder }
            all.value = emptyMap()
            savedGroups.value = emptyMap()
            val unknown = !trusted
            // Asked for everything: there is nothing left to be careful about.
            trusted = true
            intact = true
            Triple(folders, running?.second, unknown)
        }
        job?.cancel()
        removed.forEach(::removeFolder)
        if (unknownFolders) {
            scope.launch {
                store.forgetSetAside()
                removeUnnamedFolders()
            }
        }
        save()
        wake()
    }

    /**
     * What the server says now about ratings: [fresh] items by id and
     * [seriesRatings] ("" = known unrated). Only ratings are taken. A saved
     * title re-rated since must not stay visible because it is offline; an
     * extra follows the title that lent it its rating.
     */
    fun applyRatings(serverId: String, fresh: List<MediaItem>, seriesRatings: Map<String, String>) {
        val byId = fresh.associateBy { it.id }
        fun rerated(item: MediaItem): MediaItem {
            val lender = item.ratingLentBy?.let(byId::get)
            val current = byId[item.id]?.let { withRatingOf(item, it) } ?: item
            return if (current.ratingLentBy == null || lender == null) {
                current
            } else {
                current.copy(officialRating = ParentalRating.effectiveRating(lender, lender.seriesId?.let(seriesRatings::get)))
            }
        }
        val changed = synchronized(lock) {
            val next = all.value.mapValues { (key, record) ->
                if (key.serverId != serverId) return@mapValues record
                record.copy(
                    item = rerated(record.item),
                    seriesRating = DownloadsLogic.seriesId(record)?.let(seriesRatings::get) ?: record.seriesRating,
                )
            }
            val nextGroups = savedGroups.value.mapValues { (key, group) ->
                if (key.serverId != serverId) group else group.copy(item = rerated(group.item))
            }
            val differs = next != all.value || nextGroups != savedGroups.value
            all.value = next
            savedGroups.value = nextGroups
            differs
        }
        if (changed) save()
    }

    /** [saved] rated as the server's [answer] is. A lent rating stays while the answer has none of its own. */
    private fun withRatingOf(saved: MediaItem, answer: MediaItem): MediaItem =
        if (ParentalRating.normalized(answer.officialRating) == null && saved.ratingLentBy != null) {
            saved
        } else {
            saved.copy(officialRating = answer.officialRating, ratingLentBy = null)
        }

    private fun snapshot(item: MediaItem): MediaItem = item.copy(
        userData = null,
        trickplay = null,
        imageBlurHashes = null,
        people = item.people?.take(MAX_PEOPLE),
    )

    private fun salt(): Long {
        lastSalt = maxOf(now(), lastSalt + 1)
        return lastSalt
    }

    /** No folder is ever used twice, so this can take its time. */
    private fun removeFolder(folder: String) {
        val directory = folderFile(folder) ?: return
        scope.launch { directory.deleteRecursively() }
    }

    private fun dropUnusedGroups() {
        val dropped = synchronized(lock) {
            // A record that couldn't be read may still need its series.
            if (!trusted) return
            val used = all.value.values.mapNotNullTo(HashSet()) { record -> groupKey(record) }
            val unused = savedGroups.value.filterKeys { it !in used }
            savedGroups.value -= unused.keys
            unused.values
        }
        dropped.forEach { removeFolder(it.folder) }
    }

    private fun groupKey(record: DownloadRecord): DownloadKey? =
        (DownloadsLogic.seriesId(record) ?: record.groupId)?.let { DownloadKey(record.serverId, it) }

    private fun save() {
        saves.trySend(Unit)
    }

    private fun persist() {
        val holdsMore = synchronized(lock) { !intact }
        if (holdsMore) {
            // Better unsaved than written over what couldn't be read.
            if (!store.setAside()) return
            synchronized(lock) { intact = true }
        }
        store.save(all.value.values, savedGroups.value.values)
        // Everything on disk is named again: there is nothing left to be careful about.
        if (synchronized(lock) { !trusted } && store.settle()) synchronized(lock) { trusted = true }
    }

    // Launch

    /** Brings the manifest and the disk back into agreement. */
    private fun reconcile() {
        val manifest = store.load()
        val kept = manifest.records.mapNotNull { record ->
            when (record.phase) {
                // A finished record whose file vanished is useless offline.
                DownloadPhase.DONE -> record.takeIf { videoFile(it)?.isFile == true }
                DownloadPhase.PAUSED, DownloadPhase.FAILED -> measured(record)
                DownloadPhase.QUEUED, DownloadPhase.DOWNLOADING ->
                    landed(record) ?: measured(record).copy(phase = DownloadPhase.QUEUED)
            }
        }
        val groupKeys = kept.mapNotNullTo(HashSet()) { groupKey(it) }
        // A record that couldn't be read may still need its series.
        val keptGroups = manifest.groups.filter { !manifest.trusted || it.key in groupKeys }
        synchronized(lock) {
            trusted = manifest.trusted
            intact = manifest.intact
            all.value = kept.associateBy { it.key } + all.value
            savedGroups.value = keptGroups.associateBy { it.key } + savedGroups.value
        }
        if (manifest.trusted) {
            removeUnnamedFolders()
        } else {
            // Known for what they are: the rest of a save whose film is gone.
            val folders = namedFolders()
            manifest.records.filter { it.phase == DownloadPhase.DONE && it.folder !in folders }.forEach { record ->
                folderFile(record.folder)?.takeIf { dir -> dir.listFiles()?.none { it.name.startsWith("video.") } == true }
                    ?.deleteRecursively()
            }
        }
    }

    private fun namedFolders(): Set<String> =
        all.value.values.mapTo(HashSet()) { it.folder } + savedGroups.value.values.map { it.folder }

    private fun removeUnnamedFolders() {
        val folders = namedFolders()
        root.listFiles()?.filter { it.isDirectory && it.name !in folders }?.forEach { it.deleteRecursively() }
    }

    /** How far an unfinished record got, by what is on disk. */
    private fun measured(record: DownloadRecord): DownloadRecord {
        val written = partial(record)?.length() ?: 0
        val total = record.totalBytes?.takeIf { it > 0 }
        return record.copy(
            bytesWritten = written,
            progress = if (total != null) (written.toDouble() / total).coerceIn(0.0, 1.0) else 0.0,
        )
    }

    /** The process died between the last byte and the manifest. */
    private fun landed(record: DownloadRecord): DownloadRecord? {
        val total = record.totalBytes ?: return null
        if (partial(record)?.exists() == true) return null
        val file = folderFile(record.folder)?.listFiles()
            ?.firstOrNull { it.name.startsWith("video.") && it.length() == total } ?: return null
        return record.copy(
            phase = DownloadPhase.DONE, progress = 1.0, bytesWritten = total, fileName = file.name, failureReason = null,
        )
    }

    // The queue

    private suspend fun work() {
        while (true) {
            val next = nextRunnable()
            if (next == null) {
                transferring.value = false
                wake.receive()
                synchronized(lock) { parked.clear() }
                continue
            }
            transferring.value = true
            val job = scope.launch(start = CoroutineStart.LAZY) { run(next) }
            synchronized(lock) { running = next to job }
            job.join()
            synchronized(lock) { running = null }
            // Stopped just as it said it was downloading: it is not.
            requeueStopped(next)
        }
    }

    private fun requeueStopped(key: DownloadKey) {
        synchronized(lock) {
            val record = all.value[key]?.takeIf { it.phase == DownloadPhase.DOWNLOADING } ?: return
            all.value += key to record.copy(phase = DownloadPhase.QUEUED)
        }
        save()
    }

    private fun nextRunnable(): DownloadKey? {
        val waiting = synchronized(lock) {
            all.value.values.filter { it.phase == DownloadPhase.QUEUED && it.key !in parked }
        }
        return waiting.sortedWith(compareBy({ it.createdAt }, { it.itemId })).firstOrNull(transfer::canRun)?.key
    }

    private fun live(key: DownloadKey): DownloadRecord? = all.value[key]
        ?.takeIf { it.phase == DownloadPhase.QUEUED || it.phase == DownloadPhase.DOWNLOADING }

    private suspend fun run(key: DownloadKey) {
        var attempt = 0
        var best = 0L
        while (true) {
            val record = live(key) ?: return
            var plan: DownloadPlan? = null
            var serverFailed = false
            var serverAway = false
            try {
                plan = transfer.plan(record)
                currentCoroutineContext().ensureActive()
                transferOnce(key, record.folder, plan)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A cancelled call fails as an ordinary IOException first.
                currentCoroutineContext().ensureActive()
                val status = (e as? RefusedException)?.status ?: (e as? JellyfinException.Http)?.status
                // Something in front of the server answers for it: the same as no answer.
                serverAway = status in GATEWAY_STATUSES
                serverFailed = status != null && status >= 500 && !serverAway
                when {
                    isStorageError(e) -> {
                        // Give the TV its space back: nothing here is playable.
                        partial(record)?.delete()
                        return fail(key, record.folder, DownloadFailureReason.INSUFFICIENT_STORAGE)
                    }
                    e is NotReadyException || e is JellyfinException.NotConnected -> return park(key, record.folder)
                    // About the sign-in, so about the whole queue: not for ever.
                    status == 401 || (status == 403 && plan == null) -> return park(key, record.folder)
                    // Described and then refused: this account may not download (it), and asking again changes nothing.
                    status == 403 -> return fail(key, record.folder, DownloadFailureReason.NOT_ALLOWED)
                    status != null && status < 500 || e is JellyfinException.InvalidUrl ->
                        return fail(key, record.folder, DownloadFailureReason.SERVER)
                    e !is IOException && e !is JellyfinException ->
                        return fail(key, record.folder, DownloadFailureReason.INTERRUPTED)
                }
            }
            val written = partial(record)?.length() ?: 0
            val gotSomething = written > best
            // A file that grew has earned its retries back; a transcode starts over each time.
            if (gotSomething && plan?.isStatic == true) attempt = 0
            if (gotSomething) best = written
            if (attempt >= RETRY_DELAYS_MS.size) {
                // A server that answers is not away, whatever it answers.
                if (!serverFailed) transfer.unreachable(key.serverId)
                val brokeMidway = plan?.isStatic == false && best > 0
                if (brokeMidway) partial(record)?.delete()
                return when {
                    serverFailed -> fail(key, record.folder, DownloadFailureReason.SERVER)
                    serverAway -> park(key, record.folder)
                    brokeMidway -> fail(key, record.folder, DownloadFailureReason.INTERRUPTED)
                    else -> park(key, record.folder)
                }
            }
            delay(RETRY_DELAYS_MS[attempt++])
        }
    }

    private suspend fun transferOnce(key: DownloadKey, folder: String, plan: DownloadPlan) {
        val directory = folderFile(folder) ?: throw IOException("no folder")
        val partial = File(directory, DownloadNames.PARTIAL)
        val before = live(key)?.takeIf { it.folder == folder } ?: return
        // The version asked for is gone: its bytes and subtitles are another file's.
        val otherVersion = !MediaVersions.savedCopyMatches(before.mediaSourceId, plan.mediaSourceId, key.itemId)
        if (otherVersion) {
            directory.listFiles()?.filter { it.name.startsWith(DownloadNames.SUBTITLE_PREFIX) }?.forEach { it.delete() }
        }
        // Only a source file can be carried on with; a transcode is a new file each time.
        val carriesOn = plan.isStatic && !otherVersion
        if (!carriesOn) partial.delete()
        val size = plan.expectedBytes ?: plan.estimatedBytes
        if (size != null && !StorageBudget.fits(size - partial.length(), freeBytes())) {
            update(key, folder) { it.copy(totalBytes = plan.expectedBytes, estimatedBytes = plan.estimatedBytes) }
            throw NoSpaceException()
        }
        if (!StorageBudget.mayWrite(freeBytes())) throw NoSpaceException()
        directory.mkdirs()
        update(key, folder) {
            it.copy(
                phase = DownloadPhase.DOWNLOADING,
                totalBytes = plan.expectedBytes ?: it.totalBytes.takeIf { carriesOn },
                estimatedBytes = plan.estimatedBytes ?: it.estimatedBytes,
                mediaSourceId = plan.mediaSourceId,
                audio = plan.audio,
                validator = it.validator.takeIf { carriesOn },
                bytesWritten = partial.length(),
                progress = if (carriesOn) it.progress else 0.0,
            )
        }
        val record = live(key) ?: return
        gatherExtras(record, plan, directory)

        val throttle = ProgressThrottle { System.nanoTime() / 1_000_000 }
        val result = transfer.fetch(
            FetchRequest(
                plan = plan,
                partial = partial,
                validator = record.validator,
                onStart = { validator, from, total ->
                    update(key, folder) { it.copy(validator = validator, bytesWritten = from, totalBytes = total ?: it.totalBytes) }
                },
                onProgress = { written, total ->
                    val progress = if (total != null && total > 0) (written.toDouble() / total).coerceIn(0.0, 1.0) else 0.0
                    if (throttle.shouldReport(progress)) {
                        update(key, folder, persist = false) {
                            it.copy(progress = progress, bytesWritten = written, totalBytes = total ?: it.totalBytes)
                        }
                    }
                },
                mayWrite = { StorageBudget.mayWrite(freeBytes()) },
            )
        )
        currentCoroutineContext().ensureActive()
        verify(record, plan, partial, result)
        finish(key, folder, plan, partial)
        if (all.value[key]?.artwork?.isEmpty() == true) gatherExtras(record, plan, directory)
    }

    private fun verify(record: DownloadRecord, plan: DownloadPlan, partial: File, result: FetchResult) {
        val length = partial.length()
        val total = result.total ?: plan.expectedBytes
        if (length <= 0 || length != result.bytes || (total != null && length != total)) {
            // Too long can't be carried on with either.
            if (total != null && length > total) partial.delete()
            throw TruncatedException("$length of $total bytes")
        }
        if (plan.isStatic || plan.fileExtension != "mp4") return
        val runtime = record.item.runTimeTicks?.let(JellyfinTicks::seconds)
        if (!Mp4Completeness.isComplete(partial, runtime)) throw TruncatedException("the server stopped early")
    }

    private fun finish(key: DownloadKey, folder: String, plan: DownloadPlan, partial: File) {
        val name = DownloadNames.video(plan.fileExtension)
        val target = File(partial.parentFile, name)
        val bytes = partial.length()
        // Known before the rename, so a process that dies here finds its file again.
        update(key, folder) { it.copy(totalBytes = bytes, bytesWritten = bytes) }
        if (!partial.renameTo(target)) throw IOException("could not keep the file")
        val done = synchronized(lock) {
            // A pause in the last instant is too late: the file is whole.
            all.value[key]?.takeIf { it.folder == folder }?.copy(
                phase = DownloadPhase.DONE, progress = 1.0, totalBytes = bytes, bytesWritten = bytes,
                fileName = name, failureReason = null,
            )?.also { all.value += key to it }
        }
        if (done == null) return removeFolder(folder)
        save()
        happened.tryEmit(DownloadEvent.Completed(done))
    }

    private suspend fun gatherExtras(record: DownloadRecord, plan: DownloadPlan, directory: File) {
        val groupKey = groupKey(record)
        val known = groupKey?.let { savedGroups.value[it] }
        val groupFolder = groupKey?.let {
            known?.folder ?: DownloadNames.groupFolder(it.serverId, it.itemId, synchronized(lock) { salt() })
        }
        val extras = transfer.extras(
            record = record,
            plan = plan,
            folder = directory,
            groupFolder = groupFolder?.let { File(root, it) },
            wantsGroup = groupKey != null && known?.artwork.isNullOrEmpty(),
        )
        update(record.key, record.folder) {
            it.copy(
                item = extras.item?.takeIf { full -> full.id == it.itemId }
                    ?.let { full ->
                        val rated = withRatingOf(it.item, full)
                        snapshot(full).copy(officialRating = rated.officialRating, ratingLentBy = rated.ratingLentBy)
                    } ?: it.item,
                artwork = it.artwork + extras.artwork,
                subtitles = extras.subtitles.ifEmpty { it.subtitles },
                segments = extras.segments.ifEmpty { it.segments },
            )
        }
        val group = extras.group?.takeIf { groupKey == it.key } ?: return
        synchronized(lock) {
            // Removed while it was being fetched.
            if (record.key !in all.value) return
            savedGroups.value += group.key to group.copy(item = snapshot(group.item), folder = groupFolder!!)
        }
        save()
    }

    /** Waits for something outside to change. */
    private fun park(key: DownloadKey, folder: String) {
        synchronized(lock) { parked.add(key) }
        update(key, folder) { it.copy(phase = DownloadPhase.QUEUED) }
    }

    private fun fail(key: DownloadKey, folder: String, reason: DownloadFailureReason) {
        val failed = update(key, folder) {
            it.copy(
                phase = DownloadPhase.FAILED, failureReason = reason,
                bytesWritten = folderFile(folder)?.let { dir -> File(dir, DownloadNames.PARTIAL).length() } ?: 0,
            )
        } ?: return
        happened.tryEmit(DownloadEvent.Failed(failed))
    }

    /**
     * Changes the record a running transfer belongs to, and nothing else: it
     * must still be unfinished, unpaused, and the very one that was started.
     */
    private fun update(
        key: DownloadKey,
        folder: String,
        persist: Boolean = true,
        change: (DownloadRecord) -> DownloadRecord,
    ): DownloadRecord? {
        val changed = synchronized(lock) {
            val record = all.value[key]?.takeIf { it.folder == folder && it.phase != DownloadPhase.PAUSED } ?: return null
            change(record).also { all.value += key to it }
        }
        if (persist) save()
        return changed
    }

    companion object {
        /** Between attempts; a server restart fits inside. */
        val RETRY_DELAYS_MS = listOf(2_000L, 5_000L, 15_000L, 30_000L, 60_000L)
        private const val MAX_PEOPLE = 20

        /** Bad gateway, unavailable, gateway timeout: a proxy, or a server still starting. */
        private val GATEWAY_STATUSES = setOf(502, 503, 504)

        /** Where there is no app around it (JVM tests of screens): nothing is ever saved. */
        fun none(scope: CoroutineScope): DownloadManager = DownloadManager(
            store = object : DownloadStore {
                override fun load() = DownloadManifest()
                override fun save(records: Collection<DownloadRecord>, groups: Collection<SavedGroup>) = Unit
            },
            root = File("/nonexistent"),
            transfer = object : DownloadTransfer {
                override fun canRun(record: DownloadRecord) = false
                override suspend fun plan(record: DownloadRecord) = throw NotReadyException()
                override suspend fun extras(
                    record: DownloadRecord, plan: DownloadPlan, folder: File, groupFolder: File?, wantsGroup: Boolean,
                ) = DownloadExtras()
                override suspend fun fetch(request: FetchRequest) = throw NotReadyException()
            },
            scope = scope,
        )
    }
}
