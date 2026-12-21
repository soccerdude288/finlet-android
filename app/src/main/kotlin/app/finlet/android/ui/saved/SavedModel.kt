package app.finlet.android.ui.saved

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Stable
import app.finlet.android.download.SavedLayout
import app.finlet.android.ui.FocusMemory
import app.finlet.core.download.DownloadPhase
import app.finlet.core.download.DownloadRemovalCopy
import app.finlet.core.download.DownloadsLogic
import app.finlet.core.download.GroupDownloadSummary
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.playback.ByteFormat

/** What the save screens say (`Copy.swift`, for a TV), in the profile's register. */
class SavedCopy(private val kid: Boolean) {
    val title: String get() = if (kid) "Saved on this TV" else "Saved"
    val ready: String get() = if (kid) "Ready to watch offline" else "On this TV"

    /** [bytes] are this profile's titles; [room] is what may still be saved. */
    fun summary(count: Int, bytes: Long, room: Long?): String = buildList {
        add("$count saved")
        add("${ByteFormat.string(bytes)} used")
        room?.let { add("room for ${ByteFormat.string(it)}") }
        if (kid) add("works without wifi")
    }.joinToString(" · ")

    val hint: String
        get() = if (kid) {
            "Press OK to watch. Hold OK for more."
        } else {
            "Press OK to play. Hold OK to see more or to remove it."
        }

    // Nothing saved

    val emptyTitle: String get() = if (kid) "Nothing saved yet!" else "Nothing saved yet"

    fun emptyHint(offline: Boolean): String = when {
        offline && kid -> "Ask a grown-up for wifi to save shows."
        offline -> "Connect to your server to save titles."
        kid -> "Use the Save button on any movie or show to keep it on this TV."
        else -> "Use the Save button on any title to keep it on this TV. It plays here without the server."
    }

    val emptyAction: String get() = if (kid) "Find something to save" else "Browse the library"

    // Stopping what isn't finished

    fun stopTitle(name: String): String = "Stop saving $name?"

    val stopMessage: String
        get() = if (kid) "It won't be saved on this TV." else "What has been saved of it so far is discarded."

    fun stopAllTitle(count: Int): String =
        if (count == 1) "Stop saving 1 title?" else "Stop saving $count titles?"

    val stopAllMessage: String get() = "Anything already saved stays on this TV."

    fun stopRestMessage(saved: Int, remaining: Int, noun: String): String {
        val left = if (remaining == 1) "1 more $noun is on the way." else "$remaining more ${noun}s are on the way."
        val kept = if (saved == 1) "1 saved $noun stays on this TV." else "$saved saved ${noun}s stay on this TV."
        return "$left $kept"
    }

    val resume: String get() = if (kid) "Keep going" else "Resume"
}

/** A question whose safe answer is first and has the focus. */
data class SaveQuestion(
    val title: String,
    val message: String,
    val confirm: String,
    val cancel: String,
)

/** What the menu of a save offers. */
enum class SaveChoice { TAKE_OVER, PAUSE, RESUME, TRY_AGAIN, STOP, STOP_REST, REMOVE }

object SaveLogic {
    /**
     * [phase] of the title, or of the group its children add up to.
     * [canTakeOver]: it waits for somebody else's sign-in, and may go on without.
     */
    fun choices(
        phase: DownloadPhase?,
        isGroup: Boolean,
        summary: GroupDownloadSummary,
        canTakeOver: Boolean = false,
    ): List<SaveChoice> {
        val ends = when {
            !isGroup -> listOf(if (phase == DownloadPhase.DONE) SaveChoice.REMOVE else SaveChoice.STOP)
            summary.saved > 0 && summary.unfinished > 0 -> listOf(SaveChoice.STOP_REST, SaveChoice.REMOVE)
            summary.saved > 0 -> listOf(SaveChoice.REMOVE)
            else -> listOf(SaveChoice.STOP)
        }
        return when (phase) {
            DownloadPhase.QUEUED, DownloadPhase.DOWNLOADING ->
                listOfNotNull(SaveChoice.TAKE_OVER.takeIf { canTakeOver }, SaveChoice.PAUSE) + ends
            DownloadPhase.PAUSED -> listOf(SaveChoice.RESUME) + ends
            DownloadPhase.FAILED -> listOf(SaveChoice.TRY_AGAIN) + ends
            DownloadPhase.DONE -> ends
            null -> emptyList()
        }
    }

