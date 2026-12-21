package app.finlet.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.remember
import androidx.lifecycle.lifecycleScope
import app.finlet.android.download.DownloadService
import app.finlet.android.ui.FinletTheme
import app.finlet.android.ui.UiMemory
import app.finlet.core.connection.ConnectionResolver
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        handleLaunchHook(intent)

        // finlet:// cold-start (Top Shelf / Watch Next / adb VIEW intent).
        handleDeepLink(intent)

        setContent {
            FinletTheme {
                val memory = remember { UiMemory() }
                FinletRoot(viewModel, memory)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.session.noteForegrounded()
        DownloadService.ensureRunning(this, AppGraph.downloads)
    }

    override fun onStop() {
        viewModel.session.noteBackgrounded()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // singleTask: a VIEW while running must not be dropped.
        handleLaunchHook(intent)
        handleDeepLink(intent)
    }

    /**
     * Test hook mirroring the iOS --mt-demo-server launch args:
     * am start … --es mt.server URL --es mt.user NAME [--es mt.pass PW]
     * [--es mt.detail ITEM_ID] opens Detail after sign-in, [--es mt.play ITEM_ID]
     * starts playback, [--es mt.start saved] opens a tab (home, browse, livetv,
     * search, saved, settings). [--es mt.start store] opens the Video Store (and
     * switches it on), with or without mt.server, and [--es mt.start storelist] its
     * list form; [--es mt.storeSeed N] lays it out from that seed. Unconditional
     * (release-only TV). Runs on new intents too, so it works while the app is
     * already open.
     */
    private fun handleLaunchHook(intent: Intent) {
        intent.getStringExtra("mt.storeSeed")?.toULongOrNull()?.let { viewModel.videoStore.seedOverride = it }
        val startToken = intent.getStringExtra("mt.start")
        val startStore = startToken == "store" || startToken == "storelist"
        if (startStore) viewModel.videoStore.listOnly = startToken == "storelist"
        if (startStore && intent.getStringExtra("mt.server") == null) {
            lifecycleScope.launch { startStore() }
        }
        intent.getStringExtra("mt.server")?.let { server ->
            val user = intent.getStringExtra("mt.user")
            val pass = intent.getStringExtra("mt.pass") ?: ""
            val detailId = intent.getStringExtra("mt.detail")
            val playId = intent.getStringExtra("mt.play")
            val start = startTab(startToken)
            lifecycleScope.launch {
                val url = ConnectionResolver.normalizeUserInput(server) ?: return@launch
                if (viewModel.session.connect(url) && user != null) {
                    viewModel.session.signIn(user, pass)
                    if (startStore) startStore()
                    if (start != null || !detailId.isNullOrBlank() || !playId.isNullOrBlank()) {
                        // A sign-in that failed leaves the picker up, perhaps over
                        // a live session: nothing opens behind it.
                        for (attempt in 0 until 40) {
                            if (viewModel.session.sessionOnScreen) break
                            kotlinx.coroutines.delay(250)
                        }
                        if (viewModel.session.sessionOnScreen) {
                            start?.let(viewModel::openTab)
                            if (!detailId.isNullOrBlank()) {
                                viewModel.openDetailById(detailId)
                            }
                            if (!playId.isNullOrBlank()) {
                                val item = runCatching {
                                    AppGraph.api.item(playId)
                                }.getOrNull()
                                if (item != null && viewModel.session.sessionOnScreen) viewModel.play(item)
                            }
                        }
                    }
                }
            }
        }

    }


    /** Waits for the session, and for the address a store needs, like the hooks above. */
    private suspend fun startStore() {
        for (attempt in 0 until 40) {
            if (viewModel.session.sessionOnScreen && !viewModel.session.offline) break
            kotlinx.coroutines.delay(250)
        }
        viewModel.videoStore.start()
    }

    private fun handleDeepLink(intent: Intent?) {
        val data = intent?.data?.toString() ?: return
        if (!data.startsWith("finlet:", ignoreCase = true)) return
        viewModel.openDeepLink(data)
    }
}
