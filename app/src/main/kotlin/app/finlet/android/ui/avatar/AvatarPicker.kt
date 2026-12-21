package app.finlet.android.ui.avatar

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.finlet.android.ui.Dimens
import app.finlet.core.avatar.AvatarArt
import app.finlet.core.avatar.AvatarCollection
import app.finlet.core.avatar.AvatarCollectionArt
import app.finlet.core.avatar.AvatarIcon
import app.finlet.core.jellyfin.JellyfinUser
import kotlinx.coroutines.delay

/** Pure layout and copy helpers for the TV avatar picker (port of FinletTVAvatarPicker). */
object AvatarPickerRows {
    const val COLUMNS = 4

    fun rows(icons: List<AvatarIcon>, columns: Int = COLUMNS): List<List<AvatarIcon>> {
        if (icons.isEmpty() || columns <= 0) return emptyList()
        return icons.chunked(columns)
    }

    fun title(targetUser: JellyfinUser, currentProfileId: String?): String =
        if (targetUser.id == currentProfileId) "Choose your picture" else "${targetUser.name}'s picture"

    fun tileArt(icon: AvatarIcon, collectionArt: AvatarCollectionArt): AvatarArt =
        if (collectionArt == AvatarCollectionArt.IMAGE) {
            AvatarArt.Image(assetName = icon.id, name = icon.name)
        } else {
            AvatarArt.Emoji(icon.emoji)
        }
}

private sealed interface PickerEntry {
    data class Header(val id: String, val name: String) : PickerEntry
    data class IconRow(val id: String, val art: AvatarCollectionArt, val icons: List<AvatarIcon>) : PickerEntry
}

/**
 * Full-screen TV avatar picker grouped by collection (port of `FinletTVAvatarPicker`).
 * Uses plain 4-column rows rather than a grid so D-pad Down moves smoothly from
 * a short trailing row into the next collection. Focus starts on the current pick;
 * selecting updates immediately and keeps the picker open until Done or Back.
 */
@Composable
fun AvatarPickerOverlay(
    user: JellyfinUser,
    currentProfileId: String?,
    collections: List<AvatarCollection>,
    currentIconId: String?,
    onPick: (AvatarIcon) -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)

    val entries = remember(collections) {
        buildList {
            for (collection in collections) {
                add(PickerEntry.Header("hdr-${collection.id}", collection.name))
                AvatarPickerRows.rows(collection.icons).forEachIndexed { idx, row ->
                    add(PickerEntry.IconRow("row-${collection.id}-$idx", collection.art, row))
                }
            }
        }
    }

    // Where the remote lands, chosen once: neither a pick nor a picture synced
    // in from another device moves it.
    val initialTargetId = remember(entries) {
        val hasCurrent = currentIconId != null && entries.any { entry ->
            entry is PickerEntry.IconRow && entry.icons.any { it.id == currentIconId }
        }
        if (hasCurrent) {
            currentIconId
        } else {
            entries.firstNotNullOfOrNull { (it as? PickerEntry.IconRow)?.icons?.firstOrNull()?.id }
        }
    }
    val initialRowIndex = remember(entries, initialTargetId) {
        if (initialTargetId == null) 0
        else entries.indexOfFirst { entry ->
            entry is PickerEntry.IconRow && entry.icons.any { it.id == initialTargetId }
        }.let { if (it > 0) (it - 1).coerceAtLeast(0) else 0 }
    }

    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialRowIndex)
    val initialFocus = remember { FocusRequester() }
    val doneFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        val requester = if (initialTargetId != null) initialFocus else doneFocus
        repeat(20) {
            if (runCatching { requester.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            delay(40)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = Dimens.SafeHorizontal, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = AvatarPickerRows.title(user, currentProfileId),
                style = MaterialTheme.typography.headlineMedium,
            )
            Spacer(Modifier.weight(1f))
            Button(
                onClick = onDismiss,
                modifier = Modifier.focusRequester(doneFocus),
            ) {
                Text("Done")
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = Dimens.SafeVertical + 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            itemsIndexed(
                items = entries,
                key = { _, entry ->
                    when (entry) {
                        is PickerEntry.Header -> entry.id
                        is PickerEntry.IconRow -> entry.id
                    }
                },
            ) { _, entry ->
                when (entry) {
                    is PickerEntry.Header -> {
                        Text(
                            text = entry.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .semantics { heading() },
                        )
                    }
                    is PickerEntry.IconRow -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(24.dp),
                        ) {
                            for (icon in entry.icons) {
                                val isSelected = icon.id == currentIconId
                                AvatarTile(
                                    icon = icon,
                                    art = AvatarPickerRows.tileArt(icon, entry.art),
                                    isSelected = isSelected,
                                    onClick = { onPick(icon) },
                                    modifier = if (icon.id == initialTargetId) {
                                        Modifier.focusRequester(initialFocus)
                                    } else {
                                        Modifier
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AvatarTile(
    icon: AvatarIcon,
    art: AvatarArt,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tileShape = RoundedCornerShape(20.dp)
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(tileShape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        border = ClickableSurfaceDefaults.border(
            border = if (isSelected) {
                Border(BorderStroke(2.dp, MaterialTheme.colorScheme.primary))
            } else {
                Border.None
            },
            focusedBorder = Border(BorderStroke(3.dp, MaterialTheme.colorScheme.border)),
        ),
        modifier = modifier
            .size(128.dp)
            .semantics {
                contentDescription = icon.name
                selected = isSelected
            },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AvatarArtView(
                art = art,
                side = 112.dp,
                glyphSize = 56.dp,
            )
            if (isSelected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
