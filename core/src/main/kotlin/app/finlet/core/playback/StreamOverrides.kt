package app.finlet.core.playback

import app.finlet.core.jellyfin.BitrateLadder
import app.finlet.core.jellyfin.DeviceProfile

/**
 * Per-title changes to what the player asks the server for, held for one
 * title and forgotten when another one resolves. Two rules from the Swift
 * repo's `PlayerModel`:
 *
 * - **Direct-play fallback** (112036b): when the device rejects a
 *   direct-played file, ask once more with direct play removed, so the
 *   server remuxes or transcodes. Later resolves of that title (track
 *   switches, fresh resolves) stay on the server stream.
 * - **Bitrate step-down** (0862aa5): each watchdog fresh resolve asks for
 *   one [BitrateLadder] rung less, never above the quality setting.
 */
class StreamOverrides {
    private var itemId: String? = null

    var serverStreamOnly: Boolean = false
        private set

    /** Stream cap below the quality setting; null = the setting. */
    var bitrateCap: Int? = null
        private set

    /** Forgets the overrides when [id] is a different title. */
    private fun scopeTo(id: String) {
        if (id == itemId) return
        itemId = id
        serverStreamOnly = false
        bitrateCap = null
    }

    /**
     * The device profile to send for [id]: [factory] at the capped bitrate,
     * minus direct play after a rejection. [settingBitrate] is the user's
     * quality setting; a cap never raises it.
     */
    fun profile(id: String, settingBitrate: Int, factory: (Int) -> DeviceProfile): DeviceProfile {
        scopeTo(id)
        val bitrate = minOf(bitrateCap ?: settingBitrate, settingBitrate)
        val built = factory(bitrate)
        return if (serverStreamOnly) built.withoutDirectPlay() else built
    }

    /**
     * The player failed to decode a file. Returns true when that should
     * re-resolve as a server stream: the failing method was direct play,
     * and this title hasn't fallen back yet (a second failure is a real
     * error, not a decoder mismatch).
     */
    fun noteDirectPlayRejected(id: String, playMethod: String?): Boolean {
        scopeTo(id)
        if (playMethod != DIRECT_PLAY || serverStreamOnly) return false
        serverStreamOnly = true
        return true
    }

    /**
     * A stall bad enough for a fresh resolve: drop one rung below the
     * current cap. Returns the old and new caps, or null at the bottom rung.
     */
    fun stepDown(id: String, settingBitrate: Int): Pair<Int, Int>? {
        scopeTo(id)
        val current = bitrateCap ?: settingBitrate
        val next = BitrateLadder.stepDown(current) ?: return null
        bitrateCap = next
        return current to next
    }

    companion object {
        /** `PlaybackReportContext.playMethod` for a direct-played file. */
        const val DIRECT_PLAY = "DirectPlay"
    }
}
