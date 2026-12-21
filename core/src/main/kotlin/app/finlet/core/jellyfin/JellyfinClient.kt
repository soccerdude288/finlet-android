package app.finlet.core.jellyfin

import app.finlet.core.playback.PlaybackReportContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Errors

sealed class JellyfinException(message: String) : Exception(message) {
    /** No base URL / user is configured for a call that needs one. */
    class NotConnected : JellyfinException("not connected")

    /** A URL could not be built from the configured base. */
    class InvalidUrl : JellyfinException("invalid URL")

    /** The server answered with a non-2xx status code. */
    class Http(val status: Int) : JellyfinException("HTTP $status")

    /** The response body could not be decoded. */
    class Decoding(detail: String) : JellyfinException("decoding: $detail")
}

/** The "Streaming quality" setting's bitrate ladder (bits per second). */
enum class StreamQuality(val maxBitrate: Int) {
    AUTO(120_000_000),
    HIGH(12_000_000),
    DATA_SAVER(4_000_000),
}

enum class ImageKind(val wire: String) {
    PRIMARY("Primary"),
    BACKDROP("Backdrop"),
    THUMB("Thumb"),
    LOGO("Logo"),
}

data class ItemQuery(
    val parentId: String? = null,
    val recursive: Boolean = false,
    val includeItemTypes: List<JellyfinItemType> = emptyList(),
    val sortBy: String? = null,
    /** One value per [sortBy] field; null leaves the server's ascending. */
    val sortOrder: String? = null,
    val searchTerm: String? = null,
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val ids: List<String> = emptyList(),
    val limit: Int? = null,
    /** A person's filmography (cast/crew pages). */
    val personIds: List<String> = emptyList(),
    /** Everything from one studio. */
    val studioIds: List<String> = emptyList(),
    /** True asks for the user's server favorites, set in any client. */
    val isFavorite: Boolean? = null,
) {
    companion object {
        /** Newest additions first, A-Z among items added together. */
        const val RECENTLY_ADDED_SORT_BY = "DateCreated,SortName"
        const val RECENTLY_ADDED_SORT_ORDER = "Descending,Ascending"
    }
}

/**
 * The HTTP client behind every online feature of Finlet. A near-mechanical
 * port of the iOS `JellyfinClient`; the wire conventions (auth header,
 * path-preserving URL joins, query names) must stay identical.
 */
