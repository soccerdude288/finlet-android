package app.finlet.core.jellyfin

import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.SerialName
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.contentOrNull

// Jellyfin DTOs (subset used by Finlet). The API uses PascalCase keys;
// every field maps via @SerialName. Times are in ticks: 1s = 10_000_000.

/** The one Json configuration every Jellyfin decode/encode goes through. */
val JellyfinJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

object JellyfinTicks {
    const val PER_SECOND: Long = 10_000_000L

    fun seconds(ticks: Long): Double = ticks.toDouble() / PER_SECOND

    fun ticks(fromSeconds: Double): Long = (fromSeconds * PER_SECOND).toLong()
}

/**
 * Parser for Jellyfin's .NET-flavored ISO-8601 timestamps
 * ("2024-05-01T20:11:04.1234567Z"). java.time handles up to 9 fractional
 * digits natively; offset forms are accepted as a fallback.
 */
object JellyfinDate {
    fun parse(string: String?): Instant? {
        if (string.isNullOrEmpty()) return null
        runCatching { return Instant.parse(string) }
        return runCatching { OffsetDateTime.parse(string).toInstant() }.getOrNull()
    }
}

@Serializable
data class PublicSystemInfo(
    @SerialName("Id") val id: String,
    @SerialName("ServerName") val serverName: String? = null,
    @SerialName("Version") val version: String? = null,
    @SerialName("LocalAddress") val localAddress: String? = null,
)

@Serializable
data class JellyfinUser(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String,
    @SerialName("HasPassword") val hasPassword: Boolean = false,
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null,
    @SerialName("Policy") val policy: Policy? = null,
    /**
     * Cached without a policy, and the server hasn't said who this is since:
     * not a grown-up until it does. Never stored or sent.
     */
    @Transient val rightsUnconfirmed: Boolean = false,
) {
    @Serializable
    data class Policy(
        @SerialName("IsAdministrator") val isAdministrator: Boolean? = null,
        @SerialName("MaxParentalRating") val maxParentalRating: Int? = null,
    )

    /**
     * Grown-up profiles get the lock badge and require a password gate.
     *
     * The server's own policy decides when it has said anything:
     * - an administrator is a grown-up, always;
     * - an account with a Max Parental Rating is a kid, whatever its password
     *   flag says. Jellyfin 12 reports `HasPassword: true` for every account,
     *   kids with no password included, and the cap is real policy the server
     *   enforces too;
     * - with no cap, the old rule: a password means a grown-up. Only once the
     *   server has answered, though: see [rightsUnconfirmed].
     *
     * Computed, never stored, so a record cached before a rule change is
     * judged by the current rule the moment it is read back.
     */
    val isGrownUp: Boolean
        get() = when {
            policy?.isAdministrator == true -> true
            policy?.maxParentalRating != null -> false
            rightsUnconfirmed -> false
            else -> hasPassword
        }

    /**
     * This record as it may enter a session on this device's own word. With no
     * policy to go by, "has a password" proves nothing on Jellyfin 12.
     */
    fun untilConfirmed(): JellyfinUser =
        if (policy == null && hasPassword) copy(rightsUnconfirmed = true) else this

    /** The record itself, judged without waiting for the server. */
    fun asRecorded(): JellyfinUser = if (rightsUnconfirmed) copy(rightsUnconfirmed = false) else this

    /**
     * This record, keeping [previous]'s policy when this one carries none.
     * A bare record would otherwise turn a capped kid back into a grown-up.
     */
    fun keepingPolicyOf(previous: JellyfinUser?): JellyfinUser =
        if (policy == null && previous?.id == id && previous.policy != null) copy(policy = previous.policy) else this
}

@Serializable
data class AuthenticationResult(
    @SerialName("AccessToken") val accessToken: String,
    @SerialName("User") val user: JellyfinUser,
    @SerialName("ServerId") val serverId: String? = null,
)

/**
 * One Quick Connect attempt's server-side state (POST /QuickConnect/Initiate
 * and GET /QuickConnect/Connect share this shape). [code] is what the user
 * types into another signed-in Jellyfin client; [secret] is this device's
 * private handle for polling and the final token exchange. Initiate
 * responses may omit the flag — absent means "not yet".
 */
