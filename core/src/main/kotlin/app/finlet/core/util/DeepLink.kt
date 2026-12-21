package app.finlet.core.util

/**
 * `finlet://` deep links shared with iOS / tvOS (Top Shelf, Spotlight, Siri
 * Continue Watching). Host is the verb; the path carries the item id.
 *
 * - `finlet://item/<id>` — open Detail
 * - `finlet://play/<id>` — open Detail and start playback
 * - `finlet://continue` — play the most recent Keep Watching / Next Up item
 */
sealed class DeepLink {
    data class Item(val id: String) : DeepLink()
    data class Play(val id: String) : DeepLink()
    data object Continue : DeepLink()

    fun toUri(): String = when (this) {
        is Item -> "finlet://item/$id"
        is Play -> "finlet://play/$id"
        Continue -> "finlet://continue"
    }

    companion object {
        /**
         * Parses a `finlet://` URI. Returns null for wrong scheme, unknown
         * host, or `item`/`play` without an id path segment.
         */
        fun parse(raw: String?): DeepLink? {
            if (raw.isNullOrBlank()) return null
            val uri = runCatching { java.net.URI(raw.trim()) }.getOrNull() ?: return null
            if (!uri.scheme.equals("finlet", ignoreCase = true)) return null
            val host = uri.host ?: return null
            val id = uri.path
                ?.trim('/')
                ?.takeIf { it.isNotEmpty() }
                ?.substringBefore('/')
                ?.takeIf { it.isNotEmpty() }
            return when (host.lowercase()) {
                "continue" -> Continue
                "item" -> id?.let(::Item)
                "play" -> id?.let(::Play)
                else -> null
            }
        }
    }
}
