package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.playback.ResumeRule
import app.finlet.core.playback.ResumeState
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of FinletTVDetailLogicTests. */
class DetailLogicTest {
    private fun movie(id: String = "m") = MediaItem(id = id, name = id, type = JellyfinItemType.MOVIE)

    private val series = MediaItem(id = "series", name = "Gravity Falls", type = JellyfinItemType.SERIES)
    private val boxSet = MediaItem(id = "box", name = "Ice Age", type = JellyfinItemType.BOX_SET)

    private fun episode(id: String, season: Int?, index: Int?) = MediaItem(
        id = id,
        name = "Stumpfest",
        type = JellyfinItemType.EPISODE,
        runTimeTicks = 22L * 60 * 10_000_000,
        seriesId = "series",
        seriesName = "Gravity Falls",
        indexNumber = index,
        parentIndexNumber = season,
    )

    private fun resume(position: Double, duration: Double) = ResumeState.of(position, duration)

    // Resume / Start Over

    @Test fun movieWithProgressReadsResumeWithTimeAndOffersStartOver() {
        val states = mapOf("m" to resume(34 * 60 + 12.0, 7200.0))
        assertEquals("Resume 34:12", DetailLogic.playLabel(movie(), null, states::get))
        assertEquals("m", DetailLogic.startOverTarget(movie(), null, states::get)?.id)
    }

    @Test fun positionThePlayerWouldIgnoreReadsPlayWithoutStartOver() {
        // At or under the player's 5 s floor, and past its 95 % ceiling.
        for (state in listOf(resume(3.0, 7200.0), resume(5.0, 7200.0), resume(6840.0, 7200.0), resume(7000.0, 7200.0))) {
            assertEquals("Play", DetailLogic.playLabel(movie(), null) { state })
            assertNull(DetailLogic.startOverTarget(movie(), null) { state })
            assertFalse(ResumeRule.resumes(state.positionSeconds, state.durationSeconds))
        }
        assertTrue(ResumeRule.resumes(5.1, 7200.0))
        assertTrue("an unknown length can still resume", ResumeRule.resumes(60.0, 0.0))
    }

    @Test fun clockRoundsDownAndShowsHours() {
        assertEquals("1:04:12", DetailLogic.clock(3852.9))
        assertEquals("1:05", DetailLogic.clock(65.0))
        assertEquals("0:00", DetailLogic.clock(Double.NaN))
    }

    @Test fun seriesLabelNamesTheEpisode() {
        val target = episode("e", season = 2, index = 5)
        assertEquals("Resume S2 E5", DetailLogic.playLabel(series, target) { resume(600.0, 1320.0) })
        assertEquals("Play S2 E5", DetailLogic.playLabel(series, target) { null })
        assertEquals("Play", DetailLogic.playLabel(series, null) { null })
        assertEquals("Play Special 3", DetailLogic.playLabel(series, episode("s", 0, 3)) { null })
        assertEquals("Play E3", DetailLogic.playLabel(series, episode("s", null, 3)) { null })
        assertEquals("Play", DetailLogic.playLabel(series, episode("s", 1, null)) { null })
        assertEquals("e", DetailLogic.startOverTarget(series, target) { resume(600.0, 1320.0) }?.id)
    }

    @Test fun aBoxSetPlaysWithoutStartOver() {
        assertEquals("Play", DetailLogic.playLabel(boxSet, null) { resume(600.0, 1320.0) })
        assertNull(DetailLogic.startOverTarget(boxSet, null) { resume(600.0, 1320.0) })
    }

    // A press on Play

    @Test fun playIsHeldOnlyWhileThereIsNothingToStart() {
        val target = episode("e", 1, 1)
        fun press(item: MediaItem, known: Boolean = true, target: MediaItem? = null, loading: Boolean = false) =
            DetailLogic.playPress(item, known, target, loading)

        assertEquals(PlayPress.Start(movie()), press(movie()))
        assertEquals("a movie never waits", PlayPress.Start(movie()), press(movie(), loading = true))
        assertEquals(PlayPress.Hold, press(series, loading = true))
        assertEquals(PlayPress.Start(target), press(series, target = target, loading = true))
        assertEquals(PlayPress.Start(target), press(series, target = target))
        // Nothing loaded (offline / failed): the view model resolves the group.
        assertEquals(PlayPress.Start(series), press(series))
        assertEquals(PlayPress.Hold, press(boxSet, loading = true))
        // A title nobody has judged yet is never handed to the player.
        assertEquals(PlayPress.Hold, press(movie(), known = false))
        assertEquals(PlayPress.Hold, press(series, known = false, target = target))
    }

    // Cards agree with the button

    @Test fun cardsCarryThePositionPlayWouldUse() {
        val stale = movie().copy(userData = UserItemData(playbackPositionTicks = 50))
        assertEquals(0L, DetailLogic.withResume(stale, null).userData?.playbackPositionTicks)
        assertEquals(
            600L * 10_000_000,
            DetailLogic.withResume(movie(), resume(600.0, 7200.0)).userData?.playbackPositionTicks,
        )
        val plain = movie()
        assertTrue("unchanged items keep their identity", DetailLogic.withResume(plain, null) === plain)
    }

    // Ends at

