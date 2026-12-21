package app.finlet.android.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.ProvideTextStyle
import androidx.tv.material3.StandardCardContainer
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import app.finlet.android.Announcer
import app.finlet.android.SpokenCopy
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.library.GridCardState
import app.finlet.core.util.BlurHash
import coil.compose.AsyncImage

// —— Focus memory ——

/**
 * Remembers which element of a screen last had focus so Back can put it
 * there again. Screens are unmounted under full-screen overlays, so this
 * lives above them (see [UiMemory]).
 */
@Stable
class FocusMemory {
    var lastKey: String? = null
        private set
    var pendingKey: String? by mutableStateOf(null)
        internal set

    fun noteFocused(key: String) {
        lastKey = key
    }

    /** Ask the element with [lastKey] (or [fallback]) to take focus again. */
    fun restore(fallback: String?) {
        pendingKey = lastKey ?: fallback
    }

    /** Move focus to [key] now, regardless of history. */
    fun focus(key: String) {
        pendingKey = key
    }

    fun forget() {
        lastKey = null
        pendingKey = null
    }
}

/** Tag a focusable as restorable under [key]. */
@Composable
fun Modifier.restorableFocus(memory: FocusMemory, key: String): Modifier {
    val requester = remember(key) { FocusRequester() }
    // Only the element being restored runs an effect; every other card skips it.
    if (memory.pendingKey == key) LaunchedEffect(key) {
        // The element may not be attached (or laid out inside a carousel or
        // lazy row) on the first frames; keep asking briefly.
        repeat(20) {
            if (runCatching { requester.requestFocus() }.getOrDefault(false)) {
                memory.pendingKey = null
                return@LaunchedEffect
            }
            kotlinx.coroutines.delay(50)
        }
        // Give up, so a later ask for the same element starts over.
        if (memory.pendingKey == key) memory.pendingKey = null
    }
    return this
        .focusRequester(requester)
        .onFocusChanged { if (it.isFocused) memory.noteFocused(key) }
}

/**
 * Right at the end of a row stays there. Without it the search goes on to
 * whatever lies further right, which under a short row is the tab bar.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun Modifier.stopAtRowEnd(): Modifier = this
    .focusProperties {
        onExit = { if (requestedFocusDirection == FocusDirection.Right) cancelFocusChange() }
    }
    .focusGroup()

/**
 * Up or Down into a row lands on the card it was left on, else its first.
 * Which card that was outlives the row, which a long page drops once it has
 * scrolled far enough away (Compose's focusRestorer forgets with it).
 */
@Stable
class RowFocus(private val last: MutableMap<String, String>, private val row: String) {
    private val cards = HashMap<String, FocusRequester>()

    fun target(first: String?): FocusRequester? = last[row]?.let(cards::get) ?: first?.let(cards::get)

    fun noteFocused(id: String) {
        last[row] = id
    }

    internal fun attach(id: String, card: FocusRequester) {
        cards[id] = card
    }

    internal fun detach(id: String, card: FocusRequester) {
        cards.remove(id, card)
    }
}

@Composable
fun rememberRowFocus(memory: UiMemory, row: String): RowFocus =
    remember(memory, row) { RowFocus(memory.rowCards, row) }

/** One of the cards [focus] can return to. */
@Composable
fun Modifier.rowCard(focus: RowFocus, id: String): Modifier {
    val requester = remember(focus, id) { FocusRequester() }
    DisposableEffect(focus, id) {
        focus.attach(id, requester)
        onDispose { focus.detach(id, requester) }
    }
    return this
        .focusRequester(requester)
        .onFocusChanged { if (it.hasFocus) focus.noteFocused(id) }
}

// —— List rows ——

