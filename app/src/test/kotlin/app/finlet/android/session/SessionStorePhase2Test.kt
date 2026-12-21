package app.finlet.android.session

import app.finlet.android.FakeJellyfinApi
import app.finlet.android.FakeSecureStore
import app.finlet.core.connection.AddressType
import app.finlet.core.connection.ServerAddress
import app.finlet.core.connection.ServerDiscovery
import app.finlet.core.connection.ServerRecord
import app.finlet.core.jellyfin.AuthenticationResult
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.QuickConnectResult
import app.finlet.core.persistence.PersistenceStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SessionStorePhase2Test {
    @get:Rule val temp = TemporaryFolder()

    @Test fun quickConnectInitiateWaitingThenAuthenticatedEntersSession() = runTest {
        val fake = FakeJellyfinApi().apply {
            quickConnectEnabled = true
            quickConnectAttempt = QuickConnectResult("secret", "2468")
            quickConnectStates += Result.success(QuickConnectResult("secret", "2468", authenticated = true))
            quickConnectAuthResult = AuthenticationResult("token", user("adult", grownUp = true))
        }
        val store = store(fake, TestParentGate(), testScheduler)
        store.quickConnectPollMillis = 1

        store.refreshQuickConnectAvailability()
        assertEquals(true, store.quickConnectAvailable.value)
        store.beginQuickConnect()
        testScheduler.advanceUntilIdle()

        assertEquals("adult", store.profile.value?.id)
        assertEquals(QuickConnectPhase.Idle, store.quickConnectPhase.value)
        assertFalse(store.showProfilePicker.value)
    }

    @Test fun quickConnect404FailsWithExpiredMessage() = runTest {
        val fake = FakeJellyfinApi().apply {
            quickConnectAttempt = QuickConnectResult("secret", "2468")
            quickConnectStates += Result.failure(JellyfinException.Http(404))
        }
        val store = store(fake, TestParentGate(), testScheduler)
        store.quickConnectPollMillis = 1

        store.beginQuickConnect()
        testScheduler.advanceUntilIdle()

        val failed = store.quickConnectPhase.value as QuickConnectPhase.Failed
        assertTrue(failed.message.contains("expired"))
    }

    @Test fun quickConnectCancelStopsPollingJob() = runTest {
        val fake = FakeJellyfinApi()
        val store = store(fake, TestParentGate(), testScheduler)
        store.quickConnectPollMillis = 1

        store.beginQuickConnect()
        testScheduler.advanceTimeBy(1)
        store.cancelQuickConnect()
        testScheduler.advanceTimeBy(10)

        assertEquals(QuickConnectPhase.Idle, store.quickConnectPhase.value)
        assertEquals(0, fake.quickConnectStateCalls)
    }

    @Test fun pinSetupOfferCanBeDeclinedAndSetupClearsDecline() = runTest {
        val gate = TestParentGate()
        val adult = user("adult", grownUp = true)
        val fake = FakeJellyfinApi().apply {
            authResults[adult.name] = AuthenticationResult("token", adult)
        }
        val store = store(fake, gate, testScheduler)

        store.signIn(adult.name, "pw")
        assertTrue(store.showPinSetup.value)
        store.dismissPinSetup()
        assertTrue(gate.pinSetupDeclined("server"))
        store.signOut()
        store.signIn(adult.name, "pw")
        assertFalse(store.showPinSetup.value)

        store.beginPinSetup()
        assertTrue(store.completePinSetup("1234"))
        assertFalse(gate.pinSetupDeclined("server"))
        assertTrue(gate.pinIsSet("server"))
    }

    @Test fun forgotPinKeepsOldPinUntilPasswordSuccess() = runTest {
        val gate = TestParentGate().apply { setPin("server", "1234") }
        val adult = user("adult", grownUp = true)
        val fake = FakeJellyfinApi()
        val store = store(fake, gate, testScheduler)
        store.selectProfile(adult)

        store.forgotParentPin()
        assertSame(adult, store.pendingAuthUser.value)
        assertTrue(gate.pinIsSet("server"))
        store.submitPassword("wrong")
        assertTrue(gate.pinIsSet("server"))

        fake.authResults[adult.name] = AuthenticationResult("token", adult)
        store.submitPassword("right")
        assertFalse(gate.pinIsSet("server"))
        assertTrue(store.showPinSetup.value)
    }

    @Test fun forgotPinCancelThenKidDoesNotClearParentPin() = runTest {
        val gate = TestParentGate().apply { setPin("server", "1234") }
        val adult = user("adult", grownUp = true)
        val kid = user("kid", grownUp = false)
        val fake = FakeJellyfinApi().apply {
            authResults[kid.name] = AuthenticationResult("kid-token", kid)
        }
        val store = store(fake, gate, testScheduler)
        store.selectProfile(adult)
        store.forgotParentPin()

        store.cancelPasswordGate()
        store.selectProfile(kid)
        testScheduler.advanceUntilIdle()

        assertTrue(gate.pinIsSet("server"))
        assertEquals(kid.id, store.profile.value?.id)
    }

    @Test fun lockedKidUsesMathGateEvenWhenPinExists() = runTest {
        val gate = TestParentGate().apply { setPin("server", "1234") }
        val kid = user("kid", grownUp = false)
        val store = store(FakeJellyfinApi(), gate, testScheduler)
        store.setProfileLocked(kid.id, true)

        store.selectProfile(kid)

        assertSame(kid, store.pendingKidGateUser.value)
        assertNull(store.pendingPinUser.value)
    }

    @Test fun lockedKidUsesMathGateEvenWithoutPin() = runTest {
        val kid = user("kid", grownUp = false)
        val store = store(FakeJellyfinApi(), TestParentGate(), testScheduler)
        store.setProfileLocked(kid.id, true)

        store.selectProfile(kid)

        assertSame(kid, store.pendingKidGateUser.value)
        assertNull(store.pendingPinUser.value)
        assertNull(store.profile.value)
    }

    @Test fun settingsMathUnlockAndPinProofShareGateRules() = runTest {
        val gate = TestParentGate().apply { setPin("server", "1234") }
        val store = store(FakeJellyfinApi(), gate, testScheduler)

        assertFalse(store.settingsAccessGranted)
        assertTrue(store.unlockSettings(correct = true))
        assertTrue(store.settingsAccessGranted)

        var proved = false
        store.requestParentProof("change the parent PIN") { proved = true }
        assertFalse(proved)
        assertNotNull(store.parentProofRequest.value)
        assertTrue(gate.verifyPin("server", "1234"))
        store.completeParentProof()
        assertTrue(proved)
    }

    @Test fun parentalSettingsWritesWaitForParentProofWhenPinExists() = runTest {
        val gate = TestParentGate().apply { setPin("server", "1234") }
        val adult = user("adult", grownUp = true)
        val store = store(FakeJellyfinApi(), gate, testScheduler)
        store.profile.value = adult
        store.openSettingsGate()

        var changed = false
        store.requestParentProof("change a kid setting") { changed = true }

        assertFalse(changed)
        assertNotNull(store.parentProofRequest.value)
        store.completeParentProof()
        assertTrue(changed)
    }

    @Test fun changeServerNeedsGateTruthTable() = runTest {
        val store = store(FakeJellyfinApi(), TestParentGate(), testScheduler)
        assertFalse(store.changeServerNeedsGate)

        store.profile.value = user("kid", grownUp = false)
        assertTrue(store.changeServerNeedsGate)
        store.unlockSettings(correct = true)
        assertFalse(store.changeServerNeedsGate)

        store.profile.value = null
        store.setLockKidsMode(true)
        assertFalse(store.changeServerNeedsGate)
        store.requestChangeServer()
        assertTrue(store.showServerSetup.value)

        val fresh = store(FakeJellyfinApi(), TestParentGate(), testScheduler)
        fresh.setLockKidsMode(true)
        assertTrue(fresh.changeServerNeedsGate)
        fresh.requestChangeServer()
        assertNotNull(fresh.parentProofRequest.value)
    }

    @Test fun grownUpBackgroundedPastGraceReturnsToPickerAskingForPassword() = runTest {
        val adult = user("adult", grownUp = true)
        val fake = FakeJellyfinApi().apply { authResults[adult.name] = AuthenticationResult("token", adult) }
        val store = store(fake, TestParentGate(), testScheduler)
        var cleared = false
        store.onSessionCleared = { cleared = true }
        store.signIn(adult.name, "pw")
        store.dismissPinSetup()

        store.noteBackgrounded(now = 0)
        store.noteForegrounded(now = store.grownUpBackgroundGraceMillis + 1)

        assertEquals(null, store.profile.value)
        assertTrue(store.showProfilePicker.value)
        assertEquals("adult", store.pendingAuthUser.value?.id)
        assertTrue(cleared)
    }

    @Test fun grownUpWithAPinIsAskedForThePin() = runTest {
        val adult = user("adult", grownUp = true)
        val gate = TestParentGate()
        val fake = FakeJellyfinApi().apply { authResults[adult.name] = AuthenticationResult("token", adult) }
        val store = store(fake, gate, testScheduler)
        store.signIn(adult.name, "pw")
        store.beginPinSetup()
        store.completePinSetup("1234")

        store.noteBackgrounded(now = 0)
        store.noteForegrounded(now = store.grownUpBackgroundGraceMillis + 1)

        assertEquals("adult", store.pendingPinUser.value?.id)
    }

    @Test fun shortTripsKidsAndTheStaySignedInOptionKeepTheSession() = runTest {
        val adult = user("adult", grownUp = true)
        val kid = user("kid", grownUp = false)
        val fake = FakeJellyfinApi().apply {
            authResults[adult.name] = AuthenticationResult("token", adult)
            authResults[kid.name] = AuthenticationResult("token", kid)
        }
        val store = store(fake, TestParentGate(), testScheduler)
        store.signIn(adult.name, "pw")
        store.dismissPinSetup()

        store.noteBackgrounded(now = 0)
        store.noteForegrounded(now = store.grownUpBackgroundGraceMillis)
        assertEquals("adult", store.profile.value?.id)

        store.setRememberGrownUps(true)
        store.noteBackgrounded(now = 0)
        store.noteForegrounded(now = store.grownUpBackgroundGraceMillis * 10)
        assertEquals("adult", store.profile.value?.id)

        store.setRememberGrownUps(false)
        store.signOut()
        store.signIn(kid.name, "")
        store.noteBackgrounded(now = 0)
        store.noteForegrounded(now = store.grownUpBackgroundGraceMillis * 10)
        assertEquals("kid", store.profile.value?.id)
    }

    @Test fun backgroundingRelocksSettings() = runTest {
        val store = store(FakeJellyfinApi(), TestParentGate(), testScheduler)
        store.openSettingsGate()
        assertTrue(store.settingsUnlocked)
        store.noteBackgrounded(now = 0)
        assertFalse(store.settingsUnlocked)
    }

    @Test fun signOutEndsTheSessionOnTheServer() = runTest {
        val adult = user("adult", grownUp = true)
        val fake = FakeJellyfinApi().apply { authResults[adult.name] = AuthenticationResult("token-123", adult) }
        val store = store(fake, TestParentGate(), testScheduler)
        store.signIn(adult.name, "pw")
        store.signOut()
        testScheduler.runCurrent()
        assertEquals(listOf("token-123"), fake.loggedOutTokens)
    }

    @Test fun losingTheNetworkGoesOfflineAndItsReturnComesBackOnline() = runTest {
        var reachable = true
        val store = store(FakeJellyfinApi(), TestParentGate(), testScheduler) { reachable }
        var backOnline = 0
        store.onBackOnline = { backOnline++ }

        reachable = false
        store.networkBecameUnreachable()
        testScheduler.runCurrent()
        assertTrue(store.offline)

        reachable = true
        store.networkBecameReachable()
        testScheduler.runCurrent()
        assertFalse(store.offline)
        assertEquals(1, backOnline)
    }

    private fun store(
        fake: FakeJellyfinApi,
        gate: ParentGate,
        scheduler: TestCoroutineScheduler,
        reachable: () -> Boolean = { true },
    ): SessionStore {
        val address = ServerAddress("addr", "Local", "http://server.test".toHttpUrl(), AddressType.LAN)
        return SessionStore(
            client = fake,
            vault = FakeSecureStore(),
            persistence = PersistenceStore(File(temp.newFolder(), "state")),
            prober = { _, _ -> reachable() },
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

    private fun user(id: String, grownUp: Boolean): JellyfinUser =
        JellyfinUser(id = id, name = id.replaceFirstChar { it.uppercase() }, hasPassword = grownUp)
}

class TestParentGate : ParentGate {
    private val pins = mutableSetOf<String>()
    private val declined = mutableSetOf<String>()

    override fun pinIsSet(serverId: String) = serverId in pins
    override fun verifyPin(serverId: String, pin: String) = pinIsSet(serverId) && pin == "1234"
    override fun setPin(serverId: String, pin: String): Boolean {
        if (pin.length != 4) return false
        pins += serverId
        declined -= serverId
        return true
    }
    override fun clearPin(serverId: String) {
        pins -= serverId
    }
    override fun pinSetupDeclined(serverId: String) = serverId in declined
    override fun declinePinSetup(serverId: String) {
        declined += serverId
    }
    override fun registerMathAttempt(serverId: String, correct: Boolean) = correct
    override fun lockoutRemainingMillis(serverId: String) = 0L
}
