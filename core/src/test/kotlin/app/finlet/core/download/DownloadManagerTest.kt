package app.finlet.core.download

import app.finlet.core.download.FakeTransfer.Companion.BODY
import app.finlet.core.download.FakeTransfer.Companion.hang
import app.finlet.core.download.FakeTransfer.Companion.staticPlan
import app.finlet.core.download.FakeTransfer.Companion.transcodePlan
import app.finlet.core.download.FakeTransfer.Companion.write
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.PersonInfo
import app.finlet.core.jellyfin.UserItemData
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Ports DownloadManagerTests, plus what this engine promises beyond it. */
class DownloadManagerTest {
    @get:Rule val temp = TemporaryFolder()

    private val transfer = FakeTransfer()
    private val store by lazy { DownloadManifestStore(temp.root) }
    private var free: Long? = null
    private val events = mutableListOf<DownloadEvent>()

    private class World(val manager: DownloadManager, val scope: CoroutineScope)

    private fun TestScope.launchManager(start: Boolean = true): World {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
        val manager = DownloadManager(store, temp.root, transfer, scope, { free }, { testScheduler.currentTime })
        scope.launch { manager.events.collect { events += it } }
        if (start) manager.start()
        return World(manager, scope)
    }

    private fun world(block: suspend TestScope.(DownloadManager) -> Unit) = runTest {
        val world = launchManager()
        block(world.manager)
        world.scope.cancel()
    }

    private fun request(id: String, quality: DownloadQuality = DownloadQuality.STANDARD, version: String? = null) =
        DownloadRequest(SERVER, movie(id), quality, groupId = null, mediaSourceId = version, requestedBy = "u1")

    private fun DownloadManager.phase(id: String) = records.value[key(id)]?.phase
    private fun onDisk(id: String) = store.load().records.firstOrNull { it.itemId == id }

    /** A finished save from an earlier run. */
    private fun seed(id: String, totalBytes: Long? = null, contents: String? = "fake video"): DownloadRecord {
        val record = record(movie(id), totalBytes = totalBytes, fileName = "video.mp4")
        store.save(store.load().records + record, store.load().groups)
        contents?.let { File(temp.root, record.folder).apply { mkdirs() }.resolve("video.mp4").writeText(it) }
        return record
    }

    private fun seed(record: DownloadRecord, partial: String? = null) {
        store.save(store.load().records + record, store.load().groups)
        partial?.let { File(temp.root, record.folder).apply { mkdirs() }.resolve(DownloadNames.PARTIAL).writeText(it) }
    }

    // Enqueue

    @Test fun enqueueIsVisibleAndPersistedBeforeAnyNetworkWork() = world { manager ->
        transfer.plan = { hang() }
        manager.enqueue(DownloadRequest(SERVER, movie("m1"), DownloadQuality.LOW, groupId = "s1", seriesRating = "TV-Y"))
        val record = manager.records.value.getValue(key("m1"))
        assertEquals(DownloadPhase.QUEUED, record.phase)
        assertEquals(0.0, record.progress, 0.0)
        assertEquals("s1", record.groupId)
        assertEquals("TV-Y", record.seriesRating)
        assertEquals("Ocean Explorers", record.item.name)
        assertEquals(DownloadPhase.QUEUED, onDisk("m1")?.phase)
    }

    @Test fun aWholeSaveLands() = world { manager ->
        manager.enqueue(request("m1"))
        val record = manager.records.value.getValue(key("m1"))
        assertEquals(DownloadPhase.DONE, record.phase)
        assertEquals(1.0, record.progress, 0.0)
        assertEquals(BODY.size.toLong(), record.totalBytes)
        val file = manager.localVideo(key("m1"))!!
        assertEquals("video.mp4", file.name)
        assertTrue(file.readBytes().contentEquals(BODY))
        assertFalse(File(file.parentFile, DownloadNames.PARTIAL).exists())
        assertEquals(DownloadPhase.DONE, onDisk("m1")?.phase)
        assertEquals(listOf("m1"), events.filterIsInstance<DownloadEvent.Completed>().map { it.record.itemId })
        assertFalse(manager.isTransferring.value)
    }

    @Test fun noOnesWatchStateIsKept() = world { manager ->
        val item = movie("m1").copy(
            userData = UserItemData(playbackPositionTicks = 9, played = true),
            people = List(50) { PersonInfo("p$it", "Person $it") },
        )
        manager.enqueue(DownloadRequest(SERVER, item, DownloadQuality.LOW))
        val saved = manager.records.value.getValue(key("m1")).item
        assertNull(saved.userData)
        assertEquals(20, saved.people?.size)
    }

