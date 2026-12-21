package app.finlet.android.download

import app.finlet.core.download.DownloadExtras
import app.finlet.core.download.DownloadNames
import app.finlet.core.download.DownloadPlan
import app.finlet.core.download.DownloadPlanner
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.DownloadTransfer
import app.finlet.core.download.DownloadsLogic
import app.finlet.core.download.FetchRequest
import app.finlet.core.download.FetchResult
import app.finlet.core.download.NoSpaceException
import app.finlet.core.download.NotReadyException
import app.finlet.core.download.RefusedException
import app.finlet.core.download.SavedGroup
import app.finlet.core.download.SavedTrack
import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.ImageSource
import app.finlet.core.jellyfin.Ipv4FirstDns
import app.finlet.core.jellyfin.JellyfinClient
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * The network half of saving. Every transfer has a client of its own, so a
 * profile switch can't change who a running one talks as, and signs in with a
 * header, so no URL holds a token.
 */
class OkHttpDownloadTransfer(
    private val access: (DownloadRecord) -> DownloadAccess?,
    private val newClient: () -> JellyfinClient,
    private val networkAllowed: () -> Boolean = { true },
    private val deviceProfile: () -> DeviceProfile? = { null },
    private val onUnreachable: (serverId: String) -> Unit = {},
    private val http: OkHttpClient = defaultHttp(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : DownloadTransfer {

    override fun canRun(record: DownloadRecord): Boolean = networkAllowed() && access(record) != null

    override fun unreachable(serverId: String) = onUnreachable(serverId)

    private suspend fun client(record: DownloadRecord): JellyfinClient {
        val access = access(record)?.takeIf { networkAllowed() } ?: throw NotReadyException()
        val client = newClient()
        // An address from another day may be another server's by now.
        if (access.remembered && client.publicInfo(access.baseUrl, IDENTITY_TIMEOUT_MILLIS).id != record.serverId) {
            throw NotReadyException()
        }
        return client.apply {
            baseUrl = access.baseUrl
            userId = access.userId
            accessToken = access.token
        }
    }

    override suspend fun plan(record: DownloadRecord): DownloadPlan = DownloadPlanner.plan(
        client = client(record),
        item = record.item,
        quality = record.quality,
        mediaSourceId = record.mediaSourceId,
        profile = deviceProfile(),
    )

    // The video

    override suspend fun fetch(request: FetchRequest): FetchResult = withContext(io) {
        val have = request.partial.length()
        val validator = request.validator?.takeIf { request.plan.isStatic && have > 0 }
        val call = http.newCall(
            Request.Builder().url(request.plan.url).apply {
                request.plan.headers.forEach { (name, value) -> header(name, value) }
                // No transparent gzip: lengths and ranges must be the file's own.
                header("Accept-Encoding", "identity")
                if (validator != null) {
                    header("Range", "bytes=$have-")
                    // Changed since: the server sends the whole new file instead.
                    header("If-Range", validator)
                }
            }.build()
        )
        coroutineScope {
            // A blocked read only ends when the call does.
            val watcher = launch(Dispatchers.Default) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                call.execute().use { response -> receive(request, response, have, resuming = validator != null) }
            } catch (e: IOException) {
                ensureActive()
                throw e
            } finally {
                watcher.cancel()
            }
        }
    }

    private suspend fun receive(request: FetchRequest, response: Response, have: Long, resuming: Boolean): FetchResult {
        val range = contentRange(response.header("Content-Range"))
        if (response.code == 416 && resuming) {
            // Nothing left to send, or not the file it was.
            if (range?.total == have) return FetchResult(have, have)
            request.partial.delete()
            throw IOException("the file changed")
        }
        if (!response.isSuccessful) throw RefusedException(response.code)
        val body = response.body ?: throw IOException("empty answer")
        val type = body.contentType()
        // An error page must never be saved as a video.
        if (type?.type == "text" || type?.subtype == "json") throw RefusedException(response.code)

        val append = response.code == 206
        if (append && (!resuming || range?.start != have)) {
            request.partial.delete()
            throw IOException("the server sent another part")
        }
        val from = if (append) have else 0L
        val total = range?.total?.takeIf { append } ?: body.contentLength().takeIf { it >= 0 }?.let { it + from }
        request.onStart(resumeValidator(response), from, total)

        var written = from
        var sinceCheck = 0L
        val buffer = ByteArray(BUFFER_BYTES)
        request.partial.parentFile?.mkdirs()
        FileOutputStream(request.partial, append).use { out ->
            val source = body.byteStream()
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = source.read(buffer)
                if (read < 0) break
                if (sinceCheck <= 0) {
                    if (!request.mayWrite()) throw NoSpaceException()
                    sinceCheck = SPACE_CHECK_BYTES
                }
                out.write(buffer, 0, read)
                written += read
                sinceCheck -= read
                request.onProgress(written, total)
            }
            out.fd.sync()
        }
        return FetchResult(written, total)
    }

    private class ContentRange(val start: Long?, val total: Long?)

    /** "bytes 5-9/10" or, with a 416, "bytes * /10". */
    private fun contentRange(header: String?): ContentRange? {
        val value = header?.trim()?.takeIf { it.startsWith("bytes", ignoreCase = true) }?.drop(5)?.trim() ?: return null
        return ContentRange(
            start = value.substringBefore('/').substringBefore('-').trim().toLongOrNull(),
            total = value.substringAfter('/', "").trim().toLongOrNull(),
        )
    }

    /** What proves, next time, that the file is still the same one. */
    private fun resumeValidator(response: Response): String? =
        (response.header("ETag")?.takeUnless { it.startsWith("W/") } ?: response.header("Last-Modified"))
            ?.takeIf { it.length <= MAX_VALIDATOR_LENGTH }

    // Everything around it

    override suspend fun extras(
        record: DownloadRecord,
        plan: DownloadPlan,
        folder: File,
        groupFolder: File?,
        wantsGroup: Boolean,
    ): DownloadExtras = withContext(io) {
        val client = attempt { client(record) } ?: return@withContext DownloadExtras()
        val full = attempt { client.item(record.itemId) }
        val item = full ?: record.item
        DownloadExtras(
            artwork = artwork(client, item, artSources(item), folder),
            subtitles = plan.subtitles.filter { it.fileName == null || saveSubtitle(it, plan, folder) },
            segments = attempt { client.mediaSegments(record.itemId) }.orEmpty(),
            group = if (wantsGroup && groupFolder != null) group(client, record, groupFolder) else null,
            item = full,
        )
    }

    private suspend fun group(client: JellyfinClient, record: DownloadRecord, folder: File): SavedGroup? {
        val id = DownloadsLogic.seriesId(record) ?: record.groupId ?: return null
        val item = attempt { client.item(id) } ?: return null
        folder.mkdirs()
        return SavedGroup(record.serverId, item, folder.name, artwork(client, item, artSources(item), folder))
    }

    /** What to fetch. An episode's backdrop and logo are its series', saved once with it. */
    private fun artSources(item: MediaItem): Map<ImageKind, ImageSource> = buildMap {
        item.imageTags?.get("Primary")?.let { put(ImageKind.PRIMARY, ImageSource(item.id, it)) }
        item.imageTags?.get("Thumb")?.let { put(ImageKind.THUMB, ImageSource(item.id, it)) }
        if (item.type == JellyfinItemType.EPISODE) return@buildMap
        item.backdropImageSource?.let { put(ImageKind.BACKDROP, it) }
        item.logoImageSource?.let { put(ImageKind.LOGO, it) }
    }

    private suspend fun artwork(
        client: JellyfinClient,
        item: MediaItem,
        sources: Map<ImageKind, ImageSource>,
        folder: File,
    ): Set<String> = sources.filter { (kind, source) ->
        val target = File(folder, DownloadNames.artwork(kind))
        target.isFile || attempt {
            val width = if (kind == ImageKind.PRIMARY && item.type == JellyfinItemType.EPISODE) EPISODE_STILL_WIDTH else width(kind)
            val url = client.imageUrl(source.itemId, kind, source.tag, width) ?: return@attempt false
            save(bytes(url, emptyMap()), target) { it.isNotEmpty() && it[0] != '<'.code.toByte() && it[0] != '{'.code.toByte() }
        } == true
    }.keys.mapTo(HashSet()) { it.wire }

    private fun width(kind: ImageKind): Int = when (kind) {
        ImageKind.PRIMARY -> 600
        ImageKind.BACKDROP -> 1280
        ImageKind.THUMB -> 640
        ImageKind.LOGO -> 800
    }

    private suspend fun saveSubtitle(track: SavedTrack, plan: DownloadPlan, folder: File): Boolean {
        val target = File(folder, DownloadNames.checked(track.fileName) ?: return false)
        val url = plan.subtitleUrls[track.index] ?: return false
        return target.isFile || attempt { save(bytes(url, plan.headers), target) { it.isNotEmpty() } } == true
    }

    private fun save(bytes: ByteArray, target: File, looksRight: (ByteArray) -> Boolean): Boolean {
        if (!looksRight(bytes)) return false
        val tmp = File(target.parentFile, target.name + ".tmp")
        target.parentFile?.mkdirs()
        tmp.writeBytes(bytes)
        return tmp.renameTo(target).also { if (!it) tmp.delete() }
    }

    private suspend fun bytes(url: String, headers: Map<String, String>): ByteArray {
        val request = Request.Builder().url(url).apply { headers.forEach { (name, value) -> header(name, value) } }.build()
        return coroutineScope {
            val call = small.newCall(request)
            val watcher = launch(Dispatchers.Default) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw RefusedException(response.code)
                    val source = response.body?.source() ?: throw IOException("empty answer")
                    // One byte over the limit is enough to know it is too big.
                    if (source.request(MAX_SMALL_BYTES + 1)) throw IOException("too big")
                    source.readByteArray()
                }
            } finally {
                watcher.cancel()
            }
        }
    }

    private val small: OkHttpClient by lazy { http.newBuilder().callTimeout(SMALL_TIMEOUT_SECONDS, TimeUnit.SECONDS).build() }

    /** Best effort: null when it didn't work, cancellation apart. */
    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        if (!currentCoroutineContext().isActive) throw CancellationException()
        null
    }

    companion object {
        private const val BUFFER_BYTES = 128 * 1024
        private const val SPACE_CHECK_BYTES = 4L * 1024 * 1024
        private const val MAX_SMALL_BYTES = 8L * 1024 * 1024
        private const val MAX_VALIDATOR_LENGTH = 200
        private const val EPISODE_STILL_WIDTH = 640
        private const val IDENTITY_TIMEOUT_MILLIS = 6_000L

        /** Generous: the server may have to dig a subtitle out of a large file. */
        private const val SMALL_TIMEOUT_SECONDS = 60L

        /** No overall limit, but a server that says nothing for this long is gone. */
        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .dns(Ipv4FirstDns)
            .build()
    }
}
