package app.finlet.android.ui.store

import app.finlet.android.download.SaveMark
import app.finlet.android.ui.home.ShelfCaption
import app.finlet.android.ui.posterCardAnnouncement
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.GridCardState

/** What a row of the list form says, seen or read aloud: what the card, its badges and the panel say in the shop. */
internal object StoreRowWords {
    /** "PG · 2005 · 1 hr 33 min · Watched · Saved". */
    fun of(item: MediaItem, fraction: Double?, mark: SaveMark?, needsServer: Boolean, starting: Boolean): String = listOfNotNull(
        "Starting…".takeIf { starting },
        StoreFacts.of(item).meta.takeIf { it.isNotEmpty() },
        // A card's own words for it, so a title says the same here as on Home.
        posterCardAnnouncement(
            title = item.name,
            played = GridCardState.isPlayed(item),
            resumeFraction = fraction?.takeIf { resumes(it) },
            unavailableOffline = needsServer,
            detail = ShelfCaption.timeLeft(item, fraction),
            save = mark,
        ).state,
    ).joinToString(" · ")

    fun resumes(fraction: Double?): Boolean = (fraction ?: 0.0) > 0.01

    fun play(fraction: Double?): String = if (resumes(fraction)) "Resume" else "Play"

    fun offlineNote(hasSaved: Boolean): String = if (hasSaved) {
        "Lost the connection. You can look around, and play what's saved on this TV."
    } else {
        "Lost the connection. You can look around; playing needs the server."
    }
}

/** The list form's rows: a heading before each section, then its titles. */
internal class StoreRows(val rows: List<Row>) {
    /** [itemId] is null in a heading. */
    class Row(val section: Int, val itemId: String?)

    private val heads: List<Int> = rows.indices.filter { rows[it].itemId == null }

    /** The row to begin at: [itemId], or else the first title. */
    fun start(itemId: String?): Int = rows.indexOfFirst { it.itemId != null && it.itemId == itemId }.takeIf { it >= 0 } ?: firstOf(0)

    /** The first title of a section, or -1. */
    fun firstOf(section: Int): Int = heads.getOrNull(section)?.plus(1) ?: -1

    /** Where a jump from [row] lands: the next section's first title, or this one's, and from there the one before's. -1 past the ends. */
    fun jump(row: Int, forward: Boolean): Int {
        val here = rows.getOrNull(row)?.section ?: return -1
        val to = if (forward) here + 1 else if (row > firstOf(here)) here else here - 1
        return firstOf(to)
    }

    companion object {
        fun of(sections: List<app.finlet.core.store.ShelfListSection>) = StoreRows(
            sections.flatMapIndexed { n, s -> listOf(Row(n, null)) + s.items.map { Row(n, it.itemId) } },
        )
    }
}
