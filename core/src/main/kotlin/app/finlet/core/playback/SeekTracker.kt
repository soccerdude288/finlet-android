package app.finlet.core.playback

/**
 * Whether a seek is in flight, for the watchdog's hold-fire flag. A seek ends
 * when the player is ready again. It also ends on an error, on a seek issued
 * to a player that is not loading anything (a READY would never come), and
 * after [TIMEOUT_SECONDS]: a seek into a dead network is a stall like any
 * other and must not keep the watchdog quiet for ever.
 */
class SeekTracker {
    private var startedAt: Double? = null

    fun seekIssued(now: Double, playerIdle: Boolean) {
        startedAt = if (playerIdle) null else now
    }

    fun playerReady() {
        startedAt = null
    }

    fun playerFailed() {
        startedAt = null
    }

    fun inSeek(now: Double): Boolean =
        startedAt?.let { now - it < TIMEOUT_SECONDS } == true

    companion object {
        const val TIMEOUT_SECONDS = 10.0
    }
}
