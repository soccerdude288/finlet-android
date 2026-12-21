package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.UserItemData
import app.finlet.core.parental.KidRating
import app.finlet.core.playback.ResumeState
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TopShelfSnapshotTest {

    @Test fun widgetItemsUseFirstNonEmptySectionCapped() {
        val snap = TopShelfSnapshot(
            sections = listOf(
                section("Keep Watching", "a", "b", "c", "d"),
                section("Recently Added", "z"),
            ),
            updatedAt = Instant.EPOCH,
        )
        assertEquals(listOf("a", "b", "c"), snap.widgetItems(3).map { it.id })
        assertEquals(listOf("a"), snap.widgetItems(1).map { it.id })
        assertEquals(emptyList<String>(), snap.widgetItems(0).map { it.id })
    }

    @Test fun widgetItemsSkipEmptySections() {
        val snap = TopShelfSnapshot(
            sections = listOf(
                TopShelfSnapshot.Section("Keep Watching", emptyList()),
                section("Recently Added", "z"),
            ),
            updatedAt = Instant.EPOCH,
        )
        assertEquals(listOf("z"), snap.widgetItems(3).map { it.id })
        assertEquals(emptyList<String>(), TopShelfSnapshot(emptyList(), Instant.EPOCH).widgetItems(3).map { it.id })
    }

    @Test fun filterItemsForGrownUpClampsToStrictestKidCap() {
        val users = listOf(
            kid("k1"),
            kid("k2"),
            grownUp("dad"),
        )
        val ratings = mapOf("k1" to KidRating.TV_Y) // k2 defaults PG → strictest TV-Y
        val items = listOf(
            movie("m1", "TV-Y"),
            movie("m2", "PG"),
            movie("m3", "PG-13"),
            movie("m4", null),
        )
        val filtered = TopShelfSnapshot.filterItems(
            items = items,
            profile = grownUp("dad"),
            visibleForProfile = items,
            users = users,
            kidRatings = ratings,
        )
        assertEquals("m4 is unrated: never on the shared shelf", listOf("m1"), filtered.map { it.id })
    }

    @Test fun filterItemsForActiveKidUsesOwnVisibility() {
        val users = listOf(kid("k2"), grownUp("dad"))
        val items = listOf(
            movie("m1", "TV-Y"),
            movie("m2", "PG"),
            movie("m3", "PG-13"),
        )
        // Kid's visible set already capped to PG (activeRatingCap).
        val visible = items.filter {
            !app.finlet.core.parental.ParentalRating.isBlocked(it.officialRating, KidRating.PG)
        }
        val filtered = TopShelfSnapshot.filterItems(
            items = items,
            profile = kid("k2"),
            visibleForProfile = visible,
            users = users,
            kidRatings = emptyMap(),
        )
        assertEquals(listOf("m1", "m2"), filtered.map { it.id })
    }

    @Test fun filterItemsClampsToPgWhenKidRosterUnknown() {
        val items = listOf(
            movie("m1", "PG"),
            movie("m2", "PG-13"),
            movie("m3", "R"),
        )
        val filtered = TopShelfSnapshot.filterItems(
            items = items,
            profile = grownUp("dad"),
            visibleForProfile = items,
            users = emptyList(),
            kidRatings = emptyMap(),
        )
        assertEquals(listOf("m1"), filtered.map { it.id })
    }

    @Test fun grownUpShelfNeverShowsUnratedLiveTvOrAnUnjudgedBoxSet() {
        fun of(id: String, type: JellyfinItemType, rating: String?) =
            MediaItem(id = id, name = id, type = type, officialRating = rating)
        val items = listOf(
            movie("unrated", null),
            of("rec", JellyfinItemType.RECORDING, "TV-G"),
            of("set", JellyfinItemType.BOX_SET, null),
            of("ep", JellyfinItemType.EPISODE, null),
            movie("ok", "G"),
        )
        fun shelf(isBlocked: ((MediaItem, KidRating) -> Boolean)?): List<String> {
            val users = listOf(kid("k1"), grownUp("dad"))
            val ratings = emptyMap<String, KidRating>()
            return if (isBlocked == null) {
                TopShelfSnapshot.filterItems(items, grownUp("dad"), items, users, ratings)
            } else {
                TopShelfSnapshot.filterItems(items, grownUp("dad"), items, users, ratings, isBlocked)
            }.map { it.id }
        }
        assertEquals(listOf("ok"), shelf(null))
        // The app's gate knows the episode's series.
        assertEquals(
            listOf("ep", "ok"),
            shelf { item, cap -> app.finlet.core.parental.ParentalRating.isBlocked(item, "TV-Y", cap) },
        )
    }

    @Test fun strictestKidCapDefaultsMissingEntriesToPg() {
        val users = listOf(kid("k1"), kid("k2"))
        assertEquals(
            KidRating.TV_Y,
            TopShelfSnapshot.strictestKidRatingCap(users, mapOf("k1" to KidRating.TV_Y)),
        )
        assertNull(TopShelfSnapshot.strictestKidRatingCap(listOf(grownUp("dad")), emptyMap()))
        assertEquals(KidRating.PG, TopShelfSnapshot.FALLBACK_CAP)
    }

    @Test fun writeGateSkipsUnchangedSectionsIgnoresUpdatedAt() {
        val gate = TopShelfWriteGate()
        val sections = listOf(section("Keep Watching", "m1"))
        assertTrue(gate.shouldWrite(sections))
        assertFalse(gate.shouldWrite(sections))
        assertTrue(gate.shouldWrite(listOf(section("Keep Watching", "m2"))))
        gate.clear()
        assertTrue(gate.shouldWrite(sections))
    }

    @Test fun itemCarriesDistinctDisplayAndPlayUrls() {
        val item = TopShelfSnapshot.item(movie("m1", "PG"), imageURL = "http://art/m1")
        assertEquals("finlet://item/m1", item.displayURL)
        assertEquals("finlet://play/m1", item.playURL)
        assertEquals("http://art/m1", item.imageURL)
    }

    @Test fun anEpisodeCarriesItsShowItsPlaceAndWhenItWasLastWatched() {
        val media = episode("e1", "s1", position = 600.0)
        val item = TopShelfSnapshot.item(media, resume = ResumeState(300.0, 1_200.0, updatedAtEpochMillis = 42))
        assertEquals(TopShelfSnapshot.ItemKind.EPISODE, item.kind)
        assertEquals("Peppa Pig", item.seriesTitle)
        assertEquals(2, item.seasonNumber)
        assertEquals(5, item.episodeNumber)
        assertEquals(TopShelfSnapshot.PosterShape.WIDE, item.posterShape)
        assertEquals("this device's place, not the listing's", 300_000L, item.positionMillis)
        assertEquals(1_200_000L, item.durationMillis)
        assertEquals(42L, item.lastEngagementMillis)
    }

    @Test fun withoutALocalPlaceTheServersIsUsed() {
        val item = TopShelfSnapshot.item(episode("e1", "s1", position = 600.0, lastPlayed = "2026-11-01T00:00:00Z"))
        assertEquals(600_000L, item.positionMillis)
        assertEquals(Instant.parse("2026-11-01T00:00:00Z").toEpochMilli(), item.lastEngagementMillis)
    }

    @Test fun aMovieIsAMovieWithAPosterAndNoShow() {
        val item = TopShelfSnapshot.item(movie("m1", "PG").copy(seriesName = "stray", indexNumber = 3))
        assertEquals(TopShelfSnapshot.ItemKind.MOVIE, item.kind)
        assertEquals(TopShelfSnapshot.PosterShape.POSTER, item.posterShape)
        assertNull(item.seriesTitle)
        assertNull(item.episodeNumber)
        assertNull(item.positionMillis)
        assertNull(item.lastEngagementMillis)
        val wide = TopShelfSnapshot.item(movie("m2", "PG").copy(primaryImageAspectRatio = 1.78))
        assertEquals(TopShelfSnapshot.PosterShape.WIDE, wide.posterShape)
    }

    @Test fun aPositionNeverPassesTheEnd() {
        val item = TopShelfSnapshot.item(episode("e1", "s1"), resume = ResumeState(5_000.0, 1_200.0))
        assertEquals(1_200_000L, item.positionMillis)
    }

    @Test fun sectionsKeepTheirOrderAndDropTheEmpty() {
        val sections = TopShelfSnapshot.sections(
            keepWatching = listOf(episode("e1", "s1")),
            nextUp = listOf(episode("e1", "s1"), episode("e2", "s1"), episode("n1", "s2")),
            recentlyAdded = (1..20).map { movie("r$it", "G") },
            item = { TopShelfSnapshot.item(it) },
        )
        assertEquals(
            listOf(TopShelfSnapshot.SectionKind.CONTINUE, TopShelfSnapshot.SectionKind.NEXT, TopShelfSnapshot.SectionKind.RECENT),
            sections.map { it.kind },
        )
        assertEquals("one entry per show", listOf("n1"), sections[1].items.map { it.id })
        assertEquals(TopShelfSnapshot.RECENT_LIMIT, sections[2].items.size)
        assertEquals(
            emptyList<TopShelfSnapshot.Section>(),
            TopShelfSnapshot.sections(emptyList(), emptyList(), emptyList()) { TopShelfSnapshot.item(it) },
        )
    }

    private fun episode(id: String, seriesId: String, position: Double? = null, lastPlayed: String? = null) = MediaItem(
        id = id, name = id, type = JellyfinItemType.EPISODE, seriesId = seriesId, seriesName = "Peppa Pig",
        parentIndexNumber = 2, indexNumber = 5, runTimeTicks = JellyfinTicks.ticks(1_200.0),
        userData = UserItemData(
            playbackPositionTicks = position?.let(JellyfinTicks::ticks), lastPlayedDate = lastPlayed,
        ),
    )

    private fun section(title: String, vararg ids: String) =
        TopShelfSnapshot.Section(
            title = title,
            items = ids.map {
                TopShelfSnapshot.Item(
                    id = it,
                    title = it,
                    displayURL = "finlet://item/$it",
                )
            },
        )

    private fun movie(id: String, rating: String?) =
        MediaItem(
            id = id,
            name = id,
            type = JellyfinItemType.MOVIE,
            officialRating = rating,
        )

    private fun kid(id: String) = JellyfinUser(id = id, name = id, hasPassword = false)
    private fun grownUp(id: String) = JellyfinUser(id = id, name = id, hasPassword = true)
}
