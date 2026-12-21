package app.finlet.core.search

import app.finlet.core.jellyfin.MediaItem
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Forgiving title matching for kid search (port of FinletTVSearchMatcher.swift).
 *
 * Runs synchronously over the kid's already-visible library (`visibleItems`
 * output, never anything wider) so misspellings ("spongbob", "frozn"),
 * transpositions ("forzen"), word-order swaps ("bob sponge"), and run-together
 * words ("sponge bob") find their titles even when the server's substring
 * match misses them.
 */
object SearchMatcher {
    /** Words a kid (or dictation) adds that carry no meaning for a match. */
    val fillerWords: Set<String> = setOf(
        "the", "a", "an", "and", "of", "movie", "show", "episode",
    )

    /**
     * Lowercased, accents and fullwidth forms folded, apostrophes dropped
     * ("Olaf's" -> "olafs"), and every non-letter/digit replaced by a space.
     */
    fun normalize(text: String): String {
        // Most titles are ASCII, and a whole library is folded at once.
        val decomposed =
            if (text.all { it.code < 0x80 }) text else Normalizer.normalize(text, Normalizer.Form.NFKD)
        val out = StringBuilder(decomposed.length)
        var lastWasSpace = true
        for (raw in decomposed) {
            val type = Character.getType(raw).toByte()
            if (type == Character.NON_SPACING_MARK ||
                type == Character.ENCLOSING_MARK ||
                type == Character.COMBINING_SPACING_MARK
            ) {
                continue
            }
            if (raw == '\'' || raw == '\u2019' || raw == '\u2018') continue
            val ch = raw.lowercaseChar()
            if (ch.isLetterOrDigit()) {
                out.append(ch)
                lastWasSpace = false
            } else if (!lastWasSpace) {
                out.append(' ')
                lastWasSpace = true
            }
        }
        val end = if (out.isNotEmpty() && out[out.length - 1] == ' ') out.length - 1 else out.length
        return out.substring(0, end).lowercase(Locale.ROOT)
    }

    fun tokens(text: String): List<String> {
        val norm = normalize(text)
        return if (norm.isEmpty()) emptyList() else norm.split(' ')
    }

    /**
     * Typos allowed for a query word of this length. Short words must be
     * exact or a prefix: two-letter typos match everything.
     */
    fun allowedTypos(length: Int): Int = when {
        length < 4 -> 0
        length <= 6 -> 1
        else -> 2
    }

    /** How well one query word matches one title word, 0 (no) to 1 (exact). */
    fun wordScore(query: String, word: String): Double {
        if (query == word) return 1.0
        if (word.startsWith(query)) return if (query.length >= 2) 0.9 else 0.6
        if (query.length >= 3 && word.contains(query)) return 0.7
        val budget = allowedTypos(query.length)
        if (budget <= 0) return 0.0
        val distance = prefixDistance(query, word, limit = budget)
        if (distance > budget) return 0.0
        return 0.75 - distance * 0.1
    }

    /**
     * Smallest edit distance between [query] and any prefix of [word] whose
     * length is within [limit] of the query's — so a partly typed, partly
     * misspelled word ("spongbo") still reaches "spongebob".
     */
    fun prefixDistance(query: String, word: String, limit: Int): Int {
        val q = query.toCharArray()
        val w = word.toCharArray()
        var best = limit + 1
        val lower = maxOf(1, q.size - limit)
        val upper = minOf(w.size, q.size + limit)
        if (lower > upper) return best
        for (length in lower..upper) {
            best = minOf(best, osaDistance(q, w.copyOfRange(0, length), limit = limit))
            if (best == 0) break
        }
        return best
    }

    /**
     * Optimal string alignment distance (Levenshtein plus adjacent
     * transposition: "forzen" is one slip from "frozen"). Returns `limit + 1`
     * early once every path is over budget.
     */
    fun osaDistance(a: CharArray, b: CharArray, limit: Int): Int {
        if (a.isEmpty()) return b.size
        if (b.isEmpty()) return a.size
        if (abs(a.size - b.size) > limit) return limit + 1
        var prevPrev = IntArray(b.size + 1)
        var prev = IntArray(b.size + 1) { it }
        var current = IntArray(b.size + 1)
        for (i in 1..a.size) {
            current[0] = i
            var rowMin = current[0]
            for (j in 1..b.size) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var value = minOf(prev[j] + 1, current[j - 1] + 1, prev[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    value = minOf(value, prevPrev[j - 2] + 1)
                }
                current[j] = value
                if (value < rowMin) rowMin = value
            }
            if (rowMin > limit) return limit + 1
            val tmp = prevPrev
            prevPrev = prev
            prev = current
            current = tmp
        }
        return prev[b.size]
    }

