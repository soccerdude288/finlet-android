package app.finlet.android

import app.finlet.android.session.NoParentGate
import app.finlet.android.session.ParentGate
import app.finlet.android.session.SessionStore
import app.finlet.android.session.TestParentGate
import app.finlet.android.ui.SettingsGate
import app.finlet.android.ui.ShellTab
import app.finlet.core.connection.AddressType
import app.finlet.core.connection.ServerAddress
import app.finlet.core.connection.ServerDiscovery
import app.finlet.core.connection.ServerRecord
import app.finlet.core.jellyfin.AuthenticationResult
import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSourceInfo
import app.finlet.core.jellyfin.PlaybackInfoResponse
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import app.finlet.core.prefs.AutoplayNextChoice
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
class SettingsPhase7Test {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var dispatcher: TestDispatcher

    @Before fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test fun shouldRelockLeavesSettingsOnly() {
        assertTrue(SettingsGate.shouldRelock(ShellTab.HOME, unlocked = true))
        assertTrue(SettingsGate.shouldRelock(ShellTab.BROWSE, unlocked = true))
        assertTrue(SettingsGate.shouldRelock(ShellTab.SEARCH, unlocked = true))
        assertFalse(SettingsGate.shouldRelock(ShellTab.SETTINGS, unlocked = true))
        for (tab in ShellTab.entries) {
            assertFalse(SettingsGate.shouldRelock(tab, unlocked = false))
        }
    }

    @Test fun settingsGateWindowExpires() = runTest {
        var now = 1_000L
        val store = sessionStore(FakeJellyfinApi(), TestParentGate(), testScheduler)
        store.nowMillis = { now }
        assertFalse(store.settingsUnlocked)
        assertTrue(store.unlockSettings(correct = true))
        assertTrue(store.settingsUnlocked)
        store.keepGateAlive()
        assertTrue(store.settingsUnlocked)
        now += 5 * 60 * 1000L + 1
        assertFalse(store.settingsUnlocked)
        assertFalse(store.settingsAccessGranted)
    }

    @Test fun grownUpNeverNeedsSettingsGate() = runTest {
        val adult = user("adult", grownUp = true)
        val store = sessionStore(FakeJellyfinApi(), TestParentGate(), testScheduler)
        store.profile.value = adult
        assertTrue(store.settingsAccessGranted)
        assertFalse(store.settingsUnlocked)
    }

    @Test fun selectConnectionProbesAndActivates() = runTest {
        val local = ServerAddress("lan", "Local", "http://lan.test".toHttpUrl(), AddressType.LAN)
        val remote = ServerAddress("wan", "Remote", "http://wan.test".toHttpUrl(), AddressType.REMOTE)
        val probed = mutableListOf<String>()
        val store = SessionStore(
            client = FakeJellyfinApi(),
            vault = FakeSecureStore(),
            persistence = PersistenceStore(File(temp.newFolder(), "state")),
            prober = { url, _ ->
                probed += url.host
                true
            },
            discovery = ServerDiscovery(),
            scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
            parentGate = TestParentGate(),
        ).also {
            it.servers.value = listOf(
                ServerRecord("server", "Server", listOf(local, remote), local.id),
            )
            it.activeServerId.value = "server"
            it.effectiveAddress.value = local
        }

        store.selectConnection(remote.id)
        testScheduler.advanceUntilIdle()

        assertEquals(remote.id, store.activeServer?.activeAddressId)
        assertEquals(remote.id, store.effectiveAddress.value?.id)
        assertTrue(probed.contains("wan.test"))
    }

    @Test fun profileAutoplayOverridesGlobalAndKidNeedsProof() = runTest {
        val fake = FakeJellyfinApi()
        val gate = TestParentGate().apply { setPin("server", "1234") }
        val harness = harness(fake, testScheduler, gate)
        val kid = user("kid", grownUp = false)
        harness.enter(kid)

        harness.model.setAutoNextGlobal(true)
        assertTrue(harness.model.autoPlayNextEnabled("series"))
        harness.model.setProfileAutoplayNext(false)
        assertFalse(harness.model.autoPlayNextEnabled("series"))
        assertEquals(AutoplayNextChoice.OFF, harness.model.autoplayNextChoice())

        var clock = 1_000_000L
        harness.session.nowMillis = { clock }

        var changed = false
        harness.session.requestParentProof("change autoplay") { changed = true }
        assertFalse(changed)
        assertNotNull(harness.session.parentProofRequest.value)
        harness.session.completeParentProof()
        assertTrue(changed)

        // Expire the parent-proof window so a later request re-gates.
        clock += 10 * 60 * 1000L
        harness.session.lockSettings()
        harness.session.profile.value = user("adult", grownUp = true)
        changed = false
        harness.session.requestParentProof("change autoplay") { changed = true }
        assertFalse(changed)
        assertNotNull(harness.session.parentProofRequest.value)
    }

