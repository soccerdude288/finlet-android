package app.finlet.core.library

import app.finlet.core.jellyfin.MediaItem
import java.text.Normalizer

/** A letter on a grid's A–Z rail and the first title filed under it. */
data class GridLetterEntry(val letter: String, val itemId: String)

/** The A–Z rail's letters (UX-15), filed the way the server's SortName files titles. */
object GridLetterIndex {
    private val articles = setOf("the", "a", "an")
    private val combiningMarks = Regex("\\p{Mn}+")

    /** [name] without a leading "The", "A" or "An", accents folded, lowercase. */
    fun sortName(name: String): String {
        val words = name.split(' ').filter { it.isNotEmpty() }
        val filed = if (words.size > 1 && words.first().lowercase() in articles) words.drop(1) else words
        return Normalizer.normalize(filed.joinToString(" "), Normalizer.Form.NFD)
            .replace(combiningMarks, "")
            .lowercase()
    }

    /** A to Z, or "#" for digits, symbols and other alphabets. */
    fun letter(name: String): String {
        val first = sortName(name).firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()
        return if (first != null && first in 'A'..'Z') first.toString() else "#"
    }

    /**
     * Each letter present, with the first item (in grid order) under it. The
     * rail always reads alphabetically, "#" first, or Z to A when the grid
     * runs that way, even if the server files a title elsewhere: the jump then
     * lands on that letter's first title wherever it sits.
     */
    fun entries(items: List<MediaItem>): List<GridLetterEntry> {
        val firstIds = LinkedHashMap<String, String>()
        for (item in items) firstIds.putIfAbsent(letter(item.name), item.id)
        // "#" sorts before "A", so plain string order serves both directions.
        val letters = firstIds.keys.sorted()
        val descending = firstIds.keys.firstOrNull().orEmpty() > firstIds.keys.lastOrNull().orEmpty()
        return (if (descending) letters.reversed() else letters)
            .map { GridLetterEntry(it, firstIds.getValue(it)) }
    }
}
