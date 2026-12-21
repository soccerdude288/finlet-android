package app.finlet.android

import app.finlet.android.data.JellyfinApi
import app.finlet.android.data.SecureStore
import app.finlet.core.jellyfin.AuthenticationResult
import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSourceInfo
import app.finlet.core.jellyfin.PlaybackInfoResponse
import app.finlet.core.jellyfin.PublicSystemInfo
import app.finlet.core.jellyfin.QueryFilters
import app.finlet.core.jellyfin.QuickConnectResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import app.finlet.core.jellyfin.StreamQuality
import okhttp3.HttpUrl

class FakeSecureStore : SecureStore {
    private val tokens = mutableMapOf<Pair<String, String>, String>()
    private val blobs = mutableMapOf<String, String>()

    override fun token(serverId: String, userId: String): String? = tokens[serverId to userId]
    override fun setToken(token: String, serverId: String, userId: String) {
        tokens[serverId to userId] = token
    }
    override fun deleteToken(serverId: String, userId: String) {
        tokens.remove(serverId to userId)
    }
    override fun deleteTokens(serverId: String) {
        tokens.keys.filter { it.first == serverId }.forEach(tokens::remove)
    }
    override fun blob(key: String): String? = blobs[key]
    override fun setBlob(key: String, value: String) {
        blobs[key] = value
    }
    override fun removeBlob(key: String) {
        blobs.remove(key)
    }
}

class FakeJellyfinApi : JellyfinApi {
    override var baseUrl: HttpUrl? = null
    override var accessToken: String? = null
    override var userId: String? = null
    override var maxStreamingBitrate: Int = StreamQuality.AUTO.maxBitrate

    var publicUsers: List<JellyfinUser> = emptyList()
    var allUsers: List<JellyfinUser> = emptyList()
    var currentUser: JellyfinUser? = null
    var currentUserDelayMillis = 0L
    var currentUserCalls = 0
    var allUsersCalls = 0
    var viewsDelayMillis = 0L
    var searchDelayMillis = 0L
    var latestItems: List<MediaItem> = emptyList()
    var resumeItems: List<MediaItem> = emptyList()
    var nextUpItems: List<MediaItem> = emptyList()
    var views: List<MediaItem> = emptyList()
    var filters: QueryFilters = QueryFilters()
    var searchItems: List<MediaItem> = emptyList()
    var searchFailure: Exception? = null
    var playlistItems: List<MediaItem> = emptyList()
    var gridItems: List<MediaItem> = emptyList()
    var itemCountHandler: (suspend (ItemQuery) -> Int?)? = null
    val itemCountQueries = mutableListOf<ItemQuery>()
    var itemsHandler: (suspend (ItemQuery) -> List<MediaItem>)? = null
    var itemsFailure: Exception? = null
    val itemsQueries = mutableListOf<ItemQuery>()
    var homeOffline: Boolean = false
    /** What Home's requests fail with, instead of being unreachable. */
    var homeFailure: Exception? = null
    private fun failHome() {
        homeFailure?.let { throw it }
        if (homeOffline) error("offline")
    }
    var customPrefFailure: Exception? = null
    /** What the server's IsFavorite=true query answers. */
    var serverFavorites: List<MediaItem> = emptyList()
    var favoriteFailure: Exception? = null
    val favoriteWrites = mutableListOf<Pair<String, Boolean>>()
    val usersByToken = mutableMapOf<String, Result<JellyfinUser>>()
    var publicUsersFailure: Exception? = null
    var authFailure: Exception? = null
    val localTrailersById = mutableMapOf<String, List<MediaItem>>()
    var localTrailersCalls = 0
    var clearResumeFailure: Exception? = null
    val clearResumeCalls = mutableListOf<String>()
    /** The MediaSourceId of every PlaybackInfo request, in order. */
    val playbackInfoSourceIds = mutableListOf<String?>()
    /** PlaybackInfo by item and requested version, before [playbackInfoById]. */
    val playbackInfoByVersion = mutableMapOf<Pair<String, String>, PlaybackInfoResponse>()
    val itemDelayMillis = mutableMapOf<String, Long>()
    val itemsByParent = mutableMapOf<String, List<MediaItem>>()
    val itemsByGenre = mutableMapOf<String, List<MediaItem>>()
    val itemsByPerson = mutableMapOf<String, List<MediaItem>>()
    val itemsByStudio = mutableMapOf<String, List<MediaItem>>()
    var boxSets: List<MediaItem> = emptyList()
    val itemsByTag = mutableMapOf<String, List<MediaItem>>()
    val episodesBySeries = mutableMapOf<String, List<MediaItem>>()
    var episodesFailure: Exception? = null
    var episodesCalls = 0
    var randomItems: List<MediaItem> = emptyList()
    val customPrefs = mutableMapOf<String, String>()
    /** Per-user DisplayPreferences bags keyed by userId (falls back to [customPrefs] for active user). */
    val customPrefsByUser = mutableMapOf<String, MutableMap<String, String>>()
    data class CustomPrefsWrite(
        val values: Map<String, String?>,
        val userId: String?,
        val token: String?,
    )
    val setCustomPrefsCalls = mutableListOf<CustomPrefsWrite>()
    val customPrefsReadCalls = mutableListOf<Pair<String?, String?>>()
    val fullItems = mutableMapOf<String, MediaItem>()
    val extras = mutableMapOf<String, List<MediaItem>>()
    val similar = mutableMapOf<String, List<MediaItem>>()
    var setCustomPrefCalls = 0
    val authResults = mutableMapOf<String, AuthenticationResult>()
    var lastAuth: Pair<String, String>? = null
    var quickConnectEnabled = false
    var quickConnectAttempt = QuickConnectResult("secret", "code")
    val quickConnectStates = ArrayDeque<Result<QuickConnectResult>>()
    var quickConnectAuthResult: AuthenticationResult? = null
    var quickConnectStateCalls = 0
    val markPlayedCalls = mutableListOf<Pair<String, Boolean>>()
    var markPlayedFailure: Exception? = null
    val reportStoppedCalls = mutableListOf<Pair<String, Double>>()
    var reportFailure: Boolean = false
    var playbackInfoById = mutableMapOf<String, PlaybackInfoResponse>()
    /** Every device profile sent with a PlaybackInfo request, in order. */
    val playbackInfoProfiles = mutableListOf<DeviceProfile?>()
    var uploadClientLogCalls = 0
    var publicInfoHandler: (suspend (HttpUrl, Long) -> PublicSystemInfo)? = null


