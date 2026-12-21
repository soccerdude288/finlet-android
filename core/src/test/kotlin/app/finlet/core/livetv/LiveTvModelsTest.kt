package app.finlet.core.livetv

import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.parental.LiveTvPolicy
import java.io.IOException
import java.time.Duration
import java.time.ZoneId
import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports FinletTVLiveTVModelTests and the pure half of FinletTVLiveTVGateTests. */
class LiveTvModelsTest {

    private fun view(id: String, collectionType: String) =
        MediaItem(id = id, name = id, type = JellyfinItemType.COLLECTION_FOLDER, collectionType = collectionType)

    @Test
    fun `the tab is only for a grown-up on a server with Live TV`() {
        val live = view("v-live", "livetv")
        val movies = view("v-mov", "movies")
        assertTrue(LiveTvPolicy.isAvailable(listOf(movies, live), profileIsGrownUp = true))
        assertFalse(LiveTvPolicy.isAvailable(listOf(movies, live), profileIsGrownUp = false))
        assertFalse(LiveTvPolicy.isAvailable(listOf(movies), profileIsGrownUp = true))
        assertFalse(LiveTvPolicy.isAvailable(emptyList(), profileIsGrownUp = true))
    }

    @Test
    fun `parses Jellyfin's seven-digit dates`() {
        val date = LiveTvDate.parse("2026-11-08T21:00:00.0000000Z")
        assertNotNull(date)
        assertEquals(date, LiveTvDate.parse("2026-11-08T21:00:00Z"))
        assertEquals(date, LiveTvDate.parse("2026-11-08T21:00:00"))
        assertEquals(date, LiveTvDate.parse("2026-11-08T21:00:00.9999999Z"))
        assertEquals(date, LiveTvDate.parse("2026-11-08T14:00:00-07:00"))
        assertEquals("2026-11-08T21:00:00Z", LiveTvDate.format(date!!))
        assertNull(LiveTvDate.parse(""))
        assertNull(LiveTvDate.parse(null))
        assertNull(LiveTvDate.parse("soon"))
    }

    @Test
    fun `channels decode and sort by number, favourites first`() {
        val json = """
        {"Items":[
          {"Id":"a","Name":"KUCW","ChannelNumber":"4.30","ImageTags":{"Primary":"t1"}},
          {"Id":"b","Name":"Rewind","ChannelNumber":"4.3"},
          {"Id":"c","Name":"KUTV","Number":"2.1"},
          {"Id":"d","Name":"Fave","ChannelNumber":"9.1","UserData":{"IsFavorite":true}},
          {"Id":"e","Name":"NoNumber"}
        ]}
        """
        val channels = LiveTvDecode.channels(json)
        assertEquals("t1", channels.first().imageTag)
        assertEquals("2.1", channels[2].number)
        assertEquals(listOf("d", "c", "b", "a", "e"), LiveTvChannel.guideOrder(channels).map { it.id })
    }

    @Test
    fun `channels with the same number sort by name, with numbers as numbers`() {
        val channels = listOf("Sport 10", "sport 2", "Arts").map { LiveTvChannel(it, it) }
        assertEquals(listOf("Arts", "sport 2", "Sport 10"), LiveTvChannel.guideOrder(channels).map { it.id })
    }

    @Test
    fun `a malformed programme is skipped, not the page`() {
        val json = """
        {"Items":[
          {"Id":"p1","ChannelId":"c","Name":"Game","StartDate":"2026-11-08T18:00:00.0000000Z","EndDate":"2026-11-08T21:00:00.0000000Z","IsLive":true,"Genres":["Sports"],"EpisodeTitle":"A at B"},
          {"Id":"p2","ChannelId":"c","Name":"Broken"},
          {"Id":"p4","ChannelId":"c","Name":"Wrong type","StartDate":7,"EndDate":[]},
          {"Id":"p3","ChannelId":"c","Name":"Premiere","StartDate":"2026-11-08T21:00:00Z","EndDate":"2026-11-08T22:00:00Z","IsPremiere":true}
        ]}
        """
        val programs = LiveTvDecode.programs(json)
        assertEquals(listOf("p1", "p3"), programs.map { it.id })
        assertEquals("Live", programs[0].badge)
        assertEquals(3L * 3600, programs[0].durationSeconds)
        assertEquals("A at B", programs[0].episodeTitle)
        assertEquals("New", programs[1].badge)
        assertEquals(emptyList<LiveTvProgram>(), LiveTvDecode.programs("{}"))
        assertThrows(JellyfinException.Decoding::class.java) { LiveTvDecode.programs("<html>") }
    }

