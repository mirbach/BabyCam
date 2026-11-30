package com.babycam.motion

import com.babycam.net.Msg
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Viewer side: one clip on the camera, read on demand for the player. The player's loader thread asks for bytes at a
 * position; the pieces around it (and a few ahead) are requested from the camera, and [read] waits for the one it
 * needs. Recent pieces are kept, so the player's jumps (an MP4's index sits at the end of the file) stay cheap.
 * Nothing is written to storage.
 */
class ClipStream internal constructor(val id: String, private val send: (Msg) -> Unit) {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val pieces = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>) = size > KEEP
    }
    private val requested = HashSet<Long>()
    private var size = -1L
    private var error: String? = null

    /** The clip's size in bytes; waits for the camera's first answer. */
    fun size(): Long = lock.withLock {
        if (size < 0) request(0)
        await { size >= 0 }
        size
    }

    /** Reads up to [len] bytes at [pos] into [buf]; returns the count, or -1 at the end. */
    fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int = lock.withLock {
        val total = size
        if (total in 0..pos) return -1
        val start = pos - pos % CHUNK
        var next = start
        while (next < start + AHEAD * CHUNK.toLong() && (total < 0 || next < total)) {
            request(next)
            next += CHUNK
        }
        await { pieces.containsKey(start) }
        val piece = pieces[start]!!
        val from = (pos - start).toInt()
        if (from >= piece.size) return -1
        val n = minOf(len, piece.size - from)
        System.arraycopy(piece, from, buf, off, n)
        n
    }

    /** A piece arrived from the camera (main thread). Returns false if it was not asked for here. */
    internal fun onData(off: Long, total: Long?, bytes: ByteArray?): Boolean = lock.withLock {
        if (!requested.remove(off)) return false
        if (total == null || bytes == null) {
            error = "clip not available"
        } else {
            size = total
            pieces[off] = bytes
        }
        changed.signalAll()
        true
    }

    internal fun fail(reason: String) = lock.withLock {
        if (error == null) error = reason
        changed.signalAll()
    }

    private fun request(off: Long) {
        if (pieces.containsKey(off) || !requested.add(off)) return
        send(Msg(t = Msg.CLIP_GET, clip = id, off = off))
    }

    private inline fun await(ready: () -> Boolean) {
        var left = TIMEOUT_NS
        while (!ready()) {
            error?.let { throw IOException(it) }
            if (left <= 0) {
                requested.clear() // asked again on the next read
                throw IOException("camera did not answer")
            }
            left = changed.awaitNanos(left)
        }
    }

    private companion object {
        const val CHUNK = ClipServer.CHUNK
        /** Pieces asked for ahead of the one being read: 8 x 24 KB, a few seconds of video. */
        const val AHEAD = 8
        /** Pieces kept in memory, about 1.5 MB. */
        const val KEEP = 64
        const val TIMEOUT_NS = 15_000_000_000L
    }
}
