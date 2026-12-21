package app.finlet.core.download

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports DownloadDisplayTests, FinletDownloadsTests and FinletTVDownloadsTests. */
class DownloadDisplayTest {
    private fun ep(name: String, series: String? = "Bluey", season: Int? = 1, index: Int? = 5) =
        episode(id = "e-$name-$season-$index", name = name, seriesName = series, season = season, index = index)

    private fun phase(phase: DownloadPhase, progress: Double = 0.0, totalBytes: Long? = null) =
        record(movie("item"), phase, progress, totalBytes = totalBytes)

    private val phases = DownloadPhase.entries

    // DownloadDisplay

    @Test fun episodeLeadsWithItsOwnTitleNotTheSeries() {
        assertEquals("The Sleepover", DownloadDisplay.title(ep("The Sleepover")))
        assertEquals("Bluey · S1 · E5", DownloadDisplay.subtitle(ep("The Sleepover")))
    }

    @Test fun movieIsJustItsName() {
        assertEquals("Moana", DownloadDisplay.title(movie("m", "Moana")))
        assertNull(DownloadDisplay.subtitle(movie("m", "Moana")))
    }

    @Test fun untitledEpisodeFallsBackToItsNumberNotABlankRow() {
        assertEquals("Episode 7", DownloadDisplay.title(ep("  ", index = 7)))
        assertEquals("Bluey", DownloadDisplay.title(ep("", index = null)))
    }

    @Test fun episodeCodeHandlesMissingSeasonAndSpecials() {
        assertEquals("S2 · E3", DownloadDisplay.episodeCode(ep("x", season = 2, index = 3)))
        assertEquals("E3", DownloadDisplay.episodeCode(ep("x", season = null, index = 3)))
        assertEquals("Special 1", DownloadDisplay.episodeCode(ep("x", season = 0, index = 1)))
        assertNull(DownloadDisplay.episodeCode(ep("x", index = null)))
    }

    @Test fun subtitleDropsMissingPieces() {
        assertEquals("S1 · E5", DownloadDisplay.subtitle(ep("x", series = null)))
        assertEquals("Bluey", DownloadDisplay.subtitle(ep("x", index = null)))
    }

    @Test fun detailLineJoinsCodeRuntimeAndSize() {
        val item = ep("x", index = 2).copy(runTimeTicks = 7L * 60 * 10_000_000)
        assertEquals("S1 · E2 · 7 min", DownloadDisplay.detailLine(item, null))
        assertTrue(DownloadDisplay.detailLine(item, 120_000_000).startsWith("S1 · E2 · 7 min · "))
    }

    @Test fun episodeOrderIsSeasonThenEpisodeNotEpisodeAlone() {
        val s2e1 = record(ep("a", season = 2, index = 1))
        val s1e9 = record(ep("b", season = 1, index = 9))
        val s1e2 = record(ep("c", season = 1, index = 2))
        val loose = record(ep("d", season = null, index = null))
        assertEquals(
            listOf(s1e2, s1e9, s2e1, loose),
            listOf(s2e1, loose, s1e9, s1e2).sortedWith(DownloadDisplay.episodeOrder),
        )
    }

    @Test fun groupSummaryCountsEachPhase() {
        val summary = GroupDownloadSummary.of(
            listOf(
                DownloadPhase.DONE, DownloadPhase.DONE, DownloadPhase.QUEUED, DownloadPhase.DOWNLOADING,
                DownloadPhase.PAUSED, DownloadPhase.FAILED,
            ).map { phase(it) }
        )
        assertEquals(GroupDownloadSummary(saved = 2, inFlight = 2, paused = 1, failed = 1), summary)
        assertEquals(4, summary.unfinished)
    }

    // Slicing

    @Test fun everyPhaseLandsInExactlyOneSection() {
        for (phase in phases) {
            val slices = DownloadsLogic.slice(listOf(phase(phase)))
            assertEquals("$phase", 1, slices.active.size + slices.done.size)
        }
    }

