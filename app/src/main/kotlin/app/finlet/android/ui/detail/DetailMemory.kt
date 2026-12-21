package app.finlet.android.ui.detail

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import app.finlet.android.ui.FocusMemory

/** Focus and scroll of one open Detail page. */
@Stable
class DetailMemory {
    val focus = FocusMemory()
    val list = LazyListState()
    private val rows = mutableMapOf<String, LazyListState>()

    /** [start] only matters the first time the row is shown. */
    fun row(key: String, start: Int = 0): LazyListState =
        rows.getOrPut(key) { LazyListState(firstVisibleItemIndex = start) }
}

/**
 * The pages of the Detail stack. Detail leaves the composition under the
 * player, a person page and a genre grid; this is how it comes back to the
 * card you left. Route ids only grow, so a page beyond the one on screen has
 * been closed and is forgotten.
 */
class DetailMemories {
    private val pages = mutableMapOf<Long, DetailMemory>()

    fun page(routeId: Long): DetailMemory {
        pages.keys.removeAll { it > routeId }
        return pages.getOrPut(routeId) { DetailMemory() }
    }

    fun reset() = pages.clear()
}

/** The key of everything on the page that can be returned to. */
internal object DetailKeys {
    const val PLAY = "play"
    const val START_OVER = "start-over"
    const val TRAILER = "trailer"
    const val SERIES = "series"
    const val VERSION = "version"
    const val SAVE = "save"
    const val FAVORITE = "favorite"
    const val WATCHED = "watched"
    const val DETAILS = "details"
    const val RETRY = "retry"
    const val BACK = "back"
}
