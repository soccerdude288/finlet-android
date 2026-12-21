package app.finlet.android

import app.finlet.core.avatar.AvatarIcon
import app.finlet.core.jellyfin.AuthenticationResult
import app.finlet.core.jellyfin.JellyfinUser
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Who may change whose picture, and when the picker has to go away. */
@OptIn(ExperimentalCoroutinesApi::class)
class AvatarActionsTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private val sibling = TestHarness.kid.copy(id = "k2", name = "Leo")
    private val fox = AvatarIcon(id = "animals.fox", name = "Fox", emoji = "🦊")

    private fun TestScope.harness(profile: JellyfinUser, api: FakeJellyfinApi = FakeJellyfinApi()): TestHarness {
        val h = TestHarness(api, testScheduler, Files.createTempDirectory("avatar-actions").toFile())
        h.enter(profile)
        h.session.users.value = listOf(TestHarness.grownUp, TestHarness.kid, sibling)
        api.userId = profile.id
        api.accessToken = "tok-${profile.id}"
        return h
    }

    @Test fun aKidChoosesOnlyTheirOwnWhileSettingsIsLocked() = runTest(dispatcher) {
        val h = harness(TestHarness.kid)
        h.model.openAvatarPicker("k1")
        assertEquals("k1", h.model.avatarTarget(h.model.avatarPickerFor.value)?.id)

        for (other in listOf("k2", "dad")) {
            h.model.openAvatarPicker(other)
            assertNull(h.model.avatarPickerFor.value)
            h.model.pickAvatar(fox, other)
            h.settle()
            assertNull(h.model.avatars.selectionFor(other))
        }
        assertTrue(h.api.setCustomPrefsCalls.isEmpty())
    }

    @Test fun aSiblingsPickerClosesWithTheWindowItWasOpenedFrom() = runTest(dispatcher) {
        val h = harness(TestHarness.kid)
        h.session.openSettingsGate()
        h.model.openAvatarPicker("k2")
        assertNotNull(h.model.avatarTarget(h.model.avatarPickerFor.value))
        // The TV is left and picked up by the kid.
        h.session.noteBackgrounded()
        assertNull(h.model.avatarTarget(h.model.avatarPickerFor.value))
        h.model.pickAvatar(fox, "k2")
        h.settle()
        assertNull(h.model.avatars.selectionFor("k2"))
    }

    @Test fun anOpenPickerNeverReachesTheNextProfile() = runTest(dispatcher) {
        val h = harness(TestHarness.grownUp)
        h.api.authResults["Maya"] = AuthenticationResult("tok-k1", TestHarness.kid)
        h.model.openAvatarPicker("k2")
        assertEquals("k2", h.model.avatarPickerFor.value)
        h.session.switchProfile()
        assertNull("not behind the picker", h.model.avatarTarget("k2"))
        h.model.selectProfile(TestHarness.kid)
        h.settle()
        assertEquals("k1", h.session.profile.value?.id)
        assertNull(h.model.avatarPickerFor.value)
    }

    @Test fun theLockedPageLeavesWithEverythingShut() = runTest(dispatcher) {
        val h = harness(TestHarness.kid)
        h.session.openSettingsGate()
        h.session.switchProfile()
        assertEquals(false, h.session.settingsAccessGranted)
        assertTrue(h.session.showProfilePicker.value)
    }

    @Test fun aRefusedPickIsSaidOnceAndNeverToSomeoneElse() = runTest(dispatcher) {
        val api = FakeJellyfinApi()
        val h = harness(TestHarness.kid, api)
        api.customPrefFailure = java.io.IOException("down")
        h.model.pickAvatar(fox, "k1")
        h.settle()
        assertNotNull(messageToShow(h.model.error.value))
        h.model.messageShown(h.model.error.value!!)

        val gate = kotlinx.coroutines.CompletableDeferred<Unit>().also { api.customPrefsGate = it }
        h.model.pickAvatar(fox, "k1")
        h.session.profile.value = sibling
        gate.complete(Unit)
        h.settle()
        assertNull(h.model.error.value)
    }

    @Test fun entryPullsEveryProfileThisTvCanAskFor() = runTest(dispatcher) {
        val api = FakeJellyfinApi()
        val h = harness(TestHarness.kid, api)
        api.customPrefsByUser["k2"] = mutableMapOf("avatarEmoji" to "🐼")
        h.vault.setToken("tok-k2", "server", "k2")
        h.model.syncAvatars()
        h.settle()
        assertEquals("🐼", h.model.avatars.avatarCharacters.value["k2"])
    }
}
