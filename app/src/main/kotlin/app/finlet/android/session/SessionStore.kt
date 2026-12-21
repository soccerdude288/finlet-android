package app.finlet.android.session

import app.finlet.android.data.JellyfinApi
import app.finlet.android.data.SecureStore
import app.finlet.core.connection.AddressType
import app.finlet.core.connection.ConnectionProbing
import app.finlet.core.connection.ConnectionResolver
import app.finlet.core.connection.DiscoveredServer
import app.finlet.core.connection.ServerAddress
import app.finlet.core.connection.ServerDiscovery
import app.finlet.core.connection.ServerRecord
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The auth/connection spine — a faithful port of the corresponding half of
 * the iOS `AppStore` (multi-address failover, auto-recovery backoff, the
 * profile-entry rules, Quick Connect with generation guards). Content
 * loading lives elsewhere; [onSessionEntered]/[onBackOnline] are the hooks
 * the content layer plugs into.
 *
 * PIN/math-gate verification is delegated to [ParentGate] so the parental
 * package can be wired in without touching the session rules.
 */
interface ParentGate {
    /** Whether a parent PIN exists for this server. */
    fun pinIsSet(serverId: String): Boolean

    /** Verify; implementations handle lockout bookkeeping. */
    fun verifyPin(serverId: String, pin: String): Boolean

    fun setPin(serverId: String, pin: String): Boolean
    fun clearPin(serverId: String)
    fun pinSetupDeclined(serverId: String): Boolean
    fun declinePinSetup(serverId: String)
    fun registerMathAttempt(serverId: String, correct: Boolean): Boolean
    fun lockoutRemainingMillis(serverId: String): Long
}

/** Until the parental package is wired in: no PIN configured anywhere. */
object NoParentGate : ParentGate {
    override fun pinIsSet(serverId: String) = false
    override fun verifyPin(serverId: String, pin: String) = false
    override fun setPin(serverId: String, pin: String) = false
    override fun clearPin(serverId: String) = Unit
    override fun pinSetupDeclined(serverId: String) = false
    override fun declinePinSetup(serverId: String) = Unit
    override fun registerMathAttempt(serverId: String, correct: Boolean) = correct
    override fun lockoutRemainingMillis(serverId: String) = 0L
}

sealed interface QuickConnectPhase {
    data object Idle : QuickConnectPhase
    data object Starting : QuickConnectPhase
    data class WaitingForApproval(val code: String) : QuickConnectPhase
    data class Failed(val message: String) : QuickConnectPhase
}

data class ParentProofRequest(val reason: String, val onProved: () -> Unit)

