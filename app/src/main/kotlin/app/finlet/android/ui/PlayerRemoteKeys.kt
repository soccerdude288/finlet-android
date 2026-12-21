package app.finlet.android.ui

/**
 * Hardware play/pause mapping for the custom transport (Media3's controller
 * is off). Pure so JVM tests can drive bedtime resume without Compose keys.
 */
object PlayerRemoteKeys {
    enum class Action { Toggle, Play, Pause }

    /** Names mirror androidx.compose.ui.input.key.Key for test seams. */
    fun actionForKey(keyName: String): Action? = when (keyName) {
        "DirectionCenter", "Enter", "MediaPlayPause" -> Action.Toggle
        "MediaPlay" -> Action.Play
        "MediaPause" -> Action.Pause
        else -> null
    }

    fun nextPlayWhenReady(current: Boolean, action: Action): Boolean = when (action) {
        Action.Toggle -> !current
        Action.Play -> true
        Action.Pause -> false
    }

    /**
     * Apply a remote play/pause key: update [setPlayWhenReady], and when the
     * result is "play" while bedtime is up, clear the bedtime flag (same
     * outcome as [app.finlet.android.AppViewModel.resumeFromBedtime] via
     * onIsPlayingChanged).
     */
    fun applyPlayPause(
        action: Action,
        playWhenReady: Boolean,
        bedtimeReached: Boolean,
        setPlayWhenReady: (Boolean) -> Unit,
        resumeFromBedtime: () -> Unit,
    ) {
        val next = nextPlayWhenReady(playWhenReady, action)
        setPlayWhenReady(next)
        if (next && bedtimeReached) resumeFromBedtime()
    }
}
