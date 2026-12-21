package app.finlet.android.playback

import androidx.media3.common.PlaybackException
import app.finlet.core.jellyfin.JellyfinException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PlaybackTroubleTest {

    @Test fun playerErrorsAreNamed() {
        val expected = mapOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED to TroubleKind.NETWORK,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT to TroubleKind.NETWORK,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED to TroubleKind.NETWORK,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS to TroubleKind.SERVER,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND to TroubleKind.SERVER,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE to TroubleKind.SERVER,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION to TroubleKind.SERVER,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE to TroubleKind.SERVER,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED to TroubleKind.FORMAT,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED to TroubleKind.FORMAT,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED to TroubleKind.FORMAT,
            PlaybackException.ERROR_CODE_UNSPECIFIED to TroubleKind.STALLED,
        )
        for ((code, kind) in expected) assertEquals("code $code", kind, TroubleKind.ofPlayerError(code))
        assertFalse(TroubleKind.isDecodeOrFormat(PlaybackException.ERROR_CODE_DRM_UNSPECIFIED))
    }

    @Test fun resolveFailuresAreNamed() {
        assertEquals(TroubleKind.NETWORK, TroubleKind.ofResolveFailure(IOException("refused")))
        assertEquals(TroubleKind.NETWORK, TroubleKind.ofResolveFailure(JellyfinException.NotConnected()))
        assertEquals(TroubleKind.SERVER, TroubleKind.ofResolveFailure(JellyfinException.Http(500)))
        assertEquals(TroubleKind.SERVER, TroubleKind.ofResolveFailure(IllegalStateException("no media source")))
    }

    @Test fun everyKindSpeaksToKidsAndGrownUps() {
        for (kind in TroubleKind.entries) {
            assertTrue(TroubleCopy.title(kind, kid = true).isNotEmpty())
            assertTrue(TroubleCopy.title(kind, kid = false).isNotEmpty())
            assertTrue(TroubleCopy.message(kind).isNotEmpty())
        }
        assertEquals("Couldn't reach the server — check the connection", TroubleCopy.title(TroubleKind.NETWORK, kid = false))
    }

    @Test fun aNetworkRetryPreparesOnceThenAsksForANewSession() {
        val planner = RetryPlanner()
        fun plan() = planner.plan(TroubleKind.NETWORK, hostChanged = false, playerFailed = true)
        assertEquals(RetryPlanner.Plan.PREPARE, plan())
        assertEquals(RetryPlanner.Plan.FRESH_RESOLVE, plan())
        // Real playback earns the cheap retry back.
        repeat(RetryPlanner.PROGRESS_TICKS) { planner.noteTick(playing = true) }
        assertEquals(RetryPlanner.Plan.PREPARE, plan())
    }

    @Test fun onlyAFailedPlayerOnTheSameHostIsPrepared() {
        assertEquals(RetryPlanner.Plan.FRESH_RESOLVE, RetryPlanner().plan(TroubleKind.NETWORK, hostChanged = true, playerFailed = true))
        assertEquals(RetryPlanner.Plan.FRESH_RESOLVE, RetryPlanner().plan(TroubleKind.NETWORK, hostChanged = false, playerFailed = false))
        for (kind in listOf(TroubleKind.SERVER, TroubleKind.FORMAT, TroubleKind.STALLED)) {
            assertEquals(RetryPlanner.Plan.FRESH_RESOLVE, RetryPlanner().plan(kind, hostChanged = false, playerFailed = true))
        }
    }

    @Test fun automaticRetriesBackOffAndGiveUp() {
        val planner = RetryPlanner()
        assertEquals(3_000L, planner.autoDelayMs())
        assertTrue(planner.retriesWhileReachable(TroubleKind.NETWORK))
        assertFalse("a stall with the server up is not fixed by asking again", planner.retriesWhileReachable(TroubleKind.STALLED))
        repeat(RetryPlanner.MAX_AUTO_RETRIES) { planner.noteAutoRetry() }
        assertEquals(30_000L, planner.autoDelayMs())
        assertFalse(planner.retriesWhileReachable(TroubleKind.NETWORK))
        planner.noteTick(playing = true)
        planner.noteTick(playing = false)
        assertFalse("a flicker is not recovery", planner.retriesWhileReachable(TroubleKind.NETWORK))
        repeat(RetryPlanner.PROGRESS_TICKS) { planner.noteTick(playing = true) }
        assertTrue(planner.retriesWhileReachable(TroubleKind.NETWORK))
        assertEquals(3_000L, planner.autoDelayMs())
    }

    @Test fun aKindOfTrackNobodyCanDecodeIsTrouble() {
        fun of(video: Boolean?, audio: Boolean?) = TroubleKind.ofTracks(
            hasVideo = video != null, canVideo = video == true, hasAudio = audio != null, canAudio = audio == true,
        )
        assertEquals(null, of(video = true, audio = true))
        assertEquals("not loaded yet", null, of(video = null, audio = null))
        assertEquals("a silent film", null, of(video = true, audio = null))
        assertEquals(TroubleKind.NO_SOUND, of(video = true, audio = false))
        assertEquals(TroubleKind.NO_PICTURE, of(video = false, audio = true))
        assertTrue(TroubleKind.NO_SOUND.isFormat && TroubleKind.NO_PICTURE.isFormat && !TroubleKind.NETWORK.isFormat)
    }
}
