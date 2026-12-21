package app.finlet.core.download

import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.MediaSegment
import app.finlet.core.playback.ByteFormat
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Port of the download half of MovieTime/Core/AppModels.swift.

@Serializable
enum class DownloadPhase {
    @SerialName("queued") QUEUED,
    @SerialName("downloading") DOWNLOADING,

    /** Paused by the viewer; the partial file stays, so Resume continues. */
    @SerialName("paused") PAUSED,
    @SerialName("done") DONE,
    @SerialName("failed") FAILED,
}

@Serializable
enum class DownloadFailureReason {
    @SerialName("insufficientStorage") INSUFFICIENT_STORAGE,

    /** The server answered, and would not give the file (404, 5xx that stayed). A refused sign-in (401) waits. */
    @SerialName("server") SERVER,

    /** The server lets this account watch it and not download it (403 from the file itself). */
    @SerialName("notAllowed") NOT_ALLOWED,

    /** The transfer kept breaking, or what arrived was not the whole title. */
    @SerialName("interrupted") INTERRUPTED,
}

@Serializable
enum class DownloadQuality(
    val displayName: String,
    /**
     * Bitrate ceiling used when the server must transcode for download.
     * Original copies the source, so its "ceiling" is only a sentinel.
     */
    val maxBitrate: Int,
) {
    @SerialName("original") ORIGINAL("Original", 120_000_000),
    @SerialName("high") HIGH("High", 12_000_000),
    @SerialName("standard") STANDARD("Standard", 4_000_000),

    /** A small copy for limited storage. Declared last so menus read big to small. */
    @SerialName("low") LOW("Low", 1_000_000);

    val isOriginal: Boolean get() = this == ORIGINAL

    /** What a transcoded copy costs per second: the video cap plus the audio riding along. */
    val estimatedBitrate: Int
        get() = if (isOriginal) maxBitrate else maxBitrate + AUDIO_ALLOWANCE_BITS_PER_SECOND

    /**
     * Frame ceiling sent with the bitrate cap, or null for none. A bitrate
     * ceiling alone lets the server keep a 1080p frame and starve it.
     */
    val maxFrame: Pair<Int, Int>? get() = if (this == LOW) 854 to 480 else null

    /**
     * Whether this tier makes a smaller file than the source; null when the
     * runtime or the source size is unknown.
     */
    fun shrinks(runtimeTicks: Long?, sourceSize: Long?): Boolean? {
        if (isOriginal) return false
        if (runtimeTicks == null || runtimeTicks <= 0 || sourceSize == null || sourceSize <= 0) return null
        return DownloadEstimates.bytes(estimatedBitrate, runtimeTicks) < sourceSize
    }

    companion object {
        const val AUDIO_ALLOWANCE_BITS_PER_SECOND = 256_000

        fun fromName(name: String?): DownloadQuality? = entries.firstOrNull { it.name == name }
    }
}

/**
 * One audio or subtitle track of a saved title, as the player's panel lists
 * it. [index] is the server's stream index, the number every panel uses.
 */
@Serializable
data class SavedTrack(
    val index: Int,
    val label: String,
    val language: String? = null,
    val isDefault: Boolean = false,
    /** Place among the file's own tracks of this kind; null for a sidecar. */
    val ordinal: Int? = null,
    /** Subtitle file next to the video (a plain name in the record's folder). */
    val fileName: String? = null,
    /** "srt", "vtt" or "ass", for a sidecar. */
    val format: String? = null,
)

/**
 * One saved (or saving) title. Carries enough to list, judge and play it with
 * no network. Never holds a token, an address with one, or a user's watch
 * state: every profile on this TV reads the same record.
 */
@Serializable
data class DownloadRecord(
    val serverId: String,
    val itemId: String,
    val phase: DownloadPhase,
    /** 0...1; stays 0 while the server cannot say how long the file will be. */
    val progress: Double = 0.0,
    /** Bytes on disk so far. */
    val bytesWritten: Long = 0,
    /** Exact size, once known. */
    val totalBytes: Long? = null,
    /** Best guess at the size while [totalBytes] is unknown (a transcode). */
    val estimatedBytes: Long? = null,
    /** The full item as the server described it, without anyone's watch state. */
    val item: MediaItem,
    /** The series an episode belongs to, or the box set a member was saved with. */
    val groupId: String? = null,
    /**
     * An episode's series rating, so the kid gate can judge it with no server.
     * "" = known unrated; null = unknown, which the gate treats as blocked.
     */
    val seriesRating: String? = null,
    val createdAt: Long = 0,
    val quality: DownloadQuality = DownloadQuality.STANDARD,
    val failureReason: DownloadFailureReason? = null,
    /** The version of a multi-version title that was asked for; null = the primary. */
    val mediaSourceId: String? = null,
    /** Who asked, so the transfer can use their sign-in. An id, never a token. Null = they are gone. */
    val requestedBy: String? = null,
    /** This record's own folder, named by this app (see [DownloadNames]). */
    val folder: String = "",
    /** The finished video inside [folder]. */
    val fileName: String? = null,
    /** Proof that a partial file still matches the server's (Last-Modified or ETag). */
    val validator: String? = null,
    val artwork: Set<String> = emptySet(),
    val audio: List<SavedTrack> = emptyList(),
    val subtitles: List<SavedTrack> = emptyList(),
    val segments: List<MediaSegment> = emptyList(),
) {
    val key: DownloadKey get() = DownloadKey(serverId, itemId)

    val isUnfinished: Boolean get() = phase != DownloadPhase.DONE

    fun hasArtwork(kind: ImageKind): Boolean = kind.wire in artwork
}

/** Records are keyed by server: two servers may use the same item id. */
data class DownloadKey(val serverId: String, val itemId: String)

/** A saved series or box set itself, for its offline page. */
@Serializable
data class SavedGroup(
    val serverId: String,
    val item: MediaItem,
    val folder: String,
    val artwork: Set<String> = emptySet(),
) {
    val key: DownloadKey get() = DownloadKey(serverId, item.id)
}

/** A download reached the end, one way or the other. Restored failures are never events. */
sealed interface DownloadEvent {
    val record: DownloadRecord

    data class Completed(override val record: DownloadRecord) : DownloadEvent
    data class Failed(override val record: DownloadRecord) : DownloadEvent
}

/** The size text on a Save menu row: exact for Original, "~" for the rest. */
fun DownloadQuality.sizeText(bytes: Long): String = (if (isOriginal) "" else "~") + ByteFormat.string(bytes)
