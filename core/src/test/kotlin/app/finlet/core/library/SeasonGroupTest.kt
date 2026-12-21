package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeasonGroupTest {
    @Test
    fun groupSplitsBySeasonAndSortsAscending() {
        val episodes = listOf(
            episode("b1", season = 2, index = 1),
            episode("b2", season = 2, index = 2),
            episode("a1", season = 1, index = 1),
            episode("a2", season = 1, index = 2),
        )
        val groups = SeasonGroup.group(episodes)
        assertEquals(2, groups.size)
        assertEquals(1, groups[0].season)
        assertEquals(listOf("a1", "a2"), groups[0].episodes.map { it.id })
        assertEquals(2, groups[1].season)
        assertEquals(listOf("b1", "b2"), groups[1].episodes.map { it.id })
        assertEquals("Season 1", groups[0].label)
    }

    @Test
    fun groupPreservesServerOrderWithinASeason() {
        val episodes = listOf(
            episode("e3", season = 1, index = 3),
            episode("e1", season = 1, index = 1),
            episode("e2", season = 1, index = 2),
        )
        assertEquals(
            listOf("e3", "e1", "e2"),
            SeasonGroup.group(episodes).first().episodes.map { it.id },
        )
    }

    @Test
    fun specialsAndUnknownSortAfterNumberedSeasons() {
        val episodes = listOf(
            episode("special", season = 0),
            episode("stray", season = null),
            episode("s2", season = 2),
            episode("s1", season = 1),
        )
        val groups = SeasonGroup.group(episodes)
        assertEquals(listOf(1, 2, 0, null), groups.map { it.season })
        assertEquals("Specials", groups[2].label)
        assertEquals("Other", groups[3].label)
    }

    @Test
    fun flatLibraryWithNoSeasonDataYieldsOneNilGroup() {
        val episodes = listOf(episode("e1", season = null), episode("e2", season = null))
        val groups = SeasonGroup.group(episodes)
        assertEquals(1, groups.size)
        assertNull(groups[0].season)
        assertEquals("Other", groups[0].label)
    }

    @Test
    fun selectedFallsBackToFirstGroup() {
        val groups = SeasonGroup.group(
            listOf(episode("e1", season = 1), episode("e2", season = 2)),
        )
        assertEquals(1, SeasonGroup.selected(groups, id = null)?.season)
        assertEquals(1, SeasonGroup.selected(groups, id = "s9")?.season)
        assertEquals(2, SeasonGroup.selected(groups, id = "s2")?.season)
        assertNull(SeasonGroup.selected(emptyList(), id = null))
    }

    @Test
    fun seasonGroupIdsAreStable() {
        assertEquals("s3", SeasonGroup(season = 3, episodes = emptyList()).id)
        assertEquals("none", SeasonGroup(season = null, episodes = emptyList()).id)
        assertTrue(SeasonGroup.group(emptyList()).isEmpty())
    }

    private fun episode(id: String, season: Int?, index: Int = 1): MediaItem =
        MediaItem(
            id = id,
            name = id,
            type = JellyfinItemType.EPISODE,
            parentIndexNumber = season,
            indexNumber = index,
        )
}
