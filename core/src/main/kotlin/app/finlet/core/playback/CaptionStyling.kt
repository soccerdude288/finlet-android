package app.finlet.core.playback

/**
 * Caption/subtitle size preference (A11y 13), ported from
 * `MovieTime/Core/CaptionStyling.swift` + `CaptionSize` in AppModels.
 *
 * On Android the fractional scale is applied to Media3's `SubtitleView`;
 * medium means "leave the player's default alone" (no override).
 */
enum class CaptionSize {
    SMALL,
    MEDIUM,
    LARGE,
    ;

    val displayName: String
        get() = when (this) {
            SMALL -> "Small"
            MEDIUM -> "Medium"
            LARGE -> "Large"
        }

    /** Relative font-size percentage (100 = player default). */
    val fontSizePercentage: Double
        get() = when (this) {
            SMALL -> 80.0
            MEDIUM -> 100.0
            LARGE -> 160.0
        }

    companion object {
        fun fromWire(raw: String?): CaptionSize =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: MEDIUM
    }
}

object CaptionStyling {
    /**
     * Fractional scale vs the player's default caption size.
     * Null for [CaptionSize.MEDIUM] — no override to fight the system.
     */
    fun fractionalScale(size: CaptionSize): Float? =
        if (size == CaptionSize.MEDIUM) null
        else (size.fontSizePercentage / 100.0).toFloat()

    /**
     * Whether a preference produces an override rule (iOS
     * `CaptionStyling.rules(for:)` returns nil for medium).
     */
    fun overridesDefault(size: CaptionSize): Boolean = fractionalScale(size) != null
}
