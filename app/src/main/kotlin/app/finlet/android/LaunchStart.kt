package app.finlet.android

import app.finlet.android.ui.SettingsGate
import app.finlet.android.ui.ShellTab

/** The tab an `mt.start` names (`FinletTVLaunchHooks.tab`); null for a word it doesn't know. */
internal fun startTab(token: String?): ShellTab? = when (token?.trim()?.lowercase()) {
    "home" -> ShellTab.HOME
    "browse" -> ShellTab.BROWSE
    "livetv" -> ShellTab.LIVE_TV
    "search" -> ShellTab.SEARCH
    "saved", "downloads" -> ShellTab.SAVED
    "settings" -> ShellTab.SETTINGS
    else -> null
}

/** Goes to [tab] the way the bar does: leaving Settings locks it, and no one lands on a tab they aren't offered. */
internal fun AppViewModel.openTab(tab: ShellTab) {
    val target = liveTvSafeTab(tab, liveTvAllowed())
    if (SettingsGate.shouldRelock(arrivingAt = target, unlocked = session.settingsUnlocked)) session.lockSettings()
    shellTab.value = target
}
