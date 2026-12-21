package app.finlet.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.finlet.core.jellyfin.JellyfinUser

/** What owns the whole screen. */
internal enum class RootLayer { PLAYER, PROOF, PIN_SETUP, SERVER_SETUP, PICKER, CONTENT }

/**
 * A session's own screens (the player, PIN setup, content) never show while
 * the app is asking who is there. Only a parent proof may cover the picker:
 * changing servers asks for one from there.
 */
internal fun rootLayer(
    playing: Boolean,
    proofPending: Boolean,
    showPinSetup: Boolean,
    showServerSetup: Boolean,
    showProfilePicker: Boolean,
    profile: JellyfinUser?,
): RootLayer {
    val inSession = profile != null && !showServerSetup && !showProfilePicker
    return when {
        playing && inSession -> RootLayer.PLAYER
        proofPending -> RootLayer.PROOF
        showPinSetup && inSession && profile?.isGrownUp == true -> RootLayer.PIN_SETUP
        showServerSetup -> RootLayer.SERVER_SETUP
        !inSession -> RootLayer.PICKER
        else -> RootLayer.CONTENT
    }
}

/** A Detail page whose title the gate hasn't judged yet. */
@Composable
internal fun DetailPending(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}
