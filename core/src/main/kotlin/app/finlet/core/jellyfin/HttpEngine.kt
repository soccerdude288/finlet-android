package app.finlet.core.jellyfin

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.TimeUnit

/** One HTTP exchange, transport-agnostic so tests can fake the network. */
data class HttpRequestSpec(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val contentType: String? = null,
    val timeoutMillis: Long? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is HttpRequestSpec &&
            url == other.url && method == other.method && headers == other.headers &&
            (body?.contentEquals(other.body ?: ByteArray(0)) ?: (other.body == null)) &&
            contentType == other.contentType && timeoutMillis == other.timeoutMillis

    override fun hashCode(): Int = url.hashCode() * 31 + method.hashCode()
}

data class HttpResponseData(
    val status: Int,
    val body: ByteArray,
    /** The Date header: what time it was where the answer came from. */
    val dateMillis: Long? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is HttpResponseData && status == other.status && body.contentEquals(other.body)

    override fun hashCode(): Int = status * 31 + body.size
}

interface HttpEngine {
    /** Transport failures (DNS, timeout, refused) throw IOException. */
    suspend fun execute(request: HttpRequestSpec): HttpResponseData
}

/**
 * OkHttp-backed engine. API calls fail after 15s instead of OkHttp's
 * defaults — a hung network must become a retryable failure while anyone
 * still cares.
 */
class OkHttpEngine(
    private val client: OkHttpClient = defaultClient(),
) : HttpEngine {

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 15_000L

        private val BODY_METHODS = setOf("POST", "PUT", "PATCH")

        /** Per-address connect budget, so a dead address leaves time for the next. */
        const val CONNECT_TIMEOUT_MILLIS = 4_000L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .callTimeout(DEFAULT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
            .connectTimeout(CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
            .dns(Ipv4FirstDns)
            .build()
    }

    /**
     * OkHttp refuses POST/PUT/PATCH without a body, and several Jellyfin
     * endpoints (QuickConnect/Initiate, UserFavoriteItems, UserPlayedItems)
     * take none, so those get an empty one.
     */
    internal fun requestBody(request: HttpRequestSpec): okhttp3.RequestBody? {
        val type = (request.contentType ?: "application/json").toMediaType()
        return when {
            request.body != null -> request.body.toRequestBody(type)
            request.method.uppercase() in BODY_METHODS -> ByteArray(0).toRequestBody(type)
            else -> null
        }
    }

    override suspend fun execute(request: HttpRequestSpec): HttpResponseData {
        val callClient = request.timeoutMillis?.let {
            client.newBuilder().callTimeout(it, TimeUnit.MILLISECONDS).build()
        } ?: client

        val builder = Request.Builder().url(request.url)
        request.headers.forEach { (name, value) -> builder.header(name, value) }
        builder.method(request.method, requestBody(request))

        val call = callClient.newCall(builder.build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        continuation.resume(
                            HttpResponseData(it.code, it.body?.bytes() ?: ByteArray(0), it.headers.getDate("Date")?.time)
                        )
                    }
                }
            })
        }
    }
}

/**
 * Tries IPv4 addresses before IPv6. A `.local` name can resolve to an IPv6
 * link-local address first, and on a home LAN that connection often stalls
 * until it times out, which made `http://media-server.local:8096` look
 * unreachable while the IPv4 address answered at once.
 */
object Ipv4FirstDns : okhttp3.Dns {
    override fun lookup(hostname: String): List<java.net.InetAddress> =
        ipv4First(okhttp3.Dns.SYSTEM.lookup(hostname))

    fun ipv4First(addresses: List<java.net.InetAddress>): List<java.net.InetAddress> =
        addresses.sortedBy { if (it is java.net.Inet4Address) 0 else 1 }
}
