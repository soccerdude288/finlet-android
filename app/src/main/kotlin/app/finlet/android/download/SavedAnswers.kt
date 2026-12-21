package app.finlet.android.download

import app.finlet.android.session.SessionStore
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.DownloadsLogic
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * What the server last said to the ACTIVE profile about the titles saved on
 * this TV: shown, or left out (re-rated past their own limit, a blocked tag,
 * gone). Kept on disk per server and profile, because the file is here
 * whatever the server thinks. A title a kid was never answered for is as
 * hidden as one they were refused.
 */
class SavedAnswers(
    private val persistence: PersistenceStore,
    private val session: SessionStore,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    private val serializer = MapSerializer(String.serializer(), Boolean.serializer())
    private var held: Pair<String, Map<String, Boolean>>? = null
    private var generation = 0
    private var loading: Pair<String, Int>? = null
    private val changes = MutableStateFlow(0)

    /** Moves whenever an answer did, or was read. */
    val revision: StateFlow<Int> = changes.asStateFlow()

    private fun key(): String? {
        val server = session.activeServerId.value ?: return null
        val profile = session.profile.value?.id ?: return null
        return key(server, profile)
    }

    private fun key(serverId: String, profileId: String) =
        PersistenceKeys.userKey(PersistenceKeys.SAVED_ANSWERS, serverId, profileId)

    private fun load(key: String): Map<String, Boolean> = persistence.load(key, serializer) ?: emptyMap()

    /** Read on Main, so never the file: until that is read, nothing was answered. */
    private fun current(): Map<String, Boolean> {
        val (key, started) = synchronized(this) {
            val key = key() ?: return emptyMap()
            held?.let { (owner, answers) -> if (owner == key) return answers }
            if (loading == key to generation) return emptyMap()
            loading = key to generation
            key to generation
        }
        scope.launch { read(key, started) }
        return emptyMap()
    }

    /** The active profile's answers are in memory. */
    suspend fun ready() {
        val (key, started) = synchronized(this) {
            val key = key() ?: return
            if (held?.first == key) return
            loading = key to generation
            key to generation
        }
        read(key, started)
    }

    private suspend fun read(key: String, started: Int) {
        val stored = withContext(io) { load(key) }
        synchronized(this) {
            // Whoever is in by now, or what was dropped meanwhile, is read again when asked for.
            if (loading == key to started) loading = null
            if (started != generation || key != key() || held?.first == key) return
            held = key to stored
        }
        changes.value++
    }

    /** Null = never asked, or asked and not answered. */
    fun of(id: String): Boolean? = current()[id]

    fun shows(record: DownloadRecord): Boolean {
        val answers = current()
        return DownloadsLogic.judgedBy(record).all { answers[it] == true }
    }

    fun refuses(record: DownloadRecord): Boolean {
        val answers = current()
        return DownloadsLogic.judgedBy(record).any { answers[it] == false }
    }

    /**
     * [answers] for the active profile, each from the server being asked for
     * that very title: a list says too little ([SavedTitles.askEach]). Of the
     * rest, what [keep] says still matters stays.
     */
    fun note(answers: Map<String, Boolean>, keep: (String) -> Boolean = { true }) {
        synchronized(this) {
            val key = key() ?: return
            val before = held?.takeIf { it.first == key }?.second ?: load(key)
            val next = before.filterKeys(keep) + answers
            held = key to next
            if (next == before) return
            persistence.save(key, serializer, next)
        }
        changes.value++
    }

    /** What [profileId] was answered, whoever is in. Reads the file. */
    fun stored(serverId: String, profileId: String): Map<String, Boolean> = synchronized(this) {
        val key = key(serverId, profileId)
        held?.takeIf { it.first == key }?.second ?: load(key)
    }

    /** [answers] to [profileId], whoever is in. What they were answered themselves stands. */
    fun fillIn(serverId: String, profileId: String, answers: Map<String, Boolean>) {
        synchronized(this) {
            val key = key(serverId, profileId)
            val before = stored(serverId, profileId)
            val next = answers + before
            if (next == before) return
            if (held?.first == key) held = key to next
            persistence.save(key, serializer, next)
        }
        changes.value++
    }

    /** The session ended, or its rights changed: nothing held in memory may stand for the next. */
    fun drop() {
        synchronized(this) {
            held = null
            generation++
        }
        changes.value++
    }

    /** The active profile is another kind of viewer now: what it was shown before says nothing. */
    fun forget() {
        synchronized(this) {
            key()?.let(persistence::remove)
            held = null
            generation++
        }
        changes.value++
    }
}
