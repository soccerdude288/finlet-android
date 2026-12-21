package app.finlet.core.livetv

import app.finlet.core.jellyfin.JellyfinDate
import app.finlet.core.jellyfin.JellyfinException
import app.finlet.core.jellyfin.JellyfinJson
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

// Jellyfin Live TV (tuner channels and a guide), ported from the Swift repo's
// MovieTime/Core/LiveTVModels.swift. Everything here is pure.
//
// Live TV is a GROWN-UP surface gated by profile identity: programmes carry
// no reliable rating, so the rating filter alone can never be what keeps a
// kid out. The gate is core/parental's LiveTvPolicy; this package never hands
// a kid a channel to begin with.

/**
 * Guide dates. Sub-second precision means nothing in a guide, so the
 * fraction is dropped; a timestamp without a zone is UTC, which is what
 * Jellyfin stores.
 */
object LiveTvDate {
    fun parse(raw: String?): Instant? {
        if (raw.isNullOrEmpty()) return null
        val parsed = JellyfinDate.parse(raw) ?: JellyfinDate.parse(raw + "Z")
        return parsed?.truncatedTo(ChronoUnit.SECONDS)
    }

    fun format(date: Instant): String = date.truncatedTo(ChronoUnit.SECONDS).toString()
}

data class LiveTvChannel(
    val id: String,
    val name: String,
    /** "4.1", "702". Free text on the server; sorted numerically here. */
    val number: String? = null,
    val imageTag: String? = null,
    /** The server's favourite flag. Read only: the app never writes it. */
    val isFavorite: Boolean = false,
) {
    /** "4.30" is [4, 30] and "4.3" is [4, 3]; the server sorts these as text. */
    internal val numberParts: List<Int>
        get() = number.orEmpty()
            .split('.', '-', ' ')
            .filter { it.isNotEmpty() }
            .map { it.toIntOrNull() ?: Int.MAX_VALUE }

    companion object {
        /** Favourites first, then channel number, then name. */
        fun guideOrder(channels: List<LiveTvChannel>): List<LiveTvChannel> =
            channels
                .map { it to it.numberParts }
                .sortedWith { (a, partsA), (b, partsB) ->
                    when {
                        a.isFavorite != b.isFavorite -> if (a.isFavorite) -1 else 1
                        partsA != partsB -> compareParts(partsA, partsB)
                        else -> naturalCompare(a.name, b.name)
                    }
                }
                .map { it.first }

        /** Unnumbered channels go last. */
        private fun compareParts(a: List<Int>, b: List<Int>): Int {
            if (a.isEmpty() || b.isEmpty()) return b.size.compareTo(a.size)
            for (index in 0 until minOf(a.size, b.size)) {
                if (a[index] != b[index]) return a[index].compareTo(b[index])
            }
            return a.size.compareTo(b.size)
        }

        private val digitRuns = Regex("\\d+|\\D+")

        /** "Sport 2" before "Sport 10", ignoring case. */
        private fun naturalCompare(a: String, b: String): Int {
            val partsA = digitRuns.findAll(a).map { it.value }.toList()
            val partsB = digitRuns.findAll(b).map { it.value }.toList()
            for (index in 0 until minOf(partsA.size, partsB.size)) {
                val numberA = partsA[index].toBigIntegerOrNull()
                val numberB = partsB[index].toBigIntegerOrNull()
                val order = if (numberA != null && numberB != null) {
                    numberA.compareTo(numberB)
                } else {
                    partsA[index].compareTo(partsB[index], ignoreCase = true)
                }
                if (order != 0) return order
            }
            return partsA.size.compareTo(partsB.size)
        }
    }
}

data class LiveTvProgram(
    val id: String,
    val channelId: String,
    val name: String,
    val start: Instant,
    val end: Instant,
    val episodeTitle: String? = null,
    val overview: String? = null,
    val imageTag: String? = null,
    val genres: List<String> = emptyList(),
    val isLive: Boolean = false,
    val isNew: Boolean = false,
    val isRepeat: Boolean = false,
) {
    val durationSeconds: Long get() = Duration.between(start, end).seconds

    fun isAiring(at: Instant): Boolean = start <= at && at < end

    /** 0…1 through the programme at [at]. */
    fun progress(at: Instant): Double {
        if (durationSeconds <= 0) return 0.0
        return (Duration.between(start, at).toMillis() / 1000.0 / durationSeconds).coerceIn(0.0, 1.0)
    }

    /** The badge a guide cell shows, if any. */
    val badge: String?
        get() = when {
            isLive -> "Live"
            isNew -> "New"
            else -> null
        }
}

// Wire shapes

@Serializable
private data class ChannelDto(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String? = null,
    @SerialName("ChannelNumber") val channelNumber: String? = null,
    @SerialName("Number") val number: String? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String>? = null,
    @SerialName("UserData") val userData: FavoriteDto? = null,
) {
    @Serializable
    data class FavoriteDto(@SerialName("IsFavorite") val isFavorite: Boolean? = null)
}

@Serializable
private data class ProgramDto(
    @SerialName("Id") val id: String,
    @SerialName("ChannelId") val channelId: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("EpisodeTitle") val episodeTitle: String? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("StartDate") val start: String? = null,
    @SerialName("EndDate") val end: String? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String>? = null,
    @SerialName("Genres") val genres: List<String>? = null,
    @SerialName("IsLive") val isLive: Boolean? = null,
    @SerialName("IsNew") val isNew: Boolean? = null,
    @SerialName("IsPremiere") val isPremiere: Boolean? = null,
    @SerialName("IsRepeat") val isRepeat: Boolean? = null,
)

/** Decodes a server page, skipping malformed entries: one bad programme must not blank the guide. */
object LiveTvDecode {
    fun channels(json: String): List<LiveTvChannel> = page(ChannelDto.serializer(), json) { dto ->
        LiveTvChannel(
            id = dto.id,
            name = dto.name.orEmpty(),
            number = dto.channelNumber ?: dto.number,
            imageTag = dto.imageTags?.get("Primary"),
            isFavorite = dto.userData?.isFavorite == true,
        )
    }

    fun programs(json: String): List<LiveTvProgram> = page(ProgramDto.serializer(), json) { dto ->
        val start = LiveTvDate.parse(dto.start) ?: return@page null
        val end = LiveTvDate.parse(dto.end) ?: return@page null
        LiveTvProgram(
            id = dto.id,
            channelId = dto.channelId.orEmpty(),
            name = dto.name.orEmpty(),
            start = start,
            end = maxOf(start, end),
            episodeTitle = dto.episodeTitle,
            overview = dto.overview,
            imageTag = dto.imageTags?.get("Primary"),
            genres = dto.genres.orEmpty(),
            isLive = dto.isLive == true,
            isNew = dto.isNew == true || dto.isPremiere == true,
            isRepeat = dto.isRepeat == true,
        )
    }

    private fun <D, T : Any> page(serializer: KSerializer<D>, json: String, map: (D) -> T?): List<T> {
        val root = try {
            JellyfinJson.parseToJsonElement(json) as? JsonObject
        } catch (e: IllegalArgumentException) {
            throw JellyfinException.Decoding(e.message ?: "unknown")
        } ?: throw JellyfinException.Decoding("not an object")
        val items = root["Items"] as? JsonArray ?: return emptyList()
        return items.mapNotNull { element ->
            // SerializationException is an IllegalArgumentException.
            try {
                map(JellyfinJson.decodeFromJsonElement(serializer, element))
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
