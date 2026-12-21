package app.finlet.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.RadioButton
import androidx.tv.material3.Switch
import androidx.tv.material3.Text
import app.finlet.android.Announcer
import app.finlet.android.AppGraph
import app.finlet.android.ui.avatar.AvatarPickerOverlay
import app.finlet.android.ui.avatar.AvatarRepository
import app.finlet.android.ui.store.StoreIcons
import app.finlet.android.ui.store.StoreUnavailableRow
import app.finlet.android.ui.store.VideoStoreSetting
import app.finlet.core.avatar.AvatarArt
import app.finlet.core.avatar.AvatarIcon
import app.finlet.core.connection.UnreachableCopy
import app.finlet.core.connection.ServerAddress
import app.finlet.core.connection.ServerRecord
import app.finlet.core.download.DownloadQuality
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.StreamQuality
import app.finlet.core.parental.CurfewWindow
import app.finlet.core.parental.KidRating
import app.finlet.core.playback.CaptionSize
import app.finlet.core.playback.PlaybackSpeed
import app.finlet.core.prefs.AutoplayNextChoice
import app.finlet.core.prefs.SettingsLanguageDefaults
import app.finlet.core.prefs.TrackPreferences
import kotlinx.coroutines.flow.first

private enum class Section(val title: String, val icon: ImageVector) {
    PROFILE("Profile", Icons.Filled.Face),
    PLAYBACK("Playback", Icons.Filled.PlayArrow),
    CAPTIONS("Subtitles & audio", FinletIcons.ClosedCaption),
    DOWNLOADS("Downloads", FinletIcons.Download),
    PARENTAL("Parental controls", Icons.Filled.Lock),
    SERVER("Server", FinletIcons.Dns),
    EXPERIMENTS("Experiments", StoreIcons.Science),
    HELP("Help & about", Icons.Filled.Info),
}

/** The settings pane's focus memory, so closing a choice returns to its row. */
private val LocalPaneFocus = androidx.compose.runtime.staticCompositionLocalOf<FocusMemory?> { null }
private val LocalPaneFirst = androidx.compose.runtime.staticCompositionLocalOf<FocusRequester?> { null }
private val LocalSectionReturn = androidx.compose.runtime.staticCompositionLocalOf<FocusRequester?> { null }

/** Everything saved on this TV, and what may still be; [room] is null when it can't be known. */
data class DownloadStorage(val used: Long, val room: Long?)

private const val STORAGE_SETTLES_MILLIS = 2_000L

/** One radio-list choice shown in the right pane. */
private data class Chooser(
    val title: String,
    val options: List<String>,
    val selected: Int,
    val onPick: (Int) -> Unit,
)

/**
 * Settings, laid out like Google TV's own: sections on the left, their
 * settings on the right, choices as radio lists. Kids reach it through the
 * maths gate; parental changes ask for a parent proof on top.
 */
