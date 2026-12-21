package app.finlet.android.playback

import java.util.Locale

/** Menu names for a channel's audio and caption tracks. */
object LiveTvTrackNames {
    /**
     * The language each track declares, else [fallback]; repeats are numbered
     * (broadcasters often send "English" twice, the second being described
     * video or the digital captions).
     */
    fun names(languages: List<String?>, fallback: String, locale: Locale): List<String> {
        val base = languages.map { language ->
            language?.takeIf { it.isNotBlank() && it != "und" }
                ?.let { Locale.forLanguageTag(it).getDisplayLanguage(locale) }
                ?.takeIf { it.isNotBlank() }
                ?: fallback
        }
        val seen = mutableMapOf<String, Int>()
        return base.map { name ->
            val count = (seen[name] ?: 0) + 1
            seen[name] = count
            if (count == 1) name else "$name $count"
        }
    }
}
