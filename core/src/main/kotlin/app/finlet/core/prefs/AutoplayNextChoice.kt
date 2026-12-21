package app.finlet.core.prefs

/**
 * Tri-state for the per-profile "Play Next" Settings row: follow the global
 * default, force on, or force off. Port of AppStore.AutoplayNextChoice.
 */
enum class AutoplayNextChoice {
    FOLLOW_GLOBAL,
    ON,
    OFF,
    ;

    companion object {
        fun fromOverride(override: Boolean?): AutoplayNextChoice = when (override) {
            null -> FOLLOW_GLOBAL
            true -> ON
            false -> OFF
        }
    }

    fun toOverride(): Boolean? = when (this) {
        FOLLOW_GLOBAL -> null
        ON -> true
        OFF -> false
    }

    val displayName: String
        get() = when (this) {
            FOLLOW_GLOBAL -> "Follow default"
            ON -> "On"
            OFF -> "Off"
        }
}