    @Test fun theManifestHoldsNoTokenAndNoUrl() = world { manager ->
        transfer.plan = { staticPlan(BODY.size.toLong()).copy(headers = mapOf("Authorization" to "Token=\"sesame\"")) }
        manager.enqueue(request("m1"))
        val text = store.manifestFile.readText()
        assertFalse("sesame" in text || "127.0.0.1" in text)
    }

    @Test fun enqueueIsIgnoredWhenAlreadyDoneWithFileOnDisk() {
        seed("m1", totalBytes = 10)
        world { manager ->
            manager.enqueue(request("m1", DownloadQuality.HIGH))
            assertEquals(DownloadPhase.DONE, manager.phase("m1"))
            assertTrue(transfer.planned.isEmpty())
        }
    }

    @Test fun choosingTheOtherVersionReplacesTheSavedCopy() {
        seed("m1", totalBytes = 10)
        world { manager ->
            transfer.plan = { staticPlan(BODY.size.toLong()).copy(mediaSourceId = it.mediaSourceId) }
            val old = manager.localVideo(key("m1"))!!
            manager.enqueue(request("m1", version = "src-3d"))
            assertEquals("src-3d", manager.records.value[key("m1")]?.mediaSourceId)
            assertFalse(old.exists())
            assertNotEquals(old, manager.localVideo(key("m1")))
        }
    }

    @Test fun aVersionTheServerNoLongerHasIsRecordedAsThePrimary() = world { manager ->
        manager.enqueue(request("m1", version = "gone"))
        assertNull(manager.records.value[key("m1")]?.mediaSourceId)
    }

    @Test fun transfersRunOneAtATimeOldestFirst() = world { manager ->
        val gate = Job()
        transfer.fetch = { request -> gate.join(); request.write(BODY) }
        manager.enqueue(request("m1"))
        testScheduler.advanceTimeBy(1)
        manager.enqueue(request("m2"))
        assertEquals(DownloadPhase.DOWNLOADING, manager.phase("m1"))
        assertEquals(DownloadPhase.QUEUED, manager.phase("m2"))
        assertTrue(manager.isTransferring.value)
        gate.complete()
        assertEquals(DownloadPhase.DONE, manager.phase("m1"))
        assertEquals(DownloadPhase.DONE, manager.phase("m2"))
        assertEquals(listOf("m1", "m2"), transfer.planned)
    }

    // Storage

    @Test fun preflightRefusesADownloadAndRetryClearsTheReason() = world { manager ->
        free = StorageBudget.RESERVE_BYTES + 150
        transfer.plan = { staticPlan(200) }
        manager.enqueue(request("m1"))
        assertEquals(DownloadPhase.FAILED, manager.phase("m1"))
        assertEquals(DownloadFailureReason.INSUFFICIENT_STORAGE, manager.records.value[key("m1")]?.failureReason)
        assertEquals(1, events.filterIsInstance<DownloadEvent.Failed>().size)
        assertEquals(DownloadFailureReason.INSUFFICIENT_STORAGE, onDisk("m1")?.failureReason)
        assertTrue("nothing was asked of the server", transfer.fetches.isEmpty())

        transfer.plan = { hang() }
        manager.enqueue(request("m1"))
        assertEquals(DownloadPhase.QUEUED, manager.phase("m1"))
        assertNull(manager.records.value[key("m1")]?.failureReason)
    }

    @Test fun aTranscodeIsJudgedByItsEstimate() = world { manager ->
        free = StorageBudget.RESERVE_BYTES + 150
        transfer.plan = { transcodePlan(estimated = 200) }
        manager.enqueue(request("m1"))
        assertEquals(DownloadFailureReason.INSUFFICIENT_STORAGE, manager.records.value[key("m1")]?.failureReason)
    }

    @Test fun runningOutWhileWritingFailsAndGivesTheSpaceBack() = world { manager ->
        free = StorageBudget.RESERVE_BYTES + 1_000
        transfer.fetch = { request ->
            request.partial.writeText("half a")
            free = StorageBudget.RESERVE_BYTES - 1
            if (!request.mayWrite()) throw NoSpaceException()
            request.write(BODY)
        }
        manager.enqueue(request("m1"))
        val record = manager.records.value.getValue(key("m1"))
        assertEquals(DownloadFailureReason.INSUFFICIENT_STORAGE, record.failureReason)
        assertEquals(0L, record.bytesWritten)
        assertFalse(File(File(temp.root, record.folder), DownloadNames.PARTIAL).exists())
    }

    @Test fun capacityCountsWhatTheQueueWasPromised() = world { manager ->
        free = StorageBudget.RESERVE_BYTES + 1_000
        transfer.plan = { hang() }
        manager.enqueue(request("m1").copy(estimatedBytes = 600))
        assertTrue(manager.hasCapacity(400))
        assertFalse(manager.hasCapacity(401))
        manager.delete(key("m1"))
        assertTrue(manager.hasCapacity(1_000))
    }

