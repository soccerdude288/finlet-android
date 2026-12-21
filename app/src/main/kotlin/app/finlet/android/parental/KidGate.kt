package app.finlet.android.parental

import app.finlet.android.data.JellyfinApi
import app.finlet.android.library.CollectionLibrary
import app.finlet.android.session.SessionStore
import app.finlet.core.jellyfin.ItemQuery
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.parental.KidRating
import app.finlet.core.parental.LiveTvPolicy
import app.finlet.core.parental.ParentalRating
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * The one place that decides what the active profile may see and play — the
 * gate half of the iOS `AppStore` plus `AppStore+KidContainers`.
 *
 * [isBlocked] is synchronous and fails closed. [prepare] fills in what it
 * needs to judge unrated episodes (their series' rating) and unrated box sets
 * (whether a member is visible): await it on a fetched list BEFORE filtering.
 */
class KidGate(
    private val client: JellyfinApi,
    private val persistence: PersistenceStore,
    private val session: SessionStore,
    private val collections: CollectionLibrary,
    private val saved: SavedForGate = SavedForGate.None,
    private val kidRating: (profileId: String) -> KidRating?,
) {
    private val lock = Any()
    private val ratingsSerializer = MapSerializer(String.serializer(), String.serializer())

    /** Bumped by every session change: an answer asked for before it is dropped. */
    private var generation = 0

    /** [seriesRatings] was read from disk, for [ratingsServerId]. */
    private var ratingsLoaded = false
    private var ratingsServerId: String? = null

    /**
     * Series id -> rating; "" = known unrated. Persisted per server for use
     * offline; online a rating counts once it is in [checked].
     */
    private var seriesRatings: Map<String, String> = emptyMap()

    /** Series whose rating came from the server this session. */
    private var checked: Set<String> = emptySet()

    /**
     * Series the server didn't return to THIS profile: not asked again this
     * session, and their unrated episodes stay hidden from kids.
     */
    private var misses: Set<String> = emptySet()

    /**
     * Series whose card on screen was read from disk. The card's rating is
     * what it was, so only asking the server by id settles these.
     */
    private var heldFromDisk: Set<String> = emptySet()

    /**
     * Whether an unrated box set has a member the kid may see, keyed by
     * server, profile, cap and box set so an answer never crosses any of
     * them. Missing = not known yet = hidden. Never persisted: a stale
     * "visible" must not outlive a member being re-rated.
     */
    private var boxSetVisibility: Map<String, Boolean> = emptyMap()

    /** The active kid's cap; null for a grown-up and with no profile. */
    val activeCap: KidRating?
        get() {
            val profile = session.profile.value ?: return null
            if (profile.isGrownUp) return null
            return kidRating(profile.id) ?: KidRating.PG
        }

    fun isBlocked(item: MediaItem): Boolean {
        // Live TV is grown-up only by IDENTITY, whatever the cap.
        if (LiveTvPolicy.isLiveTv(item.type) && !mayHaveLiveTv(session.profile.value)) return true
        val cap = activeCap ?: return false
        // With no server to ask, what it last said about a saved title stands.
        if (session.offline && saved.isWithheld(item)) return true
        return isBlocked(item, cap)
    }

    /** The gate at an explicit cap, for any profile (the shared-shelf clamp). */
    fun isBlocked(item: MediaItem, limit: KidRating): Boolean {
        if (isUnratedBoxSet(item)) {
            if (synchronized(lock) { boxSetVisibility[boxSetKey(item.id, limit)] } == true) return false
            // With no server to ask, a member saved on this TV can still be known visible.
            return !session.offline ||
                saved.members(item.id).none { it.type != JellyfinItemType.BOX_SET && !isBlocked(it, limit) }
        }
        return ParentalRating.isBlocked(item, seriesRating(item), limit)
    }

    /** Blocked, and nothing [prepare] could learn would change that. */
    fun isBlockedOutright(item: MediaItem): Boolean = isBlocked(item) &&
        (ParentalRating.normalized(item.officialRating) != null || LiveTvPolicy.isLiveTv(item.type))

    fun visible(items: List<MediaItem>): List<MediaItem> = items.filterNot(::isBlocked)

    /**
     * A show known only by id (Home's Go to Show): judged by its known
     * rating, and blocked for a kid while that isn't known.
     */
    fun isShowBlocked(seriesId: String): Boolean = isBlocked(
        MediaItem(
            id = seriesId,
            name = "",
            type = JellyfinItemType.SERIES,
            officialRating = knownSeriesRating(seriesId),
        )
    )

    /** The rating the gate judges [item] by: its own, else its series'. */
    fun effectiveRating(item: MediaItem): String? =
        ParentalRating.effectiveRating(item, seriesRating(item))

    /**
     * [extra] (or a trailer) stamped with [parent]'s effective rating, and
     * whose it is, when it has none of its own, so every later gate judges it
     * as its title. An
     * unrated extra of a blocked or unrated title stays blocked for a kid.
     */
    fun playableExtra(extra: MediaItem, parent: MediaItem): MediaItem =
        if (ParentalRating.normalized(extra.officialRating) != null) {
            extra
        } else {
            extra.copy(officialRating = effectiveRating(parent), ratingLentBy = parent.id)
        }

    private fun seriesRating(item: MediaItem): String? {
        if (!ParentalRating.inheritsSeriesRating(item.type)) return null
        return item.seriesId?.takeIf { it.isNotEmpty() }?.let(::knownSeriesRating)
    }

    /**
     * Online, what an earlier session learned is not trusted until this one
     * has checked it: a show re-rated since must not stay playable. Offline,
     * the rating saved with a download stands in for one never learned.
     */
    internal fun knownSeriesRating(seriesId: String): String? = synchronized(lock) {
        loadRatingsIfNeeded()
        when {
            seriesId in misses -> null
            session.offline -> seriesRatings[seriesId] ?: saved.seriesRating(seriesId)
            seriesId in checked -> seriesRatings[seriesId]
            else -> null
        }
    }

    /**
     * Makes sure the gate can judge everything in [items]. Costs nothing when
     * nothing is missing (each series is asked about once per session, in
     * batches); offline or on failure the unknowns stay hidden from kids and
     * are asked about again next time.
     */
    suspend fun prepare(items: List<MediaItem>) {
        saved.prepare()
        prepareSeries(items)
        prepareBoxSets(items)
    }

    private suspend fun prepareSeries(items: List<MediaItem>) {
        noteSeriesRatings(items)
        if (session.offline) return
        val serverId = session.activeServerId.value
        val started = currentGeneration()
        for (chunk in unresolvedSeriesIds(items).chunked(FETCH_CHUNK)) {
            val fetched = try {
                client.items(ItemQuery(recursive = true, ids = chunk))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
            val returned = fetched.mapTo(HashSet()) { it.id }
            synchronized(lock) {
                // An answer for the server or profile we just left must not be
                // filed under the new one.
                if (session.activeServerId.value != serverId || generation != started) return
                record(fetched)
                misses = misses + chunk.filterNot { it in returned }
            }
        }
    }

    /**
     * Records the rating of every series in [items], a list from the server;
     * no network. Cards held from disk are no such list.
     */
    fun noteSeriesRatings(items: List<MediaItem>) = synchronized(lock) {
        record(items.filterNot { it.id in heldFromDisk })
    }

    /** [items] are about to be shown from disk. */
    fun holdFromDisk(items: List<MediaItem>) = synchronized(lock) {
        heldFromDisk = items.filter { it.type == JellyfinItemType.SERIES }.mapTo(HashSet()) { it.id }
        checked = checked - heldFromDisk
    }

    /** [items], fresh from the server, replaced what was shown from disk. */
    fun releaseFromDisk(items: List<MediaItem>) = synchronized(lock) {
        heldFromDisk = emptySet()
        record(items)
    }

    private fun record(items: List<MediaItem>) {
        val series = items.filter { it.type == JellyfinItemType.SERIES }
        if (series.isEmpty()) return
        loadRatingsIfNeeded()
        checked = checked + series.map { it.id }
        val updated = seriesRatings + series.associate {
            it.id to ParentalRating.normalized(it.officialRating).orEmpty()
        }
        if (updated == seriesRatings) return
        seriesRatings = updated
        ratingsServerId?.let { persistence.save(ratingsKey(it), ratingsSerializer, updated) }
    }

    private fun currentGeneration(): Int = synchronized(lock) { generation }

    private fun unresolvedSeriesIds(items: List<MediaItem>): List<String> = synchronized(lock) {
        loadRatingsIfNeeded()
        items.asSequence()
            .filter {
                ParentalRating.inheritsSeriesRating(it.type) &&
                    ParentalRating.normalized(it.officialRating) == null
            }
            .mapNotNull { it.seriesId?.takeIf(String::isNotEmpty) }
            .filter { it !in checked && it !in misses }
            .distinct()
            .toList()
    }

    private suspend fun prepareBoxSets(items: List<MediaItem>) {
        val cap = activeCap ?: return
        if (session.offline) return
        val pending = items.filter(::isUnratedBoxSet).distinctBy { it.id }.filter {
            synchronized(lock) { boxSetKey(it.id, cap) !in boxSetVisibility }
        }
        if (pending.isEmpty()) return
        val started = currentGeneration()
        val profileId = session.profile.value?.id
        for ((boxSet, members) in collections.members(pending)) {
            // What the server showed one profile says nothing about the next.
            if (currentGeneration() != started || session.profile.value?.id != profileId) return
            if (members != null) noteBoxSetMembers(boxSet, members)
        }
    }

    /** Records whether [boxSet] has a member the active kid may see. */
    fun noteBoxSetMembers(boxSet: MediaItem, members: List<MediaItem>) {
        val cap = activeCap ?: return
        if (!isUnratedBoxSet(boxSet)) return
        // Box-set listings are movies, shows and videos, each judged on its
        // own rating; a box set inside a box set doesn't count.
        val visible = members.any { it.type != JellyfinItemType.BOX_SET && !isBlocked(it, cap) }
        synchronized(lock) { boxSetVisibility = boxSetVisibility + (boxSetKey(boxSet.id, cap) to visible) }
    }

    /** Session change: what this profile couldn't see says nothing about the next. */
    fun resetSession() = synchronized(lock) {
        generation++
        ratingsLoaded = false
        checked = emptySet()
        misses = emptySet()
        heldFromDisk = emptySet()
        boxSetVisibility = emptyMap()
    }

    private fun isUnratedBoxSet(item: MediaItem): Boolean =
        item.type == JellyfinItemType.BOX_SET && ParentalRating.normalized(item.officialRating) == null

    private fun boxSetKey(boxSetId: String, limit: KidRating): String =
        "${session.activeServerId.value}|${session.profile.value?.id}|${limit.name}|$boxSetId"

    private fun ratingsKey(serverId: String) = "${PersistenceKeys.SERIES_RATINGS}.$serverId"

    private fun loadRatingsIfNeeded() {
        val serverId = session.activeServerId.value
        if (ratingsLoaded && serverId == ratingsServerId) return
        ratingsLoaded = true
        ratingsServerId = serverId
        seriesRatings = serverId?.let { persistence.load(ratingsKey(it), ratingsSerializer) } ?: emptyMap()
        checked = emptySet()
        misses = emptySet()
    }

    private companion object {
        /** Ids per `Items?Ids=` request, so the URL stays bounded. */
        const val FETCH_CHUNK = 50
    }
}

/**
 * What the gate may learn from saved titles while there is no server to ask:
 * facts stored when they were saved, for the active server only.
 */
interface SavedForGate {
    /** Whatever is read from disk for the rest is, off the main thread. */
    suspend fun prepare() = Unit

    /** "" = known unrated, null = unknown. */
    fun seriesRating(seriesId: String): String?

    /** Saved members of a box set the server shows the active profile. */
    fun members(boxSetId: String): List<MediaItem>

    /** Saved here, and the server has refused it to the active profile or never answered for it. */
    fun isWithheld(item: MediaItem): Boolean = false

    object None : SavedForGate {
        override fun seriesRating(seriesId: String): String? = null
        override fun members(boxSetId: String): List<MediaItem> = emptyList()
    }
}

/**
 * A grown-up the server has vouched for, and not one it caps. Jellyfin 12.4
 * offers the kids a Live TV view and says every user has a password, so a
 * profile that only looks grown-up by its password gets no unrated television.
 */
internal fun mayHaveLiveTv(profile: JellyfinUser?): Boolean =
    profile?.policy != null && profile.isGrownUp
