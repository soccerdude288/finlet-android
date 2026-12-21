package app.finlet.android.ui.detail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.finlet.android.Announcer
import app.finlet.android.AppViewModel
import app.finlet.android.DetailData
import app.finlet.android.download.SaveOption
import app.finlet.android.download.SaveOptions
import app.finlet.android.ui.Dimens
import app.finlet.android.ui.FinletIcons
import app.finlet.android.ui.SaveRing
import app.finlet.android.ui.saved.SaveChoice
import app.finlet.android.ui.saved.SaveLogic
import app.finlet.android.ui.saved.SaveMenuDialog
import app.finlet.android.ui.saved.SaveMenuRow
import app.finlet.android.ui.saved.SaveQualityDialog
import app.finlet.android.ui.saved.SaveQuestion
import app.finlet.android.ui.saved.SaveQuestionDialog
import app.finlet.android.ui.saved.SavedCopy
import app.finlet.android.ui.saved.icon
import app.finlet.core.download.DownloadCopy
import app.finlet.core.download.DownloadPhase
import app.finlet.core.download.DownloadQuality
import app.finlet.core.download.DownloadRecord
import app.finlet.core.download.DownloadsLogic
import app.finlet.core.jellyfin.MediaItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** What the button draws; it recomposes at most once a percent, and nothing around it does. */
private data class SaveFace(val phase: DownloadPhase?, val percent: Int)

private fun faceOf(record: DownloadRecord?): SaveFace =
    SaveFace(record?.phase, record?.progress?.let(DownloadsLogic::percent) ?: 0)

private sealed interface SaveDialog {
    data class Qualities(val options: SaveOptions?) : SaveDialog
    data class Ask(val question: SaveQuestion, val onlyIn: Set<DownloadPhase?>, val act: () -> Unit) : SaveDialog
    data class Menu(val phase: DownloadPhase, val rows: List<SaveChoice>, val message: String?) : SaveDialog
}

/** How long a Save that shows nothing for it yet says so. */
private const val STARTING_MILLIS = 45_000L

/**
 * Detail's Save. With nothing saved it offers the qualities; a save that is
 * running, paused or failed has a menu; a saved title asks before it goes.
 */
