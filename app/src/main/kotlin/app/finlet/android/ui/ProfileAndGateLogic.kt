package app.finlet.android.ui

import app.finlet.core.jellyfin.JellyfinUser
import kotlin.math.ceil

/**
 * Pure presentation and accessibility rules for `ProfilesScreen`,
 * `WhoIsWatching`, `PasswordSignIn`, and `QuickConnectPanel` (port of
 * FinletTV `FinletTVProfilePicker`).
 */
object ProfilePickerLogic {
    /**
     * A lock badge warns a kid before they press a tile. The currently active
     * profile never shows one: re-entering the profile you are in asks nothing.
     */
    fun isLockedBadgeShown(
        user: JellyfinUser,
        lockedProfileIds: Set<String>,
        currentProfileId: String?,
    ): Boolean {
        if (user.id == currentProfileId) return false
        return user.isGrownUp || user.id in lockedProfileIds
    }

    fun tileAccessibilityLabel(name: String, locked: Boolean, isActive: Boolean): String = when {
        isActive -> "$name, watching now"
        locked -> "$name, locked"
        else -> name
    }

    /**
     * Suppresses the picker banner while a gate overlay is up, and replaces
     * raw auth errors with reachability copy while offline so a dead server
     * never blames the user's password.
     */
    fun displayedAuthError(
        storeError: String?,
        offline: Boolean,
        overlayUp: Boolean,
    ): String? {
        if (overlayUp || storeError.isNullOrBlank()) return null
        if (offline) return "Couldn't reach the server. Check the address and try again."
        return storeError
    }

    fun emptyUsersTitle(offline: Boolean): String =
        if (offline) "Can't reach the server" else "No profiles to show"

    fun emptyUsersHint(offline: Boolean): String =
        if (offline) {
            "Check the address under Change server, then try again."
        } else {
            "This server hides its accounts. Sign in with a name and password instead."
        }

    fun quickConnectCodeAccessibilityLabel(code: String): String =
        "Your Quick Connect code is ${code.map(Char::toString).joinToString(" ")}"
}

/**
 * Pure lockout formatting, spoken-math, and PIN-progress rules for
 * `ParentProof`, `MathGate`, `PinEntry`, and `PinSetupScreen` (port of
 * FinletTV `FinletTVParentGate` and `FinletTVPINSetup`).
 */
object ParentGateLogic {
    const val PARENT_PIN_LENGTH = 4

    /** Rounds remaining milliseconds up to whole seconds and formats m:ss. */
    fun lockoutText(remainingMillis: Long): String {
        val totalSeconds = if (remainingMillis <= 0L) 0L else ceil(remainingMillis / 1000.0).toLong()
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return "%d:%02d".format(minutes, seconds)
    }

    /** Replaces math symbols with words TalkBack speaks reliably. */
    fun spokenMath(question: String): String = question
        .replace("×", " times ")
        .replace("*", " times ")
        .replace("−", " minus ")
        .replace("-", " minus ")
        .replace("+", " plus ")
        .replace(Regex("\\s+"), " ")
        .trim()

    fun mathAccessibilityLabel(question: String, typed: String): String =
        "${spokenMath(question)} equals ${typed.ifEmpty { "nothing typed yet" }}"

    fun dotsAccessibilityLabel(step: String, count: Int, length: Int = PARENT_PIN_LENGTH): String =
        "$step, $count of $length digits"

    fun pinSetupDotsLabel(confirming: Boolean, count: Int, length: Int = PARENT_PIN_LENGTH): String =
        dotsAccessibilityLabel(if (confirming) "Confirm PIN" else "New PIN", count, length)

    fun progressAnnouncement(entry: String, maxLength: Int, masked: Boolean): String? {
        if (entry.isEmpty()) return null
        return if (masked) "${entry.length} of $maxLength digits" else entry
    }

    fun isCompletePin(entry: String, length: Int = PARENT_PIN_LENGTH): Boolean =
        entry.length == length && entry.all { it.isDigit() }
}
