package app.finlet.core.connection

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * A URL that outlives this session: the TV's home screen loads it days later,
 * with nothing to re-resolve the server for it. So it carries the [saved]
 * address, not the one the session happens to be talking to ([pinned], which
 * may be an IP literal a name resolved to). A URL on any other host is left
 * alone. Port of `AppStore.portableURL`.
 */
fun portableUrl(url: String, pinned: HttpUrl?, saved: HttpUrl?): String {
    if (pinned == null || saved == null || pinned == saved) return url
    val parsed = url.toHttpUrlOrNull() ?: return url
    if (parsed.scheme != pinned.scheme || parsed.host != pinned.host || parsed.port != pinned.port) return url
    return parsed.newBuilder().scheme(saved.scheme).host(saved.host).port(saved.port).build().toString()
}