    @Test
    fun `now, next and progress`() {
        val programs = listOf(
            program("b", "c", 30, 30),
            program("a", "c", 0, 30),
            program("c", "c", 60, 60),
        )
        val at = minutes(15)
        val schedule = LiveTvSchedule.nowAndNext(programs, at)
        assertEquals("a", schedule.now?.id)
        assertEquals("b", schedule.next?.id)
        assertEquals(0.5, schedule.now!!.progress(at), 0.001)

        val gap = LiveTvSchedule.nowAndNext(listOf(program("c", "c", 60, 60)), at)
        assertNull(gap.now)
        assertEquals("c", gap.next?.id)
    }

    @Test
    fun `cells clip, fill gaps and span the window`() {
        val programs = listOf(
            program("early", "c", -45, 60),
            program("mid", "c", 30, 30),
            program("late", "c", 90, 120),
            program("zero", "c", 70, 0),
        )
        val cells = LiveTvGuideLayout.cells("c", programs, t0, minutes(120))
        assertEquals(listOf("early", "gap", "mid", "gap", "late"), cells.map { it.program?.id ?: "gap" })
        assertEquals(t0, cells.first().start)
        assertEquals(minutes(120), cells.last().end)
        assertEquals(120L * 60, cells.sumOf { it.durationSeconds })
        assertEquals(cells.size, cells.map { it.id }.toSet().size)

        val empty = LiveTvGuideLayout.cells("x", emptyList(), t0, minutes(60))
        assertEquals(1, empty.size)
        assertNull(empty[0].program)
    }

    @Test
    fun `ticks, slots and chunks`() {
        assertEquals(t0, LiveTvSchedule.slotStart(minutes(29)))
        assertEquals(minutes(30), LiveTvSchedule.slotStart(minutes(31)))
        assertEquals(listOf(minutes(30), minutes(60), minutes(90)), LiveTvGuideLayout.ticks(minutes(10), minutes(95)))
        assertEquals(listOf(40, 40, 40, 17), LiveTvSchedule.chunks((0 until 137).toList()).map { it.size })
        assertTrue(LiveTvSchedule.chunks(emptyList<Int>()).isEmpty())
    }

    @Test
    fun `merge dedupes and drops what ended`() {
        val a = program("a", "c", -60, 30)
        val b = program("b", "c", 0, 30)
        val merged = LiveTvSchedule.merge(listOf(a, b), listOf(b.copy(name = "B updated"), program("c", "c", 30, 30)), t0)
        assertEquals(listOf("b", "c"), merged.map { it.id })
        assertEquals("B updated", merged.first().name)
    }

    @Test
    fun `channel step wraps like a cable box`() {
        val channels = listOf("a", "b", "c").map { LiveTvChannel(it, it.uppercase()) }
        assertEquals("b", LiveTvChannelStep.channel("a", 1, channels)?.id)
        assertEquals("a", LiveTvChannelStep.channel("c", 1, channels)?.id)
        assertEquals("c", LiveTvChannelStep.channel("a", -1, channels)?.id)
        assertEquals("a", LiveTvChannelStep.channel("gone", 1, channels)?.id)
        assertNull(LiveTvChannelStep.channel("a", 1, channels.take(1)))
        assertNull(LiveTvChannelStep.channel("a", 1, emptyList()))
    }

    @Test
    fun `wording`() {
        val utc = ZoneId.of("UTC")
        val show = program("p", "c", 0, 90)
        assertEquals("1 hr 30 min left", LiveTvFormat.remaining(show, t0))
        assertEquals("20 min left", LiveTvFormat.remaining(show, minutes(70)))
        assertEquals("1 min left", LiveTvFormat.remaining(show, minutes(90)))
        assertEquals("Today", LiveTvFormat.day(t0, t0, utc, Locale.US))
        assertEquals("Tomorrow", LiveTvFormat.day(minutes(24 * 60), t0, utc, Locale.US))
        val later = t0 + Duration.ofDays(3)
        assertEquals(
            later.atZone(utc).dayOfWeek.name.lowercase(),
            LiveTvFormat.day(later, t0, utc, Locale.US).lowercase(),
        )
        val channel = LiveTvChannel("c", "KTVX", "4.1")
        assertEquals("4.1  KTVX", LiveTvFormat.channelLine(channel))
        assertEquals("KTVX", LiveTvFormat.channelLine(channel.copy(number = null)))
        assertEquals(
            "Today 0 – 90 · 90 min · 4.1 KTVX",
            LiveTvFormat.whenLine(show, channel, t0, utc, Locale.US) { ((it.epochSecond - t0.epochSecond) / 60).toString() },
        )
    }

    // Playback plan

    private fun info(source: LiveTvPlaybackInfo.Source, session: String? = null) =
        LiveTvPlaybackInfo(listOf(source), playSessionId = session)

