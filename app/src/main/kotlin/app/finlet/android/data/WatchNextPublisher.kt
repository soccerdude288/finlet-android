package app.finlet.android.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.tvprovider.media.tv.ChannelLogoUtils
import androidx.tvprovider.media.tv.TvContractCompat
import app.finlet.android.MainActivity
import app.finlet.android.R
import app.finlet.core.library.TopShelfSnapshot
import app.finlet.core.library.TopShelfWriteGate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Seam for Watch Next / home-channel writes so JVM tests can count publishes
 * without a TV provider. Production uses [TvProviderWatchNextChannel]. Both
 * calls say whether everything was written.
 */
interface WatchNextChannel {
    fun publish(snapshot: TopShelfSnapshot): Boolean
    fun clear(): Boolean
}

/** No-op channel (phone shells / tests that don't care about Watch Next). */
object NoOpWatchNextChannel : WatchNextChannel {
    override fun publish(snapshot: TopShelfSnapshot) = true
    override fun clear() = true
}

/**
 * Records publishes/clears for unit tests — the countable stand-in for the
 * Chromecast TV provider.
 */
class FakeWatchNextChannel : WatchNextChannel {
    var publishCount = 0
        private set
    var clearCount = 0
        private set
    var lastSnapshot: TopShelfSnapshot? = null
        private set
    val snapshots = mutableListOf<TopShelfSnapshot>()

    /** What the next calls answer. */
    var succeeds = true

    override fun publish(snapshot: TopShelfSnapshot): Boolean {
        publishCount += 1
        lastSnapshot = snapshot
        snapshots += snapshot
        return succeeds
    }

    override fun clear(): Boolean {
        clearCount += 1
        lastSnapshot = null
        return succeeds
    }

    fun reset() {
        publishCount = 0
        clearCount = 0
        lastSnapshot = null
        snapshots.clear()
    }
}

/**
 * Builds Top Shelf sections into Watch Next (and clears them) through a
 * [WatchNextChannel], skipping writes when section content is unchanged —
 * same budget as iOS `updateTopShelf` / `lastTopShelfSections`.
 *
 * With a [scope], the channel is only touched on [dispatcher], one call at a
 * time and in the order asked, so a clear always lands after what it clears.
 */
class WatchNextPublisher(
    private val channel: WatchNextChannel = NoOpWatchNextChannel,
    private val scope: CoroutineScope? = null,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val serial = dispatcher.limitedParallelism(1)
    private val gate = TopShelfWriteGate()
    private var latest = 0L

    @Synchronized
    fun update(snapshot: TopShelfSnapshot) {
        if (!gate.shouldWrite(snapshot.sections)) return
        val mine = ++latest
        val write = {
            // A newer shelf, or a clear, is already waiting behind this one.
            if (isLatest(mine) && !channel.publish(snapshot)) tryAgainNextTime(mine)
        }
        if (scope == null) write() else scope.launch(serial) { write() }
    }

    @Synchronized
    fun clear() {
        val mine = ++latest
        gate.clear()
        if (scope == null) {
            channel.clear()
            return
        }
        scope.launch(serial) {
            // What is up may be more than the next viewer may see.
            repeat(CLEAR_ATTEMPTS) {
                if (channel.clear()) return@launch
                delay(CLEAR_RETRY_MILLIS)
                // A newer shelf takes down whatever isn't in it.
                if (!isLatest(mine)) return@launch
            }
        }
    }

    @Synchronized
    private fun isLatest(write: Long) = write == latest

    @Synchronized
    private fun tryAgainNextTime(write: Long) {
        if (write == latest) gate.clear()
    }

    private companion object {
        const val CLEAR_ATTEMPTS = 3
        const val CLEAR_RETRY_MILLIS = 1_000L
    }
}

/**
 * The TV's home screen: Keep Watching and Next Up as Watch Next programs,
 * Recently Added as this app's one preview channel. All of it reads and writes
 * only this app's rows. Blocking; [WatchNextPublisher] keeps it off the main
 * thread.
 */
class TvProviderWatchNextChannel(context: Context) : WatchNextChannel {
    private val app = context.applicationContext
    private val removals = RemovedHomePrograms(app)
    private val watchNext = HomeProgramSync(WatchNextTable(app), removals.of("watchNext"), ::logFailure)
    private val recent = HomeProgramSync(RecentChannelTable(app), removals.of("recent"), ::logFailure)

    override fun publish(snapshot: TopShelfSnapshot): Boolean {
        val (recentSections, watchNextSections) =
            snapshot.sections.partition { it.kind == TopShelfSnapshot.SectionKind.RECENT }
        // One table, two types: the type travels with each item's section.
        val typed = watchNextSections.flatMap { section -> section.items.map { it.id to section.kind } }.toMap()
        val watchNextOk = watchNext.show(watchNextSections.flatMap { it.items }) { typed[it] }
        val recentOk = recent.show(recentSections.flatMap { it.items }) { TopShelfSnapshot.SectionKind.RECENT }
        return watchNextOk && recentOk
    }

