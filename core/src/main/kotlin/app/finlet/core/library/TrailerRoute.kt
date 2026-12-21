package app.finlet.core.library

import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.RemoteTrailer
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** How Detail's Trailer button plays. */
sealed interface TrailerRoute {
    /**
     * A trailer stored on the server, played in the app's own player. Already
     * gated like extras, so kids may have it.
     */
    data class Local(val trailer: MediaItem) : TrailerRoute

    /**
     * Hand-off to the YouTube app. Grown-ups only: it leaves the app for a
     * service the kid filter can't reach.
     */
    data class YouTube(val videoId: String) : TrailerRoute

    companion object {
        /**
         * Local beats YouTube. A kid profile never gets [YouTube], whatever
         * the title carries, and [canOpen] isn't even asked.
         */
        fun resolve(
            localTrailers: List<MediaItem>,
            remoteTrailers: List<RemoteTrailer>?,
            isGrownUp: Boolean,
            canOpen: (videoId: String) -> Boolean,
        ): TrailerRoute? {
            localTrailers.firstOrNull()?.let { return Local(it) }
            if (!isGrownUp) return null
            return remoteTrailers.orEmpty()
                .filter { it.isYouTube }
                .mapNotNull { it.url?.let(YouTubeLinks::videoId) }
                .firstOrNull(canOpen)
                ?.let(::YouTube)
        }
    }
}

object YouTubeLinks {
    private val PATH_KINDS = setOf("shorts", "embed", "live", "v")

    /** The video id of a watch, short, embed, live or youtu.be link. */
    fun videoId(link: String): String? {
        val uri = runCatching { URI(link.trim()) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val path = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        val candidate = when {
            host == "youtu.be" -> path.firstOrNull()
            !isYouTubeHost(host) -> null
            path.isEmpty() || path.first() == "watch" -> queryValue(uri.rawQuery, "v")
            path.first() in PATH_KINDS -> path.getOrNull(1)
            else -> null
        }
        return candidate?.takeIf(::isPlausibleId)
    }

    /**
     * YouTube ids are URL-safe base64. Anything else is refused rather than
     * escaped into a URL handed to another app.
     */
    fun isPlausibleId(id: String): Boolean =
        id.length in 1..64 && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

    private fun isYouTubeHost(host: String): Boolean =
        listOf("youtube.com", "youtube-nocookie.com").any { host == it || host.endsWith(".$it") }

    private fun queryValue(rawQuery: String?, name: String): String? =
        rawQuery?.split('&')
            ?.firstOrNull { it.substringBefore('=') == name }
            ?.substringAfter('=', "")
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
}
