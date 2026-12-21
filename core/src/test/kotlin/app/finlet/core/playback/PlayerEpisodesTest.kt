package app.finlet.core.playback

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinJson
import app.finlet.core.jellyfin.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the Episodes tab half of `FinletTVPlayerBehaviourTests` and `AppStore.nextEpisode`. */
class PlayerEpisodesTest {

    private fun episode(id: String, season: Int?, number: Int?, location: String? = "FileSystem") = MediaItem(
        id = id,
        name = id,
        type = JellyfinItemType.EPISODE,
        parentIndexNumber = season,
        indexNumber = number,
        locationType = location,
    )

    private val series = listOf(
        episode("s2e1", 2, 1),
        episode("sp1", 0, 1),
        episode("s1e2", 1, 2),
        episode("s1e1", 1, 1),
        episode("unnumbered", 1, null),
        MediaItem(id = "movie", name = "movie", type = JellyfinItemType.MOVIE),
    )

    @Test fun ordersBySeasonThenNumberWithSpecialsLast() {
        assertEquals(listOf("s1e1", "s1e2", "s2e1", "sp1"), PlayerEpisodes.ordered(series).map { it.id })
    }

    @Test fun cardLine() {
        assertEquals("S2 · E5", PlayerEpisodes.cardLine(episode("a", 2, 5)))
        assertEquals("Specials · E1", PlayerEpisodes.cardLine(episode("b", 0, 1)))
        assertEquals("E3", PlayerEpisodes.cardLine(episode("c", null, 3)))
    }

    @Test fun nextCrossesSeasonsAndNeverLandsOnSpecials() {
        assertEquals(listOf("s1e2", "s2e1"), PlayerEpisodes.following(episode("s1e1", 1, 1), series).map { it.id })
        assertEquals(emptyList<String>(), PlayerEpisodes.following(episode("s2e1", 2, 1), series).map { it.id })
    }

    @Test fun virtualEpisodesAreSkipped() {
        val list = listOf(
            episode("s1e1", 1, 1),
            episode("s1e2", 1, 2, location = "Virtual"),
            episode("s1e3", 1, 3),
        )
        assertEquals(listOf("s1e3"), PlayerEpisodes.following(list[0], list).map { it.id })
        assertEquals(listOf("s1e1", "s1e3"), PlayerEpisodes.ordered(list).map { it.id })
    }

    @Test fun anUnnumberedCurrentEpisodeHasNoNext() {
        assertTrue(PlayerEpisodes.following(episode("x", 1, null), series).isEmpty())
    }

    @Test fun locationTypeDecodes() {
        val virtual = JellyfinJson.decodeFromString(
            MediaItem.serializer(), """{"Id":"a","Name":"A","Type":"Episode","LocationType":"Virtual"}""",
        )
        assertTrue(virtual.isVirtual)
        assertFalse(
            JellyfinJson.decodeFromString(
                MediaItem.serializer(), """{"Id":"a","Name":"A","Type":"Episode"}""",
            ).isVirtual,
        )
    }
}
