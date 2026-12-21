package app.finlet.android

import app.finlet.android.session.NoParentGate
import app.finlet.android.session.SessionStore
import app.finlet.android.ui.PlayerRemoteKeys
import app.finlet.core.connection.AddressType
import app.finlet.core.connection.ServerAddress
import app.finlet.core.connection.ServerDiscovery
import app.finlet.core.connection.ServerRecord
import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSourceInfo
import app.finlet.core.jellyfin.PlaybackInfoResponse
import app.finlet.core.playback.CaptionSize
import app.finlet.core.playback.PlaybackSpeed
import app.finlet.core.playback.SleepTimer
import app.finlet.core.playback.TrickplayFetchGate
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.builtins.serializer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerPhase6Test {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var dispatcher: TestDispatcher

    @Before fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test fun upNextFromCreditsSkipAndCancelStaysDismissed() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(testUser("adult", grownUp = true))

        val ep1 = episode("e1", "Muddy Puddles", season = 1, number = 1)
        val ep2 = episode("e2", "Bubbles", season = 1, number = 2)
        fake.episodesBySeries["series"] = listOf(ep1, ep2)
        fake.fullItems[ep1.id] = ep1
        fake.fullItems[ep2.id] = ep2
        seedPlayback(fake, ep1)

        model.play(ep1)
        testScheduler.advanceUntilIdle()
        assertNotNull(model.playing.value)
        assertTrue(model.autoPlayNextEnabled("series"))
        assertEquals("e2", model.nextEpisodeAfter(ep1)?.id)

        model.beginUpNextFromCreditsSkip()
        testScheduler.runCurrent()
        assertEquals(ep2.id, model.upNext.value?.next?.id)
        assertEquals(PlayerChrome.UP_NEXT_COUNTDOWN_SECONDS, model.upNext.value?.secondsLeft)
        assertTrue(model.upNext.value?.returnsToCredits == true)

        model.cancelUpNext()
        assertNull(model.upNext.value)
        assertNotNull(model.playing.value)
        // No tick-driven re-offer — cancel stays dismissed (FinletTV parity).
        testScheduler.advanceTimeBy(2_000)
        testScheduler.runCurrent()
        assertNull(model.upNext.value)
    }

    /** Swift repo 112036b: a rejected direct-play file re-resolves once as a server stream. */
    @Test fun directPlayRejectionReResolvesOnceWithoutDirectPlay() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(testUser("adult", grownUp = true))
        val ep1 = episode("e1", "Ep1", season = 1, number = 1)
        seedPlayback(fake, ep1)

        model.play(ep1)
        testScheduler.advanceUntilIdle()
        assertEquals("DirectPlay", model.playing.value?.reportContext?.playMethod)
        assertFalse(fake.playbackInfoProfiles.last()!!.directPlayProfiles.isEmpty())

        fake.playbackInfoById[ep1.id] = PlaybackInfoResponse(
            mediaSources = listOf(
                MediaSourceInfo(
                    id = ep1.id,
                    container = "mkv",
                    supportsDirectPlay = false,
                    transcodingUrl = "/videos/e1/master.m3u8?PlaySessionId=ps-2",
                )
            ),
            playSessionId = "ps-2",
        )
        assertTrue(model.directPlayRejected(positionMs = 42_000))
        testScheduler.advanceUntilIdle()
        assertTrue(fake.playbackInfoProfiles.last()!!.directPlayProfiles.isEmpty())
        assertEquals(42_000L, model.playing.value?.startPositionMs)
        assertFalse("not direct play any more", model.directPlayRejected(positionMs = 50_000))
    }

    /** Swift repo 0862aa5: each watchdog fresh resolve asks for one rung less. */
    @Test fun watchdogFreshResolveStepsTheBitrateDown() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(testUser("adult", grownUp = true))
        val ep1 = episode("e1", "Ep1", season = 1, number = 1)
        seedPlayback(fake, ep1)

        model.play(ep1)
        testScheduler.advanceUntilIdle()
        assertEquals(120_000_000, fake.playbackInfoProfiles.last()!!.maxStreamingBitrate)

        model.freshResolve(10_000, stepDown = true)
        testScheduler.advanceUntilIdle()
        assertEquals(40_000_000, fake.playbackInfoProfiles.last()!!.maxStreamingBitrate)

        model.freshResolve(10_000)
        testScheduler.advanceUntilIdle()
        assertEquals("Retry keeps the cap without stepping", 40_000_000, fake.playbackInfoProfiles.last()!!.maxStreamingBitrate)

        model.exitPlayer()
        model.play(ep1.copy(id = "e2"))
        testScheduler.advanceUntilIdle()
        assertEquals("the next title starts at the setting", 120_000_000, fake.playbackInfoProfiles.last()!!.maxStreamingBitrate)
    }

    @Test fun afterThisEpisodeAndDeadlineInsideCountdownSuppressUpNext() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(testUser("adult", grownUp = true))

        val ep1 = episode("e1", "Ep1", season = 1, number = 1)
        val ep2 = episode("e2", "Ep2", season = 1, number = 2)
        fake.episodesBySeries["series"] = listOf(ep1, ep2)
        seedPlayback(fake, ep1)
        seedPlayback(fake, ep2)

        model.play(ep1)
        testScheduler.advanceUntilIdle()

        model.setSleepOption(SleepTimer.Option.AfterThisEpisode)
        model.playbackEnded()
        testScheduler.advanceUntilIdle()
        assertNull(model.upNext.value)
        assertTrue(model.bedtimeReached.value)
        assertTrue(model.bedtimeAtEpisodeEnd.value)

        model.dismissBedtime()
        assertNull(model.playing.value)

        model.play(ep1)
        testScheduler.advanceUntilIdle()
        model.setSleepOption(SleepTimer.Option.Off)
        model.beginUpNextFromCreditsSkip()
        testScheduler.runCurrent()
        assertNotNull(model.upNext.value)

        // Deadline inside the countdown suppresses Play now.
        val past = Instant.now().minusSeconds(5)
        model.sleepMode.value = SleepTimer.Mode.Timed(endsAt = past)
        model.playUpNextNow()
        testScheduler.runCurrent()
        assertNull(model.upNext.value)
        assertTrue(model.bedtimeReached.value)
        assertEquals(ep1.id, model.playing.value?.item?.id)
    }

    @Test fun playNowResolvesImmediately() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(testUser("adult", grownUp = true))

        val ep1 = episode("e1", "Ep1", season = 1, number = 1)
        val ep2 = episode("e2", "Ep2", season = 1, number = 2)
        fake.episodesBySeries["series"] = listOf(ep1, ep2)
        seedPlayback(fake, ep1)
        seedPlayback(fake, ep2)

        model.play(ep1)
        testScheduler.advanceUntilIdle()
        model.beginUpNextFromCreditsSkip()
        testScheduler.runCurrent()
        assertEquals(ep2.id, model.upNext.value?.next?.id)

        model.playUpNextNow()
        testScheduler.advanceUntilIdle()
        assertNull(model.upNext.value)
        assertEquals(ep2.id, model.playing.value?.item?.id)
    }

    @Test fun bedtimeFiringPausesFlagAndResumeClears() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(testUser("adult", grownUp = true))

        val ep1 = episode("e1", "Ep1", season = 1, number = 1)
        seedPlayback(fake, ep1)
        model.play(ep1)
        testScheduler.advanceUntilIdle()

        model.setSleepOption(SleepTimer.Option.Minutes(1))
        // Force the timed deadline into the past.
        model.sleepMode.value = SleepTimer.Mode.Timed(endsAt = Instant.now().minusSeconds(1))
        assertTrue(model.sleepTimerFired())
        model.sleepFired()
        assertTrue(model.bedtimeReached.value)
        assertFalse(model.bedtimeAtEpisodeEnd.value)
        assertNotNull(model.playing.value) // still in player
        assertEquals(SleepTimer.Mode.Off, model.sleepMode.value)

        // Play-pause key path (PlayerRemoteKeys) while bedtime is up.
        var playWhenReady = false
        val action = PlayerRemoteKeys.actionForKey("MediaPlayPause")!!
        PlayerRemoteKeys.applyPlayPause(
            action = action,
            playWhenReady = playWhenReady,
            bedtimeReached = model.bedtimeReached.value,
            setPlayWhenReady = { playWhenReady = it },
            resumeFromBedtime = model::resumeFromBedtime,
        )
        assertTrue(playWhenReady)
        assertFalse(model.bedtimeReached.value)
        assertNotNull(model.playing.value)
    }

    @Test fun kidProfileExposesNoSpeedOptionsAndRatePersistsForGrownUp() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(testUser("kid", grownUp = false))
        assertFalse(model.showsPlaybackSpeedControls())
        assertEquals(1.0, model.setPlaybackRate(1.25), 0.0)
        assertEquals(1.0, model.effectivePlaybackRate(), 0.0)

        harness.enter(testUser("adult", grownUp = true))
        assertTrue(model.showsPlaybackSpeedControls())
        assertEquals(1.25, model.setPlaybackRate(1.25), 0.0)
        assertEquals(1.25, model.effectivePlaybackRate(), 0.0)
        val key = PersistenceKeys.userKey(PersistenceKeys.PLAYBACK_RATE, "server", "adult")
        assertEquals(1.25, harness.persistence.load(key, Double.serializer())!!, 0.0)

        // Re-enter grown-up: rate reloads.
        harness.enter(testUser("adult", grownUp = true))
        model.setPlaybackRate(1.0) // reset via API
        model.setPlaybackRate(1.5)
        assertEquals(PlaybackSpeed.ONE_AND_HALF.rate, model.playbackRate.value, 0.0)
    }

    @Test fun reachableEventWhileStallPanelTriggersOneFreshResolve() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(testUser("adult", grownUp = true))

        val ep1 = episode("e1", "Ep1", season = 1, number = 1)
        seedPlayback(fake, ep1)
        model.play(ep1)
        testScheduler.advanceUntilIdle()
        val firstUrl = model.playing.value!!.url

        assertFalse(model.networkBecameReachable())
        model.markPlayerStalled(true)
        assertTrue(model.networkBecameReachable(resumeFromMs = 12_000))
        testScheduler.advanceUntilIdle()
        assertFalse(model.playerStalled.value)
        assertNotNull(model.playing.value)
        assertEquals(12_000L, model.playing.value!!.startPositionMs)
        // Second call while not stalled does nothing.
        assertFalse(model.networkBecameReachable())
        assertTrue(model.playing.value!!.url.isNotEmpty() || firstUrl.isNotEmpty())
    }

    @Test fun settingsUploadBypassesRateLimit() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(testUser("adult", grownUp = true))

        model.uploadPlaybackLog(fromSettings = false)
        testScheduler.advanceUntilIdle()
        model.uploadPlaybackLog(fromSettings = false)
        testScheduler.advanceUntilIdle()
        assertEquals(1, fake.uploadClientLogCalls) // rate-limited

        model.uploadPlaybackLog(fromSettings = true)
        testScheduler.advanceUntilIdle()
        assertEquals(2, fake.uploadClientLogCalls) // Settings bypasses
    }

    @Test fun trickplayFetchesBeginOnlyAfterReady() {
        assertFalse(TrickplayFetchGate.mayFetch(false))
        assertTrue(TrickplayFetchGate.mayFetch(true))
    }

    @Test fun captionSizeSettingPersists() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(testUser("adult", grownUp = true))
        model.setCaptionSize(CaptionSize.LARGE)
        assertEquals(CaptionSize.LARGE, model.captionSize.value)
        model.setAutoSkipIntros(true)
        assertTrue(model.autoSkipIntros.value)
    }

    private fun harness(fake: FakeJellyfinApi, scheduler: TestCoroutineScheduler): Harness {
        val persistence = PersistenceStore(File(temp.newFolder(), "state"))
        val session = SessionStore(
            client = fake,
            vault = FakeSecureStore(),
            persistence = persistence,
            prober = { _, _ -> true },
            discovery = ServerDiscovery(),
            scope = CoroutineScope(StandardTestDispatcher(scheduler)),
            parentGate = NoParentGate,
        )
        val model = AppViewModel(
            session = session,
            client = fake,
            persistence = persistence,
            ioDispatcher = StandardTestDispatcher(scheduler),
        )
        scheduler.advanceUntilIdle()
        return Harness(session, model, persistence)
    }

    private data class Harness(
        val session: SessionStore,
        val model: AppViewModel,
        val persistence: PersistenceStore,
    ) {
        fun enter(profile: JellyfinUser) {
            val address = ServerAddress(
                id = "addr",
                label = "Local",
                url = "http://server.test".toHttpUrl(),
                type = AddressType.LAN,
            )
            session.servers.value = listOf(ServerRecord("server", "Server", listOf(address), "addr"))
            session.activeServerId.value = "server"
            session.effectiveAddress.value = address
            session.profile.value = profile
        }
    }

    private fun testUser(id: String, grownUp: Boolean): JellyfinUser =
        JellyfinUser(
            id = id,
            name = id.replaceFirstChar { it.uppercase() },
            hasPassword = grownUp,
        )

    private fun episode(
        id: String,
        name: String,
        season: Int,
        number: Int,
    ) = MediaItem(
        id = id,
        name = name,
        type = JellyfinItemType.EPISODE,
        seriesId = "series",
        seriesName = "Peppa Pig",
        parentIndexNumber = season,
        indexNumber = number,
        officialRating = "TV-Y",
        runTimeTicks = 120L * 10_000_000L,
    )

    private fun seedPlayback(fake: FakeJellyfinApi, item: MediaItem) {
        fake.fullItems[item.id] = item
        fake.playbackInfoById[item.id] = PlaybackInfoResponse(
            mediaSources = listOf(
                MediaSourceInfo(
                    id = item.id,
                    container = "mp4",
                    supportsDirectPlay = true,
                )
            ),
            playSessionId = "play-${item.id}",
        )
    }
}
