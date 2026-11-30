package com.babycam

import com.babycam.motion.ClipInfo
import com.babycam.motion.ClipStore
import com.babycam.motion.MotionAnalyzer
import com.babycam.motion.MotionConfig
import com.babycam.net.Msg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MotionTest {
    private val w = MotionAnalyzer.WIDTH
    private val h = MotionAnalyzer.HEIGHT

    /** A dim, grainy scene, like a nursery at night. */
    private fun scene(rnd: Random, brightness: Int = 40, noise: Int = 4, blob: Pair<Int, Int>? = null, size: Int = 20): ByteArray {
        val f = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var v = brightness + rnd.nextInt(-noise, noise + 1)
            if (blob != null && x in blob.first until blob.first + size && y in blob.second until blob.second + size) v += 80
            f[y * w + x] = v.coerceIn(0, 255).toByte()
        }
        return f
    }

    private fun warmUp(a: MotionAnalyzer, rnd: Random) {
        repeat(20) { assertFalse(a.analyze(scene(rnd))) }
    }

    @Test
    fun stillNoisySceneIsNotMovement() {
        val rnd = Random(1)
        val a = MotionAnalyzer(w, h)
        repeat(200) { assertFalse("sample $it", a.analyze(scene(rnd, noise = 6))) }
    }

    @Test
    fun movingObjectIsReportedAfterConfirmation() {
        val rnd = Random(2)
        val a = MotionAnalyzer(w, h)
        warmUp(a, rnd)
        // The first changed sample is not enough; the second in a row confirms it.
        assertFalse(a.analyze(scene(rnd, blob = 10 to 10)))
        assertTrue(a.analyze(scene(rnd, blob = 40 to 30)))
    }

    @Test
    fun singleFlickerIsIgnored() {
        val rnd = Random(3)
        val a = MotionAnalyzer(w, h)
        warmUp(a, rnd)
        assertFalse(a.analyze(scene(rnd, blob = 10 to 10)))
        repeat(10) { assertFalse(a.analyze(scene(rnd))) }
    }

    @Test
    fun lightSwitchedOnIsNotMovement() {
        val rnd = Random(4)
        val a = MotionAnalyzer(w, h)
        warmUp(a, rnd)
        repeat(10) { assertFalse(a.analyze(scene(rnd, brightness = 150))) }
    }

    @Test
    fun smallMovementCountsOnlyOnHighSensitivity() {
        // An 8x8 patch is 64 of 14400 pixels: above the high trigger (0.4 %), below medium (1 %).
        for ((sens, expected) in listOf(MotionConfig.SENS_HIGH to true, MotionConfig.SENS_MEDIUM to false)) {
            val rnd = Random(5)
            val a = MotionAnalyzer(w, h).apply { sensitivity = sens }
            warmUp(a, rnd)
            a.analyze(scene(rnd, blob = 10 to 10, size = 8))
            assertEquals("sensitivity $sens", expected, a.analyze(scene(rnd, blob = 60 to 40, size = 8)))
        }
    }

    @Test
    fun retentionDropsOldClipsThenOldestOverSize() {
        val day = 24 * 60 * 60 * 1000L
        val now = 100 * day
        val clips = listOf(
            ClipInfo(ClipStore.idFor(now - 1 * day), now - 1 * day, 1000, 600),
            ClipInfo(ClipStore.idFor(now - 2 * day), now - 2 * day, 1000, 600),
            ClipInfo(ClipStore.idFor(now - 3 * day), now - 3 * day, 1000, 100),
            ClipInfo(ClipStore.idFor(now - 9 * day), now - 9 * day, 1000, 10),
        )
        val doomed = ClipStore.pickForDeletion(clips, now, maxAgeMs = 7 * day, maxBytes = 1000)
        // Newest fits, the second would pass 1000 bytes, so it and everything older goes.
        assertEquals(listOf(clips[1].id, clips[2].id, clips[3].id), doomed)
    }

    @Test
    fun onlyClipIdsAreAccepted() {
        assertTrue(ClipStore.isValidId(ClipStore.idFor(1_764_000_000_000L)))
        assertFalse(ClipStore.isValidId("../../shared_prefs"))
        assertFalse(ClipStore.isValidId("176400000000"))
        assertFalse(ClipStore.isValidId(null))
    }

    @Test
    fun clipMessagesRoundTrip() {
        val info = ClipInfo("1764000000000", 1_764_000_000_000L, 12_000, 1_500_000, snd = true)
        val m = Msg(t = Msg.CLIP_LIST, off = 0, clips = listOf(info), more = false)
        assertEquals(m, Msg.decode(m.encode()))
        val cfg = Msg(t = Msg.MOTION_CFG, cfg = MotionConfig(det = true, rec = true, sens = 2))
        assertEquals(cfg, Msg.decode(cfg.encode()))
    }

    @Test
    fun recordingNeedsDetection() {
        assertFalse(MotionConfig(det = false, rec = true).sanitized().rec)
        assertEquals(MotionConfig.SENS_HIGH, MotionConfig(sens = 9).sanitized().sens)
    }
}
