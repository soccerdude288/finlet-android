package app.finlet.android

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MimeTypes
import app.finlet.android.data.JellyfinApi
import app.finlet.android.data.NoOpWatchNextChannel
import app.finlet.android.data.WatchNextPublisher
import app.finlet.android.download.DownloadsForGate
import app.finlet.android.download.SavedAnswers
import app.finlet.android.download.SavedShelf
import app.finlet.android.download.SavedTitles
import app.finlet.android.download.hasPerson
import app.finlet.android.download.hasStudio
import app.finlet.android.playback.LocalPlayback
import app.finlet.android.playback.LocalSubtitle
import app.finlet.android.playback.PlaybackTrouble
import app.finlet.android.playback.TroubleKind
import app.finlet.android.library.CollectionIndex
import app.finlet.android.library.CollectionLibrary
import app.finlet.android.library.FavoritesStore
import app.finlet.android.library.MemoCache
import app.finlet.android.parental.KidGate
import app.finlet.android.search.SearchStore
import app.finlet.android.search.searchOwner
import app.finlet.android.ui.browseLibraries
import app.finlet.android.ui.store.VideoStoreDoor
import app.finlet.core.connection.ConnectionResolver
import app.finlet.core.connection.portableUrl
import app.finlet.core.download.DownloadManager
import app.finlet.core.download.DownloadRecord
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSourceInfo
import app.finlet.core.jellyfin.PersonInfo
import app.finlet.core.jellyfin.QueryFilters
import app.finlet.core.jellyfin.StreamQuality
import app.finlet.core.library.CollectionRow
import app.finlet.core.library.ContentRowSpec
import app.finlet.core.library.DetailHeroArtResolver
import app.finlet.core.library.DetailPlayTargets
import app.finlet.core.library.FavoritesMerge
import app.finlet.core.library.GridArrangement
import app.finlet.core.library.GridArrangementStore
import app.finlet.core.library.GridCardState
import app.finlet.core.library.GridLetterIndex
import app.finlet.core.library.HomeRowCuration
import app.finlet.core.library.HomeRowPlanner
import app.finlet.core.library.SeasonGroup
import app.finlet.core.library.TopShelfSnapshot
import app.finlet.core.library.ViewingLedger
import app.finlet.core.playback.CaptionSize
import app.finlet.core.playback.MediaVersion
import app.finlet.core.playback.MediaVersions
import app.finlet.core.parental.CurfewWindow
import app.finlet.core.parental.KidRating
import app.finlet.core.playback.PlaybackDiagKind
import app.finlet.core.playback.PlaybackDiagnostics
import app.finlet.core.playback.PlaybackMethod
import app.finlet.core.playback.PlaybackReportContext
import app.finlet.core.playback.PlaybackSelector
import app.finlet.core.playback.PlaybackSpeed
import app.finlet.core.playback.PlayerEpisodes
import app.finlet.core.playback.ProgressSync
import app.finlet.core.playback.ResumeRule
import app.finlet.core.playback.ResumeState
import app.finlet.core.playback.SleepTimer
import app.finlet.core.playback.StreamOverrides
import app.finlet.core.playback.VideoMediaInfo
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import app.finlet.core.prefs.AutoplayNextChoice
import app.finlet.core.prefs.TrackChoice
import app.finlet.core.prefs.TrackPreferences
import app.finlet.core.prefs.TrackSelection
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.util.DeepLink
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.Serializable

@Serializable
enum class HomeRowKind {
    KEEP_WATCHING,
    NEXT_UP,
    FAVORITES,
    RECENTLY_ADDED,
    LIBRARY,
    GENRE,
    TAG,
}

@Serializable
data class HomeRow(
    val title: String,
    val items: List<MediaItem>,
    val kind: HomeRowKind = HomeRowKind.LIBRARY,
    val key: String = "${kind.name}:$title",
    /** A library row's kind ("homevideos" rows are 16:9 cards). */
    val collectionType: String? = null,
)

/** What a grid screen shows — mirrors the iOS GridSpec/GridKind. */
data class GridSpec(val title: String, val kind: GridKind)

sealed interface GridKind {
    data object Everything : GridKind
    data object Favorites : GridKind
    data class Library(val viewId: String, val collectionType: String?) : GridKind
    data class Genre(val name: String) : GridKind
    data class Tag(val name: String) : GridKind
    data class Playlist(val id: String) : GridKind

    /** Stable name for saving what belongs to this grid (Router.swift `keyToken`). */
    val keyToken: String
        get() = when (this) {
            is Everything -> "everything"
            is Favorites -> "favorites"
            is Library -> "library-$viewId"
            is Genre -> "genre-$name"
            is Tag -> "tag-$name"
            is Playlist -> "playlist-$id"
        }
}

data class GridState(
    val spec: GridSpec,
    val requestId: Long = 0L,
    val items: List<MediaItem> = emptyList(),
    val busy: Boolean = true,
    val error: String? = null,
    val focusRestoreItemId: String? = null,
    val arrangement: GridArrangement = GridArrangement(),
    /** Whose saved arrangement this is; a change never lands under another user's. */
    val arrangementOwner: String? = null,
    val loadedAtMillis: Long = 0L,
    /** Only what is saved on this TV: asked again when the server is back. */
    val loadedOffline: Boolean = false,
) {
    val isPlaylist: Boolean get() = spec.kind is GridKind.Playlist

    /** Items after the in-grid sort/genre filter (rating filter already applied). */
    val arrangedItems: List<MediaItem> get() = arrangement.apply(items)

    /** Genre chips derived from rating-visible items only. */
    val genreFacets: List<String> get() = GridArrangement.genreFacets(items)
}

private const val FAVORITES_FETCH_CHUNK = 50
private const val GRID_FRESH_MILLIS = 300_000L

/** How long a play waits for the server's own idea of the position. */
private const val FRESH_ITEM_TIMEOUT_MILLIS = 3_000L

/** How long a kid's cached Home waits to have its shows checked before it paints without them. */
private const val CACHED_ROWS_GATE_TIMEOUT_MILLIS = 1_500L

/** One profile's viewing report, loaded from its local ledger. */
data class ViewingReport(
    val profileName: String,
    val daily: List<ViewingLedger.DailyTotal>,
    val top: List<ViewingLedger.TitleTotal>,
)

private val GRID_DEFAULT_TYPES = listOf(
    JellyfinItemType.MOVIE,
    JellyfinItemType.SERIES,
    JellyfinItemType.VIDEO,
)

/** Everything the Detail screen shows for one item. */
data class DetailData(
    /**
     * Null until the gate has judged the title. Not even its id may be drawn
     * from before that: artwork needs no more.
     */
    val item: MediaItem? = null,
    /** This page's place in the Detail stack; unique per open. */
    val routeId: Long = 0L,
    /** Stale / kid-blocked / missing ids — FinletTV "Not Available". */
    val unavailable: Boolean = false,
    val episodes: List<MediaItem> = emptyList(),
    val episodesFailed: Boolean = false,
    val episodesLoading: Boolean = false,
    /** Box-set members (`ParentId`, recursive=false). */
    val members: List<MediaItem> = emptyList(),
    val membersFailed: Boolean = false,
    val membersLoading: Boolean = false,
    val similar: List<MediaItem> = emptyList(),
    val extras: List<MediaItem> = emptyList(),
    /** Cast & crew — grown-up profiles only (kids don't need filmographies). */
    val people: List<PersonInfo> = emptyList(),
    val isFavorite: Boolean = false,
    val isPlayed: Boolean = false,
    /** Grown-up media info chips; never fetched for kids. */
    val mediaInfo: VideoMediaInfo? = null,
    /** Season / series art when the detail item has no usable hero image. */
    val heroAncestor: MediaItem? = null,
    /** Selected [SeasonGroup.id]; null → first group. */
    val selectedSeasonId: String? = null,
    /** 2D / 3D / cuts; empty for the ordinary single-file title. */
    val versions: List<MediaVersion> = emptyList(),
    /** Trailers stored on the server, already gated. */
    val localTrailers: List<MediaItem> = emptyList(),
    /** "Part of the X Collection" rows, visible members only. */
    val collectionRows: List<CollectionRow> = emptyList(),
    /** An episode whose series this profile may open. */
    val canOpenSeries: Boolean = false,
    /** The title as it was saved, with its saved children: asked again when the server is back. */
    val loadedOffline: Boolean = false,
) {
    /** Nothing to show yet: opened by id, or by a card the gate hasn't judged. */
    val isShell: Boolean get() = item?.name.isNullOrEmpty()
}

/** One selectable stream in the player's track panel. */
data class TrackOption(
    val index: Int,
    val label: String,
    val languageCode: String?,
    val selected: Boolean,
)

data class PlaybackSpec(
    /** The actually-playing item (a series click resolves to an episode). */
    val item: MediaItem,
    val url: String,
    val mimeType: String?,
    val startPositionMs: Long,
    val reportContext: PlaybackReportContext,
    val audioOptions: List<TrackOption> = emptyList(),
    val subtitleOptions: List<TrackOption> = emptyList(),
    /** Whether any subtitle stream is currently being delivered. */
    val subtitlesOn: Boolean = false,
    /** Set when [url] is a file saved on this TV. */
    val local: LocalPlayback? = null,
)

/** Up Next overlay — countdown while credits may still be rolling. */
data class UpNextState(
    val next: MediaItem,
    val secondsLeft: Int,
    /** Cancel returns to still-playing credits (Skip credits path). */
    val returnsToCredits: Boolean,
)

/** Chrome episode line shared by Up Next and Now Playing labels. */
object PlayerChrome {
    const val UP_NEXT_COUNTDOWN_SECONDS = 15
    const val UP_NEXT_THUMB_WIDTH = 480
    const val BUFFERING_MESSAGE = "Hold on… your show is loading"

    fun episodeLine(series: String?, season: Int?, episode: Int?): String {
        val parts = mutableListOf<String>()
        if (!series.isNullOrEmpty()) parts += series
        when {
            season != null && episode != null ->
                parts += if (season == 0) "Specials · Episode $episode" else "S${season}E$episode"
            episode != null -> parts += "Ep $episode"
        }
        return parts.joinToString(" · ")
    }

    fun episodeLine(item: MediaItem): String =
        episodeLine(item.seriesName, item.parentIndexNumber, item.indexNumber)
}

/**
 * Content + playback orchestration for the TV app. Auth/connection state
 * lives in [app.finlet.android.session.SessionStore]; this model layers the
 * Home rows and the resolve-and-play flow on top. (Named after the POC it
 * grew from; it becomes the full content store as the port progresses.)
 */
