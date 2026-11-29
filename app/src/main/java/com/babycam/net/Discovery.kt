package com.babycam.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address

/** mDNS / DNS-SD so a remembered camera is found again even if its IP changed. */
object Discovery {
    private const val TAG = "BabyCamNsd"
    private const val TYPE = "_babycam._tcp"
    private const val RESOLVE_ATTEMPTS = 4
    private const val RESOLVE_RETRY_MS = 400L
    private const val REGISTER_RETRY_MS = 5000L

    private val main = Handler(Looper.getMainLooper())

    fun serviceName(cameraId: String) = "BabyCam-$cameraId"

    /**
     * Advertises the camera. A failed registration is retried every few seconds, and [restart]
     * re-announces it after a network change (older Android versions do not do this on their own).
     */
    class Advertiser(ctx: Context, private val cameraId: String, private val port: Int) {
        private val nsd = ctx.getSystemService(NsdManager::class.java)
        private var listener: NsdManager.RegistrationListener? = null
        private var stopped = true
        private val retry = Runnable { if (!stopped && listener == null) register() }

        fun start() {
            main.post {
                stopped = false
                if (listener == null) register()
            }
        }

        /** Unregisters and registers again, e.g. after the Wi-Fi network changed. */
        fun restart() {
            main.post {
                if (stopped) return@post
                unregister()
                register()
            }
        }

        fun stop() {
            main.post {
                stopped = true
                main.removeCallbacks(retry)
                unregister()
            }
        }

        private fun register() {
            val info = NsdServiceInfo().apply {
                serviceName = serviceName(cameraId)
                serviceType = TYPE
                port = this@Advertiser.port
                setAttribute("id", cameraId)
            }
            val l = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) { Log.i(TAG, "registered ${info.serviceName}") }
                override fun onRegistrationFailed(info: NsdServiceInfo, err: Int) {
                    Log.w(TAG, "register failed $err, retrying")
                    main.post {
                        if (listener === this) listener = null
                        main.removeCallbacks(retry)
                        main.postDelayed(retry, REGISTER_RETRY_MS)
                    }
                }
                override fun onServiceUnregistered(info: NsdServiceInfo) {}
                override fun onUnregistrationFailed(info: NsdServiceInfo, err: Int) {}
            }
            listener = l
            runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
                .onFailure {
                    Log.w(TAG, "register error", it)
                    listener = null
                    main.postDelayed(retry, REGISTER_RETRY_MS)
                }
        }

        private fun unregister() {
            listener?.let { runCatching { nsd.unregisterService(it) } }
            listener = null
        }
    }

    /** Looks for the camera with [cameraId] on the LAN. Returns host to port, or null on timeout. */
    suspend fun find(ctx: Context, cameraId: String, timeoutMs: Long): Pair<String, Int>? {
        val nsd = ctx.getSystemService(NsdManager::class.java)
        val result = CompletableDeferred<Pair<String, Int>?>()
        val wanted = serviceName(cameraId)

        // Android 12/13 allow only one resolve at a time and fail others with FAILURE_ALREADY_ACTIVE,
        // so a failed resolve is retried a few times instead of being dropped.
        fun resolve(info: NsdServiceInfo, attempt: Int) {
            if (result.isCompleted) return
            @Suppress("DEPRECATION")
            runCatching {
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, err: Int) {
                        Log.w(TAG, "resolve failed $err (attempt $attempt)")
                        if (attempt < RESOLVE_ATTEMPTS) main.postDelayed({ resolve(info, attempt + 1) }, RESOLVE_RETRY_MS)
                    }
                    override fun onServiceResolved(r: NsdServiceInfo) {
                        val host = hostOf(r) ?: return
                        if (LanUtils.isPrivateLiteral(host)) result.complete(host to r.port)
                    }
                })
            }.onFailure { Log.w(TAG, "resolve error", it) }
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, err: Int) { result.complete(null) }
            override fun onStopDiscoveryFailed(type: String, err: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                if (!info.serviceName.startsWith(wanted)) return
                resolve(info, 1)
            }
        }

        runCatching { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { return null }
        return try {
            withTimeoutOrNull(timeoutMs) { result.await() }
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }

    private fun hostOf(r: NsdServiceInfo): String? {
        val addr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            r.hostAddresses.firstOrNull { it is Inet4Address } ?: r.hostAddresses.firstOrNull()
        } else {
            @Suppress("DEPRECATION") r.host
        }
        return addr?.hostAddress
    }
}
