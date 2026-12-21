package app.finlet.android.ui

/** What the player is showing, as far as the remote is concerned. */
enum class PlayerSurface {
    /** Video only. */
    BARE,

    /** Video with the Skip button, no controls. */
    SKIP_PILL,
    CONTROLS,
    OPTIONS,
    EPISODES,
    CHAPTERS,
    UP_NEXT,
    BEDTIME,
    TROUBLE,

    /** Another title is being started; the old one is on its way out. */
    HAND_OFF,
    ;

    /** A panel that takes the remote over from the controls. */
    val isPanel: Boolean
        get() = this != BARE && this != SKIP_PILL && this != CONTROLS
}

enum class RemoteKey {
    OK, LEFT, RIGHT, UP, DOWN,
    PLAY_PAUSE, PLAY, PAUSE, FAST_FORWARD, REWIND, NEXT, STOP,
    OTHER,
}

data class PlayerKeyState(
    val surface: PlayerSurface,
    /** Left/Right scrub: the seek bar has focus, or a scrub is under way. */
    val seekBarFocused: Boolean = false,
    /** A scrub is pending, not yet sought. */
    val scrubbing: Boolean = false,
    /** Up Next is over still-playing credits, so play/pause still means them. */
    val creditsPlaying: Boolean = false,
)

sealed interface KeyOutcome {
    /** Not the player's: let the focused control have it. */
    data object Pass : KeyOutcome

    /** Consumed, nothing to do. */
    data object Swallow : KeyOutcome
    data class PlayPause(val action: PlayerRemoteKeys.Action) : KeyOutcome

    /** Toggle and show the controls (OK on bare video). */
    data object ToggleAndShow : KeyOutcome
    data class Scrub(val direction: Int, val isRepeat: Boolean) : KeyOutcome
    data object CommitScrub : KeyOutcome
    data object ShowControls : KeyOutcome
    data object Retry : KeyOutcome
    data object NextEpisode : KeyOutcome
    data object Leave : KeyOutcome
}

/**
 * Decides every remote key before the focused control sees it.
 *
 * The rule that matters: one physical press means one thing. A press the
 * player acts on (or that moves focus) is owned until its key-up, so the
 * control that focus landed on never sees the rest of it. tv-material
 * buttons click on key-up whoever got the key-down, which is how OK on bare
 * video used to pause (down) and instantly resume (up on the Pause button).
 * The same goes for a press that was still down when a panel appeared, or
 * when the player itself opened.
 */
class PlayerKeyMachine {
    private data class Press(val surface: PlayerSurface, val owned: Boolean, val scrubs: Boolean = false)

    private val held = mutableMapOf<RemoteKey, Press>()

    fun onKey(key: RemoteKey, isDown: Boolean, repeatCount: Int, state: PlayerKeyState): KeyOutcome {
        if (key == RemoteKey.OTHER) return KeyOutcome.Pass
        if (!isDown) return up(key, state)
        if (repeatCount > 0) return repeat(key, state)
        val outcome = press(key, state)
        held[key] = Press(
            surface = state.surface,
            owned = outcome != KeyOutcome.Pass,
            scrubs = outcome is KeyOutcome.Scrub,
        )
        return outcome
    }

    private fun up(key: RemoteKey, state: PlayerKeyState): KeyOutcome {
        val press = held.remove(key)
        return when {
            press == null -> if (key.movesFocus) KeyOutcome.Pass else KeyOutcome.Swallow
            press.owned || press.surface != state.surface -> KeyOutcome.Swallow
            else -> KeyOutcome.Pass
        }
    }

    private fun repeat(key: RemoteKey, state: PlayerKeyState): KeyOutcome {
        val press = held[key] ?: return KeyOutcome.Swallow
        if (press.scrubs && !state.surface.isPanel) return KeyOutcome.Scrub(key.direction, isRepeat = true)
        if (press.owned || press.surface != state.surface) return KeyOutcome.Swallow
        return KeyOutcome.Pass
    }