/** A row that does something. Unlike tv-material's ListItem it has no on or off to announce. */
@Composable
fun ActionListItem(
    onClick: () -> Unit,
    headlineContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    supportingContent: (@Composable () -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        // ListItem's own colours, scale and metrics.
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = scheme.onSurface,
            focusedContainerColor = scheme.inverseSurface,
            focusedContentColor = scheme.inverseOnSurface,
            pressedContainerColor = scheme.inverseSurface,
            pressedContentColor = scheme.inverseOnSurface,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = scheme.onSurface,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f, pressedScale = 1f),
    ) {
        val minHeight = when {
            supportingContent != null -> 64.dp
            leadingContent != null -> 56.dp
            else -> 48.dp
        }
        Row(
            Modifier.defaultMinSize(minHeight = minHeight).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leadingContent?.let {
                CompositionLocalProvider(LocalContentColor provides LocalContentColor.current.copy(alpha = 0.8f)) {
                    Box(Modifier.defaultMinSize(minWidth = 32.dp, minHeight = 32.dp), contentAlignment = Alignment.Center) { it() }
                }
                Spacer(Modifier.width(8.dp))
            }
            Column(Modifier.weight(1f)) {
                ProvideTextStyle(MaterialTheme.typography.titleMedium, headlineContent)
                supportingContent?.let {
                    CompositionLocalProvider(LocalContentColor provides LocalContentColor.current.copy(alpha = 0.8f)) {
                        ProvideTextStyle(MaterialTheme.typography.bodySmall, it)
                    }
                }
            }
            trailingContent?.let {
                Box(Modifier.padding(start = 8.dp)) { ProvideTextStyle(MaterialTheme.typography.labelLarge, it) }
            }
        }
    }
}

/**
 * A row that is on or off: a switch, or one of several choices. Says so to
 * TalkBack; the switch or radio button in it is what shows it, so the row
 * itself looks the same either way.
 */
@Composable
fun ChoiceListItem(
    selected: Boolean,
    onClick: () -> Unit,
    headlineContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    supportingContent: (@Composable () -> Unit)? = null,
    leadingContent: (@Composable BoxScope.() -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    ListItem(
        selected = selected,
        onClick = onClick,
        headlineContent = headlineContent,
        modifier = modifier,
        supportingContent = supportingContent,
        leadingContent = leadingContent,
        trailingContent = trailingContent,
        colors = ListItemDefaults.colors(
            selectedContainerColor = Color.Transparent,
            selectedContentColor = MaterialTheme.colorScheme.onSurface,
        ),
    )
}

// —— Artwork ——

/**
 * Decoded blurhashes, smallest useful size: rows scroll in and out of view,
 * and decoding the same hash again on the UI thread is a dropped frame.
 */
private val blurHashes = LruCache<String, ImageBitmap>(256)

private fun blurHashBitmap(hash: String): ImageBitmap? = blurHashes.get(hash)
    ?: BlurHash.decode(hash, 16, 9)?.let { pixels ->
        Bitmap.createBitmap(pixels.pixels, pixels.width, pixels.height, Bitmap.Config.ARGB_8888)
            .asImageBitmap()
            .also { blurHashes.put(hash, it) }
    }

/** [hash] as something an image can show until its art arrives; null without one. */
@Composable
fun rememberBlurHashPainter(hash: String?): Painter? =
    remember(hash) { hash?.let(::blurHashBitmap)?.let(::BitmapPainter) }

@Composable
fun BlurHashImage(hash: String?, modifier: Modifier = Modifier) {
    val painter = rememberBlurHashPainter(hash)
    if (painter != null) {
        Image(painter = painter, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
    } else {
        Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant))
    }
}

/** Art (an address, or a file saved on this TV) over its blurhash, or a tinted panel with the title. */
@Composable
fun Artwork(
    url: Any?,
    blurHash: String?,
    modifier: Modifier = Modifier,
    fallbackTitle: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
) {
    if (url != null) {
        // The blurhash is the placeholder, not a layer under the art, so a
        // loaded card draws one image instead of two.
        val blur = rememberBlurHashPainter(blurHash)
        AsyncImage(
            model = url,
            contentDescription = null,
            placeholder = blur,
            error = blur,
            contentScale = contentScale,
            modifier = if (blur == null) modifier.background(MaterialTheme.colorScheme.surfaceVariant) else modifier,
        )
        return
    }
    Box(modifier) {
        BlurHashImage(blurHash, Modifier.fillMaxSize())
        if (fallbackTitle != null) {
            Text(
                fallbackTitle,
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(12.dp),
            )
        }
    }
}

/**
 * The resume bar along the bottom of a card: white on a dark scrim, so it
 * reads from the sofa over a bright still. One node, three draws.
 */
