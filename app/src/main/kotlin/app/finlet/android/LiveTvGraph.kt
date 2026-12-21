package app.finlet.android

import android.content.Context
import app.finlet.android.parental.mayHaveLiveTv
import app.finlet.android.playback.LiveTvCodecs
import app.finlet.android.ui.ShellTab
import app.finlet.core.jellyfin.JellyfinClient
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.livetv.JellyfinLiveTvApi
import app.finlet.core.livetv.LiveTvApi
import app.finlet.core.livetv.LiveTvChannel
import app.finlet.core.livetv.LiveTvGuideModel
import app.finlet.core.parental.LiveTvPolicy
import app.finlet.core.livetv.LiveTvTunerLane
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

/** Live TV's corner of [AppGraph]: what must outlive its screens. */
class LiveTvGraph(context: Context, client: () -> JellyfinClient) {
    private val appContext = context.applicationContext

    val api: LiveTvApi by lazy { JellyfinLiveTvApi(client()) { LiveTvCodecs.support(appContext) } }
    val guide: LiveTvGuideModel by lazy { LiveTvGuideModel(api) }
    val lane = LiveTvTunerLane()

    /**
     * Main-thread work that outlives the player screen, above all giving a
     * tuner back after it closed.
     */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** The channel the full-screen player was opened on; null when it is closed. */
    val playing = MutableStateFlow<LiveTvChannel?>(null)
}

/** Whether the active profile may have Live TV at all, from what is true right now. */
internal fun AppViewModel.liveTvAllowed(
    views: List<MediaItem> = this.views.value,
    profile: JellyfinUser? = session.profile.value,
): Boolean = LiveTvPolicy.isAvailable(views, profileIsGrownUp = mayHaveLiveTv(profile))

/** The tab to show when [selected] may be Live TV and Live TV may not be offered. */
internal fun liveTvSafeTab(selected: ShellTab, allowed: Boolean): ShellTab =
    if (selected == ShellTab.LIVE_TV && !allowed) ShellTab.HOME else selected