    // Failures

    @Test fun aRefusedPlanFailsAndPersists() = world { manager ->
        transfer.plan = { throw JellyfinException.Http(404) }
        manager.enqueue(request("m1"))
        assertEquals(DownloadPhase.FAILED, manager.phase("m1"))
        assertEquals(DownloadFailureReason.SERVER, manager.records.value[key("m1")]?.failureReason)
        assertEquals(1, transfer.planned.size)
        assertEquals(DownloadPhase.FAILED, onDisk("m1")?.phase)
    }

    @Test fun aRefusedFileFailsOnceAndIsNotSaved() = world { manager ->
        transfer.fetch = { throw RefusedException(404) }
        manager.enqueue(request("m1"))
        assertEquals(DownloadFailureReason.SERVER, manager.records.value[key("m1")]?.failureReason)
        assertNull(manager.localVideo(key("m1")))
        assertEquals(1, transfer.fetches.size)
    }

    @Test fun aRestoredFailureIsNotAnnounced() {
        seed(record(movie("m1"), DownloadPhase.FAILED).copy(failureReason = DownloadFailureReason.INSUFFICIENT_STORAGE))
        world { manager ->
            assertEquals(DownloadFailureReason.INSUFFICIENT_STORAGE, manager.records.value[key("m1")]?.failureReason)
            assertTrue(events.isEmpty())
            assertTrue("a failure waits for the viewer", transfer.planned.isEmpty())
        }
    }

    @Test fun aBrokenConnectionCarriesOnFromWhatIsOnDisk() = world { manager ->
        transfer.fetch = { request ->
            if (transfer.fetches.size == 1) {
                request.onStart("then", 0, BODY.size.toLong())
                request.partial.writeBytes(BODY.copyOf(5))
                throw IOException("connection reset")
            }
            assertEquals("then", request.validator)
            assertEquals(5L, request.partial.length())
            request.partial.appendBytes(BODY.copyOfRange(5, BODY.size))
            FetchResult(BODY.size.toLong(), BODY.size.toLong())
        }
        manager.enqueue(request("m1"))
        advanceUntilIdle()
        assertEquals(DownloadPhase.DONE, manager.phase("m1"))
        assertTrue(manager.localVideo(key("m1"))!!.readBytes().contentEquals(BODY))
    }

    @Test fun aServerThatStaysAwayLeavesTheDownloadWaiting() = world { manager ->
        transfer.plan = { throw IOException("no route to host") }
        manager.enqueue(request("m1"))
        advanceUntilIdle()
        assertEquals(DownloadPhase.QUEUED, manager.phase("m1"))
        assertEquals(listOf(SERVER), transfer.unreachable)
        assertEquals(DownloadManager.RETRY_DELAYS_MS.size + 1, transfer.planned.size)
        assertFalse("the process need not be kept alive to wait", manager.isTransferring.value)
        assertTrue(events.isEmpty())

        transfer.plan = { staticPlan(BODY.size.toLong()) }
        manager.wake()
        assertEquals(DownloadPhase.DONE, manager.phase("m1"))
    }

    @Test fun aWaitingDownloadDoesNotHoldUpTheRest() = world { manager ->
        transfer.ready = { it.itemId != "m1" }
        manager.enqueue(request("m1"))
        manager.enqueue(request("m2"))
        assertEquals(DownloadPhase.QUEUED, manager.phase("m1"))
        assertEquals(DownloadPhase.DONE, manager.phase("m2"))
        transfer.ready = { true }
        manager.wake()
        assertEquals(DownloadPhase.DONE, manager.phase("m1"))
    }

    @Test fun losingTheSignInMidQueueWaitsInsteadOfFailing() = world { manager ->
        transfer.plan = { throw NotReadyException() }
        manager.enqueue(request("m1"))
        assertEquals(DownloadPhase.QUEUED, manager.phase("m1"))
        assertTrue(events.isEmpty())
    }

    @Test fun aTranscodeThatKeepsBreakingFails() = world { manager ->
        transfer.plan = { transcodePlan() }
        transfer.fetch = { request ->
            assertFalse("a transcode always starts over", request.partial.exists())
            assertNull(request.validator)
            request.partial.writeText("half")
            throw IOException("unexpected end of stream")
        }
        manager.enqueue(request("m1"))
        advanceUntilIdle()
        assertEquals(DownloadFailureReason.INTERRUPTED, manager.records.value[key("m1")]?.failureReason)
        assertEquals(DownloadManager.RETRY_DELAYS_MS.size + 1, transfer.fetches.size)
    }

