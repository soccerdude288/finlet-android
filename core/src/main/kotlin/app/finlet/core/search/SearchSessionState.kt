package app.finlet.core.search

import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.util.LoadState

/**
 * Pure search lifecycle state (port of FinletTVSearchState).
 *
 * Tracks [answeredTerm] separately from in-flight local-only passes so
 * returning from Detail does not re-run the search and reshuffle rows under
 * focus restore, while a local first paint does not skip the server merge.
 */
data class SearchSessionState(
    val profileId: String? = null,
    val results: List<MediaItem> = emptyList(),
    val phase: LoadState = LoadState.Empty,
    val answeredTerm: String? = null,
    val requestId: Long? = null,
    private val nextRequestId: Long = 1L,
) {
    fun activate(profileId: String?): SearchSessionState = SearchSessionState(
        profileId = profileId,
        results = emptyList(),
        phase = LoadState.Empty,
        answeredTerm = null,
        requestId = null,
        nextRequestId = nextRequestId,
    )

    /**
     * Start a search for [term] under [profileId]. Returns the updated state
     * and the new request id (or null when [profileId] is null or [term] is
     * empty, in which case results are cleared).
     */
    fun begin(term: String, profileId: String?): Pair<SearchSessionState, Long?> {
        val base = if (this.profileId != profileId) activate(profileId) else this
        if (profileId == null || term.isEmpty()) {
            return base.copy(
                results = emptyList(),
                phase = LoadState.Empty,
                answeredTerm = null,
                requestId = null,
            ) to null
        }
        val id = base.nextRequestId
        val nextPhase = if (base.results.isEmpty()) LoadState.Loading else base.phase
        return base.copy(
            phase = nextPhase,
            requestId = id,
            nextRequestId = id + 1L,
        ) to id
    }

    /**
     * Publish results for [requestId]. May be called more than once per
     * request: kid search publishes local matches first (`term = null`), then
     * the merged list once the server answers (`term = trimmedQuery`).
     */
    fun finish(
        result: Result<List<MediaItem>>,
        visibleResults: List<MediaItem>,
        profileId: String,
        requestId: Long,
        currentProfileId: String?,
        term: String? = null,
    ): SearchSessionState {
        if (this.profileId != profileId ||
            currentProfileId != profileId ||
            this.requestId != requestId
        ) {
            return this
        }
        return result.fold(
            onSuccess = { found ->
                copy(
                    results = found,
                    phase = LoadState.from(Result.success(visibleResults)),
                    answeredTerm = term,
                )
            },
            onFailure = {
                copy(phase = LoadState.Failed)
            },
        )
    }

    /** [results] are already the server's answer to [term]. */
    fun answers(term: String): Boolean = answeredTerm == term && phase == LoadState.Loaded
}
