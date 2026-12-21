package app.finlet.android

import app.finlet.android.playback.PlaybackTrouble
import app.finlet.android.playback.TroubleKind
import app.finlet.android.session.NoParentGate
import app.finlet.android.session.SessionStore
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
import app.finlet.core.playback.SleepTimer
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
/** Up Next, hand-offs, Episodes and trouble, on the view model (batch D). */
class PlayerBatchDTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var dispatcher: TestDispatcher

    @Before fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun start(
        fake: FakeJellyfinApi,
        scheduler: TestCoroutineScheduler,
        grownUp: Boolean = true,
        episodes: List<MediaItem>,
    ): Harness {
        val harness = harness(fake, scheduler)
        harness.model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(testUser(if (grownUp) "adult" else "kid", grownUp = grownUp))
        fake.episodesBySeries["series"] = episodes
        episodes.forEach { seedPlayback(fake, it) }
        harness.model.play(episodes.first())
        scheduler.advanceUntilIdle()
        assertEquals(episodes.first().id, harness.model.playing.value?.item?.id)
        return harness
    }

    private val ep1 = episode("e1", "One", season = 1, number = 1)
    private val ep2 = episode("e2", "Two", season = 1, number = 2)
    private val ep3 = episode("e3", "Three", season = 1, number = 3)

    @Test fun nextSkipsVirtualAndBlockedEpisodes() = runTest {
        val virtual = ep2.copy(locationType = "Virtual")
        val blocked = ep3.copy(officialRating = "TV-MA")
        val fine = episode("e4", "Four", season = 2, number = 1)
        val model = start(FakeJellyfinApi(), testScheduler, grownUp = false, episodes = listOf(ep1, virtual, blocked, fine)).model
        assertEquals("e4", model.nextEpisodeAfter(ep1)?.id)
    }

    /** A fresh session per case: the gate remembers a series' rating once it knows it. */
    private suspend fun kidPanel(scheduler: TestCoroutineScheduler, series: MediaItem?): List<String> {
        val fake = FakeJellyfinApi()
        val blocked = ep2.copy(officialRating = "TV-MA")
        val unrated = ep3.copy(officialRating = null)
        val model = start(fake, scheduler, grownUp = false, episodes = listOf(ep1, blocked, unrated)).model
        series?.let { fake.fullItems["series"] = it }
        return model.playerEpisodes(ep1).map { it.id }
    }

    private fun series(rating: String) =
        MediaItem("series", "Peppa Pig", JellyfinItemType.SERIES, officialRating = rating)

    @Test fun episodesPanelShowsAnUnratedEpisodeOfAVisibleSeries() = runTest {
        assertEquals(listOf("e1", "e3"), kidPanel(testScheduler, series("TV-Y")))
    }

    @Test fun episodesPanelHidesAnUnratedEpisodeOfABlockedSeries() = runTest {
        assertEquals(listOf("e1"), kidPanel(testScheduler, series("TV-MA")))
    }

    @Test fun episodesPanelHidesAnUnratedEpisodeWhenTheSeriesCannotBeRead() = runTest {
        assertEquals(listOf("e1"), kidPanel(testScheduler, null))
    }

    @Test fun episodesPanelIsEmptyForAMovie() = runTest {
        val model = start(FakeJellyfinApi(), testScheduler, episodes = listOf(ep1, ep2)).model
        assertTrue(model.playerEpisodes(MediaItem("m", "Film", JellyfinItemType.MOVIE)).isEmpty())
    }

    @Test fun playEpisodeHandsOffAndRefusesABlockedOneBeforeStopping() = runTest {
        val blocked = ep3.copy(officialRating = "TV-MA")
        val model = start(FakeJellyfinApi(), testScheduler, grownUp = false, episodes = listOf(ep1, ep2, blocked)).model

        model.playEpisode(blocked)
        testScheduler.advanceUntilIdle()
        assertEquals("e1", model.playing.value?.item?.id)
        assertNull(model.handingOffTo.value)

        model.playEpisode(ep2)
        testScheduler.advanceUntilIdle()
        assertEquals("e2", model.playing.value?.item?.id)
        assertNull(model.handingOffTo.value)
    }

    @Test fun bedtimeRefusesANextEpisode() = runTest {
        val model = start(FakeJellyfinApi(), testScheduler, episodes = listOf(ep1, ep2)).model
        model.sleepFired()
        model.playEpisode(ep2)
        testScheduler.advanceUntilIdle()
        assertEquals("e1", model.playing.value?.item?.id)
    }

    @Test fun aKidPickIsStillGatedByTheCurfew() = runTest {
        val model = start(FakeJellyfinApi(), testScheduler, grownUp = false, episodes = listOf(ep1, ep2)).model
        model.setKidCurfew("kid", app.finlet.core.parental.CurfewWindow(enabled = true, startMinute = 8 * 60, endMinute = 9 * 60))
        model.localTimeNow = { java.time.LocalTime.of(22, 0) }
        model.elapsedNowMs = { 0L }
        model.playEpisode(ep2)
        testScheduler.advanceUntilIdle()
        assertNull(model.playing.value)
        assertEquals("e2", model.curfewBlocked.value?.id)
        assertNull(model.handingOffTo.value)
    }

    @Test fun aTitleThatWillNotStartShowsTroubleAndRetryStartsIt() = runTest {
        val fake = FakeJellyfinApi()
        val model = start(fake, testScheduler, episodes = listOf(ep1, ep2)).model
        fake.playbackInfoById[ep2.id] = PlaybackInfoResponse(mediaSources = emptyList(), playSessionId = "x")

        model.playEpisode(ep2)
        testScheduler.advanceUntilIdle()
        assertEquals("e1", model.playing.value?.item?.id)
        assertEquals(PlaybackTrouble(TroubleKind.SERVER, ep2), model.playerTrouble.value)
        assertNull(model.handingOffTo.value)
        assertNull("the player says it, not Home", model.error.value)

        seedPlayback(fake, ep2)
        model.clearPlayerTrouble()
        model.retryHandOff(ep2)
        testScheduler.advanceUntilIdle()
        assertEquals("e2", model.playing.value?.item?.id)
        assertNull(model.playerTrouble.value)
    }

    /** Back while the next title resolves leaves, and it must not pop back up. */
    @Test fun leavingDuringAHandOffStaysOut() = runTest {
        val model = start(FakeJellyfinApi(), testScheduler, episodes = listOf(ep1, ep2)).model
        // Up Next sets the hand-off synchronously; its resolve runs later.
        model.beginUpNextFromCreditsSkip()
        testScheduler.runCurrent()
        model.playUpNextNow()
        assertEquals("e2", model.handingOffTo.value?.id)
        model.exitPlayer()
        testScheduler.advanceUntilIdle()
        assertNull(model.playing.value)
    }

    @Test fun offlineUpNextShowsTroubleInsteadOfDyingOnTheLastFrame() = runTest {
        val harness = start(FakeJellyfinApi(), testScheduler, episodes = listOf(ep1, ep2))
        val model = harness.model
        model.beginUpNextFromCreditsSkip()
        testScheduler.runCurrent()
        harness.session.effectiveAddress.value = null
        model.playUpNextNow()
        testScheduler.runCurrent()
        assertEquals(PlaybackTrouble(TroubleKind.NETWORK, ep2), model.playerTrouble.value)
        assertEquals("e1", model.playing.value?.item?.id)
    }

    @Test fun aFailedFreshResolveShowsTroubleAndASuccessClearsIt() = runTest {
        val fake = FakeJellyfinApi()
        val model = start(fake, testScheduler, episodes = listOf(ep1)).model
        fake.playbackInfoById[ep1.id] = PlaybackInfoResponse(mediaSources = emptyList(), playSessionId = "x")
        model.freshResolve(5_000)
        testScheduler.advanceUntilIdle()
        assertEquals(TroubleKind.SERVER, model.playerTrouble.value?.kind)
        assertTrue(model.playerStalled.value)

        seedPlayback(fake, ep1)
        assertTrue(model.networkBecameReachable(resumeFromMs = 7_000))
        testScheduler.advanceUntilIdle()
        assertNull(model.playerTrouble.value)
        assertEquals(7_000L, model.playing.value?.startPositionMs)
    }

    @Test fun aFreshResolveThatLandsAfterLeavingIsDropped() = runTest {
        val model = start(FakeJellyfinApi(), testScheduler, episodes = listOf(ep1)).model
        model.freshResolve(5_000)
        model.exitPlayer()
        testScheduler.advanceUntilIdle()
        assertNull(model.playing.value)
    }

    @Test fun theCountdownDoesNotChainWhileTheAppIsAway() = runTest {
        val model = start(FakeJellyfinApi(), testScheduler, episodes = listOf(ep1, ep2)).model
        model.beginUpNextFromCreditsSkip()
        testScheduler.runCurrent()
        assertNotNull(model.upNext.value)

        model.pauseUpNextCountdown()
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()
        assertEquals("e1", model.playing.value?.item?.id)
        assertNotNull(model.upNext.value)

        model.resumeUpNextCountdown()
        testScheduler.advanceTimeBy(16_000)
        testScheduler.advanceUntilIdle()
        assertEquals("e2", model.playing.value?.item?.id)
    }

    @Test fun theEndOfTheFileUnderAnEarlyUpNextMakesCancelClose() = runTest {
        val model = start(FakeJellyfinApi(), testScheduler, episodes = listOf(ep1, ep2)).model
        model.beginUpNextFromCreditsSkip()
        testScheduler.runCurrent()
        model.playbackEnded()
        assertFalse(model.upNext.value!!.returnsToCredits)
        model.cancelUpNext()
        assertNull(model.playing.value)
    }

    @Test fun theSleepTimerKeepsTheEarlyUpNextAway() = runTest {
        val model = start(FakeJellyfinApi(), testScheduler, episodes = listOf(ep1, ep2)).model
        model.setSleepOption(SleepTimer.Option.AfterThisEpisode)
        assertEquals(SleepTimer.Option.AfterThisEpisode, model.sleepOption)
        model.beginUpNextFromCreditsSkip()
        testScheduler.advanceUntilIdle()
        assertNull(model.upNext.value)
        model.sleepMode.value = SleepTimer.Mode.Timed(endsAt = Instant.now().minusSeconds(1))
        model.beginUpNextFromCreditsSkip()
        testScheduler.advanceUntilIdle()
        assertNull(model.upNext.value)
    }

    @Test fun aRecreatedActivityResumesFromTheLivePosition() = runTest {
        val model = start(FakeJellyfinApi(), testScheduler, episodes = listOf(ep1)).model
        val spec = model.playing.value!!
        model.playerDetached(spec, 42_000)
        assertEquals(42_000L, model.playing.value?.startPositionMs)
        model.exitPlayer()
        model.playerDetached(spec, 50_000)
        assertNull(model.playing.value)
    }

    @Test fun streamHostChangeIsNoticed() = runTest {
        val fake = FakeJellyfinApi()
        val model = start(fake, testScheduler, episodes = listOf(ep1)).model
        fake.baseUrl = "http://server.test".toHttpUrl()
        assertFalse(model.streamHostChanged("http://server.test/Videos/e1/stream"))
        assertTrue(model.streamHostChanged("http://100.64.0.1/Videos/e1/stream"))
        fake.baseUrl = null
        assertTrue(model.streamHostChanged("http://server.test/Videos/e1/stream"))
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
