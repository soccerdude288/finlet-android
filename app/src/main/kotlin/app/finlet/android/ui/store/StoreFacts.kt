package app.finlet.android.ui.store

import app.finlet.android.ui.home.HeroCopy
import app.finlet.core.jellyfin.MediaItem

/** What a case says about its title: only what the server knows. */
internal data class StoreFacts(
    val title: String,
    val tagline: String?,
    val synopsis: String?,
    val rating: String?,
    /** "2005 · 1 hr 33 min", "2004 · 3 Seasons". */
    val line: String,
    val genres: String,
) {
    companion object {
        fun of(item: MediaItem) = StoreFacts(
            title = item.name,
            tagline = item.tagline,
            synopsis = item.overview?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() },
            rating = item.officialRating?.trim()?.takeIf { it.isNotEmpty() },
            line = listOfNotNull(
                item.productionYear?.toString(),
                if (item.isSeries) {
                    item.childCount?.takeIf { it > 0 }?.let { if (it == 1) "1 Season" else "$it Seasons" }
                } else {
                    HeroCopy.runtimeText(item)
                },
            ).joinToString(" · "),
            genres = item.genres.orEmpty().take(3).joinToString(" · "),
        )
    }

    /** "PG · 2005 · 1 hr 33 min". */
    val meta: String get() = listOfNotNull(rating, line.takeIf { it.isNotEmpty() }).joinToString(" · ")
}
