package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

class GenreTilesTest {
    private fun title(id: String, vararg genres: String, type: JellyfinItemType = JellyfinItemType.MOVIE) =
        MediaItem(id = id, name = id, type = type, genres = genres.toList())

    private fun ids(genres: List<String>, home: List<MediaItem>, samples: Map<String, MediaItem> = emptyMap()) =
        GenreTiles.representatives(genres, home, samples).mapValues { it.value.id }

    @Test
    fun aGenreWithNoKnownTitleIsLeftOut() {
        assertEquals(mapOf("Family" to "a"), ids(listOf("Family", "Horror"), listOf(title("a", "Family"))))
    }

    @Test
    fun homeComesBeforeASample() {
        val samples = mapOf("Family" to title("s", "Family"), "Music" to title("m", "Music"))
        assertEquals(
            mapOf("Family" to "a", "Music" to "m"),
            ids(listOf("Family", "Music"), listOf(title("a", "Family")), samples),
        )
    }

    @Test
    fun oneFilmDoesNotFrontEveryGenreItIsIn() {
        val home = listOf(title("frozen", "Animation", "Family", "Musical"), title("bluey", "Animation", "Family"))
        assertEquals(
            mapOf("Animation" to "frozen", "Family" to "bluey", "Musical" to "frozen"),
            ids(listOf("Animation", "Family", "Musical"), home),
        )
    }

    @Test
    fun episodesDoNotStandForAGenre() {
        assertEquals(
            emptyMap<String, String>(),
            ids(listOf("Family"), listOf(title("e", "Family", type = JellyfinItemType.EPISODE))),
        )
    }
}
