package app.finlet.android

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import app.finlet.android.data.JellyfinApi
import app.finlet.android.data.JellyfinClientApi
import app.finlet.android.data.TokenVault
import app.finlet.android.data.TvProviderWatchNextChannel
import app.finlet.android.data.WatchNextPublisher
import app.finlet.android.download.DownloadCredentials
import app.finlet.android.download.DownloadService
import app.finlet.android.download.OkHttpDownloadTransfer
import app.finlet.android.playback.AndroidDeviceProfile
import app.finlet.android.session.ParentGateKeeper
import app.finlet.android.session.SessionStore
import app.finlet.android.ui.avatar.AvatarAssets
import app.finlet.android.ui.store.StoreAvailability
import app.finlet.core.avatar.AvatarCatalog
import coil.ImageLoader
import app.finlet.core.connection.ConnectionProber
import app.finlet.core.connection.ServerDiscovery
import app.finlet.core.download.DownloadManager
import app.finlet.core.download.DownloadManifestStore
import app.finlet.core.jellyfin.JellyfinClient
import app.finlet.core.jellyfin.OkHttpEngine
import app.finlet.core.jellyfin.ServerClock
import app.finlet.core.jellyfin.StreamQuality
import app.finlet.core.persistence.PersistenceStore
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * Composition root. Grows into the full dependency graph as the port
 * progresses (downloads, parental gate, watch-next publisher, …).
 */
object AppGraph {

    private const val PREFS_NAME = "finlet"
    private const val KEY_DEVICE_ID = "deviceId"
    private const val CLOCK_OFFSETS = "serverClockOffsets"

    private lateinit var prefs: SharedPreferences

    /**
     * "versionName.versionCode" (e.g. "1.0.3"), what the server's Devices and
     * Activity pages show, so a failing session names the exact build.
     */
    private var appVersion: String = "1.0"

    /** Fire-and-forget work that must outlive a composable (stop reports). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var vault: TokenVault
        private set
    lateinit var persistence: PersistenceStore
        private set
    lateinit var imageLoader: ImageLoader
        private set
    lateinit var watchNext: WatchNextPublisher
        private set
    lateinit var liveTv: LiveTvGraph
        private set

    /** Saved titles, all servers and ungated; screens use `AppViewModel.downloads`. */
    lateinit var downloads: DownloadManager
        private set

    private var appContext: Context? = null

    /** Read once, on first use; empty where there are no assets (JVM tests). */
    val avatarCatalog: AvatarCatalog by lazy { appContext?.let(AvatarAssets::loadCatalog) ?: AvatarCatalog() }

    /** Asked once; a JVM test has no device to ask. */
    val videoStoreAvailability: StoreAvailability by lazy {
        appContext?.let(StoreAvailability::of) ?: StoreAvailability.NO_GRAPHICS
    }

    val client: JellyfinClient by lazy {
        JellyfinClient(
            OkHttpEngine(), deviceId = deviceId, appVersion = appVersion,
            // Counts through the TV's sleep; nanoTime stops there.
            serverClock = ServerClock(elapsed = SystemClock::elapsedRealtime),
        )
    }
    val api: JellyfinApi by lazy { JellyfinClientApi(client) }

    val parentGate: ParentGateKeeper by lazy { ParentGateKeeper(vault) }

    /** First asked for off the main thread, by the downloads below; nothing in [init] may. */
    val session: SessionStore by lazy {
        SessionStore(
            client = api,
            vault = vault,
            persistence = persistence,
            prober = ConnectionProber(OkHttpEngine()),
            discovery = ServerDiscovery(),
            // Main: it changes who is in, and what hangs on that is the screens'.
            // Nothing in it blocks; the network is OkHttp's own threads.
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            parentGate = parentGate,
            onSignedOut = { credentials.forget(it) },
        )
    }

    private val credentials: DownloadCredentials by lazy { DownloadCredentials(session, vault, persistence) }

    private val deviceId: String
        get() = prefs.getString(KEY_DEVICE_ID, null) ?: UUID.randomUUID().toString()
            .also { prefs.edit().putString(KEY_DEVICE_ID, it).apply() }

    fun init(context: Context) {
        appContext = context.applicationContext
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        appVersion = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName ?: "1.0"}.${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)}"
        }.getOrDefault("1.0")
        vault = TokenVault(context)
        persistence = PersistenceStore(File(context.filesDir, "state"))
        imageLoader = ImageLoader.Builder(context).build()
        watchNext = WatchNextPublisher(TvProviderWatchNextChannel(context), appScope)
        liveTv = LiveTvGraph(context) { client }
        downloads = downloadManager(context.applicationContext)
    }

    /** How far off this TV's clock is from each server's, for a start without the server. */
    private suspend fun keepServerTime() {
        val serializer = MapSerializer(String.serializer(), Long.serializer())
        var offsets = persistence.load(CLOCK_OFFSETS, serializer) ?: emptyMap()
        val clock = client.serverClock
        val heard = Channel<Long>(Channel.CONFLATED)
        clock.onOffsetChanged = { heard.trySend(it) }
        coroutineScope {
            launch { session.activeServerId.collect { clock.reset(offsets[it] ?: 0) } }
            for (offset in heard) {
                val server = session.activeServerId.value ?: continue
                offsets = offsets + (server to offset)
                persistence.save(CLOCK_OFFSETS, serializer, offsets)
            }
        }
    }

    private fun downloadManager(context: Context): DownloadManager {
        // Never backed up, never cleared like a cache.
        val root = File(context.noBackupFilesDir, "downloads")
        val engine = OkHttpEngine()
        appScope.launch { keepServerTime() }
        appScope.launch {
            combine(session.activeServerId, session.effectiveAddress, session.profile) { server, address, profile ->
                Triple(server, address, profile)
            }
                .collect { (server, address, profile) ->
                    // Not while servers switch, nor after a sign-out.
                    if (server != null && address != null && profile != null &&
                        session.activeServer?.addresses?.any { it.id == address.id && it.url == address.url } == true
                    ) {
                        credentials.remember(server, address.url)
                    }
                }
        }
        return DownloadManager(
            store = DownloadManifestStore(root),
            root = root,
            transfer = OkHttpDownloadTransfer(
                access = { credentials.of(it) },
                newClient = { JellyfinClient(engine, deviceId = deviceId, appVersion = appVersion) },
                networkAllowed = { DownloadService.networkAllowed(context) },
                deviceProfile = { AndroidDeviceProfile.profile(StreamQuality.AUTO.maxBitrate) },
                onUnreachable = { server ->
                    // Looks again, so a server that is really gone puts the app offline.
                    if (server == session.activeServerId.value) session.networkBecameUnreachable()
                },
            ),
            scope = appScope,
        )
    }
}
