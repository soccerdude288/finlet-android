package app.finlet.core.connection

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Jellyfin LAN discovery
//
// Jellyfin servers answer a UDP datagram "who is JellyfinServer?" sent to
// port 7359 with a JSON payload `{ Address, Id, Name, EndpointAddress }`,
// where `Address` is the server's full base URL
// (e.g. "http://192.168.1.42:8096").
//
// Unlike iOS, Android needs no entitlement for the limited-broadcast
// address — a plain DatagramSocket with broadcast enabled works.

data class DiscoveredServer(
    val id: String,
    val name: String,
    val url: HttpUrl,
)

class ServerDiscovery {

    companion object {
        private const val PROBE_MESSAGE = "who is JellyfinServer?"
        private const val DISCOVERY_PORT = 7359
        private const val RECEIVE_SLICE_MILLIS = 250

        private val json = Json { ignoreUnknownKeys = true }

        @Serializable
        private data class DiscoveryReply(
            @SerialName("Address") val address: String? = null,
            @SerialName("Id") val id: String? = null,
            @SerialName("Name") val name: String? = null,
            @SerialName("EndpointAddress") val endpointAddress: String? = null,
        )

        /** Pure reply parsing, testable without a socket. Null when unusable. */
        fun parseReply(data: ByteArray): DiscoveredServer? {
            val reply = runCatching {
                json.decodeFromString(DiscoveryReply.serializer(), data.decodeToString())
            }.getOrNull() ?: return null
            val addressString = reply.address ?: return null
            val url = addressString.toHttpUrlOrNull() ?: return null
            val id = reply.id ?: addressString
            return DiscoveredServer(
                id = id,
                name = reply.name ?: url.host,
                url = url,
            )
        }
    }

    /**
     * Broadcasts the discovery probe and collects replies until the timeout
     * elapses. Never throws — any failure (no permission, no network,
     * malformed replies) yields whatever was found so far, or empty.
     * Replies are deduped by server Id, in arrival order.
     */
    suspend fun discover(timeoutMillis: Long): List<DiscoveredServer> =
        withContext(Dispatchers.IO) {
            val found = LinkedHashMap<String, DiscoveredServer>()
            runCatching {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    socket.soTimeout = RECEIVE_SLICE_MILLIS
                    val probe = PROBE_MESSAGE.encodeToByteArray()
                    socket.send(
                        DatagramPacket(
                            probe, probe.size,
                            InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT,
                        )
                    )
                    val deadline = System.nanoTime() + timeoutMillis.coerceAtLeast(100) * 1_000_000
                    val buffer = ByteArray(8 * 1024)
                    while (isActive && System.nanoTime() < deadline) {
                        val packet = DatagramPacket(buffer, buffer.size)
                        try {
                            socket.receive(packet)
                        } catch (_: SocketTimeoutException) {
                            continue // Keep listening until the round ends.
                        }
                        parseReply(packet.data.copyOfRange(0, packet.length))
                            ?.let { found.putIfAbsent(it.id, it) }
                    }
                }
            }
            found.values.toList()
        }
}
