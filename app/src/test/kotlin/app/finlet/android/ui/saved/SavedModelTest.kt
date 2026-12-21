package app.finlet.android.ui.saved

import app.finlet.android.TestHarness.Companion.boxSet
import app.finlet.android.TestHarness.Companion.episode
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.TestHarness.Companion.series
import app.finlet.android.download.SavedLayout
import app.finlet.android.download.SavedTile
import app.finlet.android.download.SavingCard
import app.finlet.android.startTab
import app.finlet.android.ui.SettingsFormatting
import app.finlet.android.ui.SettingsGate
import app.finlet.android.ui.ShellTab
import app.finlet.core.download.DownloadPhase
import app.finlet.core.download.DownloadQuality
import app.finlet.core.download.GroupDownloadSummary
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FinletTVDownloadsTests (captions, removal copy, the loop), and what a D-pad adds. */
class SavedModelTest {
    private val kid = SavedCopy(kid = true)
    private val grownUp = SavedCopy(kid = false)
    private val none = GroupDownloadSummary()

    // Detail's button

    @Test fun phaseCaptionsMatchFinletDetailTable() {
        val cases = listOf(
            Triple(null, 0, false) to "Save",
            Triple(null, 0, true) to "Save all",
            Triple(DownloadPhase.QUEUED, 0, false) to "Waiting",
            Triple(DownloadPhase.DOWNLOADING, 42, false) to "42%",
            Triple(DownloadPhase.DOWNLOADING, 50, false) to "50%",
            Triple(DownloadPhase.PAUSED, 50, false) to "Paused",
            Triple(DownloadPhase.FAILED, 0, false) to "Try again",
            Triple(DownloadPhase.DONE, 100, false) to "Saved",
        )
        for ((given, expected) in cases) {
            assertEquals("$given", expected, SaveLogic.caption(given.first, given.second, given.third))
        }
        assertEquals("a length nobody knows is not 0%", "Saving…", SaveLogic.caption(DownloadPhase.DOWNLOADING, 0, false))
        // Every percent, in whole ones: floating point never takes one away.
        (1..100).forEach { assertEquals("$it%", SaveLogic.caption(DownloadPhase.DOWNLOADING, it, false)) }
    }

    @Test fun statusSaysWhatItCan() {
        assertEquals("Saving… 120 MB", SaveLogic.status(DownloadPhase.DOWNLOADING, 0, 120_000_000))
        assertEquals("Saving…", SaveLogic.status(DownloadPhase.DOWNLOADING, 0, 0))
        assertEquals("7%", SaveLogic.status(DownloadPhase.DOWNLOADING, 7, 5))
        assertEquals("Paused · 7%", SaveLogic.status(DownloadPhase.PAUSED, 7, 5))
        assertEquals("Paused", SaveLogic.status(DownloadPhase.PAUSED, 0, 5))
        assertEquals("Waiting", SaveLogic.status(DownloadPhase.QUEUED, 0, 0))
        assertEquals("Couldn't save", SaveLogic.status(DownloadPhase.FAILED, 40, 0))
    }

    @Test fun talkBackHearsTens() {
        assertNull(SaveLogic.spokenPercent(9))
        assertEquals("40 percent", SaveLogic.spokenPercent(42))
        assertEquals("100 percent", SaveLogic.spokenPercent(100))
        assertEquals("Save all", SaveLogic.spoken(null, isGroup = true))
        assertEquals("Saving", SaveLogic.spoken(DownloadPhase.DOWNLOADING, isGroup = false))
    }

    // Menus and questions

    @Test fun aRunningSavePausesAndAPausedOneCarriesOn() {
        assertEquals(listOf(SaveChoice.PAUSE, SaveChoice.STOP), SaveLogic.choices(DownloadPhase.DOWNLOADING, false, none))
        assertEquals(listOf(SaveChoice.PAUSE, SaveChoice.STOP), SaveLogic.choices(DownloadPhase.QUEUED, false, none))
        assertEquals(listOf(SaveChoice.RESUME, SaveChoice.STOP), SaveLogic.choices(DownloadPhase.PAUSED, false, none))
        assertEquals(listOf(SaveChoice.TRY_AGAIN, SaveChoice.STOP), SaveLogic.choices(DownloadPhase.FAILED, false, none))
        assertEquals(listOf(SaveChoice.REMOVE), SaveLogic.choices(DownloadPhase.DONE, false, none))
        assertTrue(SaveLogic.choices(null, false, none).isEmpty())
    }

