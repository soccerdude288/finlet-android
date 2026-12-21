package app.finlet.android.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which tab changes pull the focus in the bar along, and which only follow it. */
class BarChoicesTest {
    private val choices = BarChoices()

    @Test fun movingAlongTheBarNeverPullsItBack() {
        choices.chose(ShellTab.BROWSE)
        choices.chose(ShellTab.SAVED)
        // Right is held: Browse's turn comes when the focus is on Saved already.
        assertTrue(choices.isOwn(ShellTab.BROWSE))
        assertTrue(choices.isOwn(ShellTab.SAVED))
    }

    @Test fun aChangeThatNeverCameThroughIsForgotten() {
        choices.chose(ShellTab.BROWSE)
        choices.chose(ShellTab.SAVED)
        assertTrue("both at once", choices.isOwn(ShellTab.SAVED))
        assertFalse("the launch hook, later", choices.isOwn(ShellTab.BROWSE))
    }

    @Test fun anyoneElsesChangeBringsTheFocusAlong() {
        assertFalse(choices.isOwn(ShellTab.SAVED))
        choices.chose(ShellTab.BROWSE)
        assertFalse(choices.isOwn(ShellTab.HOME))
        assertFalse("overtaken", choices.isOwn(ShellTab.BROWSE))
    }
}