@Serializable
data class QuickConnectResult(
    @SerialName("Secret") val secret: String,
    @SerialName("Code") val code: String,
    @SerialName("Authenticated") val authenticated: Boolean = false,
)

@Serializable(with = JellyfinItemTypeSerializer::class)
enum class JellyfinItemType(val wire: String) {
    MOVIE("Movie"),
    SERIES("Series"),
    SEASON("Season"),
    EPISODE("Episode"),
    VIDEO("Video"),
    BOX_SET("BoxSet"),
    PLAYLIST("Playlist"),
    COLLECTION_FOLDER("CollectionFolder"),

    // Live TV: grown-up only by identity, see LiveTvPolicy.
    TV_CHANNEL("TvChannel"),
    LIVE_TV_CHANNEL("LiveTvChannel"),
    PROGRAM("Program"),
    LIVE_TV_PROGRAM("LiveTvProgram"),
    RECORDING("Recording"),

    /**
     * A cast/crew member as its own library item. Only grown-up search asks
     * for these; they carry no rating, so the kid gate hides them anyway.
     */
    PERSON("Person"),
    UNKNOWN("Unknown"),
}

object JellyfinItemTypeSerializer : KSerializer<JellyfinItemType> {
    override val descriptor =
        PrimitiveSerialDescriptor("JellyfinItemType", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: JellyfinItemType) {
        encoder.encodeString(value.wire)
    }

    override fun deserialize(decoder: Decoder): JellyfinItemType {
        val raw = decoder.decodeString()
        return JellyfinItemType.entries.firstOrNull { it.wire == raw }
            ?: JellyfinItemType.UNKNOWN
    }
}

@Serializable
data class UserItemData(
    @SerialName("PlaybackPositionTicks") val playbackPositionTicks: Long? = null,
    @SerialName("PlayedPercentage") val playedPercentage: Double? = null,
    @SerialName("Played") val played: Boolean? = null,
    @SerialName("IsFavorite") val isFavorite: Boolean? = null,
    /**
     * ISO-8601 timestamp of the user's last playback on ANY device — the
     * tiebreaker when merging the server's resume position with the local
     * one. Kept as the raw string (serialization-stable); see [lastPlayed].
     */
    @SerialName("LastPlayedDate") val lastPlayedDate: String? = null,
) {
    val lastPlayed: Instant? get() = JellyfinDate.parse(lastPlayedDate)
}

/** One chapter marker of an item (full dto only — listing responses omit it). */
@Serializable
data class ChapterInfo(
    @SerialName("Name") val name: String? = null,
    @SerialName("StartPositionTicks") val startPositionTicks: Long? = null,
    @SerialName("ImageIndex") val imageIndex: Int? = null,
) {
    val startSeconds: Double get() = JellyfinTicks.seconds(startPositionTicks ?: 0)
}

/**
 * One cast/crew member of an item (full dto only). [id] is the person's own
 * item id, so their Primary image resolves through the normal item-image
 * endpoint.
 */
@Serializable
data class PersonInfo(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String,
    /** Character or job ("Elsa", "Director"). */
    @SerialName("Role") val role: String? = null,
    /** "Actor", "Director", "Writer", … */
    @SerialName("Type") val type: String? = null,
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null,
) {
    /** "Elsa" for an actor's character, else the job ("Director"). */
    val roleLabel: String?
        get() = role?.takeIf { it.isNotEmpty() } ?: type?.takeIf { it.isNotEmpty() }
}

/** Trickplay tile-sheet manifest (Jellyfin 10.9+, full item dto). */
@Serializable
data class TrickplayInfo(
    /** Width/height of ONE thumbnail in pixels. */
    @SerialName("Width") val width: Int,
    @SerialName("Height") val height: Int,
    /** Grid dimensions of a tile sheet, in thumbnails (e.g. 10×10). */
    @SerialName("TileWidth") val tileWidth: Int,
    @SerialName("TileHeight") val tileHeight: Int,
    /** Total thumbnails across all sheets. */
    @SerialName("ThumbnailCount") val thumbnailCount: Int,
    /** Milliseconds between thumbnails. */
    @SerialName("Interval") val interval: Int,
    @SerialName("Bandwidth") val bandwidth: Int? = null,
)

