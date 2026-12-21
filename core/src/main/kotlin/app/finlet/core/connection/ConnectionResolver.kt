package app.finlet.core.connection

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Multi-address failover
//
// A server is one Jellyfin instance reachable via several base URLs
// (LAN + Tailscale/remote). The resolver probes every saved address and
// picks the effective one: the preferred (active) address if it answers,
// else the first reachable LAN address, else the first reachable remote
// address. `null` means nothing answered → the app enters offline mode.

enum class AddressType { LAN, REMOTE }

/**
 * One way to reach a server — LAN and Tailscale addresses are two
 * [ServerAddress]es on the same [ServerRecord]. [id] is a locally generated
 * UUID string.
 */
data class ServerAddress(
    val id: String,
    val label: String,
    val url: HttpUrl,
    val type: AddressType,
)

data class ServerRecord(
    /** The Jellyfin server's own Id from /System/Info/Public. */
    val id: String,
    val name: String,
    val addresses: List<ServerAddress>,
    val activeAddressId: String? = null,
)

fun interface ConnectionProbing {
    suspend fun isReachable(url: HttpUrl, timeoutMillis: Long): Boolean

    /** Reachable, and not some other server that answers there now. */
    suspend fun answersAs(serverId: String, url: HttpUrl, timeoutMillis: Long): Boolean = isReachable(url, timeoutMillis)
}

object ConnectionResolver {

    /**
     * Picks the address to use given probe results.
     *
     * Order: `preferred` (if reachable and present in [addresses]) →
     * first reachable LAN → first reachable remote → null.
     * "First" follows the order of [addresses].
     */
    fun choose(
        addresses: List<ServerAddress>,
        reachable: Set<String>,
        preferred: String?,
    ): ServerAddress? {
        if (preferred != null && preferred in reachable) {
            addresses.firstOrNull { it.id == preferred }?.let { return it }
        }
        addresses.firstOrNull { it.type == AddressType.LAN && it.id in reachable }
            ?.let { return it }
        return addresses.firstOrNull { it.type == AddressType.REMOTE && it.id in reachable }
    }

    /**
     * Probes all of the server's addresses concurrently, then applies
     * [choose] with the server's active address as the preference.
     */
    suspend fun resolve(
        server: ServerRecord,
        prober: ConnectionProbing,
        timeoutMillis: Long,
    ): ServerAddress? {
        if (server.addresses.isEmpty()) return null
        val reachable = coroutineScope {
            server.addresses
                .map { address ->
                    async { address.id to prober.answersAs(server.id, address.url, timeoutMillis) }
                }
                .awaitAll()
                .filter { it.second }
                .map { it.first }
                .toSet()
        }
        return choose(server.addresses, reachable, server.activeAddressId)
    }

    /**
     * Classifies a host as LAN or remote — `localhost`, `*.local`, loopback,
     * and RFC-1918 ranges are LAN; everything else (e.g. a Tailscale
     * hostname) is remote. Mirrors `AppStore.addressType(for:)` on iOS.
     */
    fun addressType(host: String): AddressType {
        val h = host.lowercase()
        if (h == "localhost" || h.endsWith(".local")) return AddressType.LAN
        if (h.startsWith("127.") || h.startsWith("10.") || h.startsWith("192.168.")) {
            return AddressType.LAN
        }
        if (h.startsWith("172.")) {
            val second = h.split(".").getOrNull(1)?.toIntOrNull()
            if (second != null && second in 16..31) return AddressType.LAN
        }
        return AddressType.REMOTE
    }

    /**
     * Turns what a grown-up types into the Server-address field into a
     * proper base URL.
     *
     * - Adds a scheme when missing (`https` flag decides http vs https).
     * - Appends [defaultPort] (8096) only when the user supplied no explicit
     *   port AND the effective scheme is plain http. An https URL without a
     *   port is left alone (default 443 is usually intended).
     * - Trims whitespace and trailing slashes; keeps any reverse-proxy path
     *   (e.g. "https://example.com/jellyfin").
     * - Returns null for empty input, non-http(s) schemes, or anything
     *   without a parseable host. Otherwise best-effort.
     */
    fun normalizeUserInput(
        raw: String,
        defaultPort: Int = 8096,
        https: Boolean = false,
    ): HttpUrl? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        // Reject explicit non-http(s) schemes before prepending one.
        val schemeIndex = trimmed.indexOf("://")
        if (schemeIndex >= 0) {
            val scheme = trimmed.substring(0, schemeIndex).lowercase()
            if (scheme != "http" && scheme != "https") return null
        }

        // Prepend a scheme so "host:8096" parses as host+port rather than
        // scheme "host". An explicit scheme in the input always wins.
        val withScheme = if (schemeIndex >= 0) {
            trimmed
        } else {
            (if (https) "https://" else "http://") + trimmed
        }

        val parsed = withScheme.toHttpUrlOrNull() ?: return null
        if (parsed.host.isEmpty()) return null

        val builder = parsed.newBuilder()

        // HttpUrl reports the scheme default (80/443) when no port was
        // typed; only plain-http URLs get the Jellyfin default appended.
        val authority = withScheme.substringAfter("://").substringBefore("/")
        val explicitPort = ":${parsed.port}" in authority
        if (!explicitPort && parsed.scheme == "http") {
            builder.port(defaultPort)
        }

        // Trim trailing slashes; keep any reverse-proxy path.
        var path = parsed.encodedPath
        while (path.endsWith("/")) path = path.dropLast(1)
        builder.encodedPath(path.ifEmpty { "/" })

        return builder.build()
    }
}
