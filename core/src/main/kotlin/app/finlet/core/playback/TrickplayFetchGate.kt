package app.finlet.core.playback

/**
 * Trickplay tile sheets must not contend with first-frame decode — the fork
 * waits until the player is ready (AVPlayerItem status / Media3 STATE_READY)
 * before fetching scrub stills. Pure gate so the rule is unit-testable.
 */
object TrickplayFetchGate {
    /** True once the host has seen a ready/first-frame signal for this item. */
    fun mayFetch(firstFrameSeen: Boolean): Boolean = firstFrameSeen
}