    @Test fun aTranscodeTheServerCutShortIsNotKept() = world { manager ->
        transfer.plan = { transcodePlan() }
        transfer.fetch = { it.write(Mp4Fixture.fragmented(seconds = 100).copyOf(200), total = null) }
        manager.enqueue(request("m1"))
        advanceUntilIdle()
        assertEquals(DownloadFailureReason.INTERRUPTED, manager.records.value[key("m1")]?.failureReason)
        assertNull(manager.localVideo(key("m1")))
    }

    @Test fun aWholeTranscodeIsKeptThoughItHadNoLength() = world { manager ->
        transfer.plan = { transcodePlan() }
        transfer.fetch = { it.write(Mp4Fixture.fragmented(seconds = 100), total = null) }
        manager.enqueue(request("m1"))
        assertEquals(DownloadPhase.DONE, manager.phase("m1"))
        assertEquals(Mp4Fixture.fragmented(100).size.toLong(), manager.records.value[key("m1")]?.totalBytes)
    }

    @Test fun aFileOfTheWrongLengthIsNotKept() = world { manager ->
        transfer.fetch = { request ->
            request.partial.writeBytes(BODY)
            FetchResult(BODY.size.toLong(), BODY.size + 1L)
        }
        manager.enqueue(request("m1"))
        advanceUntilIdle()
        assertNotEquals(DownloadPhase.DONE, manager.phase("m1"))
        assertNull(manager.localVideo(key("m1")))
    }

    // Delete

    @Test fun deleteRemovesRecordVideoAndImages() {
        val folder = File(temp.root, seed("m1", totalBytes = 10).folder)
        File(folder, "art-primary").writeText("p")
        world { manager ->
            manager.delete(key("m1"))
            assertNull(manager.records.value[key("m1")])
            assertFalse(folder.exists())
            assertNull(onDisk("m1"))
        }
    }

    @Test fun deleteAllClearsRecordsFilesAndManifest() {
        val folders = listOf(seed("m1", 5), seed("m2", 7)).map { File(temp.root, it.folder) }
        store.save(store.load().records + record(movie("m1"), server = "other", fileName = "video.mp4").copy(folder = "vother-1"), emptyList())
        File(temp.root, "vother-1").apply { mkdirs() }.resolve("video.mp4").writeText("x")
        world { manager ->
            assertEquals(3, manager.records.value.size)
            manager.deleteAll()
            assertTrue(manager.records.value.isEmpty())
            assertEquals(0L, manager.storageUsed)
            assertTrue(folders.none { it.exists() })
            assertFalse("the other server's too", File(temp.root, "vother-1").exists())
            assertTrue(store.load().records.isEmpty())
        }
    }

    @Test fun cancellingARunningTransferStopsItAndLeavesNothing() = world { manager ->
        var cancelled = false
        transfer.fetch = { request ->
            request.partial.writeText("half")
            try { hang() } finally { cancelled = true }
        }
        manager.enqueue(request("m1"))
        val folder = File(temp.root, manager.records.value.getValue(key("m1")).folder)
        manager.delete(key("m1"))
        assertTrue(cancelled)
        assertFalse(folder.exists())
        assertNull(manager.records.value[key("m1")])
        assertFalse(manager.isTransferring.value)
    }

    @Test fun aTitleSavedAgainAfterACancelIsANewRecord() = world { manager ->
        transfer.fetch = { hang() }
        manager.enqueue(request("m1"))
        val first = manager.records.value.getValue(key("m1")).folder
        manager.delete(key("m1"))
        transfer.fetch = { it.write(BODY) }
        manager.enqueue(request("m1"))
        assertEquals(DownloadPhase.DONE, manager.phase("m1"))
        assertNotEquals(first, manager.records.value[key("m1")]?.folder)
    }

    // Storage used

    @Test fun storageUsedPrefersTheStoredSizeAndFallsBackToTheFile() {
        seed("m1", totalBytes = 1_000)
        seed("m2", totalBytes = null, contents = "12345678")
        seed(record(movie("m3"), DownloadPhase.PAUSED, totalBytes = 999))
        world { manager -> assertEquals(1_008L, manager.storageUsed) }
    }

    // Local files

    @Test fun localVideoIsNullForUnfinishedAndUnknownTitles() = world { manager ->
        transfer.fetch = { hang() }
        manager.enqueue(request("m1"))
        assertNull(manager.localVideo(key("m1")))
        assertNull(manager.localVideo(key("never")))
        assertNull("another server's", manager.localVideo(key("m1", "other")))
    }

