package app.finlet.core.livetv

import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.HttpEngine
import app.finlet.core.jellyfin.HttpRequestSpec
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.JellyfinClient
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinJson
import app.finlet.core.jellyfin.OkHttpEngine
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import okhttp3.HttpUrl

/**
 * Live TV on the wire: channels, the guide, tuning, and the session reports
 * every player files. Nothing here writes favourites, timers or recordings.
 */
interface LiveTvApi {
    suspend fun channels(): List<LiveTvChannel>
    suspend fun programs(channelIds: List<String>, from: Instant, to: Instant): List<LiveTvProgram>

    /**
     * Opens the channel's live stream (takes a tuner) and resolves how to
     * play it. Pair every success with a [LiveTvPlaybackEvent.Stopped]
     * report, which gives the tuner back.
     */
    suspend fun tune(channelId: String, allowDirect: Boolean): LiveTvPlaybackPlan

    /** Best effort; never throws. */
    suspend fun report(event: LiveTvPlaybackEvent, plan: LiveTvPlaybackPlan)
    fun imageUrl(itemId: String, tag: String?, maxWidth: Int): String?
}

/**
 * [LiveTvApi] over the signed-in [JellyfinClient]'s session. It has its own
 * [engine]: a cold tuner takes up to nine seconds to answer PlaybackInfo, too
 * close to the shared engine's read timeout.
 */