    @Test
    fun `plan uses the transcode URL under a proxy path`() {
        val plan = LiveTvPlaybackPlan.resolve(
            info(
                LiveTvPlaybackInfo.Source(
                    id = "ms1",
                    transcodingUrl = "/videos/abc/master.m3u8?DeviceId=d&TranscodeReasons=VideoCodecNotSupported,AudioCodecNotSupported",
                    liveStreamId = "ls1",
                    mediaStreams = listOf(
                        LiveTvPlaybackInfo.Stream("Video", "mpeg2video"),
                        LiveTvPlaybackInfo.Stream("Audio", "ac3"),
                        LiveTvPlaybackInfo.Stream("Subtitle", "cc"),
                    ),
                ),
                session = "ps1",
            ),
            "abc", "https://host.example/jellyfin/".toHttpUrl(), "tok",
        )
        assertEquals(
            "https://host.example/jellyfin/videos/abc/master.m3u8?DeviceId=d&TranscodeReasons=VideoCodecNotSupported,AudioCodecNotSupported&ApiKey=tok",
            plan.url,
        )
        assertEquals("Transcode", plan.playMethod)
        assertTrue(plan.isHls)
        assertFalse(plan.isDirect)
        assertEquals("ls1", plan.liveStreamId)
        assertEquals("ps1", plan.playSessionId)
        assertEquals("mpeg2video/ac3", plan.sourceCodecs)
    }

    @Test
    fun `plan keeps a server token and calls a remux direct stream`() {
        val plan = LiveTvPlaybackPlan.resolve(
            info(
                LiveTvPlaybackInfo.Source(
                    transcodingUrl = "/videos/abc/master.m3u8?ApiKey=server",
                    transcodeReasons = listOf("ContainerNotSupported", "AudioCodecNotSupported"),
                ),
            ),
            "abc", "http://h:8096".toHttpUrl(), "tok",
        )
        assertEquals("http://h:8096/videos/abc/master.m3u8?ApiKey=server", plan.url)
        assertEquals("DirectStream", plan.playMethod)
    }

    @Test
    fun `plan plays an HLS source directly and refuses nothing playable`() {
        val base = "http://h".toHttpUrl()
        val hls = LiveTvPlaybackPlan.resolve(
            info(LiveTvPlaybackInfo.Source(path = "http://iptv.example/ch1/index.m3u8", supportsDirectPlay = true)),
            "c", base, null,
        )
        assertEquals("DirectPlay", hls.playMethod)
        assertEquals("http://iptv.example/ch1/index.m3u8", hls.url)

        fun error(info: LiveTvPlaybackInfo): LiveTvTuneError =
            assertThrows(LiveTvTuneException::class.java) { LiveTvPlaybackPlan.resolve(info, "c", base, null) }.error
        val ts = LiveTvPlaybackInfo.Source(
            path = "http://h/LiveTv/LiveStreamFiles/x/stream.ts", supportsDirectPlay = false, supportsDirectStream = false,
        )
        assertEquals(LiveTvTuneError.NO_PLAYABLE_STREAM, error(info(ts)))
        assertEquals(LiveTvTuneError.NO_PLAYABLE_STREAM, error(LiveTvPlaybackInfo()))
        assertEquals(LiveTvTuneError.NOT_ALLOWED, error(LiveTvPlaybackInfo(errorCode = "NotAllowed")))
        assertEquals(LiveTvTuneError.NO_PLAYABLE_STREAM, error(LiveTvPlaybackInfo(errorCode = "NoCompatibleStream")))
    }

    /** What a real server answers for an HDHomeRun channel (probed 2026-11-11): `Path` on the server's LAN IP. */
    @Test
    fun `plan plays the tuner's stream against the active base`() {
        val plan = LiveTvPlaybackPlan.resolve(
            info(
                LiveTvPlaybackInfo.Source(
                    id = "native_b23",
                    path = "http://192.168.1.50:8096/LiveTv/LiveStreamFiles/3b27/stream.ts",
                    supportsDirectPlay = true,
                    supportsDirectStream = true,
                    liveStreamId = "e232_af99",
                    mediaStreams = listOf(
                        LiveTvPlaybackInfo.Stream("Video", "mpeg2video"), LiveTvPlaybackInfo.Stream("Audio", "ac3"),
                    ),
                ),
                session = "5a1f",
            ),
            "cda1", "https://host.example/jellyfin/".toHttpUrl(), "tok",
        )
        assertEquals(
            "https://host.example/jellyfin/Videos/cda1/stream.ts?static=true&MediaSourceId=native_b23&LiveStreamId=e232_af99&PlaySessionId=5a1f&ApiKey=tok",
            plan.url,
        )
        assertEquals("DirectStream", plan.playMethod)
        assertTrue(plan.isDirect)
        assertFalse(plan.isHls)
        assertEquals("mpeg2video/ac3", plan.sourceCodecs)
    }

