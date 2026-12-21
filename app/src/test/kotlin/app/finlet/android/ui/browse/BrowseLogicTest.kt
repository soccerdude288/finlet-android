package app.finlet.android.ui.browse

import app.finlet.android.ui.browseLibraries
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowseLogicTest {
    private fun resolve(bare: Boolean, offline: Boolean = false, answered: Boolean = true, busy: Boolean = false) =
        BrowsePresentation.resolve(isBare = bare, offline = offline, serverAnswered = answered, busy = busy)

    @Test
    fun bareAfterAFailedRefreshOffersRetryAndKeepsItWhileTrying() {
        assertEquals(BrowsePresentation.FAILED, resolve(bare = true, answered = false))
        assertEquals(BrowsePresentation.FAILED, resolve(bare = true, answered = false, busy = true))
    }

    @Test
    fun anAnsweredEmptyLibraryIsEmptyNotFailed() {
        assertEquals(BrowsePresentation.EMPTY, resolve(bare = true))
        assertEquals("offline is not a failure", BrowsePresentation.EMPTY, resolve(bare = true, offline = true, answered = false))
        assertEquals(BrowsePresentation.LOADING, resolve(bare = true, busy = true))
    }

    @Test
    fun cachedContentSurvivesAFailedRefresh() {
        assertEquals(BrowsePresentation.CONTENT, resolve(bare = false, answered = false))
    }

    @Test
    fun liveTvIsNeverALibrary() {
        fun view(id: String, type: String?) =
            MediaItem(id = id, name = id, type = JellyfinItemType.COLLECTION_FOLDER, collectionType = type)
        val liveTv = view("live", "livetv")
        assertEquals(listOf("m"), browseLibraries(listOf(view("m", "movies"), liveTv)).map { it.id })
        assertEquals(listOf("x"), browseLibraries(listOf(view("x", "mixed"), liveTv)).map { it.id })
        assertEquals(emptyList<MediaItem>(), browseLibraries(listOf(liveTv)))
    }
}