@Composable
fun BoxScope.ResumeBar(fraction: Double?) {
    if (fraction == null || fraction <= 0.0) return
    Spacer(
        Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height(26.dp)
            .drawWithCache {
                val scrim = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0f), Color.Black.copy(alpha = 0.6f)))
                val bar = 5.dp.toPx()
                val inset = 9.dp.toPx()
                val top = size.height - 8.dp.toPx() - bar
                val width = size.width - inset * 2
                val radius = CornerRadius(bar / 2)
                val filled = (width * fraction.toFloat().coerceIn(0f, 1f)).coerceAtLeast(bar)
                onDrawBehind {
                    drawRect(scrim)
                    drawRoundRect(Color.White.copy(alpha = 0.3f), Offset(inset, top), Size(width, bar), radius)
                    drawRoundRect(Color.White, Offset(inset, top), Size(filled, bar), radius)
                }
            },
    )
}

/**
 * "NEW" capsule for a title the server added recently and the viewer has
 * not started (`GridCardState.showsNewBadge`). Sits where [WatchedBadge]
 * does; the two never show together.
 */
@Composable
private fun BoxScope.NewBadge() {
    Box(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(8.dp)
            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp)
            // The card's stateDescription already says "New"; without this the
            // label merges into the card and TalkBack says it twice.
            .clearAndSetSemantics {},
    ) {
        Text(
            "NEW",
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = androidx.compose.ui.text.font.FontWeight.Black,
                letterSpacing = androidx.compose.ui.unit.TextUnit(0.6f, androidx.compose.ui.unit.TextUnitType.Sp),
            ),
            color = MaterialTheme.colorScheme.onPrimary,
        )
    }
}

@Composable
internal fun BoxScope.WatchedBadge() {
    Box(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(8.dp)
            .size(22.dp)
            .background(Color.Black.copy(alpha = 0.6f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(14.dp), tint = Color.White)
    }
}

// —— Media cards ——

/** Whether a card has focus, and whether it ever did. */
@Stable
private class CardFocus {
    var focused by mutableStateOf(false)
        private set
    var touched by mutableStateOf(false)
        private set

    fun update(isFocused: Boolean) {
        focused = isFocused
        if (isFocused) touched = true
    }
}

/** 2:3 poster with its title underneath (Google TV standard card). */
@Composable
fun PosterCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
    dimmed: Boolean = false,
    width: Dp = Dimens.PosterWidth,
    resumeFraction: Double? = GridCardState.resumeFraction(item),
    /** Spoken with the state: "12 titles". */
    spokenDetail: String? = null,
    caption: PosterCardCaption = posterCardCaption(item),
    /** Whose saved picture stands in for a title that has none of its own. */
    fallbackArt: MediaItem? = null,
    /** Off where everything is saved. */
    saveBadge: Boolean = true,
) = MediaCard(
    item = item,
    caption = caption,
    imageUrl = rememberSavedArt(item, PosterArt)
        ?: fallbackArt?.let { rememberSavedArt(it, PosterArt) }
        ?: posterImageUrl(item),
    saveBadge = saveBadge,
    blurHash = item.primaryBlurHash,
    width = width,
    height = width * 1.5f,
    resumeFraction = resumeFraction,
    spokenDetail = spokenDetail,
    subTextLines = 1,
    dimmed = dimmed,
    onClick = onClick,
    onLongClick = onLongClick,
    onFocused = onFocused,
    modifier = modifier,
)

/** 16:9 card for Keep Watching / Next Up / episodes. */
@Composable
fun WideMediaCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
    dimmed: Boolean = false,
    width: Dp = Dimens.WideWidth,
    caption: PosterCardCaption = posterCardCaption(item),
    resumeFraction: Double? = GridCardState.resumeFraction(item),
    /** Always this tall, so a row doesn't change height as it scrolls. */
    subTextLines: Int = 1,
    spokenDetail: String? = null,
) = MediaCard(
    item = item,
    caption = caption,
    imageUrl = rememberSavedArt(item, wideArt(item)) ?: landscapeImageUrl(item),
    saveBadge = true,
    blurHash = item.backdropBlurHash ?: item.primaryBlurHash,
    width = width,
    height = width * 9f / 16f,
    resumeFraction = resumeFraction,
    spokenDetail = spokenDetail,
    subTextLines = subTextLines,
    dimmed = dimmed,
    onClick = onClick,
    onLongClick = onLongClick,
    onFocused = onFocused,
    modifier = modifier,
)

