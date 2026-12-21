package app.finlet.core.library

import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.jellyfin.QueryFilters
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import java.math.BigDecimal
import java.time.Instant
import java.util.Locale
import kotlin.math.floor

// HomeRowCuration (parent-curated Home rows)
// Today the kid Home's content rows are every eligible library plus the
// server's first five genres. A parent can instead pick WHICH rows a kid
// profile sees and in what order — persisted locally per profile and
// mirrored via DisplayPreferences CustomPrefs (the avatar-sync pattern) so
// the pick follows the profile across devices. An empty/absent curation
// falls back to today's behavior exactly.
//
// Port of MovieTime/Core/HomeRowCuration.swift. The JSON wire format is
// SHARED with the iOS app through the server's DisplayPreferences bag:
// `{"entries":[{"kind":"genre","value":"Bedtime"},…],"updatedAt":N}` where
// N is Swift's default Date encoding — seconds since the Apple reference
// date 2001-01-01T00:00:00Z, as a JSON number. Do not change either side
// without the other.

data class HomeRowCuration(
    val entries: List<Entry> = emptyList(),

    /**
     * When this curation was last EDITED (stamped by the store's
     * setRowCuration). Conflict resolution is local-newer-wins: a pull
     * adopts the server copy only when its stamp is newer, and a session
     * entry pushes a local copy that is newer than the server's (the
     * parent-edit sync loop). Blobs written before this field existed
     * decode to [DISTANT_PAST], so they always lose to a stamped edit.
     */
    val updatedAt: Instant = DISTANT_PAST,
) {

    enum class Kind(val wire: String) {
        /**
         * Value is the library's collectionType ("movies" / "tvshows" /
         * "homevideos") — stable across profiles, unlike view ids, which
         * differ between the parent configuring and the kid watching.
         */
        LIBRARY("library"),

        /** Value is the genre name. */
        GENRE("genre"),

        /** Value is the tag name. */
        TAG("tag");

        companion object {
            fun fromWire(raw: String): Kind? = entries.firstOrNull { it.wire == raw }
        }
    }

    data class Entry(val kind: Kind, val value: String) {
        val id: String get() = "${kind.wire}-$value"
    }

    val isEmpty: Boolean get() = entries.isEmpty()

    /** A copy stamped as edited at [now] — what every parent edit stores. */
    fun stamped(now: Instant): HomeRowCuration = copy(updatedAt = now)

    /**
     * Compact JSON for the CustomPrefs string value — byte-layout
     * compatible with the Swift `JSONEncoder` output (entry keys in
     * `kind`,`value` order; `updatedAt` as reference-date seconds).
     */
    fun encodedString(): String {
        val obj = buildJsonObject {
            put("entries", buildJsonArray {
                for (entry in entries) {
                    add(buildJsonObject {
                        put("kind", JsonPrimitive(entry.kind.wire))
                        put("value", JsonPrimitive(entry.value))
                    })
                }
            })
            put("updatedAt", referenceSecondsLiteral(updatedAt))
        }
        return Json.encodeToString(JsonObject.serializer(), obj)
    }

    companion object {
        /**
         * Hard ceiling on entries — a hostile/corrupt server blob must
         * never balloon the Home plan (decode truncates past this).
         */
        const val MAX_ENTRIES = 30

        /** CustomPrefs key under which the curation JSON is stored server-side. */
        const val CUSTOM_PREF_KEY = "homeRowCuration"

        /**
         * Swift's `Date.distantPast` (0001-01-01T00:00:00Z) — the "never
         * stamped" sentinel that loses to any real edit stamp.
         */
        val DISTANT_PAST: Instant = Instant.ofEpochSecond(-62_135_769_600L)

        /** Apple reference date (2001-01-01T00:00:00Z) as a Unix epoch second. */
        private const val REFERENCE_EPOCH_SECONDS = 978_307_200L

        /**
         * De-dupes on [Entry.id] (first occurrence wins) and truncates to
         * [MAX_ENTRIES].
         */
        fun sanitized(entries: List<Entry>): List<Entry> {
            val seen = HashSet<String>()
            val result = ArrayList<Entry>()
            for (entry in entries) {
                if (!seen.add(entry.id)) continue
                result.add(entry)
                if (result.size >= MAX_ENTRIES) break
            }
            return result
        }

        /**
         * Defensive decode mirroring the Swift `init(from:)`: non-JSON or
         * non-object input → null; a malformed entries array → empty
         * entries (never a partial list); a missing/malformed `updatedAt`
         * (old blobs) → [DISTANT_PAST]; the result is deduped and capped.
         */
        fun fromEncodedString(encoded: String): HomeRowCuration? {
            val root = try {
                Json.parseToJsonElement(encoded)
            } catch (_: Exception) {
                return null
            }
            val obj = root as? JsonObject ?: return null
            val updatedAt = (obj["updatedAt"] as? JsonPrimitive)
                ?.takeIf { !it.isString }
                ?.doubleOrNull
                ?.let(::instantFromReferenceSeconds)
                ?: DISTANT_PAST
            return HomeRowCuration(sanitized(decodeEntries(obj["entries"])), updatedAt)
        }

        /**
         * Strict array decode: any malformed element rejects the WHOLE
         * list, matching Swift's `try? container.decode([Entry].self)`.
         */
        private fun decodeEntries(element: kotlinx.serialization.json.JsonElement?): List<Entry> {
            val array = element as? JsonArray ?: return emptyList()
            val result = ArrayList<Entry>(array.size)
            for (raw in array) {
                val entry = raw as? JsonObject ?: return emptyList()
                val kindRaw = (entry["kind"] as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content ?: return emptyList()
                val kind = Kind.fromWire(kindRaw) ?: return emptyList()
                val value = (entry["value"] as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content ?: return emptyList()
                result.add(Entry(kind, value))
            }
            return result
        }

        /**
         * Local-newer-wins conflict resolution for the session-entry sync
         * (port of the decision inside `syncRowCurationFromServer`):
         * - LOCAL stamp strictly newer → push the local copy;
         * - server copy present and newer (or nothing local) → adopt it;
         * - otherwise leave both sides alone.
         */
        fun resolveSync(local: HomeRowCuration?, server: HomeRowCuration?): SyncResolution {
            val localStamp = local?.updatedAt ?: DISTANT_PAST
            val serverStamp = server?.updatedAt ?: DISTANT_PAST
            return when {
                local != null && localStamp > serverStamp -> SyncResolution.PUSH_LOCAL
                server != null && (local == null || serverStamp > localStamp) -> SyncResolution.ADOPT_SERVER
                else -> SyncResolution.NO_CHANGE
            }
        }

        /**
         * Encodes an instant the way Swift's default `JSONEncoder` writes a
         * `Date`: a plain (never exponent-notation) decimal number of
         * seconds since 2001-01-01T00:00:00Z.
         */
        @OptIn(ExperimentalSerializationApi::class)
        private fun referenceSecondsLiteral(instant: Instant): JsonPrimitive {
            val whole = instant.epochSecond - REFERENCE_EPOCH_SECONDS
            val text = if (instant.nano == 0) {
                whole.toString()
            } else {
                BigDecimal(whole)
                    .add(BigDecimal(instant.nano).movePointLeft(9))
                    .stripTrailingZeros()
                    .toPlainString()
            }
            return JsonUnquotedLiteral(text)
        }

        private fun instantFromReferenceSeconds(seconds: Double): Instant {
            val whole = floor(seconds)
            val nanos = ((seconds - whole) * 1_000_000_000.0).toLong()
            return Instant.ofEpochSecond(whole.toLong() + REFERENCE_EPOCH_SECONDS, nanos)
        }
    }

    enum class SyncResolution { PUSH_LOCAL, ADOPT_SERVER, NO_CHANGE }
}

// Content row plan

/**
 * One content row Home should build (activity rows — Keep Watching /
 * Next Up / Favorites — are never curated and sit above the plan).
 */
sealed class ContentRowSpec {
    data class Library(val view: MediaItem) : ContentRowSpec()
    data class Genre(val name: String) : ContentRowSpec()
    data class Tag(val name: String) : ContentRowSpec()
}

object HomeRowPlanner {

    /** Library collection types that become Home rows. */
    val rowCollectionTypes: List<String> = listOf("movies", "tvshows", "homevideos")

    /**
     * The ordered content rows Home should fetch. With a non-empty
     * curation, exactly the curated rows in the curated order — entries
     * whose library/genre/tag no longer exists on the server are skipped,
     * never rendered empty, and duplicates collapse to their first
     * occurrence. When EVERY curated entry is stale (the plan would be
     * empty), Home falls back to the default plan rather than rendering a
     * blank screen. With no curation (or an empty one), today's default:
     * every eligible library, then the first [maxGenreRows] genres.
     */
    fun contentRowPlan(
        curation: HomeRowCuration?,
        views: List<MediaItem>,
        filters: QueryFilters,
        maxGenreRows: Int,
    ): List<ContentRowSpec> {
        if (curation != null && !curation.isEmpty) {
            val curated = HomeRowCuration.sanitized(curation.entries).mapNotNull { entry ->
                when (entry.kind) {
                    HomeRowCuration.Kind.LIBRARY ->
                        views.firstOrNull { it.collectionType == entry.value }
                            ?.let { ContentRowSpec.Library(it) }
                    HomeRowCuration.Kind.GENRE ->
                        if (entry.value in filters.genres) ContentRowSpec.Genre(entry.value) else null
                    HomeRowCuration.Kind.TAG ->
                        if (entry.value in filters.tags) ContentRowSpec.Tag(entry.value) else null
                }
            }
            if (curated.isNotEmpty()) return curated
            // All-stale curation: fall through to the default plan.
        }
        val libraries = views.filter { (it.collectionType ?: "") in rowCollectionTypes }
        return libraries.map { ContentRowSpec.Library(it) } +
            filters.genres.take(maxGenreRows).map { ContentRowSpec.Genre(it) }
    }

    /**
     * Every row a parent can include for a kid, in the default order —
     * what the curation editor lists. Libraries come first (one entry per
     * distinct collectionType), then genres, then tags.
     */
    fun availableEntries(
        views: List<MediaItem>,
        filters: QueryFilters,
    ): List<HomeRowCuration.Entry> {
        val seen = HashSet<String>()
        val libraries = ArrayList<HomeRowCuration.Entry>()
        for (view in views) {
            val type = view.collectionType ?: continue
            if (type !in rowCollectionTypes) continue
            if (!seen.add(type)) continue
            libraries.add(HomeRowCuration.Entry(HomeRowCuration.Kind.LIBRARY, type))
        }
        return libraries +
            filters.genres.map { HomeRowCuration.Entry(HomeRowCuration.Kind.GENRE, it) } +
            filters.tags.map { HomeRowCuration.Entry(HomeRowCuration.Kind.TAG, it) }
    }

    /**
     * Display label for an editor row ("Movies" for a library entry via
     * the matching view's name, else the raw genre/tag name).
     */
    fun label(entry: HomeRowCuration.Entry, views: List<MediaItem>): String =
        when (entry.kind) {
            HomeRowCuration.Kind.LIBRARY ->
                views.firstOrNull { it.collectionType == entry.value }?.name
                    ?: entry.value.replaceFirstChar { it.titlecase(Locale.ROOT) }
            HomeRowCuration.Kind.GENRE, HomeRowCuration.Kind.TAG -> entry.value
        }
}