/**
 * A `{Name, Id}` pair, as Jellyfin lists studios (and Filters2 genres). [id]
 * is the studio's own item id, what `StudioIds=` on /Items takes.
 */
@Serializable
data class NameIdPair(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String,
)

/**
 * One remote trailer link (`RemoteTrailers`, full dto). On the test server
 * every one is a YouTube page, which the player cannot open: check
 * [isDirectlyPlayable] before offering it one.
 */
@Serializable
data class RemoteTrailer(
    @SerialName("Url") val url: String? = null,
    @SerialName("Name") val name: String? = null,
) {
    private val uri: java.net.URI? get() = url?.let { runCatching { java.net.URI(it) }.getOrNull() }

    /** A YouTube watch/short link: handed off, never played by the app. */
    val isYouTube: Boolean
        get() {
            val host = uri?.host?.lowercase(java.util.Locale.ROOT) ?: return false
            return host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com")
        }

    /** An http(s) media file or HLS playlist; page links are not. */
    val isDirectlyPlayable: Boolean
        get() {
            val parsed = uri ?: return false
            if (parsed.scheme?.lowercase(java.util.Locale.ROOT) !in setOf("http", "https")) return false
            val extension = parsed.path.orEmpty().substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
            return extension in setOf("mp4", "m4v", "mov", "m3u8")
        }
}

/**
 * Where to load one kind of artwork: the item that owns the image (the item
 * itself, or its series for an episode) and that image's tag.
 */
data class ImageSource(val itemId: String, val tag: String?)

