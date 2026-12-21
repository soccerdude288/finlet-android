package app.finlet.core.connection

import app.finlet.core.jellyfin.HttpEngine
import app.finlet.core.jellyfin.HttpRequestSpec
import app.finlet.core.jellyfin.HttpResponseData
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryAndProbeTest {

    @Test
    fun `discovery reply parses the jellyfin shape`() {
        val server = ServerDiscovery.parseReply(
            """{"Address":"http://192.168.1.50:8096","Id":"abc","Name":"media-server"}"""
                .encodeToByteArray()
        )!!
        assertEquals("abc", server.id)
        assertEquals("media-server", server.name)
        assertEquals("http://192.168.1.50:8096/", server.url.toString())
    }

    @Test
    fun `discovery reply falls back to host name and address id`() {
        val server = ServerDiscovery.parseReply(
            """{"Address":"http://192.168.1.50:8096"}""".encodeToByteArray()
        )!!
        assertEquals("http://192.168.1.50:8096", server.id)
        assertEquals("192.168.1.50", server.name)
    }

    @Test
    fun `discovery reply rejects garbage`() {
        assertNull(ServerDiscovery.parseReply("not json".encodeToByteArray()))
        assertNull(ServerDiscovery.parseReply("""{"Name":"no address"}""".encodeToByteArray()))
        assertNull(ServerDiscovery.parseReply("""{"Address":"::bad::"}""".encodeToByteArray()))
    }

    private class CannedEngine(
        val status: Int,
        val body: String,
        val fail: Boolean = false,
    ) : HttpEngine {
        var lastUrl: String? = null
        override suspend fun execute(request: HttpRequestSpec): HttpResponseData {
            lastUrl = request.url
            if (fail) throw java.io.IOException("boom")
            return HttpResponseData(status, body.encodeToByteArray())
        }
    }

    @Test
    fun `probe accepts a 200 json object and hits the public info path`() = runTest {
        val engine = CannedEngine(200, """{"Id":"abc","ServerName":"media-server"}""")
        val prober = ConnectionProber(engine)
        assertTrue(prober.isReachable("http://192.168.1.50:8096".toHttpUrl(), 2500))
        assertEquals("http://192.168.1.50:8096/System/Info/Public", engine.lastUrl)
    }

    @Test
    fun `probe rejects errors, non-json, and transport failures`() = runTest {
        assertFalse(
            ConnectionProber(CannedEngine(500, "{}"))
                .isReachable("http://h:8096".toHttpUrl(), 100)
        )
        assertFalse(
            ConnectionProber(CannedEngine(200, "<html>proxy error</html>"))
                .isReachable("http://h:8096".toHttpUrl(), 100)
        )
        assertFalse(
            ConnectionProber(CannedEngine(200, "{}", fail = true))
                .isReachable("http://h:8096".toHttpUrl(), 100)
        )
    }
}
