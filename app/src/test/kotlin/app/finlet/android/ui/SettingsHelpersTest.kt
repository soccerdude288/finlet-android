package app.finlet.android.ui

import app.finlet.android.ViewingReport
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.parental.CurfewWindow
import app.finlet.core.library.ViewingLedger
import app.finlet.core.prefs.TrackPreferences
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsHelpersTest {

    @Test
    fun `versionSummary formats name and build like Swift`() {
        assertEquals("1.0 (3)", SettingsFormatting.versionSummary("1.0", 3L))
        assertEquals("2.1.0", SettingsFormatting.versionSummary("2.1.0", null))
        assertEquals("2.1.0", SettingsFormatting.versionSummary("2.1.0", 0L))
        assertEquals("?", SettingsFormatting.versionSummary(null, 5L))
        assertEquals("?", SettingsFormatting.versionSummary("  ", 5L))
    }

    @Test
    fun `languageDefaultLabel uses Last used, Off, and localized language names`() {
        assertEquals("Last used", SettingsFormatting.languageDefaultLabel(null, Locale.US))
        assertEquals("Off", SettingsFormatting.languageDefaultLabel(TrackPreferences.SUBTITLES_OFF, Locale.US))
        assertEquals("English", SettingsFormatting.languageDefaultLabel("eng", Locale.US))
        assertEquals("Spanish", SettingsFormatting.languageDefaultLabel("spa", Locale.US))
    }

    @Test
    fun `curfewSummary shows Off when disabled and range when enabled`() {
        assertEquals("Off", SettingsFormatting.curfewSummary(null, Locale.US))
        assertEquals("Off", SettingsFormatting.curfewSummary(CurfewWindow(enabled = false), Locale.US))
        val on = SettingsFormatting.curfewSummary(
            CurfewWindow(enabled = true, startMinute = 7 * 60, endMinute = 19 * 60 + 30),
            Locale.US,
        )
        assertTrue("expected en-dash range, got $on", on.contains("–"))
        assertTrue("expected 7:00, got $on", on.contains("7:00"))
        assertTrue("expected 7:30, got $on", on.contains("7:30"))
    }

    @Test
    fun `switching the curfew off and on keeps its times`() {
        val bedtime = CurfewWindow(enabled = true, startMinute = 23 * 60 + 30, endMinute = 30)
        val off = SettingsFormatting.curfewToggled(bedtime)
        assertEquals(bedtime.copy(enabled = false), off)
        assertEquals(bedtime, SettingsFormatting.curfewToggled(off))
        assertEquals(CurfewWindow(enabled = true), SettingsFormatting.curfewToggled(null))
    }

    @Test
    fun `viewingReportProfiles includes current profile first when absent from users`() {
        val kid = JellyfinUser(id = "k1", name = "Mia", hasPassword = false)
        val hiddenParent = JellyfinUser(id = "p1", name = "Alex", hasPassword = true)

        assertEquals(listOf(hiddenParent, kid), SettingsFormatting.viewingReportProfiles(listOf(kid), hiddenParent))
        assertEquals(listOf(kid, hiddenParent), SettingsFormatting.viewingReportProfiles(listOf(kid, hiddenParent), hiddenParent))
        assertEquals(listOf(kid), SettingsFormatting.viewingReportProfiles(listOf(kid), null))
    }

    @Test
    fun `viewing report duration, footer, empty hint, and TalkBack descriptions`() {
        val report = ViewingReport(
            profileName = "Mia",
            daily = listOf(
                ViewingLedger.DailyTotal(LocalDate.of(2026, 11, 20), 0.0),
                ViewingLedger.DailyTotal(LocalDate.of(2026, 11, 21), 45 * 60.0),
                ViewingLedger.DailyTotal(LocalDate.of(2026, 11, 22), 90 * 60.0),
            ),
            top = emptyList(),
        )
        assertEquals(135 * 60.0, SettingsFormatting.totalSeconds(report), 0.001)
        assertEquals("Total this week: 2h 15m", SettingsFormatting.weekTotalFooter(SettingsFormatting.totalSeconds(report)))
        assertEquals("Total this week: 0m", SettingsFormatting.weekTotalFooter(0.0))
        assertEquals("—", SettingsFormatting.chartCellLabel(0.0))
        assertEquals("1h", SettingsFormatting.chartCellLabel(3600.0))
        assertEquals("45m", SettingsFormatting.chartCellLabel(45 * 60.0))
        assertEquals("Watch time shows up here after Mia watches on this TV.", SettingsFormatting.emptyViewingReportHint("Mia"))
        assertEquals("Fri 20, Nothing watched", SettingsFormatting.dayAccessibilityDescription("Fri 20", 0.0))
        assertEquals("Sat 21, 45m", SettingsFormatting.dayAccessibilityDescription("Sat 21", 45 * 60.0))
    }
}
