package app.finlet.android.data

import app.finlet.core.jellyfin.AuthenticationResult
import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.JellyfinClient
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.PlaybackInfoResponse
import app.finlet.core.jellyfin.PublicSystemInfo
import app.finlet.core.jellyfin.QueryFilters
import app.finlet.core.jellyfin.QuickConnectResult
import okhttp3.HttpUrl

interface JellyfinApi {
    var baseUrl: HttpUrl?
    var accessToken: String?
    var userId: String?
    var maxStreamingBitrate: Int

    /** Epoch milliseconds on the server, whatever this TV's clock says. */
    fun serverNow(): Long = System.currentTimeMillis()

    suspend fun publicInfo(url: HttpUrl, timeoutMillis: Long): PublicSystemInfo
    suspend fun publicUsers(): List<JellyfinUser>
    suspend fun allUsers(): List<JellyfinUser>
    suspend fun currentUser(): JellyfinUser
    /** The account [token] belongs to; Http(401/403/404) when it is gone. */
    suspend fun userForToken(token: String): JellyfinUser
    suspend fun authenticate(username: String, password: String): AuthenticationResult
    suspend fun quickConnectEnabled(): Boolean
    suspend fun logout(token: String)
    suspend fun quickConnectInitiate(): QuickConnectResult
    suspend fun quickConnectState(secret: String): QuickConnectResult
    suspend fun authenticateWithQuickConnect(secret: String): AuthenticationResult
    suspend fun views(): List<MediaItem>
    suspend fun items(query: ItemQuery): List<MediaItem>
    suspend fun itemCount(query: ItemQuery): Int?
    suspend fun filters(): QueryFilters
    suspend fun item(id: String): MediaItem
    /** One title as the holder of [token] is shown it by the server at [base]. */
    suspend fun itemAs(id: String, userId: String, token: String, base: HttpUrl): MediaItem =
        throw JellyfinException.NotConnected()
    suspend fun resumeItems(): List<MediaItem>
    suspend fun latestItems(limit: Int): List<MediaItem>
    suspend fun nextUp(seriesId: String? = null): List<MediaItem>
    suspend fun specialFeatures(itemId: String): List<MediaItem>
    suspend fun similar(itemId: String, limit: Int): List<MediaItem>
    suspend fun localTrailers(itemId: String): List<MediaItem>
    suspend fun episodes(seriesId: String): List<MediaItem>
    suspend fun playbackInfo(
        itemId: String,
        audioStreamIndex: Int? = null,
        subtitleStreamIndex: Int? = null,
        profile: DeviceProfile? = null,
        mediaSourceId: String? = null,
    ): PlaybackInfoResponse
    fun streamUrl(itemId: String, mediaSourceId: String?, container: String?): String?
    fun audioStreamUrl(itemId: String): String?
    fun resolveServerPath(serverPath: String): String?
    fun imageUrl(itemId: String, kind: ImageKind, tag: String?, maxWidth: Int): String?
    suspend fun setFavorite(itemId: String, isFavorite: Boolean)
    suspend fun markPlayed(itemId: String, played: Boolean)
    suspend fun clearResumePosition(itemId: String)
    suspend fun reportPlaybackStart(
        itemId: String,
        positionSeconds: Double,
        context: app.finlet.core.playback.PlaybackReportContext? = null,
    ): Boolean
    suspend fun reportPlaybackProgress(
        itemId: String,
        positionSeconds: Double,
        isPaused: Boolean,
        context: app.finlet.core.playback.PlaybackReportContext? = null,
    ): Boolean
    suspend fun reportPlaybackStopped(
        itemId: String,
        positionSeconds: Double,
        context: app.finlet.core.playback.PlaybackReportContext? = null,
    ): Boolean
    suspend fun customPref(key: String): String?
    suspend fun setCustomPref(key: String, value: String)
    suspend fun customPrefs(userId: String? = null, token: String? = null): Map<String, String>
    suspend fun setCustomPrefs(values: Map<String, String?>, userId: String? = null, token: String? = null)
    suspend fun uploadClientLog(filename: String, contents: String): String
    suspend fun themeMedia(itemId: String): List<MediaItem>
}

class JellyfinClientApi(private val client: JellyfinClient) : JellyfinApi {
    override var baseUrl: HttpUrl?
        get() = client.baseUrl
        set(value) { client.baseUrl = value }
    override var accessToken: String?
        get() = client.accessToken
        set(value) { client.accessToken = value }
    override var userId: String?
        get() = client.userId
        set(value) { client.userId = value }
    override var maxStreamingBitrate: Int
        get() = client.maxStreamingBitrate
        set(value) { client.maxStreamingBitrate = value }

