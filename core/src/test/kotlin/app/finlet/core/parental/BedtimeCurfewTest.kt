package app.finlet.core.parental

import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of iOS BedtimeCurfewTests (MovieTimeTests/BedtimeCurfewTests.swift).
 */
class BedtimeCurfewTest {

    // Daytime windows (start < end)

    @Test
    fun daytimeWindowAllowsInsideOnly() {
        val start = 7 * 60          // 07:00
        val end = 19 * 60 + 30      // 19:30
        assertTrue(CurfewWindow.allows(12 * 60, start, end))
        assertFalse(CurfewWindow.allows(6 * 60, start, end))
        assertFalse(CurfewWindow.allows(21 * 60, start, end))
    }

    @Test
    fun daytimeWindowBoundaryMinutes() {
        val start = 7 * 60
        val end = 19 * 60 + 30
        // The start minute itself is inside; the end minute is already out.
        assertTrue(CurfewWindow.allows(start, start, end))
        assertFalse(CurfewWindow.allows(end, start, end))
        assertTrue(CurfewWindow.allows(end - 1, start, end))
        assertFalse(CurfewWindow.allows(start - 1, start, end))
    }

    // Overnight windows (start > end — spans midnight)

    @Test
    fun overnightWindowSpansMidnight() {
        val start = 20 * 60         // allowed from 20:00...
        val end = 6 * 60            // ...until 06:00 next morning
        assertTrue(CurfewWindow.allows(22 * 60, start, end))
        assertTrue(CurfewWindow.allows(0, start, end))
        assertTrue(CurfewWindow.allows(5 * 60 + 59, start, end))
        assertFalse(CurfewWindow.allows(6 * 60, start, end))
        assertFalse(CurfewWindow.allows(12 * 60, start, end))
        assertTrue(CurfewWindow.allows(start, start, end))
        assertFalse(CurfewWindow.allows(start - 1, start, end))
    }

    @Test
    fun degenerateEqualWindowAlwaysAllows() {
        assertTrue(CurfewWindow.allows(0, 600, 600))
        assertTrue(CurfewWindow.allows(600, 600, 600))
        // Negative control: widen the window by ONE minute and blocking
        // resumes — the degenerate case passes by design, not because
        // `allows` is vacuous.
        assertFalse(CurfewWindow.allows(0, 600, 601))
        assertTrue(CurfewWindow.allows(600, 600, 601))
    }

    // Wall-clock checks

    @Test
    fun allowsWatchingReadsWallClock() {
        val window = CurfewWindow(enabled = true, startMinute = 7 * 60, endMinute = 19 * 60 + 30)
        assertTrue(window.allowsWatching(LocalTime.of(8, 0)))
        assertFalse(window.allowsWatching(LocalTime.of(20, 0)))
        assertFalse(window.allowsWatching(LocalTime.of(19, 30)))
        assertTrue(window.allowsWatching(LocalTime.of(19, 29)))
    }

    @Test
    fun disabledWindowAlwaysAllows() {
        val window = CurfewWindow(enabled = false, startMinute = 7 * 60, endMinute = 8 * 60)
        assertTrue(window.allowsWatching(LocalTime.of(23, 0)))
    }

    @Test
    fun defaultsMatchIOS() {
        val window = CurfewWindow()
        assertFalse(window.enabled)
        assertEquals(7 * 60, window.startMinute)
        assertEquals(19 * 60 + 30, window.endMinute)
        assertEquals(3600L, CurfewWindow.EXEMPTION_SECONDS)
    }

    // Stepper math

    @Test
    fun steppedWrapsAroundTheDay() {
        assertEquals(15, CurfewWindow.stepped(23 * 60 + 45, by = 30))
        assertEquals(23 * 60 + 30, CurfewWindow.stepped(0, by = -30))
        assertEquals(630, CurfewWindow.stepped(600, by = 30))
    }
}