@Composable
private fun MediaCard(
    item: MediaItem,
    caption: PosterCardCaption,
    imageUrl: Any?,
    saveBadge: Boolean,
    blurHash: String?,
    width: Dp,
    height: Dp,
    resumeFraction: Double?,
    spokenDetail: String?,
    subTextLines: Int,
    dimmed: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    onFocused: (() -> Unit)?,
    modifier: Modifier,
) {
    val played = GridCardState.isPlayed(item)
    val isNew = !played && GridCardState.showsNewBadge(item)
    val save = saveMarkOf(item.id).takeIf { saveBadge }
    val announcement =
        posterCardAnnouncement(caption.accessibilityLabel, played, resumeFraction, dimmed, isNew, spokenDetail, save)
    val focus = remember { CardFocus() }
    StandardCardContainer(
        // A layer per card only where it does something.
        modifier = modifier.width(width).then(if (dimmed) Modifier.alpha(0.45f) else Modifier),
        imageCard = { interactionSource ->
            Card(
                onClick = {
                    // Dimmed means offline and not saved; what it opens may not say so.
                    if (dimmed) Announcer.say(SpokenCopy.NEEDS_INTERNET)
                    onClick()
                },
                onLongClick = onLongClick,
                interactionSource = interactionSource,
                modifier = Modifier
                    .width(width)
                    .height(height)
                    .onFocusChanged {
                        focus.update(it.isFocused)
                        if (it.isFocused) onFocused?.invoke()
                    }
                    .semantics(mergeDescendants = true) {
                        contentDescription = announcement.label
                        announcement.state?.let { stateDescription = it }
                    },
            ) {
                Box(Modifier.fillMaxSize()) {
                    Artwork(
                        url = imageUrl,
                        blurHash = blurHash,
                        fallbackTitle = item.name,
                        modifier = Modifier.fillMaxSize(),
                    )
                    ResumeBar(resumeFraction)
                    if (played) WatchedBadge() else if (isNew && !dimmed) NewBadge()
                    if (save != null) SaveBadge(item.id, save)
                }
            }
        },
        title = { CardCaption(caption, focus, subTextLines) },
    )
}

/** How far a caption drops out of the way of its card's lift and border. */
private val CAPTION_DROP = 9.dp

@Composable
private fun CardCaption(caption: PosterCardCaption, focus: CardFocus, subTextLines: Int) {
    // Built on first focus, so cards only scrolled past don't pay for it, and
    // read in the layer, so the drop is neither recomposed nor laid out.
    val drop = if (focus.touched) {
        val amount = remember { Animatable(0f) }
        LaunchedEffect(focus.focused) { amount.animateTo(if (focus.focused) 1f else 0f, tween(160)) }
        amount
    } else {
        null
    }
    val content = LocalContentColor.current
    // Google TV captions sit flush with the card's left edge.
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .then(
                if (drop != null) Modifier.graphicsLayer { translationY = drop.value * CAPTION_DROP.toPx() } else Modifier,
            ),
    ) {
        Text(
            caption.title,
            style = MaterialTheme.typography.labelLarge,
            color = if (focus.focused) content else content.copy(alpha = 0.78f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val subText = caption.subText ?: if (subTextLines > 1) "" else null
        subText?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (focus.focused) 1f else 0.85f),
                minLines = subTextLines,
                maxLines = subTextLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// —— Text ——

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = modifier.padding(bottom = 12.dp).semantics { heading() },
    )
}

/** Centered message with an optional action, for empty, offline and error states. */
@Composable
fun MessageState(
    title: String,
    message: String? = null,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionFocus: FocusRequester? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        if (message != null) {
            Text(
                message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 560.dp),
            )
        }
        if (actionLabel != null && onAction != null) {
            Button(
                onClick = onAction,
                modifier = if (actionFocus != null) Modifier.focusRequester(actionFocus) else Modifier,
            ) { Text(actionLabel) }
        }
    }
}

// —— Text input ——