    @Test fun artworkSubtitlesSegmentsAndTheSeriesAreKept() = world { manager ->
        val series = MediaItem("s1", "Bluey", JellyfinItemType.SERIES, overview = "Dogs", userData = UserItemData(played = true))
        transfer.extras = { record, folder, groupFolder, wantsGroup ->
            assertTrue(wantsGroup)
            File(folder, "art-primary").writeText("still")
            File(folder, "sub-2.srt").writeText("1")
            groupFolder!!.mkdirs()
            File(groupFolder, "art-logo").writeText("logo")
            DownloadExtras(
                artwork = setOf("Primary"),
                subtitles = listOf(SavedTrack(2, "English", fileName = "sub-2.srt", format = "srt")),
                group = SavedGroup(record.serverId, series, "ignored", setOf("Logo")),
            )
        }
        manager.enqueue(DownloadRequest(SERVER, episode("e1", "s1"), DownloadQuality.LOW, groupId = "s1"))
        val record = manager.records.value.getValue(key("e1"))
        assertEquals("still", manager.localArtwork(key("e1"), ImageKind.PRIMARY)?.readText())
        assertNull(manager.localArtwork(key("e1"), ImageKind.BACKDROP))
        assertEquals("logo", manager.localArtwork(key("s1"), ImageKind.LOGO)?.readText())
        assertEquals("1", manager.subtitleFile(record, record.subtitles.single())?.readText())
        val group = manager.groups.value.getValue(key("s1"))
        assertEquals("Dogs", group.item.overview)
        assertNull(group.item.userData)

        // The series goes with its last episode.
        val groupFolder = File(temp.root, group.folder)
        assertTrue(groupFolder.isDirectory)
        manager.delete(key("e1"))
        assertTrue(manager.groups.value.isEmpty())
        assertFalse(groupFolder.exists())
    }

    @Test fun theFullItemReplacesATrimmedOneButNotTheRatingAnExtraWasLent() = world { manager ->
        val lent = MediaItem("x1", "Extra", JellyfinItemType.VIDEO, officialRating = "PG", ratingLentBy = "m1")
        transfer.extras = { _, _, _, _ ->
            DownloadExtras(item = lent.copy(officialRating = null, overview = "Full", userData = UserItemData(played = true)))
        }
        manager.enqueue(DownloadRequest(SERVER, lent, DownloadQuality.LOW))
        val item = manager.records.value.getValue(key("x1")).item
        assertEquals("Full", item.overview)
        assertEquals("PG", item.officialRating)
        assertNull(item.userData)
    }

    @Test fun artworkIsAskedForAgainOnceTheNetworkHasProvedItself() = world { manager ->
        var calls = 0
        transfer.extras = { _, folder, _, _ ->
            if (++calls == 1) DownloadExtras() else DownloadExtras(setOf("Primary")).also { File(folder, "art-primary").writeText("p") }
        }
        manager.enqueue(request("m1"))
        assertEquals(2, calls)
        assertNotNull(manager.localArtwork(key("m1"), ImageKind.PRIMARY))
        assertEquals(DownloadPhase.DONE, manager.phase("m1"))
    }

    // Launch

    @Test fun reconcileDropsDoneRecordsWhoseFileIsMissing() {
        seed("ghost", totalBytes = 10, contents = null)
        seed("real", totalBytes = 10)
        world { manager ->
            assertNull(manager.records.value[key("ghost")])
            assertEquals(DownloadPhase.DONE, manager.phase("real"))
            assertNull(onDisk("ghost"))
            assertNotNull(onDisk("real"))
        }
    }

    /** iOS marks these failed; here the queue simply carries on. */
    @Test fun aTransferTheProcessDiedInCarriesOn() {
        seed(
            record(movie("m1"), DownloadPhase.DOWNLOADING, 0.1, totalBytes = BODY.size.toLong()).copy(validator = "then"),
            partial = String(BODY.copyOf(7)),
        )
        transfer.fetch = { request ->
            assertEquals("then", request.validator)
            assertEquals(7L, request.partial.length())
            request.partial.appendBytes(BODY.copyOfRange(7, BODY.size))
            FetchResult(BODY.size.toLong(), BODY.size.toLong())
        }
        world { manager ->
            assertEquals(DownloadPhase.DONE, manager.phase("m1"))
            assertTrue(manager.localVideo(key("m1"))!!.readBytes().contentEquals(BODY))
        }
    }

    @Test fun aRestoredQueueKnowsHowFarItGot() {
        seed(record(movie("m1"), DownloadPhase.DOWNLOADING, 0.1, totalBytes = 10), partial = "12345")
        transfer.ready = { false }
        world { manager ->
            val record = manager.records.value.getValue(key("m1"))
            assertEquals(DownloadPhase.QUEUED, record.phase)
            assertEquals(0.5, record.progress, 0.001)
            assertEquals(5L, record.bytesWritten)
        }
    }

