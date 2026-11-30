package com.babycam.motion

import kotlin.math.abs

/**
 * Frame-difference movement detector on small grayscale frames (plain Kotlin, no Android, so it is unit tested).
 *
 * Each sample is compared with a slowly updated background. A pixel counts as changed when it differs by more than
 * a threshold that rises with the sensor noise (dark rooms give grainy pictures). Movement is reported once the share
 * of changed pixels stays above the sensitivity level for [CONFIRM_SAMPLES] samples in a row, so one flicker does not
 * count. A jump of the whole picture's brightness (a lamp, auto exposure, night mode) resets the background instead.
 */
class MotionAnalyzer(private val width: Int, private val height: Int) {
    private val n = width * height
    private var background: FloatArray? = null
    private var backgroundMean = 0f
    /** Typical per-pixel difference while the scene is still: the noise level. */
    private var noise = 2f
    private var streak = 0

    var sensitivity: Int = MotionConfig.SENS_MEDIUM

    /** Forgets the background, e.g. after the camera was switched. */
    fun reset() {
        background = null
        streak = 0
    }

    /** Feeds one frame of [width] x [height] luma bytes; returns true when movement is confirmed. */
    fun analyze(luma: ByteArray): Boolean {
        require(luma.size >= n) { "frame too small" }
        var sum = 0L
        for (i in 0 until n) sum += luma[i].toInt() and 0xFF
        val mean = sum.toFloat() / n

        val bg = background
        if (bg == null || abs(mean - backgroundMean) > LIGHT_JUMP) {
            background = FloatArray(n) { (luma[it].toInt() and 0xFF).toFloat() }
            backgroundMean = mean
            streak = 0
            return false
        }

        // Small global brightness drift is not movement: compare against the background shifted by it.
        val shift = mean - backgroundMean
        val threshold = baseThreshold() + NOISE_FACTOR * noise
        var changed = 0
        var diffSum = 0f
        for (i in 0 until n) {
            val d = abs((luma[i].toInt() and 0xFF) - bg[i] - shift)
            diffSum += d
            if (d > threshold) changed++
        }
        val moving = changed.toFloat() / n > triggerShare()

        // Learn the noise only from still frames, so a moving baby does not raise the threshold.
        if (!moving) noise += (diffSum / n - noise) * NOISE_RATE
        noise = noise.coerceIn(0.5f, MAX_NOISE)

        // Still scenes update the background quickly; while moving only slowly, so something that moved in and
        // stays (a blanket) becomes background after a while.
        val rate = if (moving) BG_RATE_MOVING else BG_RATE_STILL
        var newSum = 0f
        for (i in 0 until n) {
            val v = bg[i] + ((luma[i].toInt() and 0xFF) - bg[i]) * rate
            bg[i] = v
            newSum += v
        }
        backgroundMean = newSum / n

        streak = if (moving) streak + 1 else 0
        return streak >= CONFIRM_SAMPLES
    }

    private fun baseThreshold() = when (sensitivity) {
        MotionConfig.SENS_HIGH -> 12f
        MotionConfig.SENS_LOW -> 26f
        else -> 18f
    }

    /** Share of the picture that must change. */
    private fun triggerShare() = when (sensitivity) {
        MotionConfig.SENS_HIGH -> 0.004f
        MotionConfig.SENS_LOW -> 0.025f
        else -> 0.01f
    }

    companion object {
        const val WIDTH = 160
        const val HEIGHT = 90
        const val CONFIRM_SAMPLES = 2
        private const val LIGHT_JUMP = 25f
        private const val NOISE_FACTOR = 2.5f
        private const val NOISE_RATE = 0.1f
        private const val MAX_NOISE = 12f
        private const val BG_RATE_STILL = 0.1f
        private const val BG_RATE_MOVING = 0.02f
    }
}
