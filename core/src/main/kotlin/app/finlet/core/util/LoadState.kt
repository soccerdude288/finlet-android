package app.finlet.core.util

// LoadState (port of MovieTime/Core/LoadState.swift).
// Lightweight fetch lifecycle for grid/search/episode/collection queries, so
// screens can tell "the server has nothing here" (Empty) apart from "the
// query never made it" (Failed) — and offer a retry only where retrying can
// help. Offline fallbacks (cached rows, completed downloads) are successes,
// never failures: downloads-only mode is a working state, not an error.

/**
 * A content query failed to reach the server while online — distinct from a
 * genuinely empty result.
 */
class QueryError : Exception()

sealed class LoadState {
    data object Loading : LoadState()
    data object Loaded : LoadState()
    data object Empty : LoadState()
    data object Failed : LoadState()

    companion object {
        /** Resolve from a fetch result; an empty success loads as [Empty]. */
        fun <T> from(result: Result<List<T>>): LoadState = result.fold(
            onSuccess = { items -> if (items.isEmpty()) Empty else Loaded },
            onFailure = { Failed },
        )
    }
}
