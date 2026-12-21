package app.finlet.core.connection

import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionResolverTest {

    private fun address(id: String, type: AddressType) = ServerAddress(
        id = id,
        label = id,
        url = "http://$id.example:8096".toHttpUrl(),
        type = type,
    )

    @Test
    fun `choose prefers the active address when reachable`() {
        val lan = address("lan", AddressType.LAN)
        val remote = address("remote", AddressType.REMOTE)
        val chosen = ConnectionResolver.choose(
            addresses = listOf(lan, remote),
            reachable = setOf("lan", "remote"),
            preferred = "remote",
        )
        assertEquals("remote", chosen?.id)
    }

    @Test
    fun `choose falls back to lan then remote`() {
        val lan = address("lan", AddressType.LAN)
        val remote = address("remote", AddressType.REMOTE)
        assertEquals(
            "lan",
            ConnectionResolver.choose(listOf(remote, lan), setOf("lan", "remote"), null)?.id
        )
        assertEquals(
            "remote",
            ConnectionResolver.choose(listOf(lan, remote), setOf("remote"), null)?.id
        )
        assertNull(ConnectionResolver.choose(listOf(lan, remote), emptySet(), "lan"))
    }

    @Test
    fun `resolve probes concurrently and applies choose`() = runTest {
        val lan = address("lan", AddressType.LAN)
        val remote = address("remote", AddressType.REMOTE)
        val server = ServerRecord("srv", "Test", listOf(lan, remote), activeAddressId = null)
        val chosen = ConnectionResolver.resolve(
            server,
            prober = { url, _ -> url.host.startsWith("remote") },
            timeoutMillis = 100,
        )
        assertEquals("remote", chosen?.id)
    }

    @Test
    fun `address classification mirrors ios lan prefixes`() {
        assertEquals(AddressType.LAN, ConnectionResolver.addressType("localhost"))
        assertEquals(AddressType.LAN, ConnectionResolver.addressType("media-server.local"))
        assertEquals(AddressType.LAN, ConnectionResolver.addressType("192.168.1.50"))
        assertEquals(AddressType.LAN, ConnectionResolver.addressType("10.1.2.3"))
        assertEquals(AddressType.LAN, ConnectionResolver.addressType("172.20.0.1"))
        assertEquals(AddressType.REMOTE, ConnectionResolver.addressType("172.32.0.1"))
        assertEquals(AddressType.REMOTE, ConnectionResolver.addressType("my-ts-node.tailnet.ts.net"))
    }

    @Test
    fun `normalize adds scheme and default port for http`() {
        assertEquals(
            "http://192.168.1.50:8096",
            ConnectionResolver.normalizeUserInput("192.168.1.50").toString().trimEnd('/')
        )
    }

    @Test
    fun `normalize keeps explicit ports and https defaults`() {
        assertEquals(
            "http://host.example:9000",
            ConnectionResolver.normalizeUserInput("host.example:9000").toString().trimEnd('/')
        )
        assertEquals(
            "https://host.example",
            ConnectionResolver.normalizeUserInput("host.example", https = true)
                .toString().trimEnd('/')
        )
    }

    @Test
    fun `normalize keeps reverse-proxy paths and trims slashes`() {
        assertEquals(
            "https://example.com/jellyfin",
            ConnectionResolver.normalizeUserInput("https://example.com/jellyfin/")
                .toString().trimEnd('/')
        )
    }

    @Test
    fun `normalize rejects garbage`() {
        assertNull(ConnectionResolver.normalizeUserInput(""))
        assertNull(ConnectionResolver.normalizeUserInput("   "))
        assertNull(ConnectionResolver.normalizeUserInput("ftp://example.com"))
    }
}
