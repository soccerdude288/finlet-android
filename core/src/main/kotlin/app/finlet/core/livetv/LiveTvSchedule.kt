package app.finlet.core.livetv

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

object LiveTvSchedule {
    /** The time axis snaps to half hours. */
    val slot: Duration = Duration.ofMinutes(30)

    /** How much guide one fetch covers. */
    val page: Duration = Duration.ofHours(6)

    /** How far ahead the server's guide goes. */
    val horizon: Duration = Duration.ofDays(7)

    /** Channels per programme request, so the top rows arrive first and the rest load alongside. */
    const val CHANNEL_CHUNK = 40

    /** [date] floored to the half hour. */
    fun slotStart(date: Instant): Instant =
        Instant.ofEpochSecond(Math.floorDiv(date.epochSecond, slot.seconds) * slot.seconds)

    fun <T> chunks(values: List<T>, size: Int = CHANNEL_CHUNK): List<List<T>> = values.chunked(size)

    data class NowAndNext(val now: LiveTvProgram?, val next: LiveTvProgram?)

    /** What is on and what follows, from one channel's programmes in any order. */
    fun nowAndNext(programs: List<LiveTvProgram>, at: Instant): NowAndNext {
        val sorted = programs.sortedBy { it.start }
        val now = sorted.firstOrNull { it.isAiring(at) }
        val next = sorted.firstOrNull { it.start >= (now?.end ?: at) }
        return NowAndNext(now, next)
    }

    /** Merges a new page in by programme id, dropping what ended before [keepAfter]. */
    fun merge(
        existing: List<LiveTvProgram>,
        incoming: List<LiveTvProgram>,
        keepAfter: Instant,
    ): List<LiveTvProgram> {
        val byId = LinkedHashMap<String, LiveTvProgram>()
        (existing + incoming).forEach { if (it.end > keepAfter) byId[it.id] = it }
        return byId.values.sortedWith(compareBy({ it.start }, { it.id }))
    }
}

/**
 * One cell in a channel's guide row: a programme, or a gap the guide has no
 * listing for (kept as a cell so Up/Down never skips a row).
 */
data class LiveTvGuideCell(
    val id: String,
    val program: LiveTvProgram?,
    /** Span clipped to the guide window. */
    val start: Instant,
    val end: Instant,
) {
    val durationSeconds: Long get() = Duration.between(start, end).seconds
    fun contains(at: Instant): Boolean = start <= at && at < end
}

object LiveTvGuideLayout {
    /**
     * One channel's programmes across `[from, to)`, clipped to the window
     * with filler cells for gaps. Cells are contiguous, so a row is exactly
     * as wide as the window.
     */
    fun cells(channelId: String, programs: List<LiveTvProgram>, from: Instant, to: Instant): List<LiveTvGuideCell> {
        if (to <= from) return emptyList()
        val cells = mutableListOf<LiveTvGuideCell>()
        var cursor = from
        programs
            .filter { it.end > from && it.start < to && it.durationSeconds > 0 }
            .sortedBy { it.start }
            .forEach { program ->
                val start = maxOf(program.start, cursor)
                val end = minOf(program.end, to)
                if (end <= start) return@forEach
                if (start > cursor) cells += gap(channelId, cursor, start)
                cells += LiveTvGuideCell(program.id, program, start, end)
                cursor = end
            }
        if (cursor < to) cells += gap(channelId, cursor, to)
        return cells
    }

    private fun gap(channelId: String, from: Instant, to: Instant) =
        LiveTvGuideCell("gap-$channelId-${from.epochSecond}", null, from, to)

    /** Half-hour ticks for the time header. */
    fun ticks(from: Instant, to: Instant): List<Instant> {
        var tick = LiveTvSchedule.slotStart(from)
        if (tick < from) tick += LiveTvSchedule.slot
        return generateSequence(tick) { it + LiveTvSchedule.slot }.takeWhile { it < to }.toList()
    }
}

object LiveTvChannelStep {
    /**
     * The channel [delta] places from [currentId] in guide order, wrapping
     * like a cable box. Null when there is nowhere to go.
     */
    fun channel(currentId: String?, delta: Int, channels: List<LiveTvChannel>): LiveTvChannel? {
        if (channels.isEmpty() || delta == 0) return null
        val index = channels.indexOfFirst { it.id == currentId }
        if (index < 0) return channels.first()
        val next = Math.floorMod(index + delta, channels.size)
        return if (next == index) null else channels[next]
    }
}

/** Guide wording. Clock times come from the caller, which knows the device's 12/24-hour setting. */
object LiveTvFormat {
    fun timeRange(program: LiveTvProgram, time: (Instant) -> String): String =
        "${time(program.start)} – ${time(program.end)}"

    fun remaining(program: LiveTvProgram, now: Instant): String {
        val minutes = maxOf(1L, Duration.between(now, program.end).toMinutes())
        return if (minutes >= 60) "${minutes / 60} hr ${minutes % 60} min left" else "$minutes min left"
    }

    fun day(date: Instant, now: Instant, zone: ZoneId, locale: Locale): String {
        val day = date.atZone(zone).toLocalDate()
        val today = now.atZone(zone).toLocalDate()
        return when (day) {
            today -> "Today"
            today.plusDays(1) -> "Tomorrow"
            else -> day.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
        }
    }

    /** "4.1  KTVX"; either part may be missing. */
    fun channelLine(channel: LiveTvChannel): String =
        listOfNotNull(channel.number, channel.name).filter { it.isNotEmpty() }.joinToString("  ")

    /** "Today 8:00 PM – 9:00 PM · 60 min · 4.1 KTVX" */
    fun whenLine(
        program: LiveTvProgram,
        channel: LiveTvChannel,
        now: Instant,
        zone: ZoneId,
        locale: Locale,
        time: (Instant) -> String,
    ): String {
        val channelText = listOfNotNull(channel.number, channel.name).filter { it.isNotEmpty() }.joinToString(" ")
        val minutes = program.durationSeconds / 60
        return "${day(program.start, now, zone, locale)} ${timeRange(program, time)} · $minutes min · $channelText"
    }
}