    @Test fun endsAtCountsFromTheResumePoint() {
        val film = movie().copy(runTimeTicks = 7200L * 10_000_000)
        val now = Instant.EPOCH
        assertEquals(now.plusSeconds(7200), DetailLogic.endsAt(film, null, now))
        assertEquals(now.plusSeconds(6000), DetailLogic.endsAt(film, resume(1200.0, 7200.0), now))
        assertEquals(
            "a position Play ignores doesn't count",
            now.plusSeconds(7200), DetailLogic.endsAt(film, resume(7000.0, 7200.0), now),
        )
        assertNull(DetailLogic.endsAt(series.copy(runTimeTicks = 1), null, now))
        assertNull(DetailLogic.endsAt(movie(), null, now))
    }

    // Facts

    @Test fun scores() {
        assertNull(DetailLogic.communityScore(movie()))
        assertNull(DetailLogic.criticScore(movie()))
        val rated = movie().copy(communityRating = 7.43, criticRating = 86.6)
        assertEquals("7.4", DetailLogic.communityScore(rated))
        assertEquals("87%", DetailLogic.criticScore(rated))
        assertNull(DetailLogic.communityScore(movie().copy(communityRating = 0.0)))
    }

    @Test fun everyKindOfTitleSaysItsFirstThreeGenres() {
        val genres = listOf("Comedy", "Family", "Music", "War")
        for (type in listOf(JellyfinItemType.MOVIE, JellyfinItemType.SERIES, JellyfinItemType.BOX_SET)) {
            val item = MediaItem(id = "x", name = "x", type = type, genres = genres)
            assertEquals("Comedy, Family, Music", DetailLogic.factParts(item, 0, 0).last())
            assertEquals(
                DetailLogic.metaParts(item, 0, 0),
                DetailLogic.factParts(item.copy(genres = null), 0, 0),
            )
        }
    }

    @Test fun factLine() {
        val film = movie().copy(productionYear = 1992, runTimeTicks = 90L * 60 * 10_000_000)
        assertEquals(listOf("1992", "1 hr 30 min"), DetailLogic.metaParts(film, 0, 0))
        assertEquals(listOf("Season 2 · Episode 5", "22 min"), DetailLogic.metaParts(episode("e", 2, 5), 0, 0))
        assertEquals("Specials · Episode 1", DetailLogic.metaParts(episode("e", 0, 1), 0, 0).first())
        assertEquals(listOf("1 episode"), DetailLogic.metaParts(series, 1, 0))
        assertEquals("only what this profile can open", listOf("3 titles"), DetailLogic.metaParts(boxSet.copy(childCount = 9), 0, 3))
        assertEquals("2 hr", DetailLogic.runtimeLabel(120))
    }

    // Series page

    @Test fun railOpensOnTheTargetWhenItIsInTheSeasonShown() {
        val shown = (1..10).map { episode("e$it", season = 2, index = it) }
        assertEquals("e6", DetailLogic.railAnchor(shown, shown[5])?.id)
        assertEquals("e1", DetailLogic.railAnchor(shown, episode("x", 3, 1))?.id)
        assertNull(DetailLogic.railAnchor(emptyList(), shown[5]))
    }

    /** A real library's SpongeBob: E38 (played in August) beats E2 (May). */
    @Test fun seriesTargetIsTheLatestInProgressEpisode() {
        val list = listOf(episode("e2", 1, 2), episode("e38", 1, 38), episode("e40", 1, 40))
        val states = mapOf(
            "e2" to ResumeState(156.0, 215.0, updatedAtEpochMillis = 1_000_000),
            "e38" to ResumeState(572.0, 664.0, updatedAtEpochMillis = 9_000_000),
        )
        val target = DetailPlayTargets.seriesTarget(list, states::get)
        assertEquals("e38", target?.id)
        assertEquals("the label names what the target would start", "Resume S1 E38", DetailLogic.playLabel(series, target, states::get))
        assertEquals("no progress: first unplayed", "e2", DetailPlayTargets.seriesTarget(list) { null }?.id)
    }

    @Test fun episodeCardLeadsWithTheEpisode() {
        assertEquals("6. Stumpfest", DetailLogic.episodeCardTitle(episode("e", 1, 6)))
        assertEquals("Stumpfest", DetailLogic.episodeCardTitle(episode("e", 1, null)))
    }

    // Details panel

    @Test fun detailsOnlyWhenItSaysMore() {
        val long = movie().copy(overview = "x".repeat(DetailLogic.LONG_OVERVIEW + 1))
        val tagged = movie().copy(overview = "short", tags = listOf("genie"))
        assertTrue(DetailLogic.wantsDetails(long, isGrownUp = false, mediaChips = emptyList()))
        assertTrue(DetailLogic.wantsDetails(tagged, isGrownUp = true, mediaChips = emptyList()))
        assertTrue(DetailLogic.wantsDetails(movie(), isGrownUp = true, mediaChips = listOf("1080p")))
        // Keywords and file facts are grown-up information.
        assertFalse(DetailLogic.wantsDetails(tagged, isGrownUp = false, mediaChips = listOf("1080p")))
        assertFalse(DetailLogic.wantsDetails(movie(), isGrownUp = true, mediaChips = emptyList()))
    }
}
