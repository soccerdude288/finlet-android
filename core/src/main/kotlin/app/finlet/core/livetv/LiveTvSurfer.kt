package app.finlet.core.livetv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Channel up and down. The banner follows every press; the tune waits until
 * the presses stop, so flicking past five channels opens one tuner.
 */
class LiveTvSurfer(
    private val scope: CoroutineScope,
    private val channels: () -> List<LiveTvChannel>,
    private val currentId: () -> String?,
    private val tune: (LiveTvChannel) -> Unit,
) {
    companion object {
        const val SETTLE_MILLIS = 900L
    }

    private val mutablePending = MutableStateFlow<LiveTvChannel?>(null)

    /** The channel landed on but not yet tuned. */
    val pending: StateFlow<LiveTvChannel?> = mutablePending.asStateFlow()
    private var job: Job? = null

    /** False when there is nowhere to go. */
    fun step(delta: Int): Boolean {
        val from = pending.value?.id ?: currentId()
        val target = LiveTvChannelStep.channel(from, delta, channels()) ?: return false
        mutablePending.value = target
        job?.cancel()
        job = scope.launch {
            delay(SETTLE_MILLIS)
            commit()
        }
        return true
    }

    /** Tunes the pending channel now. False with none pending. */
    fun commit(): Boolean {
        val target = pending.value ?: return false
        cancel()
        tune(target)
        return true
    }

    fun cancel() {
        job?.cancel()
        job = null
        mutablePending.value = null
    }
}
