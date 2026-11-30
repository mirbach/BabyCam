package com.babycam.motion

import com.babycam.net.Msg
import com.babycam.pairing.Crypto
import java.io.RandomAccessFile
import java.util.concurrent.Executors

/**
 * Camera side: answers a paired viewer's clip requests over its encrypted signaling connection.
 * Files are read on a thread of its own, so a download never holds up signaling. Pieces are small enough that a
 * sealed message stays well under the WebSocket size cap, and the viewer asks for each one, which keeps memory flat.
 */
class ClipServer {
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "BabyCamClipServer") }

    /** Returns true when [m] was a clip request (handled), false for anything else. */
    fun handle(m: Msg, reply: (Msg) -> Unit): Boolean {
        when (m.t) {
            Msg.CLIP_LIST, Msg.CLIP_THUMB, Msg.CLIP_GET, Msg.CLIP_DEL -> Unit
            else -> return false
        }
        runCatching { io.execute { runCatching { serve(m, reply) } } }
        return true
    }

    private fun serve(m: Msg, reply: (Msg) -> Unit) {
        when (m.t) {
            Msg.CLIP_LIST -> {
                val all = ClipStore.clips.value
                val from = (m.off ?: 0L).coerceIn(0L, all.size.toLong()).toInt()
                val page = all.drop(from).take(PAGE)
                reply(Msg(t = Msg.CLIP_LIST, off = from.toLong(), clips = page, more = from + page.size < all.size))
            }
            Msg.CLIP_THUMB -> {
                val id = m.clip?.takeIf { ClipStore.isValidId(it) } ?: return
                val bytes = ClipStore.thumb(id)?.takeIf { it.length() <= MAX_THUMB }?.readBytes()
                reply(Msg(t = Msg.CLIP_THUMB, clip = id, data = bytes?.let { Crypto.b64(it) }))
            }
            Msg.CLIP_GET -> {
                val id = m.clip?.takeIf { ClipStore.isValidId(it) } ?: return
                val file = ClipStore.video(id)
                if (file == null) {
                    reply(Msg(t = Msg.CLIP_DATA, clip = id, off = m.off))
                    return
                }
                RandomAccessFile(file, "r").use { raf ->
                    val size = raf.length()
                    val off = (m.off ?: 0L).coerceIn(0L, size)
                    val buf = ByteArray(minOf(CHUNK.toLong(), size - off).toInt())
                    raf.seek(off)
                    raf.readFully(buf)
                    reply(Msg(t = Msg.CLIP_DATA, clip = id, off = off, size = size, data = Crypto.b64(buf)))
                }
            }
            Msg.CLIP_DEL -> {
                val id = m.clip?.takeIf { ClipStore.isValidId(it) } ?: return
                ClipStore.delete(id)
                reply(Msg(t = Msg.CLIP_DEL, clip = id))
            }
        }
    }

    fun close() {
        io.shutdownNow()
    }

    companion object {
        /** Raw bytes per piece: base64 inside a sealed, base64 envelope stays near 44 KB, under the 64 KB cap. */
        const val CHUNK = 24 * 1024
        private const val MAX_THUMB = 30 * 1024
        private const val PAGE = 100
    }
}