@Serializable
data class MediaItem(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String,
    @SerialName("Type") val type: JellyfinItemType,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("Genres") val genres: List<String>? = null,
    @SerialName("Tags") val tags: List<String>? = null,
    @SerialName("OfficialRating") val officialRating: String? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("ProductionYear") val productionYear: Int? = null,
    @SerialName("UserData") val userData: UserItemData? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String>? = null,
    @SerialName("BackdropImageTags") val backdropImageTags: List<String>? = null,
    /**
     * Blurhash placeholders keyed by image kind ("Primary", "Backdrop",
     * "Thumb"), then by image tag — decoded into instant card placeholders
     * while the real JPEG loads.
     */
    @SerialName("ImageBlurHashes") val imageBlurHashes: Map<String, Map<String, String>>? = null,
    @SerialName("SeriesId") val seriesId: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("SeasonId") val seasonId: String? = null,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("RecursiveItemCount") val recursiveItemCount: Int? = null,
    @SerialName("CollectionType") val collectionType: String? = null,
    @SerialName("PrimaryImageAspectRatio") val primaryImageAspectRatio: Double? = null,
    /** ISO-8601 timestamp of when the server added the item. See [created]. */
    @SerialName("DateCreated") val dateCreated: String? = null,
    /** Chapter markers — present on the full item dto, not list responses. */
    @SerialName("Chapters") val chapters: List<ChapterInfo>? = null,
    /** Trickplay manifests keyed by media source id, then by tile width. */
    @SerialName("Trickplay") val trickplay: Map<String, Map<String, TrickplayInfo>>? = null,
    /** Cast & crew — present on the full item dto, not list responses. */
    @SerialName("People") val people: List<PersonInfo>? = null,
    /** "FileSystem", "Remote", or "Virtual" for an announced/missing episode. */
    @SerialName("LocationType") val locationType: String? = null,

    // Detail / hero metadata. Scores and the Parent* image fields come on
    // list responses too; taglines come when Fields=Taglines is asked (the
    // client asks); studios, remote trailers and the local trailer count are
    // on the full dto only.

    @SerialName("Taglines") val taglines: List<String>? = null,
    /** Audience score, 0-10. */
    @SerialName("CommunityRating") val communityRating: Double? = null,
    /** Critic score, 0-100. */
    @SerialName("CriticRating") val criticRating: Double? = null,
    @SerialName("Studios") val studios: List<NameIdPair>? = null,
    @SerialName("RemoteTrailers") val remoteTrailers: List<RemoteTrailer>? = null,
    /** Trailers stored next to the media, playable like any item. */
    @SerialName("LocalTrailerCount") val localTrailerCount: Int? = null,
    /** ISO-8601 first air / release date; see [premiered]. */
    @SerialName("PremiereDate") val premiereDate: String? = null,
    /** An episode's inherited art: the series item that owns it and its tags. */
    @SerialName("ParentLogoItemId") val parentLogoItemId: String? = null,
    @SerialName("ParentLogoImageTag") val parentLogoImageTag: String? = null,
    @SerialName("ParentBackdropItemId") val parentBackdropItemId: String? = null,
    @SerialName("ParentBackdropImageTags") val parentBackdropImageTags: List<String>? = null,
    @SerialName("ParentThumbItemId") val parentThumbItemId: String? = null,
    @SerialName("ParentThumbImageTag") val parentThumbImageTag: String? = null,
    @SerialName("SeriesPrimaryImageTag") val seriesPrimaryImageTag: String? = null,
    /**
     * This app's own, never the server's: the title an unrated extra or
     * trailer borrowed [officialRating] from. The loan is good only while the
     * lender is known, so it can be judged again by what that is rated now.
     */
    @SerialName("FinletRatingLentBy") val ratingLentBy: String? = null,
) {
    /** Listed by the server but with no file behind it; it cannot be played. */
    val isVirtual: Boolean get() = locationType == "Virtual"

    /** The tagline to show: the first non-blank one. */
    val tagline: String? get() = taglines?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }

    val premiered: Instant? get() = JellyfinDate.parse(premiereDate)

    /**
     * The title logo: the item's own, else (episodes, seasons) the series
     * logo. Null when neither exists; show the text title then.
     */
    val logoImageSource: ImageSource?
        get() = imageTags?.get("Logo")?.takeIf { it.isNotEmpty() }?.let { ImageSource(id, it) }
            ?: parentLogoItemId?.takeIf { it.isNotEmpty() }?.let { ImageSource(it, parentLogoImageTag) }

    /** Full-bleed backdrop: the item's own, else its series'. */
    val backdropImageSource: ImageSource?
        get() = backdropImageTags?.firstOrNull()?.takeIf { it.isNotEmpty() }?.let { ImageSource(id, it) }
            ?: parentBackdropItemId?.takeIf { it.isNotEmpty() }
                ?.let { ImageSource(it, parentBackdropImageTags?.firstOrNull()) }

    /** Runtime minus the saved resume position; null without a runtime. */
    val remainingSeconds: Double?
        get() {
            val runtime = runTimeTicks?.takeIf { it > 0 } ?: return null
            val position = (userData?.playbackPositionTicks ?: 0).coerceIn(0, runtime)
            return JellyfinTicks.seconds(runtime - position)
        }

    /**
     * When playback would end if started (or resumed) at [now]. Null without
     * a runtime, and for groups (a series' runtime is one episode's).
     */
    fun endsAt(now: Instant = Instant.now()): Instant? {
        if (isGroup) return null
        val remaining = remainingSeconds?.takeIf { it > 0 } ?: return null
        return now.plusMillis((remaining * 1000).toLong())
    }

    val runtimeMinutes: Int?
        get() = runTimeTicks?.let { (JellyfinTicks.seconds(it) / 60).toInt() }

    /**
     * The blurhash for one image kind ("Primary" / "Backdrop" / "Thumb"),
     * preferring the exact tag's entry, else any hash of that kind.
     */
    fun blurHash(kind: String, tag: String? = null): String? {
        val map = imageBlurHashes?.get(kind)?.takeIf { it.isNotEmpty() } ?: return null
        if (tag != null) map[tag]?.let { return it }
        return map.values.firstOrNull()
    }

    /** Blurhash for the poster (Primary) image. */
    val primaryBlurHash: String?
        get() = blurHash("Primary", imageTags?.get("Primary"))

    val created: Instant? get() = JellyfinDate.parse(dateCreated)

    companion object {
        /** How long a title keeps its NEW badge after the server first saw it. */
        val NEW_ARRIVAL_WINDOW: java.time.Duration = java.time.Duration.ofDays(14)
    }

    /**
     * True for a movie, series, video or box set the server added within
     * [window]. Episodes never qualify (a new episode of an old show is
     * Next Up, not a new title), and a `DateCreated` more than a day in the
     * future (clock skew, bad metadata) is not trusted. Whether the viewer
     * has already started it is the caller's call (`NewBadge.shows`).
     */
    fun isNewArrival(now: Instant, window: java.time.Duration = NEW_ARRIVAL_WINDOW): Boolean {
        when (type) {
            JellyfinItemType.MOVIE, JellyfinItemType.SERIES,
            JellyfinItemType.VIDEO, JellyfinItemType.BOX_SET -> Unit
            else -> return false
        }
        val created = created ?: return false
        val age = java.time.Duration.between(created, now)
        return age >= java.time.Duration.ofDays(-1) && age < window
    }

    /**
     * Blurhash for landscape thumb art (Thumb → Backdrop → Primary), the
     * same preference order as the thumb image kind resolution.
     */
    val thumbBlurHash: String?
        get() = blurHash("Thumb", imageTags?.get("Thumb"))
            ?: blurHash("Backdrop", backdropImageTags?.firstOrNull())
            ?: primaryBlurHash

    /** Blurhash for the backdrop image (hero/detail backgrounds). */
    val backdropBlurHash: String?
        get() = blurHash("Backdrop", backdropImageTags?.firstOrNull()) ?: primaryBlurHash

    val isSeries: Boolean get() = type == JellyfinItemType.SERIES
    val isCollection: Boolean get() = type == JellyfinItemType.BOX_SET

    /**
     * Items that are a bundle of other playable items (series episodes,
     * collection movies) — downloads and download state aggregate over the
     * children instead of the item itself.
     */
    val isGroup: Boolean get() = isSeries || isCollection
}

