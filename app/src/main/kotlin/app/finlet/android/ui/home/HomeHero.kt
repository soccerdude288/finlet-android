package app.finlet.android.ui.home

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import app.finlet.android.AppGraph
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.FinletIcons
import app.finlet.android.ui.HeroArt
import app.finlet.android.ui.LogoArt
import app.finlet.android.ui.UiMemory
import app.finlet.android.ui.heroImageUrl
import app.finlet.android.ui.needsServer
import app.finlet.android.ui.rememberBlurHashPainter
import app.finlet.android.ui.rememberSavedArt
import app.finlet.android.ui.restorableFocus
import app.finlet.core.jellyfin.ImageKind
import app.finlet.core.jellyfin.MediaItem
import coil.compose.AsyncImage
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.delay

/** The billboard's own height: the first shelf's cards peek in under it. */
internal val HeroHeight = 356.dp

/** The art runs on behind the first shelf's title, fading into the page. */
private val HeroArtHeight = 430.dp
private val HeroLogoHeight = 84.dp
private val HeroLogoWidth = 360.dp

/** Full width on a 1080p UI. Never more: the Sony's GPU pays for each pixel. */
private const val HERO_ART_WIDTH = 1920
private const val HERO_LOGO_PX = 720

private const val DISSOLVE_MILLIS = 350
private const val COPY_OUT_MILLIS = 180
private const val COPY_IN_MILLIS = 220

/**
 * Home's full-bleed billboard. The featured titles take turns, but only while
 * a billboard button has focus: nothing moves under someone reading a shelf,
 * and no art is fetched for a billboard nobody is looking at.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun HomeHero(
    items: List<MediaItem>,
    memory: UiMemory,
    offline: Boolean,
    showSurpriseMe: Boolean,
    /** Something to surprise with: the server, or anything saved. */
    canSurprise: Boolean,
    resumeFraction: (MediaItem) -> Double?,
    onPlay: (MediaItem) -> Unit,
    onOpen: (MediaItem) -> Unit,
    onSurpriseMe: () -> Unit,
    prefetch: (List<String?>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val home = memory.home
    var slideId by remember { mutableStateOf(home.heroId) }
    val index = items.indexOfFirst { it.id == slideId }.coerceAtLeast(0)
    val item = items[index]
    val reduceMotion = rememberReduceMotion()

    HeroRotation(items, memory) {
        slideId = items[HomeFeatured.next(after = index, count = items.size)].id
        home.heroId = slideId
    }
    // Warm the next slide, so the dissolve never shows a blur.
    LaunchedEffect(item.id, items, offline) {
        if (offline) return@LaunchedEffect
        val next = items[HomeFeatured.next(after = index, count = items.size)]
        if (next.id != item.id) prefetch(heroImageUrls(next))
    }

    // The words hand over in turn: old ones out, then the new ones in. The
    // buttons act on what is written above them.
    var shown by remember { mutableStateOf(item) }
    val copyAlpha = remember { Animatable(1f) }
    LaunchedEffect(item.id) {
        if (reduceMotion) {
            shown = item
            copyAlpha.snapTo(1f)
            return@LaunchedEffect
        }
        if (shown.id != item.id) copyAlpha.animateTo(0f, tween(COPY_OUT_MILLIS))
        shown = item
        copyAlpha.animateTo(1f, tween(COPY_IN_MILLIS))
    }
    // The same slide, refreshed, or one the new list no longer has.
    val written = items.firstOrNull { it.id == shown.id } ?: item

    Box(modifier.fillMaxWidth().height(HeroHeight)) {
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .wrapContentHeight(Alignment.Top, unbounded = true)
                .height(HeroArtHeight)
                .clearAndSetSemantics {},
        ) {
            HeroArt(item, reduceMotion)
            HeroScrim()
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = Dimens.SafeHorizontal, end = Dimens.SafeHorizontal, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val meta = rememberMetaLine(written)
            Column(
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .graphicsLayer {
                        alpha = copyAlpha.value
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HeroTitle(written, offline)
                if (meta.isNotEmpty()) {
                    Text(meta, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                HeroCopy.blurb(written)?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            HeroButtons(
                item = written,
                meta = meta,
                memory = memory,
                // Offline a saved title plays, and a series with a saved episode.
                canPlay = !needsServer(written, offline),
                canSurprise = canSurprise,
                resuming = (resumeFraction(written) ?: 0.0) > 0.01,
                showSurpriseMe = showSurpriseMe,
                onPlay = { onPlay(written) },
                onOpen = { onOpen(written) },
                onSurpriseMe = onSurpriseMe,
            )
            PageDots(count = items.size, current = index)
        }
    }
}

/** Runs [advance] every 9 s while a billboard button has focus and the app is in front. */
@Composable
private fun HeroRotation(items: List<MediaItem>, memory: UiMemory, advance: () -> Unit) {
    val currentAdvance by rememberUpdatedState(advance)
    val lifecycle = LocalLifecycleOwner.current
    // A dialog (bedtime, a card menu) takes the window's focus, not Compose's.
    val turning = memory.home.heroFocused && LocalWindowInfo.current.isWindowFocused
    val ids = remember(items) { items.map { it.id } }
    LaunchedEffect(turning, ids, lifecycle) {
        if (!turning || ids.size < 2) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(HomeFeatured.ROTATION_MILLIS)
                currentAdvance()
            }
        }
    }
}

// —— Art ——

/**
 * The backdrop. A new slide is drawn over the old one and dissolved in, so
 * there are two full-width images for [DISSOLVE_MILLIS] and one the rest of
 * the time. The alpha modulates the draw; a compositing layer this size is
 * what the Sony can't afford.
 */
@Composable
private fun HeroArt(item: MediaItem, reduceMotion: Boolean) {
    val layers = remember { mutableStateListOf(item) }
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(item.id) {
        if (layers.last().id == item.id) return@LaunchedEffect
        // A dissolve cut short ends where it was going.
        while (layers.size > 1) layers.removeAt(0)
        if (!reduceMotion) alpha.snapTo(0f)
        layers.add(item)
        if (!reduceMotion) alpha.animateTo(1f, tween(DISSOLVE_MILLIS))
        // Keyed by title, so the survivor keeps the image it already has.
        while (layers.size > 1) layers.removeAt(0)
    }
    layers.forEachIndexed { position, layer ->
        key(layer.id) {
            val blur = rememberBlurHashPainter(heroBlurHash(layer))
            val fading = position > 0
            AsyncImage(
                model = rememberSavedArt(layer, HeroArt) ?: heroBackdropUrl(layer),
                contentDescription = null,
                placeholder = blur,
                error = blur,
                fallback = blur,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        this.alpha = if (fading) alpha.value else 1f
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    },
            )
        }
    }
}

