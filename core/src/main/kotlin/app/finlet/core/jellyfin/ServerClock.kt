package app.finlet.core.jellyfin

import kotlin.math.abs

/**
 * What time it is on the server, whatever this TV's own clock says: the Date
 * header of its answers, carried forward on a clock that never jumps. Until it
 * has answered, this TV's clock and how far that was off when it last did.
 *
 * Good to a second or two. Everything a position is compared by is in this
 * time, the server's `LastPlayedDate` being in it already.
 */
class ServerClock(
    private val wall: () -> Long = System::currentTimeMillis,
    /** Milliseconds that only ever go forward, at their own pace. */
    val elapsed: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class Anchor(val server: Long, val elapsed: Long)

    private val lock = Any()
    private var anchor: Anchor? = null
    private var offset = 0L

    /** Server time minus this TV's, to be kept for the next run. */
    val offsetMillis: Long get() = synchronized(lock) { offset }

    /** Told again when the clocks turn out to differ by something else. */
    var onOffsetChanged: (Long) -> Unit = {}

    fun now(): Long = synchronized(lock) {
        anchor?.let { it.server + (elapsed() - it.elapsed) } ?: (wall() + offset)
    }

    /** Another server, or a new run: nothing heard yet, and [offsetMillis] from last time. */
    fun reset(offsetMillis: Long = 0) = synchronized(lock) {
        anchor = null
        offset = offsetMillis
    }

    /** An answer dated [serverMillis] to a request sent at [sentAt] ([elapsed]). */
    fun note(serverMillis: Long, sentAt: Long) {
        val changed = synchronized(lock) {
            val received = elapsed()
            // It was made somewhere in between; too long in between says nothing.
            if (received - sentAt !in 0..MAX_ROUND_TRIP_MILLIS) return
            val midway = sentAt + (received - sentAt) / 2
            // The header has whole seconds, cut off.
            anchor = Anchor(serverMillis + HALF_SECOND, midway)
            val next = serverMillis + HALF_SECOND - (wall() - (received - midway))
            (abs(next - offset) > NOTEWORTHY_MILLIS).also { if (it) offset = next }
        }
        if (changed) onOffsetChanged(offsetMillis)
    }

    private companion object {
        const val MAX_ROUND_TRIP_MILLIS = 4_000L
        const val HALF_SECOND = 500L
        const val NOTEWORTHY_MILLIS = 2_000L
    }
}