@Composable
internal fun SaveAction(
    item: MediaItem,
    children: List<MediaItem>,
    /** [children] is everything the group has, not just what is on this TV. */
    childrenKnown: Boolean,
    viewModel: AppViewModel,
    offline: Boolean,
    kid: Boolean,
    modifier: Modifier,
) {
    val downloads = viewModel.downloads
    val copy = remember(kid) { SavedCopy(kid) }
    val known = if (childrenKnown && item.isGroup) SaveLogic.savable(children) else null
    val total = known?.size
    val faces = remember(viewModel, item.id, item.isGroup, total) {
        viewModel.savedShelf.state(item, total).map(::faceOf).distinctUntilChanged()
    }
    val face by faces.collectAsStateWithLifecycle(remember(faces) { faceOf(downloads.state(item, total)) })
    var dialog by remember(item.id) { mutableStateOf<SaveDialog?>(null) }

    // The server is asked for sizes first; until something shows, say it was heard.
    var starting by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(starting, face.phase) {
        if (!starting) return@LaunchedEffect
        if (face.phase == DownloadPhase.QUEUED || face.phase == DownloadPhase.DOWNLOADING) {
            starting = false
        } else {
            delay(STARTING_MILLIS)
            starting = false
        }
    }
    val error by viewModel.error.collectAsStateWithLifecycle()
    LaunchedEffect(error) { if (error != null) starting = false }

    fun save(quality: DownloadQuality) {
        dialog = null
        starting = true
        Announcer.say(if (item.isGroup) "Saving all of ${item.name}" else "Saving ${item.name}")
        downloads.request(item, quality)
    }

    fun act(choice: SaveChoice) {
        dialog = null
        when (choice) {
            SaveChoice.TAKE_OVER -> downloads.takeOver(item)
            SaveChoice.PAUSE -> downloads.pause(item)
            SaveChoice.RESUME, SaveChoice.TRY_AGAIN -> downloads.resume(item)
            SaveChoice.STOP, SaveChoice.REMOVE -> downloads.cancelOrDelete(item)
            SaveChoice.STOP_REST -> downloads.stopUnfinished(item)
        }
    }

    fun choose(choice: SaveChoice) {
        val phase = downloads.state(item, total)?.phase
        val summary = downloads.summary(item)
        val question = SaveLogic.question(choice, item, phase, summary, copy)
        if (question == null) {
            act(choice)
            return
        }
        // "Stop saving" must never remove a copy that was finished meanwhile.
        val stillUnfinished = if (choice == SaveChoice.STOP && !item.isGroup) UNFINISHED else emptySet()
        dialog = SaveDialog.Ask(question, stillUnfinished) { act(choice) }
    }

    fun press() {
        if (starting) return
        val record = downloads.state(item, total)
        when (val phase = record?.phase) {
            null -> if (offline) {
                viewModel.error.value = DownloadCopy(kid).needsConnection
            } else {
                dialog = SaveDialog.Qualities(null)
            }
            DownloadPhase.DONE -> choose(SaveChoice.REMOVE)
            else -> {
                val own = record.takeIf { !item.isGroup && phase == DownloadPhase.FAILED }
                dialog = SaveDialog.Menu(
                    phase, SaveLogic.choices(phase, item.isGroup, downloads.summary(item), downloads.canTakeOver(item)),
                    own?.let { DownloadCopy(kid).failure(it) } ?: downloads.waitingFor(item),
                )
            }
        }
    }

    val caption = if (starting) "Starting…" else SaveLogic.caption(face.phase, face.percent, item.isGroup)
    Button(
        // Not `::press`: references to a local function compare equal whatever it captured,
        // so the button would keep the first one.
        onClick = { press() },
        modifier = modifier.semantics {
            contentDescription = if (starting) "Starting to save" else SaveLogic.spoken(face.phase, item.isGroup)
            if (face.phase == DownloadPhase.DOWNLOADING) {
                SaveLogic.spokenPercent(face.percent)?.let { stateDescription = it }
            }
        },
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
    ) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            when (face.phase) {
                DownloadPhase.DOWNLOADING -> SaveRing(item.id, LocalContentColor.current, Modifier.size(20.dp))
                else -> Icon(glyph(face.phase), contentDescription = null, modifier = Modifier.size(20.dp))
            }
        }
        Text(
            caption,
            maxLines = 1,
            // "9%" and "10%" take the same room, so the row doesn't shuffle along.
            modifier = Modifier
                .padding(start = 8.dp)
                .widthIn(min = if (face.phase == DownloadPhase.DOWNLOADING) 34.dp else 0.dp)
                .clearAndSetSemantics {},
        )
    }

    when (val open = dialog) {
        null -> Unit
        is SaveDialog.Qualities -> {
            LaunchedEffect(Unit) { dialog = SaveDialog.Qualities(downloads.saveOptions(item).forGroup(item, known, viewModel)) }
            val savedChildren = if (item.isGroup) downloads.summary(item).saved else 0
            SaveQualityDialog(
                title = if (item.isGroup) "Save ${item.name}" else "Save to this TV",
                room = remember { viewModel.savedShelf.room() },
                options = open.options,
                preferred = downloads.quality.value,
                isGroup = item.isGroup,
                removeLabel = savedChildren.takeIf { it > 0 }?.let {
                    "Remove $it saved ${SaveLogic.noun(item)}${if (it == 1) "" else "s"}"
                },
                onChoose = { quality ->
                    if (item.isGroup) {
                        val remaining = SaveLogic.remaining(known) { downloads.state(it)?.phase }
                        val already = downloads.summary(item).let { it.saved + it.inFlight + it.paused }
                        dialog = SaveDialog.Ask(SaveLogic.saveAll(item, remaining, already), emptySet()) { save(quality) }
                    } else {
                        save(quality)
                    }
                },
                onRemove = { choose(SaveChoice.REMOVE) },
                onDismiss = { dialog = null },
            )
        }
        is SaveDialog.Menu -> {
            // It finished or was stopped under the menu: what it offers is gone.
            LaunchedEffect(face.phase) {
                if (face.phase == null || face.phase == DownloadPhase.DONE) dialog = null
            }
            val summary = downloads.summary(item)
            SaveMenuDialog(
                title = item.name,
                message = open.message,
                rows = open.rows.map { choice ->
                    SaveMenuRow(SaveLogic.label(choice, copy, summary), choice.icon()) { choose(choice) }
                },
                onDismiss = { dialog = null },
            )
        }
        is SaveDialog.Ask -> SaveQuestionDialog(
            question = open.question,
            onConfirm = {
                val phase = downloads.state(item, total)?.phase
                if (open.onlyIn.isEmpty() || phase in open.onlyIn) open.act() else dialog = null
            },
            onDismiss = { dialog = null },
        )
    }
}

private val UNFINISHED: Set<DownloadPhase?> =
    setOf(DownloadPhase.QUEUED, DownloadPhase.DOWNLOADING, DownloadPhase.PAUSED, DownloadPhase.FAILED)

private fun glyph(phase: DownloadPhase?) = when (phase) {
    DownloadPhase.QUEUED -> FinletIcons.Timer
    DownloadPhase.PAUSED -> FinletIcons.Pause
    DownloadPhase.FAILED -> Icons.Filled.Refresh
    DownloadPhase.DONE -> FinletIcons.DownloadDone
    DownloadPhase.DOWNLOADING, null -> FinletIcons.Download
}

/**
 * A group's sizes: what its runtimes would take at most. Too big a guess to
 * refuse on, so nothing here stops being offered; the engine counts again,
 * with the real sizes, before it queues anything.
 */
private fun SaveOptions.forGroup(group: MediaItem, children: List<MediaItem>?, viewModel: AppViewModel): SaveOptions {
    if (!group.isGroup || children.isNullOrEmpty()) return this
    val todo = children.filter { child ->
        viewModel.downloads.state(child)?.phase.let { it == null || it == DownloadPhase.FAILED }
    }
    return copy(
        options = options.map { option ->
            val each = todo.map { viewModel.downloads.estimatedBytes(it, option.quality, null) }
            if (todo.isEmpty() || each.any { it == null }) option else SaveOption(option.quality, each.sumOf { it!! }, fits = true)
        },
    )
}

/** Which version is the saved one, when it isn't the one chosen. */
@Composable
internal fun SavedCopyNote(item: MediaItem, data: DetailData, viewModel: AppViewModel) {
    if (data.versions.size < 2) return
    val preferred by viewModel.preferredVersions.collectAsStateWithLifecycle()
    val index by viewModel.savedShelf.index.collectAsStateWithLifecycle()
    val note = remember(item, data.versions, preferred, index) { viewModel.downloads.savedCopyNote(item, data.versions) }
    note?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = Dimens.SafeHorizontal + 8.dp).widthIn(max = HeroTextWidth),
        )
    }
}
