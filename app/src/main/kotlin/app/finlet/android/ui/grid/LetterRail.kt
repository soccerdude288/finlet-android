package app.finlet.android.ui.grid

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.core.library.GridLetterEntry

/**
 * The A–Z rail beside a name-ordered grid: one compact key per letter present.
 * Right off the last column lands on the letter being browsed
 * ([currentLetter]); Left goes back to the posters; OK jumps.
 *
 * Plain focusable boxes rather than tv-material surfaces: up to 27 of them
 * sit beside the grid for as long as it scrolls.
 */
@Composable
internal fun LetterRail(
    entries: List<GridLetterEntry>,
    currentLetter: () -> String?,
    onSelect: (GridLetterEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val requesters = remember(entries) { entries.associate { it.letter to FocusRequester() } }
    Column(
        modifier = modifier
            .width(RAIL_WIDTH)
            .fillMaxHeight()
            .focusProperties { onEnter = { currentLetter()?.let(requesters::get)?.requestFocus() } }
            .focusGroup(),
        verticalArrangement = Arrangement.Center,
    ) {
        entries.forEach { entry ->
            LetterKey(
                entry = entry,
                onSelect = { onSelect(entry) },
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightIn(max = 24.dp)
                    .focusRequester(requesters.getValue(entry.letter)),
            )
        }
    }
}

internal val RAIL_WIDTH = 32.dp

@Composable
private fun LetterKey(entry: GridLetterEntry, onSelect: () -> Unit, modifier: Modifier) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = null, indication = null, onClick = onSelect)
            .semantics { contentDescription = "Jump to ${entry.letter}" }
            .background(
                if (focused) MaterialTheme.colorScheme.inverseSurface else androidx.compose.ui.graphics.Color.Transparent,
                CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            entry.letter,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = if (focused) {
                MaterialTheme.colorScheme.inverseOnSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}
