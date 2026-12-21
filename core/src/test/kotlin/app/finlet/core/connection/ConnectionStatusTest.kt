package app.finlet.core.connection

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionStatusTest {

    private fun serverRecord(
        id: String = "srv-1",
        name: String = "Living Room",
        addresses: List<ServerAddress> = listOf(
            ServerAddress("a1", "Home", "http://192.168.1.20:8096".toHttpUrl(), AddressType.LAN),
        ),
        activeAddressId: String? = "a1",
    ) = ServerRecord(id = id, name = name, addresses = addresses, activeAddressId = activeAddressId)

    @Test
    fun `resolve returns ONLINE when no server is configured`() {
        assertEquals(
            ConnectionStatus.ONLINE,
            ConnectionStatus.resolve(
                hasServer = false,
                networkAvailable = false,
                hasReachableAddress = false,
                checking = false,
            ),
        )
    }

    @Test
    fun `resolve returns ONLINE when network and address are reachable even if checking`() {
        assertEquals(
            ConnectionStatus.ONLINE,
            ConnectionStatus.resolve(
                hasServer = true,
                networkAvailable = true,
                hasReachableAddress = true,
                checking = true,
            ),
        )
    }

    @Test
    fun `resolve returns CHECKING when probing while offline`() {
        assertEquals(
            ConnectionStatus.CHECKING,
            ConnectionStatus.resolve(
                hasServer = true,
                networkAvailable = true,
                hasReachableAddress = false,
                checking = true,
            ),
        )
        assertEquals(
            ConnectionStatus.CHECKING,
            ConnectionStatus.resolve(
                hasServer = true,
                networkAvailable = false,
                hasReachableAddress = false,
                checking = true,
            ),
        )
    }

    @Test
    fun `resolve distinguishes NO_NETWORK from SERVER_UNREACHABLE`() {
        val noNet = ConnectionStatus.resolve(
            hasServer = true,
            networkAvailable = false,
            hasReachableAddress = false,
            checking = false,
        )
        assertEquals(ConnectionStatus.NO_NETWORK, noNet)
        assertTrue(noNet.isOffline)
        assertFalse(noNet.canRetry)

        val unreachable = ConnectionStatus.resolve(
            hasServer = true,
            networkAvailable = true,
            hasReachableAddress = false,
            checking = false,
        )
        assertEquals(ConnectionStatus.SERVER_UNREACHABLE, unreachable)
        assertTrue(unreachable.isOffline)
        assertTrue(unreachable.canRetry)
    }

    @Test
    fun `status titles and details match offline vocabulary`() {
        assertEquals("Connected", ConnectionStatus.ONLINE.title("Home"))
        assertEquals("", ConnectionStatus.ONLINE.detail)
        assertFalse(ConnectionStatus.ONLINE.isOffline)
        assertFalse(ConnectionStatus.ONLINE.canRetry)

        assertEquals("Checking connection…", ConnectionStatus.CHECKING.title("Home"))
        assertEquals("Looking for your server.", ConnectionStatus.CHECKING.detail)
        assertFalse(ConnectionStatus.CHECKING.canRetry)

        assertEquals("No internet connection", ConnectionStatus.NO_NETWORK.title("Home"))
        assertEquals("Check that this TV is connected to the network.", ConnectionStatus.NO_NETWORK.detail)

        assertEquals("Can't reach Home", ConnectionStatus.SERVER_UNREACHABLE.title("Home"))
        assertEquals("Can't reach your server", ConnectionStatus.SERVER_UNREACHABLE.title("   "))
        assertEquals("Can't reach your server", ConnectionStatus.SERVER_UNREACHABLE.title(null))
        assertEquals(
            "Make sure the server is on and this TV is on the same network.",
            ConnectionStatus.SERVER_UNREACHABLE.detail,
        )
    }

    @Test
    fun `UnreachableCopy formats title, bannerTitle, and TV hint`() {
        assertEquals("Can't reach MediaBox", UnreachableCopy.title("  MediaBox "))
        assertEquals("Can't reach your server", UnreachableCopy.title(null))
        assertEquals(
            "Can't reach MediaBox. Showing what was here last.",
            UnreachableCopy.bannerTitle("MediaBox"),
        )
        assertEquals(
            "Can't reach your server. Showing what was here last.",
            UnreachableCopy.bannerTitle(""),
        )
        assertEquals(
            "Finlet couldn't connect to media-server.local:8096. Make sure the server is on and this TV is on the same network.",
            UnreachableCopy.hint("media-server.local:8096"),
        )
        assertEquals(
            "Make sure the server is on and this TV is on the same network.",
            UnreachableCopy.hint("  "),
        )
        assertEquals(
            "Finlet couldn't connect to jf:8096. Make sure the server is on and this TV is on the same network. Saved titles still play.",
            UnreachableCopy.hint("jf:8096", hasSaved = true),
        )
    }

    @Test
    fun `hostLabel and addressText omit default ports and keep non-default ports`() {
        assertEquals("192.168.1.20:8096", UnreachableCopy.hostLabel("http://192.168.1.20:8096".toHttpUrl()))
        assertEquals("media.example.com", UnreachableCopy.hostLabel("https://media.example.com".toHttpUrl()))
        assertEquals("media.example.com:8443", UnreachableCopy.hostLabel("https://media.example.com:8443".toHttpUrl()))
        assertEquals("jellyfin.local", UnreachableCopy.hostLabel("http://jellyfin.local".toHttpUrl()))

        val multi = serverRecord(
            addresses = listOf(
                ServerAddress("lan", "Home", "http://192.168.1.20:8096".toHttpUrl(), AddressType.LAN),
                ServerAddress("remote", "Remote", "https://tv.example.com".toHttpUrl(), AddressType.REMOTE),
            ),
            activeAddressId = "remote",
        )
        assertEquals("tv.example.com", UnreachableCopy.addressText(multi))
        assertEquals("192.168.1.20:8096", UnreachableCopy.addressText(multi.copy(activeAddressId = "missing")))
        assertNull(UnreachableCopy.addressText(null))
        assertNull(UnreachableCopy.addressText(multi.copy(addresses = emptyList())))
    }

    @Test
    fun `isCurrentServer matches by server id or case-insensitive host`() {
        val current = serverRecord(
            id = "srv-1",
            addresses = listOf(
                ServerAddress("a1", "Home", "http://Media-Server.local:8096".toHttpUrl(), AddressType.LAN),
            ),
        )
        val byId = DiscoveredServer("srv-1", "New Name", "http://10.0.0.5:8096".toHttpUrl())
        val byHost = DiscoveredServer("srv-other", "Media Server", "http://media-server.local:8096".toHttpUrl())
        val unrelated = DiscoveredServer("srv-2", "Other", "http://192.168.1.99:8096".toHttpUrl())

        assertTrue(UnreachableCopy.isCurrentServer(byId, current))
        assertTrue(UnreachableCopy.isCurrentServer(byHost, current))
        assertFalse(UnreachableCopy.isCurrentServer(unrelated, current))
        assertFalse(UnreachableCopy.isCurrentServer(byId, null))
    }

    @Test
    fun `targetHost extracts clean host label or falls back to trimmed input`() {
        assertEquals("192.168.1.20:8096", UnreachableCopy.targetHost("http://192.168.1.20:8096/"))
        assertEquals("jellyfin.example.com", UnreachableCopy.targetHost("https://jellyfin.example.com/"))
        assertEquals("192.168.1.20:8096", UnreachableCopy.targetHost("192.168.1.20"))
        assertEquals("not a url", UnreachableCopy.targetHost("  not a url  "))
    }

    @Test
    fun `ServerDiscoveryState guards against stale and cancelled scans`() {
        val serverA = DiscoveredServer("a", "Server A", "http://192.168.1.10:8096".toHttpUrl())
        val serverB = DiscoveredServer("b", "Server B", "http://192.168.1.20:8096".toHttpUrl())

        val (s1, gen1) = ServerDiscoveryState().begin()
        assertTrue(s1.scanning)

        val refreshed = s1.refresh()
        val (s2, gen2) = refreshed.begin()
        assertTrue(s2.scanning)

        // Stale gen1 result must be ignored.
        val afterStale = s2.finish(gen1, listOf(serverA), isCancelled = false)
        assertTrue(afterStale.scanning)
        assertTrue(afterStale.found.isEmpty())

        // Cancelled gen2 result must be ignored.
        val afterCancelled = afterStale.finish(gen2, listOf(serverB), isCancelled = true)
        assertTrue(afterCancelled.scanning)
        assertTrue(afterCancelled.found.isEmpty())

        // Valid gen2 result publishes servers and clears scanning.
        val done = afterCancelled.finish(gen2, listOf(serverB), isCancelled = false)
        assertFalse(done.scanning)
        assertEquals(listOf(serverB), done.found)

        // After explicit cancel, no subsequent finish publishes.
        val stopped = done.refresh().cancel()
        assertFalse(stopped.scanning)
        val afterStopped = stopped.finish(stopped.generation, listOf(serverA), isCancelled = false)
        assertEquals(listOf(serverB), afterStopped.found)
    }
}
