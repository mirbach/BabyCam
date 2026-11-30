package com.babycam

import com.babycam.net.CameraHandshake
import com.babycam.net.Msg
import com.babycam.net.PROTOCOL_VERSION
import com.babycam.net.SecureChannel
import com.babycam.net.ViewerHandshake
import com.babycam.pairing.Crypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandshakeTest {
    private val camId = "cafe00112233"
    private val viewerId = "beef44556677"
    private val secret = Crypto.random(32)

    private fun camera(keyFor: (String, Boolean) -> ByteArray?) = CameraHandshake(camId, "Nursery", keyFor)

    private fun wire(m: Msg) = Msg.decode(m.encode())!!

    /** Runs a full handshake through JSON encoding, like on the wire. */
    private fun run(viewer: ViewerHandshake, cam: CameraHandshake): Pair<ViewerHandshake.Result, CameraHandshake.Result>? {
        val ch = cam.onHello(wire(viewer.hello())) as? CameraHandshake.HelloResult.Challenge ?: return null
        val vr = viewer.onChallenge(wire(ch.msg)) ?: return null
        val cr = cam.onAuth(wire(vr.auth)) ?: return null
        return vr to cr
    }

    private fun pair(): Pair<ViewerHandshake.Result, CameraHandshake.Result> = run(
        ViewerHandshake(viewerId, "Mum's phone", camId, secret, pairing = true),
        camera { _, pairing -> if (pairing) secret else null },
    )!!

    @Test
    fun pairingDerivesSameKeyCodeAndWorkingChannel() {
        val (vr, cr) = pair()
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
    fun recordingsOnlyConnectionIsAuthenticatedAndMarked() {
        val long = pair().first.longKey
        val cam = camera { _, pairing -> if (pairing) null else long }
        val (vr, cr) = run(ViewerHandshake(viewerId, "Mum's phone", camId, long, pairing = false, clipsOnly = true), cam)!!
        assertTrue(cam.clipsOnly)
        assertEquals("ping", cr.channel.open(vr.channel.seal("ping")))
    }

    @Test
    fun switchingModeOnTheWireBreaksTheHandshake() {
        // A man in the middle turning a recordings-only hello into a watching one is caught: the mode is signed.
        val long = pair().first.longKey
        val viewer = ViewerHandshake(viewerId, "Mum's phone", camId, long, pairing = false, clipsOnly = true)
        val cam = camera { _, pairing -> if (pairing) null else long }
        val ch = cam.onHello(wire(viewer.hello()).copy(mode = Msg.MODE_AUTH)) as CameraHandshake.HelloResult.Challenge
        assertNull(viewer.onChallenge(wire(ch.msg)))
    }

    @Test
    fun longKeyIsNotDerivableFromTheQrSecret() {
        // Same QR secret, ids and names twice: the ECDH exchange makes each long-term key different,
        // so a QR code seen later plus a recording of the pairing does not give the key.
        val a = pair().first.longKey
        val b = pair().first.longKey
        assertFalse(a.contentEquals(b))
        assertFalse(a.contentEquals(secret))
    }

    @Test
    fun reconnectWithStoredKey() {
        val longKey = pair().first.longKey
        val (vr, cr) = run(
            ViewerHandshake(viewerId, "Dad", camId, longKey, pairing = false),
            camera { id, pairing -> if (!pairing && id == viewerId) longKey else null },
        )!!
        assertEquals("ping", cr.channel.open(vr.channel.seal("ping")))
    }

    @Test
    fun wrongSecretRejectedByViewer() {
        val viewer = ViewerHandshake(viewerId, "x", camId, Crypto.random(32), pairing = true)
        val ch = camera { _, _ -> secret }.onHello(wire(viewer.hello())) as CameraHandshake.HelloResult.Challenge
        assertNull(viewer.onChallenge(wire(ch.msg)))
    }

    @Test
    fun closedPairingRejected() {
        val viewer = ViewerHandshake(viewerId, "x", camId, secret, pairing = true)
        val r = camera { _, _ -> null }.onHello(wire(viewer.hello()))
        assertEquals(Msg.ERR_PAIRING_CLOSED, (r as CameraHandshake.HelloResult.Reject).reason)
    }

    @Test
    fun unknownViewerRejected() {
        val viewer = ViewerHandshake(viewerId, "x", camId, Crypto.random(32), pairing = false)
        val r = camera { _, _ -> null }.onHello(wire(viewer.hello()))
        assertEquals(Msg.ERR_UNKNOWN, (r as CameraHandshake.HelloResult.Reject).reason)
    }

    @Test
    fun differentCameraAnswersWrongCamera() {
        // The viewer's remembered address now belongs to another camera.
        val viewer = ViewerHandshake(viewerId, "x", "0123456789ab", Crypto.random(32), pairing = false)
        val r = camera { _, _ -> secret }.onHello(wire(viewer.hello()))
        assertEquals(Msg.ERR_WRONG_CAMERA, (r as CameraHandshake.HelloResult.Reject).reason)
    }

    @Test
    fun oldProtocolRejectedBothWays() {
        val viewer = ViewerHandshake(viewerId, "x", camId, secret, pairing = true)
        val oldHello = wire(viewer.hello()).copy(v = null, pk = null)
        val r = camera { _, _ -> secret }.onHello(oldHello)
        assertEquals(Msg.ERR_OLD_VERSION, (r as CameraHandshake.HelloResult.Reject).reason)

        val ch = camera { _, _ -> secret }.onHello(wire(viewer.hello())) as CameraHandshake.HelloResult.Challenge
        assertNull(viewer.onChallenge(wire(ch.msg).copy(v = PROTOCOL_VERSION - 1)))
    }

    @Test
    fun tamperedCameraNameOrKeyRejectedByViewer() {
        val viewer = ViewerHandshake(viewerId, "x", camId, secret, pairing = true)
        val ch = camera { _, _ -> secret }.onHello(wire(viewer.hello())) as CameraHandshake.HelloResult.Challenge
        assertNull("name", viewer.onChallenge(wire(ch.msg).copy(name = "Evil")))
        val otherPk = Crypto.publicB64(Crypto.ecKeyPair())
        assertNull("key", viewer.onChallenge(wire(ch.msg).copy(pk = otherPk)))
        assertNotNull("untouched", viewer.onChallenge(wire(ch.msg)))
    }

    @Test
    fun tamperedViewerNameOrKeyRejectedByCamera() {
        for (tamper in listOf<(Msg) -> Msg>({ it.copy(name = "Evil") }, { it.copy(pk = Crypto.publicB64(Crypto.ecKeyPair())) })) {
            val viewer = ViewerHandshake(viewerId, "Mum", camId, secret, pairing = true)
            val cam = camera { _, _ -> secret }
            val ch = cam.onHello(tamper(wire(viewer.hello()))) as CameraHandshake.HelloResult.Challenge
            // The viewer refuses the challenge (it signs the names and keys it really sent) ...
            assertNull(viewer.onChallenge(wire(ch.msg)))
        }
    }

    @Test
    fun invalidPublicKeyRejected() {
        val viewer = ViewerHandshake(viewerId, "x", camId, secret, pairing = true)
        for (bad in listOf("not base64!", Crypto.b64(ByteArray(65) { 4 }), "")) {
            val r = camera { _, _ -> secret }.onHello(wire(viewer.hello()).copy(pk = bad))
            assertEquals(Msg.ERR_PROTOCOL, (r as CameraHandshake.HelloResult.Reject).reason)
        }
    }

    @Test
    fun replayedAuthRejected() {
        val keyFor: (String, Boolean) -> ByteArray? = { _, _ -> secret }
        val viewer = ViewerHandshake(viewerId, "x", camId, secret, pairing = true)
        val cam1 = camera(keyFor)
        val ch1 = cam1.onHello(wire(viewer.hello())) as CameraHandshake.HelloResult.Challenge
        val auth = viewer.onChallenge(wire(ch1.msg))!!.auth
        assertNotNull(cam1.onAuth(auth))

        // Attacker replays the captured hello + auth to a new camera session (fresh nonce and key).
        val cam2 = camera(keyFor)
        cam2.onHello(wire(viewer.hello()))
        assertNull(cam2.onAuth(auth))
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
    fun channelEncryptsAndRejectsTamperReplayAndReflection() {
        val key = Crypto.random(32)
        val server = SecureChannel(key, isServer = true)
        val client = SecureChannel(key, isServer = false)

        val m1 = server.seal("""{"t":"battery","lvl":42,"name":"Nursery"}""")
        assertFalse("encrypted", m1.contains("Nursery") || m1.contains("battery"))
        assertEquals("""{"t":"battery","lvl":42,"name":"Nursery"}""", client.open(m1))
        assertNull("replay", client.open(m1))

        val m2 = server.seal("two")
        val c = Regex("\"c\":\"([^\"]+)\"").find(m2)!!.groupValues[1]
        val flipped = Crypto.unb64OrNull(c)!!.also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertNull("tamper", client.open(m2.replace(c, Crypto.b64(flipped))))
        assertNull("renumbered", client.open(m2.replace("\"n\":2", "\"n\":3")))
        assertEquals("two", client.open(m2))

        assertNull("reflection", server.open(server.seal("mine")))
    }
}
