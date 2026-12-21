package app.finlet.android.download

import app.finlet.android.parental.SavedForGate
import app.finlet.android.session.SessionStore
import app.finlet.core.download.DownloadKey
import app.finlet.core.download.DownloadManager
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.DownloadsLogic
import app.finlet.core.download.OfflineLibrary
import app.finlet.core.jellyfin.MediaItem

/** What was stored with the active server's saved titles, for the kid gate. */
class DownloadsForGate(
    private val manager: DownloadManager,
    private val session: SessionStore,
    private val answers: SavedAnswers,
) : SavedForGate {
    override suspend fun prepare() = answers.ready()

    private fun records(): List<DownloadRecord> {
        val server = session.activeServerId.value ?: return emptyList()
        return manager.records.value.values.filter { it.serverId == server }
    }

    override fun seriesRating(seriesId: String): String? = DownloadsLogic.savedSeriesRating(seriesId, records())

    override fun members(boxSetId: String): List<MediaItem> =
        OfflineLibrary.members(boxSetId, records().filter(answers::shows))

    override fun isWithheld(item: MediaItem): Boolean {
        val server = session.activeServerId.value ?: return false
        val record = manager.records.value[DownloadKey(server, item.id)]
        return when {
            record != null -> !answers.shows(record)
            item.isGroup -> answers.of(item.id) != true && records().any { it.belongsTo(item.id) }
            else -> false
        }
    }
}

/** Saved with this series or box set. */
internal fun DownloadRecord.belongsTo(groupId: String): Boolean =
    this.groupId == groupId || DownloadsLogic.seriesId(this) == groupId
