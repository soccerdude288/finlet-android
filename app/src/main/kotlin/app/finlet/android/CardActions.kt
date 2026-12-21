package app.finlet.android

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.GridCardState

// A poster's long-press menu (AppStore+FinletTVCardActions). Every action sets
// an explicit state, so a menu built a moment ago cannot flip an item the
// wrong way if the state changed underneath it.

enum class CardAction { MARK_WATCHED, MARK_UNWATCHED, ADD_FAVORITE, REMOVE_FAVORITE }

/**
 * What [item]'s menu offers. Watched state is for grown-ups only, as
 * everywhere; favorites are for everyone. People, and anything the gate
 * hides, have no menu.
 */
fun AppViewModel.cardActions(item: MediaItem): List<CardAction> {
    if (item.type == JellyfinItemType.PERSON || isBlocked(item)) return emptyList()
    return buildList {
        if (canEditWatchState) {
            add(if (isCardPlayed(item)) CardAction.MARK_UNWATCHED else CardAction.MARK_WATCHED)
        }
        add(if (isFavorite(item)) CardAction.REMOVE_FAVORITE else CardAction.ADD_FAVORITE)
    }
}

/** Does nothing when [item] is already in that state, or the profile may not change it. */
fun AppViewModel.performCardAction(action: CardAction, item: MediaItem) {
    when (action) {
        CardAction.MARK_WATCHED -> setCardWatched(item, true)
        CardAction.MARK_UNWATCHED -> setCardWatched(item, false)
        CardAction.ADD_FAVORITE -> setFavorite(item, true)
        CardAction.REMOVE_FAVORITE -> setFavorite(item, false)
    }
}

private fun AppViewModel.setCardWatched(item: MediaItem, watched: Boolean) {
    if (!canEditWatchState || isBlocked(item) || isCardPlayed(item) == watched) return
    setPlayed(watched, item)
}

/** The grid's own copy knows a mark made since the menu's copy was drawn. */
private fun AppViewModel.isCardPlayed(item: MediaItem): Boolean =
    GridCardState.isPlayed(gridCopy(item.id) ?: item)
