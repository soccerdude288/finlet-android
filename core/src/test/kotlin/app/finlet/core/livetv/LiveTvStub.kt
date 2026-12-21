package app.finlet.core.livetv

import java.time.Instant
import kotlinx.coroutines.CompletableDeferred

/** A half hour on the dot: 1800 s x 994 004. */
internal val t0: Instant = Instant.ofEpochSecond(1_789_207_200)

internal fun minutes(count: Long): Instant = t0.plusSeconds(count * 60)

internal fun program(id: String, channel: String, startMinutes: Long, minutes: Long, name: String = id) =
    LiveTvProgram(id, channel, name, start = minutes(startMinutes), end = minutes(startMinutes + minutes))

internal open class LiveTvStubApi : LiveTvApi {
    var channels: List<LiveTvChannel> = emptyList()
    var programs: List<LiveTvProgram> = emptyList()
    var tuneError: Exception? = null

    /** Set to hold a channel's tune open until the test completes it. */
    val tuneGates = mutableMapOf<String, CompletableDeferred<Unit>>()
    var channelCalls = 0
    val programCalls = mutableListOf<Triple<List<String>, Instant, Instant>>()

    /** Everything the server would see, in order. */
    val log = mutableListOf<String>()
    private var opened = 0

    override suspend fun channels(): List<LiveTvChannel> {
        channelCalls++
        return channels
    }

    override suspend fun programs(channelIds: List<String>, from: Instant, to: Instant): List<LiveTvProgram> {
        programCalls += Triple(channelIds, from, to)
        return programs.filter { it.channelId in channelIds && it.end > from && it.start < to }
    }

    override suspend fun tune(channelId: String, allowDirect: Boolean): LiveTvPlaybackPlan {
        log += if (allowDirect) "open $channelId" else "open $channelId hls"
        tuneGates[channelId]?.await()
        tuneError?.let { throw it }
        opened++
        return LiveTvPlaybackPlan(
            channelId = channelId,
            url = "http://127.0.0.1:9/$channelId-$opened.ts",
            playMethod = if (allowDirect) "DirectStream" else "Transcode",
            liveStreamId = "ls-$channelId-$opened",
            isDirect = allowDirect,
        )
    }

    override suspend fun report(event: LiveTvPlaybackEvent, plan: LiveTvPlaybackPlan) {
        val what = when (event) {
            LiveTvPlaybackEvent.Start -> "start"
            is LiveTvPlaybackEvent.Progress -> "progress"
            LiveTvPlaybackEvent.Stopped -> "stop"
        }
        log += "$what ${plan.channelId}"
    }

    override fun imageUrl(itemId: String, tag: String?, maxWidth: Int): String? = null
}