    @Test fun failedRecordsStayVisibleInSavingNow() {
        val slices = DownloadsLogic.slice(listOf(phase(DownloadPhase.FAILED)))
        assertEquals(1, slices.active.size)
        assertTrue(slices.done.isEmpty())
    }

    @Test fun activeIsOldestFirstAndDoneIsNewestFirst() {
        val slices = DownloadsLogic.slice(
            listOf(
                record(movie("new"), DownloadPhase.DOWNLOADING, createdAt = 900),
                record(movie("old"), DownloadPhase.DOWNLOADING, createdAt = 100),
                record(movie("old-done"), createdAt = 100),
                record(movie("new-done"), createdAt = 900),
            )
        )
        assertEquals(listOf("old", "new"), slices.active.map { it.itemId })
        assertEquals(listOf("new-done", "old-done"), slices.done.map { it.itemId })
    }

    @Test fun equalTimestampsStillSortDeterministically() {
        val a = record(movie("aaa"), DownloadPhase.PAUSED, createdAt = 500)
        val b = record(movie("bbb"), DownloadPhase.PAUSED, createdAt = 500)
        assertEquals(DownloadsLogic.slice(listOf(a, b)).active, DownloadsLogic.slice(listOf(b, a)).active)
    }

    @Test fun emptyOnlyWhenBothSectionsAreEmpty() {
        assertTrue(DownloadsLogic.slice(emptyList()).isEmpty)
        assertFalse(DownloadsLogic.slice(listOf(phase(DownloadPhase.FAILED))).isEmpty)
        assertFalse(DownloadsLogic.slice(listOf(phase(DownloadPhase.DONE))).isEmpty)
    }

    @Test fun slicePutsInFlightInActiveAndDoneInDone() {
        val slices = DownloadsLogic.slice(
            listOf(
                record(movie("a"), DownloadPhase.DOWNLOADING, createdAt = 1),
                record(movie("b"), DownloadPhase.DONE, createdAt = 2),
                record(movie("c"), DownloadPhase.FAILED, createdAt = 3),
            )
        )
        assertEquals(listOf("a", "c"), slices.active.map { it.itemId })
        assertEquals(listOf("b"), slices.done.map { it.itemId })
    }

    // Controls

    @Test fun eachControlIsOfferedOnlyInItsOwnPhase() {
        for (phase in phases) {
            val record = phase(phase)
            assertEquals(phase == DownloadPhase.DOWNLOADING || phase == DownloadPhase.QUEUED, DownloadsLogic.canPause(record))
            assertEquals(phase == DownloadPhase.PAUSED, DownloadsLogic.canResume(record))
            assertEquals(phase == DownloadPhase.FAILED, DownloadsLogic.canRetry(record))
        }
    }

    @Test fun theThreeControlsAreMutuallyExclusive() {
        for (phase in phases - DownloadPhase.DONE) {
            val record = phase(phase)
            val offered = listOf(
                DownloadsLogic.canPause(record), DownloadsLogic.canResume(record), DownloadsLogic.canRetry(record),
            ).count { it }
            assertEquals("$phase", 1, offered)
        }
    }

    @Test fun onlyFailedRecordsAreRemovedWithoutAsking() {
        for (phase in phases) {
            assertEquals(phase == DownloadPhase.FAILED, DownloadsLogic.deletesWithoutConfirmation(phase(phase)))
        }
    }

    // Progress

    @Test fun downloadingWithNoByteProgressIsIndeterminate() {
        assertTrue(DownloadsLogic.isIndeterminate(phase(DownloadPhase.DOWNLOADING)))
        assertFalse(DownloadsLogic.isIndeterminate(phase(DownloadPhase.DOWNLOADING, 0.01)))
        assertFalse(DownloadsLogic.isIndeterminate(phase(DownloadPhase.QUEUED)))
        assertFalse(DownloadsLogic.isIndeterminate(phase(DownloadPhase.PAUSED)))
    }

