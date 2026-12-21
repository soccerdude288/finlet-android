package app.finlet.android.playback

import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import app.finlet.core.playback.PlaybackDiagKind
import app.finlet.core.playback.PlaybackDiagnostics
import app.finlet.core.playback.PlaybackSample
import app.finlet.core.playback.PlaybackWatchdog
import app.finlet.core.playback.PlayerTimeControl
import app.finlet.core.playback.SeekTracker
import app.finlet.core.playback.WatchdogAction

/**
 * Bridges one ExoPlayer to the ported stall watchdog: samples the player on
 * the host cadence ([tick], ~1s), feeds the state machine, and executes the
 * intervention ladder — nudge (pause/play flick), flush (stop/prepare
 * reload), fresh resolve (new URL from the server), surface panel (hand the
 * problem to the user). Everything is recorded to the shared diagnostics
 * ring, mirroring the iOS PlayerModel wiring.
 */
class WatchdogDriver(
    private val player: Player,
    private val onFreshResolve: () -> Unit,
    private val onSurfacePanel: () -> Unit,
    /** True while a panel owns the screen: nothing is stuck, so hold fire. */
    private val isSuspended: () -> Boolean = { false },
    private val onRecovered: () -> Unit = {},
    private val diagnostics: PlaybackDiagnostics = PlaybackDiagnostics.shared,
) {
    private val watchdog = PlaybackWatchdog()
    private var itemReadySeen = false
    private val seeks = SeekTracker()

    /** From the first intervention until playback really resumes. */
    private var stallEpisodeActive = false

    private fun now(): Double = SystemClock.elapsedRealtime() / 1000.0

    val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                itemReadySeen = true
                seeks.playerReady()
            }
            diagnostics.record(
                PlaybackDiagKind.TIME_CONTROL,
                "state=${stateName(playbackState)}",
            )
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            diagnostics.record(
                PlaybackDiagKind.TIME_CONTROL,
                if (isPlaying) "playing" else "notPlaying",
            )
            if (isPlaying && stallEpisodeActive) {
                stallEpisodeActive = false
                diagnostics.record(PlaybackDiagKind.RECOVERED, "playing again")
                onRecovered()
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                seeks.seekIssued(now(), playerIdle = player.playbackState == Player.STATE_IDLE)
                diagnostics.record(
                    PlaybackDiagKind.SEEK,
                    "to=${newPosition.positionMs / 1000.0}",
                )
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            seeks.playerFailed()
            diagnostics.record(
                PlaybackDiagKind.ERROR,
                "${error.errorCodeName}: ${error.message}",
            )
        }
    }

    /** Arms the load-timeout deadline (watchdog class 4). */
    fun noteItemCreated() {
        watchdog.noteItemCreated(now())
        diagnostics.record(PlaybackDiagKind.LIFECYCLE, "itemCreated")
    }

    /** The same player was prepared again (Retry): a fresh ladder and load deadline. */
    fun noteRestarted() {
        watchdog.reset()
        itemReadySeen = false
        noteItemCreated()
    }

    /** One observation; call ~1×/s from the host loop. */
    fun tick() {
        val positionMs = player.currentPosition
        val sample = PlaybackSample(
            wallClock = now(),
            mediaTime = positionMs / 1000.0,
            timeControl = when {
                player.isPlaying -> PlayerTimeControl.PLAYING
                !player.playWhenReady -> PlayerTimeControl.PAUSED
                else -> PlayerTimeControl.WAITING
            },
            itemReady = itemReadySeen,
            bufferAheadSeconds =
                (player.bufferedPosition - positionMs).coerceAtLeast(0) / 1000.0,
            // Ended, failed, and held by another app's audio focus are not
            // stalls; neither is anything behind a panel.
            wantsPlay = player.playWhenReady &&
                player.playbackState != Player.STATE_ENDED &&
                player.playerError == null &&
                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
                !isSuspended(),
            inSeek = seeks.inSeek(now()),
        )
        val action = watchdog.ingest(sample)
        if (action == WatchdogAction.NONE) return

        diagnostics.record(PlaybackDiagKind.STALL_DETECTED, "action=$action")
        stallEpisodeActive = true
        when (action) {
            WatchdogAction.NUDGE -> {
                diagnostics.record(PlaybackDiagKind.INTERVENTION, "nudge")
                player.pause()
                player.play()
            }
            WatchdogAction.FLUSH_SEEK -> {
                diagnostics.record(PlaybackDiagKind.INTERVENTION, "flushSeek@${positionMs}ms")
                // Media3's flush: stop keeps the item, prepare reloads it.
                player.stop()
                player.prepare()
                player.seekTo(positionMs)
                player.play()
            }
            WatchdogAction.FRESH_RESOLVE -> {
                diagnostics.record(PlaybackDiagKind.INTERVENTION, "freshResolve")
                onFreshResolve()
            }
            WatchdogAction.SURFACE_PANEL -> {
                diagnostics.record(PlaybackDiagKind.INTERVENTION, "surfacePanel")
                onSurfacePanel()
            }
            WatchdogAction.NONE -> {}
        }
        watchdog.noteInterventionExecuted(action, now())
    }

    private fun stateName(state: Int): String = when (state) {
        Player.STATE_IDLE -> "idle"
        Player.STATE_BUFFERING -> "buffering"
        Player.STATE_READY -> "ready"
        Player.STATE_ENDED -> "ended"
        else -> "unknown($state)"
    }
}