/**
 * A list of facet names in either wire shape: bare strings, or `{Name, Id}`
 * objects. Entries without a usable name are dropped. Encodes as strings.
 */
object FacetNamesSerializer :
    JsonTransformingSerializer<List<String>>(ListSerializer(String.serializer())) {
    override fun transformDeserialize(element: JsonElement): JsonElement {
        if (element !is JsonArray) return JsonArray(emptyList())
        return JsonArray(
            element.mapNotNull { entry ->
                val raw = when (entry) {
                    is JsonPrimitive -> entry.contentOrNull
                    is JsonObject -> (entry["Name"] as? JsonPrimitive)?.contentOrNull
                    else -> null
                }
                raw?.trim()?.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive)
            }
        )
    }
}

/**
 * Facets the server offers for filtering the library. This is where the
 * Browse category chips come from — real genres and tags that exist on this
 * server, never a hardcoded guess.
 *
 * `GET /Items/Filters2` (asked first) lists genres as `{Name, Id}` objects;
 * the legacy `GET /Items/Filters` lists strings, and Jellyfin 12.4 answers
 * it empty. Both decode here, and it always encodes as plain strings (the
 * on-disk cache shape).
 */
@Serializable
data class QueryFilters(
    @Serializable(with = FacetNamesSerializer::class)
    @SerialName("Genres") val genres: List<String> = emptyList(),
    @Serializable(with = FacetNamesSerializer::class)
    @SerialName("Tags") val tags: List<String> = emptyList(),
) {
    /** Nothing to filter by: the signal to try the other route. */
    val isEmpty: Boolean get() = genres.isEmpty() && tags.isEmpty()
}

/** `GET /Items/{id}/ThemeMedia` — only the songs are consumed. */
@Serializable
data class AllThemeMediaResult(
    @SerialName("ThemeSongsResult") val themeSongsResult: ItemsResult? = null,
)

@Serializable
data class ItemsResult(
    @SerialName("Items") val items: List<MediaItem> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int? = null,
)

/**
 * TranscodeReasons is an array of strings on modern servers, but a single
 * comma-joined string on some older builds — accept both.
 */
object TranscodeReasonsSerializer :
    JsonTransformingSerializer<List<String>>(ListSerializer(String.serializer())) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonPrimitive) {
            JsonArray(element.content.split(",").map { JsonPrimitive(it.trim()) })
        } else {
            element
        }
}