    @Test fun progressBarIsDrawnOnlyWhenThereIsAFractionToDraw() {
        assertTrue(DownloadsLogic.showsProgressBar(phase(DownloadPhase.DOWNLOADING, 0.5)))
        assertTrue(DownloadsLogic.showsProgressBar(phase(DownloadPhase.PAUSED, 0.5)))
        assertFalse(DownloadsLogic.showsProgressBar(phase(DownloadPhase.DOWNLOADING)))
        assertFalse(DownloadsLogic.showsProgressBar(phase(DownloadPhase.QUEUED)))
        assertFalse(DownloadsLogic.showsProgressBar(phase(DownloadPhase.FAILED, 0.4)))
        assertFalse(DownloadsLogic.showsProgressBar(phase(DownloadPhase.DONE, 1.0)))
    }

    @Test fun aBarAndASpinnerAreNeverShownTogether() {
        for (phase in phases) for (progress in listOf(0.0, 0.5, 1.0)) {
            val record = phase(phase, progress)
            assertFalse(DownloadsLogic.showsProgressBar(record) && DownloadsLogic.isIndeterminate(record))
        }
    }

    @Test fun statusCaptionPerPhase() {
        assertEquals("Waiting", DownloadsLogic.statusCaption(phase(DownloadPhase.QUEUED)))
        assertEquals("42%", DownloadsLogic.statusCaption(phase(DownloadPhase.DOWNLOADING, 0.42)))
        assertEquals("Paused · 63%", DownloadsLogic.statusCaption(phase(DownloadPhase.PAUSED, 0.63)))
        assertEquals("Couldn't save", DownloadsLogic.statusCaption(phase(DownloadPhase.FAILED)))
        assertEquals("", DownloadsLogic.statusCaption(phase(DownloadPhase.DONE, 1.0)))
    }

    @Test fun noPercentageWhileProgressIsUnknown() {
        assertEquals("Saving…", DownloadsLogic.statusCaption(phase(DownloadPhase.DOWNLOADING)))
        assertEquals("Paused", DownloadsLogic.statusCaption(phase(DownloadPhase.PAUSED)))
    }

    @Test fun percentRoundsDownAndClamps() {
        assertEquals(0, DownloadsLogic.percent(0.0))
        assertEquals(99, DownloadsLogic.percent(0.999))
        assertEquals(100, DownloadsLogic.percent(1.0))
        assertEquals(0, DownloadsLogic.percent(-0.4))
        assertEquals(100, DownloadsLogic.percent(1.37))
    }

    // Titles and sizes

    @Test fun episodesAreTitledWithTheirSeries() {
        assertEquals("Field Notes · The Heron", DownloadsLogic.title(ep("The Heron", series = "Field Notes")))
        assertEquals("The Heron", DownloadsLogic.title(ep("The Heron", series = null)))
        assertEquals("The Heron", DownloadsLogic.title(ep("The Heron", series = "")))
        assertEquals("Nightjar", DownloadsLogic.title(movie("m", "Nightjar").copy(seriesName = "Nightjar Collection")))
    }

    @Test fun sizeCaptionIsOmittedWhenTheManifestNeverLearnedOne() {
        assertNull(DownloadsLogic.sizeCaption(phase(DownloadPhase.DONE)))
        assertNull(DownloadsLogic.sizeCaption(phase(DownloadPhase.DONE, totalBytes = 0)))
        assertNotNull(DownloadsLogic.sizeCaption(phase(DownloadPhase.DONE, totalBytes = 1_000_000)))
    }

    @Test fun phaseCaptionsMatchTheDetailTable() {
        val cases = listOf(
            Triple(null, false, "Save"), Triple(null, true, "Save all"), Triple(DownloadPhase.QUEUED, false, "Waiting"),
            Triple(DownloadPhase.DOWNLOADING, false, "42%"), Triple(DownloadPhase.PAUSED, false, "Paused"),
            Triple(DownloadPhase.FAILED, false, "Try again"), Triple(DownloadPhase.DONE, false, "Saved"),
        )
        for ((phase, group, expected) in cases) {
            assertEquals(expected, DownloadsLogic.detailCaption(phase, 0.42, group))
        }
    }

