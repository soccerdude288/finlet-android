package app.finlet.android.ui.store

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.android.AppViewModel
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.LocalCardSaves
import app.finlet.android.ui.needsServer
import app.finlet.core.library.GridCardState
import app.finlet.core.store.SectionStop
import app.finlet.core.store.StoreAction
import app.finlet.core.store.StoreMode
import app.finlet.core.store.StorePalette

/** The shop's own colours, for what is drawn over it. */
internal object StoreInk {
    val Night = Color(0xFF0C0710)
    val Panel = Color(0xF21A1220)
    val Cream = Color(0xFFFFF4E0)
    val Dim = Color(0xFFCDBFCB)
    val Glow = Color(0xFFFFC46B)
    val Rail = Color(0x33FFF4E0)
}

private fun signColor(section: app.finlet.core.store.StoreSection): Color =
    Color(0xFF000000.toInt() or StorePalette.sign(section))

/** A gradient from start to end, whichever side that is. */
@Composable
private fun towardsEnd(vararg stops: Pair<Float, Color>): Brush = Brush.horizontalGradient(
    *if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
        stops.map { (at, color) -> (1f - at) to color }.reversed().toTypedArray()
    } else {
        stops
    },
)

/** Everything drawn over the shop: nothing here takes focus, the remote belongs to the store. */
@Composable
internal fun BoxScope.StoreHud(
    content: StoreContent,
    viewModel: AppViewModel,
    hud: StoreHudState,
    hints: StoreHints,
    offline: Boolean,
) {
    if (!hud.lit) return
    // Panels slide in from the edge they stand at.
    val end = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val walking = hud.mode == StoreMode.WALK || hud.mode == StoreMode.BROWSE
    AnimatedVisibility(walking || hud.mode == StoreMode.TRAVEL, Modifier.fillMaxSize(), fadeIn(), fadeOut()) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(170.dp)
                    .background(Brush.verticalGradient(0f to Color.Transparent, 0.62f to Color(0xC20C0710), 1f to Color(0xE80C0710))),
            )
            SectionChip(content, hud)
            TitleLine(content, viewModel, hud)
            HintBar(hints, hud, Modifier.align(Alignment.BottomEnd))
        }
    }
    AnimatedVisibility(
        hud.mode == StoreMode.INSPECT,
        Modifier.align(Alignment.CenterEnd),
        fadeIn(tween(220, delayMillis = 120)) + slideInHorizontally(tween(260, delayMillis = 80)) { end * it / 8 },
        fadeOut(tween(140)),
    ) {
        ActionPanel(content, viewModel, hud, hints, offline)
    }
    AnimatedVisibility(
        hud.mode == StoreMode.DIRECTORY,
        Modifier.align(Alignment.CenterStart),
        fadeIn(tween(160)) + slideInHorizontally(tween(220)) { -end * it / 6 },
        fadeOut(tween(120)) + slideOutHorizontally(tween(160)) { -end * it / 6 },
    ) {
        SectionDirectory(content, hud)
    }
    if (offline) {
        Text(
            StoreRowWords.offlineNote(LocalCardSaves.current.hasAny),
            style = MaterialTheme.typography.labelLarge,
            color = StoreInk.Cream,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = Dimens.SafeHorizontal, top = Dimens.SafeVertical)
                .background(StoreInk.Panel, RoundedCornerShape(12.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun SectionChip(content: StoreContent, hud: StoreHudState) {
    var section by remember { mutableStateOf(content.store.sectionOf(hud.slot)) }
    val here = content.store.sectionOf(hud.slot)
    // Between two shelves nothing is in front: the name of the last one stands.
    LaunchedEffect(here) { if (here != null) section = here }
    val shown = section ?: return
    Row(
        Modifier.padding(start = Dimens.SafeHorizontal, top = Dimens.SafeVertical),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedContent(shown, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) }, label = "section") { s ->
            Row(
                Modifier.background(StoreInk.Panel, RoundedCornerShape(50)).padding(start = 12.dp, end = 18.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.size(12.dp).background(signColor(s), RoundedCornerShape(3.dp)))
                Text(s.displayName, style = MaterialTheme.typography.titleMedium, color = StoreInk.Cream)
            }
        }
    }
}

@Composable
private fun BoxScope.TitleLine(content: StoreContent, viewModel: AppViewModel, hud: StoreHudState) {
    val starting by viewModel.videoStore.starting.collectAsStateWithLifecycle()
    val travelling = hud.mode == StoreMode.TRAVEL
    val item = content.item(hud.slot)
    val title = when {
        travelling -> hud.destination?.let { "On the way to $it" }
        else -> item?.name
    } ?: return
    Column(
        Modifier
            .align(Alignment.BottomStart)
            .padding(start = Dimens.SafeHorizontal, bottom = Dimens.SafeVertical)
            .widthIn(max = 470.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            color = StoreInk.Cream,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val meta = when {
            travelling -> "OK to hurry, any arrow to stop here"
            starting != null -> "Starting…"
            else -> remember(item) { item?.let { StoreFacts.of(it).meta } }
        }
        if (!meta.isNullOrEmpty()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = StoreInk.Dim, maxLines = 1)
    }
}

@Composable
private fun HintBar(hints: StoreHints, hud: StoreHudState, modifier: Modifier) {
    val shown = hints.shown(hud.mode).filter { it != StoreHint.LOOK || hud.slot >= 0 }
    Row(
        modifier.padding(end = Dimens.SafeHorizontal, bottom = Dimens.SafeVertical + 4.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (hint in StoreHint.entries) {
            AnimatedVisibility(hint in shown, enter = fadeIn(tween(250)), exit = fadeOut(tween(600))) { HintKey(hint) }
        }
    }
}

@Composable
private fun HintKey(hint: StoreHint) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            hint.key,
            style = MaterialTheme.typography.labelMedium,
            color = StoreInk.Cream,
            modifier = Modifier
                .border(1.dp, Color(0x99FFF4E0), RoundedCornerShape(6.dp))
                .background(Color(0x990C0710), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
        )
        Text(hint.label, style = MaterialTheme.typography.labelLarge, color = StoreInk.Cream)
    }
}

@Composable
private fun ActionPanel(content: StoreContent, viewModel: AppViewModel, hud: StoreHudState, hints: StoreHints, offline: Boolean) {
    // Keeps its words while it fades away.
    var slot by remember { mutableStateOf(hud.slot) }
    if (hud.mode == StoreMode.INSPECT && hud.slot >= 0) slot = hud.slot
    val item = content.item(slot) ?: return
    val facts = remember(item) { StoreFacts.of(item) }
    val resume by viewModel.resumeStates.collectAsStateWithLifecycle()
    val starting by viewModel.videoStore.starting.collectAsStateWithLifecycle()
    val fraction = resume[item.id]?.fraction ?: GridCardState.resumeFraction(item)
    val section = content.store.sectionOf(slot)
    Column(
        Modifier
            .fillMaxHeight()
            .width(540.dp)
            .background(towardsEnd(0f to Color.Transparent, 0.22f to Color(0xD60C0710), 1f to Color(0xE60C0710)))
            .padding(start = 110.dp, end = Dimens.SafeHorizontal),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        if (section != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(10.dp).background(signColor(section), RoundedCornerShape(3.dp)))
                Text(section.displayName, style = MaterialTheme.typography.labelLarge, color = StoreInk.Dim)
            }
        }
        Text(
            item.name,
            style = MaterialTheme.typography.headlineLarge,
            color = StoreInk.Cream,
            fontWeight = FontWeight.SemiBold,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (facts.meta.isNotEmpty()) Text(facts.meta, style = MaterialTheme.typography.titleMedium, color = StoreInk.Cream)
        if (facts.genres.isNotEmpty()) Text(facts.genres, style = MaterialTheme.typography.bodyLarge, color = StoreInk.Dim)
        if (GridCardState.isPlayed(item)) Text("Watched", style = MaterialTheme.typography.bodyMedium, color = StoreInk.Dim)
        Spacer(Modifier.height(10.dp))
        ActionButton(
            label = when {
                starting != null -> "Starting…"
                (fraction ?: 0.0) > 0.01 -> "Resume"
                else -> "Play"
            },
            icon = Icons.Filled.PlayArrow,
            selected = hud.action == StoreAction.PLAY,
            dimmed = needsServer(item, offline),
            progress = fraction,
        )
        ActionButton("Details", Icons.Filled.Info, hud.action == StoreAction.DETAILS)
        Spacer(Modifier.height(10.dp))
        val shown = hints.shown(StoreMode.INSPECT)
        Row(Modifier.heightIn(min = 28.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            for (hint in StoreHint.entries) {
                AnimatedVisibility(hint in shown, enter = fadeIn(), exit = fadeOut(tween(600))) { HintKey(hint) }
            }
        }
    }
}

/** Looks like a focused button when [selected]; the controller, not the focus engine, moves it. */
@Composable
private fun ActionButton(label: String, icon: ImageVector, selected: Boolean, dimmed: Boolean = false, progress: Double? = null) {
    val ink = if (selected) Color(0xFF1A1220) else StoreInk.Cream
    Box(
        Modifier
            .width(240.dp)
            .clip(RoundedCornerShape(50))
            .background(if (selected) StoreInk.Cream else StoreInk.Rail),
    ) {
        Row(
            Modifier.padding(horizontal = 20.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(icon, contentDescription = null, tint = if (dimmed) ink.copy(alpha = 0.5f) else ink, modifier = Modifier.size(22.dp))
            Text(label, style = MaterialTheme.typography.titleMedium, color = if (dimmed) ink.copy(alpha = 0.5f) else ink)
        }
        if (progress != null && progress > 0.01) {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(progress.toFloat().coerceIn(0f, 1f))
                    .height(4.dp)
                    .background(StoreInk.Glow),
            )
        }
    }
}

@Composable
private fun SectionDirectory(content: StoreContent, hud: StoreHudState) {
    val stops = content.store.directory
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (hud.directoryIndex - 3).coerceAtLeast(0))
    LaunchedEffect(hud.directoryIndex) {
        val info = list.layoutInfo
        val row = info.visibleItemsInfo.firstOrNull { it.index == hud.directoryIndex }
        val cut = row == null || row.offset < 0 || row.offset + row.size > info.viewportEndOffset
        if (info.visibleItemsInfo.isNotEmpty() && cut) list.animateScrollToItem((hud.directoryIndex - 3).coerceAtLeast(0))
    }
    Column(
        Modifier
            .fillMaxHeight()
            .width(380.dp)
            .background(towardsEnd(0f to Color(0xFA0C0710), 0.86f to Color(0xF00C0710), 1f to Color.Transparent))
            .padding(start = Dimens.SafeHorizontal, top = Dimens.SafeVertical, bottom = Dimens.SafeVertical, end = 40.dp),
    ) {
        Text("Sections", style = MaterialTheme.typography.headlineSmall, color = StoreInk.Cream)
        Text(
            "OK walks you there",
            style = MaterialTheme.typography.bodyMedium,
            color = StoreInk.Dim,
            modifier = Modifier.padding(bottom = 14.dp),
        )
        LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(4.dp), userScrollEnabled = false) {
            itemsIndexed(stops, key = { _, s -> s.section.name }) { i, stop -> DirectoryRow(stop, i == hud.directoryIndex) }
        }
    }
}

@Composable
private fun DirectoryRow(stop: SectionStop, selected: Boolean) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) StoreInk.Cream else Color.Transparent, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(width = 6.dp, height = 22.dp).background(signColor(stop.section), RoundedCornerShape(3.dp)))
        Column(Modifier.weight(1f)) {
            Text(
                stop.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (selected) Color(0xFF1A1220) else StoreInk.Cream,
                maxLines = 1,
            )
            if (stop.includes.isNotEmpty()) {
                Text(
                    "with " + stop.includes.joinToString(", ") { it.displayName },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) Color(0xFF4A3A50) else StoreInk.Dim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            "${stop.count}",
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) Color(0xFF4A3A50) else StoreInk.Dim,
        )
    }
}