/**
 * A text field that behaves on a remote. The D-pad lands on the field's
 * frame, not in the text, so moving past it never pops the keyboard; OK
 * starts editing and opens the keyboard. While editing, Up/Down leave the
 * field and Left/Right leave at the ends of the text. The keyboard's action
 * key stops editing and runs [onImeAction].
 */
@Composable
fun TvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    password: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Done,
    onImeAction: () -> Unit = {},
    enabled: Boolean = true,
) {
    var fieldValue by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (fieldValue.text != value) {
        fieldValue = TextFieldValue(value, TextRange(value.length))
    }
    var editing by remember { mutableStateOf(false) }
    val frame = remember { FocusRequester() }
    val field = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(editing) {
        if (editing) {
            runCatching { field.requestFocus() }
            keyboard?.show()
        }
    }
    fun stopEditing(thenFocusFrame: Boolean) {
        keyboard?.hide()
        editing = false
        if (thenFocusFrame) runCatching { frame.requestFocus() }
    }

    androidx.tv.material3.Surface(
        onClick = { if (enabled) editing = true },
        enabled = enabled,
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            focusedContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
            pressedContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
        ),
        border = androidx.tv.material3.ClickableSurfaceDefaults.border(
            focusedBorder = androidx.tv.material3.Border(
                androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.border),
                shape = RoundedCornerShape(14.dp),
            ),
        ),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1f),
        modifier = modifier
            .focusRequester(frame)
            .semantics { contentDescription = label },
    ) {
        androidx.compose.material3.OutlinedTextField(
            value = fieldValue,
            onValueChange = {
                fieldValue = it
                if (it.text != value) onValueChange(it.text)
            },
            label = { androidx.compose.material3.Text(label) },
            placeholder = placeholder?.let { { androidx.compose.material3.Text(it) } },
            singleLine = true,
            enabled = enabled,
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (password) KeyboardType.Password else keyboardType,
                imeAction = imeAction,
                autoCorrectEnabled = false,
            ),
            keyboardActions = KeyboardActions(onAny = {
                stopEditing(thenFocusFrame = true)
                onImeAction()
            }),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp)
                .focusRequester(field)
                .focusProperties { canFocus = editing }
                .onFocusChanged { if (!it.isFocused && editing) editing = false }
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val selection = fieldValue.selection
                    when (event.key) {
                        Key.DirectionDown -> { stopEditing(true); focusManager.moveFocus(FocusDirection.Down) }
                        Key.DirectionUp -> { stopEditing(true); focusManager.moveFocus(FocusDirection.Up) }
                        Key.DirectionRight ->
                            if (selection.collapsed && selection.end >= fieldValue.text.length) {
                                stopEditing(true); focusManager.moveFocus(FocusDirection.Right)
                            } else false
                        Key.DirectionLeft ->
                            if (selection.collapsed && selection.start <= 0) {
                                stopEditing(true); focusManager.moveFocus(FocusDirection.Left)
                            } else false
                        Key.Back -> { stopEditing(true); true }
                        else -> false
                    }
                },
        )
    }
}

// —— Number pad (PIN, parent maths) ——

/** A D-pad friendly 3×4 keypad. No IME, so it never covers the screen. */
@Composable
fun NumberPad(
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
    modifier: Modifier = Modifier,
    firstKeyFocus: FocusRequester? = null,
) {
    Column(
        modifier.onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (val action = NumberPadKeys.actionFor(event.key)) {
                is NumberPadKeyAction.Digit -> {
                    onDigit(action.digit)
                    true
                }
                NumberPadKeyAction.Backspace -> {
                    onBackspace()
                    true
                }
                null -> false
            }
        },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        listOf("123", "456", "789").forEachIndexed { rowIndex, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEachIndexed { index, digit ->
                    PadKey(
                        label = digit.toString(),
                        onClick = { onDigit(digit) },
                        modifier = if (rowIndex == 0 && index == 0 && firstKeyFocus != null) {
                            Modifier.focusRequester(firstKeyFocus)
                        } else {
                            Modifier
                        },
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(64.dp))
            PadKey(label = "0", onClick = { onDigit('0') })
            OutlinedButton(
                onClick = onBackspace,
                modifier = Modifier
                    .size(64.dp)
                    .semantics(mergeDescendants = true) { contentDescription = "Delete" },
                contentPadding = PaddingValues(0.dp),
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(FinletIcons.Backspace, contentDescription = null, modifier = Modifier.size(22.dp))
                }
            }
        }
    }
}

