package app.finlet.android.ui.store

import android.view.KeyEvent
import app.finlet.core.store.StoreKey
import app.finlet.core.store.StoreMode
import org.junit.Assert.assertEquals
import org.junit.Test

class StoreRemoteTest {
    private val remote = StoreRemote()

    private fun down(code: Int, mode: StoreMode = StoreMode.WALK, repeat: Int = 0, long: Boolean = false) =
        remote.onKey(code, true, repeat, long, mode)

    private fun up(code: Int, mode: StoreMode = StoreMode.WALK) = remote.onKey(code, false, 0, false, mode)

    @Test fun repeatsAreDropped() {
        assertEquals(StoreCommand.Press(StoreKey.UP), down(KeyEvent.KEYCODE_DPAD_UP))
        repeat(5) { assertEquals(StoreCommand.Swallow, down(KeyEvent.KEYCODE_DPAD_UP, repeat = it + 1)) }
        assertEquals(StoreCommand.Release(StoreKey.UP), up(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(StoreCommand.Swallow, up(KeyEvent.KEYCODE_DPAD_UP))
    }

    @Test fun okIsAPressOrAHold() {
        assertEquals(StoreCommand.Swallow, down(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(StoreCommand.Ok, up(KeyEvent.KEYCODE_DPAD_CENTER))

        assertEquals(StoreCommand.Swallow, down(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(StoreCommand.LongOk, down(KeyEvent.KEYCODE_DPAD_CENTER, repeat = 1, long = true))
        assertEquals("once", StoreCommand.Swallow, down(KeyEvent.KEYCODE_DPAD_CENTER, repeat = 2))
        assertEquals("not a press too", StoreCommand.Swallow, up(KeyEvent.KEYCODE_DPAD_CENTER))
    }

    /** The release of the hold that opened the list must not choose from it. */
    @Test fun aHoldThatOpensTheSectionsDoesNotPickOne() {
        down(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(StoreCommand.LongOk, down(KeyEvent.KEYCODE_DPAD_CENTER, repeat = 1))
        assertEquals(StoreCommand.Swallow, down(KeyEvent.KEYCODE_DPAD_CENTER, StoreMode.DIRECTORY, repeat = 2))
        assertEquals(StoreCommand.Swallow, up(KeyEvent.KEYCODE_DPAD_CENTER, StoreMode.DIRECTORY))
    }

    @Test fun whereAHoldMeansNothingOkIsAtOnceAndOnce() {
        for (mode in listOf(StoreMode.INSPECT, StoreMode.DIRECTORY, StoreMode.TRAVEL)) {
            assertEquals(StoreCommand.Ok, down(KeyEvent.KEYCODE_DPAD_CENTER, mode))
            assertEquals(StoreCommand.Swallow, down(KeyEvent.KEYCODE_DPAD_CENTER, mode, repeat = 1, long = true))
            assertEquals(StoreCommand.Swallow, up(KeyEvent.KEYCODE_DPAD_CENTER, StoreMode.WALK))
        }
    }

    @Test fun aKeyHeldSinceBeforeIsNobodys() {
        assertEquals(StoreCommand.Swallow, down(KeyEvent.KEYCODE_DPAD_CENTER, repeat = 3))
        assertEquals(StoreCommand.Swallow, up(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(StoreCommand.Swallow, down(KeyEvent.KEYCODE_DPAD_LEFT, repeat = 3))
        assertEquals(StoreCommand.Swallow, up(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(StoreCommand.Press(StoreKey.LEFT), down(KeyEvent.KEYCODE_DPAD_LEFT))
        remote.forget()
        assertEquals("focus went away", StoreCommand.Swallow, up(KeyEvent.KEYCODE_DPAD_LEFT))
    }

    @Test fun theOtherKeys() {
        assertEquals(StoreCommand.Play, down(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(StoreCommand.Swallow, down(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, repeat = 1))
        assertEquals(StoreCommand.Play, down(KeyEvent.KEYCODE_BUTTON_X))
        assertEquals(StoreCommand.Sections, down(KeyEvent.KEYCODE_MENU))
        assertEquals(StoreCommand.Sections, down(KeyEvent.KEYCODE_BUTTON_Y))
        down(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(StoreCommand.Ok, up(KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(StoreCommand.Pass, down(KeyEvent.KEYCODE_BACK))
        assertEquals(StoreCommand.Pass, down(KeyEvent.KEYCODE_VOLUME_UP))
    }
}
