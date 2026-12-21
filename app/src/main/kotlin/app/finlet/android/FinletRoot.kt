package app.finlet.android

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import app.finlet.android.ui.AppShell
import app.finlet.android.ui.CurfewPanel
import app.finlet.android.ui.DetailScreen
import app.finlet.android.ui.DownloadStorage
import app.finlet.android.ui.HomeActions
import app.finlet.android.ui.HomeScreen
import app.finlet.android.ui.HomeState
import app.finlet.android.ui.MessageHost
import app.finlet.android.ui.ParentProof
import app.finlet.android.ui.ParentProofMode
import app.finlet.android.ui.PinSetupScreen
import app.finlet.android.ui.PlayerScreen
import app.finlet.android.ui.ProfilesScreen
import app.finlet.android.ui.ProvideCardSaves
import app.finlet.android.ui.ServerSetupScreen
import app.finlet.android.ui.SettingsGate
import app.finlet.android.ui.SettingsScreen
import app.finlet.android.ui.ShellTab
import app.finlet.android.ui.UiMemory
import app.finlet.android.ui.ViewingReportScreen
import app.finlet.android.ui.browse.BrowseTab
import app.finlet.android.ui.grid.DiscoveryScreen
import app.finlet.android.ui.grid.GridScreen
import app.finlet.android.ui.livetv.LiveTvPlayerScreen
import app.finlet.android.ui.livetv.LiveTvScreen
import app.finlet.android.ui.saved.SavedTab
import app.finlet.android.ui.search.SearchTab
import app.finlet.android.ui.store.VideoStoreScreen
import app.finlet.android.ui.store.VideoStoreSetting
import kotlinx.coroutines.launch

/**
 * Picks what fills the screen. The order is the FinletTV overlay order
 * ([rootLayer]): player, parent proof, curfew, PIN setup, server setup,
 * profile picker, then Grid/Detail/report over the tabbed shell.
 */
