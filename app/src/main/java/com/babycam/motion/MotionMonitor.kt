package com.babycam.motion

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.babycam.rtc.Rtc
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoTrack

/**
 * Camera side: watches [track] for movement while [MotionConfig.det] is on, reports each movement episode through
 * [onMotion] (start and end), and records a clip during the episode while [MotionConfig.rec] is on.
 *
 * An episode starts with confirmed movement and ends [QUIET_MS] after the last movement. A clip lasts as long as the
 * episode, but at most [MAX_CLIP_MS]; a longer episode continues in a new clip. Call everything on the main thread.
 */
class MotionMonitor(
    private val track: VideoTrack,
    private val onMotion: (moving: Boolean, startedAt: Long) -> Unit,
    private val onClipSaved: (ClipInfo) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val analyzer = MotionAnalyzer(MotionAnalyzer.WIDTH, MotionAnalyzer.HEIGHT)
    private val recorder = ClipRecorder { info -> main.post { onClipSaved(info) } }

    private var config = MotionConfig()
    private var detecting = false
    private var recorderAttached = false
    private var closed = false

    /** The current episode, or the last one: wall-clock start (0 = none yet) and whether it is still going. */
    var episodeStart = 0L
        private set
    var moving = false
        private set
    private var lastMovementAt = 0L
    private var clipStartedAt = 0L

    @Volatile
    private var lastSampleAt = 0L

    /** Runs on the capture thread: about two small samples a second. */
    private val detector = VideoSink { frame: VideoFrame ->
        val now = SystemClock.elapsedRealtime()
        if (now - lastSampleAt < SAMPLE_MS) return@VideoSink
        lastSampleAt = now
        val luma = runCatching { Frames.luma(frame, MotionAnalyzer.WIDTH, MotionAnalyzer.HEIGHT) }.getOrNull()
            ?: return@VideoSink
        val movement = synchronized(analyzer) { analyzer.analyze(luma) }
        if (movement) main.post { onMovement() }
    }

    private val tick = object : Runnable {
        override fun run() {
            check()
            if (detecting) main.postDelayed(this, TICK_MS)
        }
    }

    init {
        Rtc.recordedAudio = { s -> recorder.onAudio(s.data, s.sampleRate, s.channelCount) }
    }

    fun apply(cfg: MotionConfig) {
        if (closed) return
        val old = config
        config = cfg
        synchronized(analyzer) { analyzer.sensitivity = cfg.sens }
        if (cfg.det && !detecting) {
            detecting = true
            synchronized(analyzer) { analyzer.reset() }
            runCatching { track.addSink(detector) }
            main.postDelayed(tick, TICK_MS)
        } else if (!cfg.det && detecting) {
            detecting = false
            main.removeCallbacks(tick)
            runCatching { track.removeSink(detector) }
            if (moving) endEpisode()
        }
        if (old.recording && !cfg.recording) stopClip()
        if (!old.recording && cfg.recording && moving) startClip()
    }

    /** The picture changed completely (camera switched): start over instead of reporting movement. */
    fun resetBackground() {
        synchronized(analyzer) { analyzer.reset() }
    }

    private fun onMovement() {
        if (!detecting || closed) return
        val now = SystemClock.elapsedRealtime()
        lastMovementAt = now
        if (!moving) {
            moving = true
            episodeStart = System.currentTimeMillis()
            Log.i(TAG, "movement")
            onMotion(true, episodeStart)
            if (config.recording) startClip()
        }
    }

    private fun check() {
        if (!moving) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastMovementAt > QUIET_MS) {
            endEpisode()
        } else if (recorderAttached && now - clipStartedAt > MAX_CLIP_MS) {
            // A long episode continues in a new clip, so no single file grows without end.
            stopClip()
            startClip()
        }
    }

    private fun endEpisode() {
        moving = false
        Log.i(TAG, "movement ended")
        stopClip()
        onMotion(false, episodeStart)
    }

    private fun startClip() {
        if (recorderAttached) return
        clipStartedAt = SystemClock.elapsedRealtime()
        recorder.start(config.snd)
        runCatching { track.addSink(recorder) }
        recorderAttached = true
    }

    private fun stopClip() {
        if (!recorderAttached) return
        runCatching { track.removeSink(recorder) }
        recorderAttached = false
        recorder.stop()
    }

    /** Call before the video track is disposed. A running clip is finished and kept. */
    fun close() {
        if (closed) return
        main.removeCallbacks(tick)
        if (detecting) runCatching { track.removeSink(detector) }
        detecting = false
        stopClip()
        closed = true
        Rtc.recordedAudio = null
        recorder.release()
    }

    private companion object {
        const val TAG = "BabyCamMotion"
        const val SAMPLE_MS = 450L
        const val TICK_MS = 1000L
        /** An episode ends this long after the last movement. */
        const val QUIET_MS = 10_000L
        const val MAX_CLIP_MS = 2 * 60_000L
    }
}
