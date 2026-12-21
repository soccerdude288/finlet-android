package app.finlet.android.ui.store

import android.content.Context
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.finlet.android.AppViewModel
import app.finlet.core.store.StoreComfort
import app.finlet.core.store.StoreController
import app.finlet.core.store.StoreEvent
import app.finlet.core.store.StoreKey
import app.finlet.core.store.StoreMode
import app.finlet.store3d.StoreConfig
import app.finlet.store3d.StoreListener
import app.finlet.store3d.StoreView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Video Store. One of: loading, trouble, the 3D shop, or, for a screen
 * reader (and where the shop can't be drawn after all), the same shelves as a list.
 */
@Composable
internal fun VideoStoreScreen(viewModel: AppViewModel) {
    val door = viewModel.videoStore
    val stock by door.stock.collectAsStateWithLifecycle()
    val address by viewModel.session.effectiveAddress.collectAsStateWithLifecycle()
    val offline = address == null
    // Back from Detail or the player: is this still everyone's store it was?
    // And when the connection comes or goes: without it, some titles have nobody to vouch for them.
    LaunchedEffect(offline) {
        if (!offline) door.retry()
        door.recheck()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { door.recheck() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { door.unseen() }
    val spoken = rememberSpoken() || door.listOnly
    val undrawable by door.undrawable.collectAsStateWithLifecycle()

    Box(Modifier.fillMaxSize().background(StoreInk.Night)) {
        when (val now = stock) {
            StoreStock.Closed, StoreStock.Loading -> {
                BackHandler { door.leave() }
                StoreLoading()
            }
            is StoreStock.Trouble -> StoreTrouble(
                issue = now.issue,
                serverName = viewModel.session.activeServer?.name,
                onRetry = door::retry,
                onLeave = { door.leave() },
            )
            is StoreStock.Ready -> key(now.content) {
                // Asked before the first frame; the effect above stocks it again.
                val fits = remember { door.fits(now.content) }
                if (!fits) {
                    StoreLoading()
                } else if (spoken || undrawable) {
                    StoreListForm(now.content, viewModel, offline, undrawable)
                } else {
                    StoreShop(now.content, viewModel, offline)
                }
            }
        }
    }
}

/** What the overlays show; changed by events, never every frame. */
internal class StoreHudState(controller: StoreController) {
    var mode by mutableStateOf(controller.mode)
    var slot by mutableIntStateOf(controller.focusedSlot)
    var action by mutableStateOf(controller.action)
    var showingBack by mutableStateOf(controller.showingBack)
    var directoryIndex by mutableIntStateOf(controller.directoryIndex)
    var destination by mutableStateOf<String?>(null)

    /** The shop has been drawn once. */
    var lit by mutableStateOf(false)

    /** Darkness over everything: travel's fade. Read while drawing only. */
    var fade by mutableFloatStateOf(0f)

    fun read(c: StoreController) {
        mode = c.mode
        slot = c.focusedSlot
        action = c.action
        showingBack = c.showingBack
        directoryIndex = c.directoryIndex
    }
}

@Composable
private fun StoreShop(content: StoreContent, viewModel: AppViewModel, offline: Boolean) {
    val door = viewModel.videoStore
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val still = remember { reduceMotion(context) }
    val controller = remember(content) {
        StoreController(content.store, StoreComfort(reduceMotion = still), content.store.entrance).also { c ->
            door.parked?.let(c::restore)
        }
    }
    val hud = remember(controller) { StoreHudState(controller) }
    val art = remember { StoreArt(context.applicationContext) }
    val held = remember { HeldArt(content, art, scope) }
    val exit = remember { Animatable(0f) }
    var hints by remember { mutableStateOf(door.hints) }
    fun used(hint: StoreHint) {
        hints = hints.used(hint)
        door.learned(hints)
    }
    var arriving by remember { mutableStateOf(door.parked == null) }
    var leaving by remember { mutableStateOf(false) }

    /** Dims the shop, then goes. The place is parked first: going unmounts this. */
    fun go(then: () -> Unit) {
        if (leaving) return
        leaving = true
        scope.launch {
            exit.animateTo(1f, if (still) snap() else tween(EXIT_MILLIS))
            then()
            // Refused after all (the session changed under it): the lights come back.
            exit.snapTo(0f)
            leaving = false
        }
    }

    val onEvent: (StoreEvent) -> Unit = { event ->
        hud.read(controller)
        when (event) {
            is StoreEvent.ModeChanged -> {
                if (event.to == StoreMode.BROWSE && event.from == StoreMode.WALK) used(StoreHint.LOOK)
                if (event.to == StoreMode.WALK && event.from == StoreMode.BROWSE) used(StoreHint.STEP_BACK)
                if (event.to == StoreMode.BROWSE && event.from == StoreMode.INSPECT) used(StoreHint.PUT_BACK)
                if (event.to == StoreMode.DIRECTORY) used(StoreHint.SECTIONS)
                if (event.to != StoreMode.TRAVEL) hud.destination = null
            }
            is StoreEvent.SelectionChanged -> used(StoreHint.MOVE)
            is StoreEvent.PickedUp -> {
                used(StoreHint.PICK_UP)
                held.want(controller.focusedSlot)
            }
            is StoreEvent.PutBack -> held.drop()
            is StoreEvent.TurnedOver -> used(StoreHint.TURN_OVER)
            is StoreEvent.TravelStarted -> hud.destination = event.section.displayName
            is StoreEvent.Play -> {
                door.park(content, controller.park())
                door.play(content, event.itemId)
            }
            is StoreEvent.OpenDetails -> {
                door.park(content, controller.park())
                go { door.details(content, event.itemId) }
            }
            StoreEvent.LeaveStore -> {
                val at = controller.park()
                go { door.leave(at) }
            }
            else -> Unit
        }
    }
    val latestOnEvent by rememberUpdatedState(onEvent)
    // The panel stands at the end of the line, which is the left where text runs the other way.
    val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
    val driver = remember(controller, mirrored) {
        StoreDriver(controller, { latestOnEvent(it) }, { if (hud.fade != it.fade) hud.fade = it.fade }, mirrored)
    }
    DisposableEffect(controller) {
        val here = door.arrive(content) { controller.park() }
        onDispose { door.depart(content, here) }
    }

    // A store that has been out of sight for a while gives its GPU memory back.
    val graphics = rememberStoreGraphics(driver)

    val remote = remember { StoreRemote() }
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused, focused) {
        // A dialog (bedtime), another window, or another control: no key is down any more.
        if (!windowFocused || !focused) {
            remote.forget()
            driver.releaseAll()
        }
    }
    LaunchedEffect(windowFocused) {
        if (!windowFocused) return@LaunchedEffect
        repeat(20) {
            if (focused || runCatching { focus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            delay(50)
        }
    }
    BackHandler { if (!leaving) driver.input { it.back() } }

    fun onKey(event: KeyEvent): Boolean {
        val command = remote.onKey(
            event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.repeatCount, event.isLongPress, controller.mode,
        )
        if (command == StoreCommand.Pass) return false
        if (leaving || !hud.lit) return true
        when (command) {
            is StoreCommand.Press -> {
                if (controller.mode == StoreMode.WALK) {
                    used(if (command.key.walks) StoreHint.WALK else StoreHint.TURN)
                }
                driver.press(command.key)
            }
            is StoreCommand.Release -> driver.release(command.key)
            StoreCommand.Ok -> driver.input { it.ok() }
            StoreCommand.LongOk, StoreCommand.Sections -> driver.input { it.longOk() }
            StoreCommand.Play -> driver.input { it.play() }
            StoreCommand.Pass, StoreCommand.Swallow -> Unit
        }
        return true
    }

    Box(
        Modifier
            .fillMaxSize()
            .focusRequester(focus)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { onKey(it.nativeKeyEvent) }
            .focusable()
            .clearAndSetSemantics { },
    ) {
        key(graphics.epoch, driver) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    StoreView(ctx, StoreConfig(resolution = door.resolution)).also { view ->
                        view.setStill(still)
                        view.listener = object : StoreListener {
                            override fun onFirstFrame() {
                                hud.lit = true
                                content.bake = view.takeBake()
                                // A first visit steps in from the door.
                                if (arriving && !still) repeat(2) {
                                    driver.press(StoreKey.UP)
                                    driver.release(StoreKey.UP)
                                }
                                arriving = false
                                driver.wake()
                            }

                            override fun onArtWanted(box: Int, width: Int) {
                                val item = content.item(box)
                                scope.launch {
                                    view.setArt(box, item?.let { art.cover(it, width) })
                                }
                            }

                            override fun onFailed(error: Throwable) = door.cannotDraw(content, controller.focusedItemId)
                        }
                        view.setScene(content.scene, content.bake)
                        graphics.view = view
                        held.view = view
                        driver.attach(view)
                        if (controller.mode == StoreMode.INSPECT) held.want(controller.focusedSlot)
                    }
                },
                onRelease = { view ->
                    driver.detach(view)
                    if (graphics.view === view) graphics.view = null
                    view.release()
                },
            )
        }
        StoreHud(content, viewModel, hud, hints, offline)
        Box(
            Modifier.fillMaxSize().drawBehind {
                val dark = maxOf(hud.fade, exit.value)
                if (dark > 0f) drawRect(Color.Black, alpha = dark)
            },
        )
        if (!hud.lit) StoreLoading()
    }
}

private const val EXIT_MILLIS = 180

private val StoreKey.walks: Boolean get() = this == StoreKey.UP || this == StoreKey.DOWN

/** The held box's full-size sides. A newer box, or none, cancels an older one's. */
private class HeldArt(private val content: StoreContent, private val art: StoreArt, private val scope: CoroutineScope) {
    var view: StoreView? = null
    private var job: Job? = null

    fun want(slot: Int) {
        val item = content.item(slot) ?: return
        val on = view ?: return
        job?.cancel()
        job = scope.launch {
            val facts = StoreFacts.of(item)
            // The words first: they need nothing from the server.
            val small = art.cover(item, StoreArt.SHELF)
            on.setHeldArt(slot, null, withContext(Dispatchers.Default) { StoreBackCover.paint(facts, small, null) })
            val front = art.cover(item, StoreArt.HELD)
            if (front != null) on.setHeldArt(slot, front, withContext(Dispatchers.Default) { StoreBackCover.paint(facts, front, null) })
            // A home video's picture is a still already.
            val still = art.still(item) ?: front?.takeIf { it.width > it.height } ?: return@launch
            on.setHeldArt(slot, front, withContext(Dispatchers.Default) { StoreBackCover.paint(facts, front ?: small, still) })
        }
    }

    fun drop() {
        job?.cancel()
    }
}

/** The live [StoreView], and a count that moves when a new one is due. */
private class StoreGraphics {
    var view: StoreView? = null
    var epoch by mutableIntStateOf(0)
    var paused = false
    var letGo = false
}

/**
 * Pauses with the activity. Stopped for longer than [KEEP_MILLIS], the view is
 * let go with everything it held on the GPU, and made anew on the way back.
 */
@Composable
private fun rememberStoreGraphics(driver: StoreDriver): StoreGraphics {
    val graphics = remember { StoreGraphics() }
    val owner = LocalLifecycleOwner.current
    val host = LocalView.current
    DisposableEffect(owner, driver) {
        // Compose does not recompose while stopped, so this lets go by hand.
        val letGo = Runnable {
            graphics.view?.release()
            graphics.letGo = true
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    driver.pause()
                    graphics.view?.onPause()
                    graphics.paused = true
                }
                Lifecycle.Event.ON_STOP -> host.handler?.postDelayed(letGo, KEEP_MILLIS)
                Lifecycle.Event.ON_START -> host.handler?.removeCallbacks(letGo)
                Lifecycle.Event.ON_RESUME -> {
                    if (graphics.letGo) {
                        graphics.letGo = false
                        graphics.epoch++
                    } else if (graphics.paused) {
                        graphics.view?.onResume()
                    }
                    graphics.paused = false
                    driver.resume()
                }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            host.handler?.removeCallbacks(letGo)
            driver.pause()
        }
    }
    return graphics
}

private const val KEEP_MILLIS = 20_000L

/** "Remove animations" in the TV's accessibility settings. */
private fun reduceMotion(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

/** A screen reader is on: it gets the list, which it can read, instead of a picture. */
@Composable
private fun rememberSpoken(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager }
    var spoken by remember { mutableStateOf(manager.isSpoken()) }
    DisposableEffect(manager) {
        val touch = AccessibilityManager.TouchExplorationStateChangeListener { spoken = manager.isSpoken() }
        val state = AccessibilityManager.AccessibilityStateChangeListener { spoken = manager.isSpoken() }
        manager?.addTouchExplorationStateChangeListener(touch)
        manager?.addAccessibilityStateChangeListener(state)
        onDispose {
            manager?.removeTouchExplorationStateChangeListener(touch)
            manager?.removeAccessibilityStateChangeListener(state)
        }
    }
    return spoken
}

private fun AccessibilityManager?.isSpoken(): Boolean = this != null && isEnabled &&
    (isTouchExplorationEnabled ||
        getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_SPOKEN).isNotEmpty())
