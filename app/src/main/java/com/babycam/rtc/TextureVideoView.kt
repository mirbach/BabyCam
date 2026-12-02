package com.babycam.rtc

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Draws WebRTC video into a TextureView instead of a SurfaceView. A SurfaceView lives in its own window layer, so
 * it ignores the fades and slides of screen transitions: the picture stayed put and then vanished at once, which
 * made leaving the camera or watch screen feel jumpy. A TextureView is part of the normal view tree and moves and
 * fades with the screen. The picture is scaled to fit, with the rest left transparent.
 */
class TextureVideoView(context: Context) : TextureView(context), VideoSink, TextureView.SurfaceTextureListener {
    private val renderer = EglRenderer("BabyCamTextureView")
    private val main = Handler(Looper.getMainLooper())
    private var frameWidth = 0
    private var frameHeight = 0
    private var released = false

    /** Called on the main thread with the frame size (after rotation) whenever it changes. */
    var onFrameSize: ((width: Int, height: Int) -> Unit)? = null

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun init(shared: EglBase.Context) {
        renderer.init(shared, EglBase.CONFIG_PLAIN, GlRectDrawer())
    }

    override fun onFrame(frame: VideoFrame) {
        val w = frame.rotatedWidth
        val h = frame.rotatedHeight
        if (w != frameWidth || h != frameHeight) {
            main.post {
                frameWidth = w
                frameHeight = h
                updateTransform()
                onFrameSize?.invoke(w, h)
            }
        }
        renderer.onFrame(frame)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (released) return
        renderer.createEglSurface(surface)
        updateTransform()
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = updateTransform()

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val done = CountDownLatch(1)
        renderer.releaseEglSurface { done.countDown() }
        done.await(1, TimeUnit.SECONDS)
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    /** The frame fills the surface; shrinking the view's transform to the frame's shape letterboxes it. */
    private fun updateTransform() {
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f || frameWidth <= 0 || frameHeight <= 0) return
        val scale = minOf(vw / frameWidth, vh / frameHeight)
        setTransform(Matrix().apply { setScale(frameWidth * scale / vw, frameHeight * scale / vh, vw / 2, vh / 2) })
        invalidate()
    }

    fun release() {
        if (released) return
        released = true
        main.removeCallbacksAndMessages(null)
        renderer.release()
    }
}
