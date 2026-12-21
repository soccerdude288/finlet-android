package app.finlet.android

import app.finlet.android.session.NoParentGate
import app.finlet.android.session.SessionStore
import app.finlet.core.connection.AddressType
import app.finlet.core.connection.ServerAddress
import app.finlet.core.connection.ServerDiscovery
import app.finlet.core.connection.ServerRecord
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.QueryFilters
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import app.finlet.core.playback.ResumeState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ProgressSyncPhase9Test {

    @get:Rule val temp = TemporaryFolder()

    private lateinit var dispatcher: TestDispatcher

    @Before fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test fun failedProgressQueuesAndFlushesOnReconnect() = runTest {
        val fake = FakeJellyfinApi().apply { reportFailure = true }
        val harness = harness(fake, testScheduler)
        val model = harness.model
        harness.enter(user("adult", grownUp = true))

        val movie = item("m1", "Movie", "PG", runTimeTicks = 10_000_000L * 1_000)
        model.reportPlaybackStopped(movie, 120.0, 1_000.0, context = null)
        testScheduler.advanceUntilIdle()

        val pendingKey = PersistenceKeys.userKey(
            PersistenceKeys.PENDING_PROGRESS_SYNC, "server", "adult",
        )
        val pending = harness.persistence.load(
            pendingKey,
            MapSerializer(String.serializer(), ResumeState.serializer()),
        )
        assertEquals(120.0, pending!!["m1"]!!.positionSeconds, 0.0)

        fake.reportFailure = false
        model.refreshHome()
        testScheduler.advanceUntilIdle()

        assertTrue(fake.reportStoppedCalls.any { it.first == "m1" && it.second == 120.0 })
        val after = harness.persistence.load(
            pendingKey,
            MapSerializer(String.serializer(), ResumeState.serializer()),
        )
        assertTrue(after.isNullOrEmpty())
    }

    @Test fun cachedViewsFiltersAndRowsLoadBeforeFirstFetch() = runTest {
        val fake = FakeJellyfinApi().apply { viewsDelayMillis = 60_000L }
        val harness = harness(fake, testScheduler)
        val model = harness.model
        val adult = user("adult", grownUp = true)
        harness.enter(adult)

        val viewsKey = PersistenceKeys.userKey(PersistenceKeys.CACHED_VIEWS, "server", adult.id)
        val filtersKey = PersistenceKeys.userKey(PersistenceKeys.CACHED_FILTERS, "server", adult.id)
        val rowsKey = PersistenceKeys.userKey(PersistenceKeys.CACHED_HOME_ROWS, "server", adult.id)
        val cachedView = item("lib", "Movies", "PG", collectionType = "movies")
        harness.persistence.save(viewsKey, ListSerializer(MediaItem.serializer()), listOf(cachedView))
        harness.persistence.save(
            filtersKey,
            QueryFilters.serializer(),
            QueryFilters(genres = listOf("Comedy"), tags = listOf("Space")),
        )
        harness.persistence.save(
            rowsKey,
            ListSerializer(HomeRow.serializer()),
            listOf(HomeRow("Cached", listOf(item("c1", "Cached", "PG")))),
        )

        model.refreshHome()
        runCurrent()

        assertEquals(listOf("Movies"), model.views.value.map { it.name })
        assertEquals(listOf("Comedy"), model.libraryFilters.value.genres)
        assertEquals(listOf("Cached"), model.rows.value.map { it.title })
        assertTrue(model.busy.value)
    }

    @Test fun cachedHomeRowsReplacedWhenServerAnswers() = runTest {
        val fake = FakeJellyfinApi()
        val harness = harness(fake, testScheduler)
        val model = harness.model
        val adult = user("adult", grownUp = true)
        harness.enter(adult)
        val rowsKey = PersistenceKeys.userKey(PersistenceKeys.CACHED_HOME_ROWS, "server", adult.id)
        harness.persistence.save(
            rowsKey,
            ListSerializer(HomeRow.serializer()),
            listOf(HomeRow("Yesterday", listOf(item("old", "Old", "PG")))),
        )
        fake.latestItems = listOf(item("new", "Fresh", "PG"))

        model.refreshHome()
        testScheduler.advanceUntilIdle()

        assertEquals(listOf("Recently Added"), model.rows.value.map { it.title })
        assertEquals(listOf("Fresh"), model.rows.value.flatMap { it.items }.map { it.name })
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
}

private fun user(id: String, grownUp: Boolean): JellyfinUser =
    JellyfinUser(
        id = id,
        name = id.replaceFirstChar { it.uppercase() },
        hasPassword = grownUp,
    )

private fun item(
    id: String,
    name: String,
    rating: String?,
    type: JellyfinItemType = JellyfinItemType.MOVIE,
    collectionType: String? = null,
    runTimeTicks: Long? = null,
): MediaItem =
    MediaItem(
        id = id,
        name = name,
        type = type,
        officialRating = rating,
        collectionType = collectionType,
        runTimeTicks = runTimeTicks,
        userData = UserItemData(),
    )
