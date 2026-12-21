package app.finlet.android.ui

import androidx.compose.ui.input.key.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NumberPadKeysTest {
    @Test fun topRowDigitsMapToMatchingChars() {
        val keys = listOf(
            Key.Zero to '0',
            Key.One to '1',
            Key.Two to '2',
            Key.Three to '3',
            Key.Four to '4',
            Key.Five to '5',
            Key.Six to '6',
            Key.Seven to '7',
            Key.Eight to '8',
            Key.Nine to '9',
        )
        for ((key, digit) in keys) {
            assertEquals(NumberPadKeyAction.Digit(digit), NumberPadKeys.actionFor(key))
        }
    }

    @Test fun numpadDigitsMapToMatchingChars() {
        val keys = listOf(
            Key.NumPad0 to '0',
            Key.NumPad1 to '1',
            Key.NumPad2 to '2',
            Key.NumPad3 to '3',
            Key.NumPad4 to '4',
            Key.NumPad5 to '5',
            Key.NumPad6 to '6',
            Key.NumPad7 to '7',
            Key.NumPad8 to '8',
            Key.NumPad9 to '9',
        )
        for ((key, digit) in keys) {
            assertEquals(NumberPadKeyAction.Digit(digit), NumberPadKeys.actionFor(key))
        }
    }

    @Test fun backspaceAndDeleteMapToBackspace() {
        assertEquals(NumberPadKeyAction.Backspace, NumberPadKeys.actionFor(Key.Backspace))
        assertEquals(NumberPadKeyAction.Backspace, NumberPadKeys.actionFor(Key.Delete))
    }

    @Test fun navigationAndOtherKeysAreNotConsumed() {
        val ignored = listOf(
            Key.DirectionUp,
            Key.DirectionDown,
            Key.DirectionLeft,
            Key.DirectionRight,
            Key.DirectionCenter,
            Key.Enter,
            Key.Back,
            Key.Escape,
            Key.A,
        )
        for (key in ignored) {
            assertNull("expected $key to be ignored", NumberPadKeys.actionFor(key))
        }
    }
}
