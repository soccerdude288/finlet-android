package app.finlet.android.session

import app.finlet.android.FakeJellyfinApi
import app.finlet.android.FakeSecureStore
import app.finlet.android.HomeRow
import app.finlet.android.TestHarness
import app.finlet.android.seedSession
import app.finlet.core.jellyfin.AuthenticationResult
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.persistence.PersistenceStore
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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

/** b208865: who is a kid, the family list, and a kid who gained a password. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionStoreFamilyTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val cap = JellyfinUser.Policy(isAdministrator = false, maxParentalRating = 13)
    private val nina = JellyfinUser("g1", "nina", hasPassword = true, policy = cap)
    private val maya = JellyfinUser("k1", "Maya", hasPassword = true, policy = cap)
    private val dad = JellyfinUser("d1", "Dad", hasPassword = true, policy = JellyfinUser.Policy(isAdministrator = true))

    private fun TestScope.harness(api: FakeJellyfinApi, vault: FakeSecureStore = FakeSecureStore()) =
        TestHarness(api, testScheduler, temp.newFolder(), vault = vault).also { it.goOnline() }

    // Silent entry

    @Test fun aCappedKidEntersWithoutAPasswordThoughTheServerSaysHasPassword() = runTest {
        val api = FakeJellyfinApi().apply { authResults["nina"] = AuthenticationResult("t", nina) }
        val h = harness(api)
        h.session.selectProfile(nina)
        assertEquals("nina" to "", api.lastAuth)
        assertEquals(nina, h.session.profile.value)
        assertFalse("a kid is never offered the parent PIN", h.session.showPinSetup.value)
        assertFalse(h.session.settingsAccessGranted)
    }

    @Test fun aKidRefusedWith401IsAskedForThePasswordAndToldWhy() = runTest {
        for (status in listOf(401, 403)) {
            val api = FakeJellyfinApi().apply { authFailure = JellyfinException.Http(status) }
            val vault = FakeSecureStore().apply { setToken("stored", "server", nina.id) }
            val h = harness(api, vault)
            h.session.selectProfile(nina)
            assertNull("not let in on a saved sign-in", h.session.profile.value)
            assertEquals(nina, h.session.pendingAuthUser.value)
            assertEquals("nina's account has a password now. Type it to continue.", h.session.authError.value)

            // A wrong typed password is just wrong.
            h.session.submitPassword("nope")
            assertEquals("Couldn't sign in. Try again.", h.session.authError.value)
        }
    }

    @Test fun aKidWithNoServerStillEntersOnTheStoredToken() = runTest {
        for (failure in listOf<Exception>(IOException("down"), JellyfinException.Http(500))) {
            val api = FakeJellyfinApi().apply { authFailure = failure }
            val vault = FakeSecureStore().apply { setToken("stored", "server", nina.id) }
            val h = harness(api, vault)
            h.session.selectProfile(nina)
            assertEquals(nina, h.session.profile.value)
        }
    }

    @Test fun offlineAKidSwitchingToAGrownUpNeedsTheMathGate() = runTest {
        val vault = FakeSecureStore().apply { setToken("stored", "server", dad.id) }
        val h = harness(FakeJellyfinApi(), vault)
        h.session.effectiveAddress.value = null
        h.session.profile.value = nina
        h.session.selectProfile(dad)
        assertEquals(dad, h.session.pendingKidGateUser.value)
        assertEquals(nina, h.session.profile.value)

        // No active profile (cold launch on a plane): direct.
        h.session.pendingKidGateUser.value = null
        h.session.profile.value = null
        h.session.selectProfile(dad)
        assertEquals(dad, h.session.profile.value)
    }

    // The family list

    @Test fun aServerThatHidesEveryoneKeepsTheCache() = runTest {
        val h = harness(FakeJellyfinApi())
        h.session.users.value = listOf(nina)
        h.session.refreshUsers()
        assertEquals(listOf(nina), h.session.users.value)
    }

    @Test fun aHiddenAccountIsToldFromADeletedOneByItsOwnToken() = runTest {
        val api = FakeJellyfinApi().apply {
            publicUsers = listOf(maya)
            usersByToken["tok-g"] = Result.success(nina)
            usersByToken["tok-gone"] = Result.failure(JellyfinException.Http(401))
            usersByToken["tok-flaky"] = Result.failure(IOException("timeout"))
        }
        val gone = JellyfinUser("x1", "Gone")
        val flaky = JellyfinUser("x2", "Flaky")
        val neverEntered = JellyfinUser("x3", "Stale")
        val vault = FakeSecureStore().apply {
            setToken("tok-g", "server", nina.id)
            setToken("tok-gone", "server", gone.id)
            setToken("tok-flaky", "server", flaky.id)
        }
        val h = harness(api, vault)
        h.session.users.value = listOf(nina.copy(policy = null), gone, flaky, neverEntered)
        h.session.refreshUsers()
        assertEquals(listOf(maya, nina, flaky), h.session.users.value)
        assertNull("a departed account's token goes too", vault.token("server", gone.id))
        assertNotNull(vault.token("server", flaky.id))
    }

    @Test fun aSessionThatCanListEveryoneIsTheAuthority() = runTest {
        val api = FakeJellyfinApi().apply {
            publicUsers = listOf(maya)
            allUsers = listOf(maya, dad)
        }
        val vault = FakeSecureStore().apply { setToken("tok-g", "server", nina.id) }
        val h = harness(api, vault)
        h.session.profile.value = dad
        h.session.users.value = listOf(nina, dad)
        h.session.refreshUsers()
        assertEquals(listOf(maya, dad), h.session.users.value)
        assertNull(vault.token("server", nina.id))
    }

    @Test fun aFailedListKeepsTheCache() = runTest {
        val api = FakeJellyfinApi().apply { publicUsersFailure = IOException("down") }
        val h = harness(api)
        h.session.users.value = listOf(nina)
        h.session.refreshUsers()
        assertEquals(listOf(nina), h.session.users.value)
    }

    @Test fun aGrownUpWhoseTokenThisDeviceDroppedStaysOnThePicker() = runTest {
        val api = FakeJellyfinApi().apply { publicUsers = listOf(maya) }
        val vault = FakeSecureStore().apply { setToken("tok-d", "server", dad.id) }
        val h = harness(api, vault)
        h.session.users.value = listOf(maya, dad)
        h.session.profile.value = dad
        h.session.switchProfile()
        h.session.profile.value = null
        assertNull(vault.token("server", dad.id))
        h.session.refreshUsers()
        assertEquals(listOf(maya, dad), h.session.users.value)
    }

    @Test fun aRecordWithoutAPolicyNeverTurnsACappedKidIntoAGrownUp() = runTest {
        val api = FakeJellyfinApi().apply { publicUsers = listOf(nina.copy(policy = null)) }
        val h = harness(api)
        h.session.users.value = listOf(nina)
        h.session.refreshUsers()
        assertFalse(h.session.users.value.single().isGrownUp)
    }

    @Test fun theListResyncsAfterTenMinutesAway() = runTest {
        val api = FakeJellyfinApi().apply { publicUsers = listOf(maya) }
        val h = harness(api)
        h.session.nowMillis = { 1_000L }
        h.session.refreshUsers()
        api.publicUsers = listOf(maya, nina)

        h.session.noteForegrounded(now = 1_000L + 10 * 60_000L)
        h.settle()
        assertEquals("ten minutes exactly: not yet", listOf(maya), h.session.users.value)
        h.session.noteForegrounded(now = 1_001L + 10 * 60_000L)
        h.settle()
        assertEquals(listOf(maya, nina), h.session.users.value)
    }

    // Profiles cached by an earlier version

    @Test fun aKidStoredAsAGrownUpIsAKidOnRestore() = runTest {
        // Exactly what the old build saved for nina: HasPassword true, cap 13.
        val dir = temp.newFolder()
        seedSession(PersistenceStore(dir), nina)
        val vault = FakeSecureStore().apply { setToken("t", "server", nina.id) }
        val h = TestHarness(FakeJellyfinApi().apply { currentUser = nina }, testScheduler, dir, vault = vault)
        assertEquals(nina.id, h.session.profile.value?.id)
        assertFalse(h.session.profile.value!!.isGrownUp)
        assertFalse(h.session.settingsAccessGranted)
    }

    @Test fun aRestoredProfileTheServerHasCappedSinceLosesGrownUpRights() = runTest {
        // Cached before the cap was set on the server, with Stay Signed In on.
        val uncapped = nina.copy(policy = JellyfinUser.Policy(isAdministrator = false))
        assertTrue(uncapped.isGrownUp)
        val dir = temp.newFolder()
        seedSession(PersistenceStore(dir), uncapped, rememberGrownUps = true)
        val vault = FakeSecureStore().apply { setToken("t", "server", nina.id) }
        val api = FakeJellyfinApi().apply {
            currentUser = nina
            latestItems = listOf(TestHarness.movie("pg13", "PG-13"), TestHarness.movie("g", "G"))
        }
        val h = TestHarness(api, testScheduler, dir, vault = vault)
        assertEquals(nina, h.session.profile.value)
        assertEquals(listOf("g"), h.model.rows.value.flatMap { it.items }.map { it.id })
    }

    @Test fun losingGrownUpRightsMidSessionClosesWhatTheyOpened() = runTest {
        val uncapped = nina.copy(policy = JellyfinUser.Policy(isAdministrator = false))
        val api = FakeJellyfinApi().apply { currentUser = nina }
        val vault = FakeSecureStore().apply { setToken("t", "server", nina.id) }
        val h = harness(api, vault)
        h.model.rows.value = listOf(HomeRow("New", listOf(TestHarness.movie("pg13", "PG-13"))))
        h.session.selectProfileWithStoredToken(uncapped)
        h.settle()
        assertEquals(nina, h.session.profile.value)
        assertFalse("no PIN to set", h.session.showPinSetup.value)
        assertFalse(h.session.settingsAccessGranted)
        assertTrue(h.model.rows.value.isEmpty())
    }
}
