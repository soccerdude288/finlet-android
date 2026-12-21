package app.finlet.core.parental

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * A per-kid-profile ALLOWED watch window (e.g. 07:00-19:30), parent-
 * configured and off by default. Enforced only at the play() choke point:
 * an episode started inside the window always finishes — the curfew stops
 * the NEXT play (including Up Next chaining, which routes through play()).
 * Pure window math lives here; the store layer owns storage and the
 * session-scoped parent override.
 *
 * Port of iOS `CurfewWindow` (MovieTime/Core/BedtimeCurfew.swift).
 */
@Serializable
data class CurfewWindow(
    val enabled: Boolean = false,
    /** Allowed-from, minutes since midnight (e.g. 07:00 -> 420). */
    val startMinute: Int = 7 * 60,
    /**
     * Allowed-until, minutes since midnight (e.g. 19:30 -> 1170). A start
     * AFTER the end describes an overnight window spanning midnight.
     */
    val endMinute: Int = 19 * 60 + 30,
) {

    /** Whether `time`'s wall-clock reading falls inside the allowed window. */
    fun allowsWatching(at: LocalTime): Boolean {
        if (!enabled) return true
        return allows(at.hour * 60 + at.minute, startMinute, endMinute)
    }

    companion object {
        /** How long a parent-proofed "Let them watch anyway" override lasts. */
        const val EXEMPTION_SECONDS: Long = 3600

        /**
         * Pure window rule (unit-tested):
         * - start < end: the ordinary daytime window — allowed in
         *   [start, end) (the end minute itself is already outside).
         * - start > end: an overnight window spanning midnight — allowed at or
         *   after start OR before end.
         * - start == end: a degenerate window; treated as always allowed
         *   (turning the curfew ON with a zero-width window must not brick
         *   playback entirely).
         */
        fun allows(minuteOfDay: Int, startMinute: Int, endMinute: Int): Boolean {
            if (startMinute == endMinute) return true
            if (startMinute < endMinute) {
                return minuteOfDay in startMinute until endMinute
            }
            return minuteOfDay >= startMinute || minuteOfDay < endMinute
        }

        /**
         * "7:30 PM"-style label for a minutes-since-midnight value, in the
         * given locale.
         */
        fun timeLabel(minute: Int, locale: Locale = Locale.getDefault()): String {
            val day = 24 * 60
            val wrapped = ((minute % day) + day) % day
            return LocalTime.of(wrapped / 60, wrapped % 60)
                .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))
        }

        /**
         * Steps a minutes-since-midnight value by `step` (wrapping at 24h) —
         * the Select-to-cycle control and the +/- steppers share this.
         */
        fun stepped(minute: Int, by: Int): Int {
            val day = 24 * 60
            return (((minute + by) % day) + day) % day
        }
    }
}
