package app.finlet.android.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.FinletIcons
import app.finlet.android.ui.UiMemory
import app.finlet.android.ui.restorableFocus

/** Nothing cached and the server doesn't answer: which server, what to check, two ways out. */
@Composable
internal fun UnreachablePanel(
    serverName: String?,
    address: String?,
    checking: Boolean,
    memory: UiMemory,
    /** Something this profile can watch is on the TV. */
    hasSaved: Boolean,
    kid: Boolean,
    onRetry: () -> Unit,
    onChangeServer: () -> Unit,
    onWatchSaved: () -> Unit,
) {
    HomePanel(UnreachableCopy.title(serverName), UnreachableCopy.hint(address, hasSaved)) {
        RetryButton(checking, memory, HomeFocus.TRY_AGAIN, onRetry)
        OutlinedButton(
            onClick = onChangeServer,
            modifier = Modifier.restorableFocus(memory.homeFocus, HomeFocus.CHANGE_SERVER),
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            Icon(FinletIcons.Dns, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(UnreachableCopy.CHANGE_SERVER, Modifier.padding(start = 8.dp))
        }
        if (hasSaved) {
            OutlinedButton(
                onClick = onWatchSaved,
                modifier = Modifier.restorableFocus(memory.homeFocus, HomeFocus.WATCH_SAVED),
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            ) {
                Icon(FinletIcons.DownloadDone, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(UnreachableCopy.watchSaved(kid), Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** The server answered, and this profile has nothing on it. */
@Composable
internal fun EmptyHomePanel(
    checking: Boolean,
    memory: UiMemory,
    onRetry: () -> Unit,
    onBrowse: () -> Unit,
    onSearch: () -> Unit,
) {
    HomePanel("Nothing to watch yet", "Add something to your server and it will show up here.") {
        RetryButton(checking, memory, HomeFocus.TRY_AGAIN, onRetry)
        OutlinedButton(
            onClick = onBrowse,
            modifier = Modifier.restorableFocus(memory.homeFocus, HomeFocus.BROWSE),
        ) { Text("Browse Library") }
        OutlinedButton(
            onClick = onSearch,
            modifier = Modifier.restorableFocus(memory.homeFocus, HomeFocus.SEARCH),
        ) { Text("Search") }
    }
}

@Composable
private fun HomePanel(title: String, message: String, buttons: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = Dimens.SafeHorizontal, vertical = Dimens.TopBarHeight),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 560.dp),
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) { buttons() }
    }
}

/**
 * Stays enabled while a check runs (the press is ignored): a button that
 * turned disabled would drop the focus resting on it.
 */
@Composable
private fun RetryButton(checking: Boolean, memory: UiMemory, focusKey: String, onRetry: () -> Unit) {
    Button(
        onClick = onRetry,
        modifier = Modifier.restorableFocus(memory.homeFocus, focusKey),
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
    ) {
        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(
            if (checking) UnreachableCopy.CHECKING else UnreachableCopy.TRY_AGAIN,
            Modifier.padding(start = 8.dp),
        )
    }
}

/** Over cached shelves: the server is away, and here is how to ask it again. */
@Composable
internal fun UnreachableBanner(
    serverName: String?,
    checking: Boolean,
    memory: UiMemory,
    hasSaved: Boolean,
    onRetry: () -> Unit,
) {
    Row(
        Modifier
            .padding(horizontal = Dimens.SafeHorizontal)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(Icons.Filled.Warning, contentDescription = null, modifier = Modifier.size(22.dp))
        Text(
            UnreachableCopy.banner(serverName, hasSaved),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        RetryButton(checking, memory, HomeFocus.BANNER, onRetry)
    }
}

/** Placeholder shelves while the first load is in flight. */
@Composable
internal fun LoadingHome() {
    Column(
        Modifier.padding(top = Dimens.TopBarHeight + 24.dp),
        verticalArrangement = Arrangement.spacedBy(Dimens.RowGap),
    ) {
        repeat(2) {
            Row(
                Modifier.padding(horizontal = Dimens.SafeHorizontal),
                horizontalArrangement = Arrangement.spacedBy(Dimens.CardGap),
            ) {
                repeat(6) {
                    Box(
                        Modifier
                            .size(Dimens.PosterWidth, Dimens.PosterHeight)
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)),
                    )
                }
            }
        }
    }
}