    override suspend fun publicInfo(url: HttpUrl, timeoutMillis: Long) =
        publicInfoHandler?.invoke(url, timeoutMillis)
            ?: PublicSystemInfo(id = "server", serverName = "Server")
    override suspend fun publicUsers(): List<JellyfinUser> {
        publicUsersFailure?.let { throw it }
        return publicUsers
    }
    override suspend fun userForToken(token: String): JellyfinUser =
        usersByToken[token]?.getOrThrow() ?: throw JellyfinException.Http(401)
    override suspend fun allUsers(): List<JellyfinUser> {
        allUsersCalls += 1
        return allUsers
    }
    override suspend fun currentUser(): JellyfinUser {
        currentUserCalls += 1
        if (currentUserDelayMillis > 0) delay(currentUserDelayMillis)
        return currentUser ?: error("No current user")
    }
    override suspend fun authenticate(username: String, password: String): AuthenticationResult {
        lastAuth = username to password
        authFailure?.let { throw it }
        return authResults[username] ?: error("No auth result for $username")
    }
    override suspend fun quickConnectEnabled(): Boolean = quickConnectEnabled
    val loggedOutTokens = mutableListOf<String>()
    override suspend fun logout(token: String) { loggedOutTokens += token }
    override suspend fun quickConnectInitiate() = quickConnectAttempt
    override suspend fun quickConnectState(secret: String): QuickConnectResult {
        quickConnectStateCalls += 1
        return quickConnectStates.removeFirstOrNull()?.getOrThrow()
            ?: run {
                delay(Long.MAX_VALUE)
                throw CancellationException()
            }
    }
    override suspend fun authenticateWithQuickConnect(secret: String): AuthenticationResult =
        quickConnectAuthResult ?: error("No quick connect auth result")
    override suspend fun views(): List<MediaItem> {
        failHome()
        if (viewsDelayMillis > 0) delay(viewsDelayMillis)
        return views
    }
    override suspend fun items(query: ItemQuery): List<MediaItem> {
        itemsQueries += query
        if (query.isFavorite == true) {
            failHome()
            itemsFailure?.let { throw it }
            return serverFavorites
        }
        itemsHandler?.let { return it(query) }
        if (query.searchTerm != null) {
            if (searchDelayMillis > 0) delay(searchDelayMillis)
            searchFailure?.let { throw it }
            return searchItems
        }
        itemsFailure?.let { throw it }
        return when {
            query.includeItemTypes.any { it.wire == "Playlist" } -> playlistItems
            query.sortBy == "Random" -> randomItems
            query.ids.isNotEmpty() -> query.ids.mapNotNull { id ->
                fullItems[id] ?: gridItems.firstOrNull { it.id == id }
            }
            query.personIds.isNotEmpty() -> itemsByPerson[query.personIds.first()].orEmpty()
            query.studioIds.isNotEmpty() -> itemsByStudio[query.studioIds.first()].orEmpty()
            query.includeItemTypes == listOf(JellyfinItemType.BOX_SET) && query.parentId == null -> boxSets
            query.parentId != null -> itemsByParent[query.parentId].orEmpty()
            query.genres.isNotEmpty() -> itemsByGenre[query.genres.first()].orEmpty()
            query.tags.isNotEmpty() -> itemsByTag[query.tags.first()].orEmpty()
            else -> gridItems
        }
    }
    override suspend fun itemCount(query: ItemQuery): Int? {
        itemCountQueries += query
        return itemCountHandler?.invoke(query)
    }
    override suspend fun filters(): QueryFilters {
        failHome()
        if (viewsDelayMillis > 0) delay(viewsDelayMillis)
        return filters
    }
    override suspend fun item(id: String): MediaItem {
        itemDelayMillis[id]?.let { delay(it) }
        if (!reachable()) throw JellyfinException.NotConnected()
        return fullItems[id] ?: if (knowsItsTitles) {
            (itemsFailure ?: episodesFailure)?.let { throw it }
            // As the server does: what it lists it also has, and what it hasn't is a 404.
            listed(id) ?: itemsHandler?.invoke(ItemQuery(ids = listOf(id)))?.firstOrNull { it.id == id } ?: throw JellyfinException.Http(404)
        } else {
            error("No item $id")
        }
    }
    /** Off: a title the test didn't mention is a request that failed, not a title there isn't. */
    var knowsItsTitles = false
    var reachable: () -> Boolean = { true }
    private fun listed(id: String): MediaItem? =
        (
            listOf(gridItems, boxSets, latestItems, resumeItems, nextUpItems, serverFavorites, searchItems, randomItems, playlistItems) +
                episodesBySeries.values + itemsByParent.values + itemsByGenre.values + itemsByPerson.values +
                itemsByStudio.values + itemsByTag.values + extras.values + localTrailersById.values + similar.values
            ).flatten().firstOrNull { it.id == id }
    /** What each token is shown by id, and what it is refused (null); anything else fails like a connection. */
    val itemsAs = mutableMapOf<String, Map<String, MediaItem?>>()
    val itemAsCalls = mutableListOf<Triple<String, String, HttpUrl>>()
    override suspend fun itemAs(id: String, userId: String, token: String, base: HttpUrl): MediaItem {
        itemAsCalls += Triple(id, token, base)
        val shown = itemsAs[token] ?: throw JellyfinException.Http(401)
        if (id !in shown) throw java.io.IOException("reset")
        return shown[id] ?: throw JellyfinException.Http(404)
    }
    var serverNow: () -> Long = System::currentTimeMillis
    override fun serverNow(): Long = serverNow.invoke()
    override suspend fun resumeItems(): List<MediaItem> {
        failHome()
        return resumeItems
    }
    override suspend fun latestItems(limit: Int): List<MediaItem> {
        failHome()
        return latestItems.take(limit)
    }
    override suspend fun nextUp(seriesId: String?): List<MediaItem> {
        failHome()
        return nextUpItems
    }
    override suspend fun specialFeatures(itemId: String): List<MediaItem> = extras[itemId].orEmpty()
    override suspend fun similar(itemId: String, limit: Int): List<MediaItem> =
        similar[itemId].orEmpty().take(limit)
    override suspend fun localTrailers(itemId: String): List<MediaItem> {
        localTrailersCalls += 1
        return localTrailersById[itemId].orEmpty()
    }
    override suspend fun episodes(seriesId: String): List<MediaItem> {
        episodesCalls++
        episodesFailure?.let { throw it }
        return episodesBySeries[seriesId].orEmpty()
    }
    override suspend fun playbackInfo(
        itemId: String,
        audioStreamIndex: Int?,
        subtitleStreamIndex: Int?,
        profile: DeviceProfile?,
        mediaSourceId: String?,
    ): PlaybackInfoResponse = playbackInfoProfiles.add(profile).let {
        playbackInfoSourceIds += mediaSourceId
        if (mediaSourceId != null) playbackInfoByVersion[itemId to mediaSourceId] else playbackInfoById[itemId]
    } ?: PlaybackInfoResponse(
        mediaSources = listOf(
            MediaSourceInfo(
                id = itemId,
                container = "mp4",
                supportsDirectPlay = true,
            )
        ),
        playSessionId = "play-$itemId",
    )
    override fun streamUrl(itemId: String, mediaSourceId: String?, container: String?) =
        "http://example.test/$itemId"
    override fun audioStreamUrl(itemId: String) = "http://example.test/audio/$itemId"
    override fun resolveServerPath(serverPath: String) = "http://example.test$serverPath"
    override fun imageUrl(itemId: String, kind: ImageKind, tag: String?, maxWidth: Int) =
        "http://example.test/img/$itemId?w=$maxWidth&kind=${kind.wire}"
    override suspend fun setFavorite(itemId: String, isFavorite: Boolean) {
        favoriteFailure?.let { throw it }
        favoriteWrites += itemId to isFavorite
    }
    override suspend fun clearResumePosition(itemId: String) {
        clearResumeCalls += itemId
        clearResumeFailure?.let { throw it }
    }
    override suspend fun markPlayed(itemId: String, played: Boolean) {
        markPlayedCalls += itemId to played
        markPlayedFailure?.let { throw it }
    }
    override suspend fun reportPlaybackStart(
        itemId: String,
        positionSeconds: Double,
        context: app.finlet.core.playback.PlaybackReportContext?,
    ): Boolean = !reportFailure
    override suspend fun reportPlaybackProgress(
        itemId: String,
        positionSeconds: Double,
        isPaused: Boolean,
        context: app.finlet.core.playback.PlaybackReportContext?,
    ): Boolean = !reportFailure
    override suspend fun reportPlaybackStopped(
        itemId: String,
        positionSeconds: Double,
        context: app.finlet.core.playback.PlaybackReportContext?,
    ): Boolean {
        if (reportFailure) return false
        reportStoppedCalls += itemId to positionSeconds
        return true
    }
    override suspend fun customPref(key: String): String? {
        customPrefFailure?.let { throw it }
        return customPrefs[key]
    }
    override suspend fun setCustomPref(key: String, value: String) {
        setCustomPrefCalls += 1
        customPrefs[key] = value
    }
    /** Holds prefs reads and writes until completed. */
    var customPrefsGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    private fun customPrefsBag(forUser: String?) =
        if (forUser == null || forUser == userId) customPrefs else customPrefsByUser.getOrPut(forUser) { mutableMapOf() }
    override suspend fun customPrefs(userId: String?, token: String?): Map<String, String> {
        customPrefsReadCalls += userId to token
        val answer = customPrefsBag(userId).toMap()
        customPrefsGate?.await()
        customPrefFailure?.let { throw it }
        return answer
    }
    override suspend fun setCustomPrefs(values: Map<String, String?>, userId: String?, token: String?) {
        setCustomPrefCalls += 1
        setCustomPrefsCalls += CustomPrefsWrite(values, userId, token)
        customPrefsGate?.await()
        customPrefFailure?.let { throw it }
        customPrefsBag(userId).putAll(values.mapValues { it.value ?: "" })
    }
    override suspend fun uploadClientLog(filename: String, contents: String): String {
        uploadClientLogCalls += 1
        return "server.log"
    }
    var themeMediaById = mutableMapOf<String, List<MediaItem>>()
    override suspend fun themeMedia(itemId: String): List<MediaItem> =
        themeMediaById[itemId].orEmpty()
}
