package app.finlet.android

import app.finlet.android.data.FakeWatchNextChannel
import app.finlet.android.data.WatchNextPublisher
import app.finlet.android.session.NoParentGate
import app.finlet.android.session.SessionStore
import app.finlet.core.connection.AddressType
import app.finlet.core.connection.ServerAddress
import app.finlet.core.connection.ServerDiscovery
import app.finlet.core.connection.ServerRecord
import app.finlet.core.jellyfin.AuthenticationResult
import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.parental.KidRating
import app.finlet.core.persistence.PersistenceStore
import app.finlet.core.playback.SleepTimer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class DeepLinkPhase8Test {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var dispatcher: TestDispatcher

    @Before fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test fun deepLinkWithoutSessionIsStashedAndReplayedAfterEntry() = runTest {
        val fake = FakeJellyfinApi()
        val movie = item("m1", "Paddington", "PG")
        fake.fullItems["m1"] = movie
        val harness = harness(fake, testScheduler)
        val model = harness.model

        model.openDeepLinkNow("finlet://item/m1")
        assertNotNull(model.pendingDeepLink)
        assertNull(model.detail.value)

        harness.enter(user("kid", grownUp = false))
        model.replayPendingDeepLink()
        testScheduler.advanceUntilIdle()

        assertNull(model.pendingDeepLink)
        assertEquals("m1", model.detail.value?.item?.id)
    }

    @Test fun playDeepLinkStartsPlaybackWithDetailBeneathAndResetsSleepTimer() = runTest {
        val fake = FakeJellyfinApi()
        val movie = item("m1", "Movie", "PG")
        fake.fullItems["m1"] = movie
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(user("adult", grownUp = true))
        model.setSleepOption(SleepTimer.Option.Minutes(15))
        assertTrue(model.sleepMode.value is SleepTimer.Mode.Timed)

        model.openDeepLinkNow("finlet://play/m1")
        testScheduler.advanceUntilIdle()

        assertEquals("m1", model.detail.value?.item?.id)
        assertEquals("m1", model.playing.value?.item?.id)
        assertEquals(SleepTimer.Mode.Off, model.sleepMode.value)
    }

    @Test fun deepLinkDuringPickerDefersAndReplaysOnDismiss() = runTest {
        val fake = FakeJellyfinApi()
        val movie = item("m1", "Movie", "PG")
        fake.fullItems["m1"] = movie
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(user("kid", grownUp = false))
        harness.session.showProfilePicker.value = true

        model.openDeepLinkNow("finlet://play/m1")
        assertNotNull(model.pendingDeepLink)
        assertNull(model.playing.value)

        harness.session.showProfilePicker.value = false
        model.replayPendingDeepLink()
        testScheduler.advanceUntilIdle()

        assertEquals("m1", model.playing.value?.item?.id)
        assertNull(model.pendingDeepLink)
    }

    @Test fun deepLinkDuringCurfewStashesAndReplaysAfterDismiss() = runTest {
        val fake = FakeJellyfinApi()
        val movie = item("m1", "Movie", "PG")
        fake.fullItems["m1"] = movie
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("kid", grownUp = false))
        model.curfewBlocked.value = movie

        model.openDeepLinkNow("finlet://item/m1")
        assertNotNull(model.pendingDeepLink)
        assertNull(model.detail.value)

        model.dismissCurfewPanel()
        testScheduler.advanceUntilIdle()
        assertEquals("m1", model.detail.value?.item?.id)
        assertNull(model.pendingDeepLink)
    }

    @Test fun blockedItemNeverOpensForActiveKid() = runTest {
        val fake = FakeJellyfinApi()
        fake.fullItems["r-rated"] = item("r-rated", "Blocked", "R")
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("kid", grownUp = false))
        model.setKidRating("kid", KidRating.TV_Y)

        model.openDeepLinkNow("finlet://item/r-rated")

        assertNull(model.playing.value)
        assertNull(model.detail.value)
        assertTrue(
            "error=${model.error.value}",
            model.error.value?.contains("isn't for you") == true,
        )
        // refreshHome from setKidRating must not open the blocked title later.
        testScheduler.advanceUntilIdle()
        assertNull(model.playing.value)
        assertNull(model.detail.value)
    }

    @Test fun continueDeepLinkPlaysKeepWatching() = runTest {
        val fake = FakeJellyfinApi()
        val movie = item("m1", "Resume me", "PG")
        fake.resumeItems = listOf(movie)
        fake.fullItems["m1"] = movie
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(user("kid", grownUp = false))
        model.refreshHome()
        testScheduler.advanceUntilIdle()

        model.openDeepLinkNow("finlet://continue")
        testScheduler.advanceUntilIdle()

        assertEquals("m1", model.playing.value?.item?.id)
        assertEquals("m1", model.detail.value?.item?.id)
    }

    @Test fun pendingDeepLinkClearedOnSignOut() = runTest {
        val harness = harness(FakeJellyfinApi(), testScheduler)
        harness.model.openDeepLinkNow("finlet://item/m1")
        assertNotNull(harness.model.pendingDeepLink)
        harness.session.signOut()
        assertNull(harness.model.pendingDeepLink)
    }

    @Test fun watchNextPublishesKidSafeSectionsAndSkipsUnchanged() = runTest {
        val fake = FakeJellyfinApi()
        val channel = FakeWatchNextChannel()
        val harness = harness(fake, testScheduler, channel)
        val model = harness.model
        val kid = user("kid", grownUp = false)
        val adult = user("dad", grownUp = true)
        harness.session.users.value = listOf(kid, adult)
        harness.enter(adult)
        model.setKidRating(kid.id, KidRating.TV_Y)

        fake.resumeItems = listOf(
            item("y", "Y show", "TV-Y"),
            item("pg13", "Teen", "PG-13"),
        )
        fake.latestItems = listOf(item("y2", "Y2", "TV-Y"), item("r", "R", "R"))
        model.refreshHome()
        testScheduler.advanceUntilIdle()

        assertEquals(1, channel.publishCount)
        val snap = channel.lastSnapshot!!
        assertEquals(listOf("y"), snap.sections.first { it.title == "Keep Watching" }.items.map { it.id })
        assertEquals(
            "finlet://item/y",
            snap.sections.first().items.first().displayURL,
        )
        assertEquals(
            "finlet://play/y",
            snap.sections.first().items.first().playURL,
        )

        // Unchanged content must not rewrite.
        model.updateWatchNext()
        assertEquals(1, channel.publishCount)
    }

    @Test fun watchNextClearedOnSignOut() = runTest {
        val fake = FakeJellyfinApi()
        val channel = FakeWatchNextChannel()
        val harness = harness(fake, testScheduler, channel)
        harness.enter(user("kid", grownUp = false))
        fake.resumeItems = listOf(item("m1", "Movie", "PG"))
        harness.model.refreshHome()
        testScheduler.advanceUntilIdle()
        assertTrue(channel.publishCount >= 1)

        harness.session.signOut()
        assertTrue(channel.clearCount >= 1)
        assertNull(channel.lastSnapshot)
    }

    @Test fun coldStartItemDeepLinkReplaysAfterConnectionResolves() = runTest {
        val fake = FakeJellyfinApi()
        val kid = user("kid", grownUp = false)
        fake.publicUsers = listOf(kid)
        fake.authResults[kid.name] = AuthenticationResult("kid-token", kid)
        fake.fullItems["m1"] = item("m1", "Paddington", "PG")

        val stateDir = File(temp.newFolder(), "state")
        val vault = FakeSecureStore()
        // First run: connect and enter kid profile so state + token persist to disk.
        val first = harness(fake, testScheduler, persistence = PersistenceStore(stateDir), vault = vault)
        assertTrue(first.session.connect("http://server.test".toHttpUrl()))
        first.session.selectProfile(kid)
        testScheduler.advanceUntilIdle()
        assertEquals(kid.id, first.session.profile.value?.id)

        // Cold start after force-stop: fresh SessionStore + AppViewModel reading disk.
        val cold = coldHarness(fake, testScheduler, persistence = PersistenceStore(stateDir), vault = vault)
        assertEquals(kid.id, cold.session.profile.value?.id)
        assertTrue("expected offline before resolveConnection completes", cold.session.offline)
        cold.model.openDeepLink("finlet://item/m1")
        testScheduler.advanceUntilIdle()

        assertNull(cold.model.pendingDeepLink)
        assertEquals("m1", cold.model.detail.value?.item?.id)
    }

    @Test fun coldStartPlayDeepLinkReplaysAfterConnectionResolves() = runTest {
        val fake = FakeJellyfinApi()
        val kid = user("kid", grownUp = false)
        fake.publicUsers = listOf(kid)
        fake.authResults[kid.name] = AuthenticationResult("kid-token", kid)
        fake.fullItems["m1"] = item("m1", "Paddington", "PG")

        val stateDir = File(temp.newFolder(), "state")
        val vault = FakeSecureStore()
        val first = harness(fake, testScheduler, persistence = PersistenceStore(stateDir), vault = vault)
        assertTrue(first.session.connect("http://server.test".toHttpUrl()))
        first.session.selectProfile(kid)
        testScheduler.advanceUntilIdle()
        assertEquals(kid.id, first.session.profile.value?.id)

        val cold = coldHarness(fake, testScheduler, persistence = PersistenceStore(stateDir), vault = vault)
        assertEquals(kid.id, cold.session.profile.value?.id)
        assertTrue("expected offline before resolveConnection completes", cold.session.offline)
        cold.model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        cold.model.openDeepLink("finlet://play/m1")
        testScheduler.advanceUntilIdle()

        assertNull(cold.model.pendingDeepLink)
        assertEquals("m1", cold.model.detail.value?.item?.id)
        assertEquals("m1", cold.model.playing.value?.item?.id)
    }

    @Test fun coldStartBlockedDeepLinkStillEnforcesKidRatingOnReplay() = runTest {
        val fake = FakeJellyfinApi()
        val kid = user("kid", grownUp = false)
        fake.publicUsers = listOf(kid)
        fake.authResults[kid.name] = AuthenticationResult("kid-token", kid)
        fake.fullItems["r-rated"] = item("r-rated", "Blocked", "R")

        val stateDir = File(temp.newFolder(), "state")
        val vault = FakeSecureStore()
        val first = harness(fake, testScheduler, persistence = PersistenceStore(stateDir), vault = vault)
        assertTrue(first.session.connect("http://server.test".toHttpUrl()))
        first.session.selectProfile(kid)
        testScheduler.advanceUntilIdle()
        assertEquals(kid.id, first.session.profile.value?.id)
        first.model.setKidRating(kid.id, KidRating.TV_Y)
        testScheduler.advanceUntilIdle()

        val cold = coldHarness(fake, testScheduler, persistence = PersistenceStore(stateDir), vault = vault)
        assertEquals(kid.id, cold.session.profile.value?.id)
        assertTrue("expected offline before resolveConnection completes", cold.session.offline)
        cold.model.openDeepLink("finlet://play/r-rated")
        testScheduler.advanceUntilIdle()

        assertNull(cold.model.pendingDeepLink)
        assertNull(cold.model.detail.value)
        assertNull(cold.model.playing.value)
        assertTrue(
            "error=${cold.model.error.value}",
            cold.model.error.value?.contains("isn't for you") == true,
        )
    }

    private fun coldHarness(
        fake: FakeJellyfinApi,
        scheduler: TestCoroutineScheduler,
        channel: FakeWatchNextChannel = FakeWatchNextChannel(),
        persistence: PersistenceStore = PersistenceStore(File(temp.newFolder(), "state")),
        vault: FakeSecureStore = FakeSecureStore(),
    ): Harness {
        val session = SessionStore(
            client = fake,
            vault = vault,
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
            watchNextPublisher = WatchNextPublisher(channel),
        )
        return Harness(session, model, channel)
    }

    private fun harness(
        fake: FakeJellyfinApi,
        scheduler: TestCoroutineScheduler,
        channel: FakeWatchNextChannel = FakeWatchNextChannel(),
        persistence: PersistenceStore = PersistenceStore(File(temp.newFolder(), "state")),
        vault: FakeSecureStore = FakeSecureStore(),
    ): Harness {
        val h = coldHarness(fake, scheduler, channel, persistence, vault)
        scheduler.advanceUntilIdle()
        return h
    }

    private data class Harness(
        val session: SessionStore,
        val model: AppViewModel,
        val channel: FakeWatchNextChannel,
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
            session.showProfilePicker.value = false
            session.showServerSetup.value = false
        }
    }

    private fun user(id: String, grownUp: Boolean): JellyfinUser =
        JellyfinUser(
            id = id,
            name = id.replaceFirstChar { it.uppercase() },
            hasPassword = grownUp,
        )

    private fun item(id: String, name: String, rating: String?): MediaItem =
        MediaItem(
            id = id,
            name = name,
            type = JellyfinItemType.MOVIE,
            officialRating = rating,
        )
}