    @Test
    fun `direct beats a transcode when both are offered`() {
        val source = LiveTvPlaybackInfo.Source(
            id = "ms", supportsDirectPlay = true, transcodingUrl = "/videos/c/master.m3u8?x=1", liveStreamId = "ls",
        )
        val plan = LiveTvPlaybackPlan.resolve(info(source), "c", "http://h:8096".toHttpUrl(), null)
        assertEquals("http://h:8096/Videos/c/stream.ts?static=true&MediaSourceId=ms&LiveStreamId=ls", plan.url)
    }

    /** SupportsDirectStream beside a TranscodingUrl means "I'd convert the audio": raw would be silent here. */
    @Test
    fun `the server's HLS beats a stream it only offers to repackage`() {
        val source = LiveTvPlaybackInfo.Source(
            supportsDirectPlay = false, supportsDirectStream = true,
            transcodingUrl = "/videos/c/master.m3u8?TranscodeReasons=AudioCodecNotSupported",
        )
        val plan = LiveTvPlaybackPlan.resolve(info(source), "c", "http://h:8096".toHttpUrl(), null)
        assertTrue(plan.isHls)
        assertEquals("DirectStream", plan.playMethod)
        assertFalse(plan.isDirect)
        val onlyDirect = LiveTvPlaybackPlan.resolve(info(source.copy(transcodingUrl = null)), "c", "http://h:8096".toHttpUrl(), null)
        assertEquals("http://h:8096/Videos/c/stream.ts?static=true", onlyDirect.url)
    }

    // Device profile

    private val everything = LiveTvCodecSupport(
        mpeg2Video = true, h264 = true, hevc = true, ac3 = true, eac3 = true, aac = true, mp2 = true,
    )

    @Test
    fun `the profile offers the broadcast transport stream`() {
        val profile = LiveTvDeviceProfile.build(everything, 40_000_000)
        val direct = profile.directPlayProfiles.single()
        assertTrue("ts" in direct.container.split(','))
        assertEquals("mpeg2video,h264,hevc", direct.videoCodec)
        assertEquals("ac3,eac3,aac,mp2", direct.audioCodec)
        assertEquals(40_000_000, profile.maxStreamingBitrate)
        assertEquals("hls", profile.transcodingProfiles.single().protocolName)
    }

    @Test
    fun `the profile claims only what this device decodes`() {
        val noMpeg2 = LiveTvDeviceProfile.build(everything.copy(mpeg2Video = false, mp2 = false), 1)
        assertEquals("h264,hevc", noMpeg2.directPlayProfiles.single().videoCodec)
        assertEquals("ac3,eac3,aac", noMpeg2.directPlayProfiles.single().audioCodec)
        val noAc3 = LiveTvDeviceProfile.build(everything.copy(ac3 = false, eac3 = false), 1)
        assertEquals("aac,mp2", noAc3.directPlayProfiles.single().audioCodec)
        assertEquals("aac", noAc3.transcodingProfiles.single().audioCodec)
        val noAudio = everything.copy(ac3 = false, eac3 = false, aac = false, mp2 = false)
        assertTrue(LiveTvDeviceProfile.build(noAudio, 1).directPlayProfiles.isEmpty())
        assertTrue(LiveTvDeviceProfile.build(everything, 1, allowDirect = false).directPlayProfiles.isEmpty())
    }

    @Test
    fun `tune errors`() {
        assertEquals(LiveTvTuneError.TUNER_UNAVAILABLE, LiveTvTuneError.from(JellyfinException.Http(500)))
        assertEquals(LiveTvTuneError.TUNER_UNAVAILABLE, LiveTvTuneError.from(JellyfinException.Http(409)))
        assertEquals(LiveTvTuneError.TUNER_UNAVAILABLE, LiveTvTuneError.from(JellyfinException.Http(503)))
        assertEquals(LiveTvTuneError.NOT_ALLOWED, LiveTvTuneError.from(JellyfinException.Http(401)))
        assertEquals(LiveTvTuneError.NOT_ALLOWED, LiveTvTuneError.from(JellyfinException.Http(403)))
        assertEquals(LiveTvTuneError.NO_PLAYABLE_STREAM, LiveTvTuneError.from(JellyfinException.Http(404)))
        assertEquals(LiveTvTuneError.NETWORK, LiveTvTuneError.from(IOException("timed out")))
        assertEquals(LiveTvTuneError.NETWORK, LiveTvTuneError.from(JellyfinException.NotConnected()))
        assertTrue("tuners" in LiveTvTuneError.TUNER_UNAVAILABLE.message)
    }
}