/** Shade for the bar, the words and the fade into the page: one node, and each rect only where it shows. */
@Composable
private fun HeroScrim() {
    val page = MaterialTheme.colorScheme.surface
    Spacer(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val clear = page.copy(alpha = 0f)
                val barHeight = size.height * 0.3f
                val fadeTop = size.height * 0.38f
                val sideWidth = size.width * 0.64f
                val bar = Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = 0.55f), Color.Black.copy(alpha = 0f)), endY = barHeight,
                )
                val side = Brush.horizontalGradient(
                    0f to page.copy(alpha = 0.85f), 0.48f to page.copy(alpha = 0.55f), 1f to clear, endX = sideWidth,
                )
                val fade = Brush.verticalGradient(
                    0f to clear, 0.45f to page.copy(alpha = 0.7f), 0.75f to page.copy(alpha = 0.94f), 1f to page,
                    startY = fadeTop, endY = size.height,
                )
                onDrawBehind {
                    drawRect(bar, size = Size(size.width, barHeight))
                    drawRect(side, size = Size(sideWidth, size.height))
                    drawRect(fade, topLeft = Offset(0f, fadeTop), size = Size(size.width, size.height - fadeTop))
                }
            },
    )
}

// —— Words ——

/**
 * The logo, or the title in type when there is none, it fails, or Home is
 * offline. Both sit in the same box, so nothing jumps when the logo lands.
 */
