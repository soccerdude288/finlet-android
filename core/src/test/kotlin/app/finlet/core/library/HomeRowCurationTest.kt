package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.QueryFilters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class HomeRowCurationTest {

    private fun view(id: String, name: String, type: String?): MediaItem =
        MediaItem(id = id, name = name, type = JellyfinItemType.COLLECTION_FOLDER, collectionType = type)

    private val views = listOf(
        view("v1", name = "Movies", type = "movies"),
        view("v2", name = "Shows", type = "tvshows"),
        view("v3", name = "Collections", type = "boxsets"),
    )

    private val filters = QueryFilters(
        genres = listOf("Adventure", "Comedy", "Animals", "Bedtime", "Space", "Dinosaurs", "Music"),
        tags = listOf("Saturday Morning", "Robots"),
    )

    private fun entry(kind: HomeRowCuration.Kind, value: String) = HomeRowCuration.Entry(kind, value)

    // Fallback (no curation)

    @Test
    fun `nil curation falls back to libraries plus first five genres`() {
        val plan = HomeRowPlanner.contentRowPlan(
            curation = null, views = views, filters = filters, maxGenreRows = 5
        )

        assertEquals(7, plan.size) // 2 eligible libraries + 5 genres
        assertEquals(ContentRowSpec.Library(views[0]), plan[0])
        assertEquals(ContentRowSpec.Library(views[1]), plan[1])
        assertEquals(ContentRowSpec.Genre("Adventure"), plan[2])
        assertEquals(ContentRowSpec.Genre("Space"), plan[6])
        // Box sets never become a default Home row.
        assertFalse(plan.contains(ContentRowSpec.Library(views[2])))
    }

    @Test
    fun `empty curation behaves like nil`() {
        val plan = HomeRowPlanner.contentRowPlan(
            curation = HomeRowCuration(), views = views, filters = filters, maxGenreRows = 5
        )
        assertEquals(
            HomeRowPlanner.contentRowPlan(curation = null, views = views, filters = filters, maxGenreRows = 5),
            plan
        )
    }

    // Curated plans

    @Test
    fun `curation order and selection are honored`() {
        val curation = HomeRowCuration(entries = listOf(
            entry(HomeRowCuration.Kind.GENRE, "Bedtime"),
            entry(HomeRowCuration.Kind.LIBRARY, "tvshows"),
            entry(HomeRowCuration.Kind.TAG, "Saturday Morning"),
        ))

        val plan = HomeRowPlanner.contentRowPlan(
            curation = curation, views = views, filters = filters, maxGenreRows = 5
        )

        assertEquals(
            listOf(
                ContentRowSpec.Genre("Bedtime"),
                ContentRowSpec.Library(views[1]),
                ContentRowSpec.Tag("Saturday Morning"),
            ),
            plan
        )
    }

    @Test
    fun `curation skips rows the server no longer has`() {
        val curation = HomeRowCuration(entries = listOf(
            entry(HomeRowCuration.Kind.GENRE, "Westerns"),   // gone
            entry(HomeRowCuration.Kind.LIBRARY, "music"),    // no such view
            entry(HomeRowCuration.Kind.TAG, "Robots"),       // still real
        ))

        val plan = HomeRowPlanner.contentRowPlan(
            curation = curation, views = views, filters = filters, maxGenreRows = 5
        )

        assertEquals(listOf<ContentRowSpec>(ContentRowSpec.Tag("Robots")), plan)
    }

    @Test
    fun `all-stale curation falls back to default plan`() {
        val curation = HomeRowCuration(entries = listOf(
            entry(HomeRowCuration.Kind.GENRE, "Westerns"),   // gone
            entry(HomeRowCuration.Kind.LIBRARY, "music"),    // gone
        ))

        val plan = HomeRowPlanner.contentRowPlan(
            curation = curation, views = views, filters = filters, maxGenreRows = 5
        )

        assertEquals(
            HomeRowPlanner.contentRowPlan(curation = null, views = views, filters = filters, maxGenreRows = 5),
            plan
        )
        assertFalse(plan.isEmpty())
    }

    @Test
    fun `content row plan dedupes repeated entries`() {
        val curation = HomeRowCuration(entries = listOf(
            entry(HomeRowCuration.Kind.GENRE, "Bedtime"),
            entry(HomeRowCuration.Kind.TAG, "Robots"),
            entry(HomeRowCuration.Kind.GENRE, "Bedtime"),
            entry(HomeRowCuration.Kind.TAG, "Robots"),
        ))

        val plan = HomeRowPlanner.contentRowPlan(
            curation = curation, views = views, filters = filters, maxGenreRows = 5
        )

        assertEquals(listOf(ContentRowSpec.Genre("Bedtime"), ContentRowSpec.Tag("Robots")), plan)
    }

    // Editor helpers

    @Test
    fun `available entries lists libraries then genres then tags`() {
        val entries = HomeRowPlanner.availableEntries(views = views, filters = filters)

        assertEquals(entry(HomeRowCuration.Kind.LIBRARY, "movies"), entries.first())
        assertEquals(entry(HomeRowCuration.Kind.LIBRARY, "tvshows"), entries[1])
        // Box sets are not curatable rows.
        assertFalse(entries.contains(entry(HomeRowCuration.Kind.LIBRARY, "boxsets")))
        assertTrue(entries.contains(entry(HomeRowCuration.Kind.GENRE, "Music")))
        assertEquals(entry(HomeRowCuration.Kind.TAG, "Robots"), entries.last())
    }

    @Test
    fun `label resolves library names from views`() {
        assertEquals("Shows", HomeRowPlanner.label(entry(HomeRowCuration.Kind.LIBRARY, "tvshows"), views))
        assertEquals("Space", HomeRowPlanner.label(entry(HomeRowCuration.Kind.GENRE, "Space"), views))
        // Unmatched library falls back to a capitalized collection type.
        assertEquals("Music", HomeRowPlanner.label(entry(HomeRowCuration.Kind.LIBRARY, "music"), views))
    }

    // Server mirroring round-trip

    @Test
    fun `encoded string round trips`() {
        val curation = HomeRowCuration(entries = listOf(
            entry(HomeRowCuration.Kind.LIBRARY, "movies"),
            entry(HomeRowCuration.Kind.TAG, "Saturday Morning"),
        ))

        val encoded = curation.encodedString()
        assertNotNull(encoded)
        assertEquals(curation, HomeRowCuration.fromEncodedString(encoded))
    }

    @Test
    fun `stamped curation round trips with second precision`() {
        val stamp = Instant.parse("2026-08-07T12:34:56Z")
        val curation = HomeRowCuration(
            entries = listOf(entry(HomeRowCuration.Kind.GENRE, "Bedtime")),
            updatedAt = stamp,
        )
        assertEquals(curation, HomeRowCuration.fromEncodedString(curation.encodedString()))
    }

    @Test
    fun `garbage encoded string decodes to null`() {
        assertNull(HomeRowCuration.fromEncodedString("not json"))
        assertNull(HomeRowCuration.fromEncodedString("[1,2]"))
        assertNull(HomeRowCuration.fromEncodedString("42"))
    }

    @Test
    fun `old blob without updatedAt still decodes`() {
        val oldBlob = """{"entries":[{"kind":"genre","value":"Bedtime"},{"kind":"tag","value":"Robots"}]}"""

        val decoded = HomeRowCuration.fromEncodedString(oldBlob)

        assertEquals(
            listOf(
                entry(HomeRowCuration.Kind.GENRE, "Bedtime"),
                entry(HomeRowCuration.Kind.TAG, "Robots"),
            ),
            decoded?.entries
        )
        assertEquals(HomeRowCuration.DISTANT_PAST, decoded?.updatedAt)
    }

    @Test
    fun `hostile ten thousand entry blob is deduped and capped at decode`() {
        // 5 000 distinct genres, each duplicated once.
        val hostile = HomeRowCuration(entries = (0 until 10_000).map { index ->
            entry(HomeRowCuration.Kind.GENRE, "G${index / 2}")
        })
        val encoded = hostile.encodedString()

        val decoded = HomeRowCuration.fromEncodedString(encoded)

        assertEquals(HomeRowCuration.MAX_ENTRIES, decoded?.entries?.size)
        assertEquals(30, HomeRowCuration.MAX_ENTRIES)
        // First occurrences win, in order, unique.
        assertEquals(entry(HomeRowCuration.Kind.GENRE, "G0"), decoded?.entries?.first())
        assertEquals(decoded!!.entries.size, decoded.entries.map { it.id }.toSet().size)
    }

    // Wire-format compatibility with the iOS app (Swift JSONEncoder)

    @Test
    fun `encodes the exact swift wire shape`() {
        // Swift Date encodes as seconds since 2001-01-01T00:00:00Z; this
        // instant is exactly 100 seconds after the reference date.
        val stamp = Instant.parse("2001-01-01T00:01:40Z")
        val curation = HomeRowCuration(
            entries = listOf(entry(HomeRowCuration.Kind.GENRE, "Bedtime")),
            updatedAt = stamp,
        )
        assertEquals(
            """{"entries":[{"kind":"genre","value":"Bedtime"}],"updatedAt":100}""",
            curation.encodedString()
        )
    }

    @Test
    fun `distant past encodes as the swift distantPast reference seconds`() {
        val encoded = HomeRowCuration(entries = listOf(entry(HomeRowCuration.Kind.TAG, "Robots"))).encodedString()
        assertTrue(encoded.endsWith(""""updatedAt":-63114076800}"""))
    }

    @Test
    fun `decodes a swift-encoded blob with fractional timestamp`() {
        val blob = """{"entries":[{"kind":"library","value":"movies"}],"updatedAt":776453301.5}"""
        val decoded = HomeRowCuration.fromEncodedString(blob)
        assertEquals(listOf(entry(HomeRowCuration.Kind.LIBRARY, "movies")), decoded?.entries)
        // 978307200 + 776453301.5 seconds after the Unix epoch.
        assertEquals(Instant.ofEpochSecond(1_754_760_501L, 500_000_000L), decoded?.updatedAt)
    }

    @Test
    fun `malformed entries array rejects the whole list like swift`() {
        // One entry with an unknown kind fails the whole [Entry] decode.
        val blob = """{"entries":[{"kind":"genre","value":"Bedtime"},{"kind":"nope","value":"X"}],"updatedAt":10}"""
        val decoded = HomeRowCuration.fromEncodedString(blob)
        assertNotNull(decoded)
        assertTrue(decoded!!.entries.isEmpty())
    }

    @Test
    fun `string updatedAt decodes as distant past`() {
        val blob = """{"entries":[],"updatedAt":"2026-08-07"}"""
        assertEquals(HomeRowCuration.DISTANT_PAST, HomeRowCuration.fromEncodedString(blob)?.updatedAt)
    }

    // Local-newer-wins sync resolution

    @Test
    fun `newer local edit pushes`() {
        val local = HomeRowCuration(updatedAt = Instant.parse("2026-08-07T10:00:00Z"))
        val server = HomeRowCuration(updatedAt = Instant.parse("2026-08-06T10:00:00Z"))
        assertEquals(
            HomeRowCuration.SyncResolution.PUSH_LOCAL,
            HomeRowCuration.resolveSync(local, server)
        )
        // A local copy also beats an absent server copy.
        assertEquals(
            HomeRowCuration.SyncResolution.PUSH_LOCAL,
            HomeRowCuration.resolveSync(local, null)
        )
    }

    @Test
    fun `newer server copy is adopted`() {
        val local = HomeRowCuration(updatedAt = Instant.parse("2026-08-06T10:00:00Z"))
        val server = HomeRowCuration(updatedAt = Instant.parse("2026-08-07T10:00:00Z"))
        assertEquals(
            HomeRowCuration.SyncResolution.ADOPT_SERVER,
            HomeRowCuration.resolveSync(local, server)
        )
        // No local copy at all: any server copy wins.
        assertEquals(
            HomeRowCuration.SyncResolution.ADOPT_SERVER,
            HomeRowCuration.resolveSync(null, HomeRowCuration())
        )
    }

    @Test
    fun `equal stamps and absent both sides change nothing`() {
        val stamp = Instant.parse("2026-08-07T10:00:00Z")
        assertEquals(
            HomeRowCuration.SyncResolution.NO_CHANGE,
            HomeRowCuration.resolveSync(HomeRowCuration(updatedAt = stamp), HomeRowCuration(updatedAt = stamp))
        )
        assertEquals(
            HomeRowCuration.SyncResolution.NO_CHANGE,
            HomeRowCuration.resolveSync(null, null)
        )
    }
}
