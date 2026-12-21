package app.finlet.android.playback

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import app.finlet.android.PlaybackSpec
import app.finlet.android.PlayerChrome
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinTicks
import app.finlet.core.jellyfin.MediaItem
import androidx.media3.common.MediaItem as ExoMediaItem

/** Builds the ExoPlayer and the media session for one [PlaybackSpec]. */
object PlayerSetup {

    /**
     * A player that behaves as a TV app should: it takes audio focus (and
     * pauses when another app takes it), and pauses when headphones drop.
     */
    @OptIn(UnstableApi::class)
    fun player(context: Context, spec: PlaybackSpec, artworkUrl: String?, playWhenReady: Boolean): ExoPlayer =
        ExoPlayer.Builder(context)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .apply { if (spec.local != null) setMediaSourceFactory(LocalPlayback.mediaSourceFactory(context)) }
            .build()
            .apply {
                spec.local?.let { addListener(LocalTrackPicker(this, it)) }
                setMediaItem(mediaItem(spec, artworkUrl), spec.startPositionMs)
                this.playWhenReady = playWhenReady
            }

    private fun mediaItem(spec: PlaybackSpec, artworkUrl: String?): ExoMediaItem =
        ExoMediaItem.Builder()
            .setMediaId(spec.item.id)
            .setUri(spec.url)
            .apply { spec.mimeType?.let { setMimeType(it) } }
            .apply { spec.local?.let { setSubtitleConfigurations(it.configurations()) } }
            .setMediaMetadata(metadata(spec.item, artworkUrl))
            .build()

    private fun metadata(item: MediaItem, artworkUrl: String?): MediaMetadata {
        val line = PlayerChrome.episodeLine(item)
        return MediaMetadata.Builder()
            .setTitle(item.name)
            .setDisplayTitle(item.name)
            .setSubtitle(line.ifEmpty { null })
            .setArtist(line.ifEmpty { null })
            .setAlbumTitle(item.seriesName)
            .setDescription(item.overview)
            .setReleaseYear(item.productionYear)
            .setArtworkUri(artworkUrl?.let(Uri::parse))
            .setMediaType(
                when (item.type) {
                    JellyfinItemType.EPISODE -> MediaMetadata.MEDIA_TYPE_TV_SHOW
                    JellyfinItemType.MOVIE -> MediaMetadata.MEDIA_TYPE_MOVIE
                    else -> MediaMetadata.MEDIA_TYPE_VIDEO
                }
            )
            .apply {
                item.runTimeTicks?.let { setDurationMs((JellyfinTicks.seconds(it) * 1000).toLong()) }
            }
            .build()
    }

    /**
     * The session remote media keys, Assistant and the system "now playing"
     * card drive. Speed is never offered through it: it is a grown-up control
     * and lives in the player's own menu. Next is the series' next episode.
     */
    @OptIn(UnstableApi::class)
    fun session(context: Context, player: Player, onNext: () -> Unit): MediaSession? = runCatching {
        MediaSession.Builder(context, player)
            .setId("finlet-${System.nanoTime()}")
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    // The builder's defaults, not super.onConnect: in Media3
                    // 1.11 that returns an "unimplemented" placeholder.
                    val defaults = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller).build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                        .setAvailablePlayerCommands(
                            defaults.availablePlayerCommands.buildUpon()
                                .remove(Player.COMMAND_SET_SPEED_AND_PITCH)
                                .build()
                        )
                        .build()
                }

                override fun onMediaButtonEvent(
                    session: MediaSession,
                    controllerInfo: MediaSession.ControllerInfo,
                    intent: Intent,
                ): Boolean {
                    val event = keyEvent(intent) ?: return false
                    if (event.keyCode != KeyEvent.KEYCODE_MEDIA_NEXT) return false
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) onNext()
                    return true
                }
            })
            .build()
    }.getOrNull()

    private fun keyEvent(intent: Intent): KeyEvent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
        }
}
