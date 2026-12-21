package app.finlet.android.ui.home

import app.finlet.android.HomeRow
import app.finlet.android.HomeRowKind
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.parental.KidRating
import app.finlet.core.parental.ParentalRating
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `FinletTVHomeFeaturedTests`. */
class HomeFeaturedTest {
    private fun movie(
        id: String,
        rating: String? = "TV-Y",
        backdrop: Boolean = true,
        played: Boolean = false,
        position: Long = 0,
    ) = MediaItem(
        id = id,
        name = "Movie $id",
        type = JellyfinItemType.MOVIE,
        officialRating = rating,
        backdropImageTags = if (backdrop) listOf("bd-$id") else null,
        userData = if (played || position > 0) UserItemData(playbackPositionTicks = position, played = played) else null,
    )

    private val kidVisible: (List<MediaItem>) -> List<MediaItem> = { items ->
        items.filterNot { ParentalRating.isBlocked(it, null, KidRating.TV_Y) }
    }

    private fun recent(vararg items: MediaItem) = HomeRow("Recent", items.toList(), HomeRowKind.RECENTLY_ADDED)

    private fun ids(
        rows: List<HomeRow>,
        seed: String = "s",
        visible: (List<MediaItem>) -> List<MediaItem> = { it },
    ) = HomeFeatured.titles(rows, visible, { HomeFeatured.isUnstarted(it, null) }, seed).map { it.id }

    @Test fun neverFeaturesContinueWatchingOrNextUp() {
        val rows = listOf(
            HomeRow("Keep", listOf(movie("kw")), HomeRowKind.KEEP_WATCHING),
            HomeRow("Next", listOf(movie("nu")), HomeRowKind.NEXT_UP),
            recent(movie("r1"), movie("r2")),
        )
        assertEquals(setOf("r1", "r2"), ids(rows).toSet())
    }

    @Test fun kidFilterRunsFirst() {
        val rows = listOf(
            recent(movie("r", "R"), movie("y")),
            HomeRow("Movies", listOf(movie("pg13", "PG-13")), HomeRowKind.LIBRARY),
        )
        assertEquals(listOf("y"), ids(rows, visible = kidVisible))
    }

    @Test fun kidFallbackNeverUsesABlockedTitle() {
        val rows = listOf(recent(movie("r", "R", played = true), movie("y", played = true)))
        assertEquals(listOf("y"), ids(rows, visible = kidVisible))
    }

    @Test fun fallbackPrefersContinueWatching() {
        val rows = listOf(
            recent(movie("seen", played = true)),
            HomeRow("Keep", listOf(movie("kw", position = 5)), HomeRowKind.KEEP_WATCHING),
        )
        assertEquals(listOf("kw"), ids(rows))
        assertEquals(emptyList<String>(), ids(emptyList()))
    }

    @Test fun skipsWatchedStartedAndArtlessTitles() {
        val rows = listOf(
            recent(
                movie("watched", played = true),
                movie("started", position = 5_000_000_000),
                movie("noart", backdrop = false),
                movie("ok"),
            ),
        )
        assertEquals(listOf("ok"), ids(rows))
    }

    @Test fun unstartedAsksThisTvToo() {
        assertTrue(HomeFeatured.isUnstarted(movie("m"), null))
        assertFalse(HomeFeatured.isUnstarted(movie("m"), 0.2))
        assertFalse(HomeFeatured.isUnstarted(movie("m").copy(userData = UserItemData(playedPercentage = 40.0)), null))
    }

    @Test fun episodesUseTheirSeriesBackdropButAreNotFeatured() {
        val episode = MediaItem(
            id = "e1", name = "Muddy Puddles", type = JellyfinItemType.EPISODE,
            parentBackdropItemId = "series", parentBackdropImageTags = listOf("bd"),
        )
        assertNotNull(episode.backdropImageSource)
        assertFalse(HomeFeatured.isCandidate(episode))
    }

    @Test fun stablePerSeedAndDifferentAcrossDays() {
        val rows = listOf(recent(*Array(20) { movie("m$it") }))
        val monday = ids(rows, "p|2026-11-08")
        assertEquals(monday, ids(rows, "p|2026-11-08"))
        assertNotEquals(monday, ids(rows, "p|2026-11-09"))
        assertEquals(HomeFeatured.MAX_COUNT, monday.size)
    }

    @Test fun leadComesFromRecentlyAddedAndIsNotCardOne() {
        val rows = listOf(
            recent(*Array(6) { movie("r$it") }),
            HomeRow("Movies", List(6) { movie("l$it") }, HomeRowKind.LIBRARY),
        )
        for (day in 1..30) {
            val titles = ids(rows, "p|2026-11-$day")
            assertTrue("day $day", titles.first().startsWith("r"))
            assertNotEquals("day $day", "r0", titles.first())
            assertEquals(titles.size, titles.toSet().size)
            assertTrue("one row must not fill it (day $day)", titles.any { it.startsWith("l") })
        }
    }

    @Test fun daySeedIsPerProfileAndDay() {
        val date = LocalDate.of(2026, 10, 5)
        assertEquals("nina|2026-10-05", HomeFeatured.daySeed("nina", date))
        assertNotEquals(HomeFeatured.daySeed("nina", date), HomeFeatured.daySeed("ivy", date))
    }

    @Test fun hashIsFnv1a() {
        // The published 64-bit test vectors, so the order matches the Apple TV's.
        assertEquals(0xcbf29ce484222325uL, HomeFeatured.fnv1a(""))
        assertEquals(0xaf63dc4c8601ec8cuL, HomeFeatured.fnv1a("a"))
        assertEquals(0x85944171f73967e8uL, HomeFeatured.fnv1a("foobar"))
    }

    @Test fun rotationWraps() {
        assertEquals(1, HomeFeatured.next(0, 3))
        assertEquals(0, HomeFeatured.next(2, 3))
        assertEquals(0, HomeFeatured.next(0, 0))
    }
}
