package app.finlet.android.ui.home

import app.finlet.core.connection.AddressType
import app.finlet.core.connection.ServerAddress
import app.finlet.core.connection.ServerRecord
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import java.time.Instant
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `FinletTVHomeCopyTests`. */
class HomeCopyTest {
    private fun minutes(count: Int) = count * 60L * 10_000_000L

    private fun movie(minutes: Int? = null, name: String = "Cars") = MediaItem(
        id = "m", name = name, type = JellyfinItemType.MOVIE, officialRating = "PG", productionYear = 2006,
        runTimeTicks = minutes?.let(::minutes),
    )

    private fun episode(
        series: String? = "Peppa Pig",
        season: Int? = 1,
        number: Int? = 6,
        name: String = "Muddy Puddles",
        minutes: Int? = null,
    ) = MediaItem(
        id = "e", name = name, type = JellyfinItemType.EPISODE, seriesName = series, seriesId = series?.let { "s" },
        parentIndexNumber = season, indexNumber = number, officialRating = "TV-Y", runTimeTicks = minutes?.let(::minutes),
    )

    private val now = Instant.parse("2026-11-08T20:00:00Z")
    private fun meta(item: MediaItem) = HeroCopy.metaLine(item, now) { it.toString() }

    @Test fun movieMetaLineHasYearRatingRuntimeAndEndsAt() {
        assertEquals("2006 · PG · 1 hr 30 min · Ends at 2026-11-08T21:30:00Z", meta(movie(90)))
    }

    @Test fun seriesMetaLineHasSeasonsAndNoEndsAt() {
        val show = MediaItem(
            id = "s", name = "Bluey", type = JellyfinItemType.SERIES, productionYear = 2018,
            officialRating = "TV-Y", childCount = 3, runTimeTicks = minutes(7),
        )
        assertEquals("2018 · TV-Y · 3 Seasons", meta(show))
        assertEquals("2018 · TV-Y · 1 Season", meta(show.copy(childCount = 1)))
        assertEquals("2018", meta(show.copy(childCount = 0, officialRating = " ")))
    }

    @Test fun episodeMetaLineLeadsWithTheCode() {
        assertTrue(meta(episode(minutes = 5)).startsWith("S1 · E6 · TV-Y · 5 min"))
    }

    @Test fun runtimeText() {
        assertEquals("48 min", HeroCopy.runtimeText(movie(48)))
        assertEquals("2 hr", HeroCopy.runtimeText(movie(120)))
        assertNull(HeroCopy.runtimeText(movie()))
    }

    @Test fun blurbPrefersTaglineThenFirstSentence() {
        val item = movie().copy(overview = "A mammoth, a sloth and a tiger walk into a thaw. Then more happens.")
        assertEquals("A mammoth, a sloth and a tiger walk into a thaw.", HeroCopy.blurb(item))
        assertEquals("Kiss your nuts goodbye.", HeroCopy.blurb(item.copy(taglines = listOf("  ", "Kiss your nuts goodbye."))))
        assertEquals("Mr. Fox steals again", HeroCopy.blurb(movie().copy(overview = "Mr. Fox steals again")))
        assertNull(HeroCopy.blurb(movie().copy(overview = " ")))
    }

    @Test fun episodeDisplayTitleIsTheShow() {
        assertEquals("Peppa Pig", HeroCopy.displayTitle(episode()))
        assertEquals("Cars", HeroCopy.displayTitle(movie()))
    }

    @Test fun episodeCardNamesTheShowThenCodeAndTitle() {
        val caption = ShelfCaption.of(episode(), null)
        assertEquals("Peppa Pig", caption.title)
        assertEquals("S1 · E6 · Muddy Puddles", caption.subText)
        assertEquals("Peppa Pig, Season 1, Episode 6, Muddy Puddles", caption.accessibilityLabel)
    }

    @Test fun episodeWithoutASeriesNameKeepsItsOwnName() {
        val caption = ShelfCaption.of(episode(series = null, season = null, number = 3, name = "Pilot"), null)
        assertEquals("Pilot", caption.title)
        assertEquals("E3", caption.subText)
        assertEquals("Episode 3, Pilot", caption.accessibilityLabel)
    }

    @Test fun timeLeftReplacesRuntimeWhilePartway() {
        assertEquals("1 hr 40 min", ShelfCaption.subtitle(movie(100), null))
        assertEquals("1 hr 15 min left", ShelfCaption.subtitle(movie(100), 0.25))
        assertEquals("10 min left", ShelfCaption.subtitle(movie(100), 0.9))
        assertNull(ShelfCaption.timeLeft(movie(100), 0.995))
        assertNull(ShelfCaption.subtitle(movie(), null))
        assertEquals("S1 · E6 · Muddy Puddles · 12 min left", ShelfCaption.subtitle(episode(minutes = 24), 0.5))
    }

    @Test fun unreachableCopyNamesTheServerAndAddress() {
        assertEquals("Can't reach media-server", UnreachableCopy.title("media-server"))
        assertEquals("Can't reach your server", UnreachableCopy.title(" "))
        assertEquals("Can't reach your server. Showing what was here last.", UnreachableCopy.banner(null))
        fun server(url: String) =
            ServerRecord("s", "media-server", listOf(ServerAddress("a", "LAN", url.toHttpUrl(), AddressType.LAN)), "a")
        assertEquals("media-server.local:8096", UnreachableCopy.address(server("http://media-server.local:8096")))
        assertEquals("jf.example.com", UnreachableCopy.address(server("https://jf.example.com")))
        assertNull(UnreachableCopy.address(null))
        assertEquals(
            "Finlet couldn't connect to media-server.local:8096. Make sure the server is on and this TV is on the same network.",
            UnreachableCopy.hint("media-server.local:8096"),
        )
        assertTrue(UnreachableCopy.hint(null).startsWith("Make sure"))
        assertTrue(UnreachableCopy.hint(null, hasSaved = true).endsWith("Saved titles still play."))
        assertEquals(
            "Can't reach media-server. Showing what was here last. Saved titles still play.",
            UnreachableCopy.banner("media-server", hasSaved = true),
        )
        assertEquals("Watch my saved shows", UnreachableCopy.watchSaved(kid = true))
        assertEquals("Watch saved", UnreachableCopy.watchSaved(kid = false))
    }
}
