package app.finlet.android.download

import app.finlet.android.TestHarness.Companion.episode
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.TestHarness.Companion.series
import app.finlet.core.download.DownloadPhase
import app.finlet.core.download.DownloadRecord
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.NameIdPair
import app.finlet.core.jellyfin.PersonInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure half of what the screens draw; `SavedScreensTest` has the gated half. */
class SavedShelfTest {
    private fun record(
        item: MediaItem,
        phase: DownloadPhase = DownloadPhase.DONE,
        groupId: String? = item.seriesId,
        progress: Double = if (phase == DownloadPhase.DONE) 1.0 else 0.0,
        createdAt: Long = 0,
        bytes: Long = 10,
        written: Long = 0,
    ) = DownloadRecord(
        serverId = "server", itemId = item.id, phase = phase, item = item, groupId = groupId,
        progress = progress, createdAt = createdAt, totalBytes = bytes, bytesWritten = written,
    )

    @Test fun everyPhaseHasItsMark() {
        val index = SavedIndex.of(
            listOf(
                record(movie("done")), record(movie("run"), DownloadPhase.DOWNLOADING), record(movie("wait"), DownloadPhase.QUEUED),
                record(movie("pause"), DownloadPhase.PAUSED), record(movie("fail"), DownloadPhase.FAILED),
            ),
        )
        assertEquals(
            mapOf(
                "done" to SaveMark.SAVED, "run" to SaveMark.SAVING, "wait" to SaveMark.WAITING,
                "pause" to SaveMark.PAUSED, "fail" to SaveMark.FAILED,
            ),
            index.marks,
        )
        assertEquals(setOf("done"), index.playable)
    }

    @Test fun aShowNeverClaimsToBeWholeAndPlaysWhatItHas() {
        fun mark(vararg phases: DownloadPhase) = SavedIndex.of(
            phases.mapIndexed { i, phase -> record(episode("e$i", "s", i + 1), phase) },
        )
        assertEquals(SaveMark.SOME_SAVED, mark(DownloadPhase.DONE).marks["s"])
        assertEquals(SaveMark.SAVING, mark(DownloadPhase.DONE, DownloadPhase.QUEUED).marks["s"])
        assertEquals(SaveMark.PAUSED, mark(DownloadPhase.DONE, DownloadPhase.PAUSED).marks["s"])
        assertEquals("what can be watched counts", SaveMark.SOME_SAVED, mark(DownloadPhase.DONE, DownloadPhase.FAILED).marks["s"])
        assertEquals(SaveMark.FAILED, mark(DownloadPhase.FAILED).marks["s"])
        assertTrue("s" in mark(DownloadPhase.DONE, DownloadPhase.QUEUED).playable)
        assertFalse("s" in mark(DownloadPhase.QUEUED).playable)
        val set = SavedIndex.of(listOf(record(movie("m"), groupId = "set")))
        assertEquals(SaveMark.SOME_SAVED, set.marks["set"])
        assertEquals(setOf("m", "set"), set.playable)
        assertEquals(SavedIndex(), SavedIndex.of(emptyList()))
    }

    @Test fun progressMovesWithoutMovingTheCards() {
        val at = { p: Double -> listOf(record(movie("m"), DownloadPhase.DOWNLOADING, progress = p, written = (p * 100).toLong())) }
        assertEquals(SavedIndex.of(at(0.1)), SavedIndex.of(at(0.9)))
        assertEquals(
            SavedLayout.of("server", "kid", at(0.1), emptyList()), SavedLayout.of("server", "kid", at(0.9), emptyList()),
        )
        assertEquals(SaveProgress(0.9f, 90), saveProgress(at(0.9))["m"])
        assertTrue("nothing running, nothing to follow", saveProgress(listOf(record(movie("m")))).isEmpty())
        val show = saveProgress(
            listOf(record(episode("a", "s", 1)), record(episode("b", "s", 2), DownloadPhase.DOWNLOADING, progress = 0.5)),
        )
        assertEquals(0.75f, show["s"]!!.fraction)
        assertNull("a finished one has none of its own", show["a"])
    }

    @Test fun inFlightGoesUnderSavingAndDoneUnderSaved() {
        val layout = SavedLayout.of(
            "server", "kid",
            listOf(
                record(movie("b"), DownloadPhase.DOWNLOADING, createdAt = 2), record(movie("a"), DownloadPhase.FAILED, createdAt = 1),
                record(movie("m"), createdAt = 3, bytes = 5), record(episode("e2", "s", 2), createdAt = 4, bytes = 7),
                record(episode("e1", "s", 1), createdAt = 5, bytes = 8),
            ),
            listOf(series("s", "TV-Y"), movie("m")),
        )
        assertEquals(listOf("a", "b"), layout.saving.map { it.id })
        assertEquals(listOf("s", "m"), layout.tiles.map { it.id })
        val show = layout.tiles.first()
        assertEquals(2, show.episodes)
        assertEquals(15L, show.bytes)
        assertEquals("the first episode's picture, without one of its own", "e1", show.fallbackArt?.id)
        assertEquals("only what this profile sees counts", 20L, layout.usedBytes)
        assertTrue(SavedLayout.of("server", "kid", emptyList(), emptyList()).isEmpty)
    }

    @Test fun aTileNeedsARecordTheProfileSees() {
        val layout = SavedLayout.of("server", "kid", listOf(record(movie("m"))), listOf(movie("m"), movie("ghost"), series("s", "G")))
        assertEquals(listOf("m"), layout.tiles.map { it.id })
    }

    @Test fun peopleAndStudiosAreReadOffTheSavedTitle() {
        val film = movie("m").copy(people = listOf(PersonInfo("p1", "Ada")), studios = listOf(NameIdPair("st", "Pixar")))
        assertTrue(film.hasPerson("p1"))
        assertFalse(film.hasPerson("p2"))
        assertTrue(film.hasStudio("st"))
        assertFalse(movie("n").hasStudio("st"))
    }

    @Test fun whatDetailCanSave() {
        fun item(type: JellyfinItemType) = MediaItem(id = "x", name = "x", type = type)
        assertTrue(listOf(JellyfinItemType.MOVIE, JellyfinItemType.EPISODE, JellyfinItemType.VIDEO, JellyfinItemType.SERIES, JellyfinItemType.BOX_SET).all { item(it).isSavable })
        assertFalse(listOf(JellyfinItemType.PERSON, JellyfinItemType.PLAYLIST, JellyfinItemType.UNKNOWN).any { item(it).isSavable })
    }
}
