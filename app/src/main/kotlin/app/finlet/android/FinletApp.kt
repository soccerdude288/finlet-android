package app.finlet.android

import android.app.Application
import android.util.Log
import app.finlet.android.data.NetworkMonitor
import app.finlet.android.download.DownloadService
import app.finlet.core.playback.PlaybackDiagnostics
import coil.ImageLoader
import coil.ImageLoaderFactory
import kotlinx.coroutines.launch

class FinletApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        AppGraph.init(this)
        // Mirror the diagnostics ring to logcat (the Android os.log analog),
        // so `adb logcat -s FinletPlayback` follows a live session.
        PlaybackDiagnostics.shared.logMirror = { Log.i("FinletPlayback", it) }
        // The queue picks up where the last process left it, kept awake while it works.
        AppGraph.downloads.start()
        AppGraph.appScope.launch { DownloadService.follow(this@FinletApp, AppGraph.downloads) }
        // Network changes → re-check the server now rather than waiting for a
        // request to fail or the next recovery backoff step.
        NetworkMonitor(
            this,
            onBecameUnreachable = { AppGraph.session.networkBecameUnreachable() },
            onBecameReachable = {
                AppGraph.session.networkBecameReachable()
                AppGraph.downloads.wake()
            },
        ).start()
    }

    /** One Coil loader for prefetch and AsyncImage (shared memory + disk cache). */
    override fun newImageLoader(): ImageLoader = AppGraph.imageLoader
}
