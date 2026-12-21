package app.finlet.android

import app.finlet.android.session.NoParentGate
import app.finlet.android.session.ParentGate
import app.finlet.android.session.SessionStore
import app.finlet.core.connection.AddressType
import app.finlet.core.connection.ServerAddress
import app.finlet.core.connection.ServerDiscovery
import app.finlet.core.connection.ServerRecord
import app.finlet.core.download.DownloadManager
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.DownloadsLogic
import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrl

/** A view model and session over one fake server, for the parity tests. */
class TestHarness(
    val api: FakeJellyfinApi,
    private val scheduler: TestCoroutineScheduler,
    stateDir: File,
    parentGate: ParentGate = NoParentGate,
    val vault: FakeSecureStore = FakeSecureStore(),
    /** Turn it true before settling: recovery retries an unreachable server for ever. */
    private val reachable: () -> Boolean = { true },
    downloads: DownloadManager? = null,
) {
    val persistence = PersistenceStore(stateDir)
    val session = SessionStore(
        client = api,
        vault = vault,
        persistence = persistence,
        prober = { _, _ -> reachable() },
        discovery = ServerDiscovery(),
        scope = CoroutineScope(StandardTestDispatcher(scheduler)),
        parentGate = parentGate,
    )
    val model = AppViewModel(
        session = session,
        client = api,
        persistence = persistence,
        ioDispatcher = StandardTestDispatcher(scheduler),
        downloadManager = downloads ?: AppViewModel.defaultDownloads(),
    ).also { it.deviceProfileFactory = { bitrate -> DeviceProfile.finlet(maxStreamingBitrate = bitrate) } }

    init {
        if (downloads != null) {
            api.knowsItsTitles = true
            api.reachable = { !session.offline }
        }
        if (reachable()) scheduler.advanceUntilIdle() else scheduler.advanceTimeBy(1_000)
    }

    fun goOnline() {
        val address = ServerAddress("addr", "Local", "http://server.test".toHttpUrl(), AddressType.LAN)
        session.servers.value = listOf(ServerRecord("server", "Server", listOf(address), "addr"))
        session.activeServerId.value = "server"
        session.effectiveAddress.value = address
    }

    fun enter(profile: JellyfinUser): AppViewModel {
        goOnline()
        session.profile.value = profile
        session.showProfilePicker.value = false
        session.showServerSetup.value = false
        return model
    }

    fun settle() = scheduler.advanceUntilIdle()

    companion object {
        val kid = JellyfinUser(
            id = "k1", name = "Maya", hasPassword = true,
            policy = JellyfinUser.Policy(isAdministrator = false, maxParentalRating = 13),
        )
        val grownUp = JellyfinUser(
            id = "dad", name = "Dad", hasPassword = true, policy = JellyfinUser.Policy(isAdministrator = true),
        )

        fun movie(id: String, rating: String? = "G", userData: UserItemData? = null) =
            MediaItem(id = id, name = id, type = JellyfinItemType.MOVIE, officialRating = rating, userData = userData)

        fun series(id: String, rating: String?) =
            MediaItem(id = id, name = id, type = JellyfinItemType.SERIES, officialRating = rating)

        fun boxSet(id: String, rating: String? = null) =
            MediaItem(id = id, name = id, type = JellyfinItemType.BOX_SET, officialRating = rating)

        fun episode(id: String, seriesId: String, index: Int, rating: String? = null, season: Int = 1) = MediaItem(
            id = id, name = id, type = JellyfinItemType.EPISODE, officialRating = rating,
            seriesId = seriesId, indexNumber = index, parentIndexNumber = season,
        )
    }
}

/** Writes that the server has shown [profile] every one of [records], in an earlier run. */
fun seedAnswers(stateDir: File, profile: JellyfinUser, records: Collection<DownloadRecord>) {
    val ids = records.filter { it.serverId == "server" }.flatMap { DownloadsLogic.judgedBy(it) + listOfNotNull(it.groupId) }
    PersistenceStore(stateDir).save(
        PersistenceKeys.userKey(PersistenceKeys.SAVED_ANSWERS, "server", profile.id),
        MapSerializer(String.serializer(), Boolean.serializer()),
        ids.associateWith { true },
    )
}

/** Writes what a signed-in install leaves on disk. */
fun seedSession(persistence: PersistenceStore, profile: JellyfinUser, rememberGrownUps: Boolean = false) {
    val server = """[{"id":"server","name":"Server","activeAddressId":"addr","addresses":[
        {"id":"addr","label":"Local","url":"http://server.test","type":"LAN"}]}]"""
    persistence.save(
        PersistenceKeys.SERVERS, JsonElement.serializer(), Json.parseToJsonElement(server),
    )
    persistence.save(PersistenceKeys.ACTIVE_SERVER_ID, String.serializer(), "server")
    persistence.save(PersistenceKeys.PROFILE, JellyfinUser.serializer(), profile)
    persistence.save(PersistenceKeys.CACHED_USERS, ListSerializer(JellyfinUser.serializer()), listOf(profile))
    persistence.save("rememberGrownUps", String.serializer(), rememberGrownUps.toString())
}
