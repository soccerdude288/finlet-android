package app.finlet.baselineprofile

import android.content.Intent
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Records the code paths of a normal session: cold start into Home, scroll
 * the rows, open a title's Detail, then Browse and a library grid, a search,
 * and a title played, scrubbed and left. The plugin writes the result to
 * `app/src/release/generated/baselineProfiles`, and profileinstaller compiles
 * it ahead of time at install.
 *
 * Needs a real server, an account with an empty password, and the ID of an
 * H.264/AAC MP4 that plays directly and has trickplay and chapters. Pass them as
 * `-Pandroid.testInstrumentationRunnerArguments.server=…`, `.user=…` and
 * `.item=…`. It really plays: the user's place in that title moves.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule val rule = BaselineProfileRule()

    private val args = InstrumentationRegistry.getArguments()
    private val server = requireNotNull(args.getString("server")) { "Pass the server address" }
    private val user = requireNotNull(args.getString("user")) { "Pass the user name" }
    private val item = requireNotNull(args.getString("item")) { "Pass the item ID" }

    @Test
    fun generate() = rule.collect(
        packageName = PACKAGE,
        includeInStartupProfile = true,
        maxIterations = 3,
        stableIterations = 2,
    ) {
        pressHome()
        startActivityAndWait(
            Intent().apply {
                setClassName(PACKAGE, "app.finlet.android.MainActivity")
                putExtra("mt.server", server)
                putExtra("mt.user", user)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
        )
        device.waitForRows()

        // Home: down through the billboard and rows, across one row.
        device.press(UiDevice::pressDPadDown, 6)
        device.press(UiDevice::pressDPadRight, 6)
        device.press(UiDevice::pressDPadLeft, 3)

        // Detail and back.
        device.press(UiDevice::pressDPadCenter, 1, settleMs = 2_500)
        device.press(UiDevice::pressDPadDown, 3)
        device.press(UiDevice::pressBack, 1, settleMs = 1_500)

        // Browse tab, then the first library tile's grid.
        device.press(UiDevice::pressDPadUp, 10)
        device.press(UiDevice::pressDPadRight, 1)
        device.press(UiDevice::pressDPadCenter, 1, settleMs = 2_500)
        device.press(UiDevice::pressDPadDown, 1)
        device.press(UiDevice::pressDPadCenter, 1, settleMs = 3_000)
        device.press(UiDevice::pressDPadDown, 6)
        device.press(UiDevice::pressDPadRight, 4)
        device.press(UiDevice::pressBack, 1, settleMs = 1_500)

        // Search, two tabs to the left: type, let the results land, look along them.
        device.press(UiDevice::pressDPadUp, 10)
        device.press(UiDevice::pressDPadLeft, 2, settleMs = 1_000)
        device.wait(Until.findObject(By.desc(SEARCH_FIELD)), 5_000)?.click()
        Thread.sleep(1_500)
        device.executeShellCommand("input text the")
        Thread.sleep(3_000)
        // The keyboard goes first.
        device.press(UiDevice::pressBack, 1, settleMs = 1_500)
        device.press(UiDevice::pressDPadDown, 3)
        device.press(UiDevice::pressDPadRight, 3)

        // A title by deep link, since what Home leads with may not play directly.
        device.executeShellCommand("am start -a android.intent.action.VIEW -d finlet://item/$item $PACKAGE")
        if (device.wait(Until.hasObject(By.text(PLAY)), 15_000) == true) {
            Thread.sleep(2_000)
            // Play has the focus. The spinner goes when there is a picture.
            device.press(UiDevice::pressDPadCenter, 1, settleMs = 2_000)
            device.wait(Until.gone(By.desc("Loading")), 30_000)
            Thread.sleep(8_000)
            // Scrub: one run of presses, one seek.
            device.press(UiDevice::pressDPadRight, 3, settleMs = 250)
            Thread.sleep(4_000)
            // Back hides the controls before it leaves the player.
            for (attempt in 0 until 3) {
                if (device.hasObject(By.text(PLAY))) break
                device.press(UiDevice::pressBack, 1, settleMs = 2_000)
            }
        }
    }

    private fun UiDevice.waitForRows() {
        // The tab row shows before the rows; a library row title means the
        // server answered and the cards are composing.
        wait(Until.hasObject(By.text("Browse")), 20_000)
        wait(Until.hasObject(By.textContains("Movies")), 20_000)
        waitForIdle()
    }

    private fun UiDevice.press(key: (UiDevice) -> Boolean, times: Int, settleMs: Long = 400) {
        repeat(times) {
            key(this)
            waitForIdle()
            Thread.sleep(settleMs)
        }
    }

    private companion object {
        const val PACKAGE = "app.finlet.next"

        /** Detail's Play button, with a saved place or without. */
        val PLAY: Pattern = Pattern.compile("(Play|Resume)( .*)?")

        /** The search box, as a kid's and as a grown-up's. */
        val SEARCH_FIELD: Pattern = Pattern.compile("Find a show or movie|Movies, shows, episodes and people")
    }
}