@Composable
private fun HeroTitle(item: MediaItem, offline: Boolean) {
    val url: Any? = rememberSavedArt(item, LogoArt) ?: if (offline) null else heroLogoUrl(item)
    var failed by remember(url) { mutableStateOf(false) }
    val title = HeroCopy.displayTitle(item)
    Box(Modifier.height(HeroLogoHeight), contentAlignment = Alignment.BottomStart) {
        if (url == null || failed) {
            Text(
                title,
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
        } else {
            key(url) {
                AsyncImage(
                    model = url,
                    contentDescription = title,
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.BottomStart,
                    onError = { failed = true },
                    modifier = Modifier.size(HeroLogoWidth, HeroLogoHeight).semantics { heading() },
                )
            }
        }
    }
}

/** The meta line, kept honest about "Ends at" as the clock moves. */
@Composable
private fun rememberMetaLine(item: MediaItem): String {
    val context = LocalContext.current
    val now by produceState(Instant.now(), item.id) {
        while (true) {
            value = Instant.now()
            delay(60_000)
        }
    }
    return remember(item, now) {
        HeroCopy.metaLine(item, now) { android.text.format.DateFormat.getTimeFormat(context).format(Date.from(it)) }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun HeroButtons(
    item: MediaItem,
    meta: String,
    memory: UiMemory,
    canPlay: Boolean,
    canSurprise: Boolean,
    resuming: Boolean,
    showSurpriseMe: Boolean,
    onPlay: () -> Unit,
    onOpen: () -> Unit,
    onSurpriseMe: () -> Unit,
) {
    val home = memory.home
    val entry = remember { FocusRequester() }
    val title = HeroCopy.displayTitle(item)
    DisposableEffect(Unit) { onDispose { home.heroFocused = false } }
    // A button that turns disabled drops its focus; More Info stands in for
    // Play then. Asked while composing, before the focus is gone.
    val dropsFocus = remember(canPlay, canSurprise) {
        Snapshot.withoutReadObservation {
            home.heroFocused && when (memory.homeFocus.lastKey) {
                HomeFocus.MORE_INFO -> false
                HomeFocus.SURPRISE -> !canSurprise
                else -> !canPlay
            }
        }
    }
    LaunchedEffect(dropsFocus) { if (dropsFocus) memory.homeFocus.focus(HomeFocus.PLAY) }
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .padding(top = 2.dp)
            .onFocusChanged { home.heroFocused = it.hasFocus }
            // The D-pad always enters on Play, whatever is nearest; focus put
            // back by the app goes where it was.
            .focusProperties {
                onEnter = {
                    if (requestedFocusDirection in dpadDirections) entry.requestFocus()
                }
            }
            .focusGroup(),
    ) {
        val label = if (resuming) "Resume" else "Play"
        Button(
            onClick = onPlay,
            enabled = canPlay,
            modifier = Modifier
                .then(if (canPlay) Modifier.focusRequester(entry).restorableFocus(memory.homeFocus, HomeFocus.PLAY) else Modifier)
                .semantics {
                    contentDescription = "$label $title"
                    if (meta.isNotEmpty()) stateDescription = meta
                },
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(label, Modifier.padding(start = 8.dp))
        }
        OutlinedButton(
            onClick = onOpen,
            modifier = Modifier
                .then(
                    if (canPlay) Modifier else Modifier.focusRequester(entry).restorableFocus(memory.homeFocus, HomeFocus.PLAY),
                )
                .restorableFocus(memory.homeFocus, HomeFocus.MORE_INFO)
                .semantics { contentDescription = "More info about $title" },
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("More info", Modifier.padding(start = 8.dp))
        }
        if (showSurpriseMe) {
            OutlinedButton(
                onClick = onSurpriseMe,
                enabled = canSurprise,
                modifier = Modifier.restorableFocus(memory.homeFocus, HomeFocus.SURPRISE),
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            ) {
                Icon(FinletIcons.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("Surprise me", Modifier.padding(start = 8.dp))
            }
        }
    }
}

private val dpadDirections =
    listOf(FocusDirection.Up, FocusDirection.Down, FocusDirection.Left, FocusDirection.Right)

@Composable
private fun PageDots(count: Int, current: Int) {
    if (count < 2) return
    val color = MaterialTheme.colorScheme.onSurface
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(top = 2.dp).clearAndSetSemantics {},
    ) {
        repeat(count) { dot ->
            val on = dot == current
            Box(
                Modifier
                    .height(5.dp)
                    .width(if (on) 14.dp else 5.dp)
                    .background(color.copy(alpha = if (on) 0.95f else 0.35f), CircleShape),
            )
        }
    }
}

// —— Artwork ——

/** What a slide needs: its backdrop and logo. */
internal fun heroImageUrls(item: MediaItem): List<String?> = listOf(heroBackdropUrl(item), heroLogoUrl(item))

/** Its own backdrop, else its series', else the old ladder. */
private fun heroBackdropUrl(item: MediaItem): String? {
    val source = item.backdropImageSource ?: return heroImageUrl(item, maxWidth = HERO_ART_WIDTH)
    return AppGraph.client.imageUrl(source.itemId, ImageKind.BACKDROP, source.tag, HERO_ART_WIDTH)
}

private fun heroLogoUrl(item: MediaItem): String? = item.logoImageSource?.let {
    AppGraph.client.imageUrl(it.itemId, ImageKind.LOGO, it.tag, HERO_LOGO_PX)
}

private fun heroBlurHash(item: MediaItem): String? =
    item.backdropImageSource?.let { item.blurHash("Backdrop", it.tag) } ?: item.backdropBlurHash

// —— Motion ——

/**
 * "Remove animations" in the TV's accessibility settings sets this scale to 0.
 * Compose's own animations follow it; this is for cutting where a fade would
 * still be a fade of zero length over two frames.
 */
@Composable
private fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) { reduceMotion(context) }
}

private fun reduceMotion(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