    private fun press(key: RemoteKey, state: PlayerKeyState): KeyOutcome = when (key) {
        RemoteKey.PLAY_PAUSE -> playPause(PlayerRemoteKeys.Action.Toggle, state)
        RemoteKey.PLAY -> playPause(PlayerRemoteKeys.Action.Play, state)
        RemoteKey.PAUSE -> playPause(PlayerRemoteKeys.Action.Pause, state)
        RemoteKey.STOP -> KeyOutcome.Leave
        RemoteKey.NEXT -> when (state.surface) {
            PlayerSurface.TROUBLE, PlayerSurface.BEDTIME, PlayerSurface.HAND_OFF -> KeyOutcome.Swallow
            else -> KeyOutcome.NextEpisode
        }
        RemoteKey.FAST_FORWARD, RemoteKey.REWIND ->
            if (state.surface.isPanel) KeyOutcome.Swallow else KeyOutcome.Scrub(key.direction, isRepeat = false)
        RemoteKey.OK -> when (state.surface) {
            PlayerSurface.BARE -> KeyOutcome.ToggleAndShow
            PlayerSurface.HAND_OFF -> KeyOutcome.Swallow
            PlayerSurface.CONTROLS -> when {
                !state.seekBarFocused -> KeyOutcome.Pass
                state.scrubbing -> KeyOutcome.CommitScrub
                else -> KeyOutcome.PlayPause(PlayerRemoteKeys.Action.Toggle)
            }
            else -> KeyOutcome.Pass
        }
        RemoteKey.LEFT, RemoteKey.RIGHT -> when (state.surface) {
            PlayerSurface.BARE, PlayerSurface.SKIP_PILL -> KeyOutcome.Scrub(key.direction, isRepeat = false)
            PlayerSurface.CONTROLS ->
                if (state.seekBarFocused) KeyOutcome.Scrub(key.direction, isRepeat = false) else KeyOutcome.Pass
            PlayerSurface.HAND_OFF -> KeyOutcome.Swallow
            else -> KeyOutcome.Pass
        }
        RemoteKey.UP, RemoteKey.DOWN -> when (state.surface) {
            PlayerSurface.BARE, PlayerSurface.SKIP_PILL -> KeyOutcome.ShowControls
            PlayerSurface.HAND_OFF -> KeyOutcome.Swallow
            else -> KeyOutcome.Pass
        }
        RemoteKey.OTHER -> KeyOutcome.Pass
    }

    /** Play on a broken player means "try again"; behind Up Next it is the credits'. */
    private fun playPause(action: PlayerRemoteKeys.Action, state: PlayerKeyState): KeyOutcome = when (state.surface) {
        PlayerSurface.TROUBLE ->
            if (action == PlayerRemoteKeys.Action.Pause) KeyOutcome.Swallow else KeyOutcome.Retry
        PlayerSurface.UP_NEXT ->
            if (state.creditsPlaying) KeyOutcome.PlayPause(action) else KeyOutcome.Swallow
        PlayerSurface.HAND_OFF -> KeyOutcome.Swallow
        else -> KeyOutcome.PlayPause(action)
    }

    private val RemoteKey.movesFocus: Boolean
        get() = this == RemoteKey.LEFT || this == RemoteKey.RIGHT || this == RemoteKey.UP || this == RemoteKey.DOWN

    private val RemoteKey.direction: Int
        get() = if (this == RemoteKey.LEFT || this == RemoteKey.REWIND) -1 else 1
}

/**
 * What one Back press does (FinletTV's Menu rule): close whatever is on
 * screen first, and leave only when nothing is.
 */
enum class PlayerBack {
    CLOSE_PANEL, CANCEL_SCRUB, HIDE_CONTROLS, LEAVE;

    companion object {
        /**
         * [launchFlash]: the controls on screen are the ones the player shows
         * by itself as it starts, and the viewer has not touched the remote.
         * While playing they count as nothing, so the first Back after Play
         * returns to where Play was. Paused, any visible controls hide first.
         */
        fun resolve(
            panelUp: Boolean,
            controlsVisible: Boolean,
            isPlaying: Boolean,
            launchFlash: Boolean,
            scrubbing: Boolean = false,
        ): PlayerBack = when {
            panelUp -> CLOSE_PANEL
            scrubbing -> CANCEL_SCRUB
            controlsVisible && (!isPlaying || !launchFlash) -> HIDE_CONTROLS
            else -> LEAVE
        }
    }
}
