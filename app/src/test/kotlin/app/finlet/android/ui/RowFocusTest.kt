package app.finlet.android.ui

import androidx.compose.ui.focus.FocusRequester
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class RowFocusTest {
    private val last = mutableMapOf<String, String>()
    private val first = FocusRequester()
    private val second = FocusRequester()

    private fun row() = RowFocus(last, "home:next-up").apply {
        attach("a", first)
        attach("b", second)
    }

    @Test fun aFreshRowStartsAtItsFirstCard() {
        assertSame(first, row().target("a"))
    }

    @Test fun aRowThatWasDroppedAndBuiltAgainStillReturnsToItsCard() {
        row().noteFocused("b")
        assertSame(second, row().target("a"))
    }

    @Test fun aCardThatLeftGivesWayToTheFirst() {
        val row = row().apply { noteFocused("b") }
        row.detach("b", second)
        assertSame(first, row.target("a"))
        row.detach("a", first)
        assertNull(row.target("a"))
    }

    @Test fun aCardDrawnAgainIsNotDetachedByItsOldSelf() {
        val row = row().apply { noteFocused("b") }
        val redrawn = FocusRequester()
        row.attach("b", redrawn)
        row.detach("b", second)
        assertSame(redrawn, row.target("a"))
    }
}
