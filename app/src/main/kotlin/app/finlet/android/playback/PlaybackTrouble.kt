package app.finlet.android.playback

import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.MediaItem
import java.io.IOException

/** Why playback stopped, as the viewer needs to know it. */
enum class TroubleKind {
    /** The server could not be reached. Recovers by itself when it can be. */
    NETWORK,

    /** The server answered, but not with the video. */
    SERVER,

    /** This device cannot play the file. */
    FORMAT,

    /** It can, but not its sound. */
    NO_SOUND,

    /** It can, but not its picture. */
    NO_PICTURE,

    /** The watchdog ran out of things to try. */
    STALLED,
    ;

    /** The rest of the file plays: the viewer may take it as it is. */
    val canCarryOn: Boolean get() = this == NO_SOUND || this == NO_PICTURE

    /** The file itself is the trouble: waiting for the server changes nothing. */
    val isFormat: Boolean get() = this == FORMAT || this == NO_SOUND || this == NO_PICTURE

    companion object {
        /**
         * What of a file nobody would hear or see: a kind of track it has, with
         * none of it this device can decode. The player skips those without a
         * word and plays on, silent or black.
         */
        fun ofTracks(hasVideo: Boolean, canVideo: Boolean, hasAudio: Boolean, canAudio: Boolean): TroubleKind? = when {
            // Nothing at all is left to play.
            hasVideo && !canVideo && !canAudio -> FORMAT
            hasVideo && !canVideo -> NO_PICTURE
            hasAudio && !canAudio -> NO_SOUND
            else -> null
        }

        // androidx.media3.common.PlaybackException ranges, as plain numbers:
        // the class itself cannot be built in a JVM test.
        private const val IO_FIRST = 2000
        private const val IO_LAST = 2999
        private const val IO_INVALID_CONTENT_TYPE = 2003
        private const val IO_BAD_HTTP_STATUS = 2004
        private const val IO_FILE_NOT_FOUND = 2005
        private const val IO_NO_PERMISSION = 2006
        private const val IO_POSITION_OUT_OF_RANGE = 2008

        /** Classifies an ExoPlayer error code. */
        fun ofPlayerError(errorCode: Int): TroubleKind = when {
            isDecodeOrFormat(errorCode) -> FORMAT
            errorCode == IO_INVALID_CONTENT_TYPE || errorCode == IO_BAD_HTTP_STATUS ||
                errorCode == IO_FILE_NOT_FOUND || errorCode == IO_NO_PERMISSION ||
                errorCode == IO_POSITION_OUT_OF_RANGE -> SERVER
            errorCode in IO_FIRST..IO_LAST -> NETWORK
            else -> STALLED
        }

        /**
         * Parsing (3xxx), decoding (4xxx) and audio-sink (5xxx) failures: the
         * file reached the device and the device could not play it.
         */
        fun isDecodeOrFormat(errorCode: Int): Boolean = errorCode in 3000..5999

        /** Classifies a failure to get a stream out of the server at all. */
        fun ofResolveFailure(error: Throwable): TroubleKind = when (error) {
            is JellyfinException.NotConnected, is JellyfinException.InvalidUrl -> NETWORK
            is JellyfinException -> SERVER
            is IOException -> NETWORK
            // "The server offered no media source", "No playable episode".
            is IllegalStateException -> SERVER
            else -> NETWORK
        }
    }
}

/** [item] is set when the trouble is about STARTING that title, not the one on screen. */
data class PlaybackTrouble(val kind: TroubleKind, val item: MediaItem? = null)

/** The panel's words (the shared `AppCopy` strings). */
object TroubleCopy {
    fun title(kind: TroubleKind, kid: Boolean): String = when (kind) {
        TroubleKind.NETWORK ->
            if (kid) "We couldn't play this one — is the wifi okay?"
            else "Couldn't reach the server — check the connection"
        TroubleKind.SERVER ->
            if (kid) "This one doesn't want to play right now — try another!"
            else "The server couldn't send this video"
        TroubleKind.NO_SOUND -> if (kid) "This one has no sound on this TV" else "This TV can't play this video's sound"
        TroubleKind.NO_PICTURE -> if (kid) "This one has no picture on this TV" else "This TV can't show this video's picture"
        TroubleKind.FORMAT ->
            if (kid) "This one doesn't want to play right now — try another!"
            else "This video couldn't be played"
        TroubleKind.STALLED -> "Your show got stuck — is the wifi okay?"
    }

    fun message(kind: TroubleKind): String = when (kind) {
        TroubleKind.NETWORK -> "It will start again by itself when the connection is back."
        TroubleKind.SERVER -> "Try again in a moment, or go back and pick something else."
        TroubleKind.FORMAT -> "This TV can't play the file."
        TroubleKind.NO_SOUND, TroubleKind.NO_PICTURE ->
            "The saved copy is a kind this TV can't decode. It will play when your server is there to convert it."
        TroubleKind.STALLED -> "Try again, or come back to it later."
    }

    /** What playing it regardless is called; null when there is nothing to play. */
    fun carryOn(kind: TroubleKind): String? = when (kind) {
        TroubleKind.NO_SOUND -> "Watch without sound"
        TroubleKind.NO_PICTURE -> "Listen without picture"
        else -> null
    }
}

/**
 * How to recover, and how patiently. Retry first re-prepares the same stream
 * (a server that came back serves it as before); when that has already
 * failed, or the address changed, or the stream itself is the problem, it
 * asks the server for a new session.
 */
class RetryPlanner {
    enum class Plan { PREPARE, FRESH_RESOLVE }

    private var prepared = false
    private var autoRetries = 0
    private var playingTicks = 0

    fun plan(kind: TroubleKind, hostChanged: Boolean, playerFailed: Boolean): Plan {
        if (kind != TroubleKind.NETWORK || hostChanged || !playerFailed || prepared) return Plan.FRESH_RESOLVE
        prepared = true
        return Plan.PREPARE
    }

    fun noteAutoRetry() {
        autoRetries += 1
    }

    /** Wait before the next reachability check; grows as automatic retries fail. */
    fun autoDelayMs(): Long = AUTO_DELAYS_MS[autoRetries.coerceAtMost(AUTO_DELAYS_MS.lastIndex)]

    /**
     * Whether a reachable server is reason enough to retry by itself. A
     * network error is, until retrying has failed [MAX_AUTO_RETRIES] times
     * running; after that, and for a stall or a server error, the server
     * must first be seen to go away and come back.
     */
    fun retriesWhileReachable(kind: TroubleKind): Boolean =
        kind == TroubleKind.NETWORK && autoRetries < MAX_AUTO_RETRIES

    /** One ~1 s observation; real playback forgives earlier failures. */
    fun noteTick(playing: Boolean) {
        playingTicks = if (playing) playingTicks + 1 else 0
        if (playingTicks >= PROGRESS_TICKS) {
            prepared = false
            autoRetries = 0
        }
    }

    companion object {
        val AUTO_DELAYS_MS = listOf(3_000L, 5_000L, 10_000L, 20_000L, 30_000L)
        const val MAX_AUTO_RETRIES = 6
        const val PROGRESS_TICKS = 5
    }
}
