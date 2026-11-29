package com.babycam.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tracks whether the phone's default network is a VPN. Many VPN apps (especially with "block connections
 * without VPN") stop the phones from reaching each other on the local network, so the UI warns about it.
 */
object VpnWatcher {
    private const val TAG = "BabyCamVpn"

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    @Volatile
    private var started = false

    fun start(ctx: Context) {
        if (started) return
        started = true
        val cm = ctx.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            _active.value = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    if (vpn != _active.value) Log.i(TAG, "VPN ${if (vpn) "on" else "off"}")
                    _active.value = vpn
                }

                override fun onLost(network: Network) {
                    _active.value = false
                }
            })
        }.onFailure { Log.w(TAG, "cannot watch the default network", it) }
    }
}