    fun osaDistance(a: String, b: String, limit: Int): Int =
        osaDistance(a.toCharArray(), b.toCharArray(), limit)

    /** A precomputed view of one item's searchable text. */
    data class Entry(
        val item: MediaItem,
        val titleWords: List<String>,
        /** The title with no spaces: "sponge bob" finds "SpongeBob" and vice versa. */
        val compactTitle: String,
        /**
         * Genres and keyword tags: matched exactly or by prefix only, weighted
         * low so "dinosaur" finds dinosaur films without a typo in "frozen"
         * pulling in random keywords. Never shown to a kid.
         */
        val extraWords: Set<String>,
    ) {
        companion object {
            fun from(item: MediaItem): Entry {
                val words = tokens(item.name)
                val extra = buildSet {
                    for (text in item.genres.orEmpty()) addAll(tokens(text))
                    for (text in item.tags.orEmpty()) addAll(tokens(text))
                }
                return Entry(
                    item = item,
                    titleWords = words,
                    compactTitle = words.joinToString(""),
                    extraWords = extra,
                )
            }
        }
    }

    fun index(items: List<MediaItem>): List<Entry> = items.map(Entry::from)

    /**
     * Score for one entry, or null when it does not match. Every meaningful
     * query word must match some title word (in any order); a query that
     * matches only as one run-together word ("spongbob" vs "sponge bob") is
     * tried against [Entry.compactTitle].
     */
    fun score(query: String, entry: Entry): Double? = score(Query.from(query), entry)

    /** A query's words, folded once for the whole library. */
    class Query private constructor(
        internal val normalized: String,
        internal val words: List<String>,
    ) {
        companion object {
            fun from(text: String): Query {
                val all = tokens(text)
                return Query(all.joinToString(" "), all.filter { it !in fillerWords }.ifEmpty { all })
            }
        }
    }

    private fun score(query: Query, entry: Entry): Double? {
        val words = query.words
        if (words.isEmpty()) return null

        var total = 0.0
        var titleMatched = true
        for (word in words) {
            val best = entry.titleWords.maxOfOrNull { wordScore(word, it) } ?: 0.0
            if (best > 0.0) {
                total += best
            } else if (entry.extraWords.any { it == word || (word.length >= 3 && it.startsWith(word)) }) {
                total += 0.35
                titleMatched = false
            } else {
                total = -1.0
                break
            }
        }

        var result: Double? = null
        if (total > 0.0) {
            var score = total / words.size
            val firstQuery = words.first()
            val firstTitle = entry.titleWords.firstOrNull()
            if (titleMatched && firstTitle != null && wordScore(firstQuery, firstTitle) >= 0.9) {
                score += 0.15
            }
            if (titleMatched && query.normalized == entry.titleWords.joinToString(" ")) {
                score += 0.3
            }
            result = score
        }

        // Run-together form: "spongbob" against "spongebobsquarepants".
        val compactQuery = words.joinToString("")
        if (compactQuery.length >= 4) {
            val compactScore: Double? = if (entry.compactTitle.startsWith(compactQuery)) {
                0.95
            } else {
                val budget = allowedTypos(compactQuery.length)
                val distance = prefixDistance(compactQuery, entry.compactTitle, limit = budget)
                if (distance <= budget) 0.8 - distance * 0.1 else null
            }
            if (compactScore != null) {
                result = maxOf(result ?: 0.0, compactScore)
            }
        }
        return result
    }

    /**
     * Matching items, best first; ties keep the input order (the library's
     * own name order).
     */
    fun search(query: String, entries: List<Entry>, limit: Int = 60): List<MediaItem> {
        val folded = Query.from(query)
        if (folded.words.isEmpty()) return emptyList()
        data class Hit(val offset: Int, val score: Double, val item: MediaItem)
        val hits = ArrayList<Hit>()
        entries.forEachIndexed { offset, entry ->
            val value = score(folded, entry)
            if (value != null) hits.add(Hit(offset, value, entry.item))
        }
        hits.sortWith(
            Comparator { a, b ->
                val cmp = b.score.compareTo(a.score)
                if (cmp != 0) cmp else a.offset.compareTo(b.offset)
            },
        )
        return hits.take(limit).map { it.item }
    }

    /**
     * Local matches first (they are ranked), then anything else the server
     * found, de-duplicated by id. The caller still passes the result through
     * `visibleItems`: server results arrive unfiltered.
     */
    fun merge(local: List<MediaItem>, server: List<MediaItem>): List<MediaItem> {
        val seen = HashSet<String>(local.size + server.size)
        val out = ArrayList<MediaItem>(local.size + server.size)
        for (item in local) {
            if (seen.add(item.id)) out.add(item)
        }
        for (item in server) {
            if (seen.add(item.id)) out.add(item)
        }
        return out
    }
}
