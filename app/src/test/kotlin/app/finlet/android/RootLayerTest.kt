package app.finlet.android

import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.core.jellyfin.JellyfinUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Review R1, F5 and F9b: what may cover what. */
@OptIn(ExperimentalCoroutinesApi::class)
class RootLayerTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun layer(
        playing: Boolean = false,
        proof: Boolean = false,
        pinSetup: Boolean = false,
        serverSetup: Boolean = false,
        picker: Boolean = false,
        profile: JellyfinUser? = grownUp,
    ) = rootLayer(playing, proof, pinSetup, serverSetup, picker, profile)

    @Test fun nothingOfASessionCoversThePicker() {
        assertEquals(RootLayer.PICKER, layer(playing = true, pinSetup = true, picker = true))
        assertEquals(RootLayer.PICKER, layer(playing = true, pinSetup = true, profile = null))
        assertEquals(RootLayer.SERVER_SETUP, layer(playing = true, pinSetup = true, serverSetup = true))
        assertEquals("changing servers asks from the picker", RootLayer.PROOF, layer(proof = true, picker = true))
    }

    @Test fun aSessionsOwnOrder() {
        assertEquals(RootLayer.CONTENT, layer())
        assertEquals(RootLayer.PLAYER, layer(playing = true, proof = true, pinSetup = true))
        assertEquals(RootLayer.PROOF, layer(proof = true, pinSetup = true))
        assertEquals(RootLayer.PIN_SETUP, layer(pinSetup = true))
        assertEquals("never a kid's", RootLayer.CONTENT, layer(pinSetup = true, profile = kid))
        assertEquals(
            "nor one nobody vouched for", RootLayer.CONTENT,
            layer(pinSetup = true, profile = grownUp.copy(policy = null).untilConfirmed()),
        )
    }

    /** The launch hook's sign-in failed over a live session: it opens nothing. */
    @Test fun aFailedSignInOverALiveSessionIsNoSession() = runTest {
        val h = TestHarness(FakeJellyfinApi(), testScheduler, temp.newFolder())
        h.enter(kid)
        assertTrue(h.session.sessionOnScreen)
        h.session.connect("http://server.test".toHttpUrl())
        h.session.signIn("nobody", "")
        h.settle()
        assertEquals(kid, h.session.profile.value)
        assertFalse(h.session.sessionOnScreen)
    }
}
