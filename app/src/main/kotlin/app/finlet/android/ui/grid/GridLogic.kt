package app.finlet.android.ui.grid

import app.finlet.core.jellyfin.MediaItem

// Focus keys on a poster grid, and the rules for moving between them.

internal const val ARRANGE_KEY = "arrange"
internal const val CLEAR_KEY = "clear"
internal const val MESSAGE_KEY = "message"

/** The title row above the posters is the lazy grid's first item. */
internal const val HEADER_ITEMS = 1

internal fun itemKey(id: String): String = "item:$id"

/** The poster a focus key names, if it is in [items]. */
internal fun gridItem(key: String?, items: List<MediaItem>): MediaItem? =
    key?.let { items.firstOrNull { item -> itemKey(item.id) == key } }

/**
 * Where focus belongs once posters are on screen: where it last was if that
 * is still there, else the first poster. A button that came with a message
 * ("Clear filters") is gone by then.
 */
internal fun gridFocusKey(lastKey: String?, items: List<MediaItem>): String = when {
    lastKey == ARRANGE_KEY -> ARRANGE_KEY
    lastKey != null && gridItem(lastKey, items) != null -> lastKey
    else -> items.firstOrNull()?.let { itemKey(it.id) } ?: CLEAR_KEY
}

/** Back in a scrolled grid goes to the top first; at the top it leaves. */
internal fun backGoesToTop(firstVisibleIndex: Int, firstVisibleOffset: Int): Boolean =
    firstVisibleIndex > 0 || firstVisibleOffset > 0

/** The poster to focus when [id] is about to leave [items]: the next one, else the one before. */
internal fun focusAfterRemoval(id: String, items: List<MediaItem>): String? {
    val index = items.indexOfFirst { it.id == id }
    if (index < 0) return null
    return (items.getOrNull(index + 1) ?: items.getOrNull(index - 1))?.id
}
