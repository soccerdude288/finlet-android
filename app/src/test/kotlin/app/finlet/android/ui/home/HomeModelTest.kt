package app.finlet.android.ui.home

import app.finlet.android.HomeRow
import app.finlet.android.HomeRowKind
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.CollectionRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeModelTest {
    private fun item(id: String) = MediaItem(id = id, name = id, type = JellyfinItemType.MOVIE)
    private fun row(key: String, vararg ids: String, kind: HomeRowKind = HomeRowKind.LIBRARY) =
        HomeRow(title = key, items = ids.map(::item), kind = kind, key = key)

    private fun scene(
        vararg rows: HomeRow,
        presentation: HomePresentation = HomePresentation.CONTENT,
        hero: Boolean = true,
        banner: Boolean = false,
    ) = HomeFocus.Scene(presentation, HomeSection.list(rows.toList(), emptyList(), grownUp = true), hero, banner)

    // Presentation

    @Test fun loadingOnlyUntilTheFirstAnswer() {
        assertEquals(HomePresentation.LOADING, HomePresentation.resolve(rowsEmpty = true, answered = null, offline = true))
        assertEquals(HomePresentation.CONTENT, HomePresentation.resolve(rowsEmpty = false, answered = null, offline = true))
    }

    @Test fun aMuteServerIsNotAnEmptyOne() {
        assertEquals(HomePresentation.UNREACHABLE, HomePresentation.resolve(true, answered = false, offline = false))
        assertEquals(HomePresentation.UNREACHABLE, HomePresentation.resolve(true, answered = true, offline = true))
        assertEquals(HomePresentation.EMPTY, HomePresentation.resolve(true, answered = true, offline = false))
        assertEquals(HomePresentation.CONTENT, HomePresentation.resolve(false, answered = false, offline = true))
    }

    // Sections

    @Test fun wideRowsAreContinueWatchingNextUpAndHomeVideos() {
        val sections = HomeSection.list(
            listOf(
                row("kw", "a", kind = HomeRowKind.KEEP_WATCHING),
                row("nu", "b", kind = HomeRowKind.NEXT_UP),
                row("hv", "c").copy(collectionType = "homevideos"),
                row("mv", "d").copy(collectionType = "movies"),
                row("none"),
            ),
            emptyList(),
            grownUp = false,
        )
        assertEquals(listOf("kw", "nu", "hv", "mv"), sections.map { it.key })
        assertEquals(listOf(true, true, true, false), sections.map { it.wide })
        assertEquals(listOf(true, true, false, false), sections.map { it.plays })
    }

    @Test fun collectionsSitAfterTheThirdShelfForGrownUpsOnly() {
        val sets = listOf(CollectionRow(item("set"), listOf(item("x"), item("y"))))
        val four = listOf(row("1", "a"), row("2", "b"), row("3", "c"), row("4", "d"))
        assertEquals(
            listOf("1", "2", "3", "collections", "4"),
            HomeSection.list(four, sets, grownUp = true).map { it.key },
        )
        assertEquals(listOf("1", "collections"), HomeSection.list(four.take(1), sets, grownUp = true).map { it.key })
        assertEquals(4, HomeSection.list(four, sets, grownUp = false).size)
        assertEquals(4, HomeSection.list(four, emptyList(), grownUp = true).size)
        val shelf = HomeSection.list(four, sets, grownUp = true)[3]
        assertTrue(shelf.isCollections)
        assertEquals(mapOf("set" to 2), shelf.collectionCounts)
        assertTrue(HomeSection.list(emptyList(), sets, grownUp = true).isEmpty())
    }

    @Test fun grownUpsContinueWatching() {
        val rows = listOf(HomeRow("Keep Watching", listOf(item("a")), HomeRowKind.KEEP_WATCHING))
        assertEquals("Continue Watching", HomeSection.list(rows, emptyList(), grownUp = true).single().title)
        assertEquals("Keep Watching", HomeSection.list(rows, emptyList(), grownUp = false).single().title)
    }

    // Focus

    @Test fun cardKeysSurviveColonsInTheRowKey() {
        assertEquals("library:abc" to "42", HomeFocus.parseCard(HomeFocus.card("library:abc", "42")))
        assertNull(HomeFocus.parseCard(HomeFocus.PLAY))
    }

    @Test fun homeStartsOnPlayOrTryAgain() {
        assertEquals(HomeFocus.PLAY, scene(row("1", "a")).entry)
        assertEquals(HomeFocus.card("1", "a"), scene(row("1", "a"), hero = false).entry)
        assertEquals(HomeFocus.TRY_AGAIN, scene(presentation = HomePresentation.UNREACHABLE).entry)
        assertEquals(HomeFocus.TRY_AGAIN, scene(presentation = HomePresentation.EMPTY).entry)
        assertNull(scene(presentation = HomePresentation.LOADING).entry)
    }

    @Test fun aCardStillThereKeepsTheFocusWhereverItMoved() {
        val saved = HomeFocus.card("kw", "b")
        assertEquals(saved, HomeFocus.resolve(saved, scene(row("kw", "b", "a")), rowIndex = 0, cardIndex = 1))
    }

    @Test fun aRemovedCardHandsFocusToTheOneInItsPlace() {
        val saved = HomeFocus.card("kw", "b")
        assertEquals(HomeFocus.card("kw", "c"), HomeFocus.resolve(saved, scene(row("kw", "a", "c")), 0, 1))
        assertEquals("the last card", HomeFocus.card("kw", "a"), HomeFocus.resolve(saved, scene(row("kw", "a")), 0, 1))
    }

    @Test fun aRemovedRowHandsFocusToTheRowInItsPlace() {
        val saved = HomeFocus.card("kw", "b")
        assertEquals(HomeFocus.card("new", "n"), HomeFocus.resolve(saved, scene(row("new", "n"), row("lib", "l")), 0, 1))
        assertEquals(HomeFocus.card("lib", "l"), HomeFocus.resolve(saved, scene(row("new", "n"), row("lib", "l")), 5, 1))
    }

    @Test fun aVanishedButtonFallsBackToTheStart() {
        assertEquals(HomeFocus.PLAY, HomeFocus.resolve(HomeFocus.TRY_AGAIN, scene(row("1", "a")), 0, 0))
        assertEquals(HomeFocus.PLAY, HomeFocus.resolve(HomeFocus.BANNER, scene(row("1", "a")), 0, 0))
        assertEquals(
            HomeFocus.TRY_AGAIN,
            HomeFocus.resolve(HomeFocus.card("1", "a"), scene(presentation = HomePresentation.UNREACHABLE), 0, 0),
        )
        assertEquals(HomeFocus.PLAY, HomeFocus.resolve(null, scene(row("1", "a")), 0, 0))
    }

    @Test fun buttonsBelongToTheirScreens() {
        assertTrue(HomeFocus.BANNER in scene(row("1", "a"), banner = true))
        assertFalse(HomeFocus.BANNER in scene(row("1", "a")))
        assertFalse(HomeFocus.CHANGE_SERVER in scene(presentation = HomePresentation.EMPTY))
        assertTrue(HomeFocus.BROWSE in scene(presentation = HomePresentation.EMPTY))
        val away = scene(presentation = HomePresentation.UNREACHABLE)
        assertFalse("nothing saved, nothing to watch", HomeFocus.WATCH_SAVED in away)
        assertTrue(HomeFocus.WATCH_SAVED in away.copy(hasSaved = true))
        assertFalse(HomeFocus.WATCH_SAVED in scene(row("1", "a")).copy(hasSaved = true))
        assertFalse(HomeFocus.SURPRISE in scene(row("1", "a")).copy(hasSurprise = false))
    }

    /** `FinletTVHomeFocusClaim`: the first ask is quick, and it keeps asking for about 2.5 s. */
    @Test fun theStartingFocusIsClaimedForAFewSeconds() {
        assertEquals(150L, HomeFocus.CLAIM_DELAYS_MILLIS.first())
        assertEquals(2_500L, HomeFocus.CLAIM_DELAYS_MILLIS.sum())
    }
}
