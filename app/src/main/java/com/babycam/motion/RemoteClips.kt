package com.babycam.motion

import android.content.Context
import android.util.Log
import com.babycam.net.Msg
import com.babycam.net.WireJson
import kotlinx.serialization.builtins.ListSerializer
import com.babycam.pairing.Crypto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Viewer side: the clips on the camera this phone is connected to. Lists them, fetches thumbnails and clips over the
 * encrypted connection, and keeps them in this app's cache (per camera), so a clip is fetched only once.
 * Cached clips the camera no longer has are removed whenever the full list arrives, and all of a camera's are
 * removed when it is unpaired.
 */
object RemoteClips {
    private const val TAG = "BabyCamRemoteClips"
    /** Pieces asked for at once while fetching a clip. */
    private const val WINDOW = 4
    private const val LIST_FILE = "list.json"

    data class State(
        /** Connected to a camera that has clips (sends movement settings). */
        val available: Boolean = false,
        val cameraId: String? = null,
        val clips: List<ClipInfo> = emptyList(),
        val loading: Boolean = false,
        val loaded: Boolean = false,
        val thumbs: Map<String, File> = emptyMap(),
        /** Clip being fetched, and how far (0..1). */
        val downloading: String? = null,
        val progress: Float = 0f,
        /** Clips in the cache, ready to play. */
        val ready: Map<String, File> = emptyMap(),
        /** The last fetch that failed. */
        val failed: String? = null,
        /** Clips saved to this phone's videos (Movies/BabyCam). */
        val saved: Set<String> = emptySet(),
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "BabyCamRemoteClips") }

    /** Set and cleared on the main thread; also read by the player's loader thread. */
    @Volatile
    private var send: ((Msg) -> Unit)? = null
    private val streams = ConcurrentHashMap<String, ClipStream>()

    // Only touched on the main thread.
    private var dir: File? = null
    private val listPages = ArrayList<ClipInfo>()
    private val thumbsAsked = HashSet<String>()
    private var download: Download? = null
    private var app: Context? = null
    /** Saved to the phone's videos once the fetch is done. */
    private var saveWhenReady: String? = null

    private class Download(val id: String, val part: File, val raf: RandomAccessFile) {
        var size = -1L
        var nextOff = 0L
        var received = 0L
        var inFlight = 0
        val got = HashSet<Long>()
        val requested = HashSet<Long>()
    }

    /** A connection to [cameraId] is up; [sender] sends sealed messages to it. Main thread. */
    fun attach(ctx: Context, cameraId: String, sender: (Msg) -> Unit) {
        select(ctx, cameraId)
        if (send !== sender) {
            // A different connection (e.g. the library's) was attached: its fetches cannot continue on this one.
            streams.values.forEach { it.fail("connection changed") }
            streams.clear()
            abortDownload()
        }
        send = sender
    }

    /**
     * Shows [cameraId]'s recordings as last seen (list, thumbnails, fetched clips), before or without a connection.
     * Main thread.
     */
    fun select(ctx: Context, cameraId: String) {
        app = ctx.applicationContext
        val d = cacheDir(ctx, cameraId)
        dir = d
        if (_state.value.cameraId == cameraId) return
        if (send != null) detach()
        thumbsAsked.clear()
        val cached = runCatching {
            WireJson.decodeFromString(ListSerializer(ClipInfo.serializer()), File(d, LIST_FILE).readText())
        }.getOrNull()
        _state.value = State(
            cameraId = cameraId, thumbs = scan(d, "jpg"), ready = scan(d, "mp4"), saved = SavedClips.get(ctx, cameraId),
            clips = cached.orEmpty(), loaded = cached != null,
        )
    }

    /** Detaches only if [sender] is still the connection in use. */
    fun detachIf(sender: (Msg) -> Unit) {
        if (send === sender) detach()
    }

    /** Whether recordings for [cameraId] can be fetched right now. */
    fun connectedTo(cameraId: String) = send != null && _state.value.cameraId == cameraId && _state.value.available

    /** The camera answered with its movement settings, so it knows the clip requests too. */
    fun markAvailable() {
        if (!_state.value.available) _state.update { it.copy(available = true) }
    }

    /** The connection ended. Main thread. */
    fun detach() {
        send = null
        streams.values.forEach { it.fail("connection to the camera ended") }
        streams.clear()
        abortDownload()
        thumbsAsked.clear()
        _state.update { it.copy(available = false, loading = false) }
    }

    fun refresh() {
        val s = send ?: return
        listPages.clear()
        _state.update { it.copy(loading = true) }
        s(Msg(t = Msg.CLIP_LIST, off = 0))
    }

    fun loadThumb(id: String) {
        if (!ClipStore.isValidId(id) || _state.value.thumbs.containsKey(id) || !thumbsAsked.add(id)) return
        send?.invoke(Msg(t = Msg.CLIP_THUMB, clip = id))
    }

    /** Fetches [id] into the cache, one clip at a time. */
    fun fetch(id: String) {
        val s = send ?: return
        val d = dir ?: return
        if (!ClipStore.isValidId(id) || download != null || _state.value.ready.containsKey(id)) return
        val part = File(d, "$id.part")
        val raf = runCatching { RandomAccessFile(part, "rw").apply { setLength(0) } }.getOrNull() ?: return
        val dl = Download(id, part, raf)
        download = dl
        _state.update { it.copy(downloading = id, progress = 0f, failed = null) }
        dl.inFlight = 1
        dl.requested += 0L
        dl.nextOff = ClipServer.CHUNK.toLong()
        s(Msg(t = Msg.CLIP_GET, clip = id, off = 0))
    }

    /** Fetches [id] if needed, then saves it to this phone's videos, in Movies/BabyCam. */
    fun download(id: String) {
        if (!ClipStore.isValidId(id) || id in _state.value.saved) return
        saveWhenReady = id
        val ready = _state.value.ready[id]
        if (ready != null) save(id, ready) else fetch(id)
    }

    private fun save(id: String, file: File) {
        saveWhenReady = null
        val ctx = app ?: return
        val cameraId = _state.value.cameraId ?: return
        val start = _state.value.clips.firstOrNull { it.id == id }?.start ?: id.toLong()
        io.execute {
            if (SavedClips.save(ctx, cameraId, id, start, file)) {
                _state.update { it.copy(saved = it.saved + id) }
            } else {
                _state.update { it.copy(failed = id) }
            }
        }
    }

    fun delete(id: String) {
        if (!ClipStore.isValidId(id)) return
        send?.invoke(Msg(t = Msg.CLIP_DEL, clip = id))
    }

    /** Handles a clip message from the camera; false if [m] is something else. Main thread. */
    fun onMessage(m: Msg): Boolean {
        when (m.t) {
            Msg.CLIP_LIST -> onList(m)
            Msg.CLIP_NEW -> {
                val new = m.clips.orEmpty().filter { ClipStore.isValidId(it.id) }
                if (_state.value.loaded && new.isNotEmpty()) {
                    _state.update { st -> st.copy(clips = (new + st.clips).distinctBy { it.id }.sortedByDescending { it.start }) }
                }
            }
            Msg.CLIP_THUMB -> onThumb(m)
            Msg.CLIP_DATA -> onData(m)
            Msg.CLIP_DEL -> {
                val id = m.clip?.takeIf { ClipStore.isValidId(it) } ?: return true
                removeCached(id)
                _state.update { st -> st.copy(clips = st.clips.filterNot { it.id == id }) }
            }
            else -> return false
        }
        return true
    }

    private fun onList(m: Msg) {
        listPages += m.clips.orEmpty().filter { ClipStore.isValidId(it.id) }
        if (m.more == true) {
            send?.invoke(Msg(t = Msg.CLIP_LIST, off = listPages.size.toLong()))
            return
        }
        val clips = listPages.distinctBy { it.id }.sortedByDescending { it.start }
        listPages.clear()
        _state.update { it.copy(clips = clips, loading = false, loaded = true) }
        // Remembered, so the library shows the list while the camera is out of reach.
        dir?.let { d ->
            val json = WireJson.encodeToString(ListSerializer(ClipInfo.serializer()), clips)
            io.execute { runCatching { File(d, LIST_FILE).writeText(json) } }
        }
        // The camera deleted these (age or space limit, or someone deleted them): drop our copies too.
        val keep = clips.mapTo(HashSet()) { it.id }
        val st = _state.value
        (st.thumbs.keys + st.ready.keys).filter { it !in keep && it != st.downloading }.forEach { removeCached(it) }
    }

    private fun onThumb(m: Msg) {
        val id = m.clip?.takeIf { ClipStore.isValidId(it) } ?: return
        val bytes = m.data?.let { Crypto.unb64OrNull(it) } ?: return
        val d = dir ?: return
        io.execute {
            val f = File(d, "$id.jpg")
            if (runCatching { f.writeBytes(bytes) }.isSuccess) _state.update { it.copy(thumbs = it.thumbs + (id to f)) }
        }
    }

    /**
     * Starts or joins playback of [id] straight from the camera; null when not connected. Any thread.
     * The player and a download can read the same clip at once: each takes only the pieces it asked for.
     */
    fun openStream(id: String): ClipStream? {
        if (!ClipStore.isValidId(id) || send == null) return null
        return streams.computeIfAbsent(id) { ClipStream(id) { m -> send?.invoke(m) } }
    }

    /** The player for [id] closed. */
    fun closeStream(id: String) {
        streams.remove(id)?.fail("closed")
    }

    private fun onData(m: Msg) {
        val off = m.off ?: -1L
        val bytes = m.data?.let { Crypto.unb64OrNull(it) }
        m.clip?.let { streams[it] }?.onData(off, m.size, bytes)
        val dl = download ?: return
        if (m.clip != dl.id || !dl.requested.remove(off)) return
        dl.inFlight--
        val size = m.size
        if (size == null || bytes == null || off < 0 || off + bytes.size > size || (dl.size >= 0 && dl.size != size)) {
            Log.w(TAG, "clip ${dl.id} is not available")
            abortDownload(failed = true)
            return
        }
        dl.size = size
        if (dl.got.add(off)) {
            dl.received += bytes.size
            val raf = dl.raf
            io.execute { runCatching { raf.seek(off); raf.write(bytes) } }
        }
        while (dl.inFlight < WINDOW && dl.nextOff < size) {
            send?.invoke(Msg(t = Msg.CLIP_GET, clip = dl.id, off = dl.nextOff))
            dl.requested += dl.nextOff
            dl.nextOff += ClipServer.CHUNK
            dl.inFlight++
        }
        _state.update { it.copy(progress = if (size > 0) dl.received.toFloat() / size else 1f) }
        if (dl.received >= size) finishDownload(dl)
    }

    private fun finishDownload(dl: Download) {
        download = null
        io.execute {
            runCatching { dl.raf.close() }
            val f = File(dl.part.parentFile, "${dl.id}.mp4")
            if (dl.part.renameTo(f)) {
                _state.update { it.copy(downloading = null, ready = it.ready + (dl.id to f)) }
                if (saveWhenReady == dl.id) android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (saveWhenReady == dl.id) save(dl.id, f)
                }
            } else {
                dl.part.delete()
                _state.update { it.copy(downloading = null, failed = dl.id) }
            }
        }
    }

    private fun abortDownload(failed: Boolean = false) {
        val dl = download ?: return
        download = null
        if (saveWhenReady == dl.id) saveWhenReady = null
        io.execute {
            runCatching { dl.raf.close() }
            dl.part.delete()
        }
        _state.update { it.copy(downloading = null, failed = if (failed) dl.id else it.failed) }
    }

    private fun removeCached(id: String) {
        val d = dir ?: return
        io.execute {
            File(d, "$id.jpg").delete()
            File(d, "$id.mp4").delete()
        }
        thumbsAsked.remove(id)
        _state.update { it.copy(thumbs = it.thumbs - id, ready = it.ready - id) }
    }

    /** The last known clips of [cameraId], newest first, with their cached thumbnails. Blocking; off the main thread. */
    fun cachedPreview(ctx: Context, cameraId: String): List<Pair<ClipInfo, File?>> {
        val d = cacheDir(ctx, cameraId)
        val list = runCatching {
            WireJson.decodeFromString(ListSerializer(ClipInfo.serializer()), File(d, LIST_FILE).readText())
        }.getOrNull().orEmpty()
        return list.map { c -> c to File(d, "${c.id}.jpg").takeIf { ClipStore.isValidId(c.id) && it.isFile } }
    }

    /** Deletes everything cached for [cameraId], e.g. after unpairing it. */
    fun deleteCache(ctx: Context, cameraId: String) {
        val d = cacheDir(ctx, cameraId)
        io.execute { d.deleteRecursively() }
        SavedClips.forget(ctx, cameraId)
        if (_state.value.cameraId == cameraId) _state.value = State()
    }

    private fun cacheDir(ctx: Context, cameraId: String): File {
        val safe = cameraId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)
        return File(ctx.cacheDir, "clips/$safe").apply { mkdirs() }
    }

    private fun scan(d: File, ext: String): Map<String, File> =
        d.listFiles { f -> f.name.endsWith(".$ext") }.orEmpty()
            .filter { ClipStore.isValidId(it.nameWithoutExtension) }
            .associateBy { it.nameWithoutExtension }
}
