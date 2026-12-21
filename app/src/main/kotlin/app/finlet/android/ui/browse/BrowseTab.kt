package app.finlet.android.ui.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.finlet.android.AppViewModel
import app.finlet.android.ui.LocalCardSaves
import app.finlet.android.ui.UiMemory
import app.finlet.core.library.BrowseFacets

/** Browse's data: what the server offers, narrowed to what this profile may see. */
@Composable
fun BrowseTab(viewModel: AppViewModel, memory: UiMemory, offline: Boolean) {
    val session = viewModel.session
    val profile by session.profile.collectAsStateWithLifecycle()
    val views by viewModel.views.collectAsStateWithLifecycle()
    val libraryCounts by viewModel.libraryCounts.collectAsStateWithLifecycle()
    val filters by viewModel.libraryFilters.collectAsStateWithLifecycle()
    val homeRows by viewModel.rows.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val kidRatings by viewModel.kidRatings.collectAsStateWithLifecycle()
    val samples by viewModel.genreArt.samples.collectAsStateWithLifecycle()
    val serverAnswered by viewModel.serverAnswered.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val grownUp = profile?.isGrownUp == true

    // After Home has settled, so its titles are used before any request is made.
    LaunchedEffect(profile?.id, grownUp, kidRatings, filters.genres, offline, busy) {
        if (!grownUp && !busy) viewModel.genreArt.sample(filters.genres)
    }
    val genreArt = remember(profile, kidRatings, filters.genres, homeRows, samples) {
        if (grownUp) null else viewModel.genreArt.representatives(filters.genres)
    }
    val genres = (if (genreArt == null) filters.genres else filters.genres.filter { it in genreArt }).distinct()
    val tags = BrowseFacets.tags(filters.tags, grownUp).distinct()

    BrowseScreen(
        views = views,
        libraryCounts = libraryCounts,
        genres = genres,
        genreArt = genreArt,
        tags = tags,
        playlists = playlists,
        favoritesCount = favorites.size,
        presentation = BrowsePresentation.resolve(
            isBare = views.isEmpty() && genres.isEmpty() && tags.isEmpty() && playlists.isEmpty() && favorites.isEmpty(),
            offline = offline,
            serverAnswered = serverAnswered,
            busy = busy,
        ),
        busy = busy,
        offline = offline,
        hasSaved = LocalCardSaves.current.hasAny,
        memory = memory,
        onOpenGrid = viewModel::openGrid,
        onRetry = viewModel::refreshHome,
    )
}
