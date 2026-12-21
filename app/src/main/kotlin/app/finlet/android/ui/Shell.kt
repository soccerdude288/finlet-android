package app.finlet.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.Text
import app.finlet.android.ui.home.HomeFocus

/**
 * State that must outlive a screen being swapped out for a full-screen
 * overlay (Detail, Grid, Player): scroll positions and the focused element.
 */
@Stable
class UiMemory {
    val homeFocus = FocusMemory()
    val homeList = LazyListState()
    val homeRows = mutableMapOf<String, LazyListState>()
    /** Each row's last focused card; see [RowFocus]. */
    val rowCards = mutableMapOf<String, String>()
    val home = app.finlet.android.ui.home.HomeMemory()
    val browseFocus = FocusMemory()
    val browseList = LazyListState()
    val saved = app.finlet.android.ui.saved.SavedMemory()
    val search = app.finlet.android.ui.search.SearchMemory()
    val gridFocus = mutableMapOf<String, FocusMemory>()
    val gridStates = mutableMapOf<String, LazyGridState>()
    val detail = app.finlet.android.ui.detail.DetailMemories()
    val shellTabFocus = FocusRequester()
    val liveTv = app.finlet.android.ui.livetv.LiveTvMemory()

    // Settings is replaced by PIN setup, proofs and reports; keep its place.
    var settingsSection: String? = null
    var settingsKidPage: String? = null

    /** A parent has just proved themselves to clear all downloads: ask once more. */
    var confirmClearDownloads by mutableStateOf(false)
    val settingsPaneFocus = FocusMemory()

    /** Set when an overlay covered the shell while its content had focus. */
    var returnToContent = false
    /** Home's first-launch focus on the billboard has happened. */
    var homeIntroDone = false

    /** Bumped by [reset] so screens can redo their first-visit focus. */
    var generation by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    /** True once after coming back from an overlay; tab switches don't count. */
    fun consumeReturnToContent(): Boolean = returnToContent.also { returnToContent = false }

    fun homeRow(key: String): LazyListState = homeRows.getOrPut(key) { LazyListState() }
    fun gridMemory(key: String): FocusMemory = gridFocus.getOrPut(key) { FocusMemory() }
    fun gridState(key: String): LazyGridState = gridStates.getOrPut(key) { LazyGridState() }

    /** A new profile or server starts from the top. */
    fun reset() {
        homeFocus.forget(); browseFocus.forget()
        home.reset()
        search.reset()
        saved.reset()
        homeList.requestScrollToItem(0)
        homeRows.clear(); rowCards.clear(); gridFocus.clear(); gridStates.clear()
        liveTv.reset()
        detail.reset()
        returnToContent = false
        homeIntroDone = false
        settingsSection = null
        settingsKidPage = null
        confirmClearDownloads = false
        settingsPaneFocus.forget()
        generation++
    }
}

/** Tabs in the order they appear in the top bar; Settings is the gear at the end. */
private val TopTabs = listOf(ShellTab.SEARCH, ShellTab.HOME, ShellTab.BROWSE)