    @Test fun aHalfSavedShowCanKeepWhatItHas() {
        val half = GroupDownloadSummary(saved = 2, inFlight = 3)
        assertEquals(
            listOf(SaveChoice.PAUSE, SaveChoice.STOP_REST, SaveChoice.REMOVE),
            SaveLogic.choices(DownloadPhase.DOWNLOADING, true, half),
        )
        assertEquals("Remove all, including 2 saved", SaveLogic.label(SaveChoice.REMOVE, grownUp, half))
        assertEquals("Pause all", SaveLogic.label(SaveChoice.PAUSE, grownUp, half))
        assertEquals("Remove from this TV", SaveLogic.label(SaveChoice.REMOVE, grownUp, GroupDownloadSummary(saved = 2)))
        assertEquals(
            listOf(SaveChoice.PAUSE, SaveChoice.STOP),
            SaveLogic.choices(DownloadPhase.DOWNLOADING, true, GroupDownloadSummary(inFlight = 3)),
        )
        val rest = SaveLogic.question(SaveChoice.STOP_REST, series("s", "TV-Y"), DownloadPhase.DOWNLOADING, half, grownUp)!!
        assertEquals("3 more episodes are on the way. 2 saved episodes stay on this TV.", rest.message)
        val one = SaveLogic.question(
            SaveChoice.STOP_REST, boxSet("b"), DownloadPhase.DOWNLOADING, GroupDownloadSummary(saved = 1, paused = 1), grownUp,
        )!!
        assertEquals("1 more video is on the way. 1 saved video stays on this TV.", one.message)
    }

    @Test fun removalCopyDistinguishesStopFromDelete() {
        val stop = SaveLogic.question(SaveChoice.STOP, movie("Solo"), DownloadPhase.DOWNLOADING, none, grownUp)!!
        assertEquals("Stop saving", stop.confirm)
        assertEquals("Keep saving", stop.cancel)
        val remove = SaveLogic.question(SaveChoice.REMOVE, movie("Solo"), DownloadPhase.DONE, none, grownUp)!!
        assertEquals("Remove", remove.confirm)
        assertEquals("Solo won't be here to watch without the internet.", remove.message)
        val all = SaveLogic.question(SaveChoice.REMOVE, series("Bluey", "TV-Y"), DownloadPhase.DONE, GroupDownloadSummary(saved = 3), grownUp)!!
        assertEquals("Remove all 3 saved episodes?", all.title)
    }

    @Test fun onlyWhatWouldLoseSomethingAsks() {
        for (choice in listOf(SaveChoice.PAUSE, SaveChoice.RESUME, SaveChoice.TRY_AGAIN)) {
            assertNull(SaveLogic.question(choice, movie("m"), DownloadPhase.PAUSED, none, kid))
        }
        assertNull("a failed save holds nothing", SaveLogic.question(SaveChoice.STOP, movie("m"), DownloadPhase.FAILED, none, kid))
        assertTrue(SaveLogic.question(SaveChoice.STOP, movie("m"), DownloadPhase.QUEUED, none, kid) != null)
    }

    // Save all

    @Test fun saveAllCountsWhatItWouldQueue() {
        val show = series("Bluey", "TV-Y")
        assertEquals("Save all 130 episodes?", SaveLogic.saveAll(show, 130, 0).title)
        assertEquals("Save all 1 episode?", SaveLogic.saveAll(show, 1, 0).title)
        assertEquals("Save the other 12 episodes?", SaveLogic.saveAll(show, 12, 3).title)
        assertEquals("Save every episode of Bluey?", SaveLogic.saveAll(show, null, 0).title)
        assertEquals("Save all 4 titles?", SaveLogic.saveAll(boxSet("Set"), 4, 0).title)
        assertEquals("Cancel", SaveLogic.saveAll(show, 1, 0).cancel)
        assertEquals("Save All", SaveLogic.saveAll(show, 1, 0).confirm)
    }

    @Test fun remainingLeavesOutWhatIsSavedOrOnItsWay() {
        val phases = mapOf(
            "a" to DownloadPhase.DONE, "b" to DownloadPhase.FAILED, "c" to DownloadPhase.QUEUED, "d" to DownloadPhase.PAUSED,
        )
        val episodes = listOf("a", "b", "c", "d", "e").mapIndexed { i, id -> episode(id, "s", i + 1) } +
            MediaItem(id = "v", name = "v", type = JellyfinItemType.EPISODE, locationType = "Virtual")
        assertEquals("the failed one and the new one", 2, SaveLogic.remaining(episodes) { phases[it.id] })
        assertEquals("not yet aired is not savable", 5, SaveLogic.savable(episodes)!!.size)
        assertNull(SaveLogic.remaining(null) { null })
    }

    // The page's words

    @Test fun summaryAndEmptyStates() {
        assertEquals("3 saved · 2.10 GB used · room for 1.00 GB", grownUp.summary(3, 2_100_000_000, 1_000_000_000).normalized())
        assertTrue(kid.summary(1, 5_000_000, null).endsWith("works without wifi"))
        assertFalse("a room nobody can measure isn't made up", grownUp.summary(1, 5_000_000, null).contains("room"))
        assertEquals("Ask a grown-up for wifi to save shows.", kid.emptyHint(offline = true))
        assertTrue(grownUp.emptyHint(offline = false).contains("Save button"))
        assertEquals("Find something to save", kid.emptyAction)
        assertEquals("Stop saving 2 titles?", grownUp.stopAllTitle(2))
    }

