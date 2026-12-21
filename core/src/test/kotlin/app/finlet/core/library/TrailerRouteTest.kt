package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.RemoteTrailer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** The trailer half of FinletTVDetailLogicTests. */
class TrailerRouteTest {
    private val youTube = listOf(RemoteTrailer(url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"))

    @Test fun idsFromEveryLinkShape() {
        val cases = mapOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ" to "dQw4w9WgXcQ",
            "http://youtube.com/watch?feature=x&v=abc-_123" to "abc-_123",
            "https://youtu.be/dQw4w9WgXcQ" to "dQw4w9WgXcQ",
            "https://m.youtube.com/shorts/ABCDEF" to "ABCDEF",
            "https://www.youtube.com/embed/xyz" to "xyz",
        )
        for ((link, id) in cases) assertEquals(link, id, YouTubeLinks.videoId(link))
    }

    @Test fun anythingElseIsRefusedNotEscaped() {
        for (link in listOf(
            "https://vimeo.com/123",
            "https://www.youtube.com/watch?v=a%2Fb",
            "https://www.youtube.com/watch?v=",
            "https://www.youtube.com/watch",
            "https://www.youtube.com/channel/abc",
            "https://notyoutube.com/watch?v=abc",
            "intent://www.youtube.com/watch?v=abc",
            "https://youtu.be/" + "a".repeat(65),
            "not a url",
        )) {
            assertNull(link, YouTubeLinks.videoId(link))
        }
        assertFalse(YouTubeLinks.isPlausibleId("abc&t=1"))
        assertFalse(YouTubeLinks.isPlausibleId("é"))
    }

    @Test fun grownUpGetsTheHandOffWhenTheAppIsInstalled() {
        assertEquals(
            TrailerRoute.YouTube("dQw4w9WgXcQ"),
            TrailerRoute.resolve(emptyList(), youTube, isGrownUp = true) { true },
        )
    }

    @Test fun noButtonWhenTheAppIsNotInstalled() {
        assertNull(TrailerRoute.resolve(emptyList(), youTube, isGrownUp = true) { false })
        assertNull(TrailerRoute.resolve(emptyList(), null, isGrownUp = true) { true })
    }

    /** It leaves the app for a service the kid filter can't reach. */
    @Test fun aKidNeverGetsYouTubeAndNeverProbesForIt() {
        var asked = false
        assertNull(TrailerRoute.resolve(emptyList(), youTube, isGrownUp = false) { asked = true; true })
        assertFalse(asked)
    }

    @Test fun aLocalTrailerWinsAndKidsMayHaveIt() {
        val local = MediaItem(id = "t", name = "Trailer", type = JellyfinItemType.VIDEO)
        for (grownUp in listOf(true, false)) {
            assertEquals(
                TrailerRoute.Local(local),
                TrailerRoute.resolve(listOf(local), youTube, grownUp) { true },
            )
        }
    }
}
