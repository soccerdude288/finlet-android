package app.finlet.android.ui

/**
 * Pure rule for when leaving the Settings tab should close a kid's timed
 * math-gate window. Grown-ups never open that window; for kids, the tab
 * boundary is the lock (matching FinletTVSettingsGate.shouldRelock).
 */
object SettingsGate {
    fun shouldRelock(arrivingAt: ShellTab, unlocked: Boolean): Boolean =
        unlocked && arrivingAt != ShellTab.SETTINGS
}
