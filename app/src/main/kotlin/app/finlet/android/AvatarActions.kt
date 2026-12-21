package app.finlet.android

import androidx.lifecycle.viewModelScope
import app.finlet.core.avatar.AvatarIcon
import app.finlet.core.jellyfin.JellyfinUser
import kotlinx.coroutines.launch

/**
 * The profile whose picture [profileId] may choose right now: one's own is
 * free, a kid's takes the Settings window it was opened from. Asked again at
 * every draw and every pick, so a picker never outlives what opened it.
 */
fun AppViewModel.avatarTarget(profileId: String?): JellyfinUser? {
    val me = session.profile.value ?: return null
    return when {
        !session.sessionOnScreen || profileId == null -> null
        profileId == me.id -> me
        session.settingsAccessGranted -> session.users.value.firstOrNull { it.id == profileId && !it.isGrownUp }
        else -> null
    }
}

/** A kid's picker is opened from inside a parent proof; see SettingsScreen. */
fun AppViewModel.openAvatarPicker(profileId: String) {
    avatarPickerFor.value = profileId.takeIf { avatarTarget(it) != null }
}

fun AppViewModel.closeAvatarPicker() {
    avatarPickerFor.value = null
}

fun AppViewModel.pickAvatar(icon: AvatarIcon, profileId: String) {
    val target = avatarTarget(profileId) ?: return
    val asProfile = session.profile.value?.id
    avatars.pickIcon(
        icon = icon,
        userId = target.id,
        activeProfile = session.profile.value,
        activeServerId = session.activeServerId.value,
        scope = viewModelScope,
        onUnsent = {
            if (session.profile.value?.id == asProfile) {
                error.value = "The picture is saved on this TV. The server will get it later."
            }
        },
    )
}

/** Pictures chosen on other devices, for every profile this TV can ask about. */
fun AppViewModel.syncAvatars() {
    viewModelScope.launch {
        avatars.syncAllFromServer(
            activeProfile = session.profile.value,
            users = session.users.value,
            activeServerId = session.activeServerId.value,
            offline = session.offline,
        )
    }
}
