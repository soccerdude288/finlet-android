package app.finlet.core.library

/** One of this app's rows already on the TV's home screen. */
data class ExistingHomeProgram(
    val rowId: Long,
    /** The item id it was written for; null when someone else's write left none. */
    val itemId: String?,
    /** False once the viewer removed it from the home screen. */
    val browsable: Boolean,
    val engagementMillis: Long,
)

/** One program to write: what, and when the viewer last engaged with it. */
data class HomeProgramWrite(
    val item: TopShelfSnapshot.Item,
    val engagementMillis: Long,
    /** Place in its row, first is 0. */
    val position: Int,
)

/**
 * The fewest writes that make the home screen show exactly what it should:
 * rows are updated where they are (a delete-and-insert makes the launcher
 * reshuffle, and forgets what the viewer removed), and anything not wanted
 * any more goes, which is what takes a newly blocked title down.
 */
data class HomeProgramPlan(
    val deletes: List<Long>,
    val updates: List<Pair<Long, HomeProgramWrite>>,
    val inserts: List<HomeProgramWrite>,
    /** Titles the viewer removed, by item id: when they had last engaged with each. */
    val removed: Map<String, Long>,
) {
    companion object {
        /** Removals remembered; the oldest go first. */
        const val MAX_REMOVED = 200

        /** This TV's clock and the server's stamp the same stop a little apart. */
        const val SAME_ENGAGEMENT_MILLIS = 60_000L

        /**
         * A title the viewer took off the home screen stays off until they
         * engage with it again: until its engagement time passes the one it
         * was removed with. A title with no time of its own (the next episode
         * of a show) stays off until it has one.
         */
        fun make(
            wanted: List<TopShelfSnapshot.Item>,
            existing: List<ExistingHomeProgram>,
            removed: Map<String, Long>,
            nowMillis: Long,
        ): HomeProgramPlan {
            val deletes = mutableListOf<Long>()
            val rows = HashMap<String, ExistingHomeProgram>()
            val known = LinkedHashMap(removed)
            for (row in existing) {
                val id = row.itemId
                when {
                    id == null -> deletes += row.rowId
                    !row.browsable -> {
                        known[id] = maxOf(row.engagementMillis, known[id] ?: Long.MIN_VALUE)
                        deletes += row.rowId
                    }
                    id in rows -> deletes += row.rowId
                    else -> rows[id] = row
                }
            }
            val updates = mutableListOf<Pair<Long, HomeProgramWrite>>()
            val inserts = mutableListOf<HomeProgramWrite>()
            val shown = wanted.distinctBy { it.id }.filter { item ->
                val removedAt = known[item.id] ?: return@filter true
                val engaged = item.lastEngagementMillis
                (engaged != null && engaged - SAME_ENGAGEMENT_MILLIS > removedAt).also { if (it) known.remove(item.id) }
            }
            shown.forEachIndexed { index, item ->
                val row = rows.remove(item.id)
                val write = HomeProgramWrite(
                    item = item,
                    // Rows are ordered by this, newest first: one with no time
                    // of its own keeps the one it was given, in row order.
                    engagementMillis = item.lastEngagementMillis ?: row?.engagementMillis ?: (nowMillis - index),
                    position = index,
                )
                if (row != null) updates += row.rowId to write else inserts += write
            }
            deletes += rows.values.map { it.rowId }
            return HomeProgramPlan(deletes, updates, inserts, newest(known))
        }

        /** The removals in [existing], on top of those already known. */
        fun noteRemoved(existing: List<ExistingHomeProgram>, removed: Map<String, Long>): Map<String, Long> =
            make(emptyList(), existing, removed, nowMillis = 0).removed

        private fun newest(removed: Map<String, Long>): Map<String, Long> =
            if (removed.size <= MAX_REMOVED) {
                removed
            } else {
                removed.entries.sortedByDescending { it.value }.take(MAX_REMOVED).associate { it.key to it.value }
            }
    }
}