@Composable
private fun PadKey(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier
            .size(64.dp)
            .semantics(mergeDescendants = true) { contentDescription = label },
        contentPadding = PaddingValues(0.dp),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                label,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}

/** ● ● ○ ○ entry dots. */
@Composable
fun PinDots(entered: Int, length: Int = 4, accessibilityLabel: String? = null) {
    val label = accessibilityLabel ?: ParentGateLogic.dotsAccessibilityLabel("PIN", entered, length)
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        // Focus stays on the pad: say how far along the code is.
        modifier = Modifier.semantics { contentDescription = label; liveRegion = LiveRegionMode.Polite },
    ) {
        repeat(length) { i ->
            Box(
                Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(
                        if (i < entered) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f),
                    ),
            )
        }
    }
}

// —— Full-screen panels ——

/**
 * A Google TV dialog: its own window over the current screen (dimmed
 * behind), so focus and Back stay inside it. Back runs [onDismissRequest].
 * [initialFocus] is focused once the window is up.
 */
@Composable
fun DialogPanel(
    onDismissRequest: () -> Unit,
    initialFocus: FocusRequester? = null,
    width: Dp = 560.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismissRequest,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            colors = SurfaceDefaults.colors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
        ) {
            Column(
                modifier = Modifier.width(width).padding(36.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                content = content,
            )
        }
        if (initialFocus != null) {
            LaunchedEffect(Unit) {
                repeat(20) {
                    if (runCatching { initialFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                    kotlinx.coroutines.delay(30)
                }
            }
        }
    }
}

/** Two-pane onboarding layout: big title on the left, controls on the right. */
@Composable
fun SplitPane(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Row(
        modifier
            .fillMaxSize()
            .background(
                Brush.horizontalGradient(
                    listOf(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), Color.Transparent),
                ),
            )
            .padding(horizontal = 64.dp, vertical = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(0.9f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FinletWordmark()
            Text(title, style = MaterialTheme.typography.displaySmall, modifier = Modifier.semantics { heading() })
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Column(
            Modifier.weight(1.1f),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
fun FinletWordmark(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        // The Fin mark, the same art as the iOS app icon.
        Image(
            painter = androidx.compose.ui.res.painterResource(app.finlet.android.R.drawable.finlet_mark),
            contentDescription = null,
            modifier = Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)),
        )
        Text("Finlet", style = MaterialTheme.typography.titleLarge)
    }
}

/** Circular profile avatar: the chosen picture, then the server's image, then the initial. */
@Composable
fun ProfileAvatar(
    name: String,
    art: app.finlet.core.avatar.AvatarArt?,
    imageUrl: String?,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val tint = avatarTint(name)
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(tint),
        contentAlignment = Alignment.Center,
    ) {
        when {
            art != null -> app.finlet.android.ui.avatar.AvatarArtView(art, side = size, glyphSize = size * 0.45f)
            imageUrl != null -> AsyncImage(
                model = imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            else -> Text(
                name.take(1).uppercase(),
                style = MaterialTheme.typography.headlineMedium,
                color = Color(0xFF101418),
            )
        }
    }
}

private val avatarTints = listOf(
    Color(0xFFF6C177), Color(0xFF9CCF8B), Color(0xFF8BC1D9),
    Color(0xFFE0A3C2), Color(0xFFE7B08A), Color(0xFFB4A7E8),
)

/** Stable per-name tint so a profile keeps its color across launches. */
fun avatarTint(name: String): Color = avatarTints[(name.hashCode() and 0x7fffffff) % avatarTints.size]

// —— Row scrolling ——

/**
 * Google TV row behaviour: as focus moves along a row, the focused card
 * settles at the row's start margin instead of sliding to the screen edge.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PivotRow(content: @Composable () -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val pivot = with(density) { Dimens.SafeHorizontal.toPx() }
    val spec = remember(pivot) {
        object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
                offset - pivot
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides spec,
        content = content,
    )
}