    fun label(choice: SaveChoice, copy: SavedCopy, summary: GroupDownloadSummary): String = when (choice) {
        SaveChoice.TAKE_OVER -> "Save it as me"
        SaveChoice.PAUSE -> if (summary.inFlight > 1) "Pause all" else "Pause"
        SaveChoice.RESUME -> copy.resume
        SaveChoice.TRY_AGAIN -> "Try again"
        SaveChoice.STOP -> "Stop saving"
        SaveChoice.STOP_REST -> "Stop saving the rest"
        SaveChoice.REMOVE -> if (summary.unfinished > 0) "Remove all, including ${summary.saved} saved" else "Remove from this TV"
    }

    fun noun(target: MediaItem): String = if (target.isSeries) "episode" else "video"

    /** What is asked before [choice] does anything; null when nothing would be lost. */
    fun question(
        choice: SaveChoice,
        target: MediaItem,
        phase: DownloadPhase?,
        summary: GroupDownloadSummary,
        copy: SavedCopy,
    ): SaveQuestion? = when (choice) {
        SaveChoice.TAKE_OVER, SaveChoice.PAUSE, SaveChoice.RESUME, SaveChoice.TRY_AGAIN -> null
        // A save that failed holds nothing anyone would mourn.
        SaveChoice.STOP -> if (phase == DownloadPhase.FAILED) null else removal(target, 0, isSaved = false)
        SaveChoice.STOP_REST -> SaveQuestion(
            title = "Stop saving the rest?",
            message = copy.stopRestMessage(summary.saved, summary.unfinished, noun(target)),
            confirm = "Stop saving",
            cancel = "Keep saving",
        )
        SaveChoice.REMOVE -> removal(target, summary.saved, isSaved = true)
    }

    private fun removal(target: MediaItem, savedChildren: Int, isSaved: Boolean): SaveQuestion {
        val copy = DownloadRemovalCopy.of(target, savedChildren, isSaved)
        return SaveQuestion(copy.title, copy.message, copy.confirmLabel, copy.cancelLabel)
    }

    /** Children a whole-group save would still queue; null when the children aren't known. */
    fun remaining(children: List<MediaItem>?, phaseOf: (MediaItem) -> DownloadPhase?): Int? =
        savable(children)?.count { child -> phaseOf(child).let { it == null || it == DownloadPhase.FAILED } }

    fun savable(children: List<MediaItem>?): List<MediaItem>? = children?.filter { !it.isVirtual && !it.isGroup }

    /** "Save all 130 episodes?" before a whole group is queued: one stray OK must never do that. */
    fun saveAll(target: MediaItem, remaining: Int?, alreadySaving: Int): SaveQuestion {
        val noun = if (target.isSeries) "episode" else "title"
        val title = when {
            remaining == null || remaining <= 0 -> "Save every $noun of ${target.name}?"
            alreadySaving > 0 -> "Save the other $remaining $noun${if (remaining == 1) "" else "s"}?"
            else -> "Save all $remaining $noun${if (remaining == 1) "" else "s"}?"
        }
        return SaveQuestion(
            title = title,
            message = "They'll be saved to this TV in the background and use its storage.",
            confirm = "Save All",
            cancel = "Cancel",
        )
    }

