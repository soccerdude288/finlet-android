package app.finlet.core.download

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import java.io.File
import kotlinx.coroutines.CompletableDeferred

internal const val SERVER = "srv"

internal fun movie(id: String, name: String = "Ocean Explorers", rating: String? = null, runtimeTicks: Long? = null) =
    MediaItem(id = id, name = name, type = JellyfinItemType.MOVIE, officialRating = rating, runTimeTicks = runtimeTicks)

internal fun episode(
    id: String,
    series: String? = "s1",
    index: Int? = 1,
    season: Int? = 1,
    name: String = id,
    seriesName: String? = "Bluey",
) = MediaItem(
    id = id, name = name, type = JellyfinItemType.EPISODE, seriesId = series, seriesName = seriesName,
    indexNumber = index, parentIndexNumber = season,
)

internal fun record(
    item: MediaItem,
    phase: DownloadPhase = DownloadPhase.DONE,
    progress: Double = 0.0,
    createdAt: Long = 0,
    groupId: String? = null,
    seriesRating: String? = null,
    totalBytes: Long? = null,
    fileName: String? = null,
    server: String = SERVER,
    quality: DownloadQuality = DownloadQuality.STANDARD,
    mediaSourceId: String? = null,
) = DownloadRecord(
    serverId = server, itemId = item.id, phase = phase, progress = progress, item = item, createdAt = createdAt,
    groupId = groupId, seriesRating = seriesRating, totalBytes = totalBytes, fileName = fileName,
    quality = quality, mediaSourceId = mediaSourceId, folder = "v${item.id}-1",
)

internal fun key(id: String, server: String = SERVER) = DownloadKey(server, id)

/** The network, in memory. Each item's script decides what its transfer does. */
internal class FakeTransfer : DownloadTransfer {
    var ready: (DownloadRecord) -> Boolean = { true }
    var plan: suspend (DownloadRecord) -> DownloadPlan = { staticPlan(BODY.size.toLong()) }
    var fetch: suspend (FetchRequest) -> FetchResult = { it.write(BODY) }
    var extras: suspend (DownloadRecord, File, File?, Boolean) -> DownloadExtras = { _, _, _, _ -> DownloadExtras() }
    val planned = mutableListOf<String>()
    val fetches = mutableListOf<FetchRequest>()
    val unreachable = mutableListOf<String>()

    override fun canRun(record: DownloadRecord) = ready(record)

    override suspend fun plan(record: DownloadRecord): DownloadPlan {
        planned += record.itemId
        return plan.invoke(record)
    }

    override suspend fun extras(
        record: DownloadRecord, plan: DownloadPlan, folder: File, groupFolder: File?, wantsGroup: Boolean,
    ) = extras.invoke(record, folder, groupFolder, wantsGroup)

    override suspend fun fetch(request: FetchRequest): FetchResult {
        fetches += request
        return fetch.invoke(request)
    }

    override fun unreachable(serverId: String) {
        unreachable += serverId
    }

    companion object {
        val BODY = "the whole film".encodeToByteArray()

        fun staticPlan(bytes: Long?, estimated: Long? = bytes) = DownloadPlan(
            url = "http://127.0.0.1:9/video", fileExtension = "mp4", expectedBytes = bytes, estimatedBytes = estimated,
            isStatic = true,
        )

        fun transcodePlan(estimated: Long? = null) = DownloadPlan(
            url = "http://127.0.0.1:9/video", fileExtension = "mp4", estimatedBytes = estimated, isStatic = false,
        )

        fun FetchRequest.write(bytes: ByteArray, total: Long? = bytes.size.toLong()): FetchResult {
            onStart("then", 0, total)
            partial.writeBytes(bytes)
            onProgress(bytes.size.toLong(), total)
            return FetchResult(bytes.size.toLong(), total)
        }

        /** Never ends on its own. */
        suspend fun hang(): Nothing = CompletableDeferred<Nothing>().await()
    }
}
