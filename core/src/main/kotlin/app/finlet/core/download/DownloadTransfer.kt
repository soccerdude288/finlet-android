package app.finlet.core.download

import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSegment
import java.io.File
import java.io.IOException

/** What the platform does for [DownloadManager]: the network, and nothing else. */
interface DownloadTransfer {
    /** There is a sign-in and an address for this record's server, and a network worth using. */
    fun canRun(record: DownloadRecord): Boolean

    suspend fun plan(record: DownloadRecord): DownloadPlan

    /**
     * Artwork, subtitle files, media segments, and the series or box set the
     * record belongs to when [wantsGroup]. Best effort: what didn't arrive is
     * simply not in the answer.
     */
    suspend fun extras(
        record: DownloadRecord,
        plan: DownloadPlan,
        folder: File,
        groupFolder: File?,
        wantsGroup: Boolean,
    ): DownloadExtras

    /** Writes [FetchRequest.plan] to the partial file, carrying on from it when that is safe. */
    suspend fun fetch(request: FetchRequest): FetchResult

    /** Every attempt failed: this server may be gone. */
    fun unreachable(serverId: String) = Unit
}

class FetchRequest(
    val plan: DownloadPlan,
    val partial: File,
    /** The partial file's [DownloadRecord.validator]; null = start over. */
    val validator: String?,
    /** Told once per response, before the first byte is written. */
    val onStart: (validator: String?, resumedFrom: Long, total: Long?) -> Unit,
    val onProgress: (written: Long, total: Long?) -> Unit,
    /** Asked while writing; false = the reserve is reached, stop. */
    val mayWrite: () -> Boolean,
)

/** [total] is what the server said the whole file weighs, when it did. */
data class FetchResult(val bytes: Long, val total: Long?)

data class DownloadExtras(
    val artwork: Set<String> = emptySet(),
    val subtitles: List<SavedTrack> = emptyList(),
    val segments: List<MediaSegment> = emptyList(),
    val group: SavedGroup? = null,
    /** The full item, where the list it was requested from carried less. */
    val item: MediaItem? = null,
)

/** The TV is full, or would be. */
class NoSpaceException : IOException("not enough storage")

/** The server answered, and the answer was not the file. (A 403 here is about the file; from a plan, about the sign-in.) */
class RefusedException(val status: Int) : IOException("HTTP $status")

/** No sign-in, address or network to try with. Not a failure: wait. */
class NotReadyException : IOException("not connected")

/** What arrived is not the whole title. */
class TruncatedException(message: String) : IOException(message)

/** ENOSPC, however deep it is wrapped (`DownloadManager.isStorageError`). */
fun isStorageError(error: Throwable): Boolean {
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < 16) {
        if (current is NoSpaceException) return true
        val message = current.message.orEmpty()
        if ("ENOSPC" in message || "No space left" in message) return true
        current = current.cause
        depth++
    }
    return false
}

/** Passes when progress moved 0.5 %, a quarter second went by, or it reached the end. */
class ProgressThrottle(private val nowMillis: () -> Long) {
    private var lastProgress = -1.0
    private var lastAt = 0L

    fun shouldReport(progress: Double): Boolean {
        val now = nowMillis()
        if (lastProgress >= 0 && progress < 1 && progress - lastProgress < 0.005 && now - lastAt < 250) return false
        lastProgress = progress
        lastAt = now
        return true
    }
}
