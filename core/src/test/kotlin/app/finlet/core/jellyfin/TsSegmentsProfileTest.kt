package app.finlet.core.jellyfin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TsSegmentsProfileTest {
    private val base = DeviceProfile.finlet()
    private val android = DeviceProfile.tsSegmentsOnly(base)

    @Test
    fun everyHlsProfileUsesTsSegments() {
        assertTrue(android.transcodingProfiles.isNotEmpty())
        assertTrue(android.transcodingProfiles.all { it.container == "ts" && it.protocolName == "hls" })
    }

    @Test
    fun tsProfileStillLetsTheServerCopyHevcAndH264() {
        val profile = android.transcodingProfiles.first()
        assertEquals(DeviceProfile.HLS_VIDEO_CODECS, profile.videoCodec)
        assertEquals(true, profile.breakOnNonKeyFrames)
    }

    @Test
    fun directPlayAndCodecProfilesAreUntouched() {
        assertEquals(base.directPlayProfiles, android.directPlayProfiles)
        assertEquals(base.codecProfiles, android.codecProfiles)
        assertEquals(base.maxStreamingBitrate, android.maxStreamingBitrate)
    }
}