class JellyfinClient(
    private val engine: HttpEngine,
    /** Stable per-install UUID; the platform layer persists it. */
    private val deviceId: String,
    /** Shown in the server's Devices dashboard alongside the DeviceId. */
    private val deviceName: String = "Android TV",
    /**
     * Version name plus build number ("1.0.3"), so the server's Devices and
     * Activity pages name the exact build behind a failing session. The iOS
     * fork sends the same shape (a2a25fe in the Swift repo).
     */
    private val appVersion: String = "1.0",
    /** The time on the server at [baseUrl], by its own answers. */
    val serverClock: ServerClock = ServerClock(),
) {

    /** This install, as the server knows it; a transcode is named after it. */
    internal val deviceIdentity: String get() = deviceId

    // Session state is read from background coroutines while failover swaps
    // it, so keep the fields volatile.
    @Volatile var baseUrl: HttpUrl? = null
    @Volatile var accessToken: String? = null
    @Volatile var userId: String? = null
    @Volatile var maxStreamingBitrate: Int = StreamQuality.AUTO.maxBitrate

    companion object {
        /** The Fields= value sent with every /Items-style listing request. */
        private const val DEFAULT_FIELDS =
            "Overview,Genres,Tags,OfficialRating,RunTimeTicks,UserData," +
                "PrimaryImageAspectRatio,ChildCount,RecursiveItemCount,DateCreated,Taglines"

        // Our private prefs bag. `client` namespaces it so we never collide
        // with the Jellyfin web client's own "usersettings".
        private const val DISPLAY_PREFS_ID = "usersettings"
        private const val DISPLAY_PREFS_CLIENT = "MovieTime"

        /**
         * Parses ClientLogDocumentResponseDto (`{"FileName": "..."}`) from an
         * upload response. Tolerates empty or non-JSON success bodies (older /
         * proxied servers) by returning null. Pure so it is testable without
         * a network.
         */
        fun clientLogFileName(fromResponse: ByteArray): String? {
            if (fromResponse.isEmpty()) return null
            val obj = runCatching {
                Json.parseToJsonElement(fromResponse.decodeToString()).jsonObject
            }.getOrNull() ?: return null
            // Jellyfin serializes PascalCase; accept camelCase defensively.
            return obj["FileName"]?.jsonPrimitive?.contentOrNull
                ?: obj["fileName"]?.jsonPrimitive?.contentOrNull
        }
    }

    // Auth header

    /**
     * `MediaBrowser Client="MovieTime", Device="…", DeviceId="…", Version="1.0.3"[, Token="…"]`
     *
     * The Quick Connect endpoints are unauthenticated by design — they pass
     * no token, so a STALE stored token can't 401 an Initiate
     * (client/device identity is still required and always attached).
     */
    internal fun authorizationHeaderValue(token: String? = accessToken): String {
        var value = "MediaBrowser Client=\"MovieTime\", Device=\"$deviceName\", " +
            "DeviceId=\"$deviceId\", Version=\"$appVersion\""
        if (!token.isNullOrEmpty()) {
            value += ", Token=\"$token\""
        }
        return value
    }

    // System / users / auth

    // Nobody's token goes with the questions asked before it is known who
    // answers, nor with signing in: the one held may be another server's.

    suspend fun publicInfo(url: HttpUrl, timeoutMillis: Long): PublicSystemInfo =
        send(
            PublicSystemInfo.serializer(),
            path = "System/Info/Public",
            base = url,
            timeoutMillis = timeoutMillis,
            omitToken = true,
        )

    suspend fun publicUsers(): List<JellyfinUser> =
        send(ListSerializer(JellyfinUser.serializer()), path = "Users/Public", omitToken = true)

    suspend fun allUsers(): List<JellyfinUser> =
        get(ListSerializer(JellyfinUser.serializer()), "Users")

    suspend fun currentUser(): JellyfinUser =
        get(JellyfinUser.serializer(), "Users/Me")

    /**
     * GET /Users/Me as the holder of [token], which need not be this
     * client's own. 401/403/404 means the account or its sign-in is gone:
     * deleting a user revokes its tokens.
     */
    suspend fun userForToken(token: String): JellyfinUser {
        val base = baseUrl ?: throw JellyfinException.NotConnected()
        val response = engine.execute(
            HttpRequestSpec(
                url = buildUrl(base, "Users/Me", emptyList()).toString(),
                headers = mapOf(
                    "Authorization" to authorizationHeaderValue(token),
                    "Accept" to "application/json",
                ),
            )
        )
        if (response.status !in 200..299) throw JellyfinException.Http(response.status)
        return decode(JellyfinUser.serializer(), response.body)
    }

    @Serializable
    private data class AuthenticateBody(
        @SerialName("Username") val username: String,
        @SerialName("Pw") val pw: String,
    )

    suspend fun authenticate(username: String, password: String): AuthenticationResult =
        send(
            AuthenticationResult.serializer(),
            path = "Users/AuthenticateByName",
            method = "POST",
            body = JellyfinJson.encodeToString(
                AuthenticateBody.serializer(), AuthenticateBody(username, password)
            ).encodeToByteArray(),
            omitToken = true,
        )

    /**
     * POST /Sessions/Logout for [token]: ends that session on the server, so a
     * signed-out TV no longer shows in the dashboard with a working token.
     * The token is passed in because sign-out clears [accessToken] at once.
     */
    suspend fun logout(token: String) {
        val base = baseUrl ?: return
        val response = engine.execute(
            HttpRequestSpec(
                url = buildUrl(base, "Sessions/Logout", emptyList()).toString(),
                method = "POST",
                headers = mapOf("Authorization" to authorizationHeaderValue(token)),
            )
        )
        if (response.status !in 200..299) throw JellyfinException.Http(response.status)
    }

    // Quick Connect (code login)

    /** GET /QuickConnect/Enabled — a bare JSON boolean. */
    suspend fun quickConnectEnabled(): Boolean =
        send(Boolean.serializer(), path = "QuickConnect/Enabled", omitToken = true)

    suspend fun quickConnectInitiate(): QuickConnectResult =
        send(
            QuickConnectResult.serializer(),
            path = "QuickConnect/Initiate",
            method = "POST",
            omitToken = true,
        )

    /**
     * GET /QuickConnect/Connect?secret= — polls the attempt. An expired or
     * unknown secret answers 404, which surfaces as [JellyfinException.Http].
     */
    suspend fun quickConnectState(secret: String): QuickConnectResult =
        send(
            QuickConnectResult.serializer(),
            path = "QuickConnect/Connect",
            query = listOf("secret" to secret),
            omitToken = true,
        )

    @Serializable
    private data class QuickConnectBody(@SerialName("Secret") val secret: String)

    suspend fun authenticateWithQuickConnect(secret: String): AuthenticationResult =
        send(
            AuthenticationResult.serializer(),
            path = "Users/AuthenticateWithQuickConnect",
            method = "POST",
            body = JellyfinJson.encodeToString(
                QuickConnectBody.serializer(), QuickConnectBody(secret)
            ).encodeToByteArray(),
            omitToken = true,
        )

    // Library browsing

    suspend fun views(): List<MediaItem> =
        get(ItemsResult.serializer(), "Users/${requireUserId()}/Views").items

    suspend fun items(query: ItemQuery): List<MediaItem> = itemsResult(query).items

    /** Count the same server-side result set as [items], without transferring its items. */
    suspend fun itemCount(query: ItemQuery): Int? =
        itemsResult(query.copy(limit = 0)).totalRecordCount

    private suspend fun itemsResult(query: ItemQuery): ItemsResult {
        val uid = requireUserId()
        val q = mutableListOf<Pair<String, String>>()
        query.parentId?.let { q.add("ParentId" to it) }
        q.add("userId" to uid)
        q.add("Recursive" to if (query.recursive) "true" else "false")
        if (query.includeItemTypes.isNotEmpty()) {
            q.add("IncludeItemTypes" to query.includeItemTypes.joinToString(",") { it.wire })
        }
        query.sortBy?.takeIf { it.isNotEmpty() }?.let { sortBy ->
            q.add("SortBy" to sortBy)
            query.sortOrder?.takeIf { it.isNotEmpty() }?.let { q.add("SortOrder" to it) }
        }
        query.searchTerm?.takeIf { it.isNotEmpty() }?.let { q.add("searchTerm" to it) }
        if (query.genres.isNotEmpty()) q.add("Genres" to query.genres.joinToString("|"))
        if (query.tags.isNotEmpty()) q.add("Tags" to query.tags.joinToString("|"))
        if (query.ids.isNotEmpty()) q.add("Ids" to query.ids.joinToString(","))
        if (query.personIds.isNotEmpty()) q.add("PersonIds" to query.personIds.joinToString(","))
        if (query.studioIds.isNotEmpty()) q.add("StudioIds" to query.studioIds.joinToString(","))
        query.isFavorite?.let { q.add("IsFavorite" to it.toString()) }
        query.limit?.let { q.add("Limit" to it.toString()) }
        // Show every movie in flat grids. When a library has "Group movies
        // into collections" enabled, Jellyfin otherwise collapses box-set
        // members into their collection and omits them from the flat list.
        q.add("CollapseBoxSetItems" to "false")
        q.add("Fields" to DEFAULT_FIELDS)
        return get(ItemsResult.serializer(), "Items", q)
    }

    /**
     * Genre and tag facets. Asks `Items/Filters2` first: Jellyfin 12.4
     * answers the legacy `Items/Filters` with empty lists. Falls back to it
     * when Filters2 fails or comes back empty (older servers).
     */
    suspend fun filters(): QueryFilters {
        val query = listOf(
            "userId" to requireUserId(),
            "IncludeItemTypes" to "Movie,Series,Video",
            "Recursive" to "true",
        )
        var modern: QueryFilters? = null
        var modernError: Exception? = null
        try {
            modern = get(QueryFilters.serializer(), "Items/Filters2", query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            modernError = e
        }
        if (modern != null && !modern.isEmpty) return modern
        return try {
            get(QueryFilters.serializer(), "Items/Filters", query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            modern ?: throw (modernError ?: e)
        }
    }

    suspend fun item(id: String): MediaItem =
        get(MediaItem.serializer(), "Users/${requireUserId()}/Items/$id")

    /**
     * One title as [userId], the holder of [token], is shown it by the server
     * at [base]; none of this client's own sign-in or address is used.
     */
    suspend fun itemAs(id: String, userId: String, token: String, base: HttpUrl): MediaItem =
        decode(
            MediaItem.serializer(),
            sendRaw(path = "Users/$userId/Items/$id", base = base, tokenOverride = token),
        )

    suspend fun resumeItems(): List<MediaItem> =
        get(
            ItemsResult.serializer(), "Users/${requireUserId()}/Items/Resume",
            // Jellyfin 12.4 lists half-watched seasons and shows here too;
            // neither can be carried on with.
            listOf("Fields" to DEFAULT_FIELDS, "MediaTypes" to "Video")
        ).items

    /** /Items/Latest returns a bare array (not an ItemsResult wrapper). */
    suspend fun latestItems(limit: Int): List<MediaItem> =
        get(
            ListSerializer(MediaItem.serializer()), "Users/${requireUserId()}/Items/Latest",
            listOf(
                "Limit" to limit.toString(),
                "IncludeItemTypes" to "Movie,Series",
                "Fields" to DEFAULT_FIELDS,
            )
        )

    suspend fun nextUp(seriesId: String? = null): List<MediaItem> {
        val q = mutableListOf("userId" to requireUserId())
        seriesId?.let { q.add("seriesId" to it) }
        q.add("Fields" to DEFAULT_FIELDS)
        return get(ItemsResult.serializer(), "Shows/NextUp", q).items
    }

    /**
     * Server-local extras of an item (behind-the-scenes, sing-alongs).
     * Returns a bare array of ordinary playable items.
     */
    suspend fun specialFeatures(itemId: String): List<MediaItem> =
        get(
            ListSerializer(MediaItem.serializer()), "Items/$itemId/SpecialFeatures",
            listOf("userId" to requireUserId())
        )

    /** "More like this" — the server's similarity picks for an item. */
    suspend fun similar(itemId: String, limit: Int): List<MediaItem> =
        get(
            ItemsResult.serializer(), "Items/$itemId/Similar",
            listOf(
                "userId" to requireUserId(),
                "limit" to limit.toString(),
                "Fields" to DEFAULT_FIELDS,
            )
        ).items

    /**
     * Trailers stored on the server for an item: a bare array of playable
     * items. Gate them on the parent's rating, like extras.
     */
    suspend fun localTrailers(itemId: String): List<MediaItem> =
        get(
            ListSerializer(MediaItem.serializer()), "Items/$itemId/LocalTrailers",
            listOf("userId" to requireUserId())
        )

    suspend fun episodes(seriesId: String): List<MediaItem> =
        get(
            ItemsResult.serializer(), "Shows/$seriesId/Episodes",
            listOf(
                "userId" to requireUserId(),
                "Fields" to "Overview,RunTimeTicks,UserData",
            )
        ).items

    /**
     * Theme songs of an item, inherited from the parent (an episode/season
     * answers with the series theme).
     */
    suspend fun themeMedia(itemId: String): List<MediaItem> =
        get(
            AllThemeMediaResult.serializer(), "Items/$itemId/ThemeMedia",
            listOf(
                "userId" to requireUserId(),
                "InheritFromParent" to "true",
            )
        ).themeSongsResult?.items ?: emptyList()

    // Images

    fun imageUrl(itemId: String, kind: ImageKind, tag: String?, maxWidth: Int): String? {
        val base = baseUrl ?: return null
        val q = mutableListOf("fillWidth" to maxWidth.toString(), "quality" to "90")
        if (!tag.isNullOrEmpty()) q.add("tag" to tag)
        return buildUrl(base, "Items/$itemId/Images/${kind.wire}", q).toString()
    }

    /**
     * A user's profile picture — the server serves these without auth (the
     * login screen shows them pre-sign-in), so a plain image load works.
     */
    fun userImageUrl(userId: String, tag: String?, maxWidth: Int): String? {
        val base = baseUrl ?: return null
        val q = mutableListOf("fillWidth" to maxWidth.toString(), "quality" to "90")
        if (!tag.isNullOrEmpty()) q.add("tag" to tag)
        return buildUrl(base, "Users/$userId/Images/Primary", q).toString()
    }

    // Playback

    @Serializable
    private data class PlaybackInfoBody(
        @SerialName("DeviceProfile") val deviceProfile: DeviceProfile,
    )

    suspend fun playbackInfo(
        itemId: String,
        audioStreamIndex: Int? = null,
        subtitleStreamIndex: Int? = null,
        profile: DeviceProfile? = null,
        mediaSourceId: String? = null,
    ): PlaybackInfoResponse {
        val uid = requireUserId()
        // A custom profile carries its own bitrate ceiling; the default
        // profile uses the "Streaming quality" setting.
        val bitrate = profile?.maxStreamingBitrate ?: maxStreamingBitrate
        val body = JellyfinJson.encodeToString(
            PlaybackInfoBody.serializer(),
            PlaybackInfoBody(profile ?: DeviceProfile.finlet(maxStreamingBitrate = bitrate)),
        ).encodeToByteArray()

        val query = mutableListOf(
            "userId" to uid,
            // Sent as a query param too — some server versions only honor
            // the explicit MaxStreamingBitrate when deciding direct play.
            "MaxStreamingBitrate" to bitrate.toString(),
        )
        // Without this the server answers with every version and the first
        // one wins: for a 2D/3D title, always the 2D.
        if (!mediaSourceId.isNullOrEmpty()) query.add("MediaSourceId" to mediaSourceId)
        audioStreamIndex?.let { query.add("AudioStreamIndex" to it.toString()) }
        if (subtitleStreamIndex != null) {
            query.add("SubtitleStreamIndex" to subtitleStreamIndex.toString())
            // The player can't sideload external srt/PGS onto a direct-played
            // file. Disabling direct play makes the server answer with HLS
            // that carries the subtitle (text → segment/HLS delivery, image
            // → burn-in). Index -1 is the explicit "no subtitles" sentinel —
            // there is nothing to deliver, so direct play stays allowed.
            if (subtitleStreamIndex >= 0) {
                query.add("EnableDirectPlay" to "false")
            }
        }
        return send(
            PlaybackInfoResponse.serializer(),
            path = "Items/$itemId/PlaybackInfo",
            method = "POST",
            query = query,
            body = body,
        )
    }

    fun streamUrl(itemId: String, mediaSourceId: String?, container: String?): String? {
        val base = baseUrl ?: return null
        val fileName = container?.let { "stream.$it" } ?: "stream"
        val q = mutableListOf("static" to "true")
        if (!mediaSourceId.isNullOrEmpty()) q.add("mediaSourceId" to mediaSourceId)
        accessToken?.takeIf { it.isNotEmpty() }?.let { q.add("ApiKey" to it) }
        return buildUrl(base, "Videos/$itemId/$fileName", q).toString()
    }

    /**
     * Audio stream for a music item (theme songs) via the universal endpoint:
     * direct-plays containers the device handles, else HLS/AAC transcode.
     */
    fun audioStreamUrl(itemId: String): String? {
        val base = baseUrl ?: return null
        val q = mutableListOf(
            "DeviceId" to deviceId,
            "Container" to "mp3,aac,m4a|aac,m4b|aac,flac,wav",
            "TranscodingContainer" to "mp4",
            "TranscodingProtocol" to "hls",
            "AudioCodec" to "aac",
        )
        userId?.takeIf { it.isNotEmpty() }?.let { q.add("UserId" to it) }
        accessToken?.takeIf { it.isNotEmpty() }?.let { q.add("ApiKey" to it) }
        return buildUrl(base, "Audio/$itemId/universal", q).toString()
    }

    /** `GET /Videos/{itemId}/Trickplay/{width}/{index}.jpg` — one tile sheet. */
    fun trickplayUrl(itemId: String, width: Int, index: Int, mediaSourceId: String?): String? {
        val base = baseUrl ?: return null
        val q = mutableListOf<Pair<String, String>>()
        if (!mediaSourceId.isNullOrEmpty()) q.add("MediaSourceId" to mediaSourceId)
        accessToken?.takeIf { it.isNotEmpty() }?.let { q.add("ApiKey" to it) }
        return buildUrl(base, "Videos/$itemId/Trickplay/$width/$index.jpg", q).toString()
    }

    /**
     * Resolves a server-relative path (e.g. the TranscodingUrl
     * "/videos/…/master.m3u8?x=y") against the active base URL, preserving
     * any reverse-proxy base path.
     */
    fun resolveServerPath(serverPath: String): String? {
        val base = baseUrl ?: return null
        val trimmed = serverPath.removePrefix("/")
        val pathPart = trimmed.substringBefore('?')
        val queryPart = trimmed.substringAfter('?', missingDelimiterValue = "")
        val builder = base.newBuilder().addPathSegments(pathPart)
        if (queryPart.isNotEmpty()) builder.encodedQuery(queryPart)
        return builder.build().toString()
    }

    /**
     * Intro/credits/etc. segments. Servers older than 10.10 404 here —
     * callers treat any failure as "no segments". One query item per type:
     * Jellyfin 12.4 rejects the comma-joined form with 400.
     */
    suspend fun mediaSegments(itemId: String): List<MediaSegment> =
        get(
            MediaSegmentsResult.serializer(), "MediaSegments/$itemId",
            listOf("Intro", "Outro", "Recap", "Preview", "Commercial")
                .map { "includeSegmentTypes" to it }
        ).items

    // Playback reporting (best-effort, never throws)

    @Serializable
    private data class PlaybackReportBody(
        @SerialName("ItemId") val itemId: String,
        @SerialName("PositionTicks") val positionTicks: Long,
        @SerialName("IsPaused") val isPaused: Boolean? = null,
        @SerialName("PlaySessionId") val playSessionId: String? = null,
        @SerialName("MediaSourceId") val mediaSourceId: String? = null,
        @SerialName("PlayMethod") val playMethod: String? = null,
    )

    /**
     * @return true when the server accepted the report; false on any
     * failure so callers can queue under pendingProgressSync.
     */
    suspend fun reportPlaybackStart(
        itemId: String, positionSeconds: Double, context: PlaybackReportContext? = null,
    ): Boolean = report("Sessions/Playing", itemId, positionSeconds, isPaused = null, context)

    suspend fun reportPlaybackProgress(
        itemId: String, positionSeconds: Double, isPaused: Boolean,
        context: PlaybackReportContext? = null,
    ): Boolean = report("Sessions/Playing/Progress", itemId, positionSeconds, isPaused, context)

    suspend fun reportPlaybackStopped(
        itemId: String, positionSeconds: Double, context: PlaybackReportContext? = null,
    ): Boolean = report("Sessions/Playing/Stopped", itemId, positionSeconds, isPaused = null, context)

    private suspend fun report(
        path: String,
        itemId: String,
        positionSeconds: Double,
        isPaused: Boolean?,
        context: PlaybackReportContext?,
    ): Boolean = runCatching {
        val body = JellyfinJson.encodeToString(
            PlaybackReportBody.serializer(),
            PlaybackReportBody(
                itemId = itemId,
                positionTicks = JellyfinTicks.ticks(positionSeconds),
                isPaused = isPaused,
                playSessionId = context?.playSessionId,
                mediaSourceId = context?.mediaSourceId,
                playMethod = context?.playMethod,
            ),
        ).encodeToByteArray()
        sendRaw(path = path, method = "POST", body = body)
        true
    }.getOrDefault(false)

    // Image data (trickplay tile sheets etc.)

    /**
     * Fetches through the client's own engine with the Authorization header
     * attached, so servers behind header-auth proxies work (the ApiKey query
     * param covers loaders that can't send a header).
     */
    suspend fun imageData(url: String): ByteArray {
        val response = engine.execute(
            HttpRequestSpec(
                url = url,
                headers = mapOf("Authorization" to authorizationHeaderValue()),
                timeoutMillis = 10_000,
            )
        )
        if (response.status !in 200..299) throw JellyfinException.Http(response.status)
        return response.body
    }

    // Favorites / played

    suspend fun setFavorite(itemId: String, isFavorite: Boolean) {
        sendRaw(
            path = "Users/${requireUserId()}/FavoriteItems/$itemId",
            method = if (isFavorite) "POST" else "DELETE",
        )
    }

    /**
     * Drops the saved resume position (`POST /UserItems/{id}/UserData`),
     * which takes the item out of the server's Continue Watching. Only the
     * fields sent change, so the played flag is left as it is.
     */
    suspend fun clearResumePosition(itemId: String) {
        sendRaw(
            path = "UserItems/$itemId/UserData",
            method = "POST",
            query = listOf("userId" to requireUserId()),
            body = """{"PlaybackPositionTicks":0}""".encodeToByteArray(),
        )
    }

    suspend fun markPlayed(itemId: String, played: Boolean) {
        sendRaw(
            path = "Users/${requireUserId()}/PlayedItems/$itemId",
            method = if (played) "POST" else "DELETE",
        )
    }

    // Client log upload

    /**
     * POST /ClientLog/Document — ships a diagnostics report into the
     * server's log directory. NOTE: the server setting "Allow client log
     * upload" must be enabled, or the server returns 403 — callers treat
     * failure as non-fatal.
     */
    suspend fun uploadClientLog(filename: String, contents: String): String {
        val data = sendRaw(
            path = "ClientLog/Document",
            method = "POST",
            body = contents.encodeToByteArray(),
            contentType = "text/plain",
        )
        // The server names the file itself (the request filename is only a
        // local label); fall back to it when the body yields nothing.
        return clientLogFileName(data) ?: filename
    }

    // DisplayPreferences (server-side per-user key/value)

    private fun displayPreferencesQuery(uid: String): List<Pair<String, String>> =
        listOf("userId" to uid, "client" to DISPLAY_PREFS_CLIENT)

    /** Keeps two writes to one bag from each reading the other's "before". */
    private val displayPreferencesWrites = Mutex()

    /** Kept as JSON: a write sends back every field the server gave, known here or not. */
    private suspend fun fetchDisplayPreferences(
        userId: String,
        token: String?,
        base: HttpUrl? = null,
    ): JsonObject {
        val data = sendRaw(
            path = "DisplayPreferences/$DISPLAY_PREFS_ID",
            query = displayPreferencesQuery(userId),
            base = base,
            tokenOverride = token,
        )
        return decode(JsonObject.serializer(), data)
    }

    /** [userId] and [token] default to the active session's. A null value reads as absent. */
    suspend fun customPrefs(
        userId: String? = null,
        token: String? = null,
    ): Map<String, String> {
        val prefs = fetchDisplayPreferences(userId ?: requireUserId(), token)["CustomPrefs"] as? JsonObject
            ?: return emptyMap()
        return buildMap {
            for ((key, value) in prefs) (value as? JsonPrimitive)?.contentOrNull?.let { put(key, it) }
        }
    }

    /**
     * Sets [values] in one user's bag, all in one POST; a null value is blanked
     * (the wire map holds strings, and readers treat empty as absent).
     *
     * Read-modify-write: the server replaces the WHOLE bag with what is sent,
     * and the iOS apps keep their own keys in it. So a failed read fails the
     * write; a fresh bag in its place would erase the curation and the rest.
     *
     * Who, with which token and where is settled before anything suspends: a
     * profile switch while this runs must not aim it at the next one.
     */
    suspend fun setCustomPrefs(
        values: Map<String, String?>,
        userId: String? = null,
        token: String? = null,
    ) {
        val uid = userId ?: requireUserId()
        val asToken = token ?: accessToken
        val base = baseUrl ?: throw JellyfinException.NotConnected()
        displayPreferencesWrites.withLock {
            val current = fetchDisplayPreferences(uid, asToken, base)
            val prefs = (current["CustomPrefs"] as? JsonObject).orEmpty() +
                values.mapValues { JsonPrimitive(it.value ?: "") }
            val updated = JsonObject(
                mapOf(
                    "Id" to JsonPrimitive(DISPLAY_PREFS_ID),
                    "Client" to JsonPrimitive(DISPLAY_PREFS_CLIENT),
                ) + current.filterValues { it !is JsonNull } + ("CustomPrefs" to JsonObject(prefs)),
            )
            sendRaw(
                path = "DisplayPreferences/$DISPLAY_PREFS_ID",
                method = "POST",
                query = displayPreferencesQuery(uid),
                body = updated.toString().encodeToByteArray(),
                base = base,
                tokenOverride = asToken,
            )
        }
    }

    suspend fun customPref(key: String): String? = customPrefs()[key]

    suspend fun setCustomPref(key: String, value: String) {
        setCustomPrefs(mapOf(key to value))
    }

    // Request plumbing

    private fun requireUserId(): String {
        val uid = userId
        if (uid.isNullOrEmpty()) throw JellyfinException.NotConnected()
        return uid
    }

    /**
     * Appends [path] segment-by-segment onto [base] so a reverse-proxy base
     * path ("https://example.com/jellyfin") survives the join.
     */
    private fun buildUrl(base: HttpUrl, path: String, query: List<Pair<String, String>>): HttpUrl {
        val builder = base.newBuilder()
        path.split("/").filter { it.isNotEmpty() }.forEach { builder.addPathSegment(it) }
        query.forEach { (name, value) -> builder.addQueryParameter(name, value) }
        return builder.build()
    }

    private suspend fun <T> get(
        serializer: KSerializer<T>,
        path: String,
        query: List<Pair<String, String>> = emptyList(),
        base: HttpUrl? = null,
        timeoutMillis: Long? = null,
    ): T = send(serializer, path, "GET", query, body = null, base = base, timeoutMillis = timeoutMillis)

    private suspend fun <T> send(
        serializer: KSerializer<T>,
        path: String,
        method: String = "GET",
        query: List<Pair<String, String>> = emptyList(),
        body: ByteArray? = null,
        base: HttpUrl? = null,
        timeoutMillis: Long? = null,
        omitToken: Boolean = false,
    ): T {
        val data = sendRaw(path, method, query, body, base = base, timeoutMillis = timeoutMillis, omitToken = omitToken)
        return decode(serializer, data)
    }

    private suspend fun sendRaw(
        path: String,
        method: String = "GET",
        query: List<Pair<String, String>> = emptyList(),
        body: ByteArray? = null,
        contentType: String? = null,
        base: HttpUrl? = null,
        timeoutMillis: Long? = null,
        omitToken: Boolean = false,
        tokenOverride: String? = null,
    ): ByteArray {
        val own = baseUrl
        val resolvedBase = base ?: own ?: throw JellyfinException.NotConnected()
        val url = buildUrl(resolvedBase, path, query)
        val sentAt = serverClock.elapsed()
        val headers = mutableMapOf(
            "Authorization" to authorizationHeaderValue(tokenOverride ?: accessToken.takeUnless { omitToken }),
            "Accept" to "application/json",
        )
        val response = engine.execute(
            HttpRequestSpec(
                url = url.toString(),
                method = method,
                headers = headers,
                body = body,
                contentType = if (body != null) (contentType ?: "application/json") else null,
                timeoutMillis = timeoutMillis,
            )
        )
        // Not a stranger's, nor of a server left meanwhile.
        if (resolvedBase == own && own == baseUrl) response.dateMillis?.let { serverClock.note(it, sentAt) }
        if (response.status !in 200..299) throw JellyfinException.Http(response.status)
        return response.body
    }

    private fun <T> decode(serializer: KSerializer<T>, data: ByteArray): T =
        try {
            JellyfinJson.decodeFromString(serializer, data.decodeToString())
        } catch (e: SerializationException) {
            throw JellyfinException.Decoding(e.message ?: "unknown")
        } catch (e: IllegalArgumentException) {
            throw JellyfinException.Decoding(e.message ?: "unknown")
        }
}

/** Parses user/config-supplied base URL strings; null when unusable. */
fun parseBaseUrl(raw: String): HttpUrl? = raw.toHttpUrlOrNull()
