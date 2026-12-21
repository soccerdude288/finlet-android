package app.finlet.store3d

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.SurfaceHolder
import android.view.View
import android.widget.FrameLayout
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * The Video Store, as a view.
 *
 * It wraps a [GLSurfaceView] rather than a TextureView: a SurfaceView's buffers
 * go to the display hardware as a layer of their own, which also scales them up
 * for free. That is what makes the dynamic resolution cost nothing, leaves the
 * app's own GPU time to the store, and keeps Compose overlays (drawn in the
 * window in front) from redrawing with every store frame. The price is that the
 * store does not follow view alpha, scale or rounded clipping. It is meant to
 * fill the screen.
 *
 * Use: [setScene] once, then [setCamera], [setHighlight] and [setHeld] as often
 * as every frame. None of those three allocates. The view draws only when
 * something changed. Feed covers with [setArt], best in answer to
 * [StoreListener.onArtWanted], which asks nearest first. Forward the activity's
 * [onResume] and [onPause], and call [release] when the screen closes.
 *
 * All methods are for the main thread, except [setArt], which any thread may call.
 */
public class StoreView(context: Context, private val config: StoreConfig = StoreConfig()) : FrameLayout(context) {
    private val main = Handler(Looper.getMainLooper())
    /** One scene at a time is prepared here; its parts run on [pool]. Two executors, so waiting can't starve work. */
    private val loader: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "store-load") }
    private val pool: ExecutorService = Executors.newFixedThreadPool(3) { r -> Thread(r, "store-prepare") }
    private val generation = AtomicInteger()
    private val surface = Surface(context)
    private val renderer: StoreRenderer
    @Volatile private var pipeline: ArtPipeline? = null
    @Volatile private var released = false
    private var scene: StoreScene? = null
    private var prepared: PreparedStore? = null
    private var viewWidth = 0
    private var viewHeight = 0
    private var surfaceHeight = 0
    private var controller: ResolutionController? = null
    private var held = -1
    private var heldFront: Bitmap? = null
    private var heldBackArt: Bitmap? = null
    private var heldShift = 0f
    private var heldFill = 0.66f
    @Volatile private var contextEpoch = 0
    @Volatile private var maxLayers = 256

    /** Told about loading and covers, on the main thread. */
    public var listener: StoreListener? = null

    private val callbacks = object : StoreRenderer.Host {
        override fun requestFrame() = surface.requestRender()

        override fun onFirstFrame() {
            main.post { if (!released) listener?.onFirstFrame() }
        }

        override fun onContext(epoch: Int, maxLayers: Int) {
            contextEpoch = epoch
            this@StoreView.maxLayers = maxLayers
            pipeline?.contextLost(epoch)
            // The held case's own pictures were lost too, and only the view still has them.
            main.post { if (!released && held >= 0) paintHeld(held, heldFront, heldBackArt) }
        }

        override fun onSized(width: Int, height: Int) = Unit

        override fun onLevel(height: Int) {
            main.post { applyLevel(height) }
        }

        override fun onHeldSettled(box: Int) {
            main.post { if (!released) listener?.onHeldSettled(box) }
        }

        override fun onFailed(error: Throwable) {
            main.post { if (!released) listener?.onFailed(error) }
        }
    }

    init {
        renderer = StoreRenderer(callbacks)
        val egl = QuietEgl(config.antialias) { e ->
            Log.e(TAG, "starting GL", e)
            callbacks.onFailed(e)
        }
        surface.setEGLConfigChooser(egl)
        surface.setEGLContextFactory(egl)
        // Rebuilding a store's textures takes seconds; most drivers let it keep them.
        surface.preserveEGLContextOnPause = true
        surface.setRenderer(renderer)
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = nudge()
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = nudge()
            override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
        })
        surface.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        surface.isFocusable = false
        surface.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        isFocusable = false
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    // Scene

    /**
     * Shows [scene]. It is baked on worker threads (a second or so on a TV stick
     * for a big store), and drawn from [StoreListener.onFirstFrame] on. Calling
     * again replaces the scene; box indexes then mean the new one.
     */
    public fun setScene(scene: StoreScene) {
        setScene(scene, null)
    }

    /**
     * The same with what [takeBake] gave for this very scene, so that coming
     * back to a store that was let go starts drawing at once.
     */
    public fun setScene(scene: StoreScene, bake: StoreBake?) {
        if (released) return
        val mine = generation.incrementAndGet()
        this.scene = scene
        prepared = null
        held = -1
        pipeline?.close()
        pipeline = null
        renderer.clearScene()
        surface.requestRender()
        val ready = bake?.prepared?.takeIf { it.baked.scene === scene }
        if (ready != null) {
            show(ready)
            return
        }
        loader.execute {
            try {
                if (released || generation.get() != mine) return@execute
                val prepared = PreparedStore.prepare(scene, pool) { released || generation.get() != mine } ?: return@execute
                main.post { if (!released && generation.get() == mine) show(prepared) }
            } catch (e: InterruptedException) {
                // Closed while loading.
            } catch (e: java.util.concurrent.RejectedExecutionException) {
                // The same.
            } catch (e: Throwable) {
                // Out of memory too: there is a list to fall back on.
                Log.e(TAG, "preparing the store", e)
                main.post { if (!released && generation.get() == mine) listener?.onFailed(e) }
            }
        }
    }

    /**
     * The scene made ready to draw, once it is, for [setScene] on a later view.
     * It is plain memory, a megabyte or so for a house library; it holds
     * nothing of the GPU's and no covers.
     */
    public fun takeBake(): StoreBake? = prepared?.let { StoreBake(it) }

    private fun show(prepared: PreparedStore) {
        try {
            open(prepared)
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "opening the store", e)
            main.post { if (!released) listener?.onFailed(e) }
        }
    }

    private fun open(prepared: PreparedStore) {
        this.prepared = prepared
        val scene = prepared.baked.scene
        prepareMillis = prepared.prepareMillis
        val budget = TextureBudget(scene.boxes.size, maxLayers, config.artBudgetBytes)
        val art = ArtPipeline(
            scene, budget, renderer.cameraAt(),
            if (config.requestArt) ({ box, width -> main.post { if (!released && this.scene === scene) listener?.onArtWanted(box, width) } }) else null,
        ) { surface.requestRender() }
        pipeline = art
        art.contextLost(contextEpoch)
        renderer.setScene(prepared, art, budget)
        nudge()
    }

    /**
     * Asks the window to be drawn again, a few times over. The window shows the
     * surface through a hole that it only cuts once the surface is there; a
     * window that has nothing else to draw (the app coming back to the front
     * with a new view) would stay closed over it until a key was pressed.
     */
    private fun nudge() {
        for (i in 0 until NUDGES) main.postDelayed(redraw, i * NUDGE_MILLIS)
    }

    private val redraw = Runnable {
        if (!released) {
            surface.invalidate()
            invalidate()
            surface.requestRender()
        }
    }

    // Per frame

    /**
     * The camera: eye position in metres, yaw and pitch in radians (yaw 0 looks
     * along -Z, positive turns left; positive pitch looks up), vertical field of
     * view in degrees.
     */
    public fun setCamera(x: Float, y: Float, z: Float, yaw: Float, pitch: Float, fovDegrees: Float = 60f) {
        if (renderer.setCamera(x, y, z, yaw, pitch, fovDegrees)) surface.requestRender()
    }

    /** The box to draw forward and glowing, or -1. */
    public fun setHighlight(box: Int) {
        if (renderer.setHighlight(box)) surface.requestRender()
    }

    /**
     * The box to hold in front of the camera, or -1 to put it back. [showBack]
     * turns it over. [shift] is where it is held across the screen (-1 left
     * edge, 0 middle, 1 right edge) and [fill] the share of the screen's height
     * it takes. The rest of the store dims.
     */
    public fun setHeld(box: Int, showBack: Boolean = false, shift: Float = heldShift, fill: Float = heldFill) {
        val changed = box != held
        held = box
        heldShift = shift
        heldFill = fill
        if (renderer.setHeld(box, showBack, shift, fill)) surface.requestRender()
        // The default back, so a turn never shows nothing.
        if (changed) {
            heldFront = null
            heldBackArt = null
            if (box >= 0) paintHeld(box, null, null)
        }
    }

    /**
     * Full-size sides for a held box: a cover (about 512 px wide is enough) and
     * the back's print. A null keeps the shelf cover, or the default back.
     */
    public fun setHeldArt(box: Int, front: Bitmap?, back: Bitmap?) {
        if (box != held || box < 0) return
        heldFront = front
        heldBackArt = back
        paintHeld(box, front, back)
    }

    private fun paintHeld(box: Int, front: Bitmap?, back: Bitmap?) {
        val scene = scene ?: return
        if (box !in scene.boxes.indices) return
        pipeline?.paintHeld(box, front, back, StoreRenderer.HELD) { f, b -> renderer.setHeldArt(box, f, b) }
    }

    /** Cases change place at once instead of moving there. */
    public fun setStill(still: Boolean) {
        renderer.still = still
    }

    // Covers

    /**
     * A cover for a box, at any time and in any order, from any thread. The
     * bitmap is only read, and never after the call's work is done; don't recycle
     * it. null says there is none. False means the queue was full: the box will
     * be asked for again if [StoreConfig.requestArt] is on.
     */
    public fun setArt(box: Int, art: Bitmap?): Boolean = pipeline?.deliver(box, art) ?: false

    // Lifecycle

    public fun onResume() {
        if (released) return
        surface.onResume()
        nudge()
    }

    public fun onPause() {
        if (!released) surface.onPause()
    }

    /** Stops the workers and lets go of everything. The view is finished after this; remove it. */
    public fun release() {
        if (released) return
        released = true
        generation.incrementAndGet()
        main.removeCallbacksAndMessages(null)
        listener = null
        pipeline?.close()
        pipeline = null
        loader.shutdownNow()
        pool.shutdownNow()
        heldFront = null
        heldBackArt = null
        renderer.clearScene()
        renderer.controller = null
        controller?.let { config.resolution?.keep(it) }
        scene = null
        prepared = null
        // Detaching ends the GL thread, which destroys the context and all it holds.
        removeView(surface)
    }

    /**
     * GLSurfaceView stops its thread by waiting for it, on the main thread, and
     * loading a scene can take that thread half a second. Told first, it gives
     * up between two parts of the work.
     */
    private inner class Surface(context: Context) : GLSurfaceView(context) {
        override fun onAttachedToWindow() {
            renderer.quit = false
            super.onAttachedToWindow()
        }

        override fun onDetachedFromWindow() {
            renderer.quit = true
            super.onDetachedFromWindow()
        }
    }

    // Resolution

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return
        viewWidth = w
        viewHeight = h
        if (config.fixedHeight > 0) {
            applyLevel(config.fixedHeight)
            return
        }
        val levels = ResolutionController.ladder(h)
        var start = levels.indexOfFirst { it <= config.startHeight }
        if (start < 0) start = levels.size - 1
        val refresh = display?.refreshRate?.takeIf { it > 20f } ?: 60f
        val frame = (1e9f / refresh).toLong()
        val c = config.resolution?.resume(levels, frame) ?: ResolutionController(levels, start, frame)
        controller = c
        renderer.controller = c
        applyLevel(c.height)
    }

    private fun applyLevel(height: Int) {
        if (released || viewHeight == 0 || height == surfaceHeight) return
        surfaceHeight = height
        val h = minOf(height, viewHeight)
        // Even, so the scaler has whole chroma pixels.
        val w = (viewWidth.toLong() * h / viewHeight).toInt() and 1.inv()
        surface.holder.setFixedSize(w, h)
    }

    // Measuring

    private var prepareMillis = 0L

    /** Frame times since the last call, and what the last frame drew. Allocates. */
    public fun takeStats(): StoreStats = StoreStats(
        renderer.times.drain(), surfaceHeight, renderer.frameDraws, renderer.drawnBoxes, renderer.frameTriangles,
        renderer.textureBytes, prepareMillis,
    )

    private companion object {
        const val NUDGES = 12
        const val NUDGE_MILLIS = 100L
    }
}

