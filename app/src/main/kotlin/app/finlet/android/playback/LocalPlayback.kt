package app.finlet.android.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import app.finlet.core.jellyfin.MediaSegment
import java.io.File
import androidx.media3.common.MediaItem as ExoMediaItem

/** A subtitle file saved beside a video. */
data class LocalSubtitle(val index: Int, val path: String, val format: String, val language: String?, val label: String)

/** How to play a saved file: what is chosen, by its place in the file. */
data class LocalPlayback(
    /** Place among the file's audio tracks; null = its own default. */
    val audioOrdinal: Int? = null,
    val audioLanguage: String? = null,
    /** Place among the file's own subtitle tracks. */
    val subtitleOrdinal: Int? = null,
    val subtitleLanguage: String? = null,
    /** The chosen [subtitles] entry, when the choice is a file of its own. */
    val subtitleFileIndex: Int? = null,
    val subtitles: List<LocalSubtitle> = emptyList(),
    val segments: List<MediaSegment> = emptyList(),
) {
    val subtitlesOn: Boolean get() = subtitleOrdinal != null || subtitleFileIndex != null

    internal fun configurations(): List<ExoMediaItem.SubtitleConfiguration> = subtitles.map {
        ExoMediaItem.SubtitleConfiguration.Builder(Uri.fromFile(File(it.path)))
            .setId(subtitleId(it.index))
            .setMimeType(
                when (it.format) {
                    "vtt" -> MimeTypes.TEXT_VTT
                    "ass" -> MimeTypes.TEXT_SSA
                    else -> MimeTypes.APPLICATION_SUBRIP
                }
            )
            .setLanguage(it.language)
            .setLabel(it.label)
            .build()
    }

    companion object {
        internal fun subtitleId(index: Int): String = "finlet-sub-$index"

        /**
         * Saved transcodes are fragmented MP4s whose index is at the end;
         * without this flag Media3 plays them but cannot seek or resume.
         */
        @OptIn(UnstableApi::class)
        internal fun mediaSourceFactory(context: Context): DefaultMediaSourceFactory {
            val extractors = DefaultExtractorsFactory()
                .setFragmentedMp4ExtractorFlags(FragmentedMp4Extractor.FLAG_READ_MFRA_FOR_SEEK_MAP)
            return DefaultMediaSourceFactory(DefaultDataSource.Factory(context), extractors)
        }
    }
}

/** Picks the chosen tracks once the player has read what the file holds. */
internal class LocalTrackPicker(private val player: ExoPlayer, private val local: LocalPlayback) : Player.Listener {
    private var picked = false

    init {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !local.subtitlesOn)
            .build()
    }

    override fun onTracksChanged(tracks: Tracks) {
        if (picked || tracks.isEmpty) return
        picked = true
        val parameters = player.trackSelectionParameters.buildUpon()
        choose(tracks, C.TRACK_TYPE_AUDIO, local.audioOrdinal, local.audioLanguage)?.let(parameters::setOverrideForType)
        val text = local.subtitleFileIndex?.let { index ->
            groups(tracks, C.TRACK_TYPE_TEXT).firstOrNull { id(it).endsWith(LocalPlayback.subtitleId(index)) }
                ?.let { TrackSelectionOverride(it.mediaTrackGroup, 0) }
        } ?: choose(tracks, C.TRACK_TYPE_TEXT, local.subtitleOrdinal, local.subtitleLanguage)
        text?.let(parameters::setOverrideForType)
        player.trackSelectionParameters = parameters.build()
    }

    private fun groups(tracks: Tracks, type: Int): List<Tracks.Group> = tracks.groups.filter { it.type == type }

    private fun id(group: Tracks.Group): String = group.mediaTrackGroup.getFormat(0).id.orEmpty()

    /** The file's own nth track; when that isn't there, the same language. */
    private fun choose(tracks: Tracks, type: Int, ordinal: Int?, language: String?): TrackSelectionOverride? {
        if (ordinal == null) return null
        val own = groups(tracks, type).filterNot { "finlet-sub-" in id(it) }
        val group = own.getOrNull(ordinal)
            ?: own.firstOrNull { language != null && it.mediaTrackGroup.getFormat(0).language == language }
            ?: return null
        return TrackSelectionOverride(group.mediaTrackGroup, 0)
    }
}
