package app.finlet.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import app.finlet.android.Announcer
import app.finlet.android.AppGraph
import app.finlet.android.AppViewModel
import app.finlet.android.PlaybackSpec
import app.finlet.android.PlayerChrome
import app.finlet.android.SpokenCopy
import app.finlet.android.data.NetworkMonitor
import app.finlet.android.playback.PlaybackTrouble
import app.finlet.android.playback.PlayerSetup
import app.finlet.android.playback.RetryPlanner
import app.finlet.android.playback.TroubleKind
import app.finlet.android.playback.WatchdogDriver
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSegment
import app.finlet.core.jellyfin.TrickplayInfo
import app.finlet.core.playback.CaptionStyling
import app.finlet.core.playback.ChapterMarker
import app.finlet.core.playback.Chapters
import app.finlet.core.playback.EarlyUpNext
import app.finlet.core.playback.MediaSegments
import app.finlet.core.playback.PlaybackDiagKind
import app.finlet.core.playback.PlaybackDiagnostics
import app.finlet.core.playback.PlayerEpisodes
import app.finlet.core.playback.ScrubSession
import app.finlet.core.playback.SleepTimer
import app.finlet.core.playback.Trickplay
import app.finlet.core.playback.TrickplayFetchGate
import app.finlet.core.playback.UpNextTrigger
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val CONTROLS_HIDE_MS = 5_000L

/** Buffering this long is a stall, and gets a word of reassurance. */
private const val STALL_MESSAGE_DELAY_MS = 3_000L

/** A seek that lands inside the buffer is over before this; no spinner flash. */
private const val SPINNER_DELAY_MS = 350L

private enum class PlayerOverlay { NONE, OPTIONS, EPISODES, CHAPTERS }

/** Which control takes focus when the controls come (back) up. */
internal enum class ControlsFocus { PLAY, SEEK, OPTIONS, EPISODES, CHAPTERS }

/**
 * Full-screen playback. Controls follow Google TV: OK shows them and pauses
 * or plays; Left/Right scrub straight away (longer jumps the more you press)
 * and seek once you stop; they fade after a few seconds of no input while
 * playing. Every remote key goes through [PlayerKeyMachine] first.
 */
