package app.finlet.android.ui.home

import app.finlet.android.HomeRowKind
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `FinletTVHomeCardActionTests`, and the long-press guard the Android menu needs. */
class HomeCardActionsTest {
    private val episode =
        MediaItem(id = "e", name = "Muddy Puddles", type = JellyfinItemType.EPISODE, seriesId = "s", seriesName = "Peppa Pig")
    private val movie = MediaItem(id = "m", name = "Cars", type = JellyfinItemType.MOVIE)

    private fun resolve(
        item: MediaItem = episode,
        row: HomeRowKind = HomeRowKind.KEEP_WATCHING,
        played: Boolean = false,
        fraction: Double? = 0.4,
        grownUp: Boolean = true,
        offline: Boolean = false,
        showBlocked: Boolean = false,
        okPlays: Boolean = false,
        saved: Boolean = false,
    ) = HomeCardActions.resolve(item, row, played, fraction, grownUp, offline, showBlocked, okPlays, saved)

    @Test fun grownUpContinueWatchingEpisodeGetsEveryAction() {
        assertEquals(
            HomeCardActions(
                goToShow = true, playFromBeginning = true, markWatched = true, removeFromContinueWatching = true,
            ),
            resolve(),
        )
    }

    @Test fun kidGetsNoWrites() {
        assertEquals(HomeCardActions(goToShow = true, playFromBeginning = true), resolve(grownUp = false))
    }

    @Test fun aBlockedShowIsNotOffered() {
        assertFalse(resolve(grownUp = false, showBlocked = true).goToShow)
    }

    @Test fun removeOnlyInContinueWatchingAndNoWritesOffline() {
        val nextUp = resolve(row = HomeRowKind.NEXT_UP, fraction = null)
        assertFalse(nextUp.removeFromContinueWatching)
        assertFalse("not started: Play already starts at 0:00", nextUp.playFromBeginning)
        assertEquals(HomeCardActions(goToShow = true), resolve(offline = true))
        assertEquals(
            "a saved one plays from 0:00 with no server",
            HomeCardActions(goToShow = true, playFromBeginning = true), resolve(offline = true, saved = true),
        )
    }

    @Test fun watchedPosterOffersUnwatched() {
        assertEquals(
            HomeCardActions(markUnwatched = true),
            resolve(movie, HomeRowKind.RECENTLY_ADDED, played = true, fraction = null, showBlocked = true),
        )
    }

    @Test fun seriesNeverOffersPlayFromBeginning() {
        val show = MediaItem(id = "s", name = "Bluey", type = JellyfinItemType.SERIES)
        assertTrue(resolve(show, HomeRowKind.RECENTLY_ADDED, fraction = 0.5, grownUp = false, showBlocked = true).isEmpty)
    }

    @Test fun aCardThatPlaysAlwaysHasAWayToItsDetails() {
        assertEquals(
            HomeCardActions(moreInfo = true),
            resolve(movie, HomeRowKind.NEXT_UP, fraction = null, grownUp = false, showBlocked = true, okPlays = true),
        )
    }

    @Test fun thePressThatOpenedTheMenuChoosesNothing() {
        val guard = LongPressGuard()
        assertTrue("repeat", guard.swallows(isDown = true, repeatCount = 12))
        assertTrue("release", guard.swallows(isDown = false, repeatCount = 0))
        assertFalse("a fresh press", guard.swallows(isDown = true, repeatCount = 0))
        assertFalse(guard.swallows(isDown = false, repeatCount = 0))
    }
}
