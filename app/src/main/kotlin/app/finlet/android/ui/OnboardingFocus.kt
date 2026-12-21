package app.finlet.android.ui

/**
 * Identifies the control in the profile picker that opened a sign-in
 * sub-screen (Quick Connect, password, PIN, kid gate, or manual sign-in)
 * so Back / Cancel returns focus to the same control.
 */
sealed interface PickerFocusTarget {
    data class Profile(val userId: String) : PickerFocusTarget
    data object AddAccount : PickerFocusTarget
    data object QuickConnect : PickerFocusTarget

    fun toSavedKey(): String = when (this) {
        is Profile -> "profile:$userId"
        AddAccount -> "add"
        QuickConnect -> "quick_connect"
    }

    companion object {
        fun fromSavedKey(key: String?): PickerFocusTarget? = when {
            key == null -> null
            key == "add" -> AddAccount
            key == "quick_connect" -> QuickConnect
            key.startsWith("profile:") -> {
                val id = key.removePrefix("profile:")
                if (id.isNotEmpty()) Profile(id) else null
            }
            else -> null
        }

        /**
         * Resolves which picker control receives focus when the picker is shown.
         * Prefers the control that opened the last sub-screen if still present;
         * otherwise falls back to the currently signed-in profile, the first
         * profile, or Add account when the user list is empty.
         */
        fun resolve(
            saved: PickerFocusTarget?,
            userIds: List<String>,
            currentProfileId: String?,
            quickConnectAvailable: Boolean,
        ): PickerFocusTarget {
            when (saved) {
                is Profile -> if (saved.userId in userIds) return saved
                AddAccount -> return AddAccount
                QuickConnect -> if (quickConnectAvailable) return QuickConnect
                null -> {}
            }
            val current = currentProfileId?.takeIf { it in userIds }
            return when {
                current != null -> Profile(current)
                userIds.isNotEmpty() -> Profile(userIds.first())
                else -> AddAccount
            }
        }
    }
}
