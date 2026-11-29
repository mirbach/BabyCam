package com.babycam.pairing

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.babycam.net.WireJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A paired device. [key] is the base64 long-term key (kept in memory unwrapped). */
data class Peer(
    val id: String,
    val name: String,
    val key: String,
    val ip: String? = null,
    val port: Int? = null,
) {
    val keyBytes: ByteArray get() = Crypto.unb64OrNull(key) ?: ByteArray(0)
}

@Serializable
private data class StoredPeer(
    val id: String,
    val name: String,
    val wrappedKey: String,
    val ip: String? = null,
    val port: Int? = null,
    /**
     * How the key was made. Version 1 keys came from the QR secret alone, so anyone who had seen the code
     * and recorded one connection could work them out; they are dropped and the phones pair again.
     */
    val kv: Int = 1,
)

/** Key version written by this app; see [StoredPeer.kv]. */
private const val KEY_VERSION = 2

/** Encrypts pairing keys at rest with an AES-GCM key that never leaves the Android Keystore. */
private object KeyWrap {
    private const val ALIAS = "babycam_wrap"
    private const val TRANSFORM = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    fun wrap(plain: ByteArray): String {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key())
        return Crypto.b64(c.iv + c.doFinal(plain))
    }

    fun unwrap(s: String): ByteArray? = runCatching {
        val bytes = Crypto.unb64OrNull(s) ?: return null
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        c.doFinal(bytes, 12, bytes.size - 12)
    }.getOrNull()
}

/**
 * Persistent identity + pairings.
 * - viewers: devices allowed to watch this phone when it is a camera
 * - cameras: cameras this phone can watch when it is a viewer
 */
object PairingStore {
    private const val PREFS = "babycam"
    private const val K_ID = "device_id"
    private const val K_VIEWERS = "paired_viewers"
    private const val K_CAMERAS = "paired_cameras"
    private const val K_REPAIR_NOTICE = "repair_notice"
    private val listSer = ListSerializer(StoredPeer.serializer())

    private lateinit var prefs: SharedPreferences

    lateinit var deviceId: String
        private set
    var deviceName: String = "Phone"
        private set

    private val _viewers = MutableStateFlow<List<Peer>>(emptyList())
    val viewers: StateFlow<List<Peer>> = _viewers.asStateFlow()
    private val _cameras = MutableStateFlow<List<Peer>>(emptyList())
    val cameras: StateFlow<List<Peer>> = _cameras.asStateFlow()

    /** True after an update removed pairings made the old way, until the user dismisses the notice. */
    private val _rePairNotice = MutableStateFlow(false)
    val rePairNotice: StateFlow<Boolean> = _rePairNotice.asStateFlow()

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        deviceId = prefs.getString(K_ID, null) ?: Crypto.hex(Crypto.random(6)).also {
            prefs.edit().putString(K_ID, it).apply()
        }
        deviceName = runCatching { Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME) }
            .getOrNull()?.takeIf { it.isNotBlank() }
            ?: "${Build.MANUFACTURER} ${Build.MODEL}"
        _viewers.value = load(K_VIEWERS)
        _cameras.value = load(K_CAMERAS)
        _rePairNotice.value = prefs.getBoolean(K_REPAIR_NOTICE, false)
    }

    fun dismissRePairNotice() {
        _rePairNotice.value = false
        prefs.edit().remove(K_REPAIR_NOTICE).apply()
    }

    private fun load(k: String): List<Peer> {
        val raw = prefs.getString(k, null) ?: return emptyList()
        val stored = runCatching { WireJson.decodeFromString(listSer, raw) }.getOrDefault(emptyList())
        val (current, old) = stored.partition { it.kv >= KEY_VERSION }
        val peers = current.mapNotNull { s ->
            KeyWrap.unwrap(s.wrappedKey)?.let { Peer(s.id, s.name, Crypto.b64(it), s.ip, s.port) }
        }
        if (old.isNotEmpty()) {
            save(k, peers)
            prefs.edit().putBoolean(K_REPAIR_NOTICE, true).apply()
        }
        return peers
    }

    private fun save(k: String, list: List<Peer>) {
        val stored = list.map { StoredPeer(it.id, it.name, KeyWrap.wrap(it.keyBytes), it.ip, it.port, KEY_VERSION) }
        prefs.edit().putString(k, WireJson.encodeToString(listSer, stored)).apply()
    }

    // ---- camera role: paired viewers ----

    fun viewerKey(id: String): ByteArray? = _viewers.value.firstOrNull { it.id == id }?.keyBytes

    @Synchronized
    fun addViewer(id: String, name: String, key: ByteArray) {
        val l = _viewers.value.filterNot { it.id == id } + Peer(id, name, Crypto.b64(key))
        _viewers.value = l
        save(K_VIEWERS, l)
    }

    @Synchronized
    fun removeViewer(id: String) {
        val l = _viewers.value.filterNot { it.id == id }
        _viewers.value = l
        save(K_VIEWERS, l)
    }

    // ---- viewer role: paired cameras ----

    fun camera(id: String): Peer? = _cameras.value.firstOrNull { it.id == id }

    @Synchronized
    fun upsertCamera(p: Peer) {
        val l = _cameras.value.filterNot { it.id == p.id } + p
        _cameras.value = l
        save(K_CAMERAS, l)
    }

    @Synchronized
    fun updateCameraAddress(id: String, ip: String, port: Int, name: String) {
        val cur = camera(id) ?: return
        if (cur.ip == ip && cur.port == port && cur.name == name) return
        val l = _cameras.value.map { if (it.id == id) it.copy(ip = ip, port = port, name = name) else it }
        _cameras.value = l
        save(K_CAMERAS, l)
    }

    @Synchronized
    fun removeCamera(id: String) {
        val l = _cameras.value.filterNot { it.id == id }
        _cameras.value = l
        save(K_CAMERAS, l)
    }
}
