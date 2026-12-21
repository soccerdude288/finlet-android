package app.finlet.core.connection

import okhttp3.HttpUrl

/**
 * Shared connection-status vocabulary across Server Setup, Profile Picker, and
 * Settings. Mirrors Swift's `FinletConnectionStatus`.
 */
enum class ConnectionStatus {
    /** Reachable, or nothing configured yet (setup owns that screen). */
    ONLINE,

    /** A connection check is running and the answer is not in yet. */
    CHECKING,

    /** The OS reports no network at all. */
    NO_NETWORK,

    /** The device has a network, but no saved server address answers. */
    SERVER_UNREACHABLE;

    val isOffline: Boolean
        get() = this != ONLINE

    /** A retry only makes sense when the device itself has a network. */
    val canRetry: Boolean
        get() = this == SERVER_UNREACHABLE

    fun title(serverName: String?): String = when (this) {
        ONLINE -> "Connected"
        CHECKING -> "Checking connection…"
        NO_NETWORK -> "No internet connection"
        SERVER_UNREACHABLE -> UnreachableCopy.title(serverName)
    }

    val detail: String
        get() = when (this) {
            ONLINE -> ""
            CHECKING -> "Looking for your server."
            NO_NETWORK -> "Check that this TV is connected to the network."
            SERVER_UNREACHABLE -> UnreachableCopy.hint(address = null)
        }

    companion object {
        fun resolve(
            hasServer: Boolean,
            networkAvailable: Boolean,
            hasReachableAddress: Boolean,
            checking: Boolean,
        ): ConnectionStatus {
            if (!hasServer) return ONLINE
            if (networkAvailable && hasReachableAddress) return ONLINE
            if (checking) return CHECKING
            return if (networkAvailable) SERVER_UNREACHABLE else NO_NETWORK
        }
    }
}

/**
 * Shared copy and server-matching helpers for offline / unreachable states on
 * Android TV. Mirrors Swift's `FinletTVUnreachableCopy` and the pure helpers
 * from `FinletServerSetupScreen`.
 */
object UnreachableCopy {
    const val CHECK_AGAIN = "Check again"
    const val CHECKING = "Checking…"
    const val STOP_TRYING = "Stop trying"
    const val LOOKING_FOR_SERVER = "Looking for Jellyfin…"
    const val NOTHING_FOUND = "Nothing found. Enter an address below."
    const val LOOK_AGAIN = "Look again"
    const val CONNECTED_NOW_FOOTER =
        "The same server at a new address adds that address. A different server signs you out of this one."

    fun title(serverName: String?): String {
        val name = trimmed(serverName) ?: return "Can't reach your server"
        return "Can't reach $name"
    }

    fun bannerTitle(serverName: String?): String {
        val name = trimmed(serverName)
            ?: return "Can't reach your server. Showing what was here last."
        return "Can't reach $name. Showing what was here last."
    }

    /** [hasSaved]: this profile has something on the TV to watch meanwhile. */
    fun hint(address: String?, hasSaved: Boolean = false): String {
        val base = "Make sure the server is on and this TV is on the same network"
        val addr = trimmed(address)
        val text = if (addr != null) "Finlet couldn't connect to $addr. $base." else "$base."
        return if (hasSaved) "$text Saved titles still play." else text
    }

    /** Formats a URL as `host:port` (omitting default 80/443), matching what a user types. */
    fun hostLabel(url: HttpUrl): String {
        val isDefaultPort = (url.scheme == "http" && url.port == 80) ||
            (url.scheme == "https" && url.port == 443)
        return if (isDefaultPort) url.host else "${url.host}:${url.port}"
    }

    /** Preferred (or first) saved address formatted as `host:port`, or null if none. */
    fun addressText(server: ServerRecord?): String? {
        if (server == null) return null
        val address = server.addresses.firstOrNull { it.id == server.activeAddressId }
            ?: server.addresses.firstOrNull()
            ?: return null
        return hostLabel(address.url)
    }

    /**
     * True when a discovered LAN server is the already-configured active server:
     * matching Jellyfin server id, or any saved address sharing the same host.
     */
    fun isCurrentServer(discovered: DiscoveredServer, activeServer: ServerRecord?): Boolean {
        if (activeServer == null) return false
        if (discovered.id == activeServer.id) return true
        return activeServer.addresses.any {
            it.url.host.equals(discovered.url.host, ignoreCase = true)
        }
    }

    /** Clean host display label for "Connecting to <host>…" from raw user input. */
    fun targetHost(input: String): String {
        val normalized = ConnectionResolver.normalizeUserInput(input)
        return if (normalized != null) hostLabel(normalized) else input.trim()
    }

    private fun trimmed(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * Pure generation-guarded state machine for LAN server discovery scans so
 * cancelled or superseded scans never publish stale results. Mirrors Swift's
 * `FinletTVServerDiscovery`.
 */
data class ServerDiscoveryState(
    val found: List<DiscoveredServer> = emptyList(),
    val scanning: Boolean = true,
    val generation: Int = 0,
    val active: Boolean = true,
) {
    fun begin(): Pair<ServerDiscoveryState, Int> =
        copy(active = true, scanning = true) to generation

    fun refresh(): ServerDiscoveryState =
        copy(active = true, generation = generation + 1, scanning = true)

    fun cancel(): ServerDiscoveryState =
        copy(active = false, scanning = false)

    fun finish(
        scanGeneration: Int,
        servers: List<DiscoveredServer>,
        isCancelled: Boolean,
    ): ServerDiscoveryState {
        if (!active || isCancelled || scanGeneration != generation) return this
        return copy(found = servers, scanning = false)
    }
}