@Composable
fun PlayerScreen(
    spec: PlaybackSpec,
    viewModel: AppViewModel,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val upNext by viewModel.upNext.collectAsStateWithLifecycle()
    val bedtime by viewModel.bedtimeReached.collectAsStateWithLifecycle()
    val bedtimeAtEnd by viewModel.bedtimeAtEpisodeEnd.collectAsStateWithLifecycle()
    val sleepMode by viewModel.sleepMode.collectAsStateWithLifecycle()
    val autoSkip by viewModel.autoSkipIntros.collectAsStateWithLifecycle()
    val captionSize by viewModel.captionSize.collectAsStateWithLifecycle()
    val playbackRate by viewModel.playbackRate.collectAsStateWithLifecycle()
    val trouble by viewModel.playerTrouble.collectAsStateWithLifecycle()
    val handingOffTo by viewModel.handingOffTo.collectAsStateWithLifecycle()

    var overlay by remember(spec) { mutableStateOf(PlayerOverlay.NONE) }
    var firstFrameSeen by remember(spec) { mutableStateOf(false) }
    var skipToast by remember(spec) { mutableStateOf<String?>(null) }
    var chapters by remember(spec) { mutableStateOf<List<ChapterMarker>>(emptyList()) }
    var trickplay by remember(spec) { mutableStateOf<TrickplayInfo?>(null) }
    val chapterStills = remember(spec.item.id, trickplay) {
        trickplay?.let { ChapterStills(spec.item.id, it, spec.reportContext.mediaSourceId) }
    }
    var segments by remember(spec) { mutableStateOf<List<MediaSegment>>(emptyList()) }
    var activeSegment by remember(spec) { mutableStateOf<MediaSegment?>(null) }
    var autoSkipped by remember(spec) { mutableStateOf(emptySet<String>()) }
    // What the viewer asked for (stays true while buffering), and the state.
    var wantsPlay by remember(spec) { mutableStateOf(true) }
    var playbackState by remember(spec) { mutableStateOf(Player.STATE_IDLE) }
    var recovering by remember(spec) { mutableStateOf(false) }
    var controlsVisible by remember(spec) { mutableStateOf(true) }
    var launchFlash by remember(spec) { mutableStateOf(true) }
    var controlsFocus by remember { mutableStateOf(ControlsFocus.PLAY) }
    var lastInputAt by remember(spec) { mutableLongStateOf(0L) }
    var seekFocused by remember { mutableStateOf(false) }
    var transportFocused by remember { mutableStateOf(false) }
    val scrub = remember(spec) { ScrubSession() }
    var scrubSeconds by remember(spec) { mutableStateOf<Double?>(null) }
    val earlyUpNext = remember(spec) { EarlyUpNext() }
    val retryPlanner = remember(spec.item.id) { RetryPlanner() }
    val keys = remember { PlayerKeyMachine() }
    var episodes by remember(spec.item.id) { mutableStateOf<List<MediaItem>>(emptyList()) }
    val nextEpisode = remember(episodes) { PlayerEpisodes.following(spec.item, episodes).firstOrNull() }

    val itemRuntimeSec = spec.item.runTimeTicks?.let { JellyfinTicks.seconds(it) } ?: 0.0

    // What this file lacks and the viewer takes it without.
    val carriedOn = remember(spec) { mutableSetOf<TroubleKind>() }
    val player = remember(spec) {
        PlayerSetup.player(
            context = context,
            spec = spec,
            artworkUrl = posterImageUrl(spec.item, 600),
            // A re-resolve that lands behind the launcher must not start playing there.
            playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
        ).apply {
            setPlaybackSpeed(viewModel.effectivePlaybackRate().toFloat())
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    firstFrameSeen = true
                }

                override fun onPlaybackStateChanged(state: Int) {
                    playbackState = state
                    if (state == Player.STATE_ENDED) viewModel.playbackEnded()
                }

                override fun onTracksChanged(tracks: Tracks) {
                    // Not an error to the player: it leaves out what it can't
                    // decode, and the film runs silent or black.
                    fun has(type: Int) = tracks.containsType(type)
                    fun can(type: Int) = tracks.isTypeSupported(type, /* allowExceedsCapabilities = */ true)
                    val missing = TroubleKind.ofTracks(
                        hasVideo = has(C.TRACK_TYPE_VIDEO), canVideo = can(C.TRACK_TYPE_VIDEO),
                        hasAudio = has(C.TRACK_TYPE_AUDIO), canAudio = can(C.TRACK_TYPE_AUDIO),
                    ) ?: return
                    // Said again while the server's stream is on its way, or taken as it is.
                    if (recovering || missing in carriedOn) return
                    if (viewModel.directPlayRejected(currentPosition)) {
                        recovering = true
                    } else if (spec.local != null) {
                        pause()
                        viewModel.showPlayerTrouble(PlaybackTrouble(missing))
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    // The profile said this device could direct-play the
                    // file but the extractor or decoder disagreed. Retrying
                    // the same URL fails the same way, so ask the server for
                    // a stream it packages, once. A server stream would not
                    // fix a network error.
                    if (TroubleKind.isDecodeOrFormat(error.errorCode) &&
                        viewModel.directPlayRejected(currentPosition)
                    ) {
                        recovering = true
                    } else {
                        viewModel.showPlayerTrouble(PlaybackTrouble(TroubleKind.ofPlayerError(error.errorCode)))
                    }
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    wantsPlay = playWhenReady
                    // The server hears about a pause and a resume at once:
                    // a long silent pause reads as a dead session.
                    if (firstFrameSeen) {
                        viewModel.reportPlaybackProgress(
                            spec.item, currentPosition / 1000.0, itemRuntimeSec, !playWhenReady, spec.reportContext,
                        )
                    }
                }

                override fun onIsPlayingChanged(playing: Boolean) {
                    if (!playing) return
                    // Playing again, by whatever route (the system's own
                    // play button re-prepares a failed player).
                    if (viewModel.playerTrouble.value?.item == null) viewModel.clearPlayerTrouble()
                    if (viewModel.bedtimeReached.value) viewModel.resumeFromBedtime()
                }
            })
            wantsPlay = playWhenReady
        }
    }

    val driver = remember(spec) {
        WatchdogDriver(
            player = player,
            onFreshResolve = {
                recovering = true
                viewModel.freshResolve(player.currentPosition, stepDown = true)
            },
            onSurfacePanel = {
                player.pause()
                viewModel.showPlayerTrouble(PlaybackTrouble(TroubleKind.STALLED))
                viewModel.uploadPlaybackLog(fromSettings = false)
            },
            isSuspended = {
                recovering || viewModel.upNext.value != null || viewModel.bedtimeReached.value ||
                    viewModel.playerTrouble.value != null || viewModel.handingOffTo.value != null
            },
            onRecovered = { viewModel.uploadPlaybackLog(fromSettings = false) },
        ).also {
            player.addListener(it.listener)
            it.noteItemCreated()
            player.prepare()
        }
    }

    // Media session: remote media keys, Google Assistant and the system
    // "now playing" card all drive the same player.
    val latestNext by rememberUpdatedState(nextEpisode)
    val session = remember(spec) {
        PlayerSetup.session(context, player) { latestNext?.let(viewModel::playEpisode) }
    }

    fun durationSec(): Double = player.duration.takeIf { it > 0 }?.let { it / 1000.0 } ?: itemRuntimeSec

    fun clearScrub() {
        scrub.cancel()
        scrubSeconds = null
    }

    fun commitScrub() {
        scrub.commit()?.let { player.seekTo((it * 1000).toLong()) }
        scrubSeconds = null
    }

    /** Shown for a moment, and said: TalkBack would miss the moment. */
    fun toast(text: String) {
        skipToast = text
        Announcer.say(text)
    }

    fun seekTo(seconds: Double) {
        clearScrub()
        player.seekTo((seconds.coerceAtLeast(0.0) * 1000).toLong())
    }

    /** Every way back from trouble: Try again, OK/play, and the automatic ones. */
    fun retry(automatic: Boolean) {
        val current = viewModel.playerTrouble.value ?: return
        if (automatic) retryPlanner.noteAutoRetry()
        viewModel.clearPlayerTrouble()
        current.item?.let {
            viewModel.retryHandOff(it)
            return
        }
        val plan = retryPlanner.plan(
            kind = current.kind,
            hostChanged = viewModel.streamHostChanged(spec.url),
            playerFailed = player.playerError != null,
        )
        when (plan) {
            RetryPlanner.Plan.PREPARE -> {
                driver.noteRestarted()
                player.prepare()
                // A viewer who had paused stays paused when it heals by itself.
                if (!automatic) player.play()
            }
            RetryPlanner.Plan.FRESH_RESOLVE -> {
                recovering = true
                viewModel.freshResolve(player.currentPosition)
            }
        }
    }

    fun playPause(action: PlayerRemoteKeys.Action) {
        // Setting a flag does nothing to a failed player.
        if (player.playerError != null && action != PlayerRemoteKeys.Action.Pause) {
            retry(automatic = false)
            return
        }
        PlayerRemoteKeys.applyPlayPause(
            action = action,
            playWhenReady = player.playWhenReady,
            bedtimeReached = viewModel.bedtimeReached.value,
            setPlayWhenReady = { player.playWhenReady = it },
            resumeFromBedtime = viewModel::resumeFromBedtime,
        )
    }

    DisposableEffect(spec) {
        val monitor = NetworkMonitor(context) {
            if (viewModel.networkBecameReachable(player.currentPosition)) recovering = true
        }
        monitor.start()
        onDispose { monitor.stop() }
    }

    // Home, the Assistant over us, the TV going to sleep: pause, tell the
    // server, and come back paused. The launcher must never have our sound.
    DisposableEffect(spec, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    clearScrub()
                    player.pause()
                    viewModel.pauseUpNextCountdown()
                }
                Lifecycle.Event.ON_START -> {
                    if (viewModel.upNext.value != null) {
                        viewModel.resumeUpNextCountdown()
                    } else if (!player.playWhenReady) {
                        controlsFocus = ControlsFocus.PLAY
                        controlsVisible = true
                    }
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val keepScreenOn = wantsPlay && trouble == null && !bedtime &&
        (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY)
    DisposableEffect(keepScreenOn) {
        view.keepScreenOn = keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(spec) {
        // Saved with a file on this TV; the server's answer, if it has one, replaces them.
        spec.local?.let {
            chapters = Chapters.markers(spec.item.chapters)
            segments = it.segments
        }
        val full = runCatching { AppGraph.client.item(spec.item.id) }.getOrNull()
        if (full != null || spec.local == null) chapters = Chapters.markers(full?.chapters)
        trickplay = Trickplay.manifest(from = full?.trickplay, mediaSourceID = spec.reportContext.mediaSourceId)
        segments = runCatching { AppGraph.client.mediaSegments(spec.item.id) }.getOrDefault(segments)
    }

    // The series, for the Episodes panel and Next episode, and the next
    // still for the Up Next card. After the first frame, so none of it
    // competes with the video for the network.
    LaunchedEffect(spec.item.id, firstFrameSeen) {
        if (!firstFrameSeen || episodes.isNotEmpty()) return@LaunchedEffect
        val loaded = viewModel.playerEpisodes(spec.item)
        episodes = loaded
        PlayerEpisodes.following(spec.item, loaded).firstOrNull()
            ?.let { landscapeImageUrl(it, PlayerChrome.UP_NEXT_THUMB_WIDTH) }
            ?.let { AppGraph.imageLoader.enqueue(ImageRequest.Builder(context).data(it).build()) }
    }

    LaunchedEffect(playbackRate, spec) {
        player.setPlaybackSpeed(viewModel.effectivePlaybackRate().toFloat())
    }

    LaunchedEffect(spec) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                driver.tick()
                retryPlanner.noteTick(player.isPlaying)
                // Audio-only or an unsupported video track never renders a frame.
                if (player.isPlaying && player.currentPosition > spec.startPositionMs + 1_500) firstFrameSeen = true
                val positionSec = player.currentPosition / 1000.0
                val active = MediaSegments.activeSegment(positionSec, segments)
                activeSegment = active
                if (active != null && player.isPlaying &&
                    MediaSegments.shouldAutoSkip(active, autoSkip, autoSkipped)
                ) {
                    autoSkipped = autoSkipped + active.id
                    delay(1_000)
                    // Still inside it (the viewer may have jumped away meanwhile).
                    if (MediaSegments.activeSegment(player.currentPosition / 1000.0, segments)?.id == active.id) {
                        seekTo(active.endSeconds)
                        activeSegment = null
                        toast(skippedToast(active.type))
                    }
                }
                val raise = earlyUpNext.shouldRaise(
                    position = positionSec,
                    duration = durationSec(),
                    trigger = UpNextTrigger.trigger(durationSec(), segments, chapters),
                    canRaise = player.playWhenReady && viewModel.upNext.value == null &&
                        !viewModel.bedtimeReached.value && viewModel.playerTrouble.value == null &&
                        viewModel.handingOffTo.value == null,
                )
                if (raise) viewModel.beginUpNextFromCreditsSkip()
                if (viewModel.sleepTimerFired() && !viewModel.bedtimeReached.value &&
                    viewModel.upNext.value == null && player.playWhenReady
                ) {
                    player.pause()
                    viewModel.sleepFired()
                }
                delay(1_000)
            }
        }
    }

    // However bedtime came up (the timer, or a countdown it cut short over
    // rolling credits), the video stops; so does one being replaced.
    LaunchedEffect(bedtime, handingOffTo, spec) {
        if (bedtime || handingOffTo != null) player.pause()
    }

    LaunchedEffect(trouble, handingOffTo) {
        if (trouble != null || handingOffTo != null) {
            recovering = false
            clearScrub()
            overlay = PlayerOverlay.NONE
        }
    }

    // The server came back: carry on without waiting for a press.
    LaunchedEffect(spec, trouble) {
        val kind = trouble?.kind ?: return@LaunchedEffect
        if (kind.isFormat) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var sawServerDown = false
            while (isActive) {
                delay(retryPlanner.autoDelayMs())
                val answers = viewModel.serverAnswers()
                if (!answers) sawServerDown = true
                if (answers && (sawServerDown || retryPlanner.retriesWhileReachable(kind))) {
                    retry(automatic = true)
                    break
                }
            }
        }
    }

    LaunchedEffect(skipToast) {
        if (skipToast == null) return@LaunchedEffect
        delay(2_500)
        skipToast = null
    }

    LaunchedEffect(spec) {
        viewModel.reportPlaybackStart(spec.item, spec.startPositionMs / 1000.0, spec.reportContext)
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                delay(10_000)
                val positionSec = player.currentPosition / 1000.0
                val paused = !player.isPlaying
                viewModel.recordViewingTick(spec.item, positionSec, paused)
                viewModel.reportPlaybackProgress(spec.item, positionSec, itemRuntimeSec, paused, spec.reportContext)
            }
        }
    }

    DisposableEffect(spec) {
        onDispose {
            val positionMs = player.currentPosition
            session?.release()
            player.release()
            PlaybackDiagnostics.shared.record(PlaybackDiagKind.LIFECYCLE, "released@${positionMs / 1000.0}s")
            viewModel.reportPlaybackStopped(spec.item, positionMs / 1000.0, itemRuntimeSec, spec.reportContext)
            viewModel.playerDetached(spec, positionMs)
        }
    }

    val skipKind = activeSegment?.let { MediaSegments.skipKind(it.type) }
    val surface = when {
        handingOffTo != null -> PlayerSurface.HAND_OFF
        trouble != null -> PlayerSurface.TROUBLE
        upNext != null -> PlayerSurface.UP_NEXT
        bedtime -> PlayerSurface.BEDTIME
        overlay == PlayerOverlay.OPTIONS -> PlayerSurface.OPTIONS
        overlay == PlayerOverlay.EPISODES -> PlayerSurface.EPISODES
        overlay == PlayerOverlay.CHAPTERS -> PlayerSurface.CHAPTERS
        controlsVisible -> PlayerSurface.CONTROLS
        skipKind != null && firstFrameSeen -> PlayerSurface.SKIP_PILL
        else -> PlayerSurface.BARE
    }

    // Auto-hide while playing and idle; never before there is a picture.
    LaunchedEffect(surface, wantsPlay, lastInputAt, firstFrameSeen, scrubSeconds != null, playbackState) {
        if (surface == PlayerSurface.CONTROLS && wantsPlay && firstFrameSeen && scrubSeconds == null &&
            playbackState == Player.STATE_READY
        ) {
            delay(CONTROLS_HIDE_MS)
            controlsVisible = false
            launchFlash = false
            controlsFocus = ControlsFocus.PLAY
        }
    }

    // One seek, once the presses stop.
    LaunchedEffect(scrubSeconds, lastInputAt) {
        if (scrubSeconds == null) return@LaunchedEffect
        delay(ScrubSession.COMMIT_DELAY_MS)
        commitScrub()
    }

    val rootFocus = remember { FocusRequester() }
    val skipFocus = remember { FocusRequester() }
    val controlFocus = remember { ControlsFocus.entries.associateWith { FocusRequester() } }

    // Panels focus themselves; everything else is routed here, and retried
    // until what it belongs to is attached.
    LaunchedEffect(surface, controlsFocus) {
        val target = when (surface) {
            PlayerSurface.CONTROLS -> controlFocus.getValue(controlsFocus)
            PlayerSurface.SKIP_PILL -> skipFocus
            PlayerSurface.BARE, PlayerSurface.HAND_OFF -> rootFocus
            else -> return@LaunchedEffect
        }
        requestFocusWhenReady(target, fallback = controlFocus.getValue(ControlsFocus.PLAY).takeIf { surface == PlayerSurface.CONTROLS })
    }

    fun press(direction: Int, isRepeat: Boolean) {
        controlsFocus = ControlsFocus.SEEK
        controlsVisible = true
        if (!firstFrameSeen) return
        scrubSeconds = scrub.press(
            direction = direction,
            isRepeat = isRepeat,
            nowMs = android.os.SystemClock.elapsedRealtime(),
            positionSeconds = player.currentPosition / 1000.0,
            durationSeconds = durationSec(),
        )
    }

    fun handleKey(event: KeyEvent): Boolean {
        val isDown = event.type == KeyEventType.KeyDown
        if (!isDown && event.type != KeyEventType.KeyUp) return false
        val key = remoteKey(event.key)
        if (isDown && key != RemoteKey.OTHER) {
            lastInputAt = System.currentTimeMillis()
            launchFlash = false
        }
        val outcome = keys.onKey(
            key = key,
            isDown = isDown,
            repeatCount = event.nativeKeyEvent.repeatCount,
            state = PlayerKeyState(
                surface = surface,
                seekBarFocused = seekFocused || (scrub.isActive && !transportFocused),
                scrubbing = scrub.isActive,
                creditsPlaying = upNext?.returnsToCredits == true,
            ),
        )
        when (outcome) {
            KeyOutcome.Pass -> return false
            KeyOutcome.Swallow -> Unit
            is KeyOutcome.PlayPause -> {
                commitScrub()
                playPause(outcome.action)
                if (!surface.isPanel) controlsVisible = true
            }
            KeyOutcome.ToggleAndShow -> {
                playPause(PlayerRemoteKeys.Action.Toggle)
                controlsFocus = ControlsFocus.PLAY
                controlsVisible = true
            }
            is KeyOutcome.Scrub -> press(outcome.direction, outcome.isRepeat)
            KeyOutcome.CommitScrub -> commitScrub()
            KeyOutcome.ShowControls -> {
                controlsFocus = ControlsFocus.PLAY
                controlsVisible = true
            }
            KeyOutcome.Retry -> retry(automatic = false)
            KeyOutcome.NextEpisode ->
                if (upNext != null) viewModel.playUpNextNow() else nextEpisode?.let(viewModel::playEpisode)
            KeyOutcome.Leave -> onExit()
        }
        return true
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent(::handleKey),
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = false
                    // Focus belongs to the Compose controls alone.
                    isFocusable = false
                    // A picture has nothing to read, and must not be
                    // reachable behind a panel.
                    importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    applyCaptionStyle(CaptionStyling.fractionalScale(captionSize))
                }
            },
            update = {
                // A fresh resolve swaps the player under the same view.
                if (it.player !== player) it.player = player
                it.applyCaptionStyle(CaptionStyling.fractionalScale(captionSize))
            },
            modifier = Modifier.fillMaxSize(),
        )

        // Invisible focus target while nothing on screen can hold focus.
        Box(
            Modifier
                .fillMaxSize()
                .focusRequester(rootFocus)
                .focusProperties { canFocus = surface == PlayerSurface.BARE || surface == PlayerSurface.HAND_OFF }
                .focusable(),
        )

        val loadingItem = handingOffTo ?: spec.item.takeIf { !firstFrameSeen }
        if (loadingItem != null && trouble == null) {
            PlayerLoading(
                item = loadingItem,
                // The controls already carry the title.
                showTitle = surface != PlayerSurface.CONTROLS,
            )
        }

        val buffering = (playbackState == Player.STATE_BUFFERING && wantsPlay) || recovering
        var showSpinner by remember(spec) { mutableStateOf(false) }
        var stalled by remember(spec) { mutableStateOf(false) }
        LaunchedEffect(buffering, recovering) {
            stalled = recovering
            if (buffering) delay(SPINNER_DELAY_MS)
            showSpinner = buffering
            if (buffering && !recovering) {
                delay(STALL_MESSAGE_DELAY_MS - SPINNER_DELAY_MS)
                stalled = true
            }
        }
        if (showSpinner && loadingItem == null && trouble == null && upNext == null && !bedtime) {
            BufferingSpinner(stalled)
        }

        AnimatedVisibility(visible = surface == PlayerSurface.CONTROLS, enter = fadeIn(), exit = fadeOut()) {
            PlayerControls(
                item = spec.item,
                player = player,
                fallbackDurationSec = itemRuntimeSec,
                showsPause = wantsPlay && playbackState != Player.STATE_ENDED,
                chapters = chapters,
                trickplay = trickplay,
                mediaSourceId = spec.reportContext.mediaSourceId,
                firstFrameSeen = firstFrameSeen,
                hasTrackOptions = spec.audioOptions.size > 1 || spec.subtitleOptions.isNotEmpty(),
                hasNextEpisode = nextEpisode != null,
                hasEpisodes = episodes.size > 1,
                focus = controlFocus,
                scrubSeconds = scrubSeconds,
                onSeekFocus = { seekFocused = it },
                onTransportFocus = { transportFocused = it },
                onTogglePlay = { playPause(PlayerRemoteKeys.Action.Toggle) },
                onSkip = { delta -> seekTo(player.currentPosition / 1000.0 + delta) },
                onNextEpisode = { nextEpisode?.let(viewModel::playEpisode) },
                onEpisodes = { controlsFocus = ControlsFocus.EPISODES; overlay = PlayerOverlay.EPISODES },
                onChapters = { controlsFocus = ControlsFocus.CHAPTERS; overlay = PlayerOverlay.CHAPTERS },
                onOptions = { controlsFocus = ControlsFocus.OPTIONS; overlay = PlayerOverlay.OPTIONS },
            )
        }

        val segment = activeSegment
        if (segment != null && skipKind != null && firstFrameSeen && !surface.isPanel) {
            Box(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 150.dp), contentAlignment = Alignment.BottomEnd) {
                Button(
                    onClick = {
                        activeSegment = null
                        when (skipKind) {
                            MediaSegments.SkipKind.INTRO -> seekTo(segment.endSeconds)
                            MediaSegments.SkipKind.CREDITS -> viewModel.beginUpNextFromCreditsSkip {
                                seekTo(segment.endSeconds)
                            }
                        }
                    },
                    modifier = Modifier.focusRequester(skipFocus),
                ) {
                    Text(if (skipKind == MediaSegments.SkipKind.INTRO) "Skip intro" else "Skip credits")
                }
            }
        }

        skipToast?.let { PlayerToast(it) }

        when (surface) {
            PlayerSurface.OPTIONS -> OptionsPanel(
                spec = spec,
                sleepOption = if (SleepTimer.isActive(sleepMode)) viewModel.sleepOption else SleepTimer.Option.Off,
                showSpeed = viewModel.showsPlaybackSpeedControls(),
                currentRate = viewModel.effectivePlaybackRate(),
                onSelectAudio = { index ->
                    overlay = PlayerOverlay.NONE
                    viewModel.selectAudioTrack(index, player.currentPosition)
                },
                onSelectSubtitle = { index ->
                    overlay = PlayerOverlay.NONE
                    viewModel.selectSubtitleTrack(index, player.currentPosition)
                },
                onSetSleep = { option ->
                    overlay = PlayerOverlay.NONE
                    viewModel.setSleepOption(option)
                },
                onSetSpeed = { rate ->
                    overlay = PlayerOverlay.NONE
                    val set = viewModel.setPlaybackRate(rate)
                    player.setPlaybackSpeed(set.toFloat())
                    toast(SpokenCopy.speedChanged(set))
                },
            )
            PlayerSurface.EPISODES -> EpisodesPanel(
                episodes = episodes,
                currentId = spec.item.id,
                onPick = { picked ->
                    overlay = PlayerOverlay.NONE
                    viewModel.playEpisode(picked)
                },
            )
            PlayerSurface.CHAPTERS -> ChaptersPanel(
                chapters = chapters,
                currentIndex = Chapters.current(player.currentPosition / 1000.0, chapters)?.index,
                stills = chapterStills.takeIf { TrickplayFetchGate.mayFetch(firstFrameSeen) },
                onPick = { marker ->
                    overlay = PlayerOverlay.NONE
                    seekTo(marker.startSeconds)
                },
            )
            PlayerSurface.UP_NEXT -> upNext?.let { state ->
                UpNextPanel(state = state, onPlayNow = viewModel::playUpNextNow, onCancel = viewModel::cancelUpNext)
            }
            PlayerSurface.BEDTIME -> BedtimePanel(atEpisodeEnd = bedtimeAtEnd, onDismiss = viewModel::dismissBedtime)
            PlayerSurface.TROUBLE -> trouble?.let { current ->
                TroublePanel(
                    kind = current.kind,
                    kid = viewModel.session.profile.value?.isGrownUp != true,
                    onRetry = { retry(automatic = false) },
                    onUploadLog = { viewModel.uploadPlaybackLog(fromSettings = false) },
                    onExit = onExit,
                    onCarryOn = if (spec.local != null && current.item == null && current.kind.canCarryOn) {
                        {
                            carriedOn += current.kind
                            viewModel.clearPlayerTrouble()
                            player.play()
                        }
                    } else {
                        null
                    },
                )
            }
            else -> Unit
        }
    }

    BackHandler {
        val action = PlayerBack.resolve(
            panelUp = surface.isPanel,
            controlsVisible = controlsVisible,
            isPlaying = wantsPlay,
            launchFlash = launchFlash,
            scrubbing = scrub.isActive,
        )
        when (action) {
            PlayerBack.CLOSE_PANEL -> when (surface) {
                PlayerSurface.UP_NEXT -> viewModel.cancelUpNext()
                PlayerSurface.BEDTIME -> viewModel.dismissBedtime()
                PlayerSurface.OPTIONS, PlayerSurface.EPISODES, PlayerSurface.CHAPTERS -> {
                    // Closing a panel is input too: the controls behind it
                    // get their full few seconds.
                    lastInputAt = System.currentTimeMillis()
                    overlay = PlayerOverlay.NONE
                }
                else -> onExit()
            }
            PlayerBack.CANCEL_SCRUB -> clearScrub()
            PlayerBack.HIDE_CONTROLS -> {
                controlsVisible = false
                launchFlash = false
                controlsFocus = ControlsFocus.PLAY
            }
            PlayerBack.LEAVE -> onExit()
        }
    }
}