    @Test fun aFileThatLandedAsTheProcessDiedIsKept() {
        val record = record(movie("m1"), DownloadPhase.DOWNLOADING, totalBytes = BODY.size.toLong())
        seed(record)
        File(temp.root, record.folder).apply { mkdirs() }.resolve("video.mp4").writeBytes(BODY)
        world { manager ->
            assertEquals(DownloadPhase.DONE, manager.phase("m1"))
            assertTrue(transfer.planned.isEmpty())
        }
    }

    @Test fun reconcileKeepsFailedAndPausedRecordsForTheViewer() {
        seed(record(movie("bad"), DownloadPhase.FAILED))
        seed(record(movie("held"), DownloadPhase.PAUSED, 0.4), partial = "half")
        world { manager ->
            assertEquals(DownloadPhase.FAILED, manager.phase("bad"))
            assertEquals(DownloadPhase.PAUSED, manager.phase("held"))
            assertEquals(4L, manager.records.value[key("held")]?.bytesWritten)
            assertTrue(transfer.planned.isEmpty())
        }
    }

    @Test fun foldersNoRecordKnowsAreCleanedUp() {
        seed("m1", totalBytes = 10)
        val stray = File(temp.root, "vstray-1").apply { mkdirs() }
        File(stray, DownloadNames.PARTIAL).writeText("gigabytes")
        world { assertFalse(stray.exists()) }
    }

    @Test fun anUnreadableManifestCleansNothingUp() {
        val video = File(temp.root, "vstray-1").apply { mkdirs() }.resolve("video.mp4").apply { writeText("x") }
        store.manifestFile.mkdir()
        world { assertTrue(video.exists()) }
    }

    @Test fun nothingHappensBeforeStart() = runTest {
        seed("m1", totalBytes = 10)
        val world = launchManager(start = false)
        assertTrue(world.manager.records.value.isEmpty())
        world.manager.start()
        world.manager.awaitLoaded()
        assertEquals(DownloadPhase.DONE, world.manager.phase("m1"))
        world.manager.start()
        world.scope.cancel()
    }

    // Pause / resume

    @Test fun pauseQueuedRecordBecomesPausedAndPersists() = world { manager ->
        transfer.ready = { false }
        manager.enqueue(request("m1"))
        manager.pause(key("m1"))
        assertEquals(DownloadPhase.PAUSED, manager.phase("m1"))
        assertEquals(DownloadPhase.PAUSED, onDisk("m1")?.phase)
    }

    @Test fun pauseIgnoresDoneAndFailedRecords() {
        seed("done", totalBytes = 10)
        seed(record(movie("bad"), DownloadPhase.FAILED))
        world { manager ->
            manager.pause(key("done"))
            manager.pause(key("bad"))
            assertEquals(DownloadPhase.DONE, manager.phase("done"))
            assertEquals(DownloadPhase.FAILED, manager.phase("bad"))
        }
    }

    @Test fun pausingARunningTransferKeepsItsBytesAndResumeUsesThem() = world { manager ->
        transfer.fetch = { request ->
            request.onStart("then", 0, BODY.size.toLong())
            request.partial.writeBytes(BODY.copyOf(6))
            hang()
        }
        manager.enqueue(request("m1"))
        manager.pause(key("m1"))
        assertEquals(DownloadPhase.PAUSED, manager.phase("m1"))
        assertTrue(events.isEmpty())

        transfer.fetch = { request ->
            assertEquals(6L, request.partial.length())
            assertEquals("then", request.validator)
            request.partial.appendBytes(BODY.copyOfRange(6, BODY.size))
            FetchResult(BODY.size.toLong(), BODY.size.toLong())
        }
        assertTrue(manager.resume(key("m1"), requestedBy = "u2"))
        assertEquals(DownloadPhase.DONE, manager.phase("m1"))
        assertEquals("u2", manager.records.value[key("m1")]?.requestedBy)
    }

    @Test fun pausingLetsTheNextOneRun() = world { manager ->
        transfer.fetch = { request -> if (transfer.fetches.size == 1) hang() else request.write(BODY) }
        manager.enqueue(request("m1"))
        manager.enqueue(request("m2"))
        manager.pause(key("m1"))
        assertEquals(DownloadPhase.PAUSED, manager.phase("m1"))
        assertEquals(DownloadPhase.DONE, manager.phase("m2"))
    }

    @Test fun resumeOnlyActsOnPausedAndRetryOnlyOnFailed() {
        seed("m1", totalBytes = 10)
        seed(record(movie("bad"), DownloadPhase.FAILED))
        seed(record(movie("held"), DownloadPhase.PAUSED))
        world { manager ->
            assertFalse(manager.resume(key("m1")))
            assertFalse(manager.resume(key("never")))
            assertFalse(manager.resume(key("bad")))
            assertFalse(manager.retry(key("held")))
            assertTrue(manager.retry(key("bad")))
            assertTrue(manager.resume(key("held")))
            assertEquals(DownloadPhase.DONE, manager.phase("bad"))
        }
    }

