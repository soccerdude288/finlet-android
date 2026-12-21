package app.finlet.android.ui.store

import android.view.KeyEvent
import app.finlet.core.store.StoreKey
import app.finlet.core.store.StoreMode

/** What one key event asks of the store. */
internal sealed interface StoreCommand {
    /** Not the store's. */
    data object Pass : StoreCommand

    /** The store's, with nothing to do. */
    data object Swallow : StoreCommand
    data class Press(val key: StoreKey) : StoreCommand
    data class Release(val key: StoreKey) : StoreCommand
    data object Ok : StoreCommand
    data object LongOk : StoreCommand
    data object Play : StoreCommand
    data object Sections : StoreCommand
}

/**
 * Remote and game controller keys -> [StoreCommand]. One press means one thing:
 * key repeats are dropped (the controller repeats on its own clock), and a key
 * that was already down when the store appeared is nobody's.
 *
 * OK is either a press or a hold, so where a hold means something it counts
 * when it is let go.
 */
internal class StoreRemote {
    private val down = HashSet<Int>()
    private var okSpent = false

    fun onKey(code: Int, isDown: Boolean, repeatCount: Int, isLongPress: Boolean, mode: StoreMode): StoreCommand {
        val arrow = arrow(code)
        return when {
            arrow != null -> when {
                !isDown -> if (down.remove(code)) StoreCommand.Release(arrow) else StoreCommand.Swallow
                repeatCount > 0 || !down.add(code) -> StoreCommand.Swallow
                else -> StoreCommand.Press(arrow)
            }
            code in OK -> ok(code, isDown, repeatCount, isLongPress, mode)
            code in PLAY -> once(code, isDown, repeatCount, StoreCommand.Play)
            code in SECTIONS -> once(code, isDown, repeatCount, StoreCommand.Sections)
            else -> StoreCommand.Pass
        }
    }

    private fun ok(code: Int, isDown: Boolean, repeatCount: Int, isLongPress: Boolean, mode: StoreMode): StoreCommand {
        val holds = mode == StoreMode.WALK || mode == StoreMode.BROWSE
        if (isDown && repeatCount == 0) {
            down.add(code)
            okSpent = !holds
            return if (holds) StoreCommand.Swallow else StoreCommand.Ok
        }
        if (code !in down) return StoreCommand.Swallow
        if (isDown) {
            if (okSpent || !holds || !(isLongPress || repeatCount >= LONG_REPEATS)) return StoreCommand.Swallow
            okSpent = true
            return StoreCommand.LongOk
        }
        down.remove(code)
        val tapped = !okSpent
        okSpent = true
        return if (tapped) StoreCommand.Ok else StoreCommand.Swallow
    }

    private fun once(code: Int, isDown: Boolean, repeatCount: Int, command: StoreCommand): StoreCommand {
        if (!isDown) {
            down.remove(code)
            return StoreCommand.Swallow
        }
        return if (repeatCount == 0 && down.add(code)) command else StoreCommand.Swallow
    }

    /** Focus went elsewhere: the key-ups will too. */
    fun forget() {
        down.clear()
        okSpent = true
    }

    private fun arrow(code: Int): StoreKey? = when (code) {
        KeyEvent.KEYCODE_DPAD_UP -> StoreKey.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> StoreKey.DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> StoreKey.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> StoreKey.RIGHT
        else -> null
    }

    private companion object {
        const val LONG_REPEATS = 1
        val OK = setOf(
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A,
        )
        val PLAY = setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_BUTTON_X,
        )
        val SECTIONS = setOf(KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_Y)
    }
}
