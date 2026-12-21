package app.finlet.android.ui.detail

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import app.finlet.android.ui.stopAtRowEnd

/** How far to scroll so a focused control, with room around it, is on screen. */
internal object DetailScroll {
    fun distance(offset: Float, size: Float, container: Float, lead: Float, trail: Float): Float = when {
        offset - lead < 0f -> offset - lead
        offset + size + trail > container -> offset + size + trail - container
        else -> 0f
    }
}

/**
 * The page's vertical scroll. The Android TV default pivots every focused
 * control to 30 % of the screen, which pushed the title off the top when Play
 * took focus. Here the page moves only when it must, leaving room for a row's
 * title above and its captions below, and anything in the hero means the top.
 */
@OptIn(ExperimentalFoundationApi::class)
@Stable
internal class DetailScrollSpec(
    private val list: LazyListState,
    private val lead: Float,
    private val trail: Float,
) : BringIntoViewSpec {
    var heroFocused = false

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        if (heroFocused && list.firstVisibleItemIndex == 0) {
            -list.firstVisibleItemScrollOffset.toFloat()
        } else {
            DetailScroll.distance(offset, size, containerSize, lead, trail)
        }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun WithScrollSpec(spec: BringIntoViewSpec, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

/** Scrolls only as far as needed; for the row of buttons. */
@OptIn(ExperimentalFoundationApi::class)
internal object MinimalScroll : BringIntoViewSpec

/**
 * Up or Down into a row lands on [target], not on whatever sits nearest. A
 * direct request (coming back to a card) passes through untouched.
 */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.rowEntry(target: () -> FocusRequester?): Modifier = this
    .stopAtRowEnd()
    .focusProperties {
        onEnter = {
            if (requestedFocusDirection == FocusDirection.Down || requestedFocusDirection == FocusDirection.Up) {
                // A card scrolled out of the lazy row has nothing to focus;
                // the nearest one is then the right answer.
                target()?.let { runCatching { it.requestFocus() } }
            }
        }
    }
    .focusGroup()
