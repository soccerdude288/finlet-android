package app.finlet.core.prefs

import java.util.Locale
import java.util.MissingResourceException

/**
 * Normalizes language identifiers so Jellyfin's ISO 639-2 codes ("eng"),
 * BCP-47 tags ("en", "en-US"), and player-reported codes compare equal.
 *
 * Port of `LanguageCodes` from MovieTime/Core/PlaybackResolution.swift.
 */
object LanguageCodes {

    /**
     * ISO 639-2 bibliographic → terminological aliases (the standard 20
     * B/T pairs). The platform locale tables only speak the /T codes, so a
     * media file tagged "ger" would otherwise never match a preference
     * stored as "de"/"deu".
     */
    internal val bibliographicAliases: Map<String, String> = mapOf(
        "alb" to "sqi", "arm" to "hye", "baq" to "eus", "bur" to "mya", "chi" to "zho",
        "cze" to "ces", "dut" to "nld", "fre" to "fra", "geo" to "kat", "ger" to "deu",
        "gre" to "ell", "ice" to "isl", "mac" to "mkd", "mao" to "mri", "may" to "msa",
        "per" to "fas", "rum" to "ron", "slo" to "slk", "tib" to "bod", "wel" to "cym",
    )

    /**
     * ISO 639-1 two-letter code → ISO 639-2/T three-letter code, built from
     * the JDK's locale tables ("en" → "eng", "de" → "deu").
     */
    private val alpha2ToAlpha3: Map<String, String> by lazy {
        buildMap {
            for (two in Locale.getISOLanguages()) {
                try {
                    val three = Locale(two).isO3Language
                    if (three.isNotEmpty()) put(two, three.lowercase(Locale.ROOT))
                } catch (_: MissingResourceException) {
                    // No alpha-3 mapping for this code — skip it.
                }
            }
        }
    }

    /**
     * The lowercase alpha-3 code for any language tag, or null for
     * empty/unresolvable input. "en" → "eng", "en-US" → "eng", "eng" →
     * "eng", and 639-2/B codes normalize to their /T form ("ger" → "deu").
     * Unknown codes pass through lowercased rather than dropping to null,
     * so two tracks tagged with the same unknown code still match.
     */
    fun alpha3(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        val base = raw.split('-', '_').firstOrNull { it.isNotEmpty() } ?: raw
        if (base.isEmpty()) return null
        val lowered = base.lowercase(Locale.ROOT)
        val normalized = bibliographicAliases[lowered] ?: lowered
        return alpha2ToAlpha3[normalized] ?: normalized
    }
}
