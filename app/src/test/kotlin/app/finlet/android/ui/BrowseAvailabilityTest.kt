package app.finlet.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseAvailabilityTest {
    @Test
    fun allBrowseEntriesOpenAndTakeFocusOnline() {
        for (kind in BrowseEntryKind.entries) {
            val availability = browseEntryAvailability(kind, offline = false)
            var openings = 0

            availability.open { openings++ }

            assertTrue("$kind should open online", availability.canOpen)
            assertTrue("$kind should take focus online", availability.canFocus)
            assertEquals("$kind should invoke its route online", 1, openings)
            assertNull("$kind should not explain a disabled route online", availability.explanation)
        }
    }

    @Test
    fun allBrowseEntriesStayVisibleButCannotOpenOrTakeFocusOffline() {
        for (kind in BrowseEntryKind.entries) {
            val availability = browseEntryAvailability(kind, offline = true)
            var openings = 0

            availability.open { openings++ }

            assertFalse("$kind should not open offline", availability.canOpen)
            assertFalse("$kind should not take focus offline", availability.canFocus)
            assertEquals("$kind should not invoke its route offline", 0, openings)
            assertEquals("$kind should explain why it is disabled", "Connect to browse", availability.explanation)
        }
    }

    @Test
    fun offlineGridsOpenOverWhatIsSavedExceptPlaylists() {
        for (kind in BrowseEntryKind.entries) {
            val availability = browseEntryAvailability(kind, offline = true, hasSaved = true)
            assertEquals("$kind", kind != BrowseEntryKind.Playlist, availability.canOpen)
            assertEquals("$kind", kind != BrowseEntryKind.Playlist, availability.canFocus)
        }
        assertTrue(browseEntryAvailability(BrowseEntryKind.Playlist, offline = false, hasSaved = true).canOpen)
    }
}
