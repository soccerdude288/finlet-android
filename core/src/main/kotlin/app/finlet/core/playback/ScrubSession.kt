package app.finlet.core.playback

import kotlin.math.max
import kotlin.math.min

/**
 * Remote scrubbing: presses move a pending position, and the player seeks
 * once, after the last press or on OK. Seeking on every press (or on every
 * repeat of a held key) flushes the buffers each time.
 *
 * Time is injected so the whole thing is testable.
 */
class ScrubSession {
    /** The pending position, or null when nothing is being scrubbed. */
    var targetSeconds: Double? = null
        private set
    val isActive: Boolean get() = targetSeconds != null

    private var presses = 0
    private var lastPressMs: Long? = null
    private var lastDirection = 0

    /**
     * One press (or one repeat of a held key) to the left (-1) or right (+1).
     * Returns the pending position, or null when there is nothing to scrub.
     */
    fun press(
        direction: Int,
        isRepeat: Boolean,
        nowMs: Long,
        positionSeconds: Double,
        durationSeconds: Double,
    ): Double? {
        if (durationSeconds <= 0) return null
        val sinceLast = lastPressMs?.let { nowMs - it }
        // A held key repeats ~20 times a second; taking every one would climb
        // the whole ladder in a second.
        if (isRepeat && sinceLast != null && sinceLast < REPEAT_INTERVAL_MS) return targetSeconds
        val continues = sinceLast != null &&
            ScrubMath.tvLadderContinues(direction == lastDirection, sinceLast / 1000.0)
        presses = if (continues) presses + 1 else 0
        lastDirection = direction
        lastPressMs = nowMs
        val step = min(ScrubMath.tvScrubStep(presses), maxStep(durationSeconds))
        val from = targetSeconds ?: positionSeconds
        val target = (from + direction * step).coerceIn(0.0, max(0.0, durationSeconds - 1))
        targetSeconds = target
        return target
    }

    /** Takes the pending position; the caller seeks to it. */
    fun commit(): Double? = targetSeconds.also { targetSeconds = null }

    /** Drops the pending position; playback never moved. */
    fun cancel() {
        targetSeconds = null
        presses = 0
        lastPressMs = null
    }

    companion object {
        /** How long after the last press the host commits. */
        const val COMMIT_DELAY_MS = 600L
        const val REPEAT_INTERVAL_MS = 150L

        /** A 5-minute step would cross a whole short episode in one press. */
        fun maxStep(durationSeconds: Double): Double =
            max(ScrubMath.tvScrubSteps.first(), durationSeconds * 0.05)
    }
}