    @Test fun aRetryKeepsItsBytesButAnotherQualityStartsOver() {
        seed(record(movie("m1"), DownloadPhase.PAUSED).copy(validator = "then"), partial = "half")
        transfer.ready = { false }
        world { manager ->
            val folder = manager.records.value.getValue(key("m1")).folder
            manager.enqueue(request("m1"))
            assertEquals(folder, manager.records.value[key("m1")]?.folder)
            assertEquals("then", manager.records.value[key("m1")]?.validator)
            manager.pause(key("m1"))
            manager.enqueue(request("m1", DownloadQuality.ORIGINAL))
            assertNotEquals(folder, manager.records.value[key("m1")]?.folder)
            assertNull(manager.records.value[key("m1")]?.validator)
            assertFalse(File(temp.root, folder).exists())
        }
    }

    @Test fun cancelPausedRecordRemovesRecordAndPartial() {
        val held = record(movie("m1"), DownloadPhase.PAUSED)
        seed(held, partial = "half")
        world { manager ->
            manager.delete(key("m1"))
            assertNull(manager.records.value[key("m1")])
            assertFalse(File(temp.root, held.folder).exists())
        }
    }

    // Ratings

    @Test fun ratingsFollowTheServerAndNothingElseDoes() {
        seed(record(movie("m1", rating = "G")))
        seed(record(episode("e1", "s1"), groupId = "s1", seriesRating = "TV-Y"))
        seed(record(MediaItem("x1", "Extra", JellyfinItemType.VIDEO, officialRating = "PG", ratingLentBy = "film")))
        seed(record(movie("m1", rating = "G"), server = "other").copy(folder = "vother-1"))
        listOf("vm1-1", "ve1-1", "vx1-1", "vother-1").forEach { File(temp.root, it).apply { mkdirs() }.resolve("video.mp4").writeText("x") }
        store.save(store.load().records.map { it.copy(fileName = "video.mp4") }, emptyList())
        world { manager ->
            manager.applyRatings(
                SERVER,
                listOf(movie("m1", name = "Renamed", rating = "R"), MediaItem("x1", "Extra", JellyfinItemType.VIDEO)),
                mapOf("s1" to "TV-MA"),
            )
            val records = manager.records.value
            assertEquals("R", records[key("m1")]?.item?.officialRating)
            assertEquals("Ocean Explorers", records[key("m1")]?.item?.name)
            assertEquals("TV-MA", records[key("e1")]?.seriesRating)
            assertEquals("an extra keeps the rating its title lent it", "PG", records[key("x1")]?.item?.officialRating)
            assertEquals("G", records[key("m1", "other")]?.item?.officialRating)

            // The title that lent it was re-rated: so is the extra.
            val film = movie("film", rating = "R")
            manager.applyRatings(SERVER, listOf(film, MediaItem("x1", "Extra", JellyfinItemType.VIDEO)), emptyMap())
            assertEquals("R", manager.records.value[key("x1")]?.item?.officialRating)
            manager.applyRatings(SERVER, listOf(movie("film")), emptyMap())
            assertNull(manager.records.value[key("x1")]?.item?.officialRating)
            // One of its own ends the loan.
            manager.applyRatings(SERVER, listOf(MediaItem("x1", "Extra", JellyfinItemType.VIDEO, officialRating = "G"), film), emptyMap())
            assertEquals("G", manager.records.value[key("x1")]?.item?.officialRating)
            assertNull(manager.records.value[key("x1")]?.item?.ratingLentBy)

            // A movie that lost its rating is unrated now, and hidden from kids.
            manager.applyRatings(SERVER, listOf(movie("m1")), emptyMap())
            assertNull(manager.records.value[key("m1")]?.item?.officialRating)
        }
    }

    @Test fun progressFromTheNetworkIsShownAndTheEndIsNot100UntilItIs() = world { manager ->
        transfer.fetch = { request ->
            request.onStart(null, 0, 100)
            request.onProgress(42, 100)
            hang()
        }
        manager.enqueue(request("m1"))
        val record = manager.records.value.getValue(key("m1"))
        assertEquals(0.42, record.progress, 0.001)
        assertEquals(42L, record.bytesWritten)
        assertEquals(100L, record.totalBytes)
    }

    // Review R: sign-ins, servers that fail, versions