@Composable
fun FinletRoot(viewModel: AppViewModel, memory: UiMemory) {
    val scope = rememberCoroutineScope()
    val session = viewModel.session
    val rows by viewModel.rows.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val playing by viewModel.playing.collectAsStateWithLifecycle()
    val curfewBlocked by viewModel.curfewBlocked.collectAsStateWithLifecycle()
    val detail by viewModel.detail.collectAsStateWithLifecycle()
    val grid by viewModel.grid.collectAsStateWithLifecycle()
    val gridOverDetail by viewModel.gridOverDetail.collectAsStateWithLifecycle()
    val viewingReport by viewModel.viewingReport.collectAsStateWithLifecycle()
    val signingIn by viewModel.signInAttempt.working.collectAsStateWithLifecycle()
    val checkingConnection by viewModel.checkingConnection.collectAsStateWithLifecycle()
    val lockedProfiles by session.lockedProfileIds.collectAsStateWithLifecycle()
    val servers by session.servers.collectAsStateWithLifecycle()
    val activeServerId by session.activeServerId.collectAsStateWithLifecycle()
    val profile by session.profile.collectAsStateWithLifecycle()
    val users by session.users.collectAsStateWithLifecycle()
    val pendingAuthUser by session.pendingAuthUser.collectAsStateWithLifecycle()
    val pendingPinUser by session.pendingPinUser.collectAsStateWithLifecycle()
    val pendingKidGateUser by session.pendingKidGateUser.collectAsStateWithLifecycle()
    val showServerSetup by session.showServerSetup.collectAsStateWithLifecycle()
    val showProfilePicker by session.showProfilePicker.collectAsStateWithLifecycle()
    val showPinSetup by session.showPinSetup.collectAsStateWithLifecycle()
    val parentProofRequest by session.parentProofRequest.collectAsStateWithLifecycle()
    val quickConnectPhase by session.quickConnectPhase.collectAsStateWithLifecycle()
    val quickConnectAvailable by session.quickConnectAvailable.collectAsStateWithLifecycle()
    val expiredProfileId by session.expiredProfileId.collectAsStateWithLifecycle()
    val authError by session.authError.collectAsStateWithLifecycle()
    val connectError by session.connectError.collectAsStateWithLifecycle()
    val settingsUnlockEpoch by session.settingsUnlockEpoch.collectAsStateWithLifecycle()
    val lockKidsMode by session.lockKidsMode.collectAsStateWithLifecycle()
    val rememberGrownUps by session.rememberGrownUps.collectAsStateWithLifecycle()
    val connectionStates by session.connectionStates.collectAsStateWithLifecycle()
    val effectiveAddress by session.effectiveAddress.collectAsStateWithLifecycle()
    val views by viewModel.views.collectAsStateWithLifecycle()
    val storeOpen by viewModel.videoStore.open.collectAsStateWithLifecycle()
    val liveChannel by AppGraph.liveTv.playing.collectAsStateWithLifecycle()
    val liveTvAllowed = viewModel.liveTvAllowed(views, profile)
    // Touch epoch/lock so pickerUsers() and settingsAccessGranted recompose.
    @Suppress("UNUSED_VARIABLE")
    val pickerRecomposeKey = settingsUnlockEpoch to lockKidsMode

    // Relocked under the report (the TV was left, say): it closes with Settings.
    val reportAllowed = session.settingsAccessGranted
    LaunchedEffect(reportAllowed) { if (!reportAllowed) viewModel.closeViewingReport() }

    // A different profile or server starts every screen from the top.
    LaunchedEffect(profile?.id, activeServerId) { memory.reset() }

    // The store belongs to whoever is in it: it closes when the app asks who is there.
    LaunchedEffect(showProfilePicker, showServerSetup) {
        if (showProfilePicker || showServerSetup) viewModel.videoStore.reset()
    }

    // Live TV may never be the resting tab of a profile that isn't offered it.
    LaunchedEffect(liveTvAllowed) {
        if (!liveTvAllowed) viewModel.shellTab.value = liveTvSafeTab(viewModel.shellTab.value, allowed = false)
    }

    // A request for a person or studio page, from wherever one is linked.
    // Taken at once, so the same one can be asked for again.
    val discoveryTarget by DiscoveryNav.target.collectAsStateWithLifecycle()
    LaunchedEffect(discoveryTarget) {
        discoveryTarget?.let {
            DiscoveryNav.target.value = null
            viewModel.discovery.open(it)
        }
    }
    val discoveryPages by viewModel.discovery.stack.collectAsStateWithLifecycle()

    val hasServer = servers.any { it.id == activeServerId }
    val pinIsSet = activeServerId?.let(AppGraph.parentGate::pinIsSet) == true

    Surface(
        modifier = Modifier.fillMaxSize(),
        colors = SurfaceDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        shape = RectangleShape,
    ) { ProvideCardSaves(viewModel, offline = effectiveAddress == null) {
        val spec = playing
        val blocked = curfewBlocked
        val proof = parentProofRequest
        val currentGrid = grid
        val currentDetail = detail
        val report = viewingReport
        val live = liveChannel
        // Detail changes recompose this, so the depth is never stale.
        val discoveryPage = discoveryPages.lastOrNull()?.takeIf { it.depth == viewModel.detailDepth }
        val layer = rootLayer(
            playing = spec != null,
            proofPending = proof != null,
            showPinSetup = showPinSetup,
            showServerSetup = showServerSetup || !hasServer,
            showProfilePicker = showProfilePicker,
            profile = profile,
        )
        when {
            spec != null && layer == RootLayer.PLAYER -> PlayerScreen(spec = spec, viewModel = viewModel, onExit = viewModel::exitPlayer)
            proof != null && layer == RootLayer.PROOF -> ParentProof(
                mode = ParentProofMode.PinOrMath,
                reason = proof.reason,
                pinIsSet = pinIsSet,
                error = authError,
                onVerifyPin = { pin -> activeServerId?.let { AppGraph.parentGate.verifyPin(it, pin) } == true },
                onVerifyMath = { correct -> activeServerId?.let { AppGraph.parentGate.registerMathAttempt(it, correct) } == true },
                onProved = session::completeParentProof,
                onCancel = session::cancelParentProof,
            )
            layer == RootLayer.PIN_SETUP -> PinSetupScreen(onComplete = session::completePinSetup, onDecline = session::dismissPinSetup)
            // Signed-out / no-server before Detail/Grid so a mid-session 401
            // never leaves title art over the picker.
            layer == RootLayer.SERVER_SETUP -> ServerSetupScreen(
                activeServer = servers.firstOrNull { it.id == activeServerId },
                effectiveAddress = effectiveAddress,
                checkingConnection = checkingConnection,
                busy = busy,
                error = connectError,
                canDismiss = hasServer,
                onDiscover = { session.discoverServers() },
                onCheckConnection = viewModel::checkConnection,
                onConnect = viewModel::connectTo,
                onCancel = viewModel::cancelConnect,
                onDismiss = {
                    session.connectError.value = null
                    session.showServerSetup.value = false
                },
            )
            layer == RootLayer.PICKER -> ProfilesScreen(
                users = session.pickerUsers(),
                avatars = viewModel.avatars,
                activeServerName = servers.firstOrNull { it.id == activeServerId }?.name,
                offline = effectiveAddress == null,
                lockedProfileIds = lockedProfiles,
                working = signingIn,
                pendingAuthUser = pendingAuthUser,
                pendingPinUser = pendingPinUser,
                pendingKidGateUser = pendingKidGateUser,
                quickConnectAvailable = quickConnectAvailable,
                quickConnectPhase = quickConnectPhase,
                error = authError,
                onSelect = viewModel::selectProfile,
                onSubmitPassword = viewModel::submitPassword,
                onCancelPassword = viewModel::cancelPasswordSignIn,
                onSubmitPin = session::submitPin,
                onCancelPin = session::cancelPinGate,
                onForgotPin = session::forgotParentPin,
                onCancelKidGate = session::cancelKidGate,
                onKidGateProved = session::proveKidGateAndSelect,
                onManualSignIn = viewModel::signInManually,
                onCancelManualSignIn = viewModel::cancelManualSignIn,
                onRefresh = viewModel::refreshPicker,
                onSyncAvatars = viewModel::syncAvatars,
                onBeginQuickConnect = session::beginQuickConnect,
                onCancelQuickConnect = session::cancelQuickConnect,
                onChangeServer = session::requestChangeServer,
                pinIsSet = pinIsSet,
                onVerifyMath = { correct -> activeServerId?.let { AppGraph.parentGate.registerMathAttempt(it, correct) } == true },
                currentProfileId = profile?.id,
                startProfileId = profile?.id ?: expiredProfileId,
                onDismiss = if (profile != null) session::dismissProfilePicker else null,
            )
            gridOverDetail && currentGrid != null -> Grid(viewModel, memory, currentGrid)
            discoveryPage != null -> DiscoveryScreen(
                page = discoveryPage,
                memory = memory,
                offline = session.offline,
                cardActions = viewModel::cardActions,
                onCardAction = viewModel::performCardAction,
                onOpen = viewModel::openDetail,
                onBack = viewModel.discovery::close,
                onRetry = viewModel.discovery::retry,
            )
            currentDetail != null && currentDetail.item == null && !currentDetail.unavailable ->
                DetailPending(onBack = viewModel::closeDetail)
            currentDetail != null -> {
                val themeSongUrl by viewModel.themeSongUrl.collectAsStateWithLifecycle()
                DetailScreen(
                    data = currentDetail,
                    viewModel = viewModel,
                    memories = memory.detail,
                    themeSongUrl = themeSongUrl,
                    speakTitle = viewModel.readAloudActive(),
                )
            }
            // Only ever over an open Settings: it outlives the check that raised it.
            report != null && session.settingsAccessGranted -> ViewingReportScreen(report = report, onBack = viewModel::closeViewingReport)
            currentGrid != null -> Grid(viewModel, memory, currentGrid)
            // Under everything else: a profile switch, a deep link or a title
            // that takes the screen closes the channel and frees its tuner.
            live != null && liveTvAllowed -> {
                DisposableEffect(Unit) { onDispose { AppGraph.liveTv.playing.value = null } }
                LiveTvPlayerScreen(
                    channel = live,
                    isAllowed = { viewModel.liveTvAllowed() },
                    onClose = { AppGraph.liveTv.playing.value = null },
                )
            }
            // Over the shell and under Detail: a title opened in the store covers it.
            storeOpen -> VideoStoreScreen(viewModel)
            else -> Shell(viewModel, memory, scope, liveTvAllowed)
        }
        MessageHost(
            viewModel = viewModel,
            profileId = profile?.id,
            covered = spec != null || live != null || showProfilePicker || profile == null,
        )
        // Curfew is a dialog over whatever screen asked to play.
        if (blocked != null && layer == RootLayer.CONTENT) {
            CurfewPanel(
                item = blocked,
                onDismiss = viewModel::dismissCurfewPanel,
                onOverride = { session.requestParentProof("let them watch for one more hour") { viewModel.grantCurfewExemption() } },
            )
        }
    } }
}

