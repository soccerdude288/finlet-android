package app.finlet.android.session

import app.finlet.android.FakeJellyfinApi
import app.finlet.android.FakeSecureStore
import app.finlet.core.connection.AddressType
import app.finlet.core.connection.ServerAddress
import app.finlet.core.connection.ServerDiscovery
import app.finlet.core.connection.ServerRecord
import app.finlet.core.jellyfin.AuthenticationResult
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.persistence.PersistenceStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SessionStoreProfileEntryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun kidEntersWithEmptyPasswordAndStoresToken() = runTest {
        val fake = FakeJellyfinApi()
        val vault = FakeSecureStore()
        val kid = user("kid", grownUp = false)
        fake.authResults[kid.name] = AuthenticationResult("kid-token", kid)
        val store = store(fake, vault, NoParentGate, testScheduler)

        store.selectProfile(kid)

        assertEquals(kid.id, store.profile.value?.id)
        assertEquals(kid.name to "", fake.lastAuth)
        assertEquals("kid-token", vault.token("server", kid.id))
        assertFalse(store.showProfilePicker.value)
    }

    @Test fun grownUpNeedsPasswordWhenNoPinIsSet() = runTest {
        val grownUp = user("adult", grownUp = true)
        val store = store(FakeJellyfinApi(), FakeSecureStore(), NoParentGate, testScheduler)

        store.selectProfile(grownUp)

        assertSame(grownUp, store.pendingAuthUser.value)
        assertNull(store.pendingPinUser.value)
        assertNull(store.profile.value)
    }

    @Test fun grownUpNeedsPinWhenPinIsSet() = runTest {
        val grownUp = user("adult", grownUp = true)
        val gate = TestParentGate().apply { setPin("server", "1234") }
        val store = store(FakeJellyfinApi(), FakeSecureStore(), gate, testScheduler)

        store.selectProfile(grownUp)

        assertSame(grownUp, store.pendingPinUser.value)
        assertNull(store.pendingAuthUser.value)
    }

    @Test fun lockedKidReprovesThroughPinGateBeforeEntry() = runTest {
        val kid = user("kid", grownUp = false)
        val gate = TestParentGate().apply { setPin("server", "1234") }
        val fake = FakeJellyfinApi()
        val store = store(fake, FakeSecureStore(), gate, testScheduler)
        store.setProfileLocked(kid.id, true)

        store.selectProfile(kid)
        testScheduler.advanceUntilIdle()

        assertSame(kid, store.pendingKidGateUser.value)
        assertNull(store.profile.value)
        assertNull(fake.lastAuth)
    }

    private fun store(
        fake: FakeJellyfinApi,
        vault: FakeSecureStore,
        gate: ParentGate,
        scheduler: TestCoroutineScheduler,
    ): SessionStore {
        val address = ServerAddress(
            id = "addr",
            label = "Local",
            url = "http://server.test".toHttpUrl(),
            type = AddressType.LAN,
        )
        return SessionStore(
            client = fake,
            vault = vault,
            persistence = PersistenceStore(File(temp.newFolder(), "state")),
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

    private fun user(id: String, grownUp: Boolean): JellyfinUser =
        JellyfinUser(
            id = id,
            name = id.replaceFirstChar { it.uppercase() },
            hasPassword = grownUp,
        )
}
