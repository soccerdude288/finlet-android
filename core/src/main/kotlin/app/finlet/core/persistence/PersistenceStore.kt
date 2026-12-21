package app.finlet.core.persistence

import java.io.File
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/**
 * One JSON file per key under a root directory — the Android cousin of the
 * iOS `PersistenceStore`. Android's app-internal storage is not evicted the
 * way tvOS Application Support is, so the iOS Keychain-mirror hack is
 * deliberately absent here.
 *
 * Key conventions (shared with iOS):
 * - global keys: "servers", "activeServerID", "profile", "settings", …
 * - per-user keys: "<base>.<serverID>|<profileID>"
 * - prefix families: "viewingLedger.<serverID>|<profileID>"
 */
class PersistenceStore(
    private val root: File,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    },
) {

    init {
        root.mkdirs()
    }

    private fun fileFor(key: String) = File(root, "$key.json")

    fun <T> save(key: String, serializer: KSerializer<T>, value: T) {
        val target = fileFor(key)
        val tmp = File(root, "$key.json.tmp")
        runCatching {
            tmp.writeText(json.encodeToString(serializer, value))
            if (!tmp.renameTo(target)) {
                // Rename can fail across some filesystems; fall back to copy.
                target.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    fun <T> load(key: String, serializer: KSerializer<T>): T? {
        val file = fileFor(key)
        if (!file.exists()) return null
        return runCatching { json.decodeFromString(serializer, file.readText()) }.getOrNull()
    }

    fun remove(key: String) {
        fileFor(key).delete()
    }

    fun removeAll(keyPrefix: String) {
        root.listFiles()?.forEach { file ->
            if (file.name.startsWith(keyPrefix) && file.name.endsWith(".json")) {
                file.delete()
            }
        }
    }

    fun exists(key: String): Boolean = fileFor(key).exists()
}

/** Key names shared with the iOS app's PersistenceKeys. */
object PersistenceKeys {
    const val SERVERS = "servers"
    const val ACTIVE_SERVER_ID = "activeServerID"
    const val PROFILE = "profile"
    const val CACHED_USERS = "cachedUsers"
    const val SETTINGS = "settings"
    const val KID_RATINGS = "kidRatings"
    const val KID_CURFEWS = "kidCurfews"
    /**
     * Global map of `profileId → HomeRowCuration.encodedString()`, matching
     * iOS's `[profileID: HomeRowCuration]` under the same key. (Earlier
     * Android builds briefly used per-user string keys; the Phase 5+ editor
     * must write this map shape.)
     */
    const val HOME_ROW_CURATIONS = "homeRowCurations"
    const val AVATAR_CHARACTERS = "avatarCharacters"
    const val AVATAR_ICON_IDS = "avatarIconIds"
    /** Profiles whose newest pick the server hasn't taken yet. */
    const val AVATAR_UNSENT = "avatarUnsent"
    const val LOCKED_PROFILES = "lockedProfiles"

    // Per-user bases (suffix ".<serverID>|<profileID>")
    const val FAVORITES = "favorites"
    /** Server hearts at the last sync, the base of the three-way merge. */
    const val SERVER_FAVORITES_BASELINE = "serverFavoritesBaseline"
    /** Chosen version per title: item id -> media source id. */
    const val PREFERRED_VERSIONS = "preferredVersions"
    const val AUTO_NEXT = "autoNext"
    const val CONTINUE_STATES = "continueStates"
    const val PENDING_PROGRESS_SYNC = "pendingProgressSync"
    const val TRACK_PREFERENCES = "trackPreferences"
    const val PROFILE_AUTOPLAY_NEXT = "profileAutoplayNext"
    const val PLAYBACK_RATE = "playbackRate"
    /** Grid key -> how that grid is sorted and filtered. */
    const val GRID_ARRANGEMENTS = "gridArrangements"
    const val RECENT_SEARCHES = "search_recent"
    /** What the server last said this profile has watched of the titles saved on this TV. */
    const val SAVED_WATCH_STATE = "savedWatchState"
    /** Which of the saved titles the server shows this profile, and which it left out. */
    const val SAVED_ANSWERS = "savedAnswers"
    const val CACHED_HOME_ROWS = "cachedHomeRows"
    const val CACHED_VIEWS = "cachedViews"
    const val CACHED_FILTERS = "cachedFilters"

    /** Per server (suffix ".<serverID>"): series id -> rating, "" = known unrated. */
    const val SERIES_RATINGS = "seriesRatings"

    const val VIEWING_LEDGER_PREFIX = "viewingLedger."

    fun userKey(base: String, serverId: String, profileId: String) =
        "$base.$serverId|$profileId"
}