@Composable
private fun Grid(viewModel: AppViewModel, memory: UiMemory, state: GridState) {
    GridScreen(
        state = state,
        memory = memory,
        offline = viewModel.session.offline,
        cardActions = viewModel::cardActions,
        onCardAction = viewModel::performCardAction,
        onOpen = viewModel::openDetail,
        onBack = viewModel::closeGrid,
        onRetry = viewModel::retryGrid,
        onArrangementChange = viewModel::setGridArrangement,
        onFocusRestored = viewModel::clearGridFocusRestore,
    )
}

@Composable
private fun Shell(viewModel: AppViewModel, memory: UiMemory, scope: kotlinx.coroutines.CoroutineScope, liveTvAllowed: Boolean) {
    val session = viewModel.session
    val selectedTab by viewModel.shellTab.collectAsStateWithLifecycle()
    val tab = liveTvSafeTab(selectedTab, liveTvAllowed)
    val profile by session.profile.collectAsStateWithLifecycle()
    val avatarChars by viewModel.avatars.avatarCharacters.collectAsStateWithLifecycle()
    val avatarIconIds by viewModel.avatars.avatarIconIds.collectAsStateWithLifecycle()
    val effectiveAddress by session.effectiveAddress.collectAsStateWithLifecycle()
    val currentProfile = profile
    val profileArt = androidx.compose.runtime.remember(currentProfile?.id, avatarChars, avatarIconIds) {
        viewModel.avatars.artFor(currentProfile?.id, characters = avatarChars, iconIds = avatarIconIds)
    }

    AppShell(
        tab = tab,
        onTab = {
            if (SettingsGate.shouldRelock(arrivingAt = it, unlocked = session.settingsUnlocked)) session.lockSettings()
            viewModel.shellTab.value = it
        },
        memory = memory,
        profileName = currentProfile?.name,
        profileArt = profileArt,
        profileImageUrl = currentProfile?.primaryImageTag?.let { AppGraph.client.userImageUrl(currentProfile.id, it, 96) },
        onSwitchProfile = session::switchProfile,
        showLiveTv = liveTvAllowed,
    ) { current ->
        when (current) {
            ShellTab.HOME -> {
                val rows by viewModel.rows.collectAsStateWithLifecycle()
                val resume by viewModel.resumeStates.collectAsStateWithLifecycle()
                val answered by viewModel.homeStatus.answered.collectAsStateWithLifecycle()
                val checking by viewModel.homeStatus.checking.collectAsStateWithLifecycle()
                val collections by viewModel.homeStatus.collections.collectAsStateWithLifecycle()
                val grownUp = currentProfile?.isGrownUp == true
                val offline = effectiveAddress == null
                val storeEnabled by viewModel.videoStore.enabled.collectAsStateWithLifecycle()
                // After the shelves, never ahead of them.
                LaunchedEffect(currentProfile?.id, grownUp, offline, answered, rows.isNotEmpty()) {
                    if (rows.isNotEmpty()) viewModel.loadHomeCollections()
                }
                // The tab bar takes the focus a vanishing button drops.
                fun openTab(target: ShellTab) {
                    viewModel.shellTab.value = target
                    scope.launch {
                        repeat(10) {
                            kotlinx.coroutines.delay(30)
                            if (runCatching { memory.shellTabFocus.requestFocus() }.getOrDefault(false)) return@launch
                        }
                    }
                }
                val actions = androidx.compose.runtime.remember(viewModel) {
                    HomeActions(
                        visible = viewModel::visibleItems,
                        isShowBlocked = viewModel::isShowBlocked,
                        play = { viewModel.play(it) },
                        playFromBeginning = { viewModel.playFromBeginning(it) },
                        open = viewModel::openDetail,
                        openShow = { viewModel.openShow(it) },
                        setWatched = { item, watched -> viewModel.setPlayed(watched, item) },
                        // Outlives Home: leaving the screen mustn't cancel the write.
                        removeFromContinueWatching = { item ->
                            viewModel.viewModelScope.launch { viewModel.removeFromContinueWatching(item) }
                        },
                        surpriseMe = { viewModel.surpriseMe() },
                        retry = { viewModel.retryHome() },
                        changeServer = { viewModel.changeServerFromHome() },
                        browse = { openTab(ShellTab.BROWSE) },
                        watchSaved = {
                            memory.saved.focusOnOpen = true
                            viewModel.shellTab.value = ShellTab.SAVED
                        },
                        search = { openTab(ShellTab.SEARCH) },
                        openVideoStore = viewModel.videoStore::enter,
                    )
                }
                HomeScreen(
                    state = HomeState(
                        rows = rows,
                        collections = collections,
                        resume = resume,
                        answered = answered,
                        checking = checking,
                        offline = offline,
                        server = session.activeServer,
                        profileId = currentProfile?.id,
                        grownUp = grownUp,
                        videoStore = storeEnabled && viewModel.videoStore.mayEnter(offline),
                    ),
                    actions = actions,
                    memory = memory,
                )
            }
            ShellTab.BROWSE -> BrowseTab(viewModel, memory, offline = effectiveAddress == null)
            ShellTab.LIVE_TV -> {
                val activeServerId by session.activeServerId.collectAsStateWithLifecycle()
                LiveTvScreen(
                    allowed = liveTvAllowed,
                    sessionKey = "$activeServerId|${currentProfile?.id}",
                    memory = memory.liveTv,
                    consumeReturn = memory::consumeReturnToContent,
                    onTune = { if (viewModel.liveTvAllowed()) AppGraph.liveTv.playing.value = it },
                )
            }
            ShellTab.SAVED -> SavedTab(
                viewModel = viewModel,
                memory = memory,
                offline = effectiveAddress == null,
                onFindSomething = {
                    viewModel.shellTab.value = ShellTab.HOME
                    // The button that had the focus is gone with its tab.
                    scope.launch {
                        repeat(10) {
                            kotlinx.coroutines.delay(30)
                            if (runCatching { memory.shellTabFocus.requestFocus() }.getOrDefault(false)) return@launch
                        }
                    }
                },
            )
            ShellTab.SEARCH -> SearchTab(viewModel, memory, offline = effectiveAddress == null)
            ShellTab.SETTINGS -> SettingsTab(viewModel, scope, memory, parkFocus = { runCatching { memory.shellTabFocus.requestFocus() } })
        }
    }
}

