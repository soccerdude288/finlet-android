package app.finlet.core.connection

import app.finlet.core.jellyfin.HttpEngine
import app.finlet.core.jellyfin.HttpRequestSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl

/**
 * Checks whether a Jellyfin base URL answers `GET {url}/System/Info/Public`
 * within a short timeout. Used to verify discovered/typed servers and to
 * drive multi-address failover (see [ConnectionResolver]).
 */
class ConnectionProber(
    private val engine: HttpEngine,
) : ConnectionProbing {

    override suspend fun isReachable(url: HttpUrl, timeoutMillis: Long): Boolean = publicInfo(url, timeoutMillis) != null

    override suspend fun answersAs(serverId: String, url: HttpUrl, timeoutMillis: Long): Boolean {
        val info = publicInfo(url, timeoutMillis) ?: return false
        // One that doesn't say is taken at its address.
        val id = (info["Id"] as? JsonPrimitive)?.contentOrNull
        return id.isNullOrEmpty() || id == serverId
    }

    private suspend fun publicInfo(url: HttpUrl, timeoutMillis: Long): JsonObject? {
        val probeUrl = url.newBuilder()
            .addPathSegment("System")
            .addPathSegment("Info")
            .addPathSegment("Public")
            .build()
        val response = runCatching {
            engine.execute(
                HttpRequestSpec(url = probeUrl.toString(), timeoutMillis = timeoutMillis)
            )
        }.getOrNull() ?: return null
        if (response.status != 200) return null
        // Lightweight validation: at minimum a JSON object (older servers
        // vary in optional fields).
        return runCatching {
            Json.parseToJsonElement(response.body.decodeToString())
        }.getOrNull() as? JsonObject
    }
}