    @Test fun autoplayOffSuppressesUpNextPanel() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(user("kid", grownUp = false))
        model.setAutoNextGlobal(false)

        val ep1 = episode("e1", "Muddy", 1, 1)
        val ep2 = episode("e2", "Bubbles", 1, 2)
        fake.episodesBySeries["series"] = listOf(ep1, ep2)
        fake.fullItems[ep1.id] = ep1
        fake.fullItems[ep2.id] = ep2
        seedPlayback(fake, ep1)

        model.play(ep1)
        testScheduler.advanceUntilIdle()
        assertFalse(model.autoPlayNextEnabled("series"))
        model.playbackEnded()
        testScheduler.advanceUntilIdle()
        assertNull(model.upNext.value)
    }

    @Test fun subtitleDefaultEnglishAppliesOnNewPlay() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        harness.model.deviceProfileFactory = { DeviceProfile.finlet(maxStreamingBitrate = it) }
        harness.enter(user("adult", grownUp = true))
        harness.model.setSubtitleLanguageDefault("eng")

        val movie = MediaItem(
            id = "m1",
            name = "Movie",
            type = JellyfinItemType.MOVIE,
            officialRating = "PG",
            runTimeTicks = 100L * 10_000_000L,
        )
        fake.fullItems[movie.id] = movie
        fake.playbackInfoById[movie.id] = PlaybackInfoResponse(
            mediaSources = listOf(
                MediaSourceInfo(
                    id = "src",
                    container = "mp4",
                    supportsDirectPlay = true,
                    mediaStreams = listOf(
                        MediaSourceInfo.MediaStream(
                            type = "Audio",
                            index = 0,
                            language = "eng",
                            isDefault = true,
                        ),
                        MediaSourceInfo.MediaStream(
                            type = "Subtitle",
                            index = 1,
                            language = "eng",
                            displayTitle = "English",
                        ),
                        MediaSourceInfo.MediaStream(
                            type = "Subtitle",
                            index = 2,
                            language = "spa",
                            displayTitle = "Spanish",
                        ),
                    ),
                ),
            ),
            playSessionId = "play-m1",
        )

        harness.model.play(movie)
        testScheduler.advanceUntilIdle()
        val playing = harness.model.playing.value
        assertNotNull(playing)
        assertTrue(playing!!.subtitlesOn)
        val selected = playing.subtitleOptions.firstOrNull { it.selected }
        assertNotNull(selected)
        assertEquals("eng", selected!!.languageCode)
    }

    @Test fun staySignedInOffReprovesGrownUpOnRestoreWhenOnline() = runTest {
        val persistence = PersistenceStore(File(temp.newFolder(), "state"))
        val vault = FakeSecureStore()
        val adult = user("adult", grownUp = true)
        val fake = FakeJellyfinApi().apply {
            authResults[adult.name] = AuthenticationResult("adult-tok", adult)
            publicUsers = listOf(adult)
        }
        val seed = SessionStore(
            client = fake,
            vault = vault,
            persistence = persistence,
            prober = { _, _ -> true },
            discovery = ServerDiscovery(),
            scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
            parentGate = TestParentGate(), // no PIN
        )
        assertTrue(seed.connect("http://server.test".toHttpUrl()))
        testScheduler.advanceUntilIdle()
        seed.signIn(adult.name, "pw")
        seed.dismissPinSetup()
        seed.setRememberGrownUps(false)
        assertEquals(adult.id, seed.profile.value?.id)
        assertNotNull(vault.token("server", adult.id))

        // Cold start: same disk + vault, fresh store (effectiveAddress null).
        val store = SessionStore(
            client = FakeJellyfinApi(),
            vault = vault,
            persistence = persistence,
            prober = { _, _ -> true },
            discovery = ServerDiscovery(),
            scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
            parentGate = TestParentGate(),
        )
        store.restore()
        assertNull(store.profile.value)
        assertNull(store.pendingAuthUser.value) // deferred until probe
        store.resolveConnection()
        testScheduler.advanceUntilIdle()
        assertNull(store.profile.value)
        assertEquals(adult.id, store.pendingAuthUser.value?.id)
        assertTrue(store.showProfilePicker.value)
    }

    @Test fun staySignedInOffDeletesGrownUpTokenOnSwitch() = runTest {
        val vault = FakeSecureStore()
        val adult = user("adult", grownUp = true)
        val kid = user("kid", grownUp = false)
        val fake = FakeJellyfinApi().apply {
            authResults[kid.name] = AuthenticationResult("kid-tok", kid)
        }
        val store = sessionStore(fake, TestParentGate(), testScheduler, vault)
        vault.setToken("adult-tok", "server", adult.id)
        store.profile.value = adult
        store.setRememberGrownUps(false)

        store.switchProfile()
        assertNull(vault.token("server", adult.id))

        // With Stay Signed In on, the token survives.
        vault.setToken("adult-tok", "server", adult.id)
        store.profile.value = adult
        store.setRememberGrownUps(true)
        store.switchProfile()
        assertEquals("adult-tok", vault.token("server", adult.id))
    }

    @Test fun switchProfileLocksSettingsGate() = runTest {
        val store = sessionStore(FakeJellyfinApi(), TestParentGate(), testScheduler)
        store.profile.value = user("kid", grownUp = false)
        assertTrue(store.unlockSettings(correct = true))
        assertTrue(store.settingsUnlocked)
        store.switchProfile()
        assertFalse(store.settingsUnlocked)
        assertTrue(store.showProfilePicker.value)
    }

    @Test fun lockKidsModeShowsOnlyKidTilesUntilProved() = runTest {
        val adult = user("adult", grownUp = true)
        val kid = user("kid", grownUp = false)
        val store = sessionStore(FakeJellyfinApi(), TestParentGate(), testScheduler)
        store.users.value = listOf(adult, kid)
        store.setLockKidsMode(true)
        assertEquals(listOf(kid), store.pickerUsers())
        store.unlockSettings(correct = true)
        assertEquals(listOf(adult, kid), store.pickerUsers())
    }

    @Test fun lockKidsModeDoesNotRequireProofButStaySignedInDoes() = runTest {
        val gate = TestParentGate().apply { setPin("server", "1234") }
        val store = sessionStore(FakeJellyfinApi(), gate, testScheduler)
        store.profile.value = user("adult", grownUp = true)

        // Lock Kids Mode is a direct write.
        store.setLockKidsMode(true)
        assertTrue(store.lockKidsMode.value)

        var remembered = false
        store.requestParentProof("change sign-in memory") {
            store.setRememberGrownUps(true)
            remembered = true
        }
        assertFalse(remembered)
        assertNotNull(store.parentProofRequest.value)
        store.completeParentProof()
        assertTrue(remembered)
        assertTrue(store.rememberGrownUps.value)
    }

    @Test fun signOutClearsServerKeysKeepsUserTiles() = runTest {
        val vault = FakeSecureStore()
        val persistence = PersistenceStore(File(temp.newFolder(), "state"))
        val adult = user("adult", grownUp = true)
        val kid = user("kid", grownUp = false)
        val store = sessionStore(FakeJellyfinApi(), TestParentGate(), testScheduler, vault, persistence)
        vault.setToken("a", "server", adult.id)
        vault.setToken("k", "server", kid.id)
        vault.setToken("other", "other-server", adult.id)
        store.users.value = listOf(adult, kid)
        persistence.save("viewingLedger.server|kid", String.serializer(), "{}")
        persistence.save("viewingLedger.other-server|kid", String.serializer(), "{}")
        persistence.save(
            PersistenceKeys.userKey(PersistenceKeys.CACHED_HOME_ROWS, "server", kid.id),
            String.serializer(),
            "[]",
        )
        persistence.save(
            PersistenceKeys.userKey(PersistenceKeys.CACHED_HOME_ROWS, "other-server", kid.id),
            String.serializer(),
            "[]",
        )

        store.signOut()

        assertNull(vault.token("server", adult.id))
        assertNull(vault.token("server", kid.id))
        assertEquals("other", vault.token("other-server", adult.id))
        assertFalse(persistence.exists("viewingLedger.server|kid"))
        assertTrue(persistence.exists("viewingLedger.other-server|kid"))
        assertFalse(
            persistence.exists(
                PersistenceKeys.userKey(PersistenceKeys.CACHED_HOME_ROWS, "server", kid.id),
            ),
        )
        assertTrue(
            persistence.exists(
                PersistenceKeys.userKey(PersistenceKeys.CACHED_HOME_ROWS, "other-server", kid.id),
            ),
        )
        assertEquals(listOf(adult, kid), store.users.value)
        assertTrue(store.showProfilePicker.value)
    }

    private fun harness(
        fake: FakeJellyfinApi,
        scheduler: TestCoroutineScheduler,
        gate: ParentGate = NoParentGate,
    ): Harness {
        val address = ServerAddress("addr", "Local", "http://server.test".toHttpUrl(), AddressType.LAN)
        val persistence = PersistenceStore(File(temp.newFolder(), "state"))
        val session = SessionStore(
            client = fake,
            vault = FakeSecureStore(),
            persistence = persistence,
            prober = { _, _ -> true },
            discovery = ServerDiscovery(),
            scope = CoroutineScope(StandardTestDispatcher(scheduler)),
            parentGate = gate,
        ).also {
            it.servers.value = listOf(ServerRecord("server", "Server", listOf(address), "addr"))
            it.activeServerId.value = "server"
            it.effectiveAddress.value = address
        }
        val model = AppViewModel(
            session = session,
            client = fake,
            persistence = persistence,
            ioDispatcher = StandardTestDispatcher(scheduler),
        )
        scheduler.advanceUntilIdle()
        return Harness(session, model, fake)
    }

    private fun sessionStore(
        fake: FakeJellyfinApi,
        gate: ParentGate,
        scheduler: TestCoroutineScheduler,
        vault: FakeSecureStore = FakeSecureStore(),
        persistence: PersistenceStore = PersistenceStore(File(temp.newFolder(), "state")),
    ): SessionStore {
        val address = ServerAddress("addr", "Local", "http://server.test".toHttpUrl(), AddressType.LAN)
        return SessionStore(
            client = fake,
            vault = vault,
            persistence = persistence,
            prober = { _, _ -> true },
            discovery = ServerDiscovery(),
            scope = CoroutineScope(StandardTestDispatcher(scheduler)),
            parentGate = gate,
        ).also {
            it.servers.value = listOf(ServerRecord("server", "Server", listOf(address), "addr"))
            it.activeServerId.value = "server"
            it.effectiveAddress.value = address
            it.showProfilePicker.value = true
        }
    }

    private data class Harness(
        val session: SessionStore,
        val model: AppViewModel,
        val fake: FakeJellyfinApi,
    ) {
        fun enter(user: JellyfinUser) {
            val address = ServerAddress(
                "addr", "Local", "http://server.test".toHttpUrl(), AddressType.LAN,
            )
            session.servers.value = listOf(
                ServerRecord("server", "Server", listOf(address), "addr"),
            )
            session.activeServerId.value = "server"
            session.effectiveAddress.value = address
            session.showServerSetup.value = false
            session.profile.value = user
            fake.accessToken = "tok"
            fake.userId = user.id
        }
    }

    private fun user(id: String, grownUp: Boolean) =
        JellyfinUser(id = id, name = id.replaceFirstChar { it.uppercase() }, hasPassword = grownUp)

    private fun episode(id: String, name: String, season: Int, number: Int) = MediaItem(
        id = id,
        name = name,
        type = JellyfinItemType.EPISODE,
        seriesId = "series",
        parentIndexNumber = season,
        indexNumber = number,
    )

    private fun seedPlayback(fake: FakeJellyfinApi, item: MediaItem) {
        fake.playbackInfoById[item.id] = PlaybackInfoResponse(
            mediaSources = listOf(
                MediaSourceInfo(id = item.id, container = "mp4", supportsDirectPlay = true),
            ),
            playSessionId = "play-${item.id}",
        )
        fake.fullItems[item.id] = item
    }
}