    /** "2.1 GB" and "2.10 GB" are both fine. */
    private fun String.normalized() = replace("2.1 GB", "2.10 GB").replace("1 GB", "1.00 GB").replace("1.0 GB", "1.00 GB")

    @Test fun settingsSayWhatAnHourTakes() {
        assertEquals("Original (same as on the server)", SettingsFormatting.downloadQualityLabel(DownloadQuality.ORIGINAL))
        assertEquals("Standard (about 1.9 GB an hour)", SettingsFormatting.downloadQualityLabel(DownloadQuality.STANDARD))
        assertEquals("Low (about 570 MB an hour)", SettingsFormatting.downloadQualityLabel(DownloadQuality.LOW))
        assertEquals("Nothing saved yet", SettingsFormatting.storageUsed(0))
        assertEquals("This TV is full", SettingsFormatting.storageRoom(0))
    }

    // Tabs and the launch hook

    @Test fun savedTabAndSettingsRelockFormALoop() {
        assertEquals("Saved", ShellTab.SAVED.label)
        assertTrue("leaving Settings for Saved must relock", SettingsGate.shouldRelock(ShellTab.SAVED, unlocked = true))
        assertFalse(SettingsGate.shouldRelock(ShellTab.SETTINGS, unlocked = true))
        assertEquals(ShellTab.SAVED, startTab("saved"))
        assertEquals(ShellTab.SAVED, startTab(" Downloads "))
        assertEquals(ShellTab.LIVE_TV, startTab("livetv"))
        assertNull(startTab("detail"))
        assertNull(startTab(null))
    }

    // Focus

    private fun card(id: String, item: MediaItem = movie(id)) = SavingCard(id, item, DownloadPhase.DOWNLOADING)

    private fun layout(saving: List<SavingCard> = emptyList(), tiles: List<MediaItem> = emptyList()) =
        SavedLayout("server", "kid", saving, tiles.map { SavedTile(it) })

    private fun resolve(key: String?, now: SavedLayout, before: SavedLayout?, action: Boolean = true) =
        SavedFocus.resolve(key, now, before, action)

    @Test fun nothingMovesTheFocusWhileItsCardIsThere() {
        val before = layout(listOf(card("a"), card("b")), listOf(movie("m")))
        val now = layout(listOf(card("b")), listOf(movie("a"), movie("m")))
        assertEquals("a finishing above it", SavedFocus.saving("b"), resolve(SavedFocus.saving("b"), now, before))
        assertEquals(SavedFocus.tile("m"), resolve(SavedFocus.tile("m"), now, before))
    }

    @Test fun aFinishedSaveHandsItsFocusOn() {
        val before = layout(listOf(card("a"), card("b")), listOf(movie("m")))
        assertEquals(
            "to the one in its place",
            SavedFocus.saving("b"), resolve(SavedFocus.saving("a"), layout(listOf(card("b")), listOf(movie("a"), movie("m"))), before),
        )
        assertEquals(
            "the last one, to the title it became",
            SavedFocus.tile("a"),
            resolve(SavedFocus.saving("a"), layout(tiles = listOf(movie("a"), movie("m"))), layout(listOf(card("a")))),
        )
        val ep = episode("e1", "bluey", 1)
        assertEquals(
            "an episode, to its show",
            SavedFocus.tile("bluey"),
            resolve(SavedFocus.saving("e1"), layout(tiles = listOf(movie("m"), series("bluey", "TV-Y"))), layout(listOf(card("e1", ep)))),
        )
        assertEquals(
            "stopped, so it became nothing",
            SavedFocus.tile("m"), resolve(SavedFocus.saving("a"), layout(tiles = listOf(movie("m"))), layout(listOf(card("a")))),
        )
    }

    @Test fun aRemovedTitleGivesWayToItsNeighbour() {
        val before = layout(tiles = listOf(movie("a"), movie("b"), movie("c")))
        assertEquals(SavedFocus.tile("c"), resolve(SavedFocus.tile("b"), layout(tiles = listOf(movie("a"), movie("c"))), before))
        assertEquals(SavedFocus.tile("b"), resolve(SavedFocus.tile("c"), layout(tiles = listOf(movie("a"), movie("b"))), before))
        assertEquals("the last one", SavedFocus.EMPTY, resolve(SavedFocus.tile("a"), layout(), before))
        assertNull("and offline there is nothing left to press", resolve(SavedFocus.tile("a"), layout(), before, action = false))
    }

    @Test fun theEmptyButtonGivesWayToTheFirstThingSaved() {
        assertEquals(SavedFocus.saving("a"), resolve(SavedFocus.EMPTY, layout(listOf(card("a"))), layout()))
        assertEquals(SavedFocus.tile("m"), resolve(null, layout(tiles = listOf(movie("m"))), null))
    }
}