/** See [StoreView.takeBake]. */
public class StoreBake internal constructor(internal val prepared: PreparedStore) {
    public companion object {
        /** The same, made ahead of a view. A second or so of work: not for the main thread. */
        public fun of(scene: StoreScene): StoreBake {
            val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "store-prepare") }
            try {
                return StoreBake(checkNotNull(PreparedStore.prepare(scene, pool) { false }))
            } finally {
                pool.shutdownNow()
            }
        }
    }
}

/**
 * The size this TV draws the store at, from one view to the next. Without it
 * each view begins at [StoreConfig.startHeight] and finds its way down again.
 * Main thread.
 */
public class StoreResolution {
    private var last: ResolutionController? = null

    internal fun keep(controller: ResolutionController) {
        last = controller
    }

    /** What the last view knew, if this one is drawn on the same screen. */
    internal fun resume(levels: IntArray, frameNanos: Long): ResolutionController? =
        last?.takeIf { it.levels.contentEquals(levels) && it.frameNanos == frameNanos }?.resumed()
}

/** How the store is drawn. */
public class StoreConfig(
    /** Texture memory for covers. 1,500 titles fit in the default. */
    public val artBudgetBytes: Int = 40 * 1024 * 1024,
    /** Multisampling. 4 is nearly free on tile-based GPUs. */
    public val antialias: Int = 4,
    /** The surface height to begin at; it moves from there to hold the frame time. */
    public val startHeight: Int = 1080,
    /** Draw at this height and never change it. 0 adapts. */
    public val fixedHeight: Int = 0,
    /** Ask for covers through [StoreListener.onArtWanted]. Off, the store takes what [StoreView.setArt] brings. */
    public val requestArt: Boolean = true,
    /** Keeps the surface height that held the frame time from the last view to this one. */
    public val resolution: StoreResolution? = null,
)

/** Called on the main thread. */
public interface StoreListener {
    /** The store is on screen (covers still filling in). */
    public fun onFirstFrame() {}

    /**
     * Wants the cover of this box, about [width] pixels wide. Answer with
     * [StoreView.setArt], or with null art when there is none. At most eight
     * are outstanding. The same box can be asked again: larger when the camera
     * comes near, or after the GPU lost its memory.
     */
    public fun onArtWanted(box: Int, width: Int) {}

    /** The held box has arrived in front of the camera. */
    public fun onHeldSettled(box: Int) {}

    /** The store can't be drawn on this device or scene. Close it. */
    public fun onFailed(error: Throwable) {}
}

/** Nanoseconds per frame: the time since the one before ([gap], 0 when it did not follow one) and the GL thread's own work. */
public class StoreFrames internal constructor(
    public val gap: LongArray,
    public val cpu: LongArray,
)

public class StoreStats internal constructor(
    public val frames: StoreFrames,
    public val surfaceHeight: Int,
    public val drawCalls: Int,
    public val boxes: Int,
    public val triangles: Int,
    /** Textures and meshes, without the window's own buffers. */
    public val gpuBytes: Int,
    public val prepareMillis: Long,
)