class JellyfinLiveTvApi(
    private val client: JellyfinClient,
    private val engine: HttpEngine = patientEngine(),
    /** Read at every tune: plugging in a receiver changes the audio answer. */
    private val codecSupport: () -> LiveTvCodecSupport,
) : LiveTvApi {

    override suspend fun channels(): List<LiveTvChannel> {
        val data = send(
            "LiveTv/Channels",
            query = listOf(
                "userId" to userId(),
                "addCurrentProgram" to "false",
                "enableImageTypes" to "Primary",
                "enableUserData" to "true",
                "EnableTotalRecordCount" to "false",
            ),
        )
        return withContext(Dispatchers.Default) { LiveTvDecode.channels(data.decodeToString()) }
    }

    override suspend fun programs(channelIds: List<String>, from: Instant, to: Instant): List<LiveTvProgram> {
        val uid = userId()
        if (channelIds.isEmpty()) return emptyList()
        val data = send(
            "LiveTv/Programs",
            query = listOf(
                "userId" to uid,
                "ChannelIds" to channelIds.joinToString(","),
                // Everything that overlaps the window.
                "MinEndDate" to LiveTvDate.format(from),
                "MaxStartDate" to LiveTvDate.format(to),
                "SortBy" to "StartDate",
                "Fields" to "Overview,Genres",
                "EnableImageTypes" to "Primary",
                "ImageTypeLimit" to "1",
                "EnableUserData" to "false",
                "EnableTotalRecordCount" to "false",
            ),
        )
        return withContext(Dispatchers.Default) { LiveTvDecode.programs(data.decodeToString()) }
    }

    @Serializable
    private data class TuneBody(
        @SerialName("UserId") val userId: String,
        @SerialName("DeviceProfile") val deviceProfile: DeviceProfile,
        @SerialName("MaxStreamingBitrate") val maxStreamingBitrate: Int,
        @SerialName("EnableDirectPlay") val enableDirectPlay: Boolean,
        @SerialName("EnableDirectStream") val enableDirectStream: Boolean,
        @SerialName("AutoOpenLiveStream") val autoOpenLiveStream: Boolean = true,
        @SerialName("IsPlayback") val isPlayback: Boolean = true,
        @SerialName("StartTimeTicks") val startTimeTicks: Long = 0,
    )

    override suspend fun tune(channelId: String, allowDirect: Boolean): LiveTvPlaybackPlan {
        val uid = userId()
        val base = client.baseUrl ?: throw LiveTvTuneException(LiveTvTuneError.NETWORK)
        val token = client.accessToken
        val bitrate = client.maxStreamingBitrate
        val support = withContext(Dispatchers.Default) { codecSupport() }
        val body = encode(
            TuneBody.serializer(),
            TuneBody(
                userId = uid,
                deviceProfile = LiveTvDeviceProfile.build(support, bitrate, allowDirect),
                maxStreamingBitrate = bitrate,
                enableDirectPlay = allowDirect,
                // Off as well, or the fallback would be offered the same stream again.
                enableDirectStream = allowDirect,
            ),
        )
        val data = send(
            "Items/$channelId/PlaybackInfo",
            method = "POST",
            query = listOf(
                "userId" to uid,
                "MaxStreamingBitrate" to bitrate.toString(),
                "AutoOpenLiveStream" to "true",
                "IsPlayback" to "true",
            ),
            body = body,
            timeoutMillis = TUNE_TIMEOUT_MILLIS,
        )
        val info = try {
            JellyfinJson.decodeFromString(LiveTvPlaybackInfo.serializer(), data.decodeToString())
        } catch (_: IllegalArgumentException) {
            throw LiveTvTuneException(LiveTvTuneError.NO_PLAYABLE_STREAM)
        }
        return try {
            LiveTvPlaybackPlan.resolve(info, channelId, base, token)
        } catch (e: LiveTvTuneException) {
            // The server may have opened the tuner for a stream we can't use.
            info.mediaSources.firstOrNull()?.takeIf { !it.liveStreamId.isNullOrEmpty() }?.let { source ->
                report(
                    LiveTvPlaybackEvent.Stopped,
                    LiveTvPlaybackPlan(
                        channelId = channelId,
                        url = "",
                        playMethod = "DirectStream",
                        mediaSourceId = source.id,
                        liveStreamId = source.liveStreamId,
                        playSessionId = info.playSessionId,
                    ),
                )
            }
            throw e
        }
    }

    @Serializable
    private data class ReportBody(
        @SerialName("ItemId") val itemId: String,
        @SerialName("MediaSourceId") val mediaSourceId: String?,
        @SerialName("PlaySessionId") val playSessionId: String?,
        @SerialName("LiveStreamId") val liveStreamId: String?,
        @SerialName("PlayMethod") val playMethod: String,
        @SerialName("IsPaused") val isPaused: Boolean?,
        @SerialName("CanSeek") val canSeek: Boolean = false,
        @SerialName("PositionTicks") val positionTicks: Long = 0,
    )

    override suspend fun report(event: LiveTvPlaybackEvent, plan: LiveTvPlaybackPlan) {
        val path = when (event) {
            LiveTvPlaybackEvent.Start -> "Sessions/Playing"
            is LiveTvPlaybackEvent.Progress -> "Sessions/Playing/Progress"
            LiveTvPlaybackEvent.Stopped -> "Sessions/Playing/Stopped"
        }
        val body = encode(
            ReportBody.serializer(),
            ReportBody(
                itemId = plan.channelId,
                mediaSourceId = plan.mediaSourceId,
                playSessionId = plan.playSessionId,
                liveStreamId = plan.liveStreamId,
                playMethod = plan.playMethod,
                isPaused = (event as? LiveTvPlaybackEvent.Progress)?.isPaused,
            ),
        )
        try {
            send(path, method = "POST", body = body, timeoutMillis = REPORT_TIMEOUT_MILLIS)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Best effort, like every other report; the server also reaps idle streams.
        }
    }

    override fun imageUrl(itemId: String, tag: String?, maxWidth: Int): String? =
        tag?.takeIf { it.isNotEmpty() }?.let { client.imageUrl(itemId, ImageKind.PRIMARY, it, maxWidth) }

    // Request plumbing (JellyfinClient's own is private)

    private fun userId(): String = client.userId?.takeIf { it.isNotEmpty() } ?: throw JellyfinException.NotConnected()

    private fun <T> encode(serializer: KSerializer<T>, value: T): ByteArray =
        JellyfinJson.encodeToString(serializer, value).encodeToByteArray()

    private suspend fun send(
        path: String,
        method: String = "GET",
        query: List<Pair<String, String>> = emptyList(),
        body: ByteArray? = null,
        timeoutMillis: Long? = null,
    ): ByteArray {
        val base: HttpUrl = client.baseUrl ?: throw JellyfinException.NotConnected()
        val url = base.newBuilder().apply {
            path.split('/').forEach { addPathSegment(it) }
            query.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        val response = engine.execute(
            HttpRequestSpec(
                url = url.toString(),
                method = method,
                headers = mapOf(
                    "Authorization" to client.authorizationHeaderValue(),
                    "Accept" to "application/json",
                ),
                body = body,
                contentType = if (body != null) "application/json" else null,
                timeoutMillis = timeoutMillis,
            )
        )
        if (response.status !in 200..299) throw JellyfinException.Http(response.status)
        return response.body
    }

    companion object {
        const val TUNE_TIMEOUT_MILLIS = 30_000L

        /** Short: the next channel waits for the old one's stop report. */
        const val REPORT_TIMEOUT_MILLIS = 5_000L

        fun patientEngine(): HttpEngine = OkHttpEngine(
            OkHttpEngine.defaultClient().newBuilder()
                .readTimeout(TUNE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                .build()
        )
    }
}
