package app.finlet.core.playback

import org.junit.Assert.assertEquals
import org.junit.Test

// Shared playback time formatting — hour-aware compact timestamps.

class TimeTextTest {

    @Test
    fun underAMinute() {
        assertEquals("0:00", TimeText.compact(0.0))
        assertEquals("0:01", TimeText.compact(1.0))
        assertEquals("0:59", TimeText.compact(59.0))
    }

    @Test
    fun roundsToNearestSecond() {
        assertEquals("0:09", TimeText.compact(9.4))
        assertEquals("0:10", TimeText.compact(9.5))
        assertEquals("1:00", TimeText.compact(59.6))
    }

    @Test
    fun minutesUnderAnHour() {
        assertEquals("1:00", TimeText.compact(60.0))
        assertEquals("23:45", TimeText.compact(23 * 60 + 45.0))
        assertEquals("59:59", TimeText.compact(3599.0))
    }

    @Test
    fun hourBoundarySwitchesFormat() {
        assertEquals("1:00:00", TimeText.compact(3600.0))
        assertEquals("1:23:45", TimeText.compact(3600 + 23 * 60 + 45.0))
        // The tvOS-port raison d'être: 2h05m must never read as "125:00".
        assertEquals("2:05:00", TimeText.compact(125.0 * 60))
        assertEquals("10:00:00", TimeText.compact(36_000.0))
    }

    @Test
    fun negativeAndNonFiniteClampToZero() {
        assertEquals("0:00", TimeText.compact(-1.0))
        assertEquals("0:00", TimeText.compact(-3600.0))
        assertEquals("0:00", TimeText.compact(Double.NaN))
        assertEquals("0:00", TimeText.compact(Double.POSITIVE_INFINITY))
        assertEquals("0:00", TimeText.compact(Double.NEGATIVE_INFINITY))
    }
}
