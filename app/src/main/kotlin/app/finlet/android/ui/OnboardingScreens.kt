package app.finlet.android.ui

import android.content.Context
import android.net.ConnectivityManager
import androidx.activity.compose.BackHandler
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import app.finlet.android.AppGraph
import app.finlet.android.session.QuickConnectPhase
import app.finlet.android.ui.avatar.AvatarRepository
import app.finlet.core.avatar.AvatarArt
import app.finlet.core.connection.ConnectionStatus
import app.finlet.core.connection.DiscoveredServer
import app.finlet.core.connection.ServerAddress
import app.finlet.core.connection.ServerRecord
import app.finlet.core.connection.ServerDiscoveryState
import app.finlet.core.connection.UnreachableCopy
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.parental.MathProblem
import app.finlet.core.parental.MathProblemGenerator

private fun FocusRequester.tryFocus() = runCatching { requestFocus() }

// —— Server setup ——

@Composable
fun ServerSetupScreen(
    activeServer: ServerRecord?,
    effectiveAddress: ServerAddress?,
    checkingConnection: Boolean,
    busy: Boolean,
    error: String?,
    /** There is a server to go back to. */
    canDismiss: Boolean,
    onDiscover: suspend () -> List<DiscoveredServer>,
    onCheckConnection: () -> Unit,
    onConnect: (String) -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var manual by rememberSaveable { mutableStateOf("") }
    var connectingTarget by remember { mutableStateOf<String?>(null) }
    var discoveryState by remember { mutableStateOf(ServerDiscoveryState()) }
    // Someone is driving: what the network answers must not move their focus.
    var touched by remember { mutableStateOf(false) }

    val firstFocus = remember { FocusRequester() }
    val stopFocus = remember { FocusRequester() }

    val dismissable = canDismiss && !busy
    val connectionStatus = ConnectionStatus.resolve(
        hasServer = activeServer != null,
        networkAvailable = remember(checkingConnection, effectiveAddress) { hasNetwork(context) },
        hasReachableAddress = effectiveAddress != null,
        checking = checkingConnection,
    )
    val found = discoveryState.found

    LaunchedEffect(discoveryState.generation) {
        val (started, gen) = discoveryState.begin()
        discoveryState = started
        val servers = onDiscover()
        discoveryState = discoveryState.finish(gen, servers, isCancelled = false)
    }
    LaunchedEffect(busy) {
        if (busy) {
            stopFocus.tryFocus()
        } else {
            connectingTarget = null
            firstFocus.tryFocus()
        }
    }
    LaunchedEffect(found.isNotEmpty()) {
        if (!busy && !touched) firstFocus.tryFocus()
    }

    BackHandler(enabled = dismissable, onBack = onDismiss)

    // Once pressed the button stays, or it would take the focus with it.
    var asked by remember { mutableStateOf(false) }
    val showRetry = connectionStatus.canRetry || asked
    val retryGetsFirstFocus = activeServer != null && showRetry
    val discoveredGetsFirstFocus = !retryGetsFirstFocus && found.isNotEmpty()
    val manualGetsFirstFocus = !retryGetsFirstFocus && !discoveredGetsFirstFocus

    SplitPane(
        title = if (activeServer != null) "Find your server" else "Connect to your server",
        subtitle = "Finlet plays from your Jellyfin server. Pick one we found on your network, or type its address.",
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onPreviewKeyEvent { touched = true; false }
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (busy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 3.dp,
                    )
                    Text(
                        text = "Connecting to ${connectingTarget ?: "server"}…",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                OutlinedButton(
                    onClick = {
                        connectingTarget = null
                        onCancel()
                    },
                    modifier = Modifier.focusRequester(stopFocus),
                ) {
                    Text(UnreachableCopy.STOP_TRYING)
                }
            } else {
                // On top: a failed try lands the focus, and the scroll, up here.
                if (error != null) {
                    Text(
                        error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (activeServer != null) {
                    val addressText = UnreachableCopy.addressText(activeServer)
                    val dotColor = when (connectionStatus) {
                        ConnectionStatus.ONLINE -> Color(0xFF4CAF50)
                        ConnectionStatus.CHECKING -> MaterialTheme.colorScheme.onSurfaceVariant
                        ConnectionStatus.NO_NETWORK, ConnectionStatus.SERVER_UNREACHABLE ->
                            MaterialTheme.colorScheme.error
                    }
                    Text(
                        if (connectionStatus.isOffline) "Your server" else "Connected now",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        colors = SurfaceDefaults.colors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(dotColor),
                                )
                                Text(activeServer.name, style = MaterialTheme.typography.titleMedium)
                            }
                            Text(
                                text = connectionStatus.title(activeServer.name),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (connectionStatus.isOffline) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            if (activeServer.addresses.size > 1) {
                                activeServer.addresses.forEach { addr ->
                                    val inUse = effectiveAddress?.id == addr.id
                                    val host = UnreachableCopy.hostLabel(addr.url)
                                    Text(
                                        text = if (inUse) "${addr.label} · $host · In use" else "${addr.label} · $host",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else if (addressText != null) {
                                Text(
                                    text = addressText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (connectionStatus.isOffline && connectionStatus != ConnectionStatus.CHECKING) {
                                Text(
                                    text = UnreachableCopy.hint(addressText),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (showRetry) {
                                OutlinedButton(
                                    onClick = {
                                        asked = true
                                        onCheckConnection()
                                    },
                                    modifier = if (retryGetsFirstFocus) Modifier.focusRequester(firstFocus) else Modifier,
                                ) {
                                    Text(if (checkingConnection) UnreachableCopy.CHECKING else UnreachableCopy.CHECK_AGAIN)
                                }
                            }
                        }
                    }
                    Text(
                        text = UnreachableCopy.CONNECTED_NOW_FOOTER,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = if (activeServer != null) 4.dp else 0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "On this network",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = { if (!discoveryState.scanning) discoveryState = discoveryState.refresh() },
                    ) {
                        Text(UnreachableCopy.LOOK_AGAIN)
                    }
                }

                when {
                    discoveryState.scanning && found.isEmpty() -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                            Text(
                                UnreachableCopy.LOOKING_FOR_SERVER,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    found.isEmpty() -> {
                        Text(
                            UnreachableCopy.NOTHING_FOUND,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> {
                        found.forEachIndexed { index, server ->
                            val isCurrent = UnreachableCopy.isCurrentServer(server, activeServer)
                            ActionListItem(
                                onClick = {
                                    connectingTarget = server.name
                                    onConnect(server.url.toString())
                                },
                                headlineContent = { Text(server.name) },
                                supportingContent = { Text(UnreachableCopy.hostLabel(server.url)) },
                                leadingContent = { Icon(FinletIcons.Dns, contentDescription = null) },
                                trailingContent = if (isCurrent) {
                                    {
                                        Text(
                                            "Current",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                } else {
                                    null
                                },
                                modifier = if (discoveredGetsFirstFocus && index == 0) {
                                    Modifier.focusRequester(firstFocus)
                                } else {
                                    Modifier
                                },
                            )
                        }
                    }
                }

                Text(
                    "Enter an address",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                TvTextField(
                    value = manual,
                    onValueChange = { manual = it },
                    label = "Server address",
                    placeholder = "192.168.1.20:8096",
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                    onImeAction = {
                        if (manual.isNotBlank()) {
                            connectingTarget = UnreachableCopy.targetHost(manual)
                            onConnect(manual)
                        }
                    },
                    enabled = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (manualGetsFirstFocus) Modifier.focusRequester(firstFocus) else Modifier),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = {
                            connectingTarget = UnreachableCopy.targetHost(manual)
                            onConnect(manual)
                        },
                        enabled = manual.isNotBlank(),
                    ) {
                        Text("Connect")
                    }
                    if (dismissable) {
                        OutlinedButton(
                            onClick = onDismiss,
                        ) {
                            Text("Cancel")
                        }
                    }
                }
            }
        }
    }
}

private fun hasNetwork(context: Context): Boolean =
    context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

// —— Profile picker and sign-in ——

@Composable
fun ProfilesScreen(
    users: List<JellyfinUser>,
    avatars: AvatarRepository,
    activeServerName: String?,
    offline: Boolean,
    lockedProfileIds: Set<String>,
    /** A typed sign-in is on its way. */
    working: Boolean,
    pendingAuthUser: JellyfinUser?,
    pendingPinUser: JellyfinUser?,
    pendingKidGateUser: JellyfinUser?,
    quickConnectAvailable: Boolean?,
    quickConnectPhase: QuickConnectPhase,
    error: String?,
    onSelect: (JellyfinUser) -> Unit,
    onSubmitPassword: (String) -> Unit,
    onCancelPassword: () -> Unit,
    onSubmitPin: (String) -> Boolean,
    onCancelPin: () -> Unit,
    onForgotPin: () -> Unit,
    onCancelKidGate: () -> Unit,
    onKidGateProved: (JellyfinUser) -> Unit,
    onManualSignIn: (String, String) -> Unit,
    onCancelManualSignIn: () -> Unit,
    /** The picker came up, or the server answers again. */
    onRefresh: () -> Unit,
    onSyncAvatars: () -> Unit,
    onBeginQuickConnect: () -> Unit,
    onCancelQuickConnect: () -> Unit,
    onChangeServer: () -> Unit,
    pinIsSet: Boolean,
    onVerifyMath: (correct: Boolean) -> Boolean,
    currentProfileId: String? = null,
    /** Where the picker starts: the current profile, or the one just signed out. */
    startProfileId: String? = currentProfileId,
    onDismiss: (() -> Unit)? = null,
) {
    val avatarChars by avatars.avatarCharacters.collectAsStateWithLifecycle()
    val avatarIconIds by avatars.avatarIconIds.collectAsStateWithLifecycle()

    var showManual by rememberSaveable { mutableStateOf(false) }
    var showQuickConnect by rememberSaveable { mutableStateOf(false) }
    var returnPickerKey by rememberSaveable { mutableStateOf<String?>(null) }
    var manualFocusQuickConnect by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(offline) { onRefresh() }
    LaunchedEffect(offline, users.size) { onSyncAvatars() }
    val avatarArtFor: (String) -> AvatarArt? = remember(avatars, avatarChars, avatarIconIds) {
        { uid -> avatars.artFor(uid, characters = avatarChars, iconIds = avatarIconIds) }
    }
    val overlayError = ProfilePickerLogic.displayedAuthError(storeError = error, offline = offline, overlayUp = false)

    when {
        pendingPinUser != null -> PinEntry(
            title = "Parent PIN",
            subtitle = "Enter the parent PIN for ${pendingPinUser.name}",
            error = overlayError,
            onSubmit = onSubmitPin,
            onCancel = {
                returnPickerKey = PickerFocusTarget.Profile(pendingPinUser.id).toSavedKey()
                onCancelPin()
            },
            extraAction = "Forgot PIN?" to onForgotPin,
        )
        pendingKidGateUser != null -> ParentProof(
            mode = ParentProofMode.MathOnly,
            reason = "watch as ${pendingKidGateUser.name}",
            pinIsSet = pinIsSet,
            error = overlayError,
            onVerifyPin = { false },
            onVerifyMath = onVerifyMath,
            onProved = { onKidGateProved(pendingKidGateUser) },
            onCancel = {
                returnPickerKey = PickerFocusTarget.Profile(pendingKidGateUser.id).toSavedKey()
                onCancelKidGate()
            },
        )
        showQuickConnect -> QuickConnectPanel(
            phase = quickConnectPhase,
            onBegin = onBeginQuickConnect,
            onCancel = {
                onCancelQuickConnect()
                showQuickConnect = false
            },
        )
        pendingAuthUser != null -> PasswordSignIn(
            user = pendingAuthUser,
            avatarArt = avatarArtFor(pendingAuthUser.id),
            offline = offline,
            working = working,
            error = overlayError,
            onSubmit = onSubmitPassword,
            onCancel = {
                returnPickerKey = PickerFocusTarget.Profile(pendingAuthUser.id).toSavedKey()
                onCancelPassword()
            },
        )
        showManual -> ManualSignIn(
            error = overlayError,
            offline = offline,
            working = working,
            quickConnectAvailable = quickConnectAvailable == true,
            initialFocusQuickConnect = manualFocusQuickConnect && quickConnectAvailable == true,
            onSubmit = onManualSignIn,
            onQuickConnect = {
                manualFocusQuickConnect = true
                showQuickConnect = true
            },
            onChangeServer = onChangeServer,
            onBack = {
                onCancelManualSignIn()
                manualFocusQuickConnect = false
                showManual = false
            },
        )
        else -> WhoIsWatching(
            users = users,
            avatarArtFor = avatarArtFor,
            currentProfileId = currentProfileId,
            lockedProfileIds = lockedProfileIds,
            offline = offline,
            activeServerName = activeServerName,
            // Chosen once per visit: a refreshed user list must not pull focus
            // back from someone already moving along the row. Only a list that
            // was empty chooses again: its sign-in button goes as it fills.
            initialTarget = remember(users.isEmpty()) {
                PickerFocusTarget.resolve(
                    saved = PickerFocusTarget.fromSavedKey(returnPickerKey),
                    userIds = users.map { it.id },
                    currentProfileId = startProfileId,
                    quickConnectAvailable = quickConnectAvailable == true,
                )
            },
            onDismiss = onDismiss,
            error = overlayError,
            quickConnectAvailable = quickConnectAvailable == true,
            onSelect = { user ->
                returnPickerKey = PickerFocusTarget.Profile(user.id).toSavedKey()
                onSelect(user)
            },
            onAddAccount = {
                onCancelManualSignIn()
                returnPickerKey = PickerFocusTarget.AddAccount.toSavedKey()
                manualFocusQuickConnect = false
                showManual = true
            },
            onQuickConnect = {
                returnPickerKey = PickerFocusTarget.QuickConnect.toSavedKey()
                showQuickConnect = true
            },
            onChangeServer = onChangeServer,
        )
    }
}

@Composable
private fun WhoIsWatching(
    users: List<JellyfinUser>,
    avatarArtFor: (String) -> AvatarArt?,
    currentProfileId: String?,
    lockedProfileIds: Set<String>,
    offline: Boolean,
    activeServerName: String?,
    initialTarget: PickerFocusTarget,
    onDismiss: (() -> Unit)?,
    error: String?,
    quickConnectAvailable: Boolean,
    onSelect: (JellyfinUser) -> Unit,
    onAddAccount: () -> Unit,
    onQuickConnect: () -> Unit,
    onChangeServer: () -> Unit,
) {
    // Back while someone is still signed in goes back to watching as them.
    if (onDismiss != null) BackHandler(onBack = onDismiss)
    val targetFocus = remember { FocusRequester() }
    val rowState = rememberLazyListState()
    val targetRowIndex = when (initialTarget) {
        is PickerFocusTarget.Profile -> users.indexOfFirst { it.id == initialTarget.userId }.takeIf { it >= 0 }
        PickerFocusTarget.AddAccount -> users.size
        PickerFocusTarget.QuickConnect -> null
    }
    LaunchedEffect(initialTarget, users.isEmpty()) {
        repeat(10) { attempt ->
            if (runCatching { targetFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            if (attempt == 1 && targetRowIndex != null && users.isNotEmpty()) rowState.scrollToItem(targetRowIndex)
            kotlinx.coroutines.delay(30)
        }
    }
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = Dimens.SafeHorizontal, vertical = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterVertically),
        ) {
            FinletWordmark()
            Text("Who's watching?", style = MaterialTheme.typography.displaySmall)
            if (users.isEmpty()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(vertical = 12.dp),
                ) {
                    Text(
                        ProfilePickerLogic.emptyUsersTitle(offline),
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        ProfilePickerLogic.emptyUsersHint(offline),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyRow(
                    state = rowState,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterHorizontally),
                ) {
                    itemsIndexed(users, key = { _, u -> u.id }) { _, user ->
                        val isActive = user.id == currentProfileId
                        val locked = ProfilePickerLogic.isLockedBadgeShown(user, lockedProfileIds, currentProfileId)
                        ProfileTile(
                            user = user,
                            art = avatarArtFor(user.id),
                            isActive = isActive,
                            locked = locked,
                            onClick = { onSelect(user) },
                            modifier = if (initialTarget == PickerFocusTarget.Profile(user.id)) {
                                Modifier.focusRequester(targetFocus)
                            } else {
                                Modifier
                            },
                        )
                    }
                    item("add") {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Surface(
                                onClick = onAddAccount,
                                shape = ClickableSurfaceDefaults.shape(CircleShape),
                                border = ClickableSurfaceDefaults.border(
                                    border = Border(androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.borderVariant)),
                                ),
                                modifier = Modifier
                                    .size(112.dp)
                                    .then(
                                        if (initialTarget == PickerFocusTarget.AddAccount) {
                                            Modifier.focusRequester(targetFocus)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .semantics { contentDescription = "Sign in with another account" },
                            ) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(40.dp))
                                }
                            }
                            Text(
                                "Add account",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (users.isEmpty()) {
                    Button(
                        onClick = onAddAccount,
                        modifier = if (initialTarget == PickerFocusTarget.AddAccount || initialTarget is PickerFocusTarget.Profile) {
                            Modifier.focusRequester(targetFocus)
                        } else {
                            Modifier
                        },
                    ) { Text("Sign in with username") }
                }
                if (quickConnectAvailable) {
                    OutlinedButton(
                        onClick = onQuickConnect,
                        modifier = if (initialTarget == PickerFocusTarget.QuickConnect) {
                            Modifier.focusRequester(targetFocus)
                        } else {
                            Modifier
                        },
                    ) { Text("Quick Connect") }
                }
                OutlinedButton(onClick = onChangeServer) { Text("Change server") }
            }
            if (error != null) {
                Text(error, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            }
        }

        // Bottom server status badge (green when reachable, red when offline).
        val badgeText = activeServerName ?: "No server"
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 28.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = "$badgeText, ${if (offline) "offline" else "connected"}"
                },
        ) {
            Box(
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (offline) MaterialTheme.colorScheme.error else Color(0xFF4CAF50)),
            )
            Text(
                badgeText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ProfileTile(
    user: JellyfinUser,
    art: AvatarArt?,
    isActive: Boolean,
    locked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = ProfilePickerLogic.tileAccessibilityLabel(user.name, locked = locked, isActive = isActive)
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            onClick = onClick,
            shape = ClickableSurfaceDefaults.shape(CircleShape),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
            border = ClickableSurfaceDefaults.border(
                focusedBorder = Border(androidx.compose.foundation.BorderStroke(3.dp, MaterialTheme.colorScheme.border)),
            ),
            modifier = modifier
                .size(112.dp)
                .semantics { contentDescription = label },
        ) {
            ProfileAvatar(
                name = user.name,
                art = art,
                imageUrl = user.primaryImageTag?.let { AppGraph.client.userImageUrl(user.id, it, 240) },
                size = 112.dp,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.clearAndSetSemantics {},
        ) {
            Text(
                user.name,
                style = MaterialTheme.typography.titleSmall,
                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            if (locked) {
                Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private const val OFFLINE_PASSWORD_HINT =
    "You're offline, so the password can't be checked right now. A parent PIN (set up in Settings) works without the internet."

@Composable
private fun PasswordSignIn(
    user: JellyfinUser,
    avatarArt: AvatarArt?,
    offline: Boolean,
    working: Boolean,
    error: String?,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    BackHandler(onBack = onCancel)
    // Not saveable: a password has no place in the saved instance state.
    var password by remember(user.id) { mutableStateOf("") }
    val field = remember { FocusRequester() }
    val signIn = remember { FocusRequester() }
    LaunchedEffect(Unit) { field.tryFocus() }
    // Still here when the attempt is over: it was refused, so start over.
    var submitted by remember(user.id) { mutableStateOf(false) }
    LaunchedEffect(working) {
        if (working) submitted = true
        else if (submitted) { submitted = false; password = "" }
    }
    SplitPane(
        title = "Hi, ${user.name}",
        subtitle = "First time on this TV — type your password once.",
    ) {
        ProfileAvatar(
            name = user.name,
            art = avatarArt,
            imageUrl = user.primaryImageTag?.let { AppGraph.client.userImageUrl(user.id, it, 160) },
            size = 72.dp,
        )
        TvTextField(
            value = password,
            onValueChange = { password = it },
            label = "Password",
            password = true,
            imeAction = ImeAction.Go,
            onImeAction = { onSubmit(password) },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(field)
                .focusProperties { down = signIn },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = { onSubmit(password) },
                modifier = Modifier.focusRequester(signIn),
            ) { Text(if (working) "Signing in…" else "Sign in") }
            OutlinedButton(onClick = onCancel) { Text("Back") }
        }
        if (offline) {
            Text(
                OFFLINE_PASSWORD_HINT,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun ManualSignIn(
    error: String?,
    offline: Boolean,
    working: Boolean,
    quickConnectAvailable: Boolean,
    initialFocusQuickConnect: Boolean = false,
    onSubmit: (String, String) -> Unit,
    onQuickConnect: () -> Unit,
    onChangeServer: () -> Unit,
    onBack: (() -> Unit)?,
) {
    if (onBack != null) BackHandler(onBack = onBack)
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val userField = remember { FocusRequester() }
    val passwordField = remember { FocusRequester() }
    val signIn = remember { FocusRequester() }
    val quickConnect = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        val target = if (initialFocusQuickConnect && quickConnectAvailable) quickConnect else userField
        target.tryFocus()
    }
    SplitPane(title = "Sign in", subtitle = "Use your Jellyfin username and password.") {
        TvTextField(
            value = username,
            onValueChange = { username = it },
            label = "Username",
            imeAction = ImeAction.Next,
            onImeAction = { passwordField.tryFocus() },
            modifier = Modifier.fillMaxWidth().focusRequester(userField),
        )
        TvTextField(
            value = password,
            onValueChange = { password = it },
            label = "Password (leave empty if there isn't one)",
            password = true,
            imeAction = ImeAction.Go,
            onImeAction = { if (username.isNotBlank()) onSubmit(username, password) },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(passwordField)
                .focusProperties { down = signIn },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = { onSubmit(username, password) },
                enabled = username.isNotBlank(),
                modifier = Modifier.focusRequester(signIn),
            ) { Text(if (working) "Signing in…" else "Sign in") }
            if (quickConnectAvailable) {
                OutlinedButton(
                    onClick = onQuickConnect,
                    modifier = Modifier.focusRequester(quickConnect),
                ) { Text("Quick Connect") }
            }
            if (onBack != null) OutlinedButton(onClick = onBack) { Text("Back") }
            else OutlinedButton(onClick = onChangeServer) { Text("Change server") }
        }
        if (offline) {
            Text(
                OFFLINE_PASSWORD_HINT,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun QuickConnectPanel(phase: QuickConnectPhase, onBegin: () -> Unit, onCancel: () -> Unit) {
    BackHandler(onBack = onCancel)
    val cancel = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        onBegin()
        cancel.tryFocus()
    }
    SplitPane(
        title = "Quick Connect",
        subtitle = "On your phone or computer, open Jellyfin, go to Quick Connect and enter this code.",
    ) {
        when (phase) {
            QuickConnectPhase.Idle, QuickConnectPhase.Starting ->
                Text("Getting a code…", style = MaterialTheme.typography.titleMedium)
            is QuickConnectPhase.WaitingForApproval -> {
                Text(
                    phase.code.map(Char::toString).joinToString(" "),
                    style = MaterialTheme.typography.displayLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.semantics {
                        contentDescription = ProfilePickerLogic.quickConnectCodeAccessibilityLabel(phase.code)
                    },
                )
                Text("Waiting for approval…", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            is QuickConnectPhase.Failed -> {
                Text(phase.message, color = MaterialTheme.colorScheme.error)
                Button(onClick = onBegin) { Text("Try again") }
            }
        }
        OutlinedButton(onClick = onCancel, modifier = Modifier.focusRequester(cancel)) { Text("Cancel") }
    }
}

// —— Parent proof, PIN ——

enum class ParentProofMode { PinOrMath, MathOnly }

@Composable
fun ParentProof(
    mode: ParentProofMode,
    reason: String,
    pinIsSet: Boolean,
    error: String?,
    onVerifyPin: (String) -> Boolean,
    onVerifyMath: (correct: Boolean) -> Boolean,
    onProved: () -> Unit,
    onCancel: (() -> Unit)?,
) {
    if (mode == ParentProofMode.PinOrMath && pinIsSet) {
        PinEntry(
            title = "Parent PIN",
            subtitle = "Enter the parent PIN to $reason",
            error = error,
            onSubmit = { pin -> onVerifyPin(pin).also { if (it) onProved() } },
            onCancel = onCancel,
        )
    } else {
        MathGate(
            reason = reason,
            onAnswer = { correct -> onVerifyMath(correct).also { if (it) onProved() } },
            onCancel = onCancel,
        )
    }
}

@Composable
private fun rememberGateLockout(enabled: Boolean): Pair<Long, () -> Unit> {
    val activeServerId by AppGraph.session.activeServerId.collectAsStateWithLifecycle()
    val readRemaining = remember(activeServerId, enabled) {
        {
            if (!enabled) 0L
            else activeServerId?.let { runCatching { AppGraph.parentGate.lockoutRemainingMillis(it) }.getOrDefault(0L) } ?: 0L
        }
    }
    var remaining by remember(activeServerId, enabled) { mutableStateOf(readRemaining()) }
    LaunchedEffect(activeServerId, enabled, remaining > 0L) {
        if (!enabled) {
            remaining = 0L
            return@LaunchedEffect
        }
        remaining = readRemaining()
        while (remaining > 0L) {
            kotlinx.coroutines.delay(1_000L)
            remaining = readRemaining()
        }
    }
    return remaining to { remaining = readRemaining() }
}

/**
 * A sum a grown-up answers on the number pad. [header] is drawn above it and
 * stays through a lockout; [lockoutFocus] (something in it) takes the focus the
 * vanishing pad drops where there is no Cancel.
 */
@Composable
fun MathGate(
    reason: String,
    onAnswer: (correct: Boolean) -> Boolean,
    onCancel: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
    lockoutFocus: FocusRequester? = null,
    /** False when something else on the page takes the first focus. */
    startOnPad: Boolean = true,
) {
    if (onCancel != null) BackHandler(onBack = onCancel)
    var problem: MathProblem by remember { mutableStateOf(MathProblemGenerator().next()) }
    var typed by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val (lockoutRemaining, refreshLockout) = rememberGateLockout(enabled = true)
    val lockedOut = lockoutRemaining > 0L
    var wasLockedOut by remember { mutableStateOf(false) }
    val firstKey = remember { FocusRequester() }
    val goBackFocus = remember { FocusRequester() }

    LaunchedEffect(lockedOut) {
        if (lockedOut) {
            wasLockedOut = true
            if (onCancel != null) goBackFocus.tryFocus() else if (startOnPad) lockoutFocus?.tryFocus()
        } else if (wasLockedOut) {
            // The sum they were grinding on goes with the strikes.
            wasLockedOut = false
            wrong = false
            typed = ""
            problem = MathProblemGenerator().next()
            // With a header the focus is on something that stays; leave it.
            if (header == null) firstKey.tryFocus()
        } else if (startOnPad) {
            firstKey.tryFocus()
        }
    }

    fun check() {
        if (lockedOut || typed.isEmpty()) return
        val correct = typed.toIntOrNull() == problem.answer
        if (!onAnswer(correct)) {
            wrong = true
            typed = ""
            problem = MathProblemGenerator().next()
            refreshLockout()
            firstKey.tryFocus()
        }
    }

    Row(
        modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = if (header == null) 40.dp else 16.dp),
        horizontalArrangement = Arrangement.spacedBy(48.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.width(400.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            header?.invoke()
            if (lockedOut) {
                Icon(FinletIcons.Timer, contentDescription = null, modifier = Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("Ask a grown-up", style = MaterialTheme.typography.displaySmall)
            if (lockedOut) {
                LockoutCountdown(lockoutRemaining)
                if (onCancel != null) {
                    OutlinedButton(onClick = onCancel, modifier = Modifier.focusRequester(goBackFocus)) { Text("Go back") }
                }
            } else {
                Text("Solve this to $reason.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    "${problem.question} = ${typed.ifEmpty { "?" }}",
                    style = MaterialTheme.typography.displayMedium,
                    modifier = Modifier
                        .padding(vertical = if (header == null) 12.dp else 0.dp)
                        .semantics {
                            contentDescription = ParentGateLogic.mathAccessibilityLabel(problem.question, typed)
                            // Focus stays on the pad: say what each press did.
                            liveRegion = LiveRegionMode.Polite
                        },
                )
                if (wrong) Text("That's not right — try again.", color = MaterialTheme.colorScheme.error)
            }
        }
        if (!lockedOut) {
            Column(
                // By geometry, Left off the pad's edge lands on the Settings
                // gear above; the page's own button is what's to the left.
                Modifier
                    .focusProperties {
                        onExit = {
                            if (requestedFocusDirection == FocusDirection.Left) lockoutFocus?.tryFocus()
                        }
                    }
                    .focusGroup(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                NumberPad(
                    onDigit = {
                        if (typed.length < 3) {
                            typed += it
                            wrong = false
                        }
                    },
                    onBackspace = { typed = typed.dropLast(1) },
                    firstKeyFocus = firstKey,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { check() }, enabled = typed.isNotEmpty()) { Text("Check") }
                    if (onCancel != null) OutlinedButton(onClick = onCancel) { Text("Cancel") }
                }
            }
        }
    }
}

/** How long the gate stays shut. */
@Composable
private fun LockoutCountdown(remainingMillis: Long) {
    val text = ParentGateLogic.lockoutText(remainingMillis)
    Text(
        text,
        style = MaterialTheme.typography.displayLarge,
        modifier = Modifier.semantics { contentDescription = "Too many attempts, $text remaining" },
    )
    Text(
        "Too many attempts. The gate reopens on its own.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Four-digit PIN on the number pad; submits on the fourth digit. */
@Composable
fun PinEntry(
    title: String,
    subtitle: String?,
    error: String?,
    onSubmit: (String) -> Boolean,
    onCancel: (() -> Unit)?,
    extraAction: Pair<String, () -> Unit>? = null,
    cancelLabel: String = "Cancel",
    dotsStepLabel: String = "Parent PIN",
    showWrongPinFeedback: Boolean = true,
    checkLockout: Boolean = true,
) {
    if (onCancel != null) BackHandler(onBack = onCancel)
    var entered by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    val (lockoutRemaining, refreshLockout) = rememberGateLockout(enabled = checkLockout)
    val lockedOut = lockoutRemaining > 0L
    val firstKey = remember { FocusRequester() }
    val goBackFocus = remember { FocusRequester() }

    LaunchedEffect(lockedOut) {
        if (lockedOut) {
            localError = null
            if (onCancel != null) goBackFocus.tryFocus()
        } else {
            firstKey.tryFocus()
        }
    }

    if (lockedOut) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
        ) {
            Icon(FinletIcons.Timer, contentDescription = null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(title, style = MaterialTheme.typography.displaySmall)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
            LockoutCountdown(lockoutRemaining)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (onCancel != null) {
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.focusRequester(goBackFocus),
                    ) { Text("Go back") }
                }
                if (extraAction != null) OutlinedButton(onClick = extraAction.second) { Text(extraAction.first) }
            }
        }
        return
    }

    // The guess just made, over whatever was wrong before it.
    val shownError = localError ?: error
    Row(
        Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(64.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.width(380.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(32.dp))
            Text(title, style = MaterialTheme.typography.displaySmall)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            PinDots(
                entered = entered.length,
                accessibilityLabel = ParentGateLogic.dotsAccessibilityLabel(dotsStepLabel, entered.length),
            )
            if (shownError != null) Text(shownError, color = MaterialTheme.colorScheme.error)
        }
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            NumberPad(
                onDigit = { d ->
                    if (entered.length < ParentGateLogic.PARENT_PIN_LENGTH) {
                        localError = null
                        entered += d
                        if (entered.length == ParentGateLogic.PARENT_PIN_LENGTH) {
                            val accepted = onSubmit(entered)
                            if (!accepted) {
                                entered = ""
                                refreshLockout()
                                if (showWrongPinFeedback) {
                                    localError = "Wrong PIN — try again."
                                }
                            }
                        }
                    }
                },
                onBackspace = { entered = entered.dropLast(1) },
                firstKeyFocus = firstKey,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (onCancel != null) OutlinedButton(onClick = onCancel) { Text(cancelLabel) }
                if (extraAction != null) OutlinedButton(onClick = extraAction.second) { Text(extraAction.first) }
            }
        }
    }
}

@Composable
fun PinSetupScreen(onComplete: (String) -> Boolean, onDecline: () -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val confirming = first != null
    PinEntry(
        title = "Create a parent PIN",
        subtitle = if (confirming) {
            "Type it once more to confirm."
        } else {
            "Choose 4 digits that only grown-ups know."
        },
        error = if (confirming) null else errorMessage,
        dotsStepLabel = if (confirming) "Confirm PIN" else "New PIN",
        showWrongPinFeedback = false,
        checkLockout = false,
        onSubmit = { pin ->
            val firstEntry = first
            when {
                firstEntry == null -> {
                    first = pin
                    errorMessage = null
                    false
                }
                pin != firstEntry -> {
                    first = null
                    errorMessage = "Those didn't match — start again."
                    false
                }
                else -> onComplete(pin).also { saved ->
                    if (!saved) {
                        first = null
                        errorMessage = "Couldn't save that PIN. Try again."
                    }
                }
            }
        },
        onCancel = onDecline,
        cancelLabel = "Not now",
    )
}

// —— Blocking notices ——

@Composable
fun CurfewPanel(item: app.finlet.core.jellyfin.MediaItem, onDismiss: () -> Unit, onOverride: () -> Unit) {
    val ok = remember { FocusRequester() }
    DialogPanel(onDismissRequest = onDismiss, initialFocus = ok) {
        Icon(FinletIcons.Timer, contentDescription = null, modifier = Modifier.size(32.dp))
        Text("It's outside watch time", style = MaterialTheme.typography.headlineSmall)
        Text(
            "${item.name} can wait until later, or a grown-up can allow one more hour.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onDismiss, modifier = Modifier.focusRequester(ok)) { Text("OK") }
            OutlinedButton(onClick = onOverride) { Text("Allow one hour") }
        }
    }
}

@Composable
fun ViewingReportScreen(report: app.finlet.android.ViewingReport, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val done = remember { FocusRequester() }
    LaunchedEffect(Unit) { done.tryFocus() }
    val maxSeconds = report.daily.maxOfOrNull { it.seconds } ?: 0.0
    val totalSeconds = SettingsFormatting.totalSeconds(report)
    if (totalSeconds <= 0.0 && report.top.isEmpty()) {
        SplitPane(
            title = "What ${report.profileName} watched",
            subtitle = "On this TV, last 7 days",
        ) {
            Text("Nothing watched yet", style = MaterialTheme.typography.titleLarge)
            Text(
                SettingsFormatting.emptyViewingReportHint(report.profileName),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onBack, modifier = Modifier.focusRequester(done).padding(top = 12.dp)) { Text("Done") }
        }
        return
    }
    Row(
        Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(48.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("What ${report.profileName} watched", style = MaterialTheme.typography.headlineMedium)
            Text("On this TV, last 7 days", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            report.daily.forEach { day ->
                val dayLabel = day.date.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault()) + " " + day.date.dayOfMonth
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        contentDescription = SettingsFormatting.dayAccessibilityDescription(dayLabel, day.seconds)
                    },
                ) {
                    Text(
                        dayLabel,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.width(72.dp),
                    )
                    Box(Modifier.weight(1f)) {
                        if (day.seconds > 0 && maxSeconds > 0) {
                            Box(
                                Modifier
                                    .fillMaxWidth((day.seconds / maxSeconds).toFloat())
                                    .height(12.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                        }
                    }
                    Text(
                        SettingsFormatting.chartCellLabel(day.seconds),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.width(72.dp),
                        textAlign = TextAlign.End,
                    )
                }
            }
            Text(
                SettingsFormatting.weekTotalFooter(totalSeconds),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Button(onClick = onBack, modifier = Modifier.focusRequester(done).padding(top = 8.dp)) { Text("Done") }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Most watched", style = MaterialTheme.typography.titleMedium)
            if (report.top.isEmpty()) {
                Text("Nothing recorded yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            report.top.forEach { title ->
                Row(Modifier.fillMaxWidth()) {
                    Text(title.title, Modifier.weight(1f), maxLines = 1)
                    Text(SettingsFormatting.durationText(title.seconds), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
