package app.finlet.core.parental

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ports the rating-rank rules from iOS AppModels.swift (`ParentalRating` /
 * `KidRating`) and the pure parts of testIsBlockedRespectsKidRating*.
 */
class RatingRulesTest {

    @Test
    fun rankTableMatchesIOS() {
        assertEquals(0, ParentalRating.rank("TV-Y"))
        assertEquals(1, ParentalRating.rank("TV-Y7"))
        assertEquals(1, ParentalRating.rank("TV-Y7-FV"))
        assertEquals(2, ParentalRating.rank("G"))
        assertEquals(2, ParentalRating.rank("TV-G"))
        assertEquals(3, ParentalRating.rank("PG"))
        assertEquals(3, ParentalRating.rank("TV-PG"))
        assertEquals(4, ParentalRating.rank("PG-13"))
        assertEquals(4, ParentalRating.rank("TV-14"))
        assertEquals(5, ParentalRating.rank("R"))
        assertEquals(5, ParentalRating.rank("TV-MA"))
        assertEquals(6, ParentalRating.rank("NC-17"))
        assertNull(ParentalRating.rank("Approved"))
    }

    @Test
    fun rankLookupIsCaseInsensitive() {
        assertEquals(3, ParentalRating.rank("pg"))
        assertEquals(5, ParentalRating.rank("tv-ma"))
    }

    @Test
    fun kidRatingRanks() {
        assertEquals(0, KidRating.TV_Y.rank)
        assertEquals(1, KidRating.TV_Y7.rank)
        assertEquals(3, KidRating.PG.rank)
    }

    @Test
    fun isBlockedComparesAgainstLimit() {
        assertFalse(ParentalRating.isBlocked("TV-Y", KidRating.TV_Y))
        assertTrue(ParentalRating.isBlocked("PG", KidRating.TV_Y))
        assertFalse(ParentalRating.isBlocked("PG", KidRating.PG))
        assertTrue(ParentalRating.isBlocked("PG-13", KidRating.PG))
        assertTrue(ParentalRating.isBlocked("R", KidRating.PG))
        // Same-rank aliases are allowed at the limit.
        assertFalse(ParentalRating.isBlocked("TV-PG", KidRating.PG))
        assertFalse(ParentalRating.isBlocked("TV-Y7-FV", KidRating.TV_Y7))
    }

    @Test
    fun unratedAndUnknownAreBlocked() {
        // Owner decision 2026-11-08 (PR-01): kids never see unrated titles.
        assertTrue(ParentalRating.isBlocked(null as String?, KidRating.PG))
        assertTrue(ParentalRating.isBlocked("", KidRating.PG))
        assertTrue(ParentalRating.isBlocked("  ", KidRating.PG))
        assertTrue(ParentalRating.isBlocked("NR", KidRating.PG))
        assertTrue(ParentalRating.isBlocked("Unrated", KidRating.PG))
        assertTrue(ParentalRating.isBlocked("13+", KidRating.PG))
        assertTrue(ParentalRating.isBlocked("Approved", KidRating.PG))
        assertTrue(ParentalRating.isBlocked("XYZ-99", KidRating.PG))
    }

    private fun item(type: JellyfinItemType, rating: String? = null) =
        MediaItem(id = "i", name = "i", type = type, officialRating = rating)

    private fun blocked(item: MediaItem, seriesRating: String? = null, limit: KidRating = KidRating.PG) =
        ParentalRating.isBlocked(item, seriesRating, limit)

    @Test
    fun unratedEpisodesAndSeasonsBorrowTheirSeriesRating() {
        for (type in listOf(JellyfinItemType.EPISODE, JellyfinItemType.SEASON)) {
            assertTrue("not known yet: fail closed", blocked(item(type)))
            assertTrue("known unrated", blocked(item(type), seriesRating = ""))
            assertFalse(blocked(item(type), seriesRating = "TV-Y"))
            assertTrue(blocked(item(type), seriesRating = "TV-14"))
            assertTrue("its own rating wins", blocked(item(type, "TV-14"), seriesRating = "TV-Y"))
        }
        assertTrue("a movie never borrows", blocked(item(JellyfinItemType.MOVIE), seriesRating = "G"))
    }

    @Test
    fun onlyPlaylistsAndFoldersAreExemptFromTheUnratedRule() {
        assertFalse(blocked(item(JellyfinItemType.PLAYLIST)))
        assertFalse(blocked(item(JellyfinItemType.COLLECTION_FOLDER)))
        assertTrue("a rating that is present still applies", blocked(item(JellyfinItemType.PLAYLIST, "R")))
        for (type in JellyfinItemType.entries - JellyfinItemType.PLAYLIST - JellyfinItemType.COLLECTION_FOLDER) {
            assertTrue("$type", blocked(item(type)))
        }
    }

    @Test
    fun liveTvIsNeverInsideAKidCap() {
        for (wire in listOf("TvChannel", "LiveTvChannel", "Program", "LiveTvProgram", "Recording")) {
            val type = JellyfinItemType.entries.first { it.wire == wire }
            assertTrue(LiveTvPolicy.isLiveTv(type))
            assertTrue("$wire rated TV-Y is still Live TV", blocked(item(type, "TV-Y")))
        }
        assertFalse(LiveTvPolicy.isLiveTv(JellyfinItemType.MOVIE))
        val views = listOf(MediaItem(id = "v", name = "Live TV", type = JellyfinItemType.UNKNOWN, collectionType = "livetv"))
        assertTrue(LiveTvPolicy.isAvailable(views, profileIsGrownUp = true))
        assertFalse(LiveTvPolicy.isAvailable(views, profileIsGrownUp = false))
        assertFalse(LiveTvPolicy.isAvailable(emptyList(), profileIsGrownUp = true))
    }

    @Test
    fun kidRatingSerializesWithIOSRawValues() {
        // Persistence parity with the Swift enum's raw values.
        assertEquals("\"TV-Y7\"", Json.encodeToString(KidRating.serializer(), KidRating.TV_Y7))
        assertEquals(KidRating.PG, Json.decodeFromString(KidRating.serializer(), "\"PG\""))
        assertEquals(KidRating.TV_Y, Json.decodeFromString(KidRating.serializer(), "\"TV-Y\""))
    }
}
