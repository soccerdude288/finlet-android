package app.finlet.android.ui.store

import android.view.Choreographer
import app.finlet.core.store.StoreController
import app.finlet.core.store.StoreEvent
import app.finlet.core.store.StoreKey
import app.finlet.core.store.StoreMode
import app.finlet.store3d.StoreView

/**
 * The frame loop between the controller and the view. Main thread only. It runs
 * while anything moves and stops when nothing does; every input wakes it.
 */
internal class StoreDriver(
    val controller: StoreController,
    private val onEvent: (StoreEvent) -> Unit,
    private val onFrame: (StoreController) -> Unit,
    /** Right to left: the panel is on the left, so the box is held on the right. */
    mirrored: Boolean = false,
) : Choreographer.FrameCallback {
    private val heldShift = heldShift(mirrored)
    private var view: StoreView? = null
    private var running = false
    private var paused = false
    private var last = 0L

    fun attach(view: StoreView) {
        this.view = view
        show()
        wake()
    }

    fun detach(view: StoreView) {
        if (this.view === view) this.view = null
    }

    fun wake() {
        if (running || paused || view == null) return
        running = true
        last = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun pause() {
        releaseAll()
        paused = true
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    fun resume() {
        paused = false
        wake()
    }

    inline fun input(act: (StoreController) -> Unit) {
        act(controller)
        // Before the events: a box's art can only be given once it is held.
        show()
        drain()
        wake()
    }

    fun press(key: StoreKey) = input { it.press(key) }
    fun release(key: StoreKey) = input { it.release(key) }

    fun releaseAll() {
        controller.releaseAll()
        wake()
    }

    override fun doFrame(now: Long) {
        if (!running) return
        val dt = if (last == 0L) FIRST_FRAME else (now - last) / 1e9f
        last = now
        controller.update(dt)
        show()
        drain()
        // Asked after the events: one may have started something.
        if (running && controller.isIdle) {
            running = false
        } else if (running) {
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    internal fun show() {
        val v = view ?: return
        val c = controller.camera
        v.setCamera(c.x, c.y, c.z, c.yaw, c.pitch, c.fov)
        val holding = controller.mode == StoreMode.INSPECT
        val slot = controller.focusedSlot
        v.setHighlight(slot)
        if (holding) v.setHeld(slot, controller.showingBack, heldShift, HELD_FILL) else v.setHeld(-1)
        onFrame(controller)
    }

    internal fun drain() {
        while (true) onEvent(controller.pollEvent() ?: return)
    }

    companion object {
        private const val FIRST_FRAME = 1f / 60

        /** The box in hand stands clear of the panel: left of centre, or right of it where the panel is on the left. */
        fun heldShift(mirrored: Boolean) = if (mirrored) 0.36f else -0.36f
        const val HELD_FILL = 0.80f
    }
}
