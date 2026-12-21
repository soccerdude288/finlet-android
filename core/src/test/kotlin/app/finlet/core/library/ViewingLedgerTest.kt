package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class ViewingLedgerTest {

    private val zone: ZoneId = ZoneId.of("UTC")

    private fun date(
        year: Int, month: Int, day: Int,
        hour: Int = 12, minute: Int = 0,
        zone: ZoneId = this.zone,
    ): Instant = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant()

    // Day keys

    @Test
    fun `day key is zero padded calendar day`() {
        assertEquals("2026-08-03", ViewingLedger.dayKey(date(2026, 8, 3), zone))
        assertEquals("2026-12-31", ViewingLedger.dayKey(date(2026, 12, 31), zone))
    }

    @Test
    fun `day key buckets late evening into same calendar day`() {
        val lateNight = date(2026, 8, 3, hour = 23, minute = 59)
        assertEquals("2026-08-03", ViewingLedger.dayKey(lateNight, zone))
        val justAfterMidnight = date(2026, 8, 4, hour = 0, minute = 1)
        assertEquals("2026-08-04", ViewingLedger.dayKey(justAfterMidnight, zone))
    }

    /**
     * DST-safety: the US spring-forward day (23 wall-clock hours) must
     * bucket by calendar day, which epoch-division by 86 400 gets wrong
     * around the transition.
     */
    @Test
    fun `day key is DST safe across spring forward`() {
        val newYork = ZoneId.of("America/New_York")
        // 2026-03-08 is the US spring-forward date.
        val beforeJump = date(2026, 3, 8, hour = 1, minute = 30, zone = newYork)
        val afterJump = date(2026, 3, 8, hour = 23, minute = 30, zone = newYork)
        assertEquals("2026-03-08", ViewingLedger.dayKey(beforeJump, newYork))
        assertEquals("2026-03-08", ViewingLedger.dayKey(afterJump, newYork))
        val nextDay = date(2026, 3, 9, hour = 0, minute = 30, zone = newYork)
        assertEquals("2026-03-09", ViewingLedger.dayKey(nextDay, newYork))
    }

    // Tick admission

    @Test
    fun `tick seconds admits small forward deltas`() {
        assertEquals(10.0, ViewingLedger.tickSeconds(100.0, 110.0, wallSeconds = 10.0), 0.0)
        assertEquals(30.0, ViewingLedger.tickSeconds(0.0, 30.0, wallSeconds = 30.0), 0.0)
    }

    @Test
    fun `tick seconds rejects seeks and backward jumps`() {
        // A forward seek looks like a huge delta — not watch time.
        assertEquals(0.0, ViewingLedger.tickSeconds(100.0, 500.0, wallSeconds = 10.0), 0.0)
        // Backward (rewind/seek) is never negative watch time.
        assertEquals(0.0, ViewingLedger.tickSeconds(100.0, 50.0, wallSeconds = 10.0), 0.0)
        // No movement (paused-adjacent) adds nothing.
        assertEquals(0.0, ViewingLedger.tickSeconds(100.0, 100.0, wallSeconds = 10.0), 0.0)
    }

    /**
     * Pins the WALL-CLOCK semantic: the ledger books real time in front of
     * the screen. At 2x a 10s wall gap advances the position 20s — 10s is
     * booked, never 20. Kids at 1x are unchanged (delta == wall).
     */
    @Test
    fun `tick seconds books wall clock not content clock at double speed`() {
        assertEquals(10.0, ViewingLedger.tickSeconds(100.0, 120.0, wallSeconds = 10.0), 0.0)
        // 1x: delta and wall agree.
        assertEquals(10.0, ViewingLedger.tickSeconds(100.0, 110.0, wallSeconds = 10.0), 0.0)
        // Degenerate wall intervals (clock skew) book nothing.
        assertEquals(0.0, ViewingLedger.tickSeconds(100.0, 110.0, wallSeconds = 0.0), 0.0)
        assertEquals(0.0, ViewingLedger.tickSeconds(100.0, 110.0, wallSeconds = -5.0), 0.0)
    }

    // Recording

    @Test
    fun `record accumulates per day and per title`() {
        val ledger = ViewingLedger()
        val day = date(2026, 8, 3)
        ledger.record(seconds = 10.0, itemID = "m1", title = "Ocean", date = day, zone = zone)
        ledger.record(seconds = 20.0, itemID = "m1", title = "Ocean", date = day, zone = zone)
        ledger.record(seconds = 5.0, itemID = "m2", title = "Space", date = day, zone = zone)

        assertEquals(35.0, ledger.seconds(onDayKey = "2026-08-03"), 0.0)
        assertEquals(30.0, ledger.days["2026-08-03"]?.get("m1")?.seconds)
        assertEquals("Space", ledger.days["2026-08-03"]?.get("m2")?.title)
    }

    @Test
    fun `record splits across calendar days`() {
        val ledger = ViewingLedger()
        ledger.record(10.0, "m1", "Ocean", date(2026, 8, 3, hour = 23, minute = 58), zone)
        ledger.record(10.0, "m1", "Ocean", date(2026, 8, 4, hour = 0, minute = 2), zone)

        assertEquals(10.0, ledger.seconds(onDayKey = "2026-08-03"), 0.0)
        assertEquals(10.0, ledger.seconds(onDayKey = "2026-08-04"), 0.0)
    }

    @Test
    fun `record ignores non positive seconds`() {
        val ledger = ViewingLedger()
        ledger.record(0.0, "m1", "Ocean", date(2026, 8, 3), zone)
        ledger.record(-5.0, "m1", "Ocean", date(2026, 8, 3), zone)
        assertTrue(ledger.isEmpty)
    }

    // Retention pruning

    @Test
    fun `prune keeps exactly the rolling eight weeks`() {
        val ledger = ViewingLedger()
        val now = date(2026, 8, 3)
        val today = LocalDate.ofInstant(now, zone)
        // Oldest retained day: 55 days back (8x7 - 1).
        val oldestKept = date(today.minusDays(55))
        val justDropped = date(today.minusDays(56))
        ledger.record(10.0, "a", "A", oldestKept, zone)
        ledger.record(10.0, "b", "B", justDropped, zone)
        ledger.record(10.0, "c", "C", now, zone)

        ledger.prune(now = now, zone = zone)

        assertEquals(2, ledger.days.size)
        assertNotNull(ledger.days[ViewingLedger.dayKey(oldestKept, zone)])
        assertNull(ledger.days[ViewingLedger.dayKey(justDropped, zone)])
    }

    private fun date(day: LocalDate): Instant =
        day.atStartOfDay(zone).plusHours(12).toInstant()

    // Report queries

    @Test
    fun `daily totals zero fills and orders oldest first`() {
        val ledger = ViewingLedger()
        val now = date(2026, 8, 3)
        ledger.record(120.0, "m1", "Ocean", now, zone)
        val yesterday = date(LocalDate.ofInstant(now, zone).minusDays(1))
        ledger.record(60.0, "m1", "Ocean", yesterday, zone)

        val week = ledger.dailyTotals(count = 7, now = now, zone = zone)

        assertEquals(7, week.size)
        assertEquals(120.0, week.last().seconds, 0.0)   // today last
        assertEquals(60.0, week[5].seconds, 0.0)        // yesterday
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0, 0.0), week.take(5).map { it.seconds })
        assertEquals(LocalDate.of(2026, 8, 3), week.last().date)
        assertEquals(LocalDate.of(2026, 7, 28), week.first().date)
    }

    @Test
    fun `top titles merges across days and caps`() {
        val ledger = ViewingLedger()
        val now = date(2026, 8, 3)
        val yesterday = date(LocalDate.ofInstant(now, zone).minusDays(1))
        ledger.record(100.0, "m1", "Ocean", now, zone)
        ledger.record(50.0, "m1", "Ocean", yesterday, zone)
        ledger.record(120.0, "m2", "Space", now, zone)
        for (index in 0 until 12) {
            ledger.record((index + 1).toDouble(), "x$index", "T$index", now, zone)
        }

        val top = ledger.topTitles(limit = 10)

        assertEquals(10, top.size)
        assertEquals("Ocean", top.first().title)
        assertEquals(150.0, top.first().seconds, 0.0)
        assertEquals("Space", top[1].title)
    }

    // Series grouping (ledgerTitle)

    @Test
    fun `episodes group under series with episode number`() {
        val episode = MediaItem(
            id = "e1", name = "Keepy Uppy", type = JellyfinItemType.EPISODE,
            seriesName = "Bluey", indexNumber = 3,
        )
        assertEquals("Bluey · Ep 3: Keepy Uppy", ViewingLedger.ledgerTitle(episode))
    }

    @Test
    fun `episodes without an index still group under series`() {
        val episode = MediaItem(
            id = "e1", name = "Keepy Uppy", type = JellyfinItemType.EPISODE,
            seriesName = "Bluey",
        )
        assertEquals("Bluey · Keepy Uppy", ViewingLedger.ledgerTitle(episode))
    }

    @Test
    fun `movies and series-less episodes use the plain name`() {
        val movie = MediaItem(id = "m1", name = "Ocean", type = JellyfinItemType.MOVIE)
        assertEquals("Ocean", ViewingLedger.ledgerTitle(movie))
        val orphan = MediaItem(id = "e2", name = "Solo", type = JellyfinItemType.EPISODE)
        assertEquals("Solo", ViewingLedger.ledgerTitle(orphan))
    }

    // Persistence shape

    @Test
    fun `json round trip preserves days and titles`() {
        val ledger = ViewingLedger()
        ledger.record(90.0, "m1", "Ocean", date(2026, 8, 3), zone)
        ledger.record(30.0, "m2", "Space", date(2026, 8, 4), zone)

        val encoded = Json.encodeToString(ViewingLedger.serializer(), ledger)
        val decoded = Json.decodeFromString(ViewingLedger.serializer(), encoded)

        assertEquals(ledger, decoded)
        assertEquals(90.0, decoded.seconds(onDayKey = "2026-08-03"), 0.0)
    }

    @Test
    fun `decodes the ios codable shape`() {
        val blob = """{"days":{"2026-08-03":{"m1":{"title":"Ocean","seconds":90}}}}"""
        val decoded = Json.decodeFromString(ViewingLedger.serializer(), blob)
        assertEquals(90.0, decoded.seconds(onDayKey = "2026-08-03"), 0.0)
        assertEquals("Ocean", decoded.days["2026-08-03"]?.get("m1")?.title)
    }

    @Test
    fun dayKeyIgnoresTheDeviceLocale() {
        val previous = java.util.Locale.getDefault()
        try {
            // Arabic (Egypt) formats %d with Arabic-Indic digits.
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG-u-nu-arab"))
            assertEquals("2026-08-03", ViewingLedger.dayKey(java.time.LocalDate.of(2026, 8, 3)))
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }
}
