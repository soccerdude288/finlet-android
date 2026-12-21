package app.finlet.core.playback

import app.finlet.core.jellyfin.BitrateLadder
import app.finlet.core.jellyfin.DeviceProfile
import app.finlet.core.jellyfin.StreamQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports `testWithoutDirectPlay…`, `testServerStreamOnly…` and the bitrate tests (Swift repo). */
class StreamOverridesTest {
    private val factory: (Int) -> DeviceProfile = { DeviceProfile.finlet(maxStreamingBitrate = it) }
    private val auto = StreamQuality.AUTO.maxBitrate

    @Test
    fun withoutDirectPlayKeepsEverythingElse() {
        val full = DeviceProfile.finlet(maxStreamingBitrate = 42)
        val stripped = full.withoutDirectPlay()
        assertTrue(stripped.directPlayProfiles.isEmpty())
        assertEquals(full.transcodingProfiles, stripped.transcodingProfiles)
        assertEquals(full.codecProfiles, stripped.codecProfiles)
        assertEquals(full.subtitleProfiles, stripped.subtitleProfiles)
        assertEquals(42, stripped.maxStreamingBitrate)
    }

    @Test
    fun untouchedTitleGetsTheFullProfileAtTheSetting() {
        val overrides = StreamOverrides()
        assertEquals(factory(auto), overrides.profile("m1", auto, factory))
    }

    @Test
    fun directPlayRejectionFallsBackOnceAndSticksForTheTitle() {
        val overrides = StreamOverrides()
        assertTrue(overrides.noteDirectPlayRejected("m1", "DirectPlay"))
        assertTrue(overrides.profile("m1", auto, factory).directPlayProfiles.isEmpty())
        assertFalse("a second failure is a real error", overrides.noteDirectPlayRejected("m1", "DirectPlay"))
        assertTrue("track switches keep the server stream", overrides.profile("m1", auto, factory).directPlayProfiles.isEmpty())
    }

    @Test
    fun serverStreamFailuresDoNotFallBack() {
        val overrides = StreamOverrides()
        assertFalse(overrides.noteDirectPlayRejected("m1", "Transcode"))
        assertFalse(overrides.noteDirectPlayRejected("m1", "DirectStream"))
        assertFalse(overrides.noteDirectPlayRejected("m1", null))
        assertFalse(overrides.profile("m1", auto, factory).directPlayProfiles.isEmpty())
    }

    @Test
    fun anotherTitleStartsClean() {
        val overrides = StreamOverrides()
        overrides.noteDirectPlayRejected("m1", "DirectPlay")
        overrides.stepDown("m1", auto)
        val next = overrides.profile("m2", auto, factory)
        assertFalse(next.directPlayProfiles.isEmpty())
        assertEquals(auto, next.maxStreamingBitrate)
    }

    @Test
    fun stepDownWalksTheLadderAndKeepsDirectPlay() {
        val overrides = StreamOverrides()
        assertEquals(auto to 40_000_000, overrides.stepDown("m1", auto))
        assertEquals(40_000_000 to 20_000_000, overrides.stepDown("m1", auto))
        val capped = overrides.profile("m1", auto, factory)
        assertEquals(20_000_000, capped.maxStreamingBitrate)
        assertFalse(capped.directPlayProfiles.isEmpty())
        overrides.stepDown("m1", auto)
        overrides.stepDown("m1", auto)
        assertNull("the bottom rung stays put", overrides.stepDown("m1", auto))
        assertEquals(4_000_000, overrides.profile("m1", auto, factory).maxStreamingBitrate)
    }

    @Test
    fun capNeverRaisesTheSetting() {
        val overrides = StreamOverrides()
        overrides.stepDown("m1", auto) // cap 40
        val dataSaver = StreamQuality.DATA_SAVER.maxBitrate
        assertEquals(dataSaver, overrides.profile("m1", dataSaver, factory).maxStreamingBitrate)
    }

    @Test
    fun bitrateLadderStepsDownAndStopsAtTheBottom() {
        assertEquals(40_000_000, BitrateLadder.stepDown(StreamQuality.AUTO.maxBitrate))
        assertEquals(20_000_000, BitrateLadder.stepDown(40_000_000))
        assertEquals(10_000_000, BitrateLadder.stepDown(StreamQuality.HIGH.maxBitrate))
        assertNull(BitrateLadder.stepDown(4_000_000))
    }
}
