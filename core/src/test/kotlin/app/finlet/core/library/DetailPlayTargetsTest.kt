package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.UserItemData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetailPlayTargetsTest {
    @Test
    fun seriesTargetPrefersResumedEpisode() {
        val episodes = listOf(
            episode("e3", index = 3),
            episode("e1", index = 1, played = true),
            episode("e2", index = 2),
        )
        val target = DetailPlayTargets.seriesPlayTarget(episodes) { id ->
            if (id == "e3") 0.4 else null
        }
        assertEquals("e3", target?.id)
    }

    @Test
    fun seriesTargetIgnoresCreditsParkedResume() {
        val episodes = listOf(
            episode("e1", index = 1, played = true),
            episode("e2", index = 2),
            episode("e3", index = 3),
        )
        val parked = DetailPlayTargets.seriesPlayTarget(episodes) { id ->
            if (id == "e2") 0.95 else null
        }
        assertEquals("e2", parked?.id)

        val realResume = DetailPlayTargets.seriesPlayTarget(episodes) { id ->
            when (id) {
                "e2" -> 0.95
                "e3" -> 0.4
                else -> null
            }
        }
        assertEquals("e3", realResume?.id)
    }

    @Test
    fun seriesTargetFallsBackToFirstUnplayedThenFirst() {
        val episodes = listOf(
            episode("e2", index = 2),
            episode("e1", index = 1, played = true),
            episode("e3", index = 3),
        )
        assertEquals(
            "e2",
            DetailPlayTargets.seriesPlayTarget(episodes) { null }?.id,
        )

        val allPlayed = listOf(
            episode("e2", index = 2, played = true),
            episode("e1", index = 1, played = true),
        )
        assertEquals(
            "e1",
            DetailPlayTargets.seriesPlayTarget(allPlayed) { null }?.id,
        )
        assertNull(DetailPlayTargets.seriesPlayTarget(emptyList()) { null })
    }

    @Test
    fun collectionTargetPicksFirstUnwatchedElseFirst() {
        val watched = movie("m1", played = true)
        val unwatched = movie("m2", played = false)
        assertEquals(
            "m2",
            DetailPlayTargets.collectionPlayTarget(listOf(watched, unwatched))?.id,
        )
        val watched2 = movie("m2", played = true)
        assertEquals(
            "m1",
            DetailPlayTargets.collectionPlayTarget(listOf(watched, watched2))?.id,
        )
        assertNull(DetailPlayTargets.collectionPlayTarget(emptyList()))
    }

    private fun episode(id: String, index: Int, played: Boolean = false): MediaItem =
        MediaItem(
            id = id,
            name = "Ep $index",
            type = JellyfinItemType.EPISODE,
            userData = UserItemData(played = played),
            seriesId = "s1",
            indexNumber = index,
        )

    private fun movie(id: String, played: Boolean): MediaItem =
        MediaItem(
            id = id,
            name = id,
            type = JellyfinItemType.MOVIE,
            userData = UserItemData(played = played),
        )

    private fun at(position: Double, of: Double, time: String) = app.finlet.core.playback.ResumeState.of(
        position, of, java.time.Instant.parse(time),
    )

    private fun numbered(id: String, season: Int?, index: Int?, played: Boolean = false) = MediaItem(
        id = id,
        name = id,
        type = JellyfinItemType.EPISODE,
        parentIndexNumber = season,
        indexNumber = index,
        userData = UserItemData(played = played),
    )

    /** A real library's SpongeBob: E38 (played in August) beats E2 (May). */
    @Test
    fun seriesTargetIsTheLatestInProgressEpisode() {
        val list = listOf(
            numbered("e1", 1, 1, played = true), numbered("e2", 1, 2), numbered("e38", 1, 38),
        )
        val states = mapOf(
            "e2" to at(300.0, 600.0, "2026-05-01T00:00:00Z"),
            "e38" to at(200.0, 600.0, "2026-08-01T00:00:00Z"),
        )
        assertEquals("e38", DetailPlayTargets.seriesTarget(list) { states[it] }?.id)
        assertEquals("no progress: first unplayed", "e2", DetailPlayTargets.seriesTarget(list) { null }?.id)
        // Parked in the credits or barely started doesn't count as in progress.
        val parked = mapOf(
            "e38" to at(590.0, 600.0, "2026-08-01T00:00:00Z"),
            "e1" to at(1.0, 600.0, "2026-08-02T00:00:00Z"),
        )
        assertEquals("e2", DetailPlayTargets.seriesTarget(list) { parked[it] }?.id)
    }

    /** A real library's Bubble Guppies: next up is S2 E4, not S5 E2. */
    @Test
    fun seriesTargetOrdersBySeasonThenEpisodeWithSpecialsLast() {
        val list = listOf(
            numbered("sp1", 0, 1),
            numbered("s5e2", 5, 2),
            numbered("s2e3", 2, 3, played = true),
            numbered("s2e4", 2, 4),
        )
        assertEquals("s2e4", DetailPlayTargets.seriesPlayTarget(list) { null }?.id)
        assertEquals("sp1", DetailPlayTargets.seriesPlayTarget(listOf(list[0], list[2])) { null }?.id)
    }

    @Test
    fun nextEpisodeIsTheFirstEligibleOneAfterTheCurrent() {
        val list = listOf(
            numbered("s2e1", 2, 1), numbered("s1e3", 1, 3), numbered("s1e2", 1, 2),
            numbered("s1e1", 1, 1), numbered("none", 1, null),
        )
        val current = numbered("s1e1", 1, 1)
        assertEquals("s1e2", DetailPlayTargets.nextEpisode(current, list) { true }?.id)
        assertEquals("a blocked one is skipped", "s1e3", DetailPlayTargets.nextEpisode(current, list) { it.id != "s1e2" }?.id)
        assertEquals("s2e1", DetailPlayTargets.nextEpisode(numbered("s1e3", 1, 3), list) { true }?.id)
        assertNull(DetailPlayTargets.nextEpisode(numbered("s2e1", 2, 1), list) { true })
        assertNull(DetailPlayTargets.nextEpisode(numbered("none", 1, null), list) { true })
    }
}
