package com.babycam.service

import android.content.Context
import android.util.Log
import com.babycam.motion.RemoteClips
import com.babycam.net.Discovery
import com.babycam.net.Msg
import com.babycam.net.PROTOCOL_VERSION
import com.babycam.net.SignalingClient
import com.babycam.net.ViewerHandshake
import com.babycam.pairing.PairingStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Viewer side: a recordings-only connection to a paired camera phone while the library is open. It uses the same
 * pairing key and encryption as watching, but starts no video, and works whether or not that phone is in camera mode
 * (as long as BabyCam shares recordings there). While this phone already watches that camera, its connection is used.
 */
object LibraryClient {
    private const val TAG = "BabyCamLibrary"
    private const val OPEN_TIMEOUT_MS = 3000L
    private const val SEARCH_TIMEOUT_MS = 5000L
    private const val RETRY_MS = 5000L

    enum class Status { IDLE, CONNECTING, CONNECTED, UNREACHABLE, OUTDATED }

    private val _status = MutableStateFlow(Status.IDLE)
    val status: StateFlow<Status> = _status.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    /** Shows [cameraId]'s recordings and connects to it until [close]. Main thread. */
    fun open(ctx: Context, cameraId: String) {
        val app = ctx.applicationContext
        RemoteClips.select(app, cameraId)
        job?.cancel()
        job = scope.launch {
            while (isActive) {
                val viewer = ViewerService.state.value
                if (viewer.active && viewer.cameraId == cameraId && viewer.status == ViewerService.Status.STREAMING) {
                    // Watching this camera already: its connection carries the recordings.
                    _status.value = if (RemoteClips.connectedTo(cameraId)) Status.CONNECTED else Status.CONNECTING
                    delay(1000)
                    continue
                }
                _status.value = Status.CONNECTING
                val outcome = try {
                    connectOnce(app, cameraId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.i(TAG, "library connection ended: ${e.message}")
                    Status.UNREACHABLE
                }
                _status.value = outcome
                if (outcome == Status.OUTDATED) return@launch
                delay(RETRY_MS)
            }
        }
    }

    fun close() {
        job?.cancel()
        job = null
        _status.value = Status.IDLE
    }

    /** One connection; returns how it ended. */
    private suspend fun connectOnce(ctx: Context, cameraId: String): Status {
        val peer = PairingStore.camera(cameraId) ?: return Status.UNREACHABLE
        val network = LanNetworkWatcher(ctx) {}
        network.start()
        try {
            val addresses = ArrayList<Pair<String, Int>>()
            if (peer.ip != null && peer.port != null) addresses += peer.ip to peer.port
            var client: SignalingClient? = null
            var at: Pair<String, Int>? = null
            for (a in addresses) {
                client = open(a, network)
                if (client != null) { at = a; break }
            }
            if (client == null) {
                val found = Discovery.find(ctx, cameraId, SEARCH_TIMEOUT_MS) ?: return Status.UNREACHABLE
                client = open(found, network) ?: return Status.UNREACHABLE
                at = found
            }
            try {
                val hs = ViewerHandshake(PairingStore.deviceId, PairingStore.deviceName, cameraId, peer.keyBytes, pairing = false, clipsOnly = true)
                client.sendSafe(hs.hello().encode())
                val challenge = client.receiveMsg()
                if (challenge.t == Msg.ERR) {
                    // An older BabyCam on the camera phone does not know recordings-only connections.
                    return if (challenge.reason == Msg.ERR_PROTOCOL || challenge.reason == Msg.ERR_OLD_VERSION) Status.OUTDATED
                    else Status.UNREACHABLE
                }
                if (challenge.v != PROTOCOL_VERSION) return Status.OUTDATED
                val res = hs.onChallenge(challenge) ?: return Status.UNREACHABLE
                client.sendSafe(res.auth.encode())
                val ok = client.receiveMsg()
                if (ok.t != Msg.OK) return Status.UNREACHABLE
                at?.let { PairingStore.updateCameraAddress(cameraId, it.first, it.second, res.cameraName) }

                val channel = res.channel
                val lock = Any()
                val sealed: (Msg) -> Unit = { m -> synchronized(lock) { client.sendSafe(channel.seal(m.encode())) } }
                RemoteClips.attach(ctx, cameraId, sealed)
                _status.value = Status.CONNECTED
                try {
                    for (raw in client.incoming) {
                        val m = channel.open(raw)?.let { Msg.decode(it) } ?: break
                        when (m.t) {
                            Msg.MOTION_CFG -> RemoteClips.markAvailable()
                            Msg.BYE -> break
                            else -> RemoteClips.onMessage(m)
                        }
                    }
                } finally {
                    RemoteClips.detachIf(sealed)
                }
                return Status.UNREACHABLE
            } finally {
                runCatching { client.close() }
            }
        } finally {
            network.stop()
        }
    }

    private suspend fun open(address: Pair<String, Int>, network: LanNetworkWatcher): SignalingClient? {
        val c = SignalingClient(address.first, address.second, network.current?.socketFactory)
        if (c.open(OPEN_TIMEOUT_MS)) return c
        // A lockdown VPN can refuse sockets bound to Wi-Fi; its own routing may still reach the LAN.
        val plain = SignalingClient(address.first, address.second, null)
        return if (plain.open(OPEN_TIMEOUT_MS)) plain else null
    }
}
