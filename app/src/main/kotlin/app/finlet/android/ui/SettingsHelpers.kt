package app.finlet.android.ui

import app.finlet.android.ViewingReport
import app.finlet.core.download.DownloadQuality
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.parental.CurfewWindow
import app.finlet.core.playback.ByteFormat
import app.finlet.core.prefs.TrackPreferences
import java.util.Locale
import kotlin.math.round

/**
 * Pure formatting and profile-selection helpers shared by Settings and
 * ViewingReportScreen so parity rules stay unit-tested without Compose UI tests.
 */
object SettingsFormatting {
    const val CURFEW_STEP_MINUTES = 30

    /** Matches Swift `FinletTVSettingsScreen`: "1.0 (3)" when both name and build exist. */
    fun versionSummary(versionName: String?, versionCode: Long?): String {
        val name = versionName?.trim()?.takeIf { it.isNotEmpty() } ?: return "?"
        return if (versionCode != null && versionCode > 0L) "$name ($versionCode)" else name
    }

    /** Matches Swift `FinletTVSettingsScreen`: "Last used" for null, "Off" for subtitle-off. */
    fun languageDefaultLabel(code: String?, locale: Locale = Locale.getDefault()): String = when (code) {
        null -> "Last used"
        TrackPreferences.SUBTITLES_OFF -> "Off"
        else -> Locale(code)
            .getDisplayLanguage(locale)
            .replaceFirstChar { it.titlecase(locale) }
            .ifBlank { code.uppercase(Locale.ROOT) }
    }

    /** Inline summary for the Bedtime curfew toggle and kid overview row. */
    fun curfewSummary(window: CurfewWindow?, locale: Locale = Locale.getDefault()): String =
        if (window?.enabled == true) {
            "${CurfewWindow.timeLabel(window.startMinute, locale)} – ${CurfewWindow.timeLabel(window.endMinute, locale)}"
        } else {
            "Off"
        }

    /** The curfew switched over. Off keeps the times, so on again brings them back. */
    fun curfewToggled(window: CurfewWindow?): CurfewWindow =
        (window ?: CurfewWindow()).let { it.copy(enabled = !it.enabled) }

    /**
     * All profiles reachable from Parental Controls -> Viewing report:
     * current profile first when absent from `users`, matching Swift
     * `FinletTVViewingReportScreen.profiles`.
     */
    fun viewingReportProfiles(
        users: List<JellyfinUser>,
        currentProfile: JellyfinUser?,
    ): List<JellyfinUser> {
        if (currentProfile == null || users.any { it.id == currentProfile.id }) return users
        return listOf(currentProfile) + users
    }

    fun totalSeconds(report: ViewingReport): Double =
        report.daily.sumOf { it.seconds.coerceAtLeast(0.0) }

    fun durationText(seconds: Double): String {
        val minutes = round(seconds.coerceAtLeast(0.0) / 60.0).toInt()
        if (minutes <= 0) return "0m"
        val hours = minutes / 60
        val rem = minutes % 60
        return when {
            hours > 0 && rem > 0 -> "${hours}h ${rem}m"
            hours > 0 -> "${hours}h"
            else -> "${minutes}m"
        }
    }

    fun chartCellLabel(seconds: Double): String {
        val minutes = round(seconds.coerceAtLeast(0.0) / 60.0).toInt()
        return if (minutes <= 0) "—" else durationText(seconds)
    }

    /** "Standard (about 1.9 GB an hour)": the most an hour takes; a copy of the original takes what it takes. */
    fun downloadQualityLabel(quality: DownloadQuality): String =
        if (quality.isOriginal) {
            "${quality.displayName} (same as on the server)"
        } else {
            "${quality.displayName} (about ${roughly(quality.estimatedBitrate / 8L * 3600)} an hour)"
        }

    /** Two figures are as good as a guess gets: "1.9 GB", "570 MB". */
    private fun roughly(bytes: Long): String {
        var step = 1L
        while (bytes / step >= 100) step *= 10
        return ByteFormat.string((bytes + step / 2) / step * step)
    }

    fun storageUsed(bytes: Long): String = if (bytes <= 0) "Nothing saved yet" else "${ByteFormat.string(bytes)} on this TV"

    /** What the app may still save: some of the TV's own space is left alone. */
    fun storageRoom(bytes: Long): String = if (bytes <= 0) "This TV is full" else ByteFormat.string(bytes)

    fun weekTotalFooter(totalSeconds: Double): String =
        "Total this week: ${durationText(totalSeconds)}"

    fun emptyViewingReportHint(profileName: String): String =
        "Watch time shows up here after $profileName watches on this TV."

    fun dayAccessibilityDescription(dayLabel: String, seconds: Double): String {
        val minutes = round(seconds.coerceAtLeast(0.0) / 60.0).toInt()
        val value = if (minutes > 0) durationText(seconds) else "Nothing watched"
        return "$dayLabel, $value"
    }
}