@Composable
private fun SettingsTab(viewModel: AppViewModel, scope: kotlinx.coroutines.CoroutineScope, memory: UiMemory, parkFocus: () -> Unit) {
    val session = viewModel.session
    val users by session.users.collectAsStateWithLifecycle()
    val profile by session.profile.collectAsStateWithLifecycle()
    val pickerFor by viewModel.avatarPickerFor.collectAsStateWithLifecycle()
    val checkingConnection by viewModel.checkingConnection.collectAsStateWithLifecycle()
    val kidRatings by viewModel.kidRatings.collectAsStateWithLifecycle()
    val kidCurfews by viewModel.kidCurfews.collectAsStateWithLifecycle()
    val streamQuality by viewModel.streamQuality.collectAsStateWithLifecycle()
    val autoSkipIntros by viewModel.autoSkipIntros.collectAsStateWithLifecycle()
    val autoNextGlobal by viewModel.autoNextGlobal.collectAsStateWithLifecycle()
    val profileAutoplay by viewModel.profileAutoplayNext.collectAsStateWithLifecycle()
    val playbackRate by viewModel.playbackRate.collectAsStateWithLifecycle()
    val captionSize by viewModel.captionSize.collectAsStateWithLifecycle()
    val trackPrefs by viewModel.trackPreferences.collectAsStateWithLifecycle()
    val readAloud by viewModel.readAloud.collectAsStateWithLifecycle()
    val downloadQuality by viewModel.downloads.quality.collectAsStateWithLifecycle()
    val themeMusic by viewModel.themeMusic.collectAsStateWithLifecycle()
    val storeEnabled by viewModel.videoStore.enabled.collectAsStateWithLifecycle()
    val lockedProfiles by session.lockedProfileIds.collectAsStateWithLifecycle()
    val lockKidsMode by session.lockKidsMode.collectAsStateWithLifecycle()
    val rememberGrownUps by session.rememberGrownUps.collectAsStateWithLifecycle()
    val connectionStates by session.connectionStates.collectAsStateWithLifecycle()
    val effectiveAddress by session.effectiveAddress.collectAsStateWithLifecycle()
    val activeServerId by session.activeServerId.collectAsStateWithLifecycle()
    val settingsUnlockEpoch by session.settingsUnlockEpoch.collectAsStateWithLifecycle()
    @Suppress("UNUSED_VARIABLE")
    val recompose = settingsUnlockEpoch

    SettingsScreen(
        users = users,
        kidRatings = kidRatings,
        kidCurfews = kidCurfews,
        streamQuality = streamQuality,
        onSetStreamQuality = viewModel::setStreamQuality,
        autoSkipIntros = autoSkipIntros,
        onSetAutoSkipIntros = viewModel::setAutoSkipIntros,
        autoNextGlobal = autoNextGlobal,
        onSetAutoNextGlobal = viewModel::setAutoNextGlobal,
        autoplayNextChoice = app.finlet.core.prefs.AutoplayNextChoice.fromOverride(profileAutoplay),
        onSetAutoplayNextChoice = viewModel::setAutoplayNextChoice,
        playbackRate = playbackRate,
        onSetPlaybackRate = { viewModel.setPlaybackRate(it) },
        captionSize = captionSize,
        onSetCaptionSize = viewModel::setCaptionSize,
        trackPreferences = trackPrefs,
        onSetSubtitleLanguage = viewModel::setSubtitleLanguageDefault,
        onSetAudioLanguage = viewModel::setAudioLanguageDefault,
        downloadQuality = downloadQuality,
        onSetDownloadQuality = viewModel.downloads::setQuality,
        downloadStorage = { DownloadStorage(viewModel.downloads.measureStorage(), viewModel.savedShelf.room()) },
        onClearDownloads = { viewModel.downloads.clearAll() },
        onSendPlaybackLog = { viewModel.uploadPlaybackLog(fromSettings = true) },
        lockedProfiles = lockedProfiles,
        onSetProfileLocked = session::setProfileLocked,
        currentProfile = profile,
        avatars = viewModel.avatars,
        pictureOf = viewModel.avatarTarget(pickerFor),
        onOpenPicture = viewModel::openAvatarPicker,
        onPickPicture = viewModel::pickAvatar,
        onClosePicture = viewModel::closeAvatarPicker,
        pinIsSet = activeServerId?.let(AppGraph.parentGate::pinIsSet) == true,
        verifyMathAnswer = { correct -> session.unlockSettings(correct) },
        settingsAccessGranted = session.settingsAccessGranted,
        onSettingsUnlocked = session::openSettingsGate,
        onKeepGateAlive = session::keepGateAlive,
        onSetKidRating = viewModel::setKidRating,
        onSetKidCurfew = viewModel::setKidCurfew,
        lockKidsMode = lockKidsMode,
        onSetLockKidsMode = session::setLockKidsMode,
        rememberGrownUps = rememberGrownUps,
        onSetRememberGrownUps = session::setRememberGrownUps,
        readAloud = readAloud,
        onSetReadAloud = viewModel::setReadAloud,
        themeMusic = themeMusic,
        onSetThemeMusic = viewModel::setThemeMusic,
        activeServer = session.activeServer,
        effectiveAddress = effectiveAddress,
        offline = effectiveAddress == null,
        checkingConnection = checkingConnection,
        onCheckConnection = viewModel::checkConnection,
        connectionStates = connectionStates,
        onChangeServer = session::beginAddServer,
        onSelectConnection = { id -> scope.launch { session.selectConnection(id) } },
        onRemoveConnection = { id -> scope.launch { session.removeConnection(id) } },
        onRequestParentProof = session::requestParentProof,
        onBeginPinSetup = session::beginPinSetup,
        onOpenViewingReport = viewModel::openViewingReport,
        onSwitchProfile = session::switchProfile,
        onSignOut = session::signOut,
        parkFocus = parkFocus,
        memory = memory,
        videoStore = VideoStoreSetting(storeEnabled, AppGraph.videoStoreAvailability, viewModel.videoStore::setEnabled),
    )
}