class AppViewModel(
    val session: app.finlet.android.session.SessionStore = AppGraph.session,
    internal val client: JellyfinApi = AppGraph.api,
    private val persistence: PersistenceStore = AppGraph.persistence,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    watchNextPublisher: WatchNextPublisher = defaultWatchNext(),
    downloadManager: DownloadManager = defaultDownloads(),
) : ViewModel() {

    /** Test / production seam for Watch Next channel writes. */
    var watchNext: WatchNextPublisher = watchNextPublisher

    /**
     * Deep link that arrived before the app was ready (no profile, overlay
     * up, or offline). Replayed once a session is fully entered.
     */
    var pendingDeepLink: String? = null
        private set

    companion object {
        fun continueWatchingTarget(
            rows: List<HomeRow>,
            isEligible: (MediaItem) -> Boolean = { true },
        ): MediaItem? {
            rows.firstOrNull { it.kind == HomeRowKind.KEEP_WATCHING }
                ?.items
                ?.firstOrNull(isEligible)
                ?.let { return it }
            return rows.firstOrNull { it.kind == HomeRowKind.NEXT_UP }
                ?.items
                ?.firstOrNull(isEligible)
        }

        /** AppGraph when Application has init'd; NoOp in JVM unit tests. */
        fun defaultWatchNext(): WatchNextPublisher =
            try {
                AppGraph.watchNext
            } catch (_: UninitializedPropertyAccessException) {
                WatchNextPublisher(NoOpWatchNextChannel)
            }

        /** AppGraph's, or one that never saves anything in JVM unit tests. */
        fun defaultDownloads(): DownloadManager =
            try {
                AppGraph.downloads
            } catch (_: UninitializedPropertyAccessException) {
                DownloadManager.none(CoroutineScope(Dispatchers.Unconfined)).also { it.start() }
            }
    }

    val rows = MutableStateFlow<List<HomeRow>>(emptyList())
    val homeStatus = HomeStatus()
    private var homeRefreshGeneration = 0L

    /** The server has filled Home this session, so the cached rows are this session's too. */
    private var homeAnswered = false
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val playing = MutableStateFlow<PlaybackSpec?>(null)
    val curfewBlocked = MutableStateFlow<MediaItem?>(null)
    val detail = MutableStateFlow<DetailData?>(null)
    private val detailStack = MutableStateFlow<List<DetailData>>(emptyList())
    /** How many Detail pages are open; person and studio pages sit between them. */
    internal val detailDepth: Int get() = detailStack.value.size
    val discovery by lazy { DiscoveryPages(this) }
    private var detailSessionGeneration = 0L
    private var nextDetailRouteId = 0L
    val searchStore = SearchStore(
        scope = viewModelScope,
        client = client,
        persistence = persistence,
        background = ioDispatcher,
        currentOwner = { searchOwner() },
        isOffline = { session.offline },
        isAuthFailure = session::isAuthFailure,
        handleAuthFailure = session::handleAuthFailure,
        prepareForGate = ::prepareForGate,
        visibleItems = ::visibleItems,
        savedLibrary = { savedShelf.grid { true } },
        savedMatches = { savedShelf.search(it, kid = session.profile.value?.isGrownUp != true) },
    )
    val searchQuery: MutableStateFlow<String> get() = searchStore.query
    val searchResults: MutableStateFlow<List<MediaItem>> get() = searchStore.results
    val searchError: MutableStateFlow<String?> get() = searchStore.error
    val searchBusy: MutableStateFlow<Boolean> get() = searchStore.busy

    // Browse tab data
    val views = MutableStateFlow<List<MediaItem>>(emptyList())
    val libraryCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val libraryFilters = MutableStateFlow(QueryFilters())
    val playlists = MutableStateFlow<List<MediaItem>>(emptyList())
    /** False only after a refresh in which no request got an answer. */
    val serverAnswered = MutableStateFlow(true)
    val genreArt by lazy { KidGenreArt(this) }
    val grid = MutableStateFlow<GridState?>(null)
    private val gridStack = MutableStateFlow<List<GridState>>(emptyList())
    private var nextGridRequestId = 0L
    internal var gridClock: () -> Long = System::currentTimeMillis
    private val gridArrangements = GridArrangementStore(persistence)
    /**
     * When a genre/tag chip opens a grid from Detail, the grid must sit on
     * top so Back returns to Detail (FinletTV tab-stack behavior).
     */
    val gridOverDetail = MutableStateFlow(false)

    /** Locally hearted item ids, user-scoped (the iOS source of truth). */
    val favorites: MutableStateFlow<Set<String>> get() = favoritesStore.ids
    private val favoritesStore = FavoritesStore(persistence, ::homeUserKey)

    /**
     * Local resume positions (`continueStates`) — merged newer-wins with
     * server UserData (2 s skew). Persisted per server|profile. The one
     * source for Resume labels and the player's start position.
     */
    val resumeStates = MutableStateFlow<Map<String, ResumeState>>(emptyMap())
    internal var continueStates: Map<String, ResumeState>
        get() = resumeStates.value
        set(value) { resumeStates.value = value }

    /** Failed offline progress reports awaiting reconnect flush. */
    internal var pendingProgressSync: Map<String, ResumeState> = emptyMap()

    /** False from a session's end until the next one's queue is read: what is in memory is nobody's. */
    private var pendingLoaded = true
    private val flushing = Mutex()

    /** Per-kid max rating, keyed by profile id. Absent for a kid means PG. */
    val kidRatings = MutableStateFlow<Map<String, KidRating>>(emptyMap())

    /** Per-kid allowed watch window, keyed by profile id. Absent = none. */
    val kidCurfews = MutableStateFlow<Map<String, CurfewWindow>>(emptyMap())

    internal val collections = CollectionLibrary(client)

    private val savedAnswers = SavedAnswers(persistence, session, viewModelScope, ioDispatcher)

    /** What the active profile may see and play; every list goes through it. */
    internal val gate = KidGate(
        client, persistence, session, collections, DownloadsForGate(downloadManager, session, savedAnswers),
    ) { kidRatings.value[it] }

    /** Saving titles to this TV and what is saved, gated for the active profile. */
    val downloads = SavedTitles(this, downloadManager, persistence, savedAnswers, ioDispatcher)

    /** [downloads] as the screens draw it. */
    val savedShelf = SavedShelf(this, downloads, viewModelScope)

    /** The Video Store: whether it is open, its stock, and where the visitor stood. */
    val videoStore = VideoStoreDoor(this)

    /** Chosen version of a multi-version title: item id -> media source id. */
    internal val preferredVersions = MutableStateFlow<Map<String, String>>(emptyMap())
    internal val mediaSourcesCache = MemoCache<List<MediaSourceInfo>>()
    internal val collectionIndex = CollectionIndex(collections)

    /** A curfew-blocked press was Start Over; the parent's OK keeps it one. */
    private var curfewBlockedStartOver = false

    /** Elapsed-clock deadline of a parent's "let them watch anyway", per kid. */
    private var curfewExemptionUntilMs: Map<String, Long> = emptyMap()
    var elapsedNowMs: () -> Long = android.os.SystemClock::elapsedRealtime
    var localTimeNow: () -> java.time.LocalTime = java.time.LocalTime::now
    var deviceProfileFactory: (Int) -> DeviceProfile =
        app.finlet.android.playback.AndroidDeviceProfile::profile

    /**
     * The playing title's direct-play fallback and stall step-down cap.
     * Scoped to one title inside [StreamOverrides]; resolve consults it.
     */
    private val streamOverrides = StreamOverrides()

    /** Streaming quality ceiling: 120/12/4 Mbps (the iOS tiers). */
    val streamQuality = MutableStateFlow(StreamQuality.AUTO)

    /**
     * Sleep timer — session-scoped and owned here so the deadline survives
     * Up Next chaining (the player is torn down per episode).
     */
    val sleepMode = MutableStateFlow<SleepTimer.Mode>(SleepTimer.Mode.Off)
    /** The option that armed the timer (the player menu's checkmark). */
    var sleepOption: SleepTimer.Option = SleepTimer.Option.Off
        private set

    /** Up Next countdown overlay (null when hidden). */
    val upNext = MutableStateFlow<UpNextState?>(null)
    private var upNextJob: Job? = null

    /** Bedtime panel after the sleep timer fires (does not exit the player). */
    val bedtimeReached = MutableStateFlow(false)
    val bedtimeAtEpisodeEnd = MutableStateFlow(false)

    /**
     * Stall recovery panel is up — a network-return event triggers one
     * fresh resolve (mirrors PlayerModel.networkBecameReachable).
     */
    val playerStalled = MutableStateFlow(false)

    /** Why the player stopped, or null while it has nothing to complain about. */
    val playerTrouble = MutableStateFlow<PlaybackTrouble?>(null)

    /**
     * The title replacing the one on screen (Up Next, Next episode, an
     * Episodes pick) while it resolves. Null otherwise.
     */
    val handingOffTo = MutableStateFlow<MediaItem?>(null)

    /** Grown-up playback rate (kids always play at 1×). */
    val playbackRate = MutableStateFlow(1.0)

    /** Auto-skip intro segments when Settings says so (Phase 7 row). */
    val autoSkipIntros = MutableStateFlow(false)

    /** Caption size preference applied to Media3 SubtitleView. */
    val captionSize = MutableStateFlow(CaptionSize.MEDIUM)

    /**
     * Global autoplay-next default (Phase 7 owns the Settings UI; Phase 6
     * honors it so Up Next can be suppressed). Default ON like iOS.
     */
    val autoNextGlobal = MutableStateFlow(true)

    /** Per-profile override: null = follow global. Exposed for Settings. */
    val profileAutoplayNext = MutableStateFlow<Boolean?>(null)

    val readAloud = MutableStateFlow(false)
    val themeMusic = MutableStateFlow(true)

    /** Theme-song stream URL for the open Detail item, or null when quiet. */
    val themeSongUrl = MutableStateFlow<String?>(null)

    /** Per-profile track defaults edited from Settings. */
    val trackPreferences = MutableStateFlow(TrackPreferences())

    /** Viewing-ledger tick baseline (position at the previous heartbeat). */
    private var ledgerLastPosition: Double? = null
    private var ledgerLastWallMs = 0L

    /** Process-wide auto-upload rate limit (Settings path bypasses). */
    private var lastLogUploadMs: Long? = null
    private val logUploadMinIntervalMs = 300_000L
    /** Injectable for JVM tests (SystemClock is not reliable off-device). */
    var logClockMs: () -> Long = { System.currentTimeMillis() }

    /** Open viewing report (parent-gated; reached from Settings). */
    val viewingReport = MutableStateFlow<ViewingReport?>(null)

    /**
     * Selected shell tab. Lives here (not in the shell composable) because
     * full-screen overlays unmount the shell — local state would reset the
     * section to Home whenever a grid/detail/player closed.
     */
    val shellTab = MutableStateFlow(app.finlet.android.ui.ShellTab.HOME)

    /** Chosen pictures per profile id (an explicit pick beats server art). */
    val avatars = app.finlet.android.ui.avatar.AvatarRepository(
        api = client,
        persistence = persistence,
        catalog = { AppGraph.avatarCatalog },
        tokenForUser = session::storedToken,
    )

    /** Whose picture Settings is choosing; read it through [avatarTarget]. */
    val avatarPickerFor = MutableStateFlow<String?>(null)

    /** The typed sign-in on the picker; see SetupActions. */
    internal val signInAttempt = SignInAttempt()
    val checkingConnection = MutableStateFlow(false)

    private var connectJob: Job? = null
    private var connectGeneration = 0L
    private var lastSurpriseAtMs = 0L

    // NOTE: all serializers used from init must be declared ABOVE it —
    // Kotlin initializes properties in declaration order, and a serializer
    // declared below init is still null when init runs (crashed on boot).
    private val kidRatingsSerializer =
        MapSerializer(String.serializer(), KidRating.serializer())
    private val settingsSerializer =
        MapSerializer(String.serializer(), String.serializer())

    private fun loadSettings(): Map<String, String> =
        persistence.load(PersistenceKeys.SETTINGS, settingsSerializer)
            ?: emptyMap()
    private val kidCurfewsSerializer =
        MapSerializer(String.serializer(), CurfewWindow.serializer())
    private val homeRowsSerializer = ListSerializer(HomeRow.serializer())
    private val viewsSerializer = ListSerializer(MediaItem.serializer())
    private val continueStatesSerializer =
        MapSerializer(String.serializer(), ResumeState.serializer())
    private val homeRowCurationsSerializer =
        MapSerializer(String.serializer(), String.serializer())

    init {
        session.onSessionCleared = {
            // Sign-out / 401: a stale link must never replay into the next session.
            pendingDeepLink = null
            curfewExemptionUntilMs = emptyMap()
            clearSessionContent()
            downloads.sessionCleared()
        }
        session.onSessionEntering = ::clearSessionContent
        session.onSessionEntered = {
            // Whatever thread the sign-in came in on: this changes state the screens own.
            withContext(Dispatchers.Main.immediate) {
                // Synchronous: drop the previous profile's rows/search/stacks
                // before any suspend so Home never paints grown-up content for
                // a kid (and vice versa) during the fetch window.
                clearSessionContent()
                loadUserState()
                syncAvatars()
                refreshHomeNow()
                replayPendingDeepLink()
            }
        }
        session.onBackOnline = {
            // Reconnecting happens off the main thread; what follows changes state the screens own.
            withContext(Dispatchers.Main.immediate) {
                syncAvatars()
                sendPendingProgress()
                reloadOfflinePages()
                refreshHomeNow()
                replayPendingDeepLink()
            }
        }
        session.onDeepLinkGateCleared = { withContext(Dispatchers.Main.immediate) { replayPendingDeepLink() } }
        session.onGrownUpChanged = {
            withContext(Dispatchers.Main.immediate) {
                // Same person, different rights: nothing filtered or played under
                // the old answer may stay on screen.
                clearSessionContent()
                if (session.profile.value?.isGrownUp != true) downloads.becameKid()
                loadUserState()
                refreshHomeNow()
            }
        }
        kidRatings.value = persistence.load(
            PersistenceKeys.KID_RATINGS, kidRatingsSerializer
        ) ?: emptyMap()
        kidCurfews.value = persistence.load(
            PersistenceKeys.KID_CURFEWS, kidCurfewsSerializer
        ) ?: emptyMap()
        val settings = loadSettings()
        settings["streamQuality"]
            ?.let { runCatching { StreamQuality.valueOf(it) }.getOrNull() }
            ?.let {
                streamQuality.value = it
                client.maxStreamingBitrate = it.maxBitrate
            }
        settings["autoSkipIntros"]?.let { autoSkipIntros.value = it == "true" }
        settings["captionSize"]?.let { captionSize.value = CaptionSize.fromWire(it) }
        settings["autoNextGlobal"]?.let { autoNextGlobal.value = it != "false" }
        settings["readAloud"]?.let { readAloud.value = it == "true" }
        settings["themeMusic"]?.let { themeMusic.value = it != "false" }
        videoStore.load(settings)
        downloads.start(settings[SavedTitles.QUALITY_SETTING])
        session.restore()
        loadUserState()
        val restoredProfileId = session.profile.value?.id
        viewModelScope.launch {
            session.resolveConnection()
            session.refreshAfterRestore()
            if (session.profile.value == null) return@launch
            syncAvatars()
            // A profile re-entered offline after the probe wasn't there above.
            if (session.profile.value?.id != restoredProfileId) loadUserState()
            refreshHomeNow()
            // A cold-start link was stashed until the session was real.
            replayPendingDeepLink()
        }
    }

    /**
     * Drop in-memory content that belongs to a prior profile/session.
     * Must stay synchronous — called from [SessionStore.onSessionCleared],
     * [SessionStore.onSessionEntering], and at the top of
     * [SessionStore.onSessionEntered] before any await.
     */
    private fun clearSessionContent() {
        homeRefreshGeneration++
        homeAnswered = false
        busy.value = false
        detailSessionGeneration++
        searchStore.reset()
        rows.value = emptyList()
        homeStatus.reset()
        views.value = emptyList()
        libraryCounts.value = emptyMap()
        playlists.value = emptyList()
        libraryFilters.value = QueryFilters()
        serverAnswered.value = true
        genreArt.clear()
        detailStack.value = emptyList()
        detail.value = null
        gridStack.value = emptyList()
        grid.value = null
        gridOverDetail.value = false
        discovery.clear()
        videoStore.reset()
        playing.value = null
        handingOffTo.value = null
        curfewBlocked.value = null
        viewingReport.value = null
        avatarPickerFor.value = null
        signInAttempt.end()
        shellTab.value = app.finlet.android.ui.ShellTab.HOME
        error.value = null
        clearPlayerOverlays()
        gate.resetSession()
        collections.clear()
        collectionIndex.clear()
        mediaSourcesCache.clear()
        continueStates = emptyMap()
        pendingProgressSync = emptyMap()
        pendingLoaded = false
        preferredVersions.value = emptyMap()
        curfewBlockedStartOver = false
        themeSongUrl.value = null
        watchNext.clear()
        favoritesStore.load()
        loadPlaybackRate()
        loadProfileAutoplay()
        loadTrackPreferences()
    }

    /** Everything stored for the active profile, read from disk. */
    private fun loadUserState() {
        favoritesStore.load()
        searchStore.loadRecentSearches()
        loadContinueAndPending()
        loadPreferredVersions()
        loadPlaybackRate()
        loadProfileAutoplay()
        loadTrackPreferences()
    }

    private fun clearPlayerOverlays() {
        upNextJob?.cancel()
        upNextJob = null
        upNext.value = null
        bedtimeReached.value = false
        bedtimeAtEpisodeEnd.value = false
        clearPlayerTrouble()
    }

    // Rating visibility — enforced at every list AND at the play choke
    // point, so no screen can bypass it (the iOS invariant).

    /** True when the active profile may not see or play [item]. */
    fun isBlocked(item: MediaItem): Boolean = gate.isBlocked(item)

    /** [items] the active profile may see. Await [prepareForGate] on them first. */
    fun visibleItems(items: List<MediaItem>): List<MediaItem> = gate.visible(items)

    /** Lets the gate judge unrated episodes and box sets in [items]. */
    suspend fun prepareForGate(items: List<MediaItem>) = gate.prepare(items)

    private suspend fun preparedVisible(items: List<MediaItem>): List<MediaItem> {
        gate.prepare(items)
        return gate.visible(items)
    }

    /** A show known only by id ("Go to Show"); blocked for a kid until known. */
    fun isShowBlocked(seriesId: String): Boolean = gate.isShowBlocked(seriesId)

    fun continueWatchingTarget(): MediaItem? =
        continueWatchingTarget(rows.value) { !isBlocked(it) }

    /** True while an entry/parental overlay owns the screen — deep links stash. */
    private val deepLinkBlockingOverlayUp: Boolean
        get() = session.showProfilePicker.value ||
            session.showServerSetup.value ||
            session.showPinSetup.value ||
            session.parentProofRequest.value != null ||
            curfewBlocked.value != null

    /**
     * Routes a `finlet://` deep link. Stashes while picker/gate/curfew/offline
     * is up; play links land Detail behind the player and reset the sleep timer.
     */
    fun openDeepLink(raw: String) {
        viewModelScope.launch { openDeepLinkNow(raw) }
    }

    suspend fun openDeepLinkNow(raw: String) {
        val link = DeepLink.parse(raw) ?: return
        if (session.profile.value == null || deepLinkBlockingOverlayUp || (session.offline && !openSavedLink(link))) {
            pendingDeepLink = raw
            return
        }
        if (session.offline) return
        when (link) {
            DeepLink.Continue -> {
                val target = continueWatchingTarget() ?: return
                openLinked(target, play = true)
            }
            is DeepLink.Item -> openDeepLinkedItem(link.id, play = false)
            is DeepLink.Play -> openDeepLinkedItem(link.id, play = true)
        }
    }

    /**
     * Replays a stashed deep link once a session is active, online, and no
     * blocking overlay is up. No-op with nothing stashed.
     */
    suspend fun replayPendingDeepLink() {
        val url = pendingDeepLink ?: return
        if (session.profile.value == null || deepLinkBlockingOverlayUp) return
        if (session.offline) {
            // Still stashed unless what it asks for is on this TV.
            if (DeepLink.parse(url)?.let { openSavedLink(it) } == true && pendingDeepLink == url) pendingDeepLink = null
            return
        }
        pendingDeepLink = null
        openDeepLinkNow(url)
    }

    /**
     * A link followed with no server, when it leads to something saved. False
     * leaves it for later: before the first look for the server has ended,
     * everything looks offline.
     */
    private suspend fun openSavedLink(link: DeepLink): Boolean {
        if (homeStatus.answered.value == null) return false
        val serverId = session.activeServerId.value
        val profileId = session.profile.value?.id
        downloads.awaitLoaded()
        val item = when (link) {
            DeepLink.Continue -> Companion.continueWatchingTarget(rows.value) { !isBlocked(it) && downloads.canPlayOffline(it) }
            is DeepLink.Item -> downloads.savedItem(link.id)
            is DeepLink.Play -> downloads.savedItem(link.id)
        } ?: return false
        // The server came back, or somebody else did, while the disk was read.
        if (!session.offline || deepLinkBlockingOverlayUp) return false
        if (session.activeServerId.value != serverId || session.profile.value?.id != profileId) return false
        if (isBlocked(item) || !downloads.canPlayOffline(item)) return false
        openLinked(item, play = link !is DeepLink.Item)
        return true
    }

    private fun openLinked(item: MediaItem, play: Boolean) {
        shellTab.value = app.finlet.android.ui.ShellTab.HOME
        openDetail(item)
        if (play) {
            consumeSleepTimer()
            play(item)
        }
    }

    private suspend fun openDeepLinkedItem(id: String, play: Boolean) {
        val serverId = session.activeServerId.value
        val profileId = session.profile.value?.id
        val item = runCatching { client.item(id) }.getOrNull()
        if (item != null) gate.prepare(listOf(item))
        // Another profile took over while that ran: the link was theirs, and
        // so was the server's answer.
        if (session.activeServerId.value != serverId || session.profile.value?.id != profileId) return
        if (item == null || isBlocked(item)) {
            error.value = deepLinkUnavailableMessage()
            return
        }
        openLinked(item, play)
    }

    private fun deepLinkUnavailableMessage(): String {
        val kid = session.profile.value?.isGrownUp == false
        return if (kid) {
            "That one isn't for you right now — pick something else"
        } else {
            "That title isn't available for this profile."
        }
    }

    /**
     * Writes kid-safe Keep Watching, Next Up and Recently Added to the TV's
     * home screen. Same triggers as iOS `updateTopShelf` (server-answered
     * home refresh).
     */
    fun updateWatchNext() {
        if (session.offline) return
        fun shelf(kind: HomeRowKind): List<MediaItem> =
            topShelfItems(rows.value.firstOrNull { it.kind == kind }?.items.orEmpty())
        val sections = TopShelfSnapshot.sections(
            keepWatching = shelf(HomeRowKind.KEEP_WATCHING),
            nextUp = shelf(HomeRowKind.NEXT_UP),
            recentlyAdded = shelf(HomeRowKind.RECENTLY_ADDED),
            item = ::topShelfItem,
        )
        watchNext.update(TopShelfSnapshot(sections = sections, updatedAt = Instant.now()))
    }

    /** Kid-safe shelf filter — fail-closed for grown-up / no profile. */
    fun topShelfItems(items: List<MediaItem>): List<MediaItem> =
        TopShelfSnapshot.filterItems(
            items = items,
            profile = session.profile.value,
            visibleForProfile = visibleItems(items),
            users = session.users.value,
            kidRatings = kidRatings.value,
            isBlocked = gate::isBlocked,
        )

    private fun topShelfItem(item: MediaItem): TopShelfSnapshot.Item {
        val imageURL = client.imageUrl(
            itemId = item.id,
            kind = ImageKind.PRIMARY,
            tag = item.imageTags?.get("Primary"),
            maxWidth = 500,
        )?.let { portableUrl(it, pinned = client.baseUrl, saved = session.effectiveAddress.value?.url) }
        return TopShelfSnapshot.item(item, imageURL = imageURL, resume = continueStates[item.id])
    }

    // Favorites — a local, user-scoped set (FavoritesStore) kept in step
    // with the server by a three-way merge on every refresh.

    fun surpriseMe(nowMs: Long = elapsedNowMs()): Boolean {
        if (nowMs - lastSurpriseAtMs < 2_000L) return false
        // With no server, only what is on this TV will play.
        val pool = (if (session.offline) downloads.everything() else rows.value.flatMap { it.items })
            .distinctBy { it.id }
            .filterNot(::isBlocked)
            .filter { !session.offline || downloads.canPlayOffline(it) }
        val pick = pool.randomOrNull() ?: return false
        lastSurpriseAtMs = nowMs
        play(pick)
        announce { surprisePlaying(pick.name) }
        return true
    }

    /** The hearted items, fetched by id in bounded chunks like iOS. */
    private suspend fun fetchFavoriteItems(wanted: Set<String> = favorites.value): List<MediaItem> {
        val ids = wanted.sorted()
        if (ids.isEmpty()) return emptyList()
        val fetched = mutableListOf<MediaItem>()
        for (chunk in ids.chunked(FAVORITES_FETCH_CHUNK)) {
            fetched += client.items(ItemQuery(recursive = true, ids = chunk))
        }
        return fetched.filter { favorites.value.contains(it.id) }
    }

    fun setKidRating(profileId: String, rating: KidRating?) {
        val lowered = (rating ?: KidRating.PG).rank < (kidRatings.value[profileId] ?: KidRating.PG).rank
        val next = kidRatings.value.toMutableMap()
        if (rating == null) next.remove(profileId) else next[profileId] = rating
        kidRatings.value = next
        persistence.save(PersistenceKeys.KID_RATINGS, kidRatingsSerializer, next)
        // What the old cap let through goes now, not when the server next
        // answers; the refresh brings back what still may show.
        if (lowered) watchNext.clear()
        if (session.profile.value?.id == profileId) {
            searchResults.value = visibleItems(searchResults.value)
            rows.value = rows.value.map { it.copy(items = visibleItems(it.items)) }.filter { it.items.isNotEmpty() }
            playlists.value = emptyList()
            videoStore.recheck()
        }
        refreshHome()
    }

    // Curfew — enforced only at the play() choke point: an episode started
    // inside the window always finishes; the curfew stops the NEXT play.

    fun setKidCurfew(profileId: String, window: CurfewWindow?) {
        val next = kidCurfews.value.toMutableMap()
        if (window == null) next.remove(profileId) else next[profileId] = window
        kidCurfews.value = next
        persistence.save(PersistenceKeys.KID_CURFEWS, kidCurfewsSerializer, next)
    }

    // App settings (small string map under the SETTINGS key)

    fun setStreamQuality(quality: StreamQuality) {
        streamQuality.value = quality
        client.maxStreamingBitrate = quality.maxBitrate
        persistSetting("streamQuality", quality.name)
    }

    fun setAutoSkipIntros(enabled: Boolean) {
        autoSkipIntros.value = enabled
        persistSetting("autoSkipIntros", enabled.toString())
    }

    fun setCaptionSize(size: CaptionSize) {
        captionSize.value = size
        persistSetting("captionSize", size.name)
    }

    fun setAutoNextGlobal(enabled: Boolean) {
        autoNextGlobal.value = enabled
        persistSetting("autoNextGlobal", enabled.toString())
    }

    /** Per-profile autoplay override (null = follow global). */
    fun setProfileAutoplayNext(enabled: Boolean?) {
        profileAutoplayNext.value = enabled
        val key = profileAutoplayKey() ?: return
        if (enabled == null) {
            persistence.remove(key)
        } else {
            persistence.save(key, serializer = Boolean.serializer(), value = enabled)
        }
    }

    fun setAutoplayNextChoice(choice: AutoplayNextChoice) {
        setProfileAutoplayNext(choice.toOverride())
    }

    fun autoplayNextChoice(): AutoplayNextChoice =
        AutoplayNextChoice.fromOverride(profileAutoplayNext.value)

    fun setReadAloud(enabled: Boolean) {
        readAloud.value = enabled
        persistSetting("readAloud", enabled.toString())
    }

    fun setThemeMusic(enabled: Boolean) {
        themeMusic.value = enabled
        persistSetting("themeMusic", enabled.toString())
        if (!enabled) themeSongUrl.value = null
    }

    /** True when Read Aloud should speak (kid profile + toggle on). */
    fun readAloudActive(): Boolean =
        readAloud.value && session.profile.value?.isGrownUp == false

    fun setSubtitleLanguageDefault(code: String?) {
        val next = trackPreferences.value.copy(subtitleLanguage = code)
        trackPreferences.value = next
        saveTrackPreferences(next)
    }

    fun setAudioLanguageDefault(code: String?) {
        val next = trackPreferences.value.copy(audioLanguage = code)
        trackPreferences.value = next
        saveTrackPreferences(next)
    }

    internal fun persistSetting(key: String, value: String) {
        persistence.save(
            PersistenceKeys.SETTINGS, settingsSerializer,
            loadSettings() + (key to value),
        )
    }

    private fun loadPlaybackRate() {
        val key = playbackRateKey()
        playbackRate.value = if (key == null) {
            1.0
        } else {
            persistence.load(key, Double.serializer()) ?: 1.0
        }
    }

    private fun loadProfileAutoplay() {
        val key = profileAutoplayKey()
        profileAutoplayNext.value = key?.let { persistence.load(it, Boolean.serializer()) }
    }

    private fun loadTrackPreferences() {
        trackPreferences.value = trackPrefsKey()?.let {
            persistence.load(it, TrackPreferences.serializer())
        } ?: TrackPreferences()
    }

    private fun playbackRateKey(): String? {
        val serverId = session.activeServerId.value ?: return null
        val profileId = session.profile.value?.id ?: return null
        return PersistenceKeys.userKey(PersistenceKeys.PLAYBACK_RATE, serverId, profileId)
    }

    private fun profileAutoplayKey(): String? {
        val serverId = session.activeServerId.value ?: return null
        val profileId = session.profile.value?.id ?: return null
        return PersistenceKeys.userKey(PersistenceKeys.PROFILE_AUTOPLAY_NEXT, serverId, profileId)
    }

    fun autoPlayNextEnabled(seriesId: String): Boolean =
        profileAutoplayNext.value ?: autoNextGlobal.value

    /**
     * Grown-up speed control. Kids keep 1× with no persisted change.
     * Returns the rate that should be applied to the player (always 1 for kids).
     */
    fun setPlaybackRate(rate: Double): Double {
        if (session.profile.value?.isGrownUp != true) return 1.0
        val closest = PlaybackSpeed.closest(rate).rate
        playbackRate.value = closest
        playbackRateKey()?.let {
            persistence.save(it, Double.serializer(), closest)
        }
        return closest
    }

    /** Effective rate for the current profile (kids forced to 1×). */
    fun effectivePlaybackRate(): Double =
        if (session.profile.value?.isGrownUp == true) playbackRate.value else 1.0

    /** Whether the tracks panel should offer speed rows. */
    fun showsPlaybackSpeedControls(): Boolean =
        session.profile.value?.isGrownUp == true

    /** Parent-gated "let them watch anyway" — lasts one hour. */
    fun grantCurfewExemption() {
        val blocked = curfewBlocked.value
        session.profile.value?.id?.let {
            curfewExemptionUntilMs += it to elapsedNowMs() + CurfewWindow.EXEMPTION_SECONDS * 1000
        }
        curfewBlocked.value = null
        val startOver = curfewBlockedStartOver
        curfewBlockedStartOver = false
        if (blocked != null) play(blocked, startOver)
    }

    fun dismissCurfewPanel() {
        curfewBlocked.value = null
        curfewBlockedStartOver = false
        viewModelScope.launch { replayPendingDeepLink() }
    }

    private fun curfewBlocks(): Boolean {
        val profile = session.profile.value ?: return false
        if (profile.isGrownUp) return false
        val window = kidCurfews.value[profile.id] ?: return false
        if (elapsedNowMs() < (curfewExemptionUntilMs[profile.id] ?: 0L)) return false
        return !window.allowsWatching(localTimeNow())
    }

    // Server setup

    fun connectTo(input: String) {
        if (busy.value) return
        val generation = ++connectGeneration
        busy.value = true
        session.connectError.value = null
        connectJob = viewModelScope.launch {
            try {
                val url = ConnectionResolver.normalizeUserInput(input)
                if (url == null) {
                    session.connectError.value = "That server address doesn't look right."
                } else {
                    session.connect(url)
                }
            } finally {
                if (generation == connectGeneration) {
                    busy.value = false
                    connectJob = null
                }
            }
        }
    }

    fun cancelConnect() {
        connectGeneration += 1
        connectJob?.cancel()
        connectJob = null
        busy.value = false
        session.connectError.value = null
    }

    // Profiles

    fun selectProfile(user: app.finlet.core.jellyfin.JellyfinUser) {
        viewModelScope.launch { session.selectProfile(user) }
    }

    // Home content

    fun refreshHome() {
        viewModelScope.launch { refreshHomeNow() }
    }

    internal suspend fun refreshHomeNow() {
        val generation = ++homeRefreshGeneration
        val expectedKey = homeUserKey(PersistenceKeys.CACHED_HOME_ROWS)
        fun isCurrent() = generation == homeRefreshGeneration &&
            homeUserKey(PersistenceKeys.CACHED_HOME_ROWS) == expectedKey
        busy.value = true
        // Only its own: a refresh must not take a message still being read.
        error.value?.takeIf { it.startsWith(HomeStatus.LOAD_FAILED) }?.let { error.compareAndSet(it, null) }
        try {
            // Rows already up are re-filtered, not replaced: the cache still
            // has what was just taken out of Continue Watching. Each cache
            // read suspends; an older refresh must not paint afterward.
            (rows.value.ifEmpty { loadCachedHomeRows() })?.let { cached ->
                if (!isCurrent()) return
                if (!homeAnswered) {
                    val items = cached.flatMap { it.items }
                    gate.holdFromDisk(items)
                    if (gate.activeCap != null) {
                        withTimeoutOrNull(CACHED_ROWS_GATE_TIMEOUT_MILLIS) { gate.prepare(items) }
                        if (!isCurrent()) return
                    }
                }
                rows.value = cached
                    .map { it.copy(items = visibleItems(it.items)) }
                    .filter { it.items.isNotEmpty() }
            }
            if (!isCurrent()) return
            loadCachedViews()?.let { if (isCurrent()) views.value = it }
            if (!isCurrent()) return
            loadCachedFilters()?.let { if (isCurrent()) libraryFilters.value = it }
            if (!isCurrent()) return
            sendPendingProgress()
            val loaded = loadRows(::isCurrent)
            if (!isCurrent()) return
            if (loaded.serverAnswered) {
                homeAnswered = true
                gate.releaseFromDisk(loaded.rows.flatMap { it.items })
                rows.value = loaded.rows
            }
            // After the rows: an answer with none yet would read as empty.
            homeStatus.answered.value = loaded.serverAnswered
            serverAnswered.value = loaded.serverAnswered
            if (loaded.serverAnswered) {
                viewModelScope.launch { downloads.refreshFromServer() }
                saveCachedHomeRows(loaded.rows)
                if (!isCurrent()) return
                updateWatchNext()
            } else {
                error.value = "${HomeStatus.LOAD_FAILED}. Try again."
            }
            // Offline / total failure: keep the re-filtered cache paint.
            loadBrowse(::isCurrent)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isCurrent()) return
            serverAnswered.value = false
            if (session.isAuthFailure(e)) {
                session.handleAuthFailure()
            } else {
                homeStatus.answered.value = false
                error.value = "${HomeStatus.LOAD_FAILED}: ${e.message}"
            }
        } finally {
            if (isCurrent()) busy.value = false
        }
    }

    private fun homeUserKey(base: String): String? {
        val serverId = session.activeServerId.value ?: return null
        val profileId = session.profile.value?.id ?: return null
        return PersistenceKeys.userKey(base, serverId, profileId)
    }

    private suspend fun loadCachedHomeRows(): List<HomeRow>? =
        homeUserKey(PersistenceKeys.CACHED_HOME_ROWS)?.let { key ->
            withContext(ioDispatcher) {
                persistence.load(key, homeRowsSerializer)
            }
        }

    private suspend fun saveCachedHomeRows(loaded: List<HomeRow>) {
        homeUserKey(PersistenceKeys.CACHED_HOME_ROWS)?.let { key ->
            withContext(ioDispatcher) {
                persistence.save(key, homeRowsSerializer, loaded)
            }
        }
    }

    private suspend fun loadCachedViews(): List<MediaItem>? =
        homeUserKey(PersistenceKeys.CACHED_VIEWS)?.let { key ->
            withContext(ioDispatcher) {
                persistence.load(key, viewsSerializer)
            }
        }

    private suspend fun saveCachedViews(loaded: List<MediaItem>) {
        homeUserKey(PersistenceKeys.CACHED_VIEWS)?.let { key ->
            withContext(ioDispatcher) {
                persistence.save(key, viewsSerializer, loaded)
            }
        }
    }

    private suspend fun loadCachedFilters(): QueryFilters? =
        homeUserKey(PersistenceKeys.CACHED_FILTERS)?.let { key ->
            withContext(ioDispatcher) {
                persistence.load(key, QueryFilters.serializer())
            }
        }

    private suspend fun saveCachedFilters(loaded: QueryFilters) {
        homeUserKey(PersistenceKeys.CACHED_FILTERS)?.let { key ->
            withContext(ioDispatcher) {
                persistence.save(key, QueryFilters.serializer(), loaded)
            }
        }
    }

    private fun loadContinueAndPending() {
        homeUserKey(PersistenceKeys.CONTINUE_STATES)?.let { key ->
            continueStates = persistence.load(key, continueStatesSerializer) ?: emptyMap()
        } ?: run { continueStates = emptyMap() }
        homeUserKey(PersistenceKeys.PENDING_PROGRESS_SYNC)?.let { key ->
            pendingProgressSync = persistence.load(key, continueStatesSerializer) ?: emptyMap()
        } ?: run { pendingProgressSync = emptyMap() }
        pendingLoaded = true
    }

    private fun pendingKey(): String? = homeUserKey(PersistenceKeys.PENDING_PROGRESS_SYNC)

    /** Changes the queue kept under [key], whoever is in by now. */
    private fun changePending(key: String?, change: (Map<String, ResumeState>) -> Map<String, ResumeState>) {
        if (key == null) return
        val isActive = pendingLoaded && key == pendingKey()
        val before = if (isActive) pendingProgressSync else persistence.load(key, continueStatesSerializer) ?: emptyMap()
        val next = change(before)
        if (next == before) return
        if (isActive) pendingProgressSync = next
        persistence.save(key, continueStatesSerializer, next)
    }

    private fun enqueuePending(key: String?, itemId: String, state: ResumeState) =
        changePending(key) { ProgressSync.enqueue(it, itemId, state) }

    /** The server has just taken [state]: an older position of the same title must not follow it. */
    private fun supersedePending(key: String?, itemId: String, state: ResumeState) = changePending(key) { pending ->
        val old = pending[itemId]
        if (old == null || old.isFinished || old.updatedAt.isAfter(state.updatedAt)) pending else pending - itemId
    }

    internal fun saveContinueStates() {
        homeUserKey(PersistenceKeys.CONTINUE_STATES)?.let { key ->
            persistence.save(key, continueStatesSerializer, continueStates)
        }
    }

    internal fun savePendingProgressSync() {
        homeUserKey(PersistenceKeys.PENDING_PROGRESS_SYNC)?.let { key ->
            persistence.save(key, continueStatesSerializer, pendingProgressSync)
        }
    }

    /** Every date a position is judged by is the server's (see [ProgressSync]). */
    private fun serverNow(): Instant = Instant.ofEpochMilli(client.serverNow())

    private fun resumeHere(item: MediaItem, positionSeconds: Double, durationSeconds: Double): ResumeState =
        ResumeState.of(positionSeconds, durationSeconds, updatedAt = serverNow(), basedOn = item.userData?.lastPlayed)

    private fun setResume(itemId: String, state: ResumeState) {
        continueStates = continueStates + (itemId to state)
        saveContinueStates()
    }

    /** Forgets the local position, sent or not; with [keepFinish], not that it was watched to the end. */
    internal fun clearResume(itemId: String, keepFinish: Boolean = false) {
        if (itemId in continueStates) {
            continueStates = continueStates - itemId
            saveContinueStates()
        }
        if (itemId in pendingProgressSync && !(keepFinish && pendingProgressSync.getValue(itemId).isFinished)) {
            pendingProgressSync = pendingProgressSync - itemId
            savePendingProgressSync()
        }
    }

    /** The saved position of one title, null when it would start fresh. */
    fun resumeState(itemId: String): ResumeState? = continueStates[itemId]

    /** The episode a series' Play starts; Home and Detail share it. */
    fun seriesTarget(episodes: List<MediaItem>): MediaItem? =
        DetailPlayTargets.seriesTarget(episodes, ::resumeState)

    /**
     * [mergeServerResume] for items fetched at or after [fetchStartedAt], whose
     * "played" can be trusted to end a local position.
     */
    private fun reconcileResume(items: List<MediaItem>, fetchStartedAt: Instant) {
        val next = continueStates.toMutableMap()
        for (item in items) {
            val userData = item.userData ?: continue
            val merged = ProgressSync.reconciledResume(
                local = next[item.id],
                serverPositionSeconds = userData.playbackPositionTicks?.let { JellyfinTicks.seconds(it) },
                serverDurationSeconds = item.runTimeTicks?.let { JellyfinTicks.seconds(it) },
                serverLastPlayed = userData.lastPlayed,
                serverPlayed = userData.played == true,
                pendingSync = item.id in pendingProgressSync,
                fetchStartedAt = fetchStartedAt,
            )
            if (merged != null) next[item.id] = merged else next.remove(item.id)
        }
        if (next != continueStates) {
            continueStates = next
            saveContinueStates()
        }
    }

    private fun mergeServerResume(items: List<MediaItem>) {
        var changed = false
        val next = continueStates.toMutableMap()
        for (item in items) {
            val userData = item.userData ?: continue
            val merged = ProgressSync.mergedResume(
                local = next[item.id],
                serverPositionSeconds = userData.playbackPositionTicks
                    ?.let { JellyfinTicks.seconds(it) },
                serverDurationSeconds = item.runTimeTicks
                    ?.let { JellyfinTicks.seconds(it) },
                serverLastPlayed = userData.lastPlayed,
            )
            if (merged != next[item.id]) {
                changed = true
                if (merged != null) next[item.id] = merged else next.remove(item.id)
            }
        }
        if (changed) {
            continueStates = next
            saveContinueStates()
        }
    }

    private fun applyLocalResume(item: MediaItem): MediaItem {
        val resume = continueStates[item.id] ?: return item
        val ticks = JellyfinTicks.ticks(resume.positionSeconds)
        val data = (item.userData ?: UserItemData()).copy(playbackPositionTicks = ticks)
        return item.copy(userData = data)
    }

    /**
     * Always updates local continueStates; queues under pendingProgressSync
     * when offline or when the server rejects the report.
     */
    fun reportPlaybackStart(
        item: MediaItem,
        positionSeconds: Double,
        context: PlaybackReportContext?,
    ) {
        if (session.offline) return
        viewModelScope.launch {
            client.reportPlaybackStart(item.id, positionSeconds, context)
        }
    }

    fun reportPlaybackProgress(
        item: MediaItem,
        positionSeconds: Double,
        durationSeconds: Double,
        isPaused: Boolean,
        context: PlaybackReportContext?,
    ) {
        val state = resumeHere(item, positionSeconds, durationSeconds)
        setResume(item.id, state)
        val key = pendingKey()
        if (session.offline) {
            enqueuePending(key, item.id, state)
            return
        }
        viewModelScope.launch {
            val ok = client.reportPlaybackProgress(item.id, positionSeconds, isPaused, context)
            if (ok) supersedePending(key, item.id, state) else enqueuePending(key, item.id, state)
        }
    }

    fun reportPlaybackStopped(
        item: MediaItem,
        positionSeconds: Double,
        durationSeconds: Double,
        context: PlaybackReportContext?,
    ) {
        val finished = durationSeconds > 0 && positionSeconds / durationSeconds >= 0.95
        val state = resumeHere(item, positionSeconds, durationSeconds)
        if (finished) clearResume(item.id) else setResume(item.id, state)
        val key = pendingKey()
        if (session.offline) {
            enqueuePending(key, item.id, state)
            if (finished) markWatchedOnOpenPages(item.id)
            return
        }
        viewModelScope.launch {
            val ok = client.reportPlaybackStopped(item.id, positionSeconds, context)
            // Somebody else is in by now: the mark would be theirs.
            val marksHere = finished && pendingKey() == key
            if (marksHere) runCatching { client.markPlayed(item.id, true) }
            launch { refreshOpenDetail(item) }
            if (ok && (marksHere || !finished)) supersedePending(key, item.id, state) else enqueuePending(key, item.id, state)
        }
    }

    /**
     * Sends what was recorded while offline, and nobody waits for it: Home's
     * rows least of all. They are asked for again once it has changed them.
     */
    private fun sendPendingProgress() {
        if (session.offline || pendingProgressSync.isEmpty()) return
        viewModelScope.launch {
            val key = pendingKey()
            val changedServer = flushPendingProgressSync()
            if (changedServer && pendingKey() == key) refreshHomeNow()
        }
    }

    /**
     * Best-effort push of what was recorded while offline / failed. The queue
     * is one profile's on one server: before each request it is asked again
     * whether that is still who the client speaks for, and what isn't sent
     * simply stays in that profile's queue. True when the server was told
     * anything.
     */
    private suspend fun flushPendingProgressSync(): Boolean = flushing.withLock {
        val key = pendingKey()
        val profileId = session.profile.value?.id
        fun isStillHere() = !session.offline && key != null && pendingKey() == key && client.userId.let { it == null || it == profileId }
        var told = false
        if (!isStillHere()) return@withLock false
        for ((itemId, state) in ProgressSync.drain(pendingProgressSync)) {
            // No answer about this one: there will be none about the next.
            val answer = askPending(itemId) ?: break
            if (!isStillHere()) break
            val data = answer.item?.userData
            val position = data?.playbackPositionTicks?.let(JellyfinTicks::seconds)
            // What it won't describe is sent: what happened here is all there is.
            val todo = if (data == null) {
                ProgressSync.Flush.SEND
            } else {
                ProgressSync.flush(
                    local = state,
                    serverPositionSeconds = position,
                    serverDurationSeconds = answer.item.runTimeTicks?.let(JellyfinTicks::seconds),
                    serverLastPlayed = data.lastPlayed,
                    serverPlayed = data.played == true,
                )
            }
            val sent = when (todo) {
                ProgressSync.Flush.DROP -> true
                ProgressSync.Flush.SEND -> sendPending(itemId, state, ::isStillHere).also { told = told || it }
                ProgressSync.Flush.MARK_WATCHED -> {
                    val marked = markPendingWatched(itemId, ::isStillHere)
                    told = told || marked == Told.YES
                    if (marked == Told.YES && position != null && position > 0) {
                        // Marking it cleared where the server had it. That is put
                        // back, and stays queued as a position of now until it is.
                        val restored = ResumeState.of(position, state.durationSeconds, updatedAt = serverNow())
                        changePending(key) { if (it[itemId] == state) it + (itemId to restored) else it }
                        if (isStillHere() && client.reportPlaybackStopped(itemId, position)) {
                            changePending(key) { if (it[itemId] == restored) it - itemId else it }
                        }
                    }
                    marked != Told.NO
                }
            }
            if (sent) changePending(key) { if (it[itemId] == state) it - itemId else it }
            if (!isStillHere()) break
        }
        told
    }

    /** What the server says of a title in the queue; null when nothing answered. */
    private suspend fun askPending(itemId: String): Answer? = try {
        withTimeoutOrNull(FRESH_ITEM_TIMEOUT_MILLIS) { Answer(client.item(itemId), refused = false) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: java.io.IOException) {
        null
    } catch (_: JellyfinException.NotConnected) {
        null
    } catch (e: JellyfinException.Http) {
        // Something in front of a server that is away.
        Answer(null, refused = false).takeUnless { e.status in 502..504 }
    } catch (_: Exception) {
        Answer(null, refused = false)
    }

    private enum class Told { YES, REFUSED, NO }

    private suspend fun markPendingWatched(itemId: String, isStillHere: () -> Boolean): Told = try {
        if (isStillHere()) client.markPlayed(itemId, true).let { Told.YES } else Told.NO
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Refused is an answer, unless it is the sign-in that was; anything else is tried again.
        if (e is JellyfinException.Http && e.status < 500 && e.status != 401) Told.REFUSED else Told.NO
    }

    /** True when the server has all of [state]. */
    private suspend fun sendPending(itemId: String, state: ResumeState, isStillHere: () -> Boolean): Boolean {
        suspend fun markWatched() = markPendingWatched(itemId, isStillHere) != Told.NO
        suspend fun report() = isStillHere() && client.reportPlaybackStopped(itemId, state.positionSeconds)
        return when {
            !state.isFinished -> report()
            state.fraction >= ResumeState.FINISHED_FRACTION -> report() && markWatched()
            // Finished, then started again: the mark clears the position, so it goes first.
            else -> markWatched() && report()
        }
    }

    private suspend fun syncedHomeRowCuration(): HomeRowCuration? {
        val profileId = session.profile.value?.id ?: return null
        val map = withContext(ioDispatcher) {
            persistence.load(PersistenceKeys.HOME_ROW_CURATIONS, homeRowCurationsSerializer)
                ?: emptyMap()
        }
        val local = map[profileId]?.let(HomeRowCuration::fromEncodedString)
        val serverEncoded = try {
            client.customPref(HomeRowCuration.CUSTOM_PREF_KEY)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Failed read ≠ "no server value" — don't push local over a
            // possibly-newer iPad curation (fork returns early on read error).
            return local
        }
        val server = serverEncoded?.let(HomeRowCuration::fromEncodedString)
        return when (HomeRowCuration.resolveSync(local, server)) {
            HomeRowCuration.SyncResolution.PUSH_LOCAL -> {
                local?.let {
                    runCatching {
                        client.setCustomPref(HomeRowCuration.CUSTOM_PREF_KEY, it.encodedString())
                    }
                }
                local
            }
            HomeRowCuration.SyncResolution.ADOPT_SERVER -> {
                server?.let {
                    withContext(ioDispatcher) {
                        persistence.save(
                            PersistenceKeys.HOME_ROW_CURATIONS,
                            homeRowCurationsSerializer,
                            map + (profileId to it.encodedString()),
                        )
                    }
                }
                server
            }
            HomeRowCuration.SyncResolution.NO_CHANGE -> local ?: server
        }
    }

    private data class LoadedHomeRows(
        val rows: List<HomeRow>,
        /** True when at least one network fetch succeeded (not a total outage). */
        val serverAnswered: Boolean,
    )

    private suspend fun loadRows(isCurrent: () -> Boolean): LoadedHomeRows = coroutineScope {
        var serverAnswered = false
        var authFailure: Exception? = null
        fun noteFailure(e: Exception) {
            if (session.isAuthFailure(e)) authFailure = e
        }
        suspend fun <T> fetch(default: T, block: suspend () -> T): T =
            try {
                block().also { serverAnswered = true }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                noteFailure(e)
                default
            }

        val resume = async { fetch(emptyList()) { client.resumeItems() } }
        val nextUp = async { fetch(emptyList()) { client.nextUp() } }
        val latest = async { fetch(emptyList()) { client.latestItems(20) } }
        val favoritesFetchStartedAt = favoritesStore.now()
        val favoritesRow = async {
            val serverFavorites = try {
                client.items(FavoritesMerge.serverQuery).also { serverAnswered = true }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                noteFailure(e)
                null
            }
            if (serverFavorites != null && isCurrent()) {
                favoritesStore.applyServer(serverFavorites.mapTo(HashSet()) { it.id }, favoritesFetchStartedAt)
                syncDetailFavorites()
            }
            // The query's own items fill the row; only hearts the server
            // doesn't have yet cost a second, by-id request.
            val known = serverFavorites.orEmpty().filter { it.id in favorites.value }
            val missing = favorites.value - known.mapTo(HashSet()) { it.id }
            val extra = if (missing.isEmpty()) {
                emptyList()
            } else {
                fetch(emptyList()) { fetchFavoriteItems(missing) }
            }
            known + extra
        }
        val views = async {
            try {
                val fetched = client.views()
                serverAnswered = true
                if (isCurrent()) {
                    this@AppViewModel.views.value = fetched
                    saveCachedViews(fetched)
                }
                fetched
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                noteFailure(e)
                emptyList()
            }
        }
        val filters = async {
            try {
                val fetched = client.filters()
                serverAnswered = true
                if (isCurrent()) {
                    this@AppViewModel.libraryFilters.value = fetched
                    saveCachedFilters(fetched)
                }
                fetched
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                noteFailure(e)
                QueryFilters()
            }
        }
        val curation = async { syncedHomeRowCuration() }

        val loadedViews = views.await()
        val loadedFilters = filters.await()
        // A kid's rows are filtered after the fetch, so they over-fetch.
        val rowLimit = HomeShelf.rowFetchLimit(isKid = gate.activeCap != null)
        val contentRows = HomeRowPlanner.contentRowPlan(
            curation = curation.await(),
            views = loadedViews.ifEmpty { this@AppViewModel.views.value },
            filters = if (loadedFilters.genres.isEmpty() && loadedFilters.tags.isEmpty()) {
                this@AppViewModel.libraryFilters.value
            } else {
                loadedFilters
            },
            maxGenreRows = 5,
        ).map { spec ->
                async {
                    loadContentRow(spec, loadedViews.ifEmpty { this@AppViewModel.views.value }, rowLimit) {
                        serverAnswered = true
                    }
                }
            }

        val serverResume = resume.await()
        // The server refused this sign-in and nothing else got through: that
        // is for the profile picker, not an outage to show old rows over.
        if (!serverAnswered) authFailure?.let { throw it }
        if (isCurrent()) mergeServerResume(serverResume)
        val keepWatching = serverResume.map(::applyLocalResume)
            .sortedByDescending { continueStates[it.id]?.updatedAtEpochMillis ?: 0L }

        val fetched = buildList {
            add(HomeRow("Keep Watching", keepWatching, HomeRowKind.KEEP_WATCHING))
            add(
                HomeRow(
                    "Next Up",
                    HomeShelf.dedupedNextUp(nextUp.await(), keepWatching.mapTo(HashSet()) { it.id }),
                    HomeRowKind.NEXT_UP,
                )
            )
            add(HomeRow("My favorites", favoritesRow.await(), HomeRowKind.FAVORITES))
            add(HomeRow("Recently Added", latest.await(), HomeRowKind.RECENTLY_ADDED))
            contentRows.forEach { add(it.await()) }
        }
        // Once for the whole Home: unrated episodes and box sets can't be
        // judged before this, and a row must not paint with them missing.
        gate.prepare(fetched.flatMap { it.items })
        val built = fetched
            .map { it.copy(items = visibleItems(it.items)) }
            .filter { it.items.isNotEmpty() }
        LoadedHomeRows(built, serverAnswered)
    }

    private suspend fun loadContentRow(
        spec: ContentRowSpec,
        views: List<MediaItem>,
        limit: Int,
        onServerAnswer: () -> Unit,
    ): HomeRow = when (spec) {
        is ContentRowSpec.Library -> {
            val view = spec.view
            val items = try {
                client.items(
                    ItemQuery(
                        parentId = view.id,
                        recursive = true,
                        includeItemTypes = itemTypesFor(view.collectionType),
                        sortBy = ItemQuery.RECENTLY_ADDED_SORT_BY,
                        sortOrder = ItemQuery.RECENTLY_ADDED_SORT_ORDER,
                        limit = limit,
                    )
                ).also { onServerAnswer() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            HomeRow(
                title = HomeShelf.libraryRowTitle(view.name),
                items = items,
                kind = HomeRowKind.LIBRARY,
                key = "library:${view.id}",
                collectionType = view.collectionType,
            )
        }
        is ContentRowSpec.Genre -> {
            val items = try {
                client.items(
                    ItemQuery(
                        recursive = true,
                        includeItemTypes = GRID_DEFAULT_TYPES,
                        genres = listOf(spec.name),
                        sortBy = "SortName",
                        limit = limit,
                    )
                ).also { onServerAnswer() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            HomeRow(spec.name, items, HomeRowKind.GENRE, "genre:${spec.name}")
        }
        is ContentRowSpec.Tag -> {
            val items = try {
                client.items(
                    ItemQuery(
                        recursive = true,
                        includeItemTypes = GRID_DEFAULT_TYPES,
                        tags = listOf(spec.name),
                        sortBy = "SortName",
                        limit = limit,
                    )
                ).also { onServerAnswer() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            val title = HomeRowPlanner.label(
                HomeRowCuration.Entry(HomeRowCuration.Kind.TAG, spec.name),
                views,
            )
            HomeRow(title, items, HomeRowKind.TAG, "tag:${spec.name}")
        }
    }

    // Search

    fun search(query: String) {
        searchStore.search(query)
    }

    // Browse

    /**
     * Playlists for the Browse tab. Filters already land in [loadRows];
     * a failed playlist fetch leaves the last value — never an error surface.
     */
    private suspend fun loadBrowse(isCurrent: () -> Boolean) {
        // Server counts are only safe as grid counts for grown-ups: kid grids
        // also apply the client-side rating filter.
        if (isCurrent()) libraryCounts.value = emptyMap()
        if (!session.offline && session.profile.value?.isGrownUp == true) {
            val counts = browseLibraries(views.value).mapNotNull { view ->
                val count = try {
                    client.itemCount(libraryItemQuery(view.id, view.collectionType))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                count?.let { view.id to it }
            }.toMap()
            if (isCurrent()) libraryCounts.value = counts
        }
        val loaded = try {
            loadPlaylists()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            playlists.value
        }
        if (isCurrent()) playlists.value = loaded
    }

    /**
     * The iOS visibility rules: empty playlists (explicit ChildCount == 0)
     * are hidden from everyone; for kid profiles a playlist only shows when
     * at least one member survives the rating filter — otherwise even the
     * NAME ("Date night R movies") would leak.
     */
    private suspend fun loadPlaylists(): List<MediaItem> {
        val lists = client.items(
            ItemQuery(recursive = true, includeItemTypes = listOf(JellyfinItemType.PLAYLIST))
        ).filter { it.childCount != 0 }
        val profile = session.profile.value
        if (profile == null || profile.isGrownUp) return lists
        return visibleItems(lists).filter { list ->
            val members = runCatching {
                client.items(ItemQuery(parentId = list.id))
            }.getOrNull() ?: return@filter false
            preparedVisible(members).isNotEmpty()
        }
    }

    // Grid

    fun openGrid(spec: GridSpec) {
        gridOverDetail.value = detail.value != null
        val owner = homeUserKey(PersistenceKeys.GRID_ARRANGEMENTS)
        val initial = GridState(
            spec,
            requestId = ++nextGridRequestId,
            arrangement = gridArrangements.load(owner, spec.kind.keyToken),
            arrangementOwner = owner,
        )
        val profileId = session.profile.value?.id
        gridStack.value = gridStack.value + initial
        grid.value = initial
        fetchGrid(initial, profileId)
    }

    fun retryGrid() {
        val current = grid.value ?: return
        if (current.busy) return
        val retrying = current.copy(requestId = ++nextGridRequestId, busy = true, error = null)
        replaceTopGrid(retrying)
        fetchGrid(retrying, session.profile.value?.id)
    }

    /**
     * A grid coming back into view after a while, or after something played,
     * loads again behind the titles it shows (FinletTV refetches a grid
     * whenever it reappears, through a five-minute cache).
     */
    private fun refreshGridIfStale() {
        val current = grid.value ?: return
        if (current.busy || current.items.isEmpty() || session.offline) return
        val played = resumeStates.value.values.any { it.updatedAtEpochMillis > current.loadedAtMillis }
        if (played || gridClock() - current.loadedAtMillis > GRID_FRESH_MILLIS) retryGrid()
    }

    private fun fetchGrid(initial: GridState, profileId: String?) {
        viewModelScope.launch {
            try {
                val offline = session.offline
                val fetched = if (offline) savedGridItems(initial.spec.kind) else fetchGridItems(initial.spec.kind)
                val items = preparedVisible(fetched)
                if (isCurrentGridRequest(initial.requestId, profileId)) {
                    val prior = grid.value ?: initial
                    val loaded = prior.copy(
                        items = items,
                        busy = false,
                        error = null,
                        loadedAtMillis = gridClock(),
                        loadedOffline = offline,
                    )
                    replaceTopGrid(loaded)
                }
            } catch (e: Exception) {
                if (!isCurrentGridRequest(initial.requestId, profileId)) return@launch
                if (session.isAuthFailure(e)) {
                    session.handleAuthFailure()
                } else {
                    val prior = grid.value ?: initial
                    val failed = if (prior.items.isEmpty()) {
                        prior.copy(
                            busy = false,
                            error = "Couldn't load these: ${e.message}",
                        )
                    } else {
                        // Stale content kept on failure (FinletTV).
                        prior.copy(busy = false, error = "Couldn't refresh these.")
                    }
                    replaceTopGrid(failed)
                }
            }
        }
    }

    private fun isCurrentGridRequest(requestId: Long, profileId: String?): Boolean =
        grid.value?.requestId == requestId && session.profile.value?.id == profileId

    fun setGridArrangement(arrangement: GridArrangement) {
        val current = grid.value ?: return
        replaceTopGrid(current.copy(arrangement = arrangement))
        if (current.arrangementOwner == homeUserKey(PersistenceKeys.GRID_ARRANGEMENTS)) {
            gridArrangements.save(arrangement, current.arrangementOwner, current.spec.kind.keyToken)
        }
    }

    fun clearGridFocusRestore() {
        val current = grid.value ?: return
        if (current.focusRestoreItemId == null) return
        replaceTopGrid(current.copy(focusRestoreItemId = null))
    }

    fun closeGrid() {
        gridStack.value = gridStack.value.dropLast(1)
        grid.value = gridStack.value.lastOrNull()
        if (grid.value == null) gridOverDetail.value = false
        // It was under another one when the server came back.
        if (grid.value?.loadedOffline == true && !session.offline) retryGrid()
    }

    private fun replaceTopGrid(state: GridState) {
        gridStack.value = gridStack.value.dropLast(1) + state
        grid.value = state
    }

    /** The copy of an item that the open grid, person page or Search is drawing. */
    internal fun gridCopy(id: String): MediaItem? =
        discovery.top(detailDepth)?.items?.firstOrNull { it.id == id }
            ?: grid.value?.items?.firstOrNull { it.id == id }
            ?: searchStore.results.value.firstOrNull { it.id == id }

    /** Open grids, person pages and Search results follow a watched mark, wherever it was made. */
    private fun updateGridCopies(ids: Set<String>, change: (MediaItem) -> MediaItem) {
        fun update(state: GridState): GridState =
            if (state.items.none { it.id in ids }) {
                state
            } else {
                state.copy(items = state.items.map { if (it.id in ids) change(it) else it })
            }
        gridStack.value = gridStack.value.map(::update)
        grid.value = grid.value?.let(::update)
        discovery.update(ids, change)
        searchStore.update(ids, change)
        videoStore.update(ids, change)
    }

    /** What the open grids, person pages and Search results say about [ids], to put back if a write is refused. */
    private fun gridUserData(ids: Set<String>): Map<String, UserItemData?> =
        (gridStack.value + listOfNotNull(grid.value)).flatMap { it.items }
            .plus(discovery.stack.value.flatMap { it.items })
            .plus(searchStore.results.value)
            .plus(ids.mapNotNull(videoStore::copyOf))
            .filter { it.id in ids }
            .associate { it.id to it.userData }

    private suspend fun fetchGridItems(kind: GridKind): List<MediaItem> = when (kind) {
        is GridKind.Library -> client.items(libraryItemQuery(kind.viewId, kind.collectionType))
        is GridKind.Genre -> client.items(
            ItemQuery(
                recursive = true,
                includeItemTypes = GRID_DEFAULT_TYPES,
                genres = listOf(kind.name),
                sortBy = "SortName",
            )
        )
        is GridKind.Tag -> client.items(
            ItemQuery(
                recursive = true,
                includeItemTypes = GRID_DEFAULT_TYPES,
                tags = listOf(kind.name),
                sortBy = "SortName",
            )
        )
        is GridKind.Everything -> client.items(
            ItemQuery(
                recursive = true,
                includeItemTypes = GRID_DEFAULT_TYPES,
                sortBy = "SortName",
            )
        )
        // Fetched by id in chunks, so "A to Z" has to be made true here.
        is GridKind.Favorites -> fetchFavoriteItems().sortedBy { GridLetterIndex.sortName(it.name) }
        // Members in the playlist's own order (ParentId, not recursive,
        // no re-sort); no type filter so mixed playlists come back whole.
        is GridKind.Playlist -> client.items(ItemQuery(parentId = kind.id))
    }

    /** What a grid lists while only this TV can be asked (FinletTV's `offlineItems`). */
    private suspend fun savedGridItems(kind: GridKind): List<MediaItem> = when (kind) {
        is GridKind.Library -> {
            downloads.awaitLoaded()
            downloads.library(kind.collectionType)
        }
        is GridKind.Genre -> savedShelf.grid { kind.name in it.genres.orEmpty() }
        is GridKind.Tag -> savedShelf.grid { kind.name in it.tags.orEmpty() }
        is GridKind.Everything -> savedShelf.grid { true }
        is GridKind.Favorites -> savedShelf.grid { it.id in favorites.value }
        // What is in a playlist, only the server knows.
        is GridKind.Playlist -> emptyList()
    }.sortedBy { GridLetterIndex.sortName(it.name) }

    /** The server is back: pages that list only saved titles ask it for the rest. */
    private fun reloadOfflinePages() {
        if (grid.value?.loadedOffline == true) retryGrid()
        val generation = detailSessionGeneration
        val profileId = session.profile.value?.id
        detailStack.value.filter { it.loadedOffline }.forEach { page ->
            val item = page.item ?: return@forEach
            viewModelScope.launch { loadDetail(page.routeId, item.id, item, generation, profileId) }
        }
        discovery.reloadOffline()
    }

    /** A person's or studio's saved titles. */
    internal suspend fun savedDiscovery(target: DiscoveryTarget): List<MediaItem> = savedShelf.grid {
        when (target.kind) {
            DiscoveryTarget.Kind.PERSON -> it.hasPerson(target.id)
            DiscoveryTarget.Kind.STUDIO -> it.hasStudio(target.id)
        }
    }

    private fun libraryItemQuery(viewId: String, collectionType: String?): ItemQuery = ItemQuery(
        parentId = viewId,
        recursive = true,
        includeItemTypes = itemTypesFor(collectionType),
        sortBy = "SortName",
    )

    private fun itemTypesFor(collectionType: String?): List<JellyfinItemType> =
        when (collectionType) {
            "movies" -> listOf(JellyfinItemType.MOVIE)
            "tvshows" -> listOf(JellyfinItemType.SERIES)
            "homevideos" -> listOf(JellyfinItemType.VIDEO)
            "boxsets" -> listOf(JellyfinItemType.BOX_SET)
            else -> GRID_DEFAULT_TYPES
        }

    // Detail

    /** Opens the detail screen immediately, then fills in the deep data. */
    fun openDetail(item: MediaItem) {
        gridOverDetail.value = false
        // Only stamp focus restore when opening from the grid itself —
        // Detail→similar→Detail must not overwrite the grid's restore id.
        if (detailStack.value.isEmpty()) {
            grid.value?.let { current ->
                replaceTopGrid(current.copy(focusRestoreItemId = item.id))
            }
        }
        // A card the gate can't pass yet (or ever) opens empty: its art and
        // text only land once loadDetail has judged it.
        val blocked = isBlocked(item)
        val initial = if (blocked) {
            DetailData(routeId = ++nextDetailRouteId)
        } else {
            // Resume and Start Over read the merged position from the start.
            mergeServerResume(listOf(item))
            DetailData(
                item = item,
                routeId = ++nextDetailRouteId,
                episodesLoading = item.isSeries,
                membersLoading = item.isCollection,
                isFavorite = favorites.value.contains(item.id),
                isPlayed = GridCardState.isPlayed(item),
            )
        }
        detailStack.value = detailStack.value + initial
        detail.value = initial
        val generation = detailSessionGeneration
        val profileId = session.profile.value?.id
        viewModelScope.launch {
            loadDetail(initial.routeId, item.id, seed = item, generation = generation, profileId = profileId)
        }
        if (blocked) themeSongUrl.value = null else refreshThemeSong(item.id)
    }

    /** Deep-link / unknown-id entry — missing or blocked ids become unavailable. */
    fun openDetailById(id: String) {
        val initial = DetailData(routeId = ++nextDetailRouteId)
        detailStack.value = detailStack.value + initial
        detail.value = initial
        val generation = detailSessionGeneration
        val profileId = session.profile.value?.id
        viewModelScope.launch {
            loadDetail(initial.routeId, id, seed = null, generation = generation, profileId = profileId)
        }
        // Its own plays once the title has landed.
        themeSongUrl.value = null
    }

    private fun refreshThemeSong(itemId: String) {
        themeSongUrl.value = null
        if (!themeMusic.value) return
        if (session.offline) return
        val generation = detailSessionGeneration
        val profileId = session.profile.value?.id
        viewModelScope.launch {
            val songs = runCatching { client.themeMedia(itemId) }.getOrNull().orEmpty()
            if (!isCurrentDetailSession(generation, profileId)) return@launch
            val song = songs.firstOrNull() ?: run {
                if (detail.value?.item?.id == itemId) themeSongUrl.value = null
                return@launch
            }
            val url = client.audioStreamUrl(song.id)
            if (isCurrentDetailSession(generation, profileId) && detail.value?.item?.id == itemId) {
                themeSongUrl.value = url
            }
        }
    }

    private fun isCurrentDetailSession(generation: Long, profileId: String?): Boolean =
        generation == detailSessionGeneration && profileId == session.profile.value?.id

    /** Refreshes the visible collection's member row without changing its Detail route. */
    fun retryCollectionMembers() {
        val current = detail.value ?: return
        val id = current.item?.takeIf { it.isCollection }?.id ?: return
        if (!current.membersFailed || current.membersLoading || session.offline) return
        val generation = detailSessionGeneration
        val profileId = session.profile.value?.id
        val stackSize = detailStack.value.size
        val loading = current.copy(membersLoading = true)
        detail.value = loading
        replaceTopDetail(loading)
        viewModelScope.launch {
            val result = fetchCollectionMembers(id)
            if (!isCurrentDetailSession(generation, profileId) ||
                detailStack.value.size != stackSize || detail.value?.item?.id != id
            ) return@launch
            val latest = detail.value ?: return@launch
            if (!latest.membersLoading) return@launch
            val updated = latest.copy(
                members = result.getOrDefault(emptyList()),
                membersFailed = result.isFailure,
                membersLoading = false,
            )
            detail.value = updated
            replaceTopDetail(updated)
        }
    }

    /** Refreshes a failed series season request within the current Detail route. */
    fun retryEpisodes() {
        val current = detail.value ?: return
        val id = current.item?.takeIf { it.isSeries }?.id ?: return
        if (!current.episodesFailed || current.episodesLoading || session.offline) return
        val generation = detailSessionGeneration
        val profileId = session.profile.value?.id
        val stackSize = detailStack.value.size
        val loading = current.copy(episodesLoading = true)
        detail.value = loading
        replaceTopDetail(loading)
        viewModelScope.launch {
            val result = fetchSeriesEpisodes(current.item, serverNow())
            if (!isCurrentDetailSession(generation, profileId) ||
                detailStack.value.size != stackSize || detail.value?.item?.id != id
            ) return@launch
            val latest = detail.value ?: return@launch
            if (!latest.episodesLoading) return@launch
            updateDetail(latest.routeId) { it.withEpisodes(result) }
        }
    }

    private suspend fun fetchCollectionMembers(id: String): Result<List<MediaItem>> = runCatching {
        if (session.offline) return@runCatching savedOffline(downloads.awaitMembers(id))
        val boxSet = MediaItem(id = id, name = "", type = JellyfinItemType.BOX_SET)
        val profileId = session.profile.value?.id
        val members = collections.fetchMembers(boxSet)
        if (session.profile.value?.id == profileId) gate.noteBoxSetMembers(boxSet, members)
        visibleItems(members.filter { !it.isGroup })
    }

    /**
     * The title lands first, then each section as its own request answers, so
     * a slow "similar" query never holds up the episodes.
     */
    private suspend fun loadDetail(
        routeId: Long, id: String, seed: MediaItem?, generation: Long, profileId: String?,
    ) {
        fun land(transform: (DetailData) -> DetailData) {
            if (isCurrentDetailSession(generation, profileId)) updateDetail(routeId, transform)
        }
        val fetchStartedAt = serverNow()
        val answer = askAbout(id)
        val fetched = answer.item
        downloads.awaitLoaded()
        if (!isCurrentDetailSession(generation, profileId)) return
        noteAnswer(id, answer)
        val full = fetched ?: downloads.savedItem(id)?.takeIf { session.offline } ?: seed
        if (full != null) gate.prepare(listOf(full))
        if (!isCurrentDetailSession(generation, profileId)) return
        if (full == null || isBlocked(full) || isRefusal(answer)) {
            if (detail.value?.routeId == routeId) themeSongUrl.value = null
            land { DetailData(unavailable = true, routeId = routeId) }
            return
        }
        val grownUp = session.profile.value?.isGrownUp == true
        if (fetched != null) reconcileResume(listOf(full), fetchStartedAt)
        // Opened unjudged, so its music hasn't been asked for yet.
        val wasUnjudged = detailStack.value.any { it.routeId == routeId && it.item == null }
        land {
            it.copy(
                item = full,
                episodesLoading = full.isSeries,
                membersLoading = full.isCollection,
                people = if (grownUp) full.people ?: emptyList() else emptyList(),
                isFavorite = full.id in favorites.value,
                isPlayed = GridCardState.isPlayed(full),
                loadedOffline = fetched == null && session.offline,
            )
        }
        if (wasUnjudged && detail.value?.routeId == routeId) refreshThemeSong(full.id)
        coroutineScope {
            if (full.isSeries) launch {
                val result = fetchSeriesEpisodes(full, fetchStartedAt)
                land { it.withEpisodes(result) }
            }
            if (full.isCollection) launch {
                val result = fetchCollectionMembers(full.id)
                land {
                    it.copy(
                        members = result.getOrDefault(emptyList()),
                        membersFailed = result.isFailure,
                        membersLoading = false,
                    )
                }
            }
            launch {
                for (ancestorId in DetailHeroArtResolver.ancestorFetchIds(full)) {
                    val ancestor = runCatching { client.item(ancestorId) }.getOrNull() ?: continue
                    if (DetailHeroArtResolver.hasUsableArt(ancestor)) {
                        land { it.copy(heroAncestor = ancestor) }
                        break
                    }
                }
            }
            launch {
                val versions = versions(full)
                val mediaInfo = mediaInfo(full)
                land { it.copy(versions = versions, mediaInfo = mediaInfo) }
            }
            launch {
                val trailers = localTrailers(full)
                land { it.copy(localTrailers = trailers) }
            }
            launch {
                val rows = collectionRows(full)
                land { it.copy(collectionRows = rows) }
            }
            launch {
                val openable = canOpenSeries(full)
                land { it.copy(canOpenSeries = openable) }
            }
            launch {
                val extras = runCatching { client.specialFeatures(full.id) }
                    .getOrDefault(emptyList())
                    .map { gate.playableExtra(it, parent = full) }
                gate.prepare(extras)
                if (isCurrentDetailSession(generation, profileId)) mergeServerResume(visibleItems(extras))
                land { it.copy(extras = visibleItems(extras)) }
            }
            launch {
                val similar = runCatching { client.similar(full.id, 12) }.getOrDefault(emptyList())
                gate.prepare(similar)
                land { it.copy(similar = visibleItems(similar)) }
            }
        }
    }

    /** [series]' visible episodes, with the positions they carry folded in. */
    private suspend fun fetchSeriesEpisodes(series: MediaItem, fetchStartedAt: Instant): Result<List<MediaItem>> {
        val profileId = session.profile.value?.id
        return runCatching {
            if (session.offline) return@runCatching savedOffline(downloads.awaitEpisodes(series.id))
            val episodes = client.episodes(series.id).filter { it.type == JellyfinItemType.EPISODE }
            gate.prepare(listOf(series) + episodes)
            if (session.profile.value?.id == profileId) reconcileResume(episodes, fetchStartedAt)
            visibleItems(episodes)
        }
    }

    /** What is saved of a list no server can give; with nothing saved it is a failure as before. */
    private fun savedOffline(list: List<MediaItem>): List<MediaItem> =
        list.ifEmpty { throw IllegalStateException("Not saved on this TV") }

    /** A series page opens on the season holding the episode Play starts. */
    private fun DetailData.withEpisodes(result: Result<List<MediaItem>>): DetailData {
        val episodes = result.getOrDefault(emptyList())
        return copy(
            episodes = episodes,
            episodesFailed = result.isFailure,
            episodesLoading = false,
            selectedSeasonId = selectedSeasonId
                ?: seriesTarget(episodes)?.parentIndexNumber?.let { SeasonGroup(it, emptyList()).id },
        )
    }

    /** Finished with nobody to tell yet: the open pages say so meanwhile. */
    private fun markWatchedOnOpenPages(id: String) {
        fun List<MediaItem>.marked() = map {
            if (it.id == id) it.copy(userData = (it.userData ?: UserItemData()).copy(played = true, playbackPositionTicks = 0)) else it
        }
        detailStack.value.forEach { page ->
            updateDetail(page.routeId) {
                it.copy(
                    isPlayed = it.isPlayed || it.item?.id == id,
                    episodes = it.episodes.marked(),
                    members = it.members.marked(),
                )
            }
        }
    }

    /**
     * Playback of [played] ended: the page under the player asks again, so
     * Play, the rail's target and the watched marks are the server's.
     */
    private suspend fun refreshOpenDetail(played: MediaItem) {
        val current = detail.value ?: return
        val item = current.item ?: return
        val shown = item.id == played.id || current.episodes.any { it.id == played.id } ||
            current.members.any { it.id == played.id }
        if (!shown || current.isShell || session.offline) return
        val generation = detailSessionGeneration
        val profileId = session.profile.value?.id
        val fetchStartedAt = serverNow()
        val fresh = runCatching { client.item(item.id) }.getOrNull()
        val episodes = if (item.isSeries) fetchSeriesEpisodes(item, fetchStartedAt).getOrNull() else null
        val members = if (item.isCollection) fetchCollectionMembers(item.id).getOrNull() else null
        if (!isCurrentDetailSession(generation, profileId)) return
        if (fresh != null) {
            gate.prepare(listOf(fresh))
            if (!isCurrentDetailSession(generation, profileId)) return
            reconcileResume(listOf(fresh), fetchStartedAt)
        }
        updateDetail(current.routeId) {
            it.copy(
                item = fresh?.takeUnless(::isBlocked) ?: it.item,
                isPlayed = fresh?.let(GridCardState::isPlayed) ?: it.isPlayed,
                episodes = episodes ?: it.episodes,
                members = members ?: it.members,
            )
        }
    }

    /**
     * Change one open Detail page (not blindly the top), so a fast
     * Detail(A)→Detail(B) doesn't drop A's enrichment when it lands second.
     */
    internal fun updateDetail(routeId: Long, transform: (DetailData) -> DetailData) {
        val stack = detailStack.value
        val idx = stack.indexOfLast { it.routeId == routeId }
        if (idx < 0) return
        val updated = transform(stack[idx])
        if (updated == stack[idx]) return
        detailStack.value = stack.toMutableList().also { it[idx] = updated }
        if (idx == stack.lastIndex) detail.value = updated
    }

    fun selectSeason(seasonId: String) {
        val current = detail.value ?: return
        detail.value = current.copy(selectedSeasonId = seasonId)
        detailStack.value = detailStack.value.dropLast(1) + detail.value!!
    }

    fun openGenreGrid(name: String) {
        openGrid(GridSpec(name, GridKind.Genre(name)))
    }

    fun openTagGrid(name: String) {
        openGrid(GridSpec(name, GridKind.Tag(name)))
    }

    fun closeDetail() {
        detailStack.value = detailStack.value.dropLast(1)
        detail.value = detailStack.value.lastOrNull()
        val remaining = detail.value?.item?.id
        if (remaining != null) refreshThemeSong(remaining) else themeSongUrl.value = null
        if (remaining == null) refreshGridIfStale()
    }

    fun toggleFavorite() {
        val current = detail.value ?: return
        val item = current.item ?: return
        if (session.offline) {
            error.value = "Connect to the internet to change Favorites."
            return
        }
        setFavorite(item, !current.isFavorite)
    }

    fun isFavorite(item: MediaItem): Boolean = item.id in favorites.value

    /**
     * Sets a heart from any surface: local at once, then the server. A write
     * the server refuses puts the heart back and says so.
     */
    fun setFavorite(item: MediaItem, favorite: Boolean) {
        if (session.offline) {
            error.value = "Connect to the internet to change Favorites."
            return
        }
        if (isBlocked(item) || isFavorite(item) == favorite) {
            syncDetailFavorites()
            return
        }
        val write = favoritesStore.set(item.id, favorite)
        syncDetailFavorites()
        viewModelScope.launch {
            val accepted = try {
                client.setFavorite(item.id, favorite)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (favoritesStore.settle(write, accepted)) {
                syncDetailFavorites()
                error.value = HomeShelf.favoriteSyncFailed(
                    item.name, kid = session.profile.value?.isGrownUp != true,
                )
            }
        }
    }

    /** Open Detail pages follow the hearts, whoever changed them. */
    private fun syncDetailFavorites() {
        fun sync(data: DetailData): DetailData {
            val favorite = data.item?.id in favorites.value
            return if (data.isFavorite == favorite) data else data.copy(isFavorite = favorite)
        }
        detailStack.value = detailStack.value.map(::sync)
        detail.value = detail.value?.let(::sync)
    }

    /**
     * Grown-up watched toggle — optimistic, cascades over loaded children,
     * clears resume, drops Keep Watching / Next Up cards, then syncs the
     * group id (Jellyfin cascades server-side).
     */
    fun setPlayed(played: Boolean, item: MediaItem? = null, children: List<MediaItem> = emptyList()) {
        if (session.profile.value?.isGrownUp != true) return
        val current = detail.value
        val target = item ?: current?.item ?: return
        if (session.offline) {
            error.value = "Connect to the internet to change Watched status."
            return
        }
        val cascade = when {
            children.isNotEmpty() -> children
            current?.item?.id == target.id && target.isSeries -> current.episodes
            current?.item?.id == target.id && target.isCollection -> current.members
            else -> emptyList()
        }.filter { !it.isGroup }

        val flipped = buildSet {
            add(target.id)
            cascade.forEach { add(it.id) }
        }
        fun mark(item: MediaItem): MediaItem = item.copy(
            userData = (item.userData ?: UserItemData()).copy(
                played = played,
                playbackPositionTicks = if (played) 0 else item.userData?.playbackPositionTicks,
            ),
        )

        if (current != null && current.item?.id == target.id) {
            val updated = current.copy(
                item = current.item?.let(::mark),
                isPlayed = played,
                episodes = current.episodes.map { if (it.id in flipped) mark(it) else it },
                members = current.members.map { if (it.id in flipped) mark(it) else it },
                extras = current.extras.map { if (it.id in flipped) mark(it) else it },
                similar = current.similar.map { if (it.id in flipped) mark(it) else it },
            )
            detail.value = updated
            replaceTopDetail(updated)
        } else if (current != null) {
            val updated = current.copy(
                episodes = current.episodes.map { if (it.id == target.id) mark(it) else it },
                members = current.members.map { if (it.id == target.id) mark(it) else it },
                extras = current.extras.map { if (it.id == target.id) mark(it) else it },
                similar = current.similar.map { if (it.id == target.id) mark(it) else it },
            )
            detail.value = updated
            replaceTopDetail(updated)
        }

        val profileId = session.profile.value?.id
        val previous = WatchedSnapshot(rows.value, continueStates, pendingProgressSync, gridUserData(flipped))
        // Either way: a watched title must not offer Resume, and one marked
        // unwatched to see again must not resume from where it last stopped.
        flipped.forEach(::clearResume)
        if (played) removeFromActivityRows(flipped)
        val optimisticRows = rows.value
        updateGridCopies(flipped, ::mark)
        announce { if (played) markedWatched(target.name) else markedUnwatched(target.name) }

        viewModelScope.launch {
            try {
                client.markPlayed(target.id, played)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                undoPlayed(current, flipped, previous, optimisticRows, profileId)
                return@launch
            }
            refreshHome()
        }
    }

    private class WatchedSnapshot(
        val rows: List<HomeRow>,
        val resume: Map<String, ResumeState>,
        val pending: Map<String, ResumeState>,
        val gridUserData: Map<String, UserItemData?>,
    )

    /** The server refused a watched change: put everything back and say so. */
    private fun undoPlayed(
        before: DetailData?,
        flipped: Set<String>,
        previous: WatchedSnapshot,
        optimisticRows: List<HomeRow>,
        profileId: String?,
    ) {
        if (session.profile.value?.id != profileId) return
        error.value = DetailCopy.WATCHED_SYNC_FAILED
        // A position saved, or rows refreshed, meanwhile are newer than ours.
        continueStates = previous.resume.filterKeys { it in flipped } + continueStates
        saveContinueStates()
        pendingProgressSync = previous.pending.filterKeys { it in flipped } + pendingProgressSync
        savePendingProgressSync()
        if (rows.value === optimisticRows) rows.value = previous.rows
        updateGridCopies(previous.gridUserData.keys) { it.copy(userData = previous.gridUserData[it.id]) }
        if (before == null) return
        val userData = buildMap {
            (listOfNotNull(before.item) + before.episodes + before.members + before.extras + before.similar)
                .filter { it.id in flipped }
                .forEach { put(it.id, it.userData) }
        }
        fun restore(item: MediaItem): MediaItem = if (item.id in userData) item.copy(userData = userData[item.id]) else item
        updateDetail(before.routeId) {
            it.copy(
                item = it.item?.let(::restore),
                isPlayed = before.isPlayed,
                episodes = it.episodes.map(::restore),
                members = it.members.map(::restore),
                extras = it.extras.map(::restore),
                similar = it.similar.map(::restore),
            )
        }
    }

    private fun replaceTopDetail(data: DetailData) {
        if (detailStack.value.isEmpty()) return
        detailStack.value = detailStack.value.dropLast(1) + data
    }

    private fun removeFromActivityRows(ids: Set<String>) {
        rows.value = rows.value.mapNotNull { row ->
            when (row.kind) {
                HomeRowKind.KEEP_WATCHING, HomeRowKind.NEXT_UP -> {
                    val remaining = row.items.filterNot { it.id in ids }
                    if (remaining.isEmpty()) null else row.copy(items = remaining)
                }
                else -> row
            }
        }
    }

    // Playback

    /**
     * The one way in to the player. [startOver] ignores every saved position.
     * What it returns ends when something came of it, and takes it back when
     * cancelled before that; null when it was refused on the spot.
     */
    fun play(item: MediaItem, startOver: Boolean = false): Job? {
        if (gate.isBlockedOutright(item)) {
            error.value = "That one isn't available on this profile."
            return null
        }
        val handingOff = handingOffTo.value?.id == item.id
        return viewModelScope.launch {
            val profileId = session.profile.value?.id
            if (session.offline) {
                downloads.awaitLoaded()
                if (!downloads.canPlayOffline(item)) {
                    if (handingOff) handOffRefused() else error.value = "Connect to the internet to play."
                    return@launch
                }
            }
            gate.prepare(listOf(item))
            // Another profile took over while that ran: this press was theirs.
            if (session.profile.value?.id != profileId) {
                if (handingOff) handOffRefused()
                return@launch
            }
            if (isBlocked(item)) {
                error.value = "That one isn't available on this profile."
                if (handingOff) handOffRefused()
                return@launch
            }
            if (curfewBlocks()) {
                handingOffTo.value = null
                playing.value = null
                curfewBlocked.value = item
                curfewBlockedStartOver = startOver
                announce { curfew }
                return@launch
            }
            busy.value = true
            error.value = null
            try {
                clearPlayerOverlays()
                val spec = resolve(item, startOver = startOver, reconcile = true)
                // Back pressed while the next title was resolving: stay out.
                if (handingOff && handingOffTo.value?.id != item.id) return@launch
                // Asked again: the profile, or its rights, may have changed
                // while the server answered.
                if (session.profile.value?.id == profileId && !isBlocked(spec.item)) {
                    playing.value = spec
                } else if (handingOff) {
                    handOffRefused()
                } else if (session.profile.value?.id == profileId) {
                    error.value = "That one isn't available on this profile."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (session.isAuthFailure(e)) {
                    session.handleAuthFailure()
                } else if (handingOff) {
                    if (e is NotForThisProfileException) handOffRefused() else handOffFailed(item, e)
                } else if (e is NotForThisProfileException) {
                    error.value = "That one isn't available on this profile."
                } else {
                    error.value = "Couldn't play that: ${e.message}"
                }
            } finally {
                busy.value = false
                if (handingOff && handingOffTo.value?.id == item.id) handingOffTo.value = null
            }
        }
    }

    /**
     * Replace the title on screen with [item], through [play] like every
     * other start. The refusals [play] makes up front are made here first, so
     * none of them can leave a dead player behind.
     */
    private fun handOff(item: MediaItem) {
        upNextJob?.cancel()
        upNextJob = null
        upNext.value = null
        clearPlayerTrouble()
        when {
            session.offline && !downloads.canPlayOffline(item) ->
                showPlayerTrouble(PlaybackTrouble(TroubleKind.NETWORK, item))
            isBlocked(item) -> exitPlayer()
            else -> {
                handingOffTo.value = item
                play(item)
            }
        }
    }

    private fun handOffRefused() {
        if (handingOffTo.value == null) return
        handingOffTo.value = null
        exitPlayer()
    }

    /** A title that would not start from inside the player: the player says so. */
    private fun handOffFailed(item: MediaItem, e: Exception) {
        if (handingOffTo.value?.id != item.id || playing.value == null) return
        showPlayerTrouble(PlaybackTrouble(TroubleKind.ofResolveFailure(e), item))
    }

    /**
     * The series around [item] for the player's Episodes panel, in order and
     * already filtered for this profile. Empty for anything but an episode.
     */
    suspend fun playerEpisodes(item: MediaItem): List<MediaItem> {
        val seriesId = item.seriesId?.takeIf { item.type == JellyfinItemType.EPISODE } ?: return emptyList()
        val profileId = session.profile.value?.id
        val fetched = episodesHereOrSaved(seriesId).items
        gate.prepare(fetched)
        if (session.profile.value?.id != profileId) return emptyList()
        return PlayerEpisodes.ordered(visibleItems(fetched))
    }

    private class EpisodeList(val items: List<MediaItem>, val fromServer: Boolean)

    /**
     * A series' episodes, from the server or, when it gives none, those saved
     * on this TV. The caller asks the gate.
     */
    private suspend fun episodesHereOrSaved(seriesId: String): EpisodeList {
        val fetched = if (session.offline) {
            emptyList()
        } else {
            runCatching { client.episodes(seriesId) }.getOrDefault(emptyList())
                .filter { it.type == JellyfinItemType.EPISODE }
        }
        if (fetched.isNotEmpty()) return EpisodeList(fetched, fromServer = true)
        return EpisodeList(downloads.awaitEpisodes(seriesId), fromServer = false)
    }

    /** An Episodes pick or Next episode. A blocked one is refused before anything stops. */
    fun playEpisode(episode: MediaItem) {
        val current = playing.value ?: return
        if (episode.id == current.item.id || handingOffTo.value != null || bedtimeReached.value) return
        viewModelScope.launch {
            gate.prepare(listOf(episode))
            if (isBlocked(episode)) return@launch
            if (playing.value?.item?.id != current.item.id || handingOffTo.value != null) return@launch
            handOff(episode)
        }
    }

    /** "Try again" for a title that failed to start from inside the player. */
    fun retryHandOff(item: MediaItem) = handOff(item)

    fun exitPlayer() {
        handingOffTo.value = null
        if (playing.value != null) {
            clearPlayerOverlays()
            playing.value = null
            refreshHome()
        }
    }

    // Sleep timer / bedtime

    fun setSleepOption(option: SleepTimer.Option) {
        sleepOption = option
        sleepMode.value = SleepTimer.mode(option, java.time.Instant.now())
        announce { sleepTimerSet(option) }
    }

    /** Player tick check — reads the live mode, so no stale captures. */
    fun sleepTimerFired(): Boolean =
        SleepTimer.timedFired(sleepMode.value, java.time.Instant.now())

    /**
     * Timed deadline passed while playing: pause (host) and raise the
     * bedtime panel — do NOT exit. Hardware play/pause resumes.
     */
    fun sleepFired() {
        consumeSleepTimer()
        bedtimeAtEpisodeEnd.value = false
        bedtimeReached.value = true
        announce { bedtime }
    }

    fun consumeSleepTimer() {
        sleepMode.value = SleepTimer.Mode.Off
        sleepOption = SleepTimer.Option.Off
    }

    /** Hardware play/pause while bedtime is up — the sanctioned way back. */
    fun resumeFromBedtime() {
        if (!bedtimeReached.value) return
        bedtimeReached.value = false
        if (bedtimeAtEpisodeEnd.value) {
            bedtimeAtEpisodeEnd.value = false
            exitPlayer()
        }
    }

    /** OK on the bedtime panel: dismiss without resuming. */
    fun dismissBedtime() {
        bedtimeReached.value = false
        if (bedtimeAtEpisodeEnd.value) {
            bedtimeAtEpisodeEnd.value = false
            exitPlayer()
        }
    }

    fun markPlayerStalled(stalled: Boolean) {
        playerStalled.value = stalled
    }

    fun showPlayerTrouble(trouble: PlaybackTrouble) {
        playerTrouble.value = trouble
        markPlayerStalled(true)
    }

    fun clearPlayerTrouble() {
        playerTrouble.value = null
        markPlayerStalled(false)
    }

    /** Re-probes every address of the server. True when one answers. */
    suspend fun serverAnswers(): Boolean {
        session.resolveConnection()
        return !session.offline
    }

    /** Whether the stream at [url] is served from an address no longer in use. */
    fun streamHostChanged(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return true
        return host != client.baseUrl?.host
    }

    /**
     * The player went away without the title ending (the activity was
     * recreated): start again from here, not from where it was resolved.
     */
    fun playerDetached(spec: PlaybackSpec, positionMs: Long) {
        if (playing.value === spec) playing.value = spec.copy(startPositionMs = positionMs)
    }

    /**
     * Network path came back while the stall panel is up — one fresh resolve
     * (Settings / watchdog share this). Auth failures do not auto-retry.
     */
    fun networkBecameReachable(resumeFromMs: Long? = null): Boolean {
        if (!playerStalled.value) return false
        val current = playing.value ?: return false
        val waiting = playerTrouble.value?.item
        clearPlayerTrouble()
        if (waiting != null) handOff(waiting) else freshResolve(resumeFromMs ?: current.startPositionMs)
        return true
    }

    // Viewing ledger — booked on the 10s heartbeat, keyed per
    // server|profile so a parent can read every kid's ledger later.

    private fun ledgerKey(): String? {
        val serverId = session.activeServerId.value ?: return null
        val profileId = session.profile.value?.id ?: return null
        return PersistenceKeys.VIEWING_LEDGER_PREFIX + "$serverId|$profileId"
    }

    fun recordViewingTick(item: MediaItem, positionSec: Double, paused: Boolean) {
        val nowMs = android.os.SystemClock.elapsedRealtime()
        val previous = ledgerLastPosition
        val wallSec = (nowMs - ledgerLastWallMs) / 1000.0
        ledgerLastWallMs = nowMs
        ledgerLastPosition = if (paused) null else positionSec
        if (paused || previous == null) return
        val seconds = ViewingLedger.tickSeconds(previous, positionSec, wallSec)
        if (seconds <= 0) return
        val key = ledgerKey() ?: return
        val now = java.time.Instant.now()
        val ledger = persistence.load(key, ViewingLedger.serializer())
            ?: ViewingLedger()
        ledger.record(seconds, item.id, ViewingLedger.ledgerTitle(item), now)
        ledger.prune(now)
        persistence.save(key, ViewingLedger.serializer(), ledger)
    }

    /**
     * A profile's report from its on-device ledger. This device only —
     * ledgers are local (a kid's iPad watching doesn't show here), which
     * is exactly the iOS behavior.
     */
    fun openViewingReport(user: app.finlet.core.jellyfin.JellyfinUser) {
        val serverId = session.activeServerId.value ?: return
        val key = PersistenceKeys.VIEWING_LEDGER_PREFIX + "$serverId|${user.id}"
        val ledger = persistence.load(key, ViewingLedger.serializer())
            ?: ViewingLedger()
        val now = java.time.Instant.now()
        viewingReport.value = ViewingReport(
            profileName = user.name,
            daily = ledger.dailyTotals(7, now),
            top = ledger.topTitles(10),
        )
    }

    fun closeViewingReport() {
        viewingReport.value = null
    }

    /**
     * End of media. Raises Up Next (or bedtime when the sleep timer
     * suppresses chaining); silent auto-chain is gone — the panel owns it.
     */
    fun playbackEnded() {
        val current = playing.value ?: return
        if (upNext.value != null) {
            // Credits finished under a Skip-credits overlay — cancel means close.
            upNext.value = upNext.value?.copy(returnsToCredits = false)
            return
        }
        val now = java.time.Instant.now()
        if (SleepTimer.suppressesUpNext(sleepMode.value, now)) {
            consumeSleepTimer()
            bedtimeAtEpisodeEnd.value = true
            bedtimeReached.value = true
            announce { bedtimeEpisodeOver }
            return
        }
        viewModelScope.launch {
            val next = nextEpisodeAfter(current.item)
            if (playing.value?.item?.id != current.item.id || handingOffTo.value != null) return@launch
            if (next == null) {
                exitPlayer()
                return@launch
            }
            // The early Up Next landed while this one was looking.
            if (upNext.value != null) {
                upNext.value = upNext.value?.copy(returnsToCredits = false)
                return@launch
            }
            beginUpNextCountdown(next, returnsToCredits = false)
        }
    }

    /**
     * Skip-credits path: start the Up Next countdown over live credits when
     * a next episode exists and sleep timer allows; otherwise invoke
     * [onNoNext] so the host can seek to the segment end.
     */
    fun beginUpNextFromCreditsSkip(onNoNext: () -> Unit = {}) {
        val current = playing.value ?: return onNoNext()
        val now = java.time.Instant.now()
        if (SleepTimer.suppressesUpNext(sleepMode.value, now)) {
            onNoNext()
            return
        }
        viewModelScope.launch {
            val next = nextEpisodeAfter(current.item)
            if (playing.value?.item?.id != current.item.id) return@launch
            if (next == null) {
                onNoNext()
                return@launch
            }
            if (upNext.value != null || bedtimeReached.value || handingOffTo.value != null) return@launch
            beginUpNextCountdown(next, returnsToCredits = true)
        }
    }

    /** The app left the screen: hold the countdown, so nothing chains unseen. */
    fun pauseUpNextCountdown() {
        upNextJob?.cancel()
        upNextJob = null
    }

    fun resumeUpNextCountdown() {
        val pending = upNext.value ?: return
        if (upNextJob == null) beginUpNextCountdown(pending.next, pending.returnsToCredits)
    }

    private fun beginUpNextCountdown(next: MediaItem, returnsToCredits: Boolean) {
        upNextJob?.cancel()
        upNext.value = UpNextState(
            next = next,
            secondsLeft = PlayerChrome.UP_NEXT_COUNTDOWN_SECONDS,
            returnsToCredits = returnsToCredits,
        )
        announce { upNext(next, PlayerChrome.UP_NEXT_COUNTDOWN_SECONDS) }
        upNextJob = viewModelScope.launch {
            while (true) {
                delay(1_000)
                val current = upNext.value ?: return@launch
                if (current.secondsLeft > 1) {
                    upNext.value = current.copy(secondsLeft = current.secondsLeft - 1)
                } else {
                    upNext.value = current.copy(secondsLeft = 0)
                    playUpNextNow()
                    return@launch
                }
            }
        }
    }

    /** Countdown finished or "Play now". */
    fun playUpNextNow() {
        val pending = upNext.value ?: return
        upNextJob?.cancel()
        upNextJob = null
        upNext.value = null
        val now = java.time.Instant.now()
        if (SleepTimer.suppressesUpNext(sleepMode.value, now)) {
            consumeSleepTimer()
            bedtimeAtEpisodeEnd.value = true
            bedtimeReached.value = true
            announce { bedtimeEpisodeOver }
            return
        }
        if (isBlocked(pending.next)) {
            exitPlayer()
            return
        }
        if (curfewBlocks()) {
            exitPlayer()
            curfewBlocked.value = pending.next
            announce { curfew }
            return
        }
        handOff(pending.next)
    }

    fun cancelUpNext() {
        val viaSkip = upNext.value?.returnsToCredits == true
        upNextJob?.cancel()
        upNextJob = null
        upNext.value = null
        if (!viaSkip) exitPlayer()
    }

    /**
     * Next playable episode when autoplay is on: the first one after [item]
     * that this profile may watch. Null suppresses Up Next (close instead).
     */
    suspend fun nextEpisodeAfter(item: MediaItem): MediaItem? {
        if (item.type != JellyfinItemType.EPISODE || item.seriesId == null) return null
        if (!autoPlayNextEnabled(item.seriesId!!)) return null
        val list = episodesHereOrSaved(item.seriesId!!)
        gate.prepare(list.items)
        val following = PlayerEpisodes.following(item, list.items)
        // The server is there and only this answer is missing: the saved ones
        // may have gaps it would have filled.
        if (!list.fromServer && !session.offline) {
            return following.firstOrNull()?.takeIf { !isBlocked(it) && PlayerEpisodes.isNextNumber(item, it) }
        }
        return following.firstOrNull { !isBlocked(it) && (!session.offline || downloads.isPlayableHere(it)) }
    }

    /**
     * Watchdog rung 3: throw the session away and re-resolve from the
     * server, resuming where the stalled player left off. [stepDown] (the
     * watchdog's own call, not Retry or a network return) also drops the
     * stream one [app.finlet.core.jellyfin.BitrateLadder] rung: a stall that
     * needs a fresh resolve is most often a link that can't carry the stream.
     */
    fun freshResolve(resumeFromMs: Long, stepDown: Boolean = false, reprobe: Boolean = true) {
        val current = playing.value ?: return
        if (stepDown) {
            streamOverrides.stepDown(current.item.id, client.maxStreamingBitrate)?.let { (from, to) ->
                PlaybackDiagnostics.shared.record(
                    PlaybackDiagKind.INTERVENTION,
                    "bitrate cap ${from / 1_000_000} → ${to / 1_000_000} Mbps",
                )
            }
        }
        viewModelScope.launch {
            try {
                // The address the stream came from may be the one that died.
                if (reprobe) session.resolveConnection()
                val fresh = resolve(current.item).copy(startPositionMs = resumeFromMs)
                // Left, or moved on to another title, while this was resolving.
                if (playing.value?.item?.id != current.item.id) return@launch
                clearPlayerTrouble()
                playing.value = fresh
            } catch (e: Exception) {
                if (session.isAuthFailure(e)) {
                    session.handleAuthFailure()
                } else if (playing.value?.item?.id == current.item.id) {
                    showPlayerTrouble(PlaybackTrouble(TroubleKind.ofResolveFailure(e)))
                }
            }
        }
    }

    /**
     * Uploads the diagnostics ring. [fromSettings] bypasses the 5-minute
     * auto-upload rate limit (explicit parent action always goes out).
     */
    fun uploadPlaybackLog(fromSettings: Boolean = false) {
        viewModelScope.launch {
            val now = logClockMs()
            val last = lastLogUploadMs
            if (!fromSettings && last != null &&
                now - last < logUploadMinIntervalMs
            ) {
                return@launch
            }
            if (!fromSettings) lastLogUploadMs = now
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(java.util.Date())
            val context = if (fromSettings) {
                "manual upload from Settings, Android TV"
            } else {
                "manual upload, Android TV"
            }
            val report = PlaybackDiagnostics.shared.report(context)
            runCatching {
                client.uploadClientLog("finlet-playback-$stamp.log", report)
            }
        }
    }

    // Track preferences — remembered LANGUAGES (indexes are per-file),
    // user-scoped like iOS.

    private fun trackPrefsKey(): String? {
        val serverId = session.activeServerId.value ?: return null
        val profileId = session.profile.value?.id ?: return null
        return PersistenceKeys.userKey(
            PersistenceKeys.TRACK_PREFERENCES, serverId, profileId
        )
    }

    private fun currentTrackPreferences(): TrackPreferences {
        val loaded = trackPrefsKey()?.let {
            persistence.load(it, TrackPreferences.serializer())
        } ?: TrackPreferences()
        trackPreferences.value = loaded
        return loaded
    }

    private fun saveTrackPreferences(prefs: TrackPreferences) {
        trackPreferences.value = prefs
        trackPrefsKey()?.let {
            persistence.save(it, TrackPreferences.serializer(), prefs)
        }
    }

    // Versions of one title (2D / 3D …), per profile. The API other code uses
    // is in VersionsApi.kt.

    private fun loadPreferredVersions() {
        preferredVersions.value = homeUserKey(PersistenceKeys.PREFERRED_VERSIONS)
            ?.let { persistence.load(it, settingsSerializer) } ?: emptyMap()
    }

    internal fun savePreferredVersions(next: Map<String, String>) {
        preferredVersions.value = next
        homeUserKey(PersistenceKeys.PREFERRED_VERSIONS)?.let {
            persistence.save(it, settingsSerializer, next)
        }
    }

    /** Audio pick from the player panel: remember the language, re-resolve. */
    fun selectAudioTrack(index: Int, positionMs: Long) {
        val current = playing.value ?: return
        val language = current.audioOptions.firstOrNull { it.index == index }?.languageCode
        saveTrackPreferences(currentTrackPreferences().rememberingAudioLanguage(language))
        reResolveWithTracks(
            audio = index,
            subtitle = current.subtitleOptions.firstOrNull { it.selected }?.index,
            positionMs = positionMs,
        )
    }

    /** Subtitle pick; null = explicit off (remembered so chains keep it). */
    fun selectSubtitleTrack(index: Int?, positionMs: Long) {
        val current = playing.value ?: return
        val prefs = currentTrackPreferences()
        if (index == null) {
            saveTrackPreferences(prefs.rememberingSubtitleLanguage(null, explicitOff = true))
        } else {
            val language = current.subtitleOptions
                .firstOrNull { it.index == index }?.languageCode
            saveTrackPreferences(prefs.rememberingSubtitleLanguage(language))
        }
        reResolveWithTracks(
            audio = current.audioOptions.firstOrNull { it.selected }?.index,
            subtitle = index ?: TrackSelection.SUBTITLE_STREAM_OFF,
            positionMs = positionMs,
        )
    }

    /**
     * The player could not decode the file. If it was direct-played, ask
     * the server once for a stream it packages itself (remux or transcode)
     * and resume at [positionMs]. Returns false when this was not a
     * direct-play failure, or the title already fell back once; the caller
     * then leaves recovery to the watchdog.
     */
    fun directPlayRejected(positionMs: Long): Boolean {
        val current = playing.value ?: return false
        // A saved file that won't play has nothing to fall back to with no server.
        if (current.local != null && session.offline) return false
        if (!streamOverrides.noteDirectPlayRejected(current.item.id, current.reportContext.playMethod)) {
            return false
        }
        PlaybackDiagnostics.shared.record(
            PlaybackDiagKind.RESOLVE,
            "direct play rejected; retrying as a server stream",
        )
        freshResolve(positionMs.takeIf { it > 1_000 } ?: current.startPositionMs, reprobe = false)
        return true
    }

    private fun reResolveWithTracks(audio: Int?, subtitle: Int?, positionMs: Long) {
        val current = playing.value ?: return
        viewModelScope.launch {
            try {
                val fresh = resolve(current.item, audio, subtitle)
                    .copy(startPositionMs = positionMs)
                if (playing.value?.item?.id != current.item.id) return@launch
                playing.value = fresh
            } catch (e: Exception) {
                if (session.isAuthFailure(e)) {
                    session.handleAuthFailure()
                } else {
                    error.value = "Couldn't switch tracks: ${e.message}"
                }
            }
        }
    }

    /**
     * [item] with the rating the server gives it now, for the gate's last look
     * before it plays: the card in hand may be older than a re-rating. An
     * extra has none of its own and keeps the one its title lent it.
     */
    private fun reRated(item: MediaItem, fresh: MediaItem?): MediaItem = when {
        fresh == null -> item
        !fresh.officialRating.isNullOrBlank() -> item.copy(officialRating = fresh.officialRating, ratingLentBy = null)
        fresh.type == JellyfinItemType.MOVIE -> item.copy(officialRating = null)
        // A home video that lost its rating has none; an extra's was never its own.
        fresh.type == JellyfinItemType.VIDEO && item.ratingLentBy == null -> item.copy(officialRating = null)
        else -> item
    }

    /** What the server says about one title. [item] is null when it gave none. */
    private class Answer(val item: MediaItem?, val refused: Boolean)

    private suspend fun askAbout(id: String): Answer = try {
        Answer(client.item(id), refused = false)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Anything else says nothing about the title.
        Answer(null, refused = e is JellyfinException.Http && (e.status == 403 || e.status == 404))
    }

    /** For a kid, a title the server won't show is as blocked as one rated too high. */
    private fun isRefusal(answer: Answer): Boolean = answer.refused && gate.activeCap != null

    private fun noteAnswer(id: String, answer: Answer) {
        if (answer.item != null || answer.refused) downloads.noteAnswer(id, shown = answer.item != null)
        videoStore.noteAnswer(id, answer.item, refusal = isRefusal(answer))
    }

    /** The server refuses this kid the title, or did when it was last asked. */
    private class NotForThisProfileException : IllegalStateException("Not for this profile")

    /**
     * Minimal cousin of the iOS resolve ladder: a series resolves to its
     * next-up (else first) episode; direct play wins, else the server's
     * TranscodingUrl. Explicit [audioIndex]/[subtitleIndex] come from the
     * player's track panel; with neither, the profile's remembered track
     * languages are re-applied (one extra PlaybackInfo round-trip, the iOS
     * subtitle re-request convention — a subtitle index disables direct
     * play so the server delivers it via HLS).
     */
    private suspend fun resolve(
        item: MediaItem,
        audioIndex: Int? = null,
        subtitleIndex: Int? = null,
        startOver: Boolean = false,
        reconcile: Boolean = false,
    ): PlaybackSpec = coroutineScope {
        val fetchStartedAt = serverNow()
        val target = when {
            item.type == JellyfinItemType.SERIES -> {
                val episodes = episodesHereOrSaved(item.id)
                val all = episodes.items
                gate.prepare(listOf(item) + all)
                // "Played" ends a position only when the server has just said it.
                if (episodes.fromServer) reconcileResume(all, fetchStartedAt) else mergeServerResume(all)
                seriesTarget(visibleItems(all)) ?: throw IllegalStateException("No playable episode")
            }
            item.type == JellyfinItemType.BOX_SET -> {
                val fetched = if (session.offline) {
                    emptyList()
                } else {
                    runCatching { collections.fetchMembers(item) }.getOrDefault(emptyList())
                }
                val members = fetched.ifEmpty { downloads.awaitMembers(item.id) }
                    .filter { !it.isGroup }
                    .let(::visibleItems)
                DetailPlayTargets.collectionPlayTarget(members)
                    ?: throw IllegalStateException("No playable title in this collection")
            }
            else -> item
        }

        // The card in hand can be hours old: ask what the server has now,
        // alongside PlaybackInfo, so a title finished on the iPad since
        // doesn't resume here. Never worth holding playback up for.
        // Always asked when a kid is about to play: the server may refuse it.
        val profileId = session.profile.value?.id
        val isKid = gate.activeCap != null
        val fresh = if (reconcile && !session.offline && (isKid || (!startOver && target === item))) {
            async { withTimeoutOrNull(FRESH_ITEM_TIMEOUT_MILLIS) { askAbout(target.id) } }
        } else {
            null
        }
        suspend fun awaitFresh(): MediaItem? {
            val answer = fresh?.await() ?: return null
            // Another profile took over while that ran: the answer wasn't for them.
            if (session.profile.value?.id != profileId) return null
            noteAnswer(target.id, answer)
            if (isRefusal(answer)) throw NotForThisProfileException()
            return answer.item
        }

        val deviceProfile = streamOverrides.profile(
            target.id,
            client.maxStreamingBitrate,
            deviceProfileFactory,
        )
        // A saved file comes before anything the server offers, with or without
        // it; only a file this device failed to play gives way to a stream.
        val copy = downloads.playableCopy(target)?.takeUnless { streamOverrides.serverStreamOnly && !session.offline }
        if (copy != null) {
            val freshItem = awaitFresh()
            if (downloads.isRefused(copy)) throw NotForThisProfileException()
            // A kid who was never shown it gets it from the server or not at all.
            if (!downloads.isCopyWithheld(copy)) {
                return@coroutineScope localSpec(
                    target, copy, freshItem, audioIndex, subtitleIndex,
                    startPositionMs(target, freshItem, startOver, fetchStartedAt),
                )
            }
        }
        if (session.offline) throw JellyfinException.NotConnected()

        var requestedAudio = audioIndex
        var requestedSubtitle = subtitleIndex
        // The version this profile chose (2D / 3D), asked for here rather
        // than by each caller so every play path agrees on it.
        var sourceId = chosenVersion(target)
        var info = client.playbackInfo(
            target.id,
            audioStreamIndex = requestedAudio,
            subtitleStreamIndex = requestedSubtitle,
            profile = deviceProfile,
            mediaSourceId = sourceId,
        )
        if (sourceId != null && info.mediaSources.none { it.id == sourceId }) {
            // Version ids change (a server update, a rescan), and asked for
            // one it no longer has the server answers with NO sources. Forget
            // the dead choice and play the default.
            forgetVersion(target.id)
            sourceId = null
            info = client.playbackInfo(
                target.id,
                audioStreamIndex = requestedAudio,
                subtitleStreamIndex = requestedSubtitle,
                profile = deviceProfile,
            )
        }
        var source = MediaVersions.select(info.mediaSources, sourceId)
            ?: throw IllegalStateException("The server offered no media source")

        if (audioIndex == null && subtitleIndex == null) {
            // Language memory: re-request only when the remembered languages
            // actually map onto this source's streams.
            val streams = source.mediaStreams.orEmpty()
            val preferred = TrackSelection.preferredTrackIndexes(
                audioTracks = streams.filter { it.type == "Audio" }.map {
                    TrackChoice(it.index ?: -1, it.language, it.isDefault ?: false)
                },
                subtitleTracks = streams.filter { it.type == "Subtitle" }.map {
                    TrackChoice(it.index ?: -1, it.language, it.isDefault ?: false)
                },
                preferences = currentTrackPreferences(),
            )
            if (preferred.audio != null || preferred.subtitle != null) {
                requestedAudio = preferred.audio
                requestedSubtitle = preferred.subtitle
                info = client.playbackInfo(
                    target.id,
                    audioStreamIndex = requestedAudio,
                    subtitleStreamIndex = requestedSubtitle,
                    profile = deviceProfile,
                    mediaSourceId = sourceId,
                )
                source = MediaVersions.select(info.mediaSources, sourceId)
                    ?: throw IllegalStateException("The server offered no media source")
            }
        }

        // The ported iOS ladder: directPlay → directStream (remux) → transcode.
        // (localFile, the rung above, was tried first.)
        val (url, mime, method) = when (PlaybackSelector.classify(source)) {
            PlaybackMethod.DIRECT_PLAY ->
                Triple(
                    client.streamUrl(target.id, source.id, source.container)
                        ?: throw IllegalStateException("No stream URL"),
                    null,
                    "DirectPlay",
                )
            PlaybackMethod.DIRECT_STREAM ->
                Triple(
                    client.resolveServerPath(source.transcodingUrl!!)
                        ?: throw IllegalStateException("No remux URL"),
                    MimeTypes.APPLICATION_M3U8,
                    "DirectStream",
                )
            else ->
                Triple(
                    client.resolveServerPath(
                        source.transcodingUrl
                            ?: throw IllegalStateException("The server offered no playback path")
                    ) ?: throw IllegalStateException("No transcode URL"),
                    MimeTypes.APPLICATION_M3U8,
                    "Transcode",
                )
        }

        PlaybackDiagnostics.shared.beginSession("item=${target.name} method=$method")
        PlaybackDiagnostics.shared.record(
            PlaybackDiagKind.RESOLVE,
            "$method container=${source.container ?: "?"}",
        )

        val freshItem = awaitFresh()
        val startMs = startPositionMs(target, freshItem, startOver, fetchStartedAt)

        // The panel's track lists, with the delivered selection marked.
        val streams = source.mediaStreams.orEmpty()
        val audioStreams = streams.filter { it.type == "Audio" }
        val subtitleStreams = streams.filter {
            it.type == "Subtitle" && it.deliveryMethod != "Drop"
        }
        val defaultAudio = (audioStreams.firstOrNull { it.isDefault == true }
            ?: audioStreams.firstOrNull())?.index
        val selectedAudio = requestedAudio ?: defaultAudio
        val selectedSubtitle = requestedSubtitle?.takeIf { it >= 0 }

        fun label(stream: app.finlet.core.jellyfin.MediaSourceInfo.MediaStream, n: Int) =
            stream.displayTitle ?: stream.title ?: stream.language ?: "Track $n"

        PlaybackSpec(
            item = reRated(target, freshItem),
            url = url,
            mimeType = mime,
            startPositionMs = startMs,
            reportContext = PlaybackReportContext(
                playSessionId = info.playSessionId,
                mediaSourceId = source.id,
                playMethod = method,
            ),
            audioOptions = audioStreams.mapIndexed { n, s ->
                TrackOption(
                    index = s.index ?: -1,
                    label = label(s, n + 1),
                    languageCode = s.language,
                    selected = s.index == selectedAudio,
                )
            },
            subtitleOptions = subtitleStreams.mapIndexed { n, s ->
                TrackOption(
                    index = s.index ?: -1,
                    label = label(s, n + 1),
                    languageCode = s.language,
                    selected = s.index == selectedSubtitle,
                )
            },
            subtitlesOn = selectedSubtitle != null,
        )
    }

    /**
     * Resume from local continueStates (newer-wins merged) when meaningful
     * (>5s in, <95% done); fall back to the item's UserData.
     */
    private fun startPositionMs(
        target: MediaItem,
        freshItem: MediaItem?,
        startOver: Boolean,
        fetchStartedAt: Instant,
    ): Long {
        when {
            startOver -> clearResume(target.id, keepFinish = true)
            freshItem != null -> reconcileResume(listOf(freshItem), fetchStartedAt)
            else -> mergeServerResume(listOf(target))
        }
        val localResume = continueStates[target.id]
        val positionSec = when {
            startOver -> 0.0
            localResume != null -> localResume.positionSeconds
            else -> JellyfinTicks.seconds((freshItem ?: target).userData?.playbackPositionTicks ?: 0)
        }
        val runtimeSec = localResume?.durationSeconds?.takeIf { it > 0 }
            ?: target.runTimeTicks?.let { JellyfinTicks.seconds(it) }
            ?: 0.0
        return if (ResumeRule.resumes(positionSec, runtimeSec)) (positionSec * 1000).toLong() else 0L
    }

    /**
     * Playback of the copy saved on this TV. [play] asks the gate about the
     * item this returns: the server's latest rating when there is one, else
     * whichever of the card's and the record's the gate would refuse.
     */
    private fun localSpec(
        target: MediaItem,
        saved: DownloadRecord,
        freshItem: MediaItem?,
        audioIndex: Int?,
        subtitleIndex: Int?,
        startMs: Long,
    ): PlaybackSpec {
        val file = downloads.videoFile(saved) ?: throw IllegalStateException("The saved file is gone")
        val preferred = if (audioIndex == null && subtitleIndex == null) {
            TrackSelection.preferredTrackIndexes(
                audioTracks = saved.audio.map { TrackChoice(it.index, it.language, it.isDefault) },
                subtitleTracks = saved.subtitles.map { TrackChoice(it.index, it.language, it.isDefault) },
                preferences = currentTrackPreferences(),
            )
        } else {
            null
        }
        val audio = saved.audio.firstOrNull { it.index == (audioIndex ?: preferred?.audio) }
        val subtitle = saved.subtitles.firstOrNull { it.index == (subtitleIndex ?: preferred?.subtitle) }
        val shownAudio = audio ?: saved.audio.firstOrNull { it.isDefault } ?: saved.audio.firstOrNull()
        val sidecars = saved.subtitles.mapNotNull { track ->
            val path = downloads.subtitleFile(saved, track.index)?.path ?: return@mapNotNull null
            LocalSubtitle(track.index, path, track.format.orEmpty(), track.language, track.label)
        }
        // The panel offers only what is really there.
        val offered = saved.subtitles.filter { it.ordinal != null || sidecars.any { file -> file.index == it.index } }
        val method = PlaybackMethod.LOCAL_FILE.reportPlayMethod
        PlaybackDiagnostics.shared.beginSession("item=${target.name} method=LocalFile")
        PlaybackDiagnostics.shared.record(PlaybackDiagKind.RESOLVE, "LocalFile quality=${saved.quality.name}")
        return PlaybackSpec(
            item = if (freshItem == null && isBlocked(saved.item)) {
                saved.item
            } else {
                reRated(target, freshItem).let {
                    it.copy(
                        chapters = it.chapters ?: saved.item.chapters,
                        // The card may say nothing of how long it is, and a finish is judged by that.
                        runTimeTicks = it.runTimeTicks ?: freshItem?.runTimeTicks ?: saved.item.runTimeTicks,
                    )
                }
            },
            url = file.toURI().toString(),
            mimeType = null,
            startPositionMs = startMs,
            reportContext = PlaybackReportContext(mediaSourceId = saved.mediaSourceId ?: target.id, playMethod = method),
            audioOptions = saved.audio.map { TrackOption(it.index, it.label, it.language, it.index == shownAudio?.index) },
            subtitleOptions = offered.map { TrackOption(it.index, it.label, it.language, it.index == subtitle?.index) },
            subtitlesOn = subtitle != null && offered.any { it.index == subtitle.index },
            local = LocalPlayback(
                audioOrdinal = audio?.ordinal,
                audioLanguage = audio?.language,
                subtitleOrdinal = subtitle?.ordinal,
                subtitleLanguage = subtitle?.language,
                subtitleFileIndex = subtitle?.index?.takeIf { wanted -> sidecars.any { it.index == wanted } },
                subtitles = sidecars,
                segments = saved.segments,
            ),
        )
    }
}
