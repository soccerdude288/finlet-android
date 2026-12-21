package app.finlet.core.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports the download half of ContentCacheTests, and the storage rules of this port. */
class DownloadEstimatesTest {
    private val anchormanTicks = 109L * 60 * 10_000_000
    private val anchormanBytes = 1_610_000_000L
    private val twoHours = 7200L * 10_000_000

    @Test fun estimateIsCappedAtTheSourceSize() {
        assertEquals(anchormanBytes, DownloadEstimates.transcode(12_000_000, 109 * 60.0, anchormanBytes))
    }

    @Test fun aHigherBitrateSourceStillProjectsBelowItself() {
        assertEquals(3_600_000_000L, DownloadEstimates.transcode(4_000_000, 7200.0, 22_500_000_000))
    }

    @Test fun withoutASourceSizeTheProjectionStands() {
        assertEquals(50_000_000L, DownloadEstimates.transcode(4_000_000, 100.0, null))
    }

    @Test fun lowEstimateIncludesAudio() {
        val actual = (998_000 + 272_000) / 8.0 * 6289.3
        val estimate = DownloadEstimates.transcode(DownloadQuality.LOW.estimatedBitrate, 6289.3, 2_704_471_888)
        assertEquals(actual, estimate.toDouble(), actual * 0.05)
    }

    @Test fun originalIsTheSourceAndNothingElseIsKnownWithoutARuntime() {
        assertEquals(5L, DownloadEstimates.estimate(null, DownloadQuality.ORIGINAL, 5))
        assertNull(DownloadEstimates.estimate(null, DownloadQuality.LOW, 5))
        assertNull(DownloadEstimates.estimate(twoHours, DownloadQuality.ORIGINAL, null))
    }

    @Test fun onlyTiersThatShrinkTheFileAreOffered() {
        fun offered(size: Long) = DownloadEstimates.offeredQualities(twoHours, size)
        assertEquals(
            listOf(DownloadQuality.ORIGINAL, DownloadQuality.LOW),
            DownloadEstimates.offeredQualities(anchormanTicks, anchormanBytes),
        )
        assertEquals(DownloadQuality.entries, offered(22_500_000_000))
        assertEquals(listOf(DownloadQuality.ORIGINAL, DownloadQuality.STANDARD, DownloadQuality.LOW), offered(5_400_000_000))
        assertEquals(listOf(DownloadQuality.ORIGINAL, DownloadQuality.LOW), offered(1_620_000_000))
        assertNull(DownloadEstimates.onlyOriginalNote(offered(1_620_000_000)))
        assertEquals(listOf(DownloadQuality.ORIGINAL), offered(450_000_000))
        assertNotNull(DownloadEstimates.onlyOriginalNote(offered(450_000_000)))
    }

    @Test fun unknownSourceOffersEverything() {
        assertEquals(DownloadQuality.entries, DownloadEstimates.offeredQualities(null, 1))
        assertEquals(DownloadQuality.entries, DownloadEstimates.offeredQualities(1, null))
    }

    // Storage

    @Test fun aSaveLeavesTheReserveAlone() {
        val free = StorageBudget.RESERVE_BYTES + 100
        assertTrue(StorageBudget.fits(100, free))
        assertFalse(StorageBudget.fits(101, free))
        assertFalse("already promised to the queue", StorageBudget.fits(100, free, committed = 1))
        assertFalse(StorageBudget.fits(1, 10))
        assertTrue("free space unknown", StorageBudget.fits(Long.MAX_VALUE, null))
    }

    @Test fun writingStopsAtTheReserve() {
        assertTrue(StorageBudget.mayWrite(StorageBudget.RESERVE_BYTES))
        assertFalse(StorageBudget.mayWrite(StorageBudget.RESERVE_BYTES - 1))
        assertTrue(StorageBudget.mayWrite(null))
    }

    @Test fun whatIsPromisedIsWhatIsLeftToWrite() {
        val record = record(movie("m"), DownloadPhase.DOWNLOADING, totalBytes = 100).copy(bytesWritten = 30)
        assertEquals(70L, StorageBudget.remaining(record))
        assertEquals(50L, StorageBudget.remaining(record.copy(totalBytes = null, estimatedBytes = 80)))
        assertEquals(0L, StorageBudget.remaining(record.copy(phase = DownloadPhase.DONE)))
        assertEquals(0L, StorageBudget.remaining(record.copy(phase = DownloadPhase.FAILED)))
        assertEquals("an estimate that was too low", 0L, StorageBudget.remaining(record.copy(bytesWritten = 120)))
    }

    @Test fun storageErrorsAreFoundHoweverDeep() {
        assertTrue(isStorageError(java.io.IOException("write failed: ENOSPC (No space left on device)")))
        assertTrue(isStorageError(RuntimeException(java.io.IOException(java.io.IOException("No space left on device")))))
        assertTrue(isStorageError(NoSpaceException()))
        assertFalse(isStorageError(java.io.IOException("Connection reset")))
        assertFalse(isStorageError(java.net.SocketTimeoutException()))
    }

    @Test fun progressIsReportedInSteps() {
        var now = 0L
        val throttle = ProgressThrottle { now }
        assertTrue(throttle.shouldReport(0.0))
        assertFalse(throttle.shouldReport(0.001))
        assertTrue(throttle.shouldReport(0.006))
        assertFalse(throttle.shouldReport(0.007))
        now += 250
        assertTrue(throttle.shouldReport(0.0071))
        assertTrue("the end is always reported", throttle.shouldReport(1.0))
    }

    // Names

    @Test fun nothingFromTheServerReachesAPath() {
        val folder = DownloadNames.folder("../../srv", "../../../etc/passwd", 7)
        assertEquals(folder, DownloadNames.checked(folder))
        assertFalse('/' in folder || '.' in folder)
        assertEquals("video.mkv", DownloadNames.video("MKV"))
        assertEquals("video.bin", DownloadNames.video("mp4/../../x"))
        assertEquals("video.bin", DownloadNames.video(null))
        assertNull(DownloadNames.subtitle(1, "srt/../../x"))
        assertNull(DownloadNames.subtitle(-1, "srt"))
        assertEquals("sub-3.srt", DownloadNames.subtitle(3, "srt"))
        for (bad in listOf("..", ".", "", "a/b", "a\\b", "/abs", "a..b", "x\u0000", null)) {
            assertNull("$bad", DownloadNames.checked(bad))
        }
    }

    @Test fun twoServersNeverShareAFolderAndAReSaveGetsItsOwn() {
        assertFalse(DownloadNames.folder("a", "x", 1) == DownloadNames.folder("b", "x", 1))
        assertFalse(DownloadNames.folder("a", "x", 1) == DownloadNames.folder("a", "x", 2))
        assertFalse(DownloadNames.folder("a", "bx", 1) == DownloadNames.folder("ab", "x", 1))
    }
}