    @Test fun removalCopyDistinguishesStopVersusDelete() {
        val solo = movie("m1", "Solo")
        assertEquals("Stop saving", DownloadRemovalCopy.of(solo, 0, isSaved = false).confirmLabel)
        assertEquals("Remove", DownloadRemovalCopy.of(solo, 0, isSaved = true).confirmLabel)
        val show = MediaItem(id = "s", name = "Bluey", type = JellyfinItemType.SERIES)
        assertEquals("Remove the saved episode?", DownloadRemovalCopy.of(show, 1, isSaved = false).title)
        assertEquals("Remove all 3 saved episodes?", DownloadRemovalCopy.of(show, 3, isSaved = false).title)
        assertEquals("Stop saving these episodes?", DownloadRemovalCopy.of(show, 0, isSaved = false).title)
    }

    // Collapsing a series

    private val ep1 = record(episode("e1", "bluey", 1, name = "Keepy Uppy"), createdAt = 10, groupId = "bluey")
    private val ep2 = record(episode("e2", "bluey", 2, name = "Magic Xylophone"), createdAt = 20, groupId = "bluey")

    @Test fun seriesEpisodesCollapseIntoOneOfflineTile() {
        val tiles = DownloadsLogic.offlineTiles(listOf(ep1, ep2, record(movie("m"), createdAt = 5)))
        assertEquals(listOf("bluey", "m"), tiles.map { it.id })
        val series = tiles.first { it.isSeries }
        assertEquals("Bluey", series.item.name)
        assertEquals(2, series.item.childCount)
    }

    @Test fun offlineSeriesItemResolvesFromEpisodeRecordsAlone() {
        val series = DownloadsLogic.offlineSeriesItem("bluey", listOf(ep1, ep2))
        assertEquals("bluey", series?.id)
        assertEquals("Bluey", series?.name)
        assertEquals(JellyfinItemType.SERIES, series?.type)
        assertEquals(2, series?.childCount)
        assertNull(DownloadsLogic.offlineSeriesItem("missing", listOf(ep1, ep2)))
    }

    @Test fun aSavedSeriesPageNeverBringsItsOwnRating() {
        val page = MediaItem(id = "bluey", name = "Bluey", type = JellyfinItemType.SERIES, officialRating = "TV-Y", overview = "Dogs")
        val series = DownloadsLogic.offlineSeriesItem("bluey", listOf(ep1), saved = page)
        assertEquals("Dogs", series?.overview)
        assertNull("no rating was saved with the episodes", series?.officialRating)
    }

    @Test fun aBoxSetMemberIsNotCollapsedIntoItsBoxSet() {
        val tiles = DownloadsLogic.offlineTiles(listOf(record(movie("m1"), groupId = "c1"), record(movie("m2"), groupId = "c1")))
        assertEquals(setOf("m1", "m2"), tiles.map { it.id }.toSet())
    }

    @Test fun theStrictestSavedSeriesRatingWins() {
        fun rated(vararg ratings: String?) = ratings.mapIndexed { n, rating ->
            record(episode("e$n", "s"), groupId = "s", seriesRating = rating)
        }
        assertNull(DownloadsLogic.savedSeriesRating("s", rated(null, null)))
        assertEquals("TV-Y", DownloadsLogic.savedSeriesRating("s", rated(null, "TV-Y")))
        assertEquals("TV-14", DownloadsLogic.savedSeriesRating("s", rated("TV-Y", "TV-14")))
        assertEquals("NR", DownloadsLogic.savedSeriesRating("s", rated("TV-MA", "NR")))
        assertEquals("", DownloadsLogic.savedSeriesRating("s", rated("NR", "", "TV-Y")))
    }

    // Groups

    private val show = MediaItem(id = "s1", name = "Show", type = JellyfinItemType.SERIES)

    @Test fun seriesDownloadStateAggregates() {
        val e1 = record(episode("e1"), groupId = "s1")
        val e2 = record(episode("e2"), DownloadPhase.DOWNLOADING, 0.5, groupId = "s1")
        val mixed = DownloadsLogic.groupState(show, listOf(e1, e2))
        assertEquals(DownloadPhase.DOWNLOADING, mixed?.phase)
        assertEquals(0.75, mixed!!.progress, 0.001)
        assertEquals(DownloadPhase.DONE, DownloadsLogic.groupState(show, listOf(e1, e1.copy(itemId = "e2")))?.phase)
        assertNull(DownloadsLogic.groupState(show, emptyList()))
    }

