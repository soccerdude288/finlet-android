package app.finlet.core.download

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSegment
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Ports DownloadManifestTests. */
class DownloadManifestTest {
    @get:Rule val temp = TemporaryFolder()

    private fun store(directory: File = File(temp.root, "fresh")) = DownloadManifestStore(directory)

    private fun DownloadManifestStore.save(vararg records: DownloadRecord) = save(records.toList(), emptyList())

    @Test fun initCreatesDirectory() {
        val directory = File(temp.root, "new")
        store(directory)
        assertTrue(directory.isDirectory)
    }

    @Test fun freshStoreIsEmptyAndTrusted() {
        assertEquals(DownloadManifest(), store().load())
    }

    @Test fun everyFieldRoundTrips() {
        val item = movie("movie-1", runtimeTicks = 36_000_000_000).copy(overview = "A dragon naps.")
        val record = record(item, progress = 1.0, groupId = "g", seriesRating = "TV-Y", totalBytes = 1234, fileName = "video.mp4")
            .copy(
                failureReason = DownloadFailureReason.INTERRUPTED, mediaSourceId = "src", requestedBy = "u1",
                validator = "Wed, 27 May 2026", artwork = setOf("Primary"), bytesWritten = 3, estimatedBytes = 9,
                audio = listOf(SavedTrack(1, "English", "eng", true, ordinal = 0)),
                subtitles = listOf(SavedTrack(2, "Deutsch", "ger", fileName = "sub-2.srt", format = "srt")),
                segments = listOf(MediaSegment("x", MediaSegment.SegmentType.INTRO, 1, 2)),
            )
        val group = SavedGroup(SERVER, MediaItem("g", "Show", JellyfinItemType.SERIES), "g1-1", setOf("Logo"))
        val store = store()
        store.save(listOf(record), listOf(group))
        val loaded = store(store.directory).load()
        assertEquals(listOf(record), loaded.records)
        assertEquals(listOf(group), loaded.groups)
    }

    @Test fun recordsAreKeyedByServer() {
        val store = store()
        store.save(record(movie("a"), server = "one"), record(movie("a"), server = "two"))
        assertEquals(setOf("one", "two"), store.load().records.map { it.serverId }.toSet())
    }

    @Test fun olderManifestsWithoutNewerFieldsDecode() {
        val store = store()
        store.save(record(episode("old"), DownloadPhase.FAILED, seriesRating = "TV-Y", mediaSourceId = "src"))
        val root = Json.parseToJsonElement(store.manifestFile.readText()).jsonObject
        val dropped = setOf("failureReason", "seriesRating", "mediaSourceId", "audio", "subtitles", "segments", "artwork")
        val records = JsonArray(root["records"]!!.jsonArray.map { JsonObject(it.jsonObject - dropped) })
        store.manifestFile.writeText(JsonObject(root + ("records" to records)).toString())
        val old = store.load().records.single()
        assertEquals("old", old.itemId)
        assertNull(old.seriesRating)
        assertNull(old.mediaSourceId)
        assertNull(old.failureReason)
    }

    @Test fun corruptedOrWronglyShapedManifestsLoadAsEmpty() {
        val store = store()
        for (bad in listOf("not json at all {{{", "[1, 2, 3]", "", "{\"records\":7}")) {
            store.manifestFile.writeText(bad)
            assertTrue(store.load().records.isEmpty())
        }
    }

    @Test fun oneBadEntryDoesNotTakeTheOthersWithIt() {
        val store = store()
        store.save(record(movie("a")), record(movie("b")))
        val root = Json.parseToJsonElement(store.manifestFile.readText()).jsonObject
        val records = root["records"]!!.jsonArray
        val broken = JsonArray(listOf(JsonObject(records[0].jsonObject - "item"), records[1]))
        store.manifestFile.writeText(JsonObject(root + ("records" to broken)).toString())
        assertEquals(listOf("b"), store.load().records.map { it.itemId })
    }

    @Test fun aManifestPointingOutsideItsDirectoryIsIgnored() {
        val store = store()
        store.save(record(movie("a")).copy(folder = "../../shared_prefs"), record(movie("b")))
        assertEquals(listOf("b"), store.load().records.map { it.itemId })
    }

    @Test fun anUnreadableManifestIsNotTrusted() {
        val directory = File(temp.root, "odd")
        val store = store(directory)
        // A directory where the file should be: there, and unreadable.
        assertTrue(store.manifestFile.mkdir())
        assertFalse(store.load().trusted)
    }

    @Test fun nothingLeftBehindByAWrite() {
        val store = store()
        store.save(record(movie("a")))
        assertEquals(listOf("manifest.json"), store.directory.list()?.toList())
    }

    // Review R: a manifest that can't be believed

    private fun film(directory: File, folder: String) =
        File(directory, folder).apply { mkdirs() }.resolve("video.mp4").apply { writeText("film") }

    private fun DownloadManifestStore.names() = load().records.map { it.itemId }

    @Test fun onlyAWholeManifestIsTrusted() {
        val store = store()
        store.save(record(movie("a")), record(movie("b")))
        assertTrue(store.load().trusted)
        val good = store.manifestFile.readText()
        val bad = listOf(
            "", "not json", "[]", "{\"records\":7}", good.dropLast(1), good.take(good.length / 2),
            good.replaceFirst("\"phase\":\"done\"", "\"phase\":\"verifying\""),
            good.replace("\"groups\":[]", "\"groups\":[{}]"),
        )
        for (text in bad) {
            store.manifestFile.writeText(text)
            assertFalse(text.take(40), store.load().trusted)
            assertFalse(text.take(40), store.load().intact)
        }
    }

    @Test fun aMissingManifestIsTrustedOnlyWhereThereIsNothing() {
        val store = store()
        assertTrue(store.load().trusted)
        film(store.directory, "va-1")
        assertFalse(store.load().trusted)
    }

    @Test fun whatWasWrittenBeforeTheCutIsKept() {
        val store = store()
        // Braces, brackets and quotes inside strings are only text.
        val odd = movie("a").copy(overview = "He said \"}]\" \\ {")
        store.save(record(odd), record(movie("b")), record(movie("c")))
        val text = store.manifestFile.readText()
        store.manifestFile.writeText(text.substring(0, text.indexOf("\"c\"")))
        assertEquals(listOf("a", "b"), store.names())
        assertEquals(odd.overview, store.load().records.first().item.overview)
    }

    @Test fun settingAsideKeepsTheOldFileItsEntriesAndTheDoubt() {
        val store = store()
        store.save(record(movie("a"), fileName = "video.mp4"), record(movie("q"), DownloadPhase.QUEUED))
        val old = store.manifestFile.readText() + "x"
        store.manifestFile.writeText(old)
        assertTrue(store.setAside())
        assertFalse(store.manifestFile.exists())
        store.save(record(movie("new")))
        val aside = store.directory.listFiles()!!.single { it.name.startsWith("manifest-aside") }
        assertEquals(old, aside.readText())
        val next = store(store.directory).load()
        assertEquals("the films; what was queued is not put back to work", listOf("new", "a"), next.records.map { it.itemId })
        assertFalse(next.trusted)
        assertTrue("but this file may be written over", next.intact)
        store.forgetSetAside()
        assertTrue(store.load().trusted)
    }

    @Test fun aLossWithNoFileToSetAsideIsRememberedToo() {
        val store = store()
        film(store.directory, "va-1")
        assertTrue(store.setAside())
        store.save(record(movie("new")))
        assertFalse(store(store.directory).load().trusted)
    }
}
