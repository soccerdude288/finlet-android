package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

// ViewingLedger (parent viewing report)
// Local, per-profile watch-time bookkeeping. Fed by the player's ~10s
// progress tick (a cheap increment), day-bucketed with java.time in an
// injected ZoneId so DST days bucket correctly (never manual 86 400s
// math), pruned to a rolling 8-week window. Pure logic — persistence and
// profile scoping live in the store layer, which keys one ledger per
// `server|profile` so a parent can read every profile's ledger from this
// device.
//
// Port of MovieTime/Core/ViewingLedger.swift (plus the `ledgerTitle`
// series grouping from AppStore.swift). The JSON shape matches the iOS
// Codable output: {"days":{"2026-08-03":{"itemID":{"title":…,"seconds":…}}}}.

@Serializable
data class ViewingLedger(
    /** Day key ("2026-08-03") → item id → title + seconds. */
    val days: MutableMap<String, MutableMap<String, TitleSeconds>> = mutableMapOf(),
) {

    /** One title's accumulated seconds within a day bucket. */
    @Serializable
    data class TitleSeconds(
        var title: String,
        var seconds: Double,
    )

    // Recording

    /** Adds [seconds] for one title into the day bucket containing [date]. */
    fun record(
        seconds: Double,
        itemID: String,
        title: String,
        date: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ) {
        if (seconds <= 0) return
        val key = dayKey(date, zone)
        val day = days.getOrPut(key) { mutableMapOf() }
        val entry = day.getOrPut(itemID) { TitleSeconds(title = title, seconds = 0.0) }
        entry.seconds += seconds
        entry.title = title
    }

    // Retention

    /**
     * Drops day buckets older than the rolling window ending on [now]'s
     * day. Calendar day-stepping (never 86 400 × n) so DST transitions
     * inside the window can't shift the cutoff.
     */
    fun prune(now: Instant, zone: ZoneId = ZoneId.systemDefault()) {
        val today = now.atZone(zone).toLocalDate()
        val cutoff = today.minusDays((RETENTION_DAYS - 1).toLong())
        val cutoffKey = dayKey(cutoff)
        days.keys.removeAll { it < cutoffKey }
    }

    // Report queries

    /** Total watch-seconds in one day bucket. */
    fun seconds(onDayKey: String): Double =
        days[onDayKey]?.values?.sumOf { it.seconds } ?: 0.0

    /** One report bar: a calendar day and its total watch-seconds. */
    data class DailyTotal(val date: LocalDate, val seconds: Double)

    /**
     * The last [count] calendar days ending on [now]'s day, oldest first —
     * one (date, seconds) pair per day, zero-filled so the report's bar
     * chart always has a full week of columns.
     */
    fun dailyTotals(
        count: Int,
        now: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<DailyTotal> {
        val today = now.atZone(zone).toLocalDate()
        return (count - 1 downTo 0).map { back ->
            val day = today.minusDays(back.toLong())
            DailyTotal(day, seconds(onDayKey = dayKey(day)))
        }
    }

    /** One most-watched row: a display title and its total watch-seconds. */
    data class TitleTotal(val title: String, val seconds: Double)

    /**
     * The most-watched titles across every retained day, most seconds
     * first, capped at [limit].
     */
    fun topTitles(limit: Int = 10): List<TitleTotal> {
        val byItem = HashMap<String, TitleSeconds>()
        for (day in days.values) {
            for ((itemID, entry) in day) {
                val merged = byItem.getOrPut(itemID) { TitleSeconds(title = entry.title, seconds = 0.0) }
                merged.seconds += entry.seconds
                merged.title = entry.title
            }
        }
        return byItem.values
            .sortedByDescending { it.seconds }
            .take(limit)
            .map { TitleTotal(it.title, it.seconds) }
    }

    /** True when nothing has ever been recorded (or everything was pruned). */
    val isEmpty: Boolean get() = days.values.all { it.isEmpty() }

    companion object {

        /** Rolling retention window (8 weeks including today's bucket). */
        const val RETENTION_DAYS = 8 * 7

        // Day bucketing (DST-safe)

        /**
         * Zero-padded "yyyy-MM-dd" for the CALENDAR day containing [date]
         * in [zone] — derived from the local date, so a 23- or 25-hour DST
         * day buckets by what the wall clock says, never by
         * seconds-since-epoch division. Zero-padding keeps the keys
         * lexicographically ordered, which is what [prune] compares
         * against. Locale.ROOT keeps the digits ASCII: an Arabic-locale
         * device would otherwise write keys that no longer sort or match.
         */
        fun dayKey(date: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
            dayKey(date.atZone(zone).toLocalDate())

        fun dayKey(day: LocalDate): String =
            String.format(Locale.ROOT, "%04d-%02d-%02d", day.year, day.monthValue, day.dayOfMonth)

        // Tick admission

        /**
         * How many watch-seconds one progress tick is worth. The position
         * delta since the previous tick gates ADMISSION — it must look
         * like real continuous playback (positive, and no bigger than
         * [cap]; a seek's implausible delta counts as zero and the next
         * tick re-baselines). What gets BOOKED is wall-clock time: the
         * lesser of the position delta and the wall interval since the
         * last tick, so a kid at 1× is unchanged while a grown-up at 2×
         * books 10s per 10s of real time, never 20. Pausing resets the
         * baseline upstream (the player clears its last tick), so wall
         * time spent paused is never booked.
         */
        fun tickSeconds(
            previousPosition: Double,
            currentPosition: Double,
            wallSeconds: Double,
            cap: Double = 30.0,
        ): Double {
            val delta = currentPosition - previousPosition
            if (delta <= 0 || delta > cap || wallSeconds <= 0) return 0.0
            return minOf(delta, wallSeconds)
        }

        /**
         * "Bluey · Ep 3: Keepy Uppy" for episodes, the plain name
         * otherwise — the report's most-watched list groups by what a
         * parent recognizes.
         */
        fun ledgerTitle(item: MediaItem): String {
            if (item.type == JellyfinItemType.EPISODE && !item.seriesName.isNullOrEmpty()) {
                val episode = item.indexNumber
                return if (episode != null) {
                    "${item.seriesName} · Ep $episode: ${item.name}"
                } else {
                    "${item.seriesName} · ${item.name}"
                }
            }
            return item.name
        }
    }
}
