package app.finlet.android.ui.livetv

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.session.MediaSession
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.RadioButton
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import app.finlet.android.AppGraph
import app.finlet.android.playback.LiveTvExoStream
import app.finlet.android.ui.ChoiceListItem
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.DialogPanel
import app.finlet.android.ui.FinletIcons
import app.finlet.core.livetv.LiveTvChannel
import app.finlet.core.livetv.LiveTvFormat
import app.finlet.core.livetv.LiveTvGuideState
import app.finlet.core.livetv.LiveTvPhase
import app.finlet.core.livetv.LiveTvPlayback
import app.finlet.core.livetv.LiveTvProgram
import app.finlet.core.livetv.LiveTvSurfer
import app.finlet.core.livetv.LiveTvTrack
import app.finlet.core.livetv.LiveTvTuneError
import app.finlet.core.playback.PlaybackDiagKind
import app.finlet.core.playback.PlaybackDiagnostics
import java.time.Instant
import kotlinx.coroutines.delay

private enum class Overlay { HIDDEN, BANNER, CONTROLS }

private enum class Menu { CAPTIONS, AUDIO }

private const val BANNER_MS = 5_000L
private const val CONTROLS_MS = 10_000L

/**
 * Full-screen Live TV, driven like a cable box:
 *
 *   Up / Down    channel up and down (so do the remote's channel keys). The
 *                banner follows at once; the tune waits for the presses to stop.
 *   OK           the controls: what's on, pause, captions and audio, and a
 *                strip of channels to pick from.
 *   Play/Pause   pauses; a long pause rejoins live.
 *   Back         closes the controls, else leaves.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun LiveTvPlayerScreen(
    channel: LiveTvChannel,
    /** Asked again at every tune. */
    isAllowed: () -> Boolean,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val liveTv = AppGraph.liveTv
    val guide by liveTv.guide.state.collectAsStateWithLifecycle()
    val latestGuide by rememberUpdatedState(guide)
    val scope = rememberCoroutineScope()
    val stream = remember { LiveTvExoStream(context) }
    val playback = remember {
        LiveTvPlayback(liveTv.api, stream, liveTv.lane, liveTv.scope, isAllowed, android.os.SystemClock::elapsedRealtime)
    }
    val state by playback.state.collectAsStateWithLifecycle()
    val phase = state.phase
    val failure = (phase as? LiveTvPhase.Failed)?.error

    var overlay by remember { mutableStateOf(Overlay.HIDDEN) }
    var menu by remember { mutableStateOf<Menu?>(null) }
    /** Bumped by every press that should keep the overlay up. */
    var activity by remember { mutableIntStateOf(0) }
    val catcherFocus = remember { FocusRequester() }

    fun tune(target: LiveTvChannel) {
        if (target.id != playback.state.value.channel?.id || playback.state.value.phase is LiveTvPhase.Failed) {
            playback.tune(target)
        }
    }

    val surfer = remember {
        LiveTvSurfer(scope, { latestGuide.channels }, { playback.state.value.channel?.id ?: channel.id }, ::tune)
    }
    val pending by surfer.pending.collectAsStateWithLifecycle()
    val shown = pending ?: state.channel ?: channel
    val ticking by rememberNow()
    // Fresh whenever the overlay comes up, then every half minute.
    val now = remember(ticking, overlay, shown.id) { Instant.now() }

    fun showBanner() {
        if (overlay == Overlay.CONTROLS) return
        overlay = Overlay.BANNER
        activity++
    }

    fun step(delta: Int) {
        if (overlay != Overlay.CONTROLS && surfer.step(delta)) showBanner()
    }

    fun confirm() {
        // OK while stepping tunes the channel shown.
        if (surfer.commit()) return
        overlay = Overlay.CONTROLS
        activity++
    }

    fun togglePause() {
        playback.togglePause()
        showBanner()
    }

    val session = remember {
        // Remote media keys and the Assistant; the player is the engine's, so
        // a pause from there comes back as a paused state.
        runCatching { MediaSession.Builder(context, stream.player).setId("finlet-live-${System.nanoTime()}").build() }.getOrNull()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(Unit) {
        // Added before the tune: a new observer is told ON_START at once, and
        // with nothing suspended that does nothing.
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    surfer.cancel()
                    menu = null
                    playback.suspend()
                }
                Lifecycle.Event.ON_START -> playback.resumeIfSuspended()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        playback.tune(channel)
        onDispose {
            lifecycle.removeObserver(observer)
            surfer.cancel()
            playback.stop()
            session?.release()
            stream.release()
        }
    }

    LaunchedEffect(phase) {
        PlaybackDiagnostics.shared.record(
            if (failure != null) PlaybackDiagKind.ERROR else PlaybackDiagKind.LIFECYCLE,
            "live: ${state.summary}",
        )
        if (phase == LiveTvPhase.Playing) showBanner()
        if (failure != null) {
            overlay = Overlay.HIDDEN
            menu = null
        }
    }
    LaunchedEffect(overlay, activity, state.isPaused, menu) {
        when (overlay) {
            Overlay.HIDDEN -> return@LaunchedEffect
            Overlay.BANNER -> delay(BANNER_MS)
            Overlay.CONTROLS -> {
                // Controls stay while paused or while a menu is open over them.
                if (state.isPaused || menu != null) return@LaunchedEffect
                delay(CONTROLS_MS)
            }
        }
        overlay = Overlay.HIDDEN
    }
    LaunchedEffect(overlay == Overlay.CONTROLS, failure) {
        if (overlay != Overlay.CONTROLS && failure == null) catcherFocus.requestWhenReady()
    }

    val view = LocalView.current
    val awake = phase is LiveTvPhase.Tuning || (phase == LiveTvPhase.Playing && !state.isPaused)
    DisposableEffect(view, awake) {
        view.keepScreenOn = awake
        onDispose { view.keepScreenOn = false }
    }

    BackHandler {
        if (overlay == Overlay.CONTROLS) overlay = Overlay.HIDDEN else onClose()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { event ->
                val act: () -> Unit = when (event.key) {
                    Key.MediaPlayPause -> ::togglePause
                    Key.MediaPlay -> { { playback.setPaused(false); showBanner() } }
                    Key.MediaPause -> { { playback.setPaused(true); showBanner() } }
                    Key.MediaStop -> onClose
                    Key.ChannelUp -> { { step(1) } }
                    Key.ChannelDown -> { { step(-1) } }
                    else -> {
                        if (event.type == KeyEventType.KeyDown) activity++
                        return@onPreviewKeyEvent false
                    }
                }
                val held = event.nativeKeyEvent.repeatCount > 0 && event.key != Key.ChannelUp && event.key != Key.ChannelDown
                if (event.type == KeyEventType.KeyDown && !held) act()
                true
            },
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = stream.player
                    useController = false
                    // A new channel starts on black, not on the last one's picture.
                    setKeepContentOnPlayerReset(false)
                    // Captions as the TV's own accessibility settings say.
                    subtitleView?.setUserDefaultStyle()
                    subtitleView?.setUserDefaultTextSize()
                }
            },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize(),
        )

        val confirmKey = remember { ConfirmKey { confirm() } }
        Box(
            Modifier
                .fillMaxSize()
                .focusRequester(catcherFocus)
                .focusProperties { canFocus = overlay != Overlay.CONTROLS && failure == null }
                .onKeyEvent { event ->
                    if (confirmKey.handle(event)) return@onKeyEvent true
                    val down = event.type == KeyEventType.KeyDown
                    when (event.key) {
                        Key.DirectionUp -> { if (down) step(1); true }
                        Key.DirectionDown -> { if (down) step(-1); true }
                        Key.DirectionLeft, Key.DirectionRight -> { if (down) showBanner(); true }
                        else -> false
                    }
                }
                .semantics {
                    contentDescription = "Live TV. OK for channels and options. Up and down change channel."
                    stateDescription = state.summary
                    onClick { confirm(); true }
                }
                .focusable(),
        )

        if (state.isBuffering && failure == null) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
        }
        if (phase is LiveTvPhase.Tuning && pending == null && overlay != Overlay.CONTROLS) {
            TuningCard(phase.channel, guide.nowAndNext(phase.channel.id, now).now, Modifier.align(Alignment.Center))
        }
        AnimatedVisibility(overlay == Overlay.BANNER && failure == null, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Banner(
                channel = shown,
                guide = guide,
                now = now,
                isPaused = state.isPaused && pending == null,
                modifier = Modifier.padding(horizontal = Dimens.SafeHorizontal, vertical = Dimens.SafeVertical),
            )
        }
        AnimatedVisibility(overlay == Overlay.CONTROLS && failure == null, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Controls(
                active = overlay == Overlay.CONTROLS,
                channel = shown,
                guide = guide,
                now = now,
                isPaused = state.isPaused,
                captions = state.captionTracks,
                audio = state.audioTracks,
                openMenu = menu,
                onTogglePause = playback::togglePause,
                onMenu = { menu = it },
                onTune = {
                    overlay = Overlay.HIDDEN
                    tune(it)
                },
            )
        }
    }

    when (menu) {
        Menu.CAPTIONS -> TrackMenu("Captions", state.captionTracks, offLabel = "Off", onDismiss = { menu = null }) {
            playback.selectCaptions(it)
            menu = null
        }
        Menu.AUDIO -> TrackMenu("Audio", state.audioTracks, offLabel = null, onDismiss = { menu = null }) { id ->
            id?.let(playback::selectAudio)
            menu = null
        }
        null -> Unit
    }
    if (failure != null) {
        TuneErrorPanel(state.channel?.name ?: channel.name, failure, onRetry = playback::retry, onClose = onClose)
    }
}