@Serializable
data class MediaSourceInfo(
    @SerialName("Id") val id: String? = null,
    /**
     * The version's name. For a title stored as several files merged into
     * one item ("Movie - 3D.mp4") this is the part after the dash.
     */
    @SerialName("Name") val name: String? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("Size") val size: Long? = null,
    @SerialName("SupportsDirectPlay") val supportsDirectPlay: Boolean? = null,
    @SerialName("SupportsDirectStream") val supportsDirectStream: Boolean? = null,
    @SerialName("SupportsTranscoding") val supportsTranscoding: Boolean? = null,
    @SerialName("TranscodingUrl") val transcodingUrl: String? = null,
    /**
     * Why the server decided to transcode (e.g. "VideoCodecNotSupported").
     * Distinguishes a remux (video copied) from a real re-encode.
     */
    @Serializable(with = TranscodeReasonsSerializer::class)
    @SerialName("TranscodeReasons") val transcodeReasons: List<String>? = null,
    @SerialName("MediaStreams") val mediaStreams: List<MediaStream>? = null,
) {
    @Serializable
    data class MediaStream(
        @SerialName("Type") val type: String? = null,
        @SerialName("Codec") val codec: String? = null,
        /**
         * The stream's index within the media source — what
         * `AudioStreamIndex`/`SubtitleStreamIndex` refer to when
         * re-requesting a transcode.
         */
        @SerialName("Index") val index: Int? = null,
        @SerialName("Language") val language: String? = null,
        @SerialName("DisplayTitle") val displayTitle: String? = null,
        @SerialName("Title") val title: String? = null,
        @SerialName("IsDefault") val isDefault: Boolean? = null,
        /** Subtitle streams: true for sidecar files next to the media. */
        @SerialName("IsExternal") val isExternal: Boolean? = null,
        /**
         * Subtitle streams: how the server will deliver this stream for the
         * resolved playback ("External", "Hls", "Embed", "Encode", "Drop").
         */
        @SerialName("DeliveryMethod") val deliveryMethod: String? = null,
        /** Video streams: pixel dimensions (for the resolution label). */
        @SerialName("Width") val width: Int? = null,
        @SerialName("Height") val height: Int? = null,
        /** Audio streams: channel count (2 = stereo, 6 = 5.1, …). */
        @SerialName("Channels") val channels: Int? = null,
    )
}

@Serializable
data class PlaybackInfoResponse(
    @SerialName("MediaSources") val mediaSources: List<MediaSourceInfo> = emptyList(),
    @SerialName("PlaySessionId") val playSessionId: String? = null,
)

/** Intro/credits/etc. segment of an item (Jellyfin 10.10+). */
@Serializable
data class MediaSegment(
    @SerialName("Id") val id: String,
    @SerialName("Type") val type: SegmentType,
    @SerialName("StartTicks") val startTicks: Long,
    @SerialName("EndTicks") val endTicks: Long,
) {
    @Serializable(with = SegmentTypeSerializer::class)
    enum class SegmentType(val wire: String) {
        INTRO("Intro"),
        OUTRO("Outro"),
        RECAP("Recap"),
        PREVIEW("Preview"),
        COMMERCIAL("Commercial"),
        UNKNOWN("Unknown"),
    }

    object SegmentTypeSerializer : KSerializer<SegmentType> {
        override val descriptor =
            PrimitiveSerialDescriptor("MediaSegment.SegmentType", PrimitiveKind.STRING)

        override fun serialize(encoder: Encoder, value: SegmentType) {
            encoder.encodeString(value.wire)
        }

        override fun deserialize(decoder: Decoder): SegmentType {
            val raw = decoder.decodeString()
            return SegmentType.entries.firstOrNull { it.wire == raw } ?: SegmentType.UNKNOWN
        }
    }

    val startSeconds: Double get() = JellyfinTicks.seconds(startTicks)
    val endSeconds: Double get() = JellyfinTicks.seconds(endTicks)
}

/** The /MediaSegments/{itemId} response envelope. */
@Serializable
data class MediaSegmentsResult(
    @SerialName("Items") val items: List<MediaSegment> = emptyList(),
)
