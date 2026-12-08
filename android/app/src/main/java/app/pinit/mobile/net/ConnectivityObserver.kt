package app.pinit.mobile.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper

class ConnectivityObserver(context: Context) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    private var activeCallback: ConnectivityManager.NetworkCallback? = null
    private var listener: ((Boolean) -> Unit)? = null
    private var lastReportedOnline: Boolean? = null

    fun isOnline(): Boolean {
        val network = connectivityManager.activeNetwork ?: return false
        return hasValidatedInternet(network)
    }

    fun start(onChanged: (Boolean) -> Unit) {
        stop()
        val callback = createCallback()
        synchronized(lock) {
            listener = onChanged
            activeCallback = callback
            lastReportedOnline = null
        }
        runCatching { connectivityManager.registerDefaultNetworkCallback(callback) }
            .onFailure {
                synchronized(lock) {
                    if (activeCallback === callback) {
                        activeCallback = null
                        listener = null
                    }
                }
            }
        notifyIfChanged(isOnline())
    }

    fun stop() {
        val callback = synchronized(lock) {
            val existing = activeCallback
            activeCallback = null
            listener = null
            lastReportedOnline = null
            existing
        }
        if (callback != null) {
            runCatching { connectivityManager.unregisterNetworkCallback(callback) }
        }
    }

    private fun createCallback(): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                notifyIfChanged(hasValidatedInternet(network))
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                notifyIfChanged(isValidatedInternet(capabilities))
            }

            override fun onLost(network: Network) {
                val active = connectivityManager.activeNetwork
                val online = active != null && active != network && hasValidatedInternet(active)
                notifyIfChanged(online)
            }
        }

    private fun notifyIfChanged(online: Boolean) {
        val target = synchronized(lock) {
            if (listener == null || lastReportedOnline == online) return
            lastReportedOnline = online
            listener
        } ?: return
        mainHandler.post {
            val stillActive = synchronized(lock) { listener === target }
            if (stillActive) target(online)
        }
    }

    private fun hasValidatedInternet(network: Network): Boolean {
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return isValidatedInternet(capabilities)
    }

    private fun isValidatedInternet(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