    override fun clear(): Boolean {
        val watchNextOk = watchNext.clear()
        return recent.clear() && watchNextOk
    }

    private fun logFailure(what: String, error: Throwable?) {
        Log.w(LOG_TAG, what, error)
    }
}

private const val LOG_TAG = "FinletHomeScreen"

/** Titles the viewer took off the home screen, kept across sign-outs. */
private class RemovedHomePrograms(context: Context) {
    private val prefs = context.getSharedPreferences("home_programs", Context.MODE_PRIVATE)

    fun of(table: String) = object : HomeProgramRemovals {
        private val prefix = "$table:"

        override fun load(): Map<String, Long> = prefs.all.mapNotNull { (key, value) ->
            if (key.startsWith(prefix) && value is Long) key.removePrefix(prefix) to value else null
        }.toMap()

        override fun save(removed: Map<String, Long>) {
            val edit = prefs.edit()
            prefs.all.keys.filter { it.startsWith(prefix) }.forEach(edit::remove)
            removed.forEach { (id, at) -> edit.putLong(prefix + id, at) }
            edit.apply()
        }
    }
}

/** Reads this app's rows of a program table. Null when the TV has no such table. */
private fun Context.homePrograms(uri: Uri, engagementColumn: String?): List<ExistingRow>? {
    val columns = listOfNotNull(
        TvContractCompat.WatchNextPrograms._ID,
        TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID,
        TvContractCompat.WatchNextPrograms.COLUMN_BROWSABLE,
        engagementColumn,
    ).toTypedArray()
    return contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    ExistingRow(
                        rowId = cursor.getLong(0),
                        itemId = cursor.getString(1)?.takeIf { it.isNotEmpty() },
                        browsable = cursor.isNull(2) || cursor.getInt(2) != 0,
                        // Without one, what the viewer removes stays removed.
                        engagementMillis = if (engagementColumn == null) Long.MAX_VALUE else cursor.getLong(3),
                    ),
                )
            }
        }
    }
}

/**
 * The columns both tables share. Absent ones are written as null, so an
 * update can't leave the last title's behind.
 */
private fun TopShelfSnapshot.Item.homeProgramValues(intentUri: String): ContentValues {
    val item = this
    return ContentValues().apply {
        put(TvContractCompat.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID, item.id)
        put(TvContractCompat.PreviewPrograms.COLUMN_CONTENT_ID, item.id)
        put(
            TvContractCompat.PreviewPrograms.COLUMN_TYPE,
            when (item.kind) {
                TopShelfSnapshot.ItemKind.MOVIE -> TvContractCompat.PreviewPrograms.TYPE_MOVIE
                TopShelfSnapshot.ItemKind.EPISODE -> TvContractCompat.PreviewPrograms.TYPE_TV_EPISODE
                TopShelfSnapshot.ItemKind.SERIES -> TvContractCompat.PreviewPrograms.TYPE_TV_SERIES
                TopShelfSnapshot.ItemKind.CLIP -> TvContractCompat.PreviewPrograms.TYPE_CLIP
            },
        )
        // An episode's card is its show's, with the episode's own name below.
        put(TvContractCompat.PreviewPrograms.COLUMN_TITLE, item.seriesTitle ?: item.title)
        put(TvContractCompat.PreviewPrograms.COLUMN_EPISODE_TITLE, item.title.takeIf { item.seriesTitle != null })
        put(TvContractCompat.PreviewPrograms.COLUMN_SEASON_DISPLAY_NUMBER, item.seasonNumber?.toString())
        put(TvContractCompat.PreviewPrograms.COLUMN_EPISODE_DISPLAY_NUMBER, item.episodeNumber?.toString())
        put(TvContractCompat.PreviewPrograms.COLUMN_POSTER_ART_URI, item.imageURL)
        put(
            TvContractCompat.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
            when (item.posterShape) {
                TopShelfSnapshot.PosterShape.POSTER -> TvContractCompat.PreviewPrograms.ASPECT_RATIO_2_3
                TopShelfSnapshot.PosterShape.SQUARE -> TvContractCompat.PreviewPrograms.ASPECT_RATIO_1_1
                TopShelfSnapshot.PosterShape.STANDARD -> TvContractCompat.PreviewPrograms.ASPECT_RATIO_4_3
                TopShelfSnapshot.PosterShape.WIDE -> TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9
            },
        )
        put(TvContractCompat.PreviewPrograms.COLUMN_INTENT_URI, intentUri)
        put(TvContractCompat.PreviewPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, item.positionMillis)
        put(TvContractCompat.PreviewPrograms.COLUMN_DURATION_MILLIS, item.durationMillis)
    }
}

