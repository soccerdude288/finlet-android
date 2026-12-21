package app.finlet.android.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.finlet.android.AppGraph
import app.finlet.android.MainActivity
import app.finlet.core.download.DownloadManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps the process and the network awake while something is being saved.
 *
 * A dataSync foreground service rather than WorkManager or a user-initiated
 * job: the jobs need Android 14 (the Sony is on 9), WorkManager would be a new
 * dependency that runs the same service underneath, and the 6-hour daily limit
 * on dataSync starts at Android 15 ([onTimeout]; the Chromecast is on 14).
 *
 * It owns no work. The queue is the manager's, so a service the system will
 * not start costs nothing but being killed sooner, and whatever was cut off
 * carries on from its partial file the next time the process runs. Coming to
 * the front starts it again ([ensureRunning]): that is when the system allows
 * it, and when a day's used-up allowance starts over.
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            AppGraph.downloads.awaitLoaded()
            // Restarted by the system: let the queue say it has work first.
            if (!AppGraph.downloads.isTransferring.value) AppGraph.downloads.wake()
            delay(START_GRACE_MS)
            do {
                AppGraph.downloads.isTransferring.first { !it }
                delay(SETTLE_MS)
                // Refused when it was started again meanwhile: that start's work is not done.
            } while (AppGraph.downloads.isTransferring.value || !stopSelfResult(lastStartId))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
        } catch (_: IllegalStateException) {
            // Not allowed from the background, or over today's limit.
            stopSelf()
            return START_NOT_STICKY
        }
        holdAwake()
        return START_STICKY
    }

    /** Android 15 and later: today's dataSync allowance is used up. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun holdAwake() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Finlet:download")
                .apply { setReferenceCounted(false) }
        }
        wakeLock?.acquire(MAX_AWAKE_MS)
        if (wifiLock == null) {
            wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Finlet:download")
                ?.apply { setReferenceCounted(false) }
        }
        wifiLock?.acquire()
    }

    /** Names no title: a notification is there for every profile. */
    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Saving titles", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Finlet is saving titles to this TV")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 41
        private const val START_GRACE_MS = 2_000L

        /** Long enough for [follow] to see the queue empty before the next one starts it. */
        private const val SETTLE_MS = 1_000L
        private const val MAX_AWAKE_MS = 6L * 60 * 60 * 1000

        /** Starts the service whenever something is being transferred. */
        suspend fun follow(context: Context, manager: DownloadManager) {
            manager.isTransferring.collect { ensureRunning(context, manager) }
        }

        /**
         * Starts the service if something is being transferred and it isn't
         * running: an earlier start may have been refused, or its time run out.
         */
        fun ensureRunning(context: Context, manager: DownloadManager) {
            if (!manager.isTransferring.value) return
            // Refused while the app is in the background; the transfer goes on regardless.
            runCatching { context.startForegroundService(Intent(context, DownloadService::class.java)) }
        }

        /** Wi-Fi and Ethernet both count; a mobile connection alone does not. */
        fun networkAllowed(context: Context): Boolean {
            val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return true
            val capabilities = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities) ?: return false
            return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        }
    }
}
