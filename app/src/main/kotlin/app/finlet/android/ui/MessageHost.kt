package app.finlet.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.android.Announcer
import app.finlet.android.AppViewModel
import app.finlet.android.messageShown
import app.finlet.android.messageToShow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

private const val MESSAGE_MILLIS = 6_000L

/** How long an announcement can be found by touch or swipe after it is said. */
private const val SPOKEN_MILLIS = 4_000L

/** Compose sends accessibility changes every 100 ms; the same words again need a gap. */
private const val REPEAT_GAP_MILLIS = 250L

/**
 * What just went wrong, over whatever screen is up: a play that wouldn't
 * start, a heart or watched mark the server refused. Said once, at the foot of
 * the screen and to TalkBack, and then dropped.
 *
 * While [covered] (the player says its own, the profile picker belongs to
 * nobody yet) it is not drawn, but its time still runs: it must not turn up
 * at the end of a film. What [Announcer] says is spoken wherever it is said,
 * the player included, and never drawn.
 */
@Composable
internal fun MessageHost(viewModel: AppViewModel, profileId: String?, covered: Boolean) {
    val error by viewModel.error.collectAsStateWithLifecycle()
    // It may name a title, so it never carries over to another profile.
    var saidTo by remember { mutableStateOf(profileId) }
    LaunchedEffect(profileId) {
        if (saidTo != profileId) {
            viewModel.error.value?.let(viewModel::messageShown)
            saidTo = profileId
        }
    }
    val message = messageToShow(error)
    LaunchedEffect(message) {
        if (message != null) {
            delay(MESSAGE_MILLIS)
            viewModel.messageShown(message)
        }
    }
    val shown = message.takeIf { !covered && saidTo == profileId }
    val spoken = announcement(profileId)
    Box(Modifier.fillMaxSize()) {
        // Apart from the message's, so neither is said again when the other goes.
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .size(1.dp)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    if (spoken != null) contentDescription = spoken
                },
        )
        // Always there: TalkBack hears a live region change, not one appear.
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = Dimens.SafeVertical)
                .defaultMinSize(1.dp, 1.dp)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    if (shown != null) contentDescription = shown
                },
        ) {
            if (shown != null) {
                Text(
                    shown,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    modifier = Modifier
                        .widthIn(max = 640.dp)
                        .background(MaterialTheme.colorScheme.inverseSurface, RoundedCornerShape(14.dp))
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                        .clearAndSetSemantics {},
                )
            }
        }
    }
}

/** What [Announcer] last said, for as long as it takes to hear. Newest wins. */
@Composable
private fun announcement(profileId: String?): String? {
    // An announcement may name a title: it goes with the profile it was for.
    var spoken by remember(profileId) { mutableStateOf<String?>(null) }
    LaunchedEffect(profileId) {
        Announcer.events.collectLatest { text ->
            if (spoken != null) {
                spoken = null
                delay(REPEAT_GAP_MILLIS)
            }
            spoken = text
            delay(SPOKEN_MILLIS)
            spoken = null
        }
    }
    return spoken
}