private class WatchNextTable(private val app: Context) : HomeProgramTable {
    private val uri = TvContractCompat.WatchNextPrograms.CONTENT_URI

    override fun rows() =
        app.homePrograms(uri, TvContractCompat.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS)

    override fun insert(write: HomeProgramRow) = app.contentResolver.insert(uri, values(write)) != null

    override fun update(rowId: Long, write: HomeProgramRow) =
        app.contentResolver.update(TvContractCompat.buildWatchNextProgramUri(rowId), values(write), null, null) > 0

    override fun delete(rowId: Long) {
        app.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(rowId), null, null)
    }

    override fun deleteAll() {
        app.contentResolver.delete(uri, null, null)
    }

    private fun values(write: HomeProgramRow) =
        // It is there to carry on with, so it plays, through the app's own gate.
        write.item.homeProgramValues(write.item.playURL ?: write.item.displayURL).apply {
            put(
                TvContractCompat.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE,
                if (write.kind == TopShelfSnapshot.SectionKind.NEXT) {
                    TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_NEXT
                } else {
                    TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE
                },
            )
            put(TvContractCompat.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, write.engagementMillis)
        }
}

/** Programs on the Recently Added channel, which is made the first time there is something for it. */
private class RecentChannelTable(private val app: Context) : HomeProgramTable {
    private val resolver get() = app.contentResolver

    override fun rows(): List<ExistingRow>? {
        val uri = TvContractCompat.PreviewPrograms.CONTENT_URI
        return app.homePrograms(uri, engagementColumn = null)
    }

    override fun insert(write: HomeProgramRow): Boolean {
        val values = values(write)
        values.put(TvContractCompat.PreviewPrograms.COLUMN_CHANNEL_ID, channelId() ?: return false)
        return resolver.insert(TvContractCompat.PreviewPrograms.CONTENT_URI, values) != null
    }

    override fun update(rowId: Long, write: HomeProgramRow) =
        resolver.update(TvContractCompat.buildPreviewProgramUri(rowId), values(write), null, null) > 0

    override fun delete(rowId: Long) {
        resolver.delete(TvContractCompat.buildPreviewProgramUri(rowId), null, null)
    }

    override fun deleteAll() {
        resolver.delete(TvContractCompat.PreviewPrograms.CONTENT_URI, null, null)
    }

    private fun values(write: HomeProgramRow) = write.item.homeProgramValues(write.item.displayURL).apply {
        // The heaviest first.
        put(TvContractCompat.PreviewPrograms.COLUMN_WEIGHT, MAX_WEIGHT - write.position)
    }

    private fun channelId(): Long? = existingChannel() ?: createChannel()

    private fun existingChannel(): Long? = resolver.query(
        TvContractCompat.Channels.CONTENT_URI,
        arrayOf(TvContractCompat.Channels._ID, TvContractCompat.Channels.COLUMN_INTERNAL_PROVIDER_ID),
        null,
        null,
        null,
    )?.use { cursor ->
        var found: Long? = null
        while (found == null && cursor.moveToNext()) {
            if (cursor.getString(1) == CHANNEL_KEY) found = cursor.getLong(0)
        }
        found
    }

    private fun createChannel(): Long? {
        val open = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val values = ContentValues().apply {
            put(TvContractCompat.Channels.COLUMN_TYPE, TvContractCompat.Channels.TYPE_PREVIEW)
            put(TvContractCompat.Channels.COLUMN_DISPLAY_NAME, "Recently Added")
            put(TvContractCompat.Channels.COLUMN_INTERNAL_PROVIDER_ID, CHANNEL_KEY)
            put(TvContractCompat.Channels.COLUMN_APP_LINK_INTENT_URI, open.toUri(Intent.URI_INTENT_SCHEME))
        }
        val id = resolver.insert(TvContractCompat.Channels.CONTENT_URI, values)
            ?.let { android.content.ContentUris.parseId(it) } ?: return null
        // A launcher won't show a channel without a logo.
        runCatching {
            ContextCompat.getDrawable(app, R.drawable.ic_launcher)
                ?.let { ChannelLogoUtils.storeChannelLogo(app, id, it.toBitmap()) }
        }.onFailure { Log.w(LOG_TAG, "Couldn't store the channel's logo", it) }
        // An app's first channel is shown without asking; later, hiding it is
        // the viewer's, so this is asked once, here.
        runCatching { TvContractCompat.requestChannelBrowsable(app, id) }
            .onFailure { Log.w(LOG_TAG, "Couldn't ask for the channel to be shown", it) }
        return id
    }

    private companion object {
        const val CHANNEL_KEY = "recently-added"
        const val MAX_WEIGHT = 1_000
    }
}
