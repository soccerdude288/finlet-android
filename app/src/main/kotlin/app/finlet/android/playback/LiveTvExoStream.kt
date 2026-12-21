package app.finlet.android.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import app.finlet.core.livetv.LiveTvPlaybackPlan
import app.finlet.core.livetv.LiveTvStream
import app.finlet.core.livetv.LiveTvTrack
import java.util.Locale

/** ExoPlayer set up for a broadcast. One per player screen; [release] it with the screen. */
@OptIn(UnstableApi::class)
class LiveTvExoStream(context: Context) : LiveTvStream {

    override var listener: LiveTvStream.Listener? = null

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setLoadControl(
            // About what VLC keeps on the Apple TV before it starts; the cap
            // is small because a live feed can't be read ahead, only piled up
            // while paused.
            DefaultLoadControl.Builder().setBufferDurationsMs(10_000, 20_000, 1_500, 2_500).build()
        )
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    private val http = DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(8_000)
        .setReadTimeoutMs(12_000)

    // The engine decides when to reconnect and when to tune afresh, so a load
    // gives up after one quiet retry.
    private val errorPolicy = DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount = */ 1)

    private val transportStream = ProgressiveMediaSource.Factory(
        http,
        DefaultExtractorsFactory()
            // A tuner sends one programme; some name others in the PAT.
            .setTsExtractorMode(TsExtractor.MODE_SINGLE_PMT)
            // Broadcast H.264 may start at a recovery point with no IDR frame,
            // and may lack access unit delimiters.
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )
            // Captions ride inside the video; these stand in when the
            // broadcaster leaves out the caption descriptor.
            .setTsSubtitleFormats(
                listOf(
                    Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608).setAccessibilityChannel(1).build(),
                    Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA708).setAccessibilityChannel(1).build(),
                )
            ),
    ).setLoadErrorHandlingPolicy(errorPolicy)

    private val hls = HlsMediaSource.Factory(http).setLoadErrorHandlingPolicy(errorPolicy)

    private var sawFrame = false
    private var refused = false

    init {
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() = frame()

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> listener?.onBuffering(true)
                    Player.STATE_READY -> {
                        listener?.onBuffering(false)
                        // A radio channel has no frame to wait for.
                        if (!player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) frame()
                    }
                    Player.STATE_ENDED -> listener?.onDropped()
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // Once it has played, a decode error is a bad patch of signal.
                if (!sawFrame && error.isMediaFailure()) refuse() else listener?.onDropped()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                listener?.onPausedChanged(!playWhenReady)
            }

            override fun onTracksChanged(tracks: Tracks) {
                // A channel with a picture and no sound (or the reverse) would
                // otherwise just play that way.
                val unplayable = listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO).any {
                    tracks.containsType(it) && !tracks.isTypeSupported(it, /* allowExceedsCapabilities = */ true)
                }
                if (unplayable) refuse() else publish(tracks)
            }
        })
    }

    private fun frame() {
        sawFrame = true
        listener?.onFirstFrame()
    }

    private fun refuse() {
        if (refused) return
        refused = true
        listener?.onUnsupported()
    }

    override fun play(plan: LiveTvPlaybackPlan) {
        sawFrame = false
        refused = false
        val item = MediaItem.fromUri(plan.url)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverrides()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        player.setMediaSource(if (plan.isHls) hls.createMediaSource(item) else transportStream.createMediaSource(item))
        player.prepare()
        player.playWhenReady = true
    }

    override fun stop() {
        player.stop()
        // Takes the last picture down too, or the old channel would sit
        // frozen behind the new one's name.
        player.clearMediaItems()
    }

    override fun setPaused(paused: Boolean) {
        player.playWhenReady = !paused
    }

    override val positionMillis: Long get() = player.currentPosition

    override val isHeld: Boolean
        get() = !player.playWhenReady || player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE

    override fun selectAudio(id: String) = select(id, C.TRACK_TYPE_AUDIO)

    override fun selectCaptions(id: String?) {
        if (id != null) {
            select(id, C.TRACK_TYPE_TEXT)
        } else {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        }
    }

    private fun select(id: String, type: Int) {
        val (groupIndex, trackIndex) = id.split(':').map { it.toInt() }
        val group = player.currentTracks.groups.getOrNull(groupIndex)?.takeIf { it.type == type } ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
            .build()
    }

    private fun publish(tracks: Tracks) {
        fun list(type: Int, fallback: String): List<LiveTvTrack> {
            val found = tracks.groups.withIndex().filter { it.value.type == type }.flatMap { (groupIndex, group) ->
                (0 until group.length).filter { group.isTrackSupported(it) }.map { Triple(groupIndex, it, group) }
            }
            val names = LiveTvTrackNames.names(
                found.map { (_, track, group) -> group.getTrackFormat(track).language }, fallback, Locale.getDefault(),
            )
            return found.mapIndexed { index, (groupIndex, track, group) ->
                LiveTvTrack("$groupIndex:$track", names[index], group.isTrackSelected(track))
            }
        }
        listener?.onTracks(list(C.TRACK_TYPE_AUDIO, "Audio"), list(C.TRACK_TYPE_TEXT, "Captions"))
    }

    fun release() {
        listener = null
        player.release()
    }
}

/** Parsing (3xxx), decoding (4xxx) and audio output (5xxx) errors: this device and this stream don't get on. */
private fun PlaybackException.isMediaFailure(): Boolean = errorCode in 3_000..5_999