    @Test fun aRefusedSignInWaitsAndIsTriedAgain() = world { manager ->
        transfer.fetch = { throw RefusedException(401) }
        manager.enqueue(request("m401"))
        advanceUntilIdle()
        assertEquals(DownloadPhase.QUEUED, manager.phase("m401"))
        // A 403 is about the sign-in only while nothing was described yet (R2: from the file, it is for good).
        for (status in listOf(401, 403)) {
            transfer.plan = { throw JellyfinException.Http(status) }
            manager.enqueue(request("m403"))
            advanceUntilIdle()
            assertEquals(DownloadPhase.QUEUED, manager.phase("m403"))
        }
        transfer.plan = { FakeTransfer.staticPlan(BODY.size.toLong()) }
        assertFalse(manager.isTransferring.value)
        assertTrue(events.isEmpty())
        transfer.fetch = { it.write(BODY) }
        manager.wake()
        advanceUntilIdle()
        assertEquals(DownloadPhase.DONE, manager.phase("m401"))
        assertEquals(DownloadPhase.DONE, manager.phase("m403"))
    }

    @Test fun aServerThatComesRoundInTimeIsNotAFailure() = world { manager ->
        transfer.fetch = { if (transfer.fetches.size < 3) throw RefusedException(503) else it.write(BODY) }
        manager.enqueue(request("m1"))
        advanceUntilIdle()
        assertEquals(DownloadPhase.DONE, manager.phase("m1"))
    }

    @Test fun aLasting5xxFailsWhereverItComesFrom() = world { manager ->
        // R2: 502 to 504 are a server that is away, so not those.
        transfer.plan = { throw JellyfinException.Http(500) }
        manager.enqueue(request("m1"))
        advanceUntilIdle()
        assertEquals(DownloadFailureReason.SERVER, manager.records.value[key("m1")]?.failureReason)
        assertTrue("it answered", transfer.unreachable.isEmpty())
    }

    @Test fun aTransferWhoseSignInIsGoneStopsWithItsBytesAndWaits() = world { manager ->
        transfer.fetch = { request ->
            request.onStart("then", 0, BODY.size.toLong())
            request.partial.writeBytes(BODY.copyOf(5))
            hang()
        }
        manager.enqueue(request("m1"))
        manager.recheck()
        assertEquals("its sign-in is still there", DownloadPhase.DOWNLOADING, manager.phase("m1"))
        transfer.ready = { false }
        manager.recheck()
        advanceUntilIdle()
        assertEquals(DownloadPhase.QUEUED, manager.phase("m1"))
        assertFalse(manager.isTransferring.value)
        transfer.ready = { true }
        transfer.fetch = { request ->
            assertEquals(5L, request.partial.length())
            request.partial.appendBytes(BODY.copyOfRange(5, BODY.size))
            FetchResult(BODY.size.toLong(), BODY.size.toLong())
        }
        manager.wake()
        advanceUntilIdle()
        assertEquals(DownloadPhase.DONE, manager.phase("m1"))
    }

    @Test fun theBytesAndSubtitlesOfAnotherVersionGo() {
        val old = record(movie("m1"), DownloadPhase.QUEUED, mediaSourceId = "v3d").copy(validator = "then")
        seed(old, partial = "half of 3D")
        val subtitle = File(temp.root, old.folder).resolve("sub-2.srt").apply { writeText("1") }
        transfer.plan = { staticPlan(BODY.size.toLong()).copy(mediaSourceId = null) }
        transfer.fetch = { request ->
            assertFalse(request.partial.exists())
            request.write(BODY)
        }
        world { manager ->
            assertEquals(DownloadPhase.DONE, manager.phase("m1"))
            assertTrue(manager.localVideo(key("m1"))!!.readBytes().contentEquals(BODY))
            assertFalse(subtitle.exists())
        }
    }

    @Test fun aGroupIsReRatedToo() {
        store.save(
            listOf(record(movie("m1", rating = "G"), groupId = "c1", fileName = "video.mp4")),
            listOf(SavedGroup(SERVER, MediaItem("c1", "Set", JellyfinItemType.BOX_SET, officialRating = "G"), "gc1-1")),
        )
        File(temp.root, "vm1-1").apply { mkdirs() }.resolve("video.mp4").writeText("x")
        world { manager ->
            manager.applyRatings(SERVER, listOf(MediaItem("c1", "Set", JellyfinItemType.BOX_SET, officialRating = "R")), emptyMap())
            assertEquals("R", manager.groups.value[key("c1")]?.item?.officialRating)
        }
    }

    @Test fun clearingEverythingAlsoClearsWhatNoManifestNames() {
        val film = File(temp.root, "vstray-1").apply { mkdirs() }.resolve("video.mp4").apply { writeText("x") }
        store.manifestFile.writeText("{{{")
        world { manager ->
            assertTrue(film.exists())
            manager.deleteAll()
            assertFalse(film.exists())
            manager.enqueue(request("m1"))
            assertTrue("and all is trusted again", store.load().trusted)
        }
    }
}
