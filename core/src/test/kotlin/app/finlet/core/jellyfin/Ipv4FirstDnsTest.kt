package app.finlet.core.jellyfin

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class Ipv4FirstDnsTest {
    private val v6 = InetAddress.getByName("fe80::1")
    private val v4a = InetAddress.getByName("192.168.1.50")
    private val v4b = InetAddress.getByName("192.168.1.44")

    @Test
    fun ipv4AddressesComeFirstAndKeepTheirOrder() {
        assertEquals(listOf(v4a, v4b, v6), Ipv4FirstDns.ipv4First(listOf(v6, v4a, v4b)))
    }

    @Test
    fun ipv6OnlyListsAreUnchanged() {
        assertEquals(listOf(v6), Ipv4FirstDns.ipv4First(listOf(v6)))
    }
}