@Composable
fun SettingsScreen(
    users: List<JellyfinUser>,
    kidRatings: Map<String, KidRating>,
    kidCurfews: Map<String, CurfewWindow>,
    streamQuality: StreamQuality,
    onSetStreamQuality: (StreamQuality) -> Unit,
    autoSkipIntros: Boolean,
    onSetAutoSkipIntros: (Boolean) -> Unit,
    autoNextGlobal: Boolean,
    onSetAutoNextGlobal: (Boolean) -> Unit,
    autoplayNextChoice: AutoplayNextChoice,
    onSetAutoplayNextChoice: (AutoplayNextChoice) -> Unit,
    playbackRate: Double,
    onSetPlaybackRate: (Double) -> Unit,
    captionSize: CaptionSize,
    onSetCaptionSize: (CaptionSize) -> Unit,
    trackPreferences: TrackPreferences,
    onSetSubtitleLanguage: (String?) -> Unit,
    onSetAudioLanguage: (String?) -> Unit,
    downloadQuality: DownloadQuality,
    onSetDownloadQuality: (DownloadQuality) -> Unit,
    downloadStorage: suspend () -> DownloadStorage,
    /** False when Settings was locked meanwhile. */
    onClearDownloads: () -> Boolean,
    onSendPlaybackLog: () -> Unit,
    lockedProfiles: Set<String>,
    onSetProfileLocked: (String, Boolean) -> Unit,
    currentProfile: JellyfinUser?,
    avatars: AvatarRepository,
    /** Whose picture is being chosen, while they may still be chosen for. */
    pictureOf: JellyfinUser?,
    onOpenPicture: (String) -> Unit,
    onPickPicture: (AvatarIcon, String) -> Unit,
    onClosePicture: () -> Unit,
    pinIsSet: Boolean,
    verifyMathAnswer: (correct: Boolean) -> Boolean,
    settingsAccessGranted: Boolean,
    onSettingsUnlocked: () -> Unit,
    onKeepGateAlive: () -> Unit,
    onSetKidRating: (String, KidRating?) -> Unit,
    onSetKidCurfew: (String, CurfewWindow?) -> Unit,
    lockKidsMode: Boolean,
    onSetLockKidsMode: (Boolean) -> Unit,
    rememberGrownUps: Boolean,
    onSetRememberGrownUps: (Boolean) -> Unit,
    readAloud: Boolean,
    onSetReadAloud: (Boolean) -> Unit,
    themeMusic: Boolean,
    onSetThemeMusic: (Boolean) -> Unit,
    activeServer: ServerRecord?,
    effectiveAddress: ServerAddress?,
    offline: Boolean,
    checkingConnection: Boolean,
    onCheckConnection: () -> Unit,
    connectionStates: Map<String, Boolean>,
    onChangeServer: () -> Unit,
    onSelectConnection: (String) -> Unit,
    onRemoveConnection: (String) -> Unit,
    onRequestParentProof: (String, () -> Unit) -> Unit,
    onBeginPinSetup: () -> Unit,
    onOpenViewingReport: (JellyfinUser) -> Unit,
    onSwitchProfile: () -> Unit,
    onSignOut: () -> Unit,
    parkFocus: () -> Unit = {},
    memory: UiMemory? = null,
    videoStore: VideoStoreSetting? = null,
) {
    val avatarChars by avatars.avatarCharacters.collectAsStateWithLifecycle()
    val avatarIconIds by avatars.avatarIconIds.collectAsStateWithLifecycle()
    fun artFor(userId: String) = avatars.artFor(userId, characters = avatarChars, iconIds = avatarIconIds)

    // A picker belongs to this visit: leaving the tab closes it, so a kid's
    // can't be found open later. (The proof in front of one comes and goes first.)
    DisposableEffect(Unit) { onDispose(onClosePicture) }
    var pictureWasOpen by remember { mutableStateOf(false) }
    if (pictureOf != null) {
        LaunchedEffect(Unit) { pictureWasOpen = true }
        AvatarPickerOverlay(
            user = pictureOf,
            currentProfileId = currentProfile?.id,
            collections = remember(avatars) { avatars.pickerCollections() },
            currentIconId = avatars.selectionFor(pictureOf.id, characters = avatarChars, iconIds = avatarIconIds)?.iconId,
            onPick = { icon -> onPickPicture(icon, pictureOf.id) },
            onDismiss = onClosePicture,
        )
        return
    }

    if (!settingsAccessGranted) {
        val pictureButton = remember { FocusRequester() }
        // Read once: this page's own focus rules apply after that.
        val fromPicture = remember { pictureWasOpen }
        LaunchedEffect(Unit) {
            pictureWasOpen = false
            if (fromPicture) runCatching { pictureButton.requestFocus() }
        }
        MathGate(
            reason = "open grown-up settings",
            onAnswer = { correct ->
                verifyMathAnswer(correct).also {
                    // The gate is about to disappear; hold focus on the gear so
                    // it isn't handed to some other tab in the meantime.
                    if (it) { parkFocus(); onSettingsUnlocked() }
                }
            },
            // Your own picture and leaving are free; nothing else is out here.
            header = currentProfile?.let { me ->
                {
                    LockedProfileCard(
                        me = me,
                        art = artFor(me.id),
                        pictureButton = pictureButton,
                        onOpenPicture = { onOpenPicture(me.id) },
                        onSwitchProfile = onSwitchProfile,
                    )
                }
            },
            lockoutFocus = pictureButton,
            startOnPad = !fromPicture,
        )
        return
    }
    DisposableEffect(Unit) {
        onKeepGateAlive()
        // The question belongs to this visit. (The proof in front of it comes and goes first.)
        onDispose { memory?.confirmClearDownloads = false }
    }
    var storage by remember { mutableStateOf<DownloadStorage?>(null) }
    var storageLook by remember { mutableIntStateOf(0) }

    var section by remember {
        mutableStateOf(memory?.settingsSection?.let { name -> Section.entries.firstOrNull { it.name == name } } ?: Section.PROFILE)
    }
    var chooser by remember { mutableStateOf<Chooser?>(null) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var detailHasFocus by remember { mutableStateOf(false) }
    var askedServer by remember { mutableStateOf(false) }
    var kidPage by remember { mutableStateOf(memory?.settingsKidPage) }
    // Remember the place for when Settings comes back after a PIN screen or report.
    LaunchedEffect(section, kidPage) {
        memory?.settingsSection = section.name
        memory?.settingsKidPage = kidPage
    }
    LaunchedEffect(section == Section.DOWNLOADS, storageLook) {
        if (section != Section.DOWNLOADS) return@LaunchedEffect
        storage = downloadStorage()
        // What was just removed takes a moment to leave the disk.
        if (storageLook > 0) {
            kotlinx.coroutines.delay(STORAGE_SETTLES_MILLIS)
            storage = downloadStorage()
        }
    }
    val sectionFocus = remember { Section.entries.associateWith { FocusRequester() } }
    val chooserFocus = remember { FocusRequester() }
    val paneFirst = remember { FocusRequester() }
    val paneFocus = memory?.settingsPaneFocus ?: remember { FocusMemory() }
    fun closeChooser() {
        chooser = null
        paneFocus.restore(fallback = null)
    }

    BackHandler(enabled = chooser != null || detailHasFocus) {
        if (chooser != null) {
            closeChooser()
        } else if (kidPage != null) {
            // Back on the list, on the kid whose page this was.
            val kid = kidPage
            kidPage = null
            if (kid != null) paneFocus.focus(kidRowKey(kid))
        } else {
            runCatching { sectionFocus.getValue(section).requestFocus() }
        }
    }
    LaunchedEffect(chooser) {
        if (chooser == null) return@LaunchedEffect
        repeat(20) {
            if (runCatching { chooserFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            kotlinx.coroutines.delay(50)
        }
    }
    // On return the row that opened the overlay wins over "first row".
    val returning = remember { paneFocus.lastKey != null }
    var kidPageOpenedHere by remember { mutableStateOf(false) }
    LaunchedEffect(kidPage) {
        if (kidPage == null) return@LaunchedEffect
        if (returning && !kidPageOpenedHere) {
            kidPageOpenedHere = true
            return@LaunchedEffect
        }
        kidPageOpenedHere = true
        repeat(20) {
            if (runCatching { paneFirst.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            kotlinx.coroutines.delay(50)
        }
    }
    // Coming back from a PIN screen or report: return to the row that opened
    // it. Arriving through the gate: start on the sections.
    LaunchedEffect(Unit) {
        if (paneFocus.lastKey != null) {
            paneFocus.restore(fallback = null)
            // The row may be gone, or off the screen: never leave it to the gear.
            snapshotFlow { paneFocus.pendingKey }.first { it == null }
            if (!detailHasFocus) runCatching { sectionFocus.getValue(section).requestFocus() }
        } else {
            runCatching { sectionFocus.getValue(section).requestFocus() }
        }
    }

    val kids = users.filter { !it.isGrownUp }
    fun guarded(reason: String, action: () -> Unit) = onRequestParentProof(reason, action)

    val activeSectionFocus = sectionFocus.getValue(section)
    androidx.compose.runtime.CompositionLocalProvider(
        LocalPaneFocus provides paneFocus,
        LocalPaneFirst provides paneFirst,
        LocalSectionReturn provides activeSectionFocus,
    ) {
    Row(Modifier.fillMaxSize().padding(start = Dimens.SafeHorizontal, end = Dimens.SafeHorizontal, top = 8.dp)) {
        // —— Sections ——
        LazyColumn(
            modifier = Modifier
                .width(280.dp)
                .fillMaxHeight()
                // Entering the rail from the top bar or pane always lands on the open section.
                .focusProperties { onEnter = { runCatching { sectionFocus.getValue(section).requestFocus() } } }
                .focusGroup(),
            contentPadding = PaddingValues(bottom = Dimens.SafeVertical),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item { Text("Settings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(start = 12.dp, bottom = 16.dp)) }
            items(Section.entries) { candidate ->
                ListItem(
                    selected = section == candidate,
                    onClick = { section = candidate },
                    headlineContent = { Text(candidate.title) },
                    leadingContent = { Icon(candidate.icon, contentDescription = null, modifier = Modifier.size(22.dp)) },
                    modifier = Modifier
                        .focusRequester(sectionFocus.getValue(candidate))
                        .onFocusChanged {
                            if (it.isFocused && section != candidate) {
                                section = candidate
                                chooser = null
                                kidPage = null
                            }
                        }
                        // Right always lands on the section's first setting.
                        .focusProperties { right = paneFirst },
                )
            }
        }

        // —— Detail pane ——
        LazyColumn(
            // A choice opens scrolled to its selected option (item 0 is the title).
            state = remember(section, kidPage, chooser?.title) {
                androidx.compose.foundation.lazy.LazyListState(
                    firstVisibleItemIndex = chooser?.selected?.let { (it - 1).coerceAtLeast(0) } ?: 0,
                )
            },
            modifier = Modifier
                .padding(start = 40.dp)
                .fillMaxSize()
                .onFocusChanged { detailHasFocus = it.hasFocus },
            contentPadding = PaddingValues(top = 64.dp, bottom = Dimens.SafeVertical + 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val open = chooser
            if (open != null) {
                item { PaneTitle(open.title) }
                items(open.options.indices.toList()) { index ->
                    ChoiceListItem(
                        selected = index == open.selected,
                        onClick = {
                            closeChooser()
                            open.onPick(index)
                        },
                        headlineContent = { Text(open.options[index]) },
                        leadingContent = { RadioButton(selected = index == open.selected, onClick = null) },
                        modifier = Modifier
                            .leftToSection()
                            .then(if (index == open.selected.coerceAtLeast(0)) Modifier.focusRequester(chooserFocus) else Modifier),
                    )
                }
                return@LazyColumn
            }
            when (section) {
                Section.PROFILE -> {
                    item { PaneTitle("Profile") }
                    if (currentProfile != null) {
                        item {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, bottom = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                WatchingAs(currentProfile, artFor(currentProfile.id), size = 64.dp)
                            }
                        }
                        item {
                            SettingRow("Change picture", pictureLabel(artFor(currentProfile.id), none = "Server picture"), first = true) {
                                onOpenPicture(currentProfile.id)
                            }
                        }
                    }
                    item { SettingRow("Switch profile", null, first = currentProfile == null, onClick = onSwitchProfile) }
                    item { SwitchRow("Read titles aloud", "Speaks a title when its page opens", readAloud) { onSetReadAloud(!readAloud) } }
                    item { SwitchRow("Theme music", "Plays a show's theme softly on its page", themeMusic) { onSetThemeMusic(!themeMusic) } }
                }
                Section.PLAYBACK -> {
                    item { PaneTitle("Playback") }
                    item {
                        val qualities = StreamQuality.entries
                        SettingRow("Streaming quality", qualityLabel(streamQuality), first = true) {
                            chooser = Chooser("Streaming quality", qualities.map(::qualityLabel), qualities.indexOf(streamQuality)) {
                                onSetStreamQuality(qualities[it])
                            }
                        }
                    }
                    item { SwitchRow("Play next episode automatically", null, autoNextGlobal) { onSetAutoNextGlobal(!autoNextGlobal) } }
                    if (currentProfile != null) {
                        item {
                            val choices = AutoplayNextChoice.entries
                            SettingRow("Play next for ${currentProfile.name}", autoplayNextChoice.displayName) {
                                chooser = Chooser("Play next for ${currentProfile.name}", choices.map { it.displayName }, choices.indexOf(autoplayNextChoice)) { index ->
                                    if (currentProfile.isGrownUp) onSetAutoplayNextChoice(choices[index])
                                    else guarded("change autoplay") { onSetAutoplayNextChoice(choices[index]) }
                                }
                            }
                        }
                    }
                    item { SwitchRow("Skip intros", "Jumps past intros the server has marked", autoSkipIntros) { onSetAutoSkipIntros(!autoSkipIntros) } }
                    if (currentProfile?.isGrownUp == true) {
                        item {
                            val speeds = PlaybackSpeed.entries
                            val current = PlaybackSpeed.closest(playbackRate)
                            SettingRow("Playback speed", current.displayName) {
                                chooser = Chooser("Playback speed", speeds.map { it.displayName }, speeds.indexOf(current)) { onSetPlaybackRate(speeds[it].rate) }
                            }
                        }
                    }
                }
                Section.CAPTIONS -> {
                    item { PaneTitle("Subtitles & audio") }
                    item {
                        val choices = languageChoices(includeOff = true)
                        val shown = SettingsLanguageDefaults.normalized(trackPreferences.subtitleLanguage, keepingOff = true)
                        SettingRow("Subtitles", languageLabel(shown), first = true) {
                            chooser = Chooser("Subtitles", choices.map(::languageLabel), choices.indexOf(shown)) { onSetSubtitleLanguage(choices[it]) }
                        }
                    }
                    item {
                        val choices = languageChoices(includeOff = false)
                        val shown = SettingsLanguageDefaults.normalized(trackPreferences.audioLanguage, keepingOff = false)
                        SettingRow("Audio language", languageLabel(shown)) {
                            chooser = Chooser("Audio language", choices.map(::languageLabel), choices.indexOf(shown)) { onSetAudioLanguage(choices[it]) }
                        }
                    }
                    item {
                        val sizes = CaptionSize.entries
                        SettingRow("Caption size", captionSize.displayName) {
                            chooser = Chooser("Caption size", sizes.map { it.displayName }, sizes.indexOf(captionSize)) { onSetCaptionSize(sizes[it]) }
                        }
                    }
                }
                Section.DOWNLOADS -> {
                    item { PaneTitle("Downloads") }
                    item {
                        val qualities = DownloadQuality.entries
                        SettingRow("Download quality", downloadQuality.displayName, first = true) {
                            chooser = Chooser(
                                "Download quality",
                                qualities.map(SettingsFormatting::downloadQualityLabel),
                                qualities.indexOf(downloadQuality),
                            ) { onSetDownloadQuality(qualities[it]) }
                        }
                    }
                    item { PaneNote("For new saves on this TV. The Save button on a title can choose another.") }
                    item { PaneSubtitle("Storage") }
                    item {
                        SettingRow("Storage used", storage?.used?.let(SettingsFormatting::storageUsed).orEmpty(), onClick = { storageLook++ })
                    }
                    storage?.room?.let { room ->
                        item {
                            SettingRow("Room for more", SettingsFormatting.storageRoom(room), onClick = { storageLook++ })
                        }
                    }
                    item {
                        SettingRow("Clear all downloads", "Removes everything saved on this TV, for every profile", key = "clear-downloads") {
                            // The proof first, so a kid never sees the question; then the question.
                            guarded("clear all downloads") { memory?.confirmClearDownloads = true }
                        }
                    }
                }
                Section.PARENTAL -> {
                    val kid = kids.firstOrNull { it.id == kidPage }
                    if (kid != null) {
                        item { PaneTitle(kid.name) }
                        item(key = "rating-${kid.id}") {
                            val ratings = KidRating.entries
                            val current = kidRatings[kid.id]
                            SettingRow("Highest rating", current?.label ?: "PG (default)", first = true) {
                                chooser = Chooser("${kid.name}'s highest rating", ratings.map { it.label }, ratings.indexOf(current ?: KidRating.PG)) { index ->
                                    guarded("change ${kid.name}'s rating limit") { onSetKidRating(kid.id, ratings[index]) }
                                }
                            }
                        }
                        val window = kidCurfews[kid.id]
                        val curfewOn = window?.enabled == true
                        item(key = "curfew-toggle-${kid.id}") {
                            SwitchRow("Bedtime curfew", curfewLabel(window), curfewOn) {
                                val next = SettingsFormatting.curfewToggled(window)
                                guarded("change ${kid.name}'s bedtime curfew") { onSetKidCurfew(kid.id, next) }
                            }
                        }
                        if (curfewOn) {
                            item(key = "curfew-start-${kid.id}") {
                                SettingRow("Watch from", CurfewWindow.timeLabel(window.startMinute)) {
                                    chooser = timeChooser("Watch from", window.startMinute) { m ->
                                        guarded("change ${kid.name}'s bedtime curfew") {
                                            onSetKidCurfew(kid.id, window.copy(enabled = true, startMinute = m))
                                        }
                                    }
                                }
                            }
                            item(key = "curfew-end-${kid.id}") {
                                SettingRow("Until", CurfewWindow.timeLabel(window.endMinute)) {
                                    chooser = timeChooser("Until", window.endMinute) { m ->
                                        guarded("change ${kid.name}'s bedtime curfew") {
                                            onSetKidCurfew(kid.id, window.copy(enabled = true, endMinute = m))
                                        }
                                    }
                                }
                            }
                        }
                        item(key = "curfew-note-${kid.id}") {
                            PaneNote("Outside watch time, new titles pause until a grown-up allows an extra hour.")
                        }
                        item(key = "lock-${kid.id}") {
                            val locked = kid.id in lockedProfiles
                            SwitchRow("Lock this profile", "Asks for a grown-up check before ${kid.name} can watch", locked) {
                                guarded((if (locked) "unlock " else "lock ") + "${kid.name}'s profile") { onSetProfileLocked(kid.id, !locked) }
                            }
                        }
                        item(key = "picture-${kid.id}") {
                            val kidArt = artFor(kid.id)
                            SettingRow(
                                "Picture",
                                pictureLabel(kidArt, none = "None"),
                                trailing = kidArt?.let { { ProfileAvatar(kid.name, art = it, imageUrl = null, size = 44.dp) } },
                            ) {
                                guarded("change ${kid.name}'s picture") { onOpenPicture(kid.id) }
                            }
                        }
                        item(key = "report-${kid.id}") {
                            SettingRow("Viewing report", "Last 7 days on this TV") {
                                guarded("see the viewing report") { onOpenViewingReport(kid) }
                            }
                        }
                        return@LazyColumn
                    }
                    item { PaneTitle("Parental controls") }
                    if (kids.isEmpty()) {
                        item { PaneNote("Kid profiles are accounts without a password. None on this server yet.") }
                    } else {
                        item { PaneSubtitle("Kids") }
                    }
                    kids.forEachIndexed { index, k ->
                        item(key = "kid-${k.id}") {
                            val summary = listOf(
                                kidRatings[k.id]?.label ?: "PG",
                                curfewLabel(kidCurfews[k.id]),
                            ) + listOfNotNull(if (k.id in lockedProfiles) "Locked" else null)
                            SettingRow(k.name, summary.joinToString(" · "), first = index == 0, key = kidRowKey(k.id)) { kidPage = k.id }
                        }
                    }
                    item { PaneSubtitle("This TV") }
                    item {
                        SwitchRow("Lock Kids Mode", "Asks a grown-up before leaving Kids Mode", lockKidsMode, first = kids.isEmpty()) {
                            onSetLockKidsMode(!lockKidsMode)
                        }
                    }
                    item {
                        SwitchRow("Keep grown-ups signed in", null, rememberGrownUps) {
                            guarded("change sign-in memory") { onSetRememberGrownUps(!rememberGrownUps) }
                        }
                    }
                    // Only over a grown-up's own session: the PIN opens every grown-up profile.
                    if (currentProfile?.isGrownUp == true) {
                        item { SettingRow(if (pinIsSet) "Change parent PIN" else "Set a parent PIN", null, key = "parent-pin") { guarded("change the parent PIN", onBeginPinSetup) } }
                    }
                    val reportProfiles = SettingsFormatting.viewingReportProfiles(users, currentProfile)
                    if (reportProfiles.isNotEmpty()) {
                        item {
                            SettingRow("Viewing report", "Last 7 days on this TV") {
                                if (reportProfiles.size == 1) {
                                    guarded("see the viewing report") { onOpenViewingReport(reportProfiles.first()) }
                                } else {
                                    chooser = Chooser("Viewing report for", reportProfiles.map { it.name }, -1) { i ->
                                        guarded("see the viewing report") { onOpenViewingReport(reportProfiles[i]) }
                                    }
                                }
                            }
                        }
                    }
                }
                Section.SERVER -> {
                    item { PaneTitle(activeServer?.name ?: "Not connected") }
                    item {
                        val addressText = UnreachableCopy.addressText(activeServer)
                        SettingRow(
                            "Status",
                            when {
                                offline -> listOfNotNull(
                                    UnreachableCopy.title(activeServer?.name),
                                    UnreachableCopy.hint(addressText),
                                ).joinToString(" · ")
                                effectiveAddress == null -> "Connected"
                                effectiveAddress.type == app.finlet.core.connection.AddressType.LAN ->
                                    "Connected on your home network · ${effectiveAddress.url.host}"
                                else -> "Connected over the internet · ${effectiveAddress.url.host}"
                            },
                            first = true,
                            onClick = {},
                        )
                    }
                    // Once pressed it stays, or it would take the focus with it.
                    if (activeServer != null && (offline || askedServer)) {
                        item {
                            SettingRow(
                                UnreachableCopy.CHECK_AGAIN,
                                when {
                                    checkingConnection -> UnreachableCopy.CHECKING
                                    offline -> "Try reaching ${activeServer.name} now"
                                    else -> "${activeServer.name} answers"
                                },
                            ) {
                                askedServer = true
                                onCheckConnection()
                            }
                        }
                    }
                    val addresses = activeServer?.addresses.orEmpty()
                    if (addresses.size > 1) {
                        item { PaneSubtitle("Connections") }
                        addresses.forEach { address ->
                            item(key = "addr-${address.id}") {
                                val preferred = activeServer?.activeAddressId == address.id
                                val reach = when {
                                    effectiveAddress?.id == address.id -> "In use"
                                    connectionStates[address.id] == true -> "Reachable"
                                    connectionStates[address.id] == false -> "Unreachable"
                                    else -> "Not checked"
                                }
                                SettingRow(address.label + if (preferred) " (preferred)" else "", reach) {
                                    if (!preferred) {
                                        chooser = Chooser(address.label, listOf("Prefer this connection", "Remove it"), -1) { index ->
                                            if (index == 0) onSelectConnection(address.id) else onRemoveConnection(address.id)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item { SettingRow("Change server", null, onClick = onChangeServer) }
                    item { SettingRow("Sign out of this server", "This TV forgets the sign-in") { confirmSignOut = true } }
                }
                Section.EXPERIMENTS -> {
                    item { PaneTitle("Experiments") }
                    if (videoStore != null) item {
                        if (videoStore.available) {
                            SwitchRow(VideoStoreSetting.TITLE, VideoStoreSetting.SUBTITLE, videoStore.enabled, first = true) {
                                videoStore.onSet(!videoStore.enabled)
                            }
                        } else {
                            StoreUnavailableRow(videoStore, Modifier.firstRow(true).paneRow(VideoStoreSetting.TITLE).leftToSection())
                        }
                    }
                }
                Section.HELP -> {
                    item { PaneTitle("Help & about") }
                    item { SettingRow("Send playback log", "Shares recent playback details with the server", first = true, onClick = onSendPlaybackLog) }
                    item { AboutRow() }
                }
            }
        }
    }

    }

    if (memory?.confirmClearDownloads == true) {
        val cancel = remember { FocusRequester() }
        fun close() {
            memory.confirmClearDownloads = false
        }
        DialogPanel(onDismissRequest = ::close, initialFocus = cancel) {
            Text("Delete all downloads?", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Everything saved for offline watching on this TV will be removed.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = ::close, modifier = Modifier.focusRequester(cancel)) { Text("Cancel") }
                Button(
                    onClick = {
                        close()
                        if (onClearDownloads()) {
                            Announcer.say("All downloads deleted")
                            storageLook++
                        }
                    },
                ) { Text("Delete all") }
            }
        }
    }
    if (confirmSignOut) {
        val cancel = remember { FocusRequester() }
        DialogPanel(onDismissRequest = { confirmSignOut = false }, initialFocus = cancel) {
            Text("Sign out of ${activeServer?.name ?: "this server"}?", style = MaterialTheme.typography.headlineSmall)
            Text("This TV forgets the sign-in. You can sign in again any time.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { confirmSignOut = false }, modifier = Modifier.focusRequester(cancel)) { Text("Cancel") }
                // Confirm first, then the parent proof: the proof screen replaces
                // Settings, so it must lead straight to the sign-out itself.
                Button(onClick = { confirmSignOut = false; guarded("sign out", onSignOut) }) { Text("Sign out") }
            }
        }
    }
}

/** Who is in: the picture and the name. */
@Composable
private fun WatchingAs(user: JellyfinUser, art: AvatarArt?, size: Dp) {
    ProfileAvatar(
        name = user.name,
        art = art,
        imageUrl = user.primaryImageTag?.let { AppGraph.client.userImageUrl(user.id, it, 120) },
        size = size,
    )
    Column {
        Text("Watching as", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(user.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** What a profile may do on the locked page: choose its own picture, or leave. */
@Composable
private fun LockedProfileCard(
    me: JellyfinUser,
    art: AvatarArt?,
    pictureButton: FocusRequester,
    onOpenPicture: () -> Unit,
    onSwitchProfile: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            WatchingAs(me, art, size = 48.dp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onOpenPicture, modifier = Modifier.focusRequester(pictureButton)) { Text("Change picture") }
            OutlinedButton(onClick = onSwitchProfile) { Text("Switch profile") }
        }
    }
}

private fun pictureLabel(art: AvatarArt?, none: String): String = when (art) {
    is AvatarArt.Image -> art.name
    is AvatarArt.Emoji -> art.emoji
    null -> none
}

private fun kidRowKey(id: String) = "kid:$id"

@Composable
private fun PaneTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 12.dp, bottom = 12.dp))
}

@Composable
private fun PaneSubtitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 12.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun PaneNote(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp))
}

@Composable
private fun Modifier.paneRow(key: String): Modifier {
    val memory = LocalPaneFocus.current ?: return this
    return restorableFocus(memory, key)
}

@Composable
private fun Modifier.firstRow(first: Boolean): Modifier {
    val requester = LocalPaneFirst.current
    return if (first && requester != null) focusRequester(requester) else this
}

@Composable
private fun Modifier.leftToSection(): Modifier {
    val target = LocalSectionReturn.current ?: return this
    return focusProperties { left = target }
}

@Composable
private fun SettingRow(
    title: String,
    value: String?,
    first: Boolean = false,
    /** What focus remembers the row by; give one when [title] can change. */
    key: String = title,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    ActionListItem(
        modifier = Modifier.firstRow(first).paneRow(key).leftToSection(),
        onClick = onClick,
        headlineContent = { Text(title) },
        supportingContent = value?.let { { Text(it) } },
        trailingContent = trailing,
    )
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, first: Boolean = false, onToggle: () -> Unit) {
    ChoiceListItem(
        modifier = Modifier.firstRow(first).paneRow(title).leftToSection(),
        selected = checked,
        onClick = onToggle,
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
    )
}

@Composable
private fun AboutRow() {
    val context = LocalContext.current
    val version = remember {
        runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            SettingsFormatting.versionSummary(info.versionName, PackageInfoCompat.getLongVersionCode(info))
        }.getOrDefault("?")
    }
    ActionListItem(
        modifier = Modifier.leftToSection(),
        onClick = {},
        headlineContent = { Text("Finlet for Google TV") },
        supportingContent = { Text("Version $version") },
    )
}

private fun qualityLabel(quality: StreamQuality): String = when (quality) {
    StreamQuality.AUTO -> "Auto (best available)"
    StreamQuality.HIGH -> "High (12 Mbps)"
    StreamQuality.DATA_SAVER -> "Data saver (4 Mbps)"
}

private fun languageChoices(includeOff: Boolean): List<String?> = buildList {
    add(null)
    if (includeOff) add(TrackPreferences.SUBTITLES_OFF)
    addAll(SettingsLanguageDefaults.languageChoices)
}

private fun languageLabel(code: String?): String = SettingsFormatting.languageDefaultLabel(code)

private fun curfewLabel(window: CurfewWindow?): String = SettingsFormatting.curfewSummary(window)

private fun timeChooser(title: String, current: Int, onPick: (Int) -> Unit): Chooser {
    val step = SettingsFormatting.CURFEW_STEP_MINUTES
    val minutes = (0 until (24 * 60 / step)).map { it * step }
    return Chooser(title, minutes.map { CurfewWindow.timeLabel(it) }, minutes.indexOf(current - current % step), onPick = { onPick(minutes[it]) })
}
