package app.finlet.android.download

import app.finlet.android.data.SecureStore
import app.finlet.android.session.SessionStore
import app.finlet.core.download.DownloadRecord
import app.finlet.core.persistence.PersistenceStore
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Where and as whom one transfer talks to its server. Held in memory only. */
class DownloadAccess(
    val baseUrl: HttpUrl,
    val userId: String,
    val token: String,
    /** Nobody is connected there now, so who answers is asked before the token goes to it. */
    val remembered: Boolean = false,
)

/**
 * A transfer outlives the profile that asked for it, and uses that profile's
 * sign-in and no one else's: a kid must not be asked to fetch what a grown-up
 * queued. That is the session's own while they are the one who is in, else
 * the one stored here. Without it, it waits. Signing out deletes the tokens,
 * so a signed-out server's queue waits too.
 */
class DownloadCredentials(
    private val session: SessionStore,
    private val vault: SecureStore,
    private val persistence: PersistenceStore,
) {
    private val serializer = MapSerializer(String.serializer(), String.serializer())

    /** The last address that answered, by server: all a restarted service has. */
    private var addresses: Map<String, String> = persistence.load(ADDRESSES, serializer) ?: emptyMap()

    @Synchronized
    fun remember(serverId: String, url: HttpUrl) {
        if (addresses[serverId] == url.toString()) return
        addresses = addresses + (serverId to url.toString())
        persistence.save(ADDRESSES, serializer, addresses)
    }

    @Synchronized
    fun forget(serverId: String) {
        if (serverId !in addresses) return
        addresses = addresses - serverId
        persistence.save(ADDRESSES, serializer, addresses)
    }

    @Synchronized
    private fun remembered(serverId: String): HttpUrl? = addresses[serverId]?.toHttpUrlOrNull()

    fun of(record: DownloadRecord): DownloadAccess? {
        val requester = record.requestedBy ?: return null
        val token = session.currentToken(record.serverId, requester) ?: vault.token(record.serverId, requester) ?: return null
        val isActive = session.activeServerId.value == record.serverId
        val url = (if (isActive) session.connectedAddress(record.serverId) else remembered(record.serverId)) ?: return null
        return DownloadAccess(url, requester, token, remembered = !isActive)
    }

    private companion object {
        const val ADDRESSES = "downloadServerAddresses"
    }
}
