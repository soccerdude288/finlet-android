package app.finlet.core.playback

import kotlin.math.abs

/**
 * Grown-up player speed choices. Raw value is the ExoPlayer /
 * AVPlayer rate; persisted per profile via [PersistenceKeys.PLAYBACK_RATE].
 */
enum class PlaybackSpeed(val rate: Double) {
    THREE_QUARTERS(0.75),
    NORMAL(1.0),
    ONE_AND_QUARTER(1.25),
    ONE_AND_HALF(1.5),
    DOUBLE(2.0),
    ;

    /** "0.75×" / "1×" / "1.5×" — trailing zeros dropped. */
    val displayName: String
        get() {
            val value = if (rate == rate.toInt().toDouble()) {
                rate.toInt().toString()
            } else {
                rate.toString()
            }
            return "${value}×"
        }

    companion object {
        fun closest(to: Double): PlaybackSpeed =
            entries.minByOrNull { abs(it.rate - to) } ?: NORMAL
    }
}
