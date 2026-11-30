package com.babycam.motion

import android.content.Context
import android.util.Log
import com.babycam.net.WireJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.io.File

/** One recorded clip. Also sent to viewers, so field names stay short. */
@Serializable
data class ClipInfo(
    /** Start time in ms since 1970 as 13 digits; also the file name. */
    val id: String,
    /** Start time, ms since 1970, camera phone clock. */
    val start: Long,
    /** Length in ms. */
    val dur: Long,
    /** File size in bytes. */
    val size: Long,
    /** Has a sound track. */
    val snd: Boolean = false,
)

/**
 * Clips on the camera phone, in app-private storage (not in the gallery, not readable by other apps, not backed up).
 * Per clip: `<id>.mp4`, `<id>.jpg` (thumbnail) and `<id>.json` ([ClipInfo]). A clip being written is `<id>.part`.
 * Old clips are removed after [MAX_AGE_MS], and the oldest ones whenever all clips together pass [MAX_BYTES].
 */
object ClipStore {
    private const val TAG = "BabyCamClips"
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    const val MAX_BYTES = 2L * 1024 * 1024 * 1024
    /** No new clip is started with less free space than this. */
    const val MIN_FREE_BYTES = 500L * 1024 * 1024

    private val ID = Regex("[0-9]{13}")

    private val _clips = MutableStateFlow<List<ClipInfo>>(emptyList())
    /** Newest first. */
    val clips: StateFlow<List<ClipInfo>> = _clips.asStateFlow()

    @Volatile
    private var app: Context? = null

    fun init(ctx: Context) {
        app = ctx.applicationContext
        Thread({ runCatching { cleanUp() } }, "BabyCamClipInit").start()
    }

    /** Only ids made here are accepted from the network, so no path can be smuggled in. */
    fun isValidId(id: String?) = id != null && ID.matches(id)

    fun idFor(startMs: Long): String = startMs.toString().padStart(13, '0').takeLast(13)

    private fun dir(): File? = app?.let { File(it.filesDir, "clips").apply { mkdirs() } }

    fun partFile(id: String): File? = dir()?.let { File(it, "$id.part") }
    fun video(id: String): File? = file(id, "mp4")
    fun thumb(id: String): File? = file(id, "jpg")

    private fun file(id: String, ext: String): File? {
        if (!isValidId(id)) return null
        return dir()?.let { File(it, "$id.$ext") }?.takeIf { it.isFile }
    }

    fun hasRoom(): Boolean = (dir()?.usableSpace ?: 0L) > MIN_FREE_BYTES

    /** Stores a finished clip ([partFile] becomes the video) and applies the limits. */
    @Synchronized
    fun commit(info: ClipInfo, thumbnail: ByteArray?): ClipInfo? {
        val d = dir() ?: return null
        val part = File(d, "${info.id}.part")
        val mp4 = File(d, "${info.id}.mp4")
        if (!part.renameTo(mp4)) {
            part.delete()
            return null
        }
        val done = info.copy(size = mp4.length())
        runCatching { thumbnail?.let { File(d, "${info.id}.jpg").writeBytes(it) } }
        runCatching { File(d, "${info.id}.json").writeText(WireJson.encodeToString(ClipInfo.serializer(), done)) }
        reload()
        enforceLimits()
        return done
    }

    @Synchronized
    fun delete(id: String): Boolean {
        if (!isValidId(id)) return false
        val d = dir() ?: return false
        var any = false
        for (ext in listOf("mp4", "jpg", "json", "part")) any = File(d, "$id.$ext").delete() || any
        reload()
        return any
    }

    @Synchronized
    fun deleteAll() {
        dir()?.listFiles()?.forEach { it.delete() }
        reload()
    }

    /** Leftovers of a clip cut short by a crash are deleted; then the limits are applied. */
    @Synchronized
    fun cleanUp() {
        dir()?.listFiles { f -> f.name.endsWith(".part") }?.forEach { it.delete() }
        reload()
        enforceLimits()
    }

    @Synchronized
    fun enforceLimits(now: Long = System.currentTimeMillis()) {
        val doomed = pickForDeletion(_clips.value, now, MAX_AGE_MS, MAX_BYTES)
        if (doomed.isEmpty()) return
        val d = dir() ?: return
        doomed.forEach { id -> listOf("mp4", "jpg", "json").forEach { File(d, "$id.$it").delete() } }
        Log.i(TAG, "removed ${doomed.size} old clips")
        reload()
    }

    @Synchronized
    private fun reload() {
        val d = dir() ?: return
        val list = d.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
            val info = runCatching { WireJson.decodeFromString(ClipInfo.serializer(), f.readText()) }.getOrNull()
            when {
                info == null || !isValidId(info.id) || !File(d, "${info.id}.mp4").isFile -> {
                    f.delete()
                    null
                }
                else -> info
            }
        }
        _clips.value = list.sortedByDescending { it.start }
    }

    /** Ids to delete: everything older than [maxAgeMs], then the oldest until the rest fit in [maxBytes]. */
    internal fun pickForDeletion(clips: List<ClipInfo>, now: Long, maxAgeMs: Long, maxBytes: Long): List<String> {
        val doomed = ArrayList<String>()
        var total = 0L
        var full = false
        for (c in clips.sortedByDescending { it.start }) {
            if (!full && total + c.size > maxBytes) full = true
            if (full || now - c.start > maxAgeMs) doomed += c.id else total += c.size
        }
        return doomed
    }
}