    @Test fun groupStateIsNotDoneWhileOnlyPartOfTheSeriesIsSaved() {
        val saved = listOf(record(episode("e1"), groupId = "s1"))
        assertNull(DownloadsLogic.groupState(show, saved, totalMembers = 3))
        assertEquals(DownloadPhase.DONE, DownloadsLogic.groupState(show, saved, totalMembers = 1)?.phase)
        assertEquals("offline the manifest is the whole list", DownloadPhase.DONE, DownloadsLogic.groupState(show, saved)?.phase)
    }

    @Test fun groupStateReflectsUnfinishedChildren() {
        val e1 = record(episode("e1"), groupId = "s1")
        fun with(phase: DownloadPhase) = DownloadsLogic.groupState(show, listOf(e1, record(episode("e2"), phase, 0.5)), 2)
        assertEquals(DownloadPhase.DOWNLOADING, with(DownloadPhase.DOWNLOADING)?.phase)
        assertEquals(DownloadPhase.PAUSED, with(DownloadPhase.PAUSED)?.phase)
        assertEquals(DownloadPhase.FAILED, with(DownloadPhase.FAILED)?.phase)
    }

    // Offline lists

    @Test fun offlineContentMeansAFinishedCopy() {
        val records = listOf(
            record(movie("m1")), record(movie("m2"), DownloadPhase.DOWNLOADING),
            record(episode("e1", "s1"), groupId = "s1"), record(movie("m3"), groupId = "c1"),
        )
        val boxSet = MediaItem(id = "c1", name = "Pups", type = JellyfinItemType.BOX_SET)
        assertTrue(OfflineLibrary.hasContent(movie("m1"), records))
        assertFalse(OfflineLibrary.hasContent(movie("m2"), records))
        assertFalse(OfflineLibrary.hasContent(movie("m9"), records))
        assertTrue(OfflineLibrary.hasContent(show, records))
        assertTrue(OfflineLibrary.hasContent(boxSet, records))
        assertFalse(OfflineLibrary.hasContent(show.copy(id = "s2"), records))
    }

    @Test fun offlineEpisodesComeInEpisodeOrderNotManifestOrder() {
        val records = listOf(
            record(episode("e2", index = 2)), record(episode("e1", index = 1)), record(episode("s2e1", index = 1, season = 2)),
            record(episode("e3", index = 3), DownloadPhase.QUEUED),
        )
        assertEquals(listOf("e1", "e2", "s2e1"), OfflineLibrary.episodes("s1", records).map { it.id })
    }

    @Test fun offlineLibrariesHoldTheirOwnKind() {
        val records = listOf(record(movie("m1"), createdAt = 1), record(episode("e1"), createdAt = 2, groupId = "s1"))
        assertEquals(listOf("s1", "m1"), OfflineLibrary.everything(records).map { it.id })
        assertEquals(listOf("m1"), OfflineLibrary.library("movies", records).map { it.id })
        assertEquals(listOf("s1"), OfflineLibrary.library("tvshows", records).map { it.id })
        assertTrue(OfflineLibrary.library("boxsets", records).isEmpty())
    }

    @Test fun offlineSearchMatchesTitleTagsAndGenres() {
        val records = listOf(
            record(movie("m1", "The Sleepy Dragon")),
            record(movie("m2", "Other").copy(tags = listOf("Dragons"))),
            record(movie("m3", "Third").copy(genres = listOf("Dragon tales"))),
            record(movie("m4", "Dragon soon"), DownloadPhase.QUEUED),
        )
        assertEquals(setOf("m1", "m2", "m3"), OfflineLibrary.search("dragon", records).map { it.id }.toSet())
        assertTrue(OfflineLibrary.search("  ", records).isEmpty())
    }
}
