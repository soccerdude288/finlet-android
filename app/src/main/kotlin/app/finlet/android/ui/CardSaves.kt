package app.finlet.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import app.finlet.android.AppViewModel
import app.finlet.android.download.SaveMark
import app.finlet.android.download.SaveProgress
import app.finlet.android.download.SavedIndex
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import java.io.File

/**
 * What every card needs to know about saving, for the active profile. Reading
 * one title's mark recomposes when that mark changes; progress is read where
 * it is drawn, and recomposes nothing.
 */
@Stable
class CardSaves(
    private val index: State<SavedIndex>,
    private val progress: State<Map<String, SaveProgress>>,
    private val away: State<Boolean>,
    private val artwork: (MediaItem, ImageKind) -> File?,
) {
    /** No server to ask. */
    val offline: Boolean get() = away.value

    fun mark(id: String): SaveMark? = index.value.marks[id]

    /** 0..1 of an unfinished save. Read it while drawing. */
    fun progressOf(id: String): Float = progress.value[id]?.fraction ?: 0f

    /** Bytes of it so far. Read it where nothing but its text recomposes. */
    fun writtenOf(id: String): Long = progress.value[id]?.written ?: 0L

    /** Opening or playing [id] with no server leads to something saved. */
    fun plays(id: String): Boolean = id in index.value.playable

    val hasAny: Boolean get() = index.value.playable.isNotEmpty()

    fun art(item: MediaItem, kinds: List<ImageKind>): File? = kinds.firstNotNullOfOrNull { artwork(item, it) }

    companion object {
        val None = CardSaves(
            mutableStateOf(SavedIndex()), mutableStateOf(emptyMap()), mutableStateOf(false),
        ) { _, _ -> null }
    }
}

val LocalCardSaves = staticCompositionLocalOf { CardSaves.None }

@Composable
internal fun ProvideCardSaves(viewModel: AppViewModel, offline: Boolean, content: @Composable () -> Unit) {
    val index = viewModel.savedShelf.index.collectAsStateWithLifecycle()
    val progress = viewModel.savedShelf.progress.collectAsStateWithLifecycle()
    val away = rememberUpdatedState(offline)
    val saves = remember(viewModel) { CardSaves(index, progress, away, viewModel.downloads::artwork) }
    CompositionLocalProvider(LocalCardSaves provides saves, content = content)
}

/** Dimmed: offline, and nothing of it on this TV. */
@Composable
internal fun needsServer(item: MediaItem, offline: Boolean): Boolean {
    if (!offline) return false
    val saves = LocalCardSaves.current
    val plays by remember(saves, item.id) { derivedStateOf { saves.plays(item.id) } }
    return !plays
}

@Composable
internal fun saveMarkOf(id: String): SaveMark? {
    val saves = LocalCardSaves.current
    val mark by remember(saves, id) { derivedStateOf { saves.mark(id) } }
    return mark
}

// —— Saved pictures ——

internal val PosterArt = listOf(ImageKind.PRIMARY)
internal val HeroArt = listOf(ImageKind.BACKDROP, ImageKind.THUMB, ImageKind.PRIMARY)
internal val LogoArt = listOf(ImageKind.LOGO)

/** An episode's still is its Primary; anything else has wide pictures of its own. */
internal fun wideArt(item: MediaItem): List<ImageKind> =
    if (item.type == JellyfinItemType.EPISODE) EpisodeArt else WideArt

private val EpisodeArt = listOf(ImageKind.PRIMARY, ImageKind.THUMB, ImageKind.BACKDROP)
private val WideArt = listOf(ImageKind.THUMB, ImageKind.BACKDROP, ImageKind.PRIMARY)

/** The picture saved with [item], while there is no server to give one. */
@Composable
internal fun rememberSavedArt(item: MediaItem, kinds: List<ImageKind>): File? {
    val saves = LocalCardSaves.current
    val offline = saves.offline
    return remember(saves, offline, item.id, kinds) { if (offline) saves.art(item, kinds) else null }
}

// —— Badge ——

internal fun SaveMark.icon(): ImageVector = when (this) {
    SaveMark.SAVED, SaveMark.SOME_SAVED -> FinletIcons.DownloadDone
    SaveMark.SAVING, SaveMark.WAITING -> FinletIcons.Download
    SaveMark.PAUSED -> FinletIcons.Pause
    SaveMark.FAILED -> Icons.Filled.Warning
}

/** Saved, or how far along. Top left: watched and NEW have the other corner. */
@Composable
internal fun BoxScope.SaveBadge(id: String, mark: SaveMark) {
    Box(
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(8.dp)
            .size(24.dp)
            .background(Color.Black.copy(alpha = 0.7f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (mark == SaveMark.SAVING || mark == SaveMark.PAUSED) SaveRing(id, Color.White, Modifier.fillMaxSize())
        Icon(
            mark.icon(),
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = if (mark == SaveMark.FAILED) MaterialTheme.colorScheme.error else Color.White,
        )
    }
}

/** How far along a save is. Reads the progress in the draw phase only. */
@Composable
internal fun SaveRing(id: String, color: Color, modifier: Modifier = Modifier) {
    val saves = LocalCardSaves.current
    Canvas(modifier) {
        val width = 2.dp.toPx()
        val inset = width / 2 + 1.dp.toPx()
        val area = Size(size.width - inset * 2, size.height - inset * 2)
        val stroke = Stroke(width, cap = StrokeCap.Round)
        drawArc(color.copy(alpha = 0.3f), 0f, 360f, false, Offset(inset, inset), area, style = stroke)
        val sweep = 360f * saves.progressOf(id).coerceIn(0f, 1f)
        if (sweep > 0f) drawArc(color, -90f, sweep, false, Offset(inset, inset), area, style = stroke)
    }
}