/**
 * The Google TV shell: a top bar (search, Home, Browse, Saved, then profile and
 * settings at the right) over the tab's content.
 *
 * Back from the content moves focus up to the tab bar; Back on the tab bar
 * goes to Home; Back on Home's tab leaves the app.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AppShell(
    tab: ShellTab,
    onTab: (ShellTab) -> Unit,
    memory: UiMemory,
    profileName: String?,
    profileArt: app.finlet.core.avatar.AvatarArt?,
    profileImageUrl: String?,
    onSwitchProfile: () -> Unit,
    /** Grown-ups on a server with a tuner (LiveTvPolicy). */
    showLiveTv: Boolean = false,
    content: @Composable (ShellTab) -> Unit,
) {
    var contentHasFocus by remember { mutableStateOf(false) }
    var barHasFocus by remember { mutableStateOf(false) }
    val latestContentFocus by rememberUpdatedState(contentHasFocus)
    // Detail/Grid/Player replace the shell; remember to put focus back.
    // A shell that shows only for a moment (a parent proof just closed, and the
    // title it allowed is about to play) hands on the return it couldn't finish.
    val returning = remember { memory.returnToContent }
    var settling by remember { mutableStateOf(returning) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(HomeFocus.CLAIM_DELAYS_MILLIS.sum())
        settling = false
    }
    LaunchedEffect(contentHasFocus) { if (contentHasFocus) settling = false }
    val latestSettling by rememberUpdatedState(settling)
    DisposableEffect(Unit) {
        onDispose { if (latestContentFocus || latestSettling) memory.returnToContent = true }
    }
    // Never leave the remote with nothing focused: if no screen claimed focus
    // shortly after the shell appeared, start on the selected tab.
    val latestBarFocus by rememberUpdatedState(barHasFocus)
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(600)
        if (!latestContentFocus && !latestBarFocus) runCatching { memory.shellTabFocus.requestFocus() }
    }

    var focusTabAfterSwitch by remember { mutableStateOf(false) }
    BackHandler(enabled = contentHasFocus || (barHasFocus && tab != ShellTab.HOME)) {
        if (contentHasFocus) {
            runCatching { memory.shellTabFocus.requestFocus() }
        } else {
            focusTabAfterSwitch = true
            onTab(ShellTab.HOME)
        }
    }
    // After Back switches to Home, focus follows to the Home tab.
    LaunchedEffect(tab, focusTabAfterSwitch) {
        if (!focusTabAfterSwitch) return@LaunchedEffect
        repeat(10) {
            if (runCatching { memory.shellTabFocus.requestFocus() }.getOrDefault(false)) {
                focusTabAfterSwitch = false
                return@LaunchedEffect
            }
            kotlinx.coroutines.delay(30)
        }
        focusTabAfterSwitch = false
    }

    // Something other than the bar changed the tab (the launch hook): the
    // focus in the bar goes with it, and not back by being on the old one.
    // Moving along the bar changed it because focus is already there, and by
    // now may be past it (Right held down): pulling it back would undo a press.
    val choices = remember { BarChoices() }
    LaunchedEffect(tab) {
        if (!choices.isOwn(tab) && latestBarFocus) runCatching { memory.shellTabFocus.requestFocus() }
    }
    fun choose(candidate: ShellTab) {
        if (candidate != tab) choices.chose(candidate)
        onTab(candidate)
    }

    // Home's billboard runs under the bar, which scrolls away with it.
    val overlapsBar = tab == ShellTab.HOME
    val barBackground = MaterialTheme.colorScheme.surface
    Box(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .zIndex(1f)
                .fillMaxWidth()
                .height(Dimens.TopBarHeight)
                // Read in the layer and draw phases only: scrolling Home must
                // not recompose the bar.
                .graphicsLayer {
                    translationY = if (overlapsBar && !barHasFocus) -homeBarShift(memory.homeList, size.height) else 0f
                }
                .drawBehind {
                    if (overlapsBar && barHasFocus && homeBarShift(memory.homeList, size.height) > 0f) {
                        drawRect(barBackground)
                    }
                }
                .padding(horizontal = Dimens.SafeHorizontal)
                .onFocusChanged { barHasFocus = it.hasFocus }
                // Home's list starts above the bar's lower edge, so nothing is
                // "below" the bar to the focus search, and Down would do nothing.
                .onKeyEvent {
                    it.key == Key.DirectionDown && it.type == KeyEventType.KeyDown && tab == ShellTab.HOME &&
                        memory.home.enterFromBar()
                }
                // However focus arrives in the bar (Up from content, or handed
                // over after a screen changed), it lands on the current tab, so
                // only moving along the bar switches tabs.
                .focusProperties { onEnter = { memory.shellTabFocus.requestFocus() } },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FinletWordmark()
            Spacer(Modifier.width(32.dp))
            val tabs = (if (showLiveTv) TopTabs + ShellTab.LIVE_TV else TopTabs) + ShellTab.SAVED
            val selectedIndex = tabs.indexOf(tab)
            TabRow(
                selectedTabIndex = selectedIndex.coerceAtLeast(0),
                // Entering the bar lands on the selected tab, not the first one.
                indicator = { positions, rowFocused ->
                    if (selectedIndex >= 0) {
                        positions.getOrNull(selectedIndex)?.let {
                            androidx.tv.material3.TabRowDefaults.PillIndicator(
                                currentTabPosition = it,
                                doesTabRowHaveFocus = rowFocused,
                            )
                        }
                    }
                },
            ) {
                tabs.forEach { candidate ->
                    Tab(
                        selected = tab == candidate,
                        onFocus = { if (tab != candidate) choose(candidate) },
                        onClick = { choose(candidate) },
                        modifier = if (tab == candidate) {
                            Modifier.focusRequester(memory.shellTabFocus)
                        } else {
                            Modifier
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (candidate == ShellTab.SEARCH) {
                                Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Text(candidate.label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            IconButton(
                onClick = { choose(ShellTab.SETTINGS) },
                // With Settings open, the gear is where focus returns to.
                modifier = Modifier
                    .then(if (tab == ShellTab.SETTINGS) Modifier.focusRequester(memory.shellTabFocus) else Modifier)
                    .semantics { contentDescription = "Settings" },
                colors = if (tab == ShellTab.SETTINGS) {
                    IconButtonDefaults.colors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                } else {
                    IconButtonDefaults.colors()
                },
            ) {
                Icon(Icons.Filled.Settings, contentDescription = null)
            }
            if (profileName != null) {
                Spacer(Modifier.width(12.dp))
                Surface(
                    onClick = onSwitchProfile,
                    shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(
                        shape = androidx.compose.foundation.shape.CircleShape,
                    ),
                    colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
                        containerColor = androidx.compose.ui.graphics.Color.Transparent,
                        focusedContainerColor = MaterialTheme.colorScheme.inverseSurface,
                    ),
                    modifier = Modifier.semantics { contentDescription = "Switch profile, $profileName" },
                ) {
                    ProfileAvatar(
                        name = profileName,
                        art = profileArt,
                        imageUrl = profileImageUrl,
                        size = 36.dp,
                        modifier = Modifier.padding(3.dp),
                    )
                }
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .padding(top = if (overlapsBar) 0.dp else Dimens.TopBarHeight)
                .onFocusChanged { contentHasFocus = it.hasFocus },
        ) {
            content(tab)
        }
    }
}

/**
 * Which tab changes the bar made itself. They arrive late when the remote is
 * held, so more than one can be on its way.
 */
internal class BarChoices {
    private val pending = mutableListOf<ShellTab>()

    fun chose(tab: ShellTab) {
        pending += tab
    }

    /** The change to [tab] was the bar's own. Those before it are over with. */
    fun isOwn(tab: ShellTab): Boolean {
        val at = pending.indexOf(tab)
        if (at < 0) {
            pending.clear()
            return false
        }
        repeat(at + 1) { pending.removeAt(0) }
        return true
    }
}

/** How far Home has scrolled its top bar off the screen. */
private fun homeBarShift(list: LazyListState, barHeight: Float): Float =
    if (list.firstVisibleItemIndex > 0) barHeight else list.firstVisibleItemScrollOffset.toFloat().coerceAtMost(barHeight)
