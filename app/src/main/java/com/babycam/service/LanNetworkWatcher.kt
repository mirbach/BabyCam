package com.babycam.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

/**
 * Tracks the phone's Wi-Fi / Ethernet networks, whether or not they have internet access.
 * [onChange] runs on a ConnectivityManager thread whenever one appears, disappears or changes address.
 */
class LanNetworkWatcher(ctx: Context, private val onChange: () -> Unit) {
    private val cm = ctx.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val networks = LinkedHashSet<Network>()
    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(networks) { networks += network }
            onChange()
        }

        override fun onLost(network: Network) {
            synchronized(networks) { networks -= network }
            onChange()
        }

        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = onChange()
    }

    /** The newest LAN network, or null when there is none (e.g. this phone is the hotspot itself). */
    val current: Network? get() = synchronized(networks) { networks.lastOrNull() }

    val hasLan: Boolean get() = current != null

    fun start() {
        if (registered) return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            // A home network whose internet is down is exactly the case we must still handle.
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching { cm.registerNetworkCallback(request, callback) }.onSuccess { registered = true }
    }

    fun stop() {
        if (!registered) return
        runCatching { cm.unregisterNetworkCallback(callback) }
        registered = false
        synchronized(networks) { networks.clear() }
    }
}