class SessionStore(
    private val client: JellyfinApi,
    private val vault: SecureStore,
    private val persistence: PersistenceStore,
    private val prober: ConnectionProbing,
    private val discovery: ServerDiscovery,
    private val scope: CoroutineScope,
    var parentGate: ParentGate = NoParentGate,
    /** Invoked after every successful session entry (load content, sync avatar). */
    var onSessionEntered: suspend () -> Unit = {},
    /** Invoked when auto-recovery re-establishes a connection. */
    var onBackOnline: suspend () -> Unit = {},
    /**
     * Sync hook when the session is cleared (sign-out / 401) so the content
     * layer can drop rows, search, and route stacks before the next paint.
     */
    var onSessionCleared: () -> Unit = {},
    /**
     * Sync hook just before a new profile is published: the previous one's
     * content goes first, because [onSessionEntered] may be a request away.
     */
    var onSessionEntering: () -> Unit = {},
    /**
     * Fired when an entry/parental overlay that blocks deep-link replay goes
     * down (PIN setup, parent proof). Session entry and reconnect use their
     * own hooks.
     */
    var onDeepLinkGateCleared: suspend () -> Unit = {},
    /**
     * The active profile turned from grown-up to kid (or back) on the server
     * without a new session: everything filtered under the old answer is stale.
     */
    var onGrownUpChanged: suspend () -> Unit = {},
    /** Every sign-in to this server was just given up on this device. */
    var onSignedOut: (serverId: String) -> Unit = {},
    /** The server has said that some accounts are no more: those [isGone] names. */
    var onProfilesGone: (serverId: String, isGone: (userId: String) -> Boolean) -> Unit = { _, _ -> },
) {

    // Observable state

    val servers = MutableStateFlow<List<ServerRecord>>(emptyList())
    val activeServerId = MutableStateFlow<String?>(null)
    val effectiveAddress = MutableStateFlow<ServerAddress?>(null)
    val connectionStates = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val users = MutableStateFlow<List<JellyfinUser>>(emptyList())
    val profile = MutableStateFlow<JellyfinUser?>(null)
    val pendingAuthUser = MutableStateFlow<JellyfinUser?>(null)
    val pendingPinUser = MutableStateFlow<JellyfinUser?>(null)
    val pendingKidGateUser = MutableStateFlow<JellyfinUser?>(null)
    val authError = MutableStateFlow<String?>(null)
    val connectError = MutableStateFlow<String?>(null)
    val showServerSetup = MutableStateFlow(false)
    val showProfilePicker = MutableStateFlow(false)
    val showPinSetup = MutableStateFlow(false)
    val parentProofRequest = MutableStateFlow<ParentProofRequest?>(null)
    val quickConnectPhase = MutableStateFlow<QuickConnectPhase>(QuickConnectPhase.Idle)
    val quickConnectAvailable = MutableStateFlow<Boolean?>(null)

    /**
     * Kid profiles a grown-up opted to lock: entering one re-proves with
     * the parent PIN, like a grown-up profile. Empty by default.
     */
    val lockedProfileIds = MutableStateFlow<Set<String>>(emptySet())
    val lockKidsMode = MutableStateFlow(false)
    /**
     * Stay Signed In — when false, leaving a grown-up profile (or restoring
     * one) drops that user's stored token so re-entry re-proves.
     */
    val rememberGrownUps = MutableStateFlow(false)

    val offline: Boolean get() = effectiveAddress.value == null
    val activeServer: ServerRecord?
        get() = servers.value.firstOrNull { it.id == activeServerId.value }

    /** Dev toggle: treat LAN addresses as unreachable. */
    var awaySimulation = false

    var probeTimeoutMillis = 2_500L
    var connectTimeoutMillis = 6_000L

    // Quick Connect pacing (test seams, like iOS)
    var quickConnectPollMillis = 2_500L
    var quickConnectTimeoutMillis = 300_000L

    /** Clock seam for gate-window expiry tests. */
    var nowMillis: () -> Long = { System.currentTimeMillis() }

    private var resolveGeneration = 0
    private var recoveryJob: Job? = null
    private var confirmJob: Job? = null
    private var quickConnectJob: Job? = null
    private var quickConnectGeneration = 0
    private var pinResetPending = false

    /** Whose sign-in the server just refused: the picker starts on them. */
    val expiredProfileId = MutableStateFlow<String?>(null)
    private var parentProofUntilMs = 0L
    /**
     * Grown-up with Stay Signed In off, deferred until after
     * [resolveConnection] so the PIN-or-online rule sees a real probe
     * (matches AppStore.bootstrap).
     */
    private var pendingGrownUpReprove: JellyfinUser? = null

    /** Expiry millis of the math-gate window; 0 = locked. Drives Compose. */
    private val settingsUnlockUntil = MutableStateFlow(0L)

    /** Timed math-gate window — grown-ups do not need it. */
    val settingsUnlocked: Boolean
        get() = settingsUnlockUntil.value > nowMillis()

    val settingsAccessGranted: Boolean
        get() = profile.value?.isGrownUp == true || settingsUnlocked

    /** A profile is in, and nothing that asks who is there stands before it. */
    val sessionOnScreen: Boolean
        get() = profile.value != null && !showProfilePicker.value && !showServerSetup.value

    /** Collect this so Compose re-reads [settingsAccessGranted] / [pickerUsers]. */
    val settingsUnlockEpoch: StateFlow<Long> = settingsUnlockUntil

    val changeServerNeedsGate: Boolean
        get() = (profile.value != null || lockKidsMode.value) && !settingsUnlocked

    /**
     * When Lock Kids Mode is on and the gate is closed, the picker shows
     * only kid tiles until a parent proves (opens the unlock window).
     */
    fun pickerUsers(): List<JellyfinUser> {
        val all = users.value
        if (!lockKidsMode.value || settingsUnlocked) return all
        return all.filter { !it.isGrownUp }
    }

    // Persistence (HttpUrl isn't serializable — map through wire DTOs)

    @Serializable
    private data class PersistedAddress(
        val id: String, val label: String, val url: String, val type: AddressType,
    )

    @Serializable
    private data class PersistedServer(
        val id: String, val name: String,
        val addresses: List<PersistedAddress>, val activeAddressId: String?,
    )

    private fun persistServers() {
        persistence.save(
            PersistenceKeys.SERVERS,
            ListSerializer(PersistedServer.serializer()),
            servers.value.map { s ->
                PersistedServer(
                    s.id, s.name,
                    s.addresses.map { PersistedAddress(it.id, it.label, it.url.toString(), it.type) },
                    s.activeAddressId,
                )
            },
        )
        activeServerId.value?.let {
            persistence.save(PersistenceKeys.ACTIVE_SERVER_ID, String.serializer(), it)
        } ?: persistence.remove(PersistenceKeys.ACTIVE_SERVER_ID)
    }

    private fun persistUsers() {
        persistence.save(
            PersistenceKeys.CACHED_USERS,
            ListSerializer(JellyfinUser.serializer()),
            users.value,
        )
    }

    private fun persistProfile() {
        profile.value?.let {
            persistence.save(PersistenceKeys.PROFILE, JellyfinUser.serializer(), it)
        } ?: persistence.remove(PersistenceKeys.PROFILE)
    }

    /**
     * Restores servers/users/profile from disk. With a stored profile and
     * token the session re-enters silently (kid-friendly cold start); else
     * the picker or setup shows. Callers follow with resolveConnection().
     */
    fun restore() {
        val persisted = persistence.load(
            PersistenceKeys.SERVERS, ListSerializer(PersistedServer.serializer())
        ) ?: emptyList()
        servers.value = persisted.mapNotNull { s ->
            val addresses = s.addresses.mapNotNull { a ->
                a.url.toHttpUrlOrNull()?.let { ServerAddress(a.id, a.label, it, a.type) }
            }
            if (addresses.isEmpty()) null
            else ServerRecord(s.id, s.name, addresses, s.activeAddressId)
        }
        activeServerId.value = persistence.load(PersistenceKeys.ACTIVE_SERVER_ID, String.serializer())
        users.value = persistence.load(
            PersistenceKeys.CACHED_USERS, ListSerializer(JellyfinUser.serializer())
        ) ?: emptyList()
        lockedProfileIds.value = persistence.load(
            PersistenceKeys.LOCKED_PROFILES, SetSerializer(String.serializer())
        ) ?: emptySet()
        lockKidsMode.value = persistence.load("lockKidsMode", String.serializer()) == "true"
        rememberGrownUps.value =
            persistence.load("rememberGrownUps", String.serializer()) == "true"

        pendingGrownUpReprove = null
        // `isGrownUp` is computed, so a record cached before the rating-cap rule
        // is judged by today's rule here; only a record without its policy
        // needs the cached user's.
        val storedProfile = persistence.load(PersistenceKeys.PROFILE, JellyfinUser.serializer())
            ?.let { stored -> stored.keepingPolicyOf(users.value.firstOrNull { it.id == stored.id }) }
        val serverId = activeServerId.value
        if (storedProfile != null && serverId != null) {
            val token = vault.token(serverId, storedProfile.id)
            if (token != null) {
                // Grown-ups with Stay Signed In off: defer the PIN-or-online
                // decision until resolveConnection has probed (offline is
                // always true here — effectiveAddress is still null).
                if (storedProfile.isGrownUp && !rememberGrownUps.value) {
                    pendingGrownUpReprove = storedProfile
                    profile.value = null
                    raiseProfilePicker()
                } else {
                    client.accessToken = token
                    client.userId = storedProfile.id
                    profile.value = storedProfile.untilConfirmed()
                }
            }
        }
        when {
            activeServer == null -> showServerSetup.value = true
            profile.value == null -> raiseProfilePicker()
        }
    }

    /**
     * The server's answer about who is who, once the first probe is done
     * (`AppStore.bootstrap`): the picker's list, or the restored profile's own
     * record, which a silent restore never re-authenticates. A restored
     * grown-up, or one that may be, waits for it, so a kid cached as a
     * grown-up never paints a Home; for a kid the answer can only relax, so
     * Home doesn't wait.
     */
    suspend fun refreshAfterRestore() {
        val current = profile.value
        when {
            current == null -> refreshUsers()
            current.asRecorded().isGrownUp -> refreshActiveUserRecord()
            else -> scope.launch { refreshActiveUserRecord() }
        }
    }

    // Connection resolution & recovery

    suspend fun resolveConnection() {
        resolveGeneration += 1
        val generation = resolveGeneration
        val server = activeServer ?: run {
            effectiveAddress.value = null
            connectionStates.value = emptyMap()
            client.baseUrl = null
            return
        }
        val states = mutableMapOf<String, Boolean>()
        val candidates = server.addresses.filter { address ->
            if (awaySimulation && address.type == AddressType.LAN) {
                states[address.id] = false
                false
            } else {
                true
            }
        }
        val probed = coroutineScope {
            candidates.map { address ->
                // An address may be another server's by now (or always was); its sign-ins don't go there.
                async { address.id to prober.answersAs(server.id, address.url, probeTimeoutMillis) }
            }.awaitAll().toMap()
        }
        states.putAll(probed)

        // A newer resolve started while we were probing — let it win.
        if (generation != resolveGeneration) return
        connectionStates.value = states

        val selected = server.addresses.firstOrNull { it.id == server.activeAddressId }
        val resolved = when {
            selected != null && states[selected.id] == true -> selected
            else -> server.addresses.firstOrNull { it.type == AddressType.LAN && states[it.id] == true }
                ?: server.addresses.firstOrNull { states[it.id] == true }
        }
        effectiveAddress.value = resolved
        client.baseUrl = resolved?.url
        if (resolved == null) {
            scheduleAutoRecovery()
        }
        applyPendingGrownUpReprove()
        confirmRights()
    }

    /**
     * After the first probe: re-prove a grown-up with Stay Signed In off
     * when a PIN exists or the server is reachable; offline with no PIN
     * falls through to the stored token (parent on a plane).
     */
    private fun applyPendingGrownUpReprove() {
        val stored = pendingGrownUpReprove ?: return
        pendingGrownUpReprove = null
        val serverId = activeServerId.value ?: return
        val token = vault.token(serverId, stored.id) ?: return
        if (parentGate.pinIsSet(serverId) || !offline) {
            profile.value = null
            raiseProfilePicker()
            if (parentGate.pinIsSet(serverId)) {
                pendingPinUser.value = stored
            } else {
                pendingAuthUser.value = stored
            }
        } else {
            client.accessToken = token
            client.userId = stored.id
            profile.value = stored.untilConfirmed()
            showProfilePicker.value = false
        }
    }

    /** Raise the picker; nothing the session before it opened rides along (iOS didSet). */
    private fun raiseProfilePicker() {
        dropGrownUpSurfaces()
        pendingAuthUser.value = null
        pendingPinUser.value = null
        pendingKidGateUser.value = null
        pinResetPending = false
        expiredProfileId.value = null
        showProfilePicker.value = true
    }

    /**
     * Everything a grown-up's session opened: the unlock and proof windows,
     * a pending proof with its action, and the PIN setup offer.
     */
    private fun dropGrownUpSurfaces() {
        lockSettings()
        parentProofRequest.value = null
        showPinSetup.value = false
    }

    // App lifecycle — mirrors AppStore.noteBackgrounded/noteForegrounded.

    /**
     * How long a grown-up session survives in the background before coming
     * back asks for the PIN or password again. A quick trip out stays
     * seamless; a kid picking up the remote later finds the profile locked.
     */
    var grownUpBackgroundGraceMillis = 300_000L
    private var backgroundedAt: Long? = null

    /**
     * The app left the screen: Settings relock, a pending proof is withdrawn,
     * and the background clock starts.
     */
    fun noteBackgrounded(now: Long = nowMillis()) {
        lockSettings()
        parentProofRequest.value = null
        if (backgroundedAt == null) backgroundedAt = now
    }

    /**
     * The app is back. A grown-up session that sat in the background past
     * the grace window drops to the picker with the PIN (or password) asked
     * for. "Keep grown-ups signed in" waives it, and so does being offline
     * with no PIN (a password can't be checked without the server).
     */
    fun noteForegrounded(now: Long = nowMillis()) {
        val since = backgroundedAt
        backgroundedAt = null
        refreshUsersIfStale(now)
        confirmRights()
        // A proof withdrawn on the way out no longer holds a deep link back.
        if (!ageOut(now, since)) scope.launch { onDeepLinkGateCleared() }
    }

    private fun ageOut(now: Long, since: Long?): Boolean {
        if (rememberGrownUps.value) return false
        val current = profile.value?.asRecorded() ?: return false
        if (since == null || now - since <= grownUpBackgroundGraceMillis || !current.isGrownUp) return false
        val serverId = activeServerId.value ?: return false
        val pinSet = parentGate.pinIsSet(serverId)
        if (!pinSet && offline) return false
        client.accessToken = null
        client.userId = null
        profile.value = null
        persistProfile()
        onSessionCleared()
        raiseProfilePicker()
        if (pinSet) pendingPinUser.value = current else pendingAuthUser.value = current
        return true
    }

    /**
     * The device lost its network. Re-probe now so the app shows itself
     * offline (and starts recovery) instead of waiting for a request to fail.
     */
    fun networkBecameUnreachable() {
        if (activeServer == null) return
        scope.launch { resolveConnection() }
    }

    /**
     * The device's network came back. If the server was unreachable, check
     * again now instead of waiting for the next backoff step.
     */
    fun networkBecameReachable() {
        if (!offline || activeServer == null) return
        scope.launch {
            cancelAutoRecovery()
            resolveConnection()
            if (effectiveAddress.value != null) comeBackOnline() else scheduleAutoRecovery()
        }
    }

    /** Backoff schedule (seconds); the last value repeats. */
    private val recoveryBackoffSeconds = listOf(2L, 4L, 8L, 15L, 30L)

    /**
     * The server stopped answering even though the network looks fine —
     * quietly re-probe with backoff and snap back online the moment an
     * address answers.
     */
    private fun scheduleAutoRecovery() {
        if (recoveryJob != null || activeServer == null) return
        recoveryJob = scope.launch {
            var attempt = 0
            while (isActive) {
                val backoff = recoveryBackoffSeconds[minOf(attempt, recoveryBackoffSeconds.size - 1)]
                attempt += 1
                delay(backoff * 1000)
                if (!isActive || activeServer == null) break
                resolveConnection()
                if (effectiveAddress.value != null) {
                    comeBackOnline()
                    break
                }
            }
            recoveryJob = null
        }
    }

    /**
     * Who the profile is comes first: the session may have started, or the
     * server changed its mind, while nobody could ask.
     */
    private suspend fun comeBackOnline() {
        if (profile.value != null) refreshActiveUserRecord()
        onBackOnline()
    }

    /** Someone asked whether the server answers now. True when it does. */
    suspend fun checkConnection(): Boolean {
        if (activeServer == null) return false
        val wasOffline = offline
        cancelAutoRecovery()
        resolveConnection()
        if (effectiveAddress.value == null) scheduleAutoRecovery()
        else if (wasOffline) comeBackOnline()
        return effectiveAddress.value != null
    }

    private fun cancelAutoRecovery() {
        recoveryJob?.cancel()
        recoveryJob = null
    }

    // Server setup

    suspend fun discoverServers(timeoutMillis: Long = 4_000): List<DiscoveredServer> =
        discovery.discover(timeoutMillis)

    /**
     * Verify a host, create/update its ServerRecord, make it active, and
     * move on to the profile picker. Cancellation-aware: a cancelled connect
     * rolls the record install back and never tears down the live session.
     */
    suspend fun connect(url: HttpUrl): Boolean {
        connectError.value = null
        try {
            val info = client.publicInfo(url, connectTimeoutMillis)
            if (!currentCoroutineContext().isActive) return false
            val type = ConnectionResolver.addressType(url.host)
            val label = if (type == AddressType.LAN) "Local" else "Remote"
            val switchingServers = activeServerId.value != info.id

            var newServers = servers.value.toMutableList()
            val index = newServers.indexOfFirst { it.id == info.id }
            if (index >= 0) {
                var server = newServers[index]
                val existing = server.addresses.firstOrNull { it.url == url }
                server = if (existing != null) {
                    server.copy(activeAddressId = existing.id)
                } else {
                    val address = ServerAddress(UUID.randomUUID().toString(), label, url, type)
                    server.copy(
                        addresses = server.addresses + address,
                        activeAddressId = address.id,
                    )
                }
                info.serverName?.let { server = server.copy(name = it) }
                newServers[index] = server
            } else {
                val address = ServerAddress(UUID.randomUUID().toString(), label, url, type)
                newServers.add(
                    ServerRecord(
                        id = info.id,
                        name = info.serverName ?: url.host,
                        addresses = listOf(address),
                        activeAddressId = address.id,
                    )
                )
            }

            val snapshot = Triple(servers.value, activeServerId.value, users.value)
            val address = effectiveAddress.value
            val base = client.baseUrl
            val token = client.accessToken
            val profileBefore = profile.value?.id
            fun rollBack() {
                // A resolve still under way is about the server that isn't coming.
                resolveGeneration += 1
                servers.value = snapshot.first
                activeServerId.value = snapshot.second
                users.value = snapshot.third
                effectiveAddress.value = address
                client.baseUrl = base
                if (switchingServers && profile.value?.id == profileBefore) client.accessToken = token
                scope.launch { resolveConnection() }
            }
            // The profile that is in stays until the switch is done; its token
            // is the other server's, and whatever asks meanwhile asks without.
            if (switchingServers) client.accessToken = null
            servers.value = newServers
            activeServerId.value = info.id

            try {
                resolveConnection()
                currentCoroutineContext().ensureActive()
                refreshUsers(listEveryone = !switchingServers)
                currentCoroutineContext().ensureActive()
            } catch (e: Exception) {
                rollBack()
                throw e
            }

            if (switchingServers) {
                profile.value = null
                client.accessToken = null
                client.userId = null
                onSessionCleared()
            }
            persistServers()
            persistUsers()
            persistProfile()
            showServerSetup.value = false
            raiseProfilePicker()
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            connectError.value = "Couldn't reach that address. Check it and try again."
            return false
        }
    }

    suspend fun addConnection(label: String, url: HttpUrl) {
        val index = servers.value.indexOfFirst { it.id == activeServerId.value }
        if (index < 0) return
        val type = ConnectionResolver.addressType(url.host)
        val name = label.ifEmpty { if (type == AddressType.LAN) "Local" else "Remote" }
        val address = ServerAddress(UUID.randomUUID().toString(), name, url, type)
        servers.value = servers.value.toMutableList().also {
            it[index] = it[index].copy(addresses = it[index].addresses + address)
        }
        persistServers()
        resolveConnection()
    }

    suspend fun removeConnection(addressId: String) {
        val index = servers.value.indexOfFirst { it.id == activeServerId.value }
        if (index < 0) return
        servers.value = servers.value.toMutableList().also { list ->
            var server = list[index]
            server = server.copy(addresses = server.addresses.filterNot { it.id == addressId })
            if (server.activeAddressId == addressId) {
                server = server.copy(activeAddressId = server.addresses.firstOrNull()?.id)
            }
            list[index] = server
        }
        persistServers()
        resolveConnection()
    }

    suspend fun selectConnection(addressId: String) {
        val index = servers.value.indexOfFirst { it.id == activeServerId.value }
        if (index < 0) return
        if (servers.value[index].addresses.none { it.id == addressId }) return
        servers.value = servers.value.toMutableList().also {
            it[index] = it[index].copy(activeAddressId = addressId)
        }
        persistServers()
        resolveConnection()
    }

    fun signOut() {
        cancelAutoRecovery()
        cancelQuickConnect()
        // End the session on the server too (best effort; offline just skips it).
        client.accessToken?.takeIf { it.isNotEmpty() }?.let { token ->
            scope.launch { runCatching { client.logout(token) } }
        }
        val serverId = activeServerId.value
        if (serverId != null) {
            forgetTokens(users.value.map { it.id }.filter { vault.token(serverId, it) != null })
            vault.deleteTokens(serverId)
            // Ledgers and per-user caches for this server only — other
            // servers' keys stay put.
            persistence.removeAll("${PersistenceKeys.VIEWING_LEDGER_PREFIX}$serverId|")
            persistence.removeAll("${PersistenceKeys.CACHED_HOME_ROWS}.$serverId|")
            persistence.removeAll("${PersistenceKeys.CACHED_VIEWS}.$serverId|")
            persistence.removeAll("${PersistenceKeys.CACHED_FILTERS}.$serverId|")
            persistence.removeAll("${PersistenceKeys.TRACK_PREFERENCES}.$serverId|")
            persistence.removeAll("${PersistenceKeys.PROFILE_AUTOPLAY_NEXT}.$serverId|")
            persistence.removeAll("${PersistenceKeys.PLAYBACK_RATE}.$serverId|")
            persistence.removeAll("${PersistenceKeys.CONTINUE_STATES}.$serverId|")
            persistence.removeAll("${PersistenceKeys.PENDING_PROGRESS_SYNC}.$serverId|")
            persistence.removeAll("${PersistenceKeys.FAVORITES}.$serverId|")
            persistence.removeAll("${PersistenceKeys.SERVER_FAVORITES_BASELINE}.$serverId|")
            persistence.removeAll("${PersistenceKeys.PREFERRED_VERSIONS}.$serverId|")
            persistence.removeAll("${PersistenceKeys.RECENT_SEARCHES}.$serverId|")
            // The saved titles themselves stay (as on iOS); who watched them goes.
            persistence.removeAll("${PersistenceKeys.SAVED_WATCH_STATE}.$serverId|")
            persistence.removeAll("${PersistenceKeys.SAVED_ANSWERS}.$serverId|")
            persistence.removeAll("${PersistenceKeys.GRID_ARRANGEMENTS}.$serverId|")
            persistence.remove("${PersistenceKeys.SERIES_RATINGS}.$serverId")
            // Keep the user list (incl. grown-ups) — tokens are already gone,
            // so tiles re-prove; matches AppStore.signOut / hidden /Users/Public.
            onSignedOut(serverId)
        }
        client.accessToken = null
        client.userId = null
        profile.value = null
        pendingAuthUser.value = null
        pendingPinUser.value = null
        pendingKidGateUser.value = null
        dropGrownUpSurfaces()
        pinResetPending = false
        persistProfile()
        onSessionCleared()
        if (activeServer == null) {
            showServerSetup.value = true
        } else {
            raiseProfilePicker()
        }
    }

    // Profiles & auth

    /** What a cached account missing from the public list turned out to be. */
    private sealed interface Standing {
        data class Exists(val user: JellyfinUser) : Standing
        data object Gone : Standing
        data object Unknown : Standing
    }

    /**
     * Reconciles the family picker with the server. A cached account missing
     * from `/Users/Public` is either HIDDEN (servers that hide users depend on
     * the cache) or DELETED, and the list alone can't say which. A session
     * that may list everyone gets the authoritative answer; otherwise each
     * such account is asked with its own stored token. Offline, or on any
     * other error, the cache is kept.
     *
     * [listEveryone] is off while the active session belongs to another
     * server: its token is none of this one's business.
     */
    suspend fun refreshUsers(listEveryone: Boolean = true) {
        val serverId = activeServerId.value
        val publicUsers = orNull { client.publicUsers() } ?: return
        lastUsersSyncMs = nowMillis()

        val everyone = if (listEveryone && profile.value != null) orNull { client.allUsers() } else null
        // The server switched while we asked: this answer is about another one.
        if (activeServerId.value != serverId) return
        if (!everyone.isNullOrEmpty()) {
            dropTokens(users.value.filter { cached -> everyone.none { it.id == cached.id } })
            if (serverId != null) onProfilesGone(serverId) { id -> everyone.none { it.id == id } }
            installUsers(everyone)
            return
        }

        val merged = publicUsers.toMutableList()
        val departed = mutableListOf<JellyfinUser>()
        for (cached in users.value) {
            if (merged.any { it.id == cached.id }) continue
            when (val standing = standing(cached, publicListEmpty = publicUsers.isEmpty())) {
                is Standing.Exists -> merged += standing.user
                Standing.Gone -> departed += cached
                Standing.Unknown -> merged += cached
            }
        }
        if (activeServerId.value != serverId) return
        // Accounts remembered while the checks ran (a sign-in) stay.
        for (user in users.value) {
            if (merged.none { it.id == user.id } && departed.none { it.id == user.id }) merged += user
        }
        dropTokens(departed)
        if (serverId != null && departed.isNotEmpty()) onProfilesGone(serverId) { id -> departed.any { it.id == id } }
        installUsers(merged)
    }

    /**
     * Whether a cached account still exists, judged by its own stored token.
     * With no token there is no way to ask: a server that lists its users is
     * the truth for accounts that never signed in here, so an unlisted one is
     * gone; one that hides everyone leaves the cache as the only source. A
     * token this device dropped itself (sign-out, Stay Signed In off) says
     * nothing.
     */
    private suspend fun standing(cached: JellyfinUser, publicListEmpty: Boolean): Standing {
        val serverId = activeServerId.value ?: return Standing.Unknown
        val token = vault.token(serverId, cached.id)
            ?: return if (publicListEmpty || cached.id in forgottenTokenIds()) Standing.Unknown else Standing.Gone
        return try {
            Standing.Exists(client.userForToken(token))
        } catch (e: CancellationException) {
            throw e
        } catch (e: JellyfinException.Http) {
            if (e.status in setOf(401, 403, 404)) Standing.Gone else Standing.Unknown
        } catch (_: Exception) {
            Standing.Unknown
        }
    }

    private suspend fun installUsers(fresh: List<JellyfinUser>) {
        val cached = users.value
        users.value = fresh.map { user -> user.keepingPolicyOf(cached.firstOrNull { it.id == user.id }) }
        persistUsers()
        // A list can hold cached and bare records: it takes rights away, but a
        // profile waiting to be confirmed keeps waiting unless it says why not.
        val current = profile.value ?: return
        val listed = users.value.firstOrNull { it.id == current.id } ?: return
        applyFreshRecord(if (current.rightsUnconfirmed) listed.untilConfirmed() else listed)
    }

    private fun dropTokens(removed: List<JellyfinUser>) {
        val serverId = activeServerId.value ?: return
        removed.forEach {
            vault.deleteToken(serverId, it.id)
            // Saved titles belong to the TV; who watched what went with the profile.
            for (base in WATCHED_BY_PROFILE) persistence.remove(PersistenceKeys.userKey(base, serverId, it.id))
        }
    }

    /**
     * Re-syncs the family list when the app comes back after a while, so a
     * profile deleted on the server stops showing without a relaunch.
     */
    private fun refreshUsersIfStale(now: Long) {
        if (activeServer == null || offline) return
        if (lastUsersSyncMs?.let { now - it <= USERS_SYNC_INTERVAL_MILLIS } == true) return
        scope.launch {
            refreshUsers()
            if (profile.value != null) refreshActiveUserRecord()
        }
    }

    /** Null until the first successful list this run. */
    private var lastUsersSyncMs: Long? = null

    private fun forgottenTokenIds(): Set<String> =
        persistence.load(FORGOTTEN_TOKENS_KEY, SetSerializer(String.serializer())) ?: emptySet()

    private fun forgetTokens(userIds: List<String>) {
        if (userIds.isEmpty()) return
        persistence.save(
            FORGOTTEN_TOKENS_KEY, SetSerializer(String.serializer()), forgottenTokenIds() + userIds,
        )
    }

    /** [block]'s answer, null on failure; cancellation still cancels. */
    private suspend fun <T> orNull(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** A fresh record for one user replaces the cached entry; returns it. */
    private fun rememberUser(user: JellyfinUser): JellyfinUser {
        val index = users.value.indexOfFirst { it.id == user.id }
        val merged = user.keepingPolicyOf(users.value.getOrNull(index))
        users.value = if (index >= 0) {
            users.value.toMutableList().also { it[index] = merged }
        } else {
            users.value + merged
        }
        persistUsers()
        return merged
    }

    /**
     * Stored-token entries never re-authenticate, so GET /Users/Me is the
     * refresh those paths get — it also corrects the live profile when the
     * record changed server-side. True when the server answered for the
     * profile that is in.
     */
    private suspend fun refreshActiveUserRecord(): Boolean {
        val serverId = activeServerId.value
        val fresh = orNull { client.currentUser() }
        if (activeServerId.value != serverId) return false
        if (fresh == null) {
            confirmRights()
            return false
        }
        applyFreshRecord(rememberUser(fresh))
        return fresh.id == profile.value?.id
    }

    /**
     * Keeps asking for a while who an unconfirmed profile is: a reachable
     * server that failed to say once must not leave a grown-up a kid for good.
     */
    private fun confirmRights() {
        if (profile.value?.rightsUnconfirmed != true || offline || confirmJob?.isActive == true) return
        confirmJob = scope.launch {
            for (seconds in recoveryBackoffSeconds) {
                delay(seconds * 1000)
                if (profile.value?.rightsUnconfirmed != true || offline || refreshActiveUserRecord()) break
            }
        }
    }

    /** Installs a fresh record on the live profile, if it is that one's. */
    private suspend fun applyFreshRecord(fresh: JellyfinUser) {
        val current = profile.value ?: return
        if (current.id != fresh.id || current == fresh) return
        profile.value = fresh
        persistProfile()
        if (current.isGrownUp == fresh.isGrownUp) return
        if (!fresh.isGrownUp) {
            // A kid who was taken for a grown-up keeps none of what that
            // opened: no PIN to set, no proof window, no pending action.
            dropGrownUpSurfaces()
            pinResetPending = false
        }
        onGrownUpChanged()
    }

    /**
     * Kid (password-less) users enter immediately with an offline fallback
     * to a stored token. Grown-up profiles are locked by default: entering
     * one re-proves with the parent PIN (or the account password before a
     * PIN exists). Exception: offline with no PIN, a stored token gets a
     * parent into their profile instead of a dead wall. [proved]: a grown-up
     * just answered the gate this raised; that covers this entry and no more.
     */
    suspend fun selectProfile(user: JellyfinUser, proved: Boolean = false) {
        authError.value = null
        pendingKidGateUser.value = null
        if (user.id == profile.value?.id) {
            showProfilePicker.value = false
            return
        }
        if (user.isGrownUp) {
            val serverId = activeServerId.value
            when {
                serverId != null && parentGate.pinIsSet(serverId) ->
                    pendingPinUser.value = user
                offline && serverId != null && vault.token(serverId, user.id) != null ->
                    // Nothing to check a password against offline, but a kid
                    // switching up must still prove a grown-up is there.
                    if (proved || profile.value == null || settingsAccessGranted) {
                        selectProfileWithStoredToken(user)
                    } else {
                        pendingKidGateUser.value = user
                    }
                else -> pendingAuthUser.value = user
            }
            return
        }
        // A locked kid profile always needs a grown-up proof. The picker
        // uses math-only proof for kids, so this lock is independent of
        // whether this server has a parent PIN yet.
        val serverId = activeServerId.value
        if (lockedProfileIds.value.contains(user.id) &&
            serverId != null &&
            !proved &&
            !settingsAccessGranted
        ) {
            pendingKidGateUser.value = user
            return
        }
        authenticate(user, password = "", allowOfflineFallback = true)
    }

    suspend fun submitPassword(password: String) {
        val user = pendingAuthUser.value ?: return
        authenticate(user, password, allowOfflineFallback = false)
    }

    fun cancelPasswordGate() {
        pendingAuthUser.value = null
        authError.value = null
        pinResetPending = false
    }

    fun forgotParentPin() {
        val user = pendingPinUser.value ?: return
        pinResetPending = true
        pendingPinUser.value = null
        pendingAuthUser.value = user
        authError.value = null
    }

    /**
     * PIN-gate submission: verifies synchronously (so the pad can clear its
     * dots on a wrong guess), then enters with the stored token — or falls
     * back to a one-time password prompt for a user who never signed in here.
     */
    fun submitPin(pin: String): Boolean {
        val user = pendingPinUser.value ?: return false
        val serverId = activeServerId.value ?: return false
        if (!parentGate.verifyPin(serverId, pin)) return false
        pendingPinUser.value = null
        scope.launch {
            if (!user.isGrownUp) {
                // Locked kid: password-less entry once the PIN is proven.
                authenticate(user, password = "", allowOfflineFallback = true)
            } else if (!selectProfileWithStoredToken(user)) {
                pendingAuthUser.value = user
            }
        }
        return true
    }

    /** A profile's own sign-in on this TV, for reaching what only it may reach. */
    fun storedToken(serverId: String, userId: String): String? = vault.token(serverId, userId)

    /**
     * The session's own sign-in while it is [userId]'s on [serverId], null
     * otherwise. Theirs whether or not it is kept: a grown-up who isn't kept
     * signed in has no stored one once the picker was opened.
     */
    fun currentToken(serverId: String, userId: String): String? {
        fun isTheirs() = activeServerId.value == serverId && profile.value?.id == userId && client.userId == userId
        if (!isTheirs()) return null
        // Asked again: the sign-in may have been changed for another in between.
        return client.accessToken?.takeIf { it.isNotEmpty() && isTheirs() }
    }

    /**
     * The address in use, when it is one of [serverId]'s own: while servers
     * switch, the active server changes before the address does.
     */
    fun connectedAddress(serverId: String): HttpUrl? {
        if (activeServerId.value != serverId) return null
        val address = effectiveAddress.value ?: return null
        val own = servers.value.firstOrNull { it.id == serverId }?.addresses.orEmpty()
        return address.url.takeIf { own.any { it.id == address.id && it.url == address.url } }
    }

    fun setProfileLocked(userId: String, locked: Boolean) {
        lockedProfileIds.value =
            if (locked) lockedProfileIds.value + userId
            else lockedProfileIds.value - userId
        persistence.save(
            PersistenceKeys.LOCKED_PROFILES,
            SetSerializer(String.serializer()),
            lockedProfileIds.value,
        )
    }

    fun cancelPinGate() {
        pendingPinUser.value = null
        authError.value = null
        pinResetPending = false
    }

    fun cancelKidGate() {
        pendingKidGateUser.value = null
        authError.value = null
        pinResetPending = false
    }

    fun proveKidGateAndSelect(user: JellyfinUser) {
        pendingKidGateUser.value = null
        scope.launch { selectProfile(user, proved = true) }
    }

    fun setLockKidsMode(locked: Boolean) {
        lockKidsMode.value = locked
        persistence.save("lockKidsMode", String.serializer(), locked.toString())
    }

    fun setRememberGrownUps(remember: Boolean) {
        rememberGrownUps.value = remember
        persistence.save("rememberGrownUps", String.serializer(), remember.toString())
    }

    /**
     * Opens the profile picker. When leaving a grown-up with Stay Signed In
     * off, drops that user's token so the next entry re-proves.
     */
    /** Back on the picker while a profile is still active: carry on as that profile. */
    fun dismissProfilePicker() {
        if (profile.value == null) return
        authError.value = null
        showProfilePicker.value = false
    }

    fun switchProfile() {
        forgetGrownUpTokenIfNeeded()
        raiseProfilePicker()
    }

    private fun forgetGrownUpTokenIfNeeded() {
        if (rememberGrownUps.value) return
        val user = profile.value ?: return
        if (!user.asRecorded().isGrownUp) return
        val serverId = activeServerId.value ?: return
        vault.deleteToken(serverId, user.id)
        forgetTokens(listOf(user.id))
    }

    /**
     * Manual sign-in for servers that hide every user. Once signed in, fetch
     * the full user list if this account may list users.
     */
    suspend fun signIn(username: String, password: String) {
        authError.value = null
        val name = username.trim()
        if (name.isEmpty()) {
            authError.value = "Type the username."
            return
        }
        try {
            val result = client.authenticate(name, password)
            activeServerId.value?.let { vault.setToken(result.accessToken, it, result.user.id) }
            enterSession(rememberUser(result.user), result.accessToken, answered = true)
            val all = orNull { client.allUsers() }
            if (!all.isNullOrEmpty()) installUsers(all)
            onSessionEntered()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            authError.value = "Couldn't sign in. Check the name and password."
        }
    }

    suspend fun selectProfileWithStoredToken(user: JellyfinUser): Boolean {
        val serverId = activeServerId.value ?: return false
        val token = vault.token(serverId, user.id) ?: return false
        authError.value = null
        enterSession(user, token, answered = false)
        // The PIN is offered on the server's word, never on a cached record's.
        if (refreshActiveUserRecord()) profile.value?.let(::maybeOfferPinSetup)
        onSessionEntered()
        return true
    }

    private suspend fun authenticate(
        user: JellyfinUser, password: String, allowOfflineFallback: Boolean,
    ) {
        authError.value = null
        try {
            val result = client.authenticate(user.name, password)
            activeServerId.value?.let { vault.setToken(result.accessToken, it, result.user.id) }
            enterSession(rememberUser(result.user), result.accessToken, answered = true)
            onSessionEntered()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The server ANSWERED and said no: this account opened without a
            // password before and now needs one. Ask for it and say why; a
            // stored sign-in must not paper over it. Only for the silent
            // empty-password entry: a wrong typed password is just wrong.
            if (password.isEmpty() && e is JellyfinException.Http && e.status in setOf(401, 403)) {
                pendingAuthUser.value = user
                authError.value = "${user.name}'s account has a password now. Type it to continue."
                return
            }
            val serverId = activeServerId.value
            val token = if (serverId != null) vault.token(serverId, user.id) else null
            if (allowOfflineFallback && token != null) {
                enterSession(user, token, answered = false)
                onSessionEntered()
            } else {
                authError.value = "Couldn't sign in. Try again."
            }
        }
    }

    /**
     * [answered]: [user] is the server's answer to this very sign-in. An entry
     * on a stored token goes by what this device remembers instead, and a
     * record it can't judge enters as a kid until the server says otherwise.
     */
    private fun enterSession(user: JellyfinUser, token: String, answered: Boolean) {
        // Leaving a previous grown-up with Stay Signed In off drops their token.
        val previous = profile.value
        if (previous != null && previous.id != user.id) {
            forgetGrownUpTokenIfNeeded()
        }
        activeServerId.value?.let { serverId ->
            // "Forgot PIN" is resolved by a real sign-in and by nothing else.
            if (pinResetPending && answered && user.isGrownUp) parentGate.clearPin(serverId)
        }
        pinResetPending = false
        dropGrownUpSurfaces()
        onSessionEntering()
        // Nobody's sign-in in between: what another thread sends just now must
        // not go out as one profile with the other's name on it.
        client.userId = null
        client.accessToken = null
        profile.value = if (answered) user.asRecorded() else user.untilConfirmed()
        client.accessToken = token
        client.userId = user.id
        persistProfile()
        pendingAuthUser.value = null
        pendingPinUser.value = null
        pendingKidGateUser.value = null
        showProfilePicker.value = false
        if (answered) maybeOfferPinSetup(user)
    }

    private fun maybeOfferPinSetup(user: JellyfinUser) {
        val serverId = activeServerId.value ?: return
        if (!user.isGrownUp) return
        if (parentGate.pinIsSet(serverId)) return
        if (parentGate.pinSetupDeclined(serverId)) return
        showPinSetup.value = true
    }

    /** Only ever over a grown-up's session: the PIN opens every grown-up profile here. */
    fun beginPinSetup() {
        if (canSetPin) showPinSetup.value = true
    }

    private val canSetPin: Boolean
        get() = sessionOnScreen && profile.value?.isGrownUp == true

    fun completePinSetup(pin: String): Boolean {
        val serverId = activeServerId.value ?: return false
        if (!canSetPin) return false
        if (!parentGate.setPin(serverId, pin)) return false
        showPinSetup.value = false
        scope.launch { onDeepLinkGateCleared() }
        return true
    }

    fun dismissPinSetup() {
        showPinSetup.value = false
        activeServerId.value?.let(parentGate::declinePinSetup)
        scope.launch { onDeepLinkGateCleared() }
    }

    fun beginAddServer() {
        showServerSetup.value = true
    }

    fun requestChangeServer() {
        authError.value = null
        if (changeServerNeedsGate) {
            requestParentProof("change servers") { beginAddServer() }
        } else {
            beginAddServer()
        }
    }

    fun openSettingsGate() {
        settingsUnlockUntil.value = nowMillis() + GATE_UNLOCK_MILLIS
    }

    /** Closes the math-gate window and the PIN proof window together. */
    fun lockSettings() {
        settingsUnlockUntil.value = 0L
        parentProofUntilMs = 0L
    }

    /**
     * Stretches the unlock window while a parent stays on Settings; no-op
     * when the window is not open.
     */
    fun keepGateAlive() {
        if (!settingsUnlocked) return
        openSettingsGate()
    }

    fun unlockSettings(correct: Boolean): Boolean {
        val serverId = activeServerId.value ?: return false
        val accepted = parentGate.registerMathAttempt(serverId, correct)
        if (accepted) openSettingsGate()
        return accepted
    }

    fun requestParentProof(reason: String, onProved: () -> Unit) {
        val serverId = activeServerId.value
        val parentProofValid = parentProofUntilMs > nowMillis()
        if (parentProofValid || (serverId != null && !parentGate.pinIsSet(serverId) && settingsAccessGranted)) {
            onProved()
            return
        }
        parentProofRequest.value = ParentProofRequest(reason, onProved)
    }

    fun completeParentProof() {
        val request = parentProofRequest.value ?: return
        parentProofRequest.value = null
        parentProofUntilMs = nowMillis() + GATE_UNLOCK_MILLIS
        request.onProved()
        scope.launch { onDeepLinkGateCleared() }
    }

    fun cancelParentProof() {
        parentProofRequest.value = null
        scope.launch { onDeepLinkGateCleared() }
    }

    /** 401 mid-session: delete that user's token, back to the picker. */
    fun handleAuthFailure() {
        val serverId = activeServerId.value
        val expired = profile.value
        val userId = expired?.id
        if (serverId != null && userId != null) vault.deleteToken(serverId, userId)
        client.accessToken = null
        client.userId = null
        profile.value = null
        persistProfile()
        onSessionCleared()
        raiseProfilePicker()
        if (expired != null) {
            expiredProfileId.value = expired.id
            authError.value = "${expired.name} needs to sign in again."
        }
    }

    /** True when a thrown error is the session-invalidating 401. */
    fun isAuthFailure(e: Throwable): Boolean =
        e is JellyfinException.Http && e.status == 401

    // Quick Connect

    private val quickConnectTransientErrorTolerance = 3

    suspend fun refreshQuickConnectAvailability() {
        if (offline) {
            quickConnectAvailable.value = false
            return
        }
        quickConnectAvailable.value =
            runCatching { client.quickConnectEnabled() }.getOrDefault(false)
    }

    fun beginQuickConnect() {
        if (quickConnectJob != null) return
        quickConnectGeneration += 1
        val generation = quickConnectGeneration
        quickConnectPhase.value = QuickConnectPhase.Starting
        quickConnectJob = scope.launch {
            runQuickConnect(generation)
            if (quickConnectGeneration == generation) quickConnectJob = null
        }
    }

    fun cancelQuickConnect() {
        quickConnectGeneration += 1
        quickConnectJob?.cancel()
        quickConnectJob = null
        quickConnectPhase.value = QuickConnectPhase.Idle
    }

    private suspend fun runQuickConnect(generation: Int) {
        fun publish(phase: QuickConnectPhase) {
            if (generation == quickConnectGeneration) quickConnectPhase.value = phase
        }

        suspend fun stale(): Boolean =
            !currentCoroutineContext().isActive || generation != quickConnectGeneration

        try {
            val attempt = client.quickConnectInitiate()
            if (stale()) return
            publish(QuickConnectPhase.WaitingForApproval(attempt.code))

            val deadline = System.currentTimeMillis() + quickConnectTimeoutMillis
            var transientErrors = 0
            while (System.currentTimeMillis() < deadline) {
                delay(quickConnectPollMillis)
                if (stale()) return
                val state = try {
                    client.quickConnectState(attempt.secret).also { transientErrors = 0 }
                } catch (e: JellyfinException.Http) {
                    if (e.status == 404) {
                        // The code expired server-side.
                        publish(QuickConnectPhase.Failed("That code expired. Try again."))
                        return
                    }
                    if (++transientErrors > quickConnectTransientErrorTolerance) {
                        publish(QuickConnectPhase.Failed("Couldn't reach the server."))
                        return
                    }
                    continue
                } catch (e: Exception) {
                    if (++transientErrors > quickConnectTransientErrorTolerance) {
                        publish(QuickConnectPhase.Failed("Couldn't reach the server."))
                        return
                    }
                    continue
                }
                if (!state.authenticated) continue

                val result = client.authenticateWithQuickConnect(attempt.secret)
                if (stale()) return
                activeServerId.value?.let { vault.setToken(result.accessToken, it, result.user.id) }
                // Same enterSession path as every other auth — never a side door.
                enterSession(rememberUser(result.user), result.accessToken, answered = true)
                publish(QuickConnectPhase.Idle)
                onSessionEntered()
                return
            }
            publish(QuickConnectPhase.Failed("Nobody approved the code in time."))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            publish(QuickConnectPhase.Failed("Quick Connect isn't available right now."))
        }
    }

    companion object {
        private const val GATE_UNLOCK_MILLIS = 5 * 60 * 1000L
        private const val USERS_SYNC_INTERVAL_MILLIS = 10 * 60 * 1000L
        /** What is kept of a profile that says what it watched, or is shown. */
        private val WATCHED_BY_PROFILE = listOf(
            PersistenceKeys.SAVED_WATCH_STATE, PersistenceKeys.SAVED_ANSWERS,
            PersistenceKeys.CONTINUE_STATES, PersistenceKeys.PENDING_PROGRESS_SYNC,
        )
        /** Accounts whose token this device dropped itself. */
        private const val FORGOTTEN_TOKENS_KEY = "forgottenTokenUsers"
    }
}
