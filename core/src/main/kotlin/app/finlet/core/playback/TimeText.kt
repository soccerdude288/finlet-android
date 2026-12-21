package app.finlet.core.playback

import kotlin.math.max
import kotlin.math.roundToLong

// Shared playback time formatting
//
// One formatter for every transport bar, chapter list, and cast remote —
// hour-aware ("1:23:45") past the hour, "23:45" under it. Ported from the
// tvOS player so a 2h05m movie never reads as "125:00".

object TimeText {
    /**
     * "m:ss" under an hour, "h:mm:ss" from an hour up. Negative and
     * non-finite inputs clamp to "0:00".
     */
    fun compact(seconds: Double): String {
        val total = if (seconds.isFinite()) max(0L, seconds.roundToLong()) else 0L
        if (total >= 3600) {
            return "%d:%02d:%02d".format(total / 3600, (total % 3600) / 60, total % 60)
        }
        return "%d:%02d".format(total / 60, total % 60)
    }

    /**
     * Wall-clock time (epoch ms) the video finishes when played on from here
     * at [rate]. Null when nothing is left or the length is unknown.
     */
    fun endsAtMillis(nowMillis: Long, remainingSeconds: Double, rate: Double): Long? {
        if (!remainingSeconds.isFinite() || remainingSeconds <= 0 || rate <= 0) return null
        return nowMillis + (remainingSeconds / rate * 1000).toLong()
    }
}
