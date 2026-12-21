package app.finlet.core.prefs

/**
 * Settings-row helpers for subtitle/audio language pickers. A stored code
 * the picker does not list (the player can remember any track language)
 * reads as "Last used" rather than an empty selection — matching
 * FinletTVSettingsScreen.normalized.
 */
object SettingsLanguageDefaults {

    /** ISO 639-2/T codes shown in the Settings language pickers. */
    val languageChoices = listOf(
        "eng", "spa", "fra", "deu", "ita", "por", "jpn", "kor", "zho", "hin",
    )

    /**
     * Normalize a stored preference for the Settings picker. Unknown codes
     * (and empty) become null = "Last used". When [keepingOff], the explicit
     * subtitles-off sentinel is preserved.
     */
    fun normalized(stored: String?, keepingOff: Boolean): String? {
        if (stored == null) return null
        if (keepingOff && stored == TrackPreferences.SUBTITLES_OFF) return stored
        val code = LanguageCodes.alpha3(stored) ?: return null
        return if (languageChoices.contains(code)) code else null
    }
}
