package app.finlet.android.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper

/**
 * ConnectivityManager callback that fires [onBecameReachable] once when the
 * device transitions from unreachable → reachable. Feeds SessionStore recovery
 * and the player's stall auto-retry (Phase 2 / Phase 6).
 *
 * Callbacks are delivered on the main looper so callers can touch ExoPlayer
 * and Compose state safely.
 */
class NetworkMonitor(
    context: Context,
    private val onBecameUnreachable: () -> Unit = {},
    private val onBecameReachable: () -> Unit,
) {
    private val connectivity =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE)
            as ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var wasReachable: Boolean? = null
    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = evaluate()
        override fun onLost(network: Network) = evaluate()
        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities,
        ) = evaluate()
    }

    fun start() {
        if (registered) return
        wasReachable = isCurrentlyReachable()
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        connectivity.registerNetworkCallback(request, callback, mainHandler)
        registered = true
    }

    fun stop() {
        if (!registered) return
        runCatching { connectivity.unregisterNetworkCallback(callback) }
        registered = false
    }

    /** Test / manual inject: simulate a reachable edge. */
    fun notifyReachableForTest() {
        val previously = wasReachable
        wasReachable = true
        if (previously == false) onBecameReachable()
    }

    private fun evaluate() {
        val now = isCurrentlyReachable()
        val previously = wasReachable
        wasReachable = now
        if (previously == false && now) onBecameReachable()
        if (previously == true && !now) onBecameUnreachable()
    }

    private fun isCurrentlyReachable(): Boolean {
        val network = connectivity.activeNetwork ?: return false
        val caps = connectivity.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
