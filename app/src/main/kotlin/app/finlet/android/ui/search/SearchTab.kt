package app.finlet.android.ui.search

import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.finlet.android.AppViewModel
import app.finlet.android.cardActions
import app.finlet.android.performCardAction
import app.finlet.android.search.openPersonResult
import app.finlet.android.search.searchOwner
import app.finlet.android.ui.UiMemory
import app.finlet.android.ui.voiceRecognizer
import app.finlet.android.ui.voiceSearchQuery

/** Search's data: the store's, while it belongs to whoever is signed in. */
@Composable
fun SearchTab(viewModel: AppViewModel, memory: UiMemory, offline: Boolean) {
    val session = viewModel.session
    val store = viewModel.searchStore
    val profile by session.profile.collectAsStateWithLifecycle()
    val serverId by session.activeServerId.collectAsStateWithLifecycle()
    val kidRatings by viewModel.kidRatings.collectAsStateWithLifecycle()
    val owner = remember(profile, serverId, kidRatings) { viewModel.searchOwner() }

    val storeOwner by store.owner.collectAsStateWithLifecycle()
    val resets by store.resets.collectAsStateWithLifecycle()
    val query by store.query.collectAsStateWithLifecycle()
    val results by store.results.collectAsStateWithLifecycle()
    val error by store.error.collectAsStateWithLifecycle()
    val busy by store.busy.collectAsStateWithLifecycle()
    val library by store.kidLibrary.collectAsStateWithLifecycle()
    val libraryLoaded by store.kidLibraryLoaded.collectAsStateWithLifecycle()
    val recentSearches by store.recentSearches.collectAsStateWithLifecycle()
    val homeRows by viewModel.rows.collectAsStateWithLifecycle()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()

    LaunchedEffect(owner, resets, offline) { store.activate() }

    val context = LocalContext.current
    val voiceIntent = remember { context.packageManager.voiceSearchIntent() }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        voiceSearchQuery(result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS))?.let(viewModel::search)
    }
    val actions = remember(viewModel) {
        SearchActions(
            visible = viewModel::visibleItems,
            search = { store.search(it) },
            retry = { store.search(store.query.value, force = true) },
            open = viewModel::openDetail,
            openGenre = viewModel::openGenreGrid,
            openPerson = { viewModel.openPersonResult(it) },
            recordSearch = { store.recordRecentSearch(it) },
            clearRecentSearches = { store.clearRecentSearches() },
            cardActions = { viewModel.cardActions(it) },
            performCardAction = { action, item -> viewModel.performCardAction(action, item) },
        )
    }

    val isKid = owner?.grownUp != true
    // Until the store is this profile's, none of it may be drawn.
    val mine = owner != null && owner == storeOwner
    SearchScreen(
        state = if (mine) {
            SearchState(
                gate = owner,
                isKid = isKid,
                query = query,
                results = results,
                error = error,
                busy = busy,
                library = library,
                libraryLoaded = libraryLoaded,
                recentActivity = remember(homeRows, owner) { store.recentActivity(homeRows) },
                recentSearches = recentSearches,
                favorites = favorites,
                offline = offline,
            )
        } else {
            SearchState(gate = owner, isKid = isKid, offline = offline)
        },
        actions = actions,
        memory = memory,
        onVoiceSearch = voiceIntent?.let { intent -> { runCatching { voice.launch(intent) } } },
    )
}

/**
 * The system speech recognizer (Google's voice UI on Google TV), or null on a
 * TV without one. Asking for a free-form phrase in the device language; the
 * app needs no microphone permission because the recognizer owns the mic.
 *
 * A TV can have several, and then Android stops to ask which: name one.
 */
private fun PackageManager.voiceSearchIntent(): Intent? {
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a movie or show")
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
    }
    val found = queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo }
    if (found.isEmpty()) return null
    val preferred = resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    val chosen = voiceRecognizer(found.map { it.packageName }, preferred)
    return intent.apply { found.firstOrNull { it.packageName == chosen }?.let { setClassName(it.packageName, it.name) } }
}
