package app.finlet.android.livetv

import app.finlet.android.AppViewModel
import app.finlet.android.FakeJellyfinApi
import app.finlet.android.FakeSecureStore
import app.finlet.android.liveTvAllowed
import app.finlet.android.liveTvSafeTab
import app.finlet.android.playback.LiveTvTrackNames
import app.finlet.android.session.NoParentGate
import app.finlet.android.session.SessionStore
import app.finlet.android.ui.ShellTab
import app.finlet.core.connection.ServerDiscovery
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.persistence.PersistenceStore
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The gate the tab, the screen, the guide's tune and the player all ask. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvGateTest {
    @get:Rule val temp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private val live = MediaItem(id = "v", name = "Live TV", type = JellyfinItemType.COLLECTION_FOLDER, collectionType = "livetv")
    private val movies = MediaItem(id = "m", name = "Movies", type = JellyfinItemType.COLLECTION_FOLDER, collectionType = "movies")
    private val grownUp = JellyfinUser(
        id = "g", name = "Grown-up", hasPassword = true, policy = JellyfinUser.Policy(isAdministrator = false),
    )
    private val kid = JellyfinUser(id = "k", name = "Kid", hasPassword = false)

    private fun model(): AppViewModel {
        val client = FakeJellyfinApi()
        val persistence = PersistenceStore(File(temp.newFolder(), "state"))
        val session = SessionStore(
            client = client,
            vault = FakeSecureStore(),
            persistence = persistence,
            prober = { _, _ -> true },
            discovery = ServerDiscovery(),
            scope = CoroutineScope(dispatcher),
            parentGate = NoParentGate,
        )
        return AppViewModel(session = session, client = client, persistence = persistence, ioDispatcher = dispatcher)
            .also { dispatcher.scheduler.advanceUntilIdle() }
    }

    @Test
    fun `only a grown-up whose server offers Live TV`() {
        val model = model()
        model.views.value = listOf(movies, live)
        assertFalse("nobody signed in", model.liveTvAllowed())
        model.session.profile.value = kid
        assertFalse(model.liveTvAllowed())
        model.session.profile.value = grownUp
        assertTrue(model.liveTvAllowed())
        model.views.value = listOf(movies)
        assertFalse(model.liveTvAllowed())
    }

    /** nina on Jellyfin 12.4 (2026-11-23): "has a password", is offered Live TV, and is capped at 13. */
    @Test
    fun `a capped profile is a kid whatever its password says`() {
        val model = model()
        model.views.value = listOf(live)
        val capped = JellyfinUser.Policy(isAdministrator = false, maxParentalRating = 13)
        model.session.profile.value = grownUp.copy(policy = capped)
        assertFalse(model.liveTvAllowed())
        model.session.profile.value = grownUp.copy(policy = capped.copy(isAdministrator = true))
        assertTrue(model.liveTvAllowed())
        model.session.profile.value = grownUp.copy(policy = capped.copy(maxParentalRating = null))
        assertTrue(model.liveTvAllowed())
    }

    @Test
    fun `switching to a kid takes it away at once, library list or not`() {
        val model = model()
        model.views.value = listOf(live)
        model.session.profile.value = grownUp
        model.shellTab.value = ShellTab.LIVE_TV
        assertEquals(ShellTab.LIVE_TV, liveTvSafeTab(model.shellTab.value, model.liveTvAllowed()))
        model.session.profile.value = kid
        assertEquals(ShellTab.HOME, liveTvSafeTab(model.shellTab.value, model.liveTvAllowed()))
    }

    @Test
    fun `clearing the session takes Live TV and its tab away, even from a grown-up`() {
        val model = model()
        model.session.profile.value = grownUp
        model.views.value = listOf(live)
        model.shellTab.value = ShellTab.LIVE_TV
        model.session.onSessionCleared()
        assertFalse(model.liveTvAllowed())
        assertEquals(ShellTab.HOME, liveTvSafeTab(model.shellTab.value, model.liveTvAllowed()))
    }

    @Test
    fun `the selection can never rest on Live TV without it`() {
        ShellTab.entries.forEach {
            assertEquals(it, liveTvSafeTab(it, allowed = true))
            assertEquals(if (it == ShellTab.LIVE_TV) ShellTab.HOME else it, liveTvSafeTab(it, allowed = false))
        }
        assertEquals("Live TV", ShellTab.LIVE_TV.label)
    }

    @Test
    fun `tracks are named by language, repeats numbered`() {
        assertEquals(
            listOf("English", "Spanish", "English 2", "Audio", "Audio 2"),
            LiveTvTrackNames.names(listOf("en", "es", "en", null, "und"), "Audio", Locale.US),
        )
    }
}
