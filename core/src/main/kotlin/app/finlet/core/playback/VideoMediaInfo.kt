package app.finlet.core.playback

import app.finlet.core.jellyfin.MediaSourceInfo
import java.util.Locale

// VideoMediaInfo
// A small, display-ready summary of a video's primary media source — file
// type, size, resolution, and codecs — surfaced on the detail screen and in
// the download quality menu. Built from a MediaSourceInfo.
//
// Port of MovieTime/Core/VideoMediaInfo.swift.

data class VideoMediaInfo(
    /** "mkv", "mp4" (or an FFmpeg probe list — see [primaryContainer]). */
    val container: String? = null,
    val sizeBytes: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    /** "h264", "hevc" */
    val videoCodec: String? = null,
    /** "aac", "eac3" */
    val audioCodec: String? = null,
    /** 2, 6, 8 */
    val audioChannels: Int? = null,
) {
    val fileTypeText: String?
        get() = primaryContainer(container)?.uppercase(Locale.ROOT)

    val sizeText: String? get() = sizeBytes?.let(ByteFormat::string)

    val resolutionText: String?
        get() {
            val h = height ?: return null
            if (h <= 0) return null
            return when {
                h >= 2160 -> "4K"
                h >= 1400 -> "1440p"
                h >= 1000 -> "1080p"
                h >= 700 -> "720p"
                h >= 540 -> "576p"
                else -> "480p"
            }
        }

    val videoCodecText: String? get() = videoCodec?.let(::codecName)

    val audioText: String?
        get() {
            val codec = audioCodec?.takeIf { it.isNotEmpty() } ?: return null
            val name = codecName(codec)
            val layout = channelLayout(audioChannels) ?: return name
            return "$name $layout"
        }

    /**
     * Ordered, non-empty chips for the detail info line:
     * e.g. ["MKV", "2.3 GB", "1080p", "H.264", "AAC 5.1"].
     */
    val chips: List<String>
        get() = listOfNotNull(fileTypeText, sizeText, resolutionText, videoCodecText, audioText)

    companion object {
        /** Build from the primary media source of a PlaybackInfo response. */
        fun from(source: MediaSourceInfo): VideoMediaInfo {
            val streams = source.mediaStreams.orEmpty()
            val video = streams.firstOrNull { it.type.equals("Video", ignoreCase = true) }
            val audio = streams.firstOrNull {
                it.type.equals("Audio", ignoreCase = true) && it.isDefault == true
            } ?: streams.firstOrNull { it.type.equals("Audio", ignoreCase = true) }
            return VideoMediaInfo(
                container = source.container,
                sizeBytes = source.size,
                width = video?.width,
                height = video?.height,
                videoCodec = video?.codec,
                audioCodec = audio?.codec,
                audioChannels = audio?.channels,
            )
        }

        /**
         * Jellyfin's PlaybackInfo often reports the container as the FFmpeg
         * demuxer probe list (e.g. "mov,mp4,m4a,3gp,3g2,mj2"); collapse it to
         * a single sensible extension for display and for the download
         * filename.
         */
        fun primaryContainer(raw: String?): String? {
            if (raw.isNullOrEmpty()) return null
            val parts = raw.split(',')
                .map { it.trim().lowercase(Locale.ROOT) }
                .filter { it.isNotEmpty() }
            if (parts.isEmpty()) return null
            val preferred = listOf("mp4", "mkv", "mov", "m4v", "webm", "avi", "ts", "m2ts")
            return preferred.firstOrNull { it in parts } ?: parts.first()
        }

        // Formatting helpers

        internal fun codecName(raw: String): String = when (raw.lowercase(Locale.ROOT)) {
            "h264", "avc" -> "H.264"
            "hevc", "h265" -> "HEVC"
            "mpeg2video" -> "MPEG-2"
            "vp9" -> "VP9"
            "av1" -> "AV1"
            "aac" -> "AAC"
            "ac3" -> "Dolby"
            "eac3" -> "Dolby+"
            "truehd" -> "TrueHD"
            "dts" -> "DTS"
            "flac" -> "FLAC"
            "mp3" -> "MP3"
            "opus" -> "Opus"
            else -> raw.uppercase(Locale.ROOT)
        }

        internal fun channelLayout(channels: Int?): String? = when {
            channels == 1 -> "Mono"
            channels == 2 -> "Stereo"
            channels == 6 -> "5.1"
            channels == 7 -> "6.1"
            channels == 8 -> "7.1"
            channels != null && channels > 0 -> "${channels}ch"
            else -> null
        }
    }
}

// Byte formatting

/**
 * File-size formatting in the style of Foundation's ByteCountFormatter
 * `.file` count style: decimal (1000-based) units, adaptive precision
 * (0 decimals for KB, 1 for MB, 2 for GB and up), trailing zeros trimmed,
 * numeric output even for zero.
 */
object ByteFormat {
    private val units = listOf("KB", "MB", "GB", "TB", "PB")

    /** "2.3 GB", "412 MB". Prefixed with "~" by callers for estimates. */
    fun string(bytes: Long): String {
        if (bytes == 1L) return "1 byte"
        if (bytes < 1000L) return "$bytes bytes"
        var value = bytes.toDouble()
        var unitIndex = -1
        while (value >= 1000.0 && unitIndex < units.size - 1) {
            value /= 1000.0
            unitIndex += 1
        }
        val decimals = when (units[unitIndex]) {
            "KB" -> 0
            "MB" -> 1
            else -> 2
        }
        var number = String.format(Locale.getDefault(), "%.${decimals}f", value)
        if (decimals > 0) {
            number = number.trimEnd('0').trimEnd { !it.isDigit() }
        }
        return "$number ${units[unitIndex]}"
    }
}