// —— What's on ——

/** Logo, channel, programme, its progress and what's next. */
@Composable
private fun Banner(channel: LiveTvChannel, guide: LiveTvGuideState, now: Instant, isPaused: Boolean, modifier: Modifier = Modifier) {
    val schedule = guide.nowAndNext(channel.id, now)
    val current = schedule.now
    val time = rememberClockTime()
    Surface(
        colors = SurfaceDefaults.colors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)),
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            ChannelLogo(channel, 92.dp, 58.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        LiveTvFormat.channelLine(channel),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isPaused) {
                        Text("Paused", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
                if (current == null) {
                    Text(channel.name, style = MaterialTheme.typography.titleLarge)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            current.name,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        current.badge?.let { LiveTvBadge(it) }
                    }
                    current.episodeTitle?.takeIf { it.isNotEmpty() }?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        val faded = MaterialTheme.colorScheme.onSurfaceVariant
                        Text(LiveTvFormat.timeRange(current, time), style = MaterialTheme.typography.labelMedium, color = faded)
                        ProgramProgress(current.progress(now), Modifier.width(180.dp))
                        Text(LiveTvFormat.remaining(current, now), style = MaterialTheme.typography.labelMedium, color = faded)
                    }
                }
            }
            schedule.next?.let { next ->
                Column(Modifier.width(200.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Next · ${time(next.start)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(next.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun TuningCard(channel: LiveTvChannel, program: LiveTvProgram?, modifier: Modifier) {
    Surface(
        colors = SurfaceDefaults.colors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)),
        shape = RoundedCornerShape(24.dp),
        modifier = modifier,
    ) {
        Column(
            Modifier.padding(36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ChannelLogo(channel, 120.dp, 76.dp)
            Text(LiveTvFormat.channelLine(channel), style = MaterialTheme.typography.titleLarge)
            if (program != null) {
                Text(program.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            CircularProgressIndicator(Modifier.size(32.dp))
        }
    }
}

// —— Controls ——

@Composable
private fun Controls(
    /** False while fading out. */
    active: Boolean,
    channel: LiveTvChannel,
    guide: LiveTvGuideState,
    now: Instant,
    isPaused: Boolean,
    captions: List<LiveTvTrack>,
    audio: List<LiveTvTrack>,
    openMenu: Menu?,
    onTogglePause: () -> Unit,
    onMenu: (Menu) -> Unit,
    onTune: (LiveTvChannel) -> Unit,
) {
    val index = guide.channels.indexOfFirst { it.id == channel.id }
    val strip = rememberLazyListState(initialFirstVisibleItemIndex = (index - 1).coerceAtLeast(0))
    val currentFocus = remember { FocusRequester() }
    val pauseFocus = remember { FocusRequester() }
    val captionsFocus = remember { FocusRequester() }
    val audioFocus = remember { FocusRequester() }
    LaunchedEffect(active) { if (active) (if (index >= 0) currentFocus else pauseFocus).requestWhenReady() }
    // A menu that closes gives focus back to the button that opened it.
    var lastMenu by remember { mutableStateOf<Menu?>(null) }
    LaunchedEffect(openMenu) {
        val closed = lastMenu.takeIf { openMenu == null }
        lastMenu = openMenu
        when (closed) {
            Menu.CAPTIONS -> captionsFocus.requestWhenReady()
            Menu.AUDIO -> audioFocus.requestWhenReady()
            null -> Unit
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f), Color.Black.copy(alpha = 0.92f))))
            .padding(top = 72.dp, bottom = Dimens.SafeVertical),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Banner(channel, guide, now, isPaused, Modifier.padding(horizontal = Dimens.SafeHorizontal))
        Row(
            Modifier.padding(horizontal = Dimens.SafeHorizontal),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ControlButton(
                icon = if (isPaused) Icons.Filled.PlayArrow else FinletIcons.Pause,
                label = if (isPaused) "Play" else "Pause",
                modifier = Modifier.focusRequester(pauseFocus),
                onClick = onTogglePause,
            )
            if (captions.isNotEmpty()) {
                ControlButton(FinletIcons.ClosedCaption, "Captions", Modifier.focusRequester(captionsFocus)) { onMenu(Menu.CAPTIONS) }
            }
            if (audio.size > 1) {
                ControlButton(FinletIcons.Audiotrack, "Audio", Modifier.focusRequester(audioFocus)) { onMenu(Menu.AUDIO) }
            }
        }
        LazyRow(
            state = strip,
            contentPadding = PaddingValues(horizontal = Dimens.SafeHorizontal, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(Dimens.CardGap),
        ) {
            items(guide.channels, key = { it.id }) { item ->
                StripCard(
                    channel = item,
                    program = guide.nowAndNext(item.id, now).now,
                    now = now,
                    isCurrent = item.id == channel.id,
                    modifier = if (item.id == channel.id) Modifier.focusRequester(currentFocus) else Modifier,
                    onClick = { onTune(item) },
                )
            }
        }
    }
}

@Composable
private fun ControlButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = modifier) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(label, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun StripCard(
    channel: LiveTvChannel,
    program: LiveTvProgram?,
    now: Instant,
    isCurrent: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            focusedContainerColor = MaterialTheme.colorScheme.inverseSurface,
            focusedContentColor = MaterialTheme.colorScheme.inverseOnSurface,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f),
        modifier = modifier.width(176.dp).semantics {
            contentDescription = listOfNotNull(channel.number, channel.name, program?.name, "Playing".takeIf { isCurrent }).joinToString(", ")
        },
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChannelLogo(channel, 44.dp, 28.dp)
                Text(channel.number.orEmpty(), style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                if (isCurrent) Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
            }
            Text(
                program?.name ?: channel.name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            ProgramProgress(
                program?.progress(now) ?: 0.0,
                Modifier.fillMaxWidth(),
                track = androidx.tv.material3.LocalContentColor.current.copy(alpha = if (program == null) 0f else 0.25f),
            )
        }
    }
}

// —— Panels ——

@Composable
private fun TrackMenu(title: String, tracks: List<LiveTvTrack>, offLabel: String?, onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    val first = remember { FocusRequester() }
    val chosen = tracks.firstOrNull { it.selected }?.id
    val rows = listOfNotNull(offLabel?.let { null to it }) + tracks.map { it.id to it.name }
    // Nothing chosen and no Off row: start at the top.
    val focusId = if (rows.any { it.first == chosen }) chosen else rows.firstOrNull()?.first
    DialogPanel(onDismissRequest = onDismiss, initialFocus = first, width = 380.dp) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        LazyColumn(Modifier.heightIn(max = 320.dp)) {
            items(rows, key = { it.first ?: "off" }) { (id, name) ->
                ChoiceListItem(
                    selected = id == chosen,
                    onClick = { onPick(id) },
                    headlineContent = { Text(name) },
                    leadingContent = { RadioButton(selected = id == chosen, onClick = null) },
                    modifier = if (id == focusId) Modifier.focusRequester(first) else Modifier,
                )
            }
        }
    }
}

@Composable
private fun TuneErrorPanel(channelName: String, error: LiveTvTuneError, onRetry: () -> Unit, onClose: () -> Unit) {
    val retry = remember { FocusRequester() }
    DialogPanel(onDismissRequest = onClose, initialFocus = retry, width = 600.dp) {
        Text("Can't play $channelName", style = MaterialTheme.typography.headlineSmall)
        Text(error.message, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onRetry, modifier = Modifier.focusRequester(retry)) { Text("Try again") }
            OutlinedButton(onClick = onClose) { Text("Back to guide") }
        }
    }
}
