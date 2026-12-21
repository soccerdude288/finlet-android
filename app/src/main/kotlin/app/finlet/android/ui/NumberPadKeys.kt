package app.finlet.android.ui

import androidx.compose.ui.input.key.Key

/** Action triggered by a hardware key press on [NumberPad]. */
sealed interface NumberPadKeyAction {
    data class Digit(val digit: Char) : NumberPadKeyAction
    data object Backspace : NumberPadKeyAction
}

/**
 * Maps hardware keyboard / IR remote keys (top-row digits, numpad digits,
 * Backspace, and forward Delete) to [NumberPad] actions.
 */
object NumberPadKeys {
    fun actionFor(key: Key): NumberPadKeyAction? = when (key) {
        Key.Zero, Key.NumPad0 -> NumberPadKeyAction.Digit('0')
        Key.One, Key.NumPad1 -> NumberPadKeyAction.Digit('1')
        Key.Two, Key.NumPad2 -> NumberPadKeyAction.Digit('2')
        Key.Three, Key.NumPad3 -> NumberPadKeyAction.Digit('3')
        Key.Four, Key.NumPad4 -> NumberPadKeyAction.Digit('4')
        Key.Five, Key.NumPad5 -> NumberPadKeyAction.Digit('5')
        Key.Six, Key.NumPad6 -> NumberPadKeyAction.Digit('6')
        Key.Seven, Key.NumPad7 -> NumberPadKeyAction.Digit('7')
        Key.Eight, Key.NumPad8 -> NumberPadKeyAction.Digit('8')
        Key.Nine, Key.NumPad9 -> NumberPadKeyAction.Digit('9')
        Key.Backspace, Key.Delete -> NumberPadKeyAction.Backspace
        else -> null
    }
}