/** Focus requests made before the target is attached are dropped; keep asking briefly. */
internal suspend fun requestFocusWhenReady(target: FocusRequester, fallback: FocusRequester? = null) {
    repeat(20) {
        if (runCatching { target.requestFocus() }.getOrDefault(false)) return
        delay(30)
    }
    fallback?.let { runCatching { it.requestFocus() } }
}

private fun remoteKey(key: Key): RemoteKey = when (key) {
    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> RemoteKey.OK
    Key.DirectionLeft -> RemoteKey.LEFT
    Key.DirectionRight -> RemoteKey.RIGHT
    Key.DirectionUp -> RemoteKey.UP
    Key.DirectionDown -> RemoteKey.DOWN
    Key.MediaPlayPause -> RemoteKey.PLAY_PAUSE
    Key.MediaPlay -> RemoteKey.PLAY
    Key.MediaPause -> RemoteKey.PAUSE
    Key.MediaFastForward -> RemoteKey.FAST_FORWARD
    Key.MediaRewind -> RemoteKey.REWIND
    Key.MediaNext -> RemoteKey.NEXT
    Key.MediaStop -> RemoteKey.STOP
    else -> RemoteKey.OTHER
}

internal fun skippedToast(type: MediaSegment.SegmentType): String = when (type) {
    MediaSegment.SegmentType.RECAP -> "Skipped the recap"
    MediaSegment.SegmentType.PREVIEW -> "Skipped the preview"
    MediaSegment.SegmentType.COMMERCIAL -> "Skipped the commercial"
    else -> "Skipped the intro"
}

private fun PlayerView.applyCaptionStyle(scale: Float?) {
    val subtitle = subtitleView ?: return
    if (scale == null) {
        subtitle.setApplyEmbeddedStyles(true)
        subtitle.setApplyEmbeddedFontSizes(true)
        subtitle.setFractionalTextSize(androidx.media3.ui.SubtitleView.DEFAULT_TEXT_SIZE_FRACTION)
    } else {
        subtitle.setApplyEmbeddedFontSizes(false)
        subtitle.setFractionalTextSize(androidx.media3.ui.SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * scale)
        subtitle.setStyle(CaptionStyleCompat.DEFAULT)
    }
}
