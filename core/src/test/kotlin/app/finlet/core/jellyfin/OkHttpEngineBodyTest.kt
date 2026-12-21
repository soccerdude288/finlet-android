package app.finlet.core.jellyfin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class OkHttpEngineBodyTest {
    private val engine = OkHttpEngine()

    @Test
    fun bodylessPostGetsAnEmptyBodySoOkHttpAcceptsIt() {
        val body = engine.requestBody(HttpRequestSpec(url = "http://x/QuickConnect/Initiate", method = "POST"))
        assertNotNull(body)
        assertEquals(0L, body!!.contentLength())
        // OkHttp throws "method POST must have a request body" without one.
        okhttp3.Request.Builder().url("http://x/").method("POST", body).build()
    }

    @Test
    fun getAndDeleteStayBodyless() {
        assertNull(engine.requestBody(HttpRequestSpec(url = "http://x/", method = "GET")))
        assertNull(engine.requestBody(HttpRequestSpec(url = "http://x/", method = "DELETE")))
    }

    @Test
    fun realBodiesPassThrough() {
        val body = engine.requestBody(HttpRequestSpec(url = "http://x/", method = "POST", body = "{}".toByteArray()))
        assertEquals(2L, body!!.contentLength())
    }
}