    /**
     * How a running save reads: "42%", or "Saving… 120 MB" while the server
     * can't say how long the file will be.
     */
    fun status(phase: DownloadPhase, percent: Int, written: Long): String = when (phase) {
        DownloadPhase.QUEUED -> "Waiting"
        DownloadPhase.DOWNLOADING -> when {
            percent > 0 -> "$percent%"
            written > 0 -> "Saving… ${ByteFormat.string(written)}"
            else -> "Saving…"
        }
        DownloadPhase.PAUSED -> if (percent > 0) "Paused · $percent%" else "Paused"
        DownloadPhase.FAILED -> "Couldn't save"
        DownloadPhase.DONE -> "Saved"
    }

    /** Detail's button; [DownloadsLogic.detailCaption], except that an unknown length is not "0%". */
    fun caption(phase: DownloadPhase?, percent: Int, isGroup: Boolean): String =
        if (phase == DownloadPhase.DOWNLOADING) {
            if (percent > 0) "$percent%" else "Saving…"
        } else {
            DownloadsLogic.detailCaption(phase, progress = 0.0, isGroup = isGroup)
        }

    /** What TalkBack says on Detail's button; the percentage is in its state, in tens. */
    fun spoken(phase: DownloadPhase?, isGroup: Boolean): String = when (phase) {
        null -> if (isGroup) "Save all" else "Save"
        DownloadPhase.QUEUED -> "Waiting to save"
        DownloadPhase.DOWNLOADING -> "Saving"
        DownloadPhase.PAUSED -> "Saving paused"
        DownloadPhase.FAILED -> "Couldn't save, try again"
        DownloadPhase.DONE -> "Saved"
    }

    /** "40 percent": in tens, so TalkBack isn't talking the whole time. */
    fun spokenPercent(percent: Int): String? = (percent / 10 * 10).takeIf { it > 0 }?.let { "$it percent" }
}

/** Names the Saved page's focusable things, and picks where focus goes when one is gone. */
internal object SavedFocus {
    const val EMPTY = "empty"

    fun saving(id: String): String = "saving:$id"
    fun tile(id: String): String = "tile:$id"

    /** Every key on the page, in reading order. */
    fun keys(layout: SavedLayout): List<String> =
        layout.saving.map { saving(it.id) } + layout.tiles.map { tile(it.id) }

    /**
     * [key] if it is still there. A save that finished or was stopped gives
     * way to the one in its place, then to the title it became, then to the
     * page's first. Null when there is nothing left to focus.
     */
    fun resolve(key: String?, now: SavedLayout, before: SavedLayout?, hasEmptyAction: Boolean): String? {
        val keys = keys(now)
        if (key != null && key in keys) return key
        if (keys.isEmpty()) return EMPTY.takeIf { hasEmptyAction }
        if (key == null || before == null) return keys.first()
        val card = before.saving.indexOfFirst { saving(it.id) == key }
        if (card >= 0) {
            now.saving.getOrNull(card.coerceAtMost(now.saving.lastIndex))?.let { return saving(it.id) }
            val item = before.saving[card].item
            now.tiles.firstOrNull { it.id == item.id || it.id == item.seriesId }?.let { return tile(it.id) }
            return keys.first()
        }
        val place = before.tiles.indexOfFirst { tile(it.id) == key }
        if (place >= 0) now.tiles.getOrNull(place.coerceAtMost(now.tiles.lastIndex))?.let { return tile(it.id) }
        return keys.first()
    }
}

/** The Saved page's place, kept while Detail or the player covers it. */
@Stable
class SavedMemory {
    val focus = FocusMemory()
    var grid = LazyGridState()
        private set
    var row = LazyListState()
        private set

    /** Opened from a button that is gone now: the page takes the focus. */
    var focusOnOpen = false

    /** The layout last on screen. */
    internal var shown: SavedLayout? = null

    /** Focus is on one of the page's own controls. */
    internal var contentFocused = false

    fun reset() {
        focus.forget()
        grid = LazyGridState()
        row = LazyListState()
        focusOnOpen = false
        shown = null
    }
}