    override fun serverNow(): Long = client.serverClock.now()
    override suspend fun publicInfo(url: HttpUrl, timeoutMillis: Long) =
        client.publicInfo(url, timeoutMillis)
    override suspend fun publicUsers() = client.publicUsers()
    override suspend fun allUsers() = client.allUsers()
    override suspend fun currentUser() = client.currentUser()
    override suspend fun userForToken(token: String) = client.userForToken(token)
    override suspend fun authenticate(username: String, password: String) =
        client.authenticate(username, password)
    override suspend fun quickConnectEnabled() = client.quickConnectEnabled()
    override suspend fun logout(token: String) = client.logout(token)
    override suspend fun quickConnectInitiate() = client.quickConnectInitiate()
    override suspend fun quickConnectState(secret: String) = client.quickConnectState(secret)
    override suspend fun authenticateWithQuickConnect(secret: String) =
        client.authenticateWithQuickConnect(secret)
    override suspend fun views() = client.views()
    override suspend fun items(query: ItemQuery) = client.items(query)
    override suspend fun itemCount(query: ItemQuery) = client.itemCount(query)
    override suspend fun filters() = client.filters()
    override suspend fun item(id: String) = client.item(id)
    override suspend fun itemAs(id: String, userId: String, token: String, base: HttpUrl) =
        client.itemAs(id, userId, token, base)
    override suspend fun resumeItems() = client.resumeItems()
    override suspend fun latestItems(limit: Int) = client.latestItems(limit)
    override suspend fun nextUp(seriesId: String?) = client.nextUp(seriesId)
    override suspend fun specialFeatures(itemId: String) = client.specialFeatures(itemId)
    override suspend fun similar(itemId: String, limit: Int) = client.similar(itemId, limit)
    override suspend fun localTrailers(itemId: String) = client.localTrailers(itemId)
    override suspend fun episodes(seriesId: String) = client.episodes(seriesId)
    override suspend fun playbackInfo(
        itemId: String,
        audioStreamIndex: Int?,
        subtitleStreamIndex: Int?,
        profile: DeviceProfile?,
        mediaSourceId: String?,
    ) = client.playbackInfo(itemId, audioStreamIndex, subtitleStreamIndex, profile, mediaSourceId)
    override fun streamUrl(itemId: String, mediaSourceId: String?, container: String?) =
        client.streamUrl(itemId, mediaSourceId, container)
    override fun audioStreamUrl(itemId: String) = client.audioStreamUrl(itemId)
    override fun resolveServerPath(serverPath: String) = client.resolveServerPath(serverPath)
    override fun imageUrl(itemId: String, kind: ImageKind, tag: String?, maxWidth: Int) =
        client.imageUrl(itemId, kind, tag, maxWidth)
    override suspend fun setFavorite(itemId: String, isFavorite: Boolean) =
        client.setFavorite(itemId, isFavorite)
    override suspend fun markPlayed(itemId: String, played: Boolean) =
        client.markPlayed(itemId, played)
    override suspend fun clearResumePosition(itemId: String) = client.clearResumePosition(itemId)
    override suspend fun reportPlaybackStart(
        itemId: String,
        positionSeconds: Double,
        context: app.finlet.core.playback.PlaybackReportContext?,
    ) = client.reportPlaybackStart(itemId, positionSeconds, context)
    override suspend fun reportPlaybackProgress(
        itemId: String,
        positionSeconds: Double,
        isPaused: Boolean,
        context: app.finlet.core.playback.PlaybackReportContext?,
    ) = client.reportPlaybackProgress(itemId, positionSeconds, isPaused, context)
    override suspend fun reportPlaybackStopped(
        itemId: String,
        positionSeconds: Double,
        context: app.finlet.core.playback.PlaybackReportContext?,
    ) = client.reportPlaybackStopped(itemId, positionSeconds, context)
    override suspend fun customPref(key: String) = client.customPref(key)
    override suspend fun setCustomPref(key: String, value: String) =
        client.setCustomPref(key, value)
    override suspend fun customPrefs(userId: String?, token: String?) =
        client.customPrefs(userId = userId, token = token)
    override suspend fun setCustomPrefs(values: Map<String, String?>, userId: String?, token: String?) =
        client.setCustomPrefs(values = values, userId = userId, token = token)
    override suspend fun uploadClientLog(filename: String, contents: String) =
        client.uploadClientLog(filename, contents)
    override suspend fun themeMedia(itemId: String) = client.themeMedia(itemId)
}
