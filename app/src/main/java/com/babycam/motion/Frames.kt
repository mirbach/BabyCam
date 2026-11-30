package com.babycam.motion

import android.graphics.Bitmap
import android.graphics.Matrix
import org.webrtc.VideoFrame
import java.io.ByteArrayOutputStream

/** Small helpers to read WebRTC frames on the CPU. */
internal object Frames {
    /**
     * Scales [frame] (as captured, before rotation) to [w] x [h] and returns its luma plane, tightly packed.
     * Null if the conversion failed.
     */
    fun luma(frame: VideoFrame, w: Int, h: Int): ByteArray? {
        val src = frame.buffer
        val scaled = src.cropAndScale(0, 0, src.width, src.height, w, h)
        try {
            val i420 = scaled.toI420() ?: return null
            try {
                val out = ByteArray(w * h)
                val y = i420.dataY
                val stride = i420.strideY
                for (row in 0 until h) {
                    y.position(row * stride)
                    y.get(out, row * w, w)
                }
                return out
            } finally {
                i420.release()
            }
        } finally {
            scaled.release()
        }
    }

    /** A JPEG of [frame], upright, with its longer side [longSide] pixels, kept below [maxBytes] if possible. */
    fun jpeg(frame: VideoFrame, longSide: Int, maxBytes: Int): ByteArray? {
        val src = frame.buffer
        val landscape = src.width >= src.height
        val w = even(if (landscape) longSide else longSide * src.width / src.height)
        val h = even(if (landscape) longSide * src.height / src.width else longSide)
        val scaled = src.cropAndScale(0, 0, src.width, src.height, w, h)
        val bmp: Bitmap
        try {
            val i420 = scaled.toI420() ?: return null
            try {
                bmp = toBitmap(i420)
            } finally {
                i420.release()
            }
        } finally {
            scaled.release()
        }
        val upright = if (frame.rotation % 360 != 0) {
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(frame.rotation.toFloat()) }, true)
                .also { bmp.recycle() }
        } else bmp
        try {
            for (quality in intArrayOf(70, 55, 40)) {
                val out = ByteArrayOutputStream()
                upright.compress(Bitmap.CompressFormat.JPEG, quality, out)
                if (out.size() <= maxBytes) return out.toByteArray()
            }
            return null
        } finally {
            upright.recycle()
        }
    }

    private fun even(v: Int) = (v / 2 * 2).coerceAtLeast(2)

    /** BT.601 limited-range YUV to ARGB; only for small pictures. */
    private fun toBitmap(b: VideoFrame.I420Buffer): Bitmap {
        val w = b.width
        val h = b.height
        val px = IntArray(w * h)
        val y = b.dataY
        val u = b.dataU
        val v = b.dataV
        for (row in 0 until h) {
            for (col in 0 until w) {
                val yy = (y.get(row * b.strideY + col).toInt() and 0xFF) - 16
                val uu = (u.get((row / 2) * b.strideU + col / 2).toInt() and 0xFF) - 128
                val vv = (v.get((row / 2) * b.strideV + col / 2).toInt() and 0xFF) - 128
                val c = 1.164f * yy
                val r = (c + 1.596f * vv).toInt().coerceIn(0, 255)
                val g = (c - 0.392f * uu - 0.813f * vv).toInt().coerceIn(0, 255)
                val bl = (c + 2.017f * uu).toInt().coerceIn(0, 255)
                px[row * w + col] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}
