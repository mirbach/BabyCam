package com.babycam

import com.babycam.net.CameraHandshake
import com.babycam.net.Msg
import com.babycam.net.SecureChannel
import com.babycam.net.ViewerHandshake
import com.babycam.pairing.Crypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandshakeTest {
    private val camId = "cafe00112233"
    private val viewerId = "beef44556677"
    private val secret = Crypto.random(32)

    private fun camera(keyFor: (String, Boolean) -> ByteArray?) = CameraHandshake(camId, "Nursery", keyFor)

    /** Runs a full handshake through JSON encoding, like on the wire. */
    private fun run(viewer: ViewerHandshake, cam: CameraHandshake): Pair<ViewerHandshake.Result, CameraHandshake.Result>? {
        val hello = Msg.decode(viewer.hello().encode())!!
        val ch = cam.onHello(hello) as? CameraHandshake.HelloResult.Challenge ?: return null
        val vr = viewer.onChallenge(Msg.decode(ch.msg.encode())!!) ?: return null
        val cr = cam.onAuth(Msg.decode(vr.auth.encode())!!) ?: return null
        return vr to cr
    }

    @Test
    fun pairingDerivesSameKeyAndWorkingChannel() {
        val (vr, cr) = run(
            ViewerHandshake(viewerId, "Mum's phone", camId, secret, pairing = true),
            camera { _, pairing -> if (pairing) secret else null },
        )!!
        assertArrayEquals(vr.longKey, cr.longKey)
        assertEquals("Nursery", vr.cameraName)
        // Both phones show the same four-digit code while the camera owner approves.
        assertEquals(vr.code, cr.code)
        assertTrue(vr.code.matches(Regex("^[0-9]{4}$")))

        val sealed = cr.channel.seal("""{"t":"offer"}""")
        assertEquals("""{"t":"offer"}""", vr.channel.open(sealed))
        assertEquals("hi", cr.channel.open(vr.channel.seal("hi")))
    }

    @Test
    fun reconnectWithStoredKey() {
        val longKey = Crypto.deriveLongKey(secret, camId, viewerId)
        val result = run(
            ViewerHandshake(viewerId, "Dad", camId, longKey, pairing = false),
            camera { id, pairing -> if (!pairing && id == viewerId) longKey else null },
        )
        assertNotNull(result)
    }

    @Test
    fun wrongSecretRejectedByViewer() {
        val viewer = ViewerHandshake(viewerId, "x", camId, Crypto.random(32), pairing = true)
        val cam = camera { _, _ -> secret }
        val ch = cam.onHello(viewer.hello()) as CameraHandshake.HelloResult.Challenge
        assertNull(viewer.onChallenge(ch.msg))
    }

    @Test
    fun unknownViewerRejected() {
        val viewer = ViewerHandshake(viewerId, "x", camId, Crypto.random(32), pairing = false)
        val r = camera { _, _ -> null }.onHello(viewer.hello())
        assertTrue(r is CameraHandshake.HelloResult.Reject)
        assertEquals(Msg.ERR_UNKNOWN, (r as CameraHandshake.HelloResult.Reject).reason)
    }

    @Test
    fun differentCameraAnswersWrongCamera() {
        // The viewer's remembered address now belongs to another camera.
        val viewer = ViewerHandshake(viewerId, "x", "0123456789ab", Crypto.random(32), pairing = false)
        val r = camera { _, _ -> secret }.onHello(viewer.hello())
        assertEquals(Msg.ERR_WRONG_CAMERA, (r as CameraHandshake.HelloResult.Reject).reason)
    }

    @Test
    fun outOfOrderMessageIsDropped() {
        // Why senders must seal and send under one lock: a later sequence number makes an earlier one invalid.
        val key = Crypto.random(32)
        val server = SecureChannel(key, isServer = true)
        val client = SecureChannel(key, isServer = false)
        val first = server.seal("answer")
        val second = server.seal("ice")
        assertEquals("ice", client.open(second))
        assertNull(client.open(first))
    }

    @Test
    fun replayedAuthRejected() {
        val keyFor: (String, Boolean) -> ByteArray? = { _, _ -> secret }
        val viewer = ViewerHandshake(viewerId, "x", camId, secret, pairing = true)
        val cam1 = camera(keyFor)
        val ch1 = cam1.onHello(viewer.hello()) as CameraHandshake.HelloResult.Challenge
        val auth = viewer.onChallenge(ch1.msg)!!.auth
        assertNotNull(cam1.onAuth(auth))

        // Attacker replays the captured hello + auth to a new camera session (fresh nonce).
        val cam2 = camera(keyFor)
        cam2.onHello(viewer.hello())
        assertNull(cam2.onAuth(auth))
    }

    @Test
    fun channelRejectsTamperReplayAndReflection() {
        val key = Crypto.random(32)
        val server = SecureChannel(key, isServer = true)
        val client = SecureChannel(key, isServer = false)

        val m1 = server.seal("one")
        assertEquals("one", client.open(m1))
        assertNull("replay", client.open(m1))
        assertNull("tamper", client.open(server.seal("two").replace("two", "evil")))
        assertNull("reflection", server.open(server.seal("mine")))
    }
}
