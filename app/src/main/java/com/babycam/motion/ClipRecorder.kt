package com.babycam.motion

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.babycam.rtc.Rtc
import org.webrtc.EglBase
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoFrameDrawer
import org.webrtc.VideoSink
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Writes MP4 clips from the camera's frames (and, when wanted, the microphone samples WebRTC already records).
 *
 * The camera is held by WebRTC, so the clip gets the same frames as the stream: each one is drawn into the input
 * surface of a second hardware H.264 encoder (the way WebRTC's own encoder takes frames) on a thread of its own.
 * While a frame is being drawn, newer frames are skipped, so capture is never held up.
 * Everything runs on [handler]'s thread; [onFrame] and [onAudio] only hand data over.
 */
class ClipRecorder(private val onSaved: (ClipInfo) -> Unit) : VideoSink {
    private val thread = HandlerThread("BabyCamClip").apply { start() }
    private val handler = Handler(thread.looper)
    private val frameBusy = AtomicBoolean(false)

    /** Only written on [handler]'s thread; read elsewhere as a quick "is a clip running?" check. */
    @Volatile
    private var clip: Clip? = null

    val recording: Boolean get() = clip != null

    fun start(sound: Boolean) {
        handler.post {
            if (clip != null) return@post
            if (!ClipStore.hasRoom()) {
                Log.w(TAG, "not enough free space for a clip")
                return@post
            }
            val startMs = System.currentTimeMillis()
            val id = ClipStore.idFor(startMs)
            val part = ClipStore.partFile(id) ?: return@post
            clip = Clip(id, startMs, part.absolutePath, sound)
        }
    }

    fun stop() {
        handler.post {
            val c = clip ?: return@post
            clip = null
            val info = c.finish()
            if (info != null) {
                val saved = ClipStore.commit(info, c.thumbnail)
                if (saved != null) onSaved(saved)
            } else {
                ClipStore.partFile(c.id)?.delete()
            }
        }
    }

    override fun onFrame(frame: VideoFrame) {
        if (clip == null || !frameBusy.compareAndSet(false, true)) return
        frame.retain()
        val posted = handler.post {
            try {
                clip?.onFrame(frame)
            } finally {
                frame.release()
                frameBusy.set(false)
            }
        }
        if (!posted) {
            frame.release()
            frameBusy.set(false)
        }
    }

    /** 16-bit PCM from WebRTC's recording thread. */
    fun onAudio(pcm: ByteArray, sampleRate: Int, channels: Int) {
        val c = clip ?: return
        if (!c.sound) return
        val at = System.nanoTime()
        handler.post { clip?.onAudio(pcm, sampleRate, channels, at) }
    }

    /** Finishes a running clip, then ends the thread. */
    fun release() {
        stop()
        handler.post { thread.quitSafely() }
    }

    private class Pending(val video: Boolean, val data: ByteBuffer, val info: MediaCodec.BufferInfo)

    /** One clip being written. Only used on the recorder thread. */
    private class Clip(val id: String, val startMs: Long, val path: String, val sound: Boolean) {
        var thumbnail: ByteArray? = null
            private set

        private var failed = false
        private var width = 0
        private var height = 0
        private var baseNs = 0L
        private var lastVideoUs = 0L

        private var videoCodec: MediaCodec? = null
        private var inputSurface: Surface? = null
        private var egl: EglBase? = null
        private var drawer: GlRectDrawer? = null
        private var frameDrawer: VideoFrameDrawer? = null

        private var audioCodec: MediaCodec? = null
        private var audioRate = 0
        private var audioChannels = 0

        private var muxer: MediaMuxer? = null
        private var muxerStarted = false
        private var videoTrack = -1
        private var audioTrack = -1
        private var videoFormat: MediaFormat? = null
        private var audioFormat: MediaFormat? = null
        private val pending = ArrayList<Pending>()
        private val info = MediaCodec.BufferInfo()

        fun onFrame(frame: VideoFrame) {
            if (failed) return
            try {
                if (videoCodec == null) setUpVideo(frame)
                val e = egl ?: return
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                frameDrawer!!.drawFrame(frame, drawer!!, null, 0, 0, width, height)
                val ptsNs = (frame.timestampNs - baseNs).coerceAtLeast(lastVideoUs * 1000 + 1000)
                e.swapBuffers(ptsNs)
                lastVideoUs = ptsNs / 1000
                drain(videoCodec!!, video = true, end = false)
                maybeStartMuxer(force = false)
                if (thumbnail == null && lastVideoUs >= THUMB_AFTER_US) {
                    thumbnail = runCatching { Frames.jpeg(frame, THUMB_LONG_SIDE, THUMB_MAX_BYTES) }.getOrNull()
                }
            } catch (e: Exception) {
                fail("video", e)
            }
        }

        fun onAudio(pcm: ByteArray, rate: Int, channels: Int, atNs: Long) {
            if (failed || baseNs == 0L) return
            try {
                if (audioCodec == null) {
                    if (muxerStarted) return // too late to add a sound track to this clip
                    setUpAudio(rate, channels)
                }
                if (rate != audioRate || channels != audioChannels) return
                val codec = audioCodec ?: return
                val durUs = pcm.size / (2L * channels) * 1_000_000L / rate
                val ptsUs = (atNs - baseNs) / 1000 - durUs
                if (ptsUs < 0) return
                val idx = codec.dequeueInputBuffer(0)
                if (idx >= 0) {
                    val buf = codec.getInputBuffer(idx)!!
                    buf.clear()
                    val n = minOf(pcm.size, buf.remaining())
                    buf.put(pcm, 0, n)
                    codec.queueInputBuffer(idx, 0, n, ptsUs, 0)
                }
                drain(codec, video = false, end = false)
            } catch (e: Exception) {
                // A broken sound track should not cost the picture: carry on without it.
                Log.w(TAG, "audio failed, clip continues without sound", e)
                runCatching { audioCodec?.release() }
                audioCodec = null
                audioFormat = null
            }
        }

        private fun setUpVideo(frame: VideoFrame) {
            baseNs = frame.timestampNs
            var w = frame.rotatedWidth
            var h = frame.rotatedHeight
            val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(w, h))
            w = ((w * scale).toInt() / 16 * 16).coerceAtLeast(16)
            h = ((h * scale).toInt() / 16 * 16).coerceAtLeast(16)
            width = w
            height = h
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            videoCodec = codec
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            inputSurface = surface
            codec.start()
            val e = EglBase.create(Rtc.eglBase.eglBaseContext, EglBase.CONFIG_RECORDABLE)
            egl = e
            e.createSurface(surface)
            e.makeCurrent()
            drawer = GlRectDrawer()
            frameDrawer = VideoFrameDrawer()
            muxer = MediaMuxer(path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }

        private fun setUpAudio(rate: Int, channels: Int) {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            audioCodec = codec
            audioRate = rate
            audioChannels = channels
        }

        /**
         * The file can only start once every track's format is known. Sound is waited for briefly; if no samples
         * come (no viewer is connected, so WebRTC does not record), the clip is written without sound.
         */
        private fun maybeStartMuxer(force: Boolean) {
            if (muxerStarted) return
            val m = muxer ?: return
            val vf = videoFormat ?: return
            val waitForSound = sound && audioFormat == null && lastVideoUs < SOUND_WAIT_US
            if (waitForSound && !force) return
            videoTrack = m.addTrack(vf)
            audioTrack = audioFormat?.let { m.addTrack(it) } ?: -1
            if (audioTrack < 0) {
                runCatching { audioCodec?.stop() }
                runCatching { audioCodec?.release() }
                audioCodec = null
            }
            m.start()
            muxerStarted = true
            for (p in pending) write(p.video, p.data, p.info)
            pending.clear()
        }

        private fun drain(codec: MediaCodec, video: Boolean, end: Boolean) {
            var idle = 0
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end || ++idle > 100) return
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (video) videoFormat = codec.outputFormat else audioFormat = codec.outputFormat
                        maybeStartMuxer(force = false)
                    }
                    idx >= 0 -> {
                        val buf = codec.getOutputBuffer(idx)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (buf != null && info.size > 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            if (muxerStarted) {
                                write(video, buf, info)
                            } else if (pending.size < MAX_PENDING) {
                                val copy = ByteBuffer.allocate(info.size).put(buf).apply { flip() }
                                val i = MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) }
                                pending += Pending(video, copy, i)
                            }
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        private fun write(video: Boolean, data: ByteBuffer, i: MediaCodec.BufferInfo) {
            val track = if (video) videoTrack else audioTrack
            if (track < 0) return
            muxer?.writeSampleData(track, data, i)
        }

        /** Ends the clip; returns its info, or null when nothing usable was written. */
        fun finish(): ClipInfo? {
            var ok = !failed && videoCodec != null
            try {
                if (ok) {
                    videoCodec?.signalEndOfInputStream()
                    drain(videoCodec!!, video = true, end = true)
                    audioCodec?.let { a ->
                        val idx = a.dequeueInputBuffer(10_000)
                        if (idx >= 0) a.queueInputBuffer(idx, 0, 0, lastVideoUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        drain(a, video = false, end = true)
                    }
                    maybeStartMuxer(force = true)
                    ok = muxerStarted && lastVideoUs > 0
                }
            } catch (e: Exception) {
                Log.w(TAG, "finishing clip failed", e)
                ok = false
            }
            releaseAll(stopMuxer = muxerStarted)
            if (!ok) return null
            return ClipInfo(id = id, start = startMs, dur = lastVideoUs / 1000, size = 0, snd = audioTrack >= 0)
        }

        private fun fail(what: String, e: Exception) {
            Log.w(TAG, "clip $what failed", e)
            failed = true
        }

        private fun releaseAll(stopMuxer: Boolean) {
            runCatching { videoCodec?.stop() }
            runCatching { videoCodec?.release() }
            runCatching { audioCodec?.stop() }
            runCatching { audioCodec?.release() }
            runCatching { frameDrawer?.release() }
            runCatching { drawer?.release() }
            runCatching { egl?.release() }
            runCatching { inputSurface?.release() }
            if (stopMuxer) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            videoCodec = null
            audioCodec = null
            egl = null
            muxer = null
        }
    }

    private companion object {
        const val TAG = "BabyCamClip"
        const val MAX_SIDE = 1280
        const val FPS = 15
        const val VIDEO_BITRATE = 1_000_000
        const val AUDIO_BITRATE = 64_000
        /** How long the start of the file waits for sound before it is written without. */
        const val SOUND_WAIT_US = 1_500_000L
        const val MAX_PENDING = 200
        /** The thumbnail is taken a moment in, when the movement is under way. */
        const val THUMB_AFTER_US = 700_000L
        const val THUMB_LONG_SIDE = 320
        const val THUMB_MAX_BYTES = 28 * 1024
    }
}
