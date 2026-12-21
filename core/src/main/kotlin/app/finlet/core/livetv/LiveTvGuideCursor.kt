package app.finlet.core.livetv

import java.time.Duration
import java.time.Instant

/**
 * Where D-pad focus is in the guide. A row and a moment rather than a cell,
 * so Up and Down keep to the same time (as on a cable guide) and the cursor
 * survives new pages, a rolled window or a re-sorted channel list.
 */
data class LiveTvGuideCursor(
    val channelId: String,
    val anchor: Instant,
    /** The time at the left edge of what is on screen. */
    val viewStart: Instant,
)

enum class LiveTvGuideMove { UP, DOWN, LEFT, RIGHT }

/** The guide as the navigator needs it. */
data class LiveTvGuideGrid(
    val channelIds: List<String>,
    val from: Instant,
    val to: Instant,
    val now: Instant,
    /** How much time fits across the screen. */
    val span: Duration,
    val cells: (channelId: String) -> List<LiveTvGuideCell>,
)

object LiveTvGuideNavigator {
    /** The first channel, at now. Null with no channels. */
    fun start(grid: LiveTvGuideGrid): LiveTvGuideCursor? {
        val channel = grid.channelIds.firstOrNull() ?: return null
        return LiveTvGuideCursor(channel, clampAnchor(grid.now, grid), grid.from)
    }

    /** [cursor] put back inside a guide that may have changed under it. */
    fun settle(cursor: LiveTvGuideCursor?, grid: LiveTvGuideGrid): LiveTvGuideCursor? {
        if (cursor == null || cursor.channelId !in grid.channelIds) return start(grid)
        // The time it was on has gone by: back to what is on now.
        val anchor = if (cursor.anchor < grid.from) grid.now else cursor.anchor
        return cursor.copy(
            anchor = clampAnchor(anchor, grid),
            viewStart = if (cursor.anchor < grid.from) grid.from else cursor.viewStart.coerceIn(grid.from, grid.to),
        )
    }

    fun cell(cursor: LiveTvGuideCursor, grid: LiveTvGuideGrid): LiveTvGuideCell? =
        grid.cells(cursor.channelId).firstOrNull { it.contains(cursor.anchor) }

    /** Null means the move leaves the guide (Up from the first row). */
    fun move(cursor: LiveTvGuideCursor, move: LiveTvGuideMove, grid: LiveTvGuideGrid): LiveTvGuideCursor? {
        val row = grid.channelIds.indexOf(cursor.channelId)
        return when (move) {
            LiveTvGuideMove.UP -> grid.channelIds.getOrNull(row - 1)?.let { cursor.copy(channelId = it) }
            LiveTvGuideMove.DOWN -> grid.channelIds.getOrNull(row + 1)?.let { cursor.copy(channelId = it) } ?: cursor
            LiveTvGuideMove.LEFT, LiveTvGuideMove.RIGHT -> {
                val cells = grid.cells(cursor.channelId)
                val index = cells.indexOfFirst { it.contains(cursor.anchor) }
                val step = if (move == LiveTvGuideMove.LEFT) -1 else 1
                val target = cells.getOrNull(index + step)
                if (target != null) {
                    cursor.copy(
                        anchor = if (target.contains(grid.now)) grid.now else target.start,
                        viewStart = scrolledTo(target, cursor.viewStart, grid),
                    )
                } else {
                    // At either end: only uncover the rest of the edge cell.
                    cells.getOrNull(index)?.let { cursor.copy(viewStart = scrolledTo(it, cursor.viewStart, grid)) } ?: cursor
                }
            }
        }
    }

    /** The left edge that shows [cell] from its start, moving only when it has to. */
    private fun scrolledTo(cell: LiveTvGuideCell, viewStart: Instant, grid: LiveTvGuideGrid): Instant {
        val slot = LiveTvSchedule.slot
        val target = when {
            cell.start < viewStart -> LiveTvSchedule.slotStart(cell.start)
            // Less than a half hour of it would show: keep one slot of what came before.
            cell.start > viewStart + grid.span - slot -> LiveTvSchedule.slotStart(cell.start) - slot
            else -> viewStart
        }
        return maxOf(target, grid.from)
    }

    private fun clampAnchor(anchor: Instant, grid: LiveTvGuideGrid): Instant =
        anchor.coerceIn(grid.from, maxOf(grid.from, grid.to.minusSeconds(1)))
}
