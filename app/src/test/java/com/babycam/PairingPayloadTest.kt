package com.babycam

import com.babycam.pairing.Crypto
import com.babycam.pairing.PairingPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingPayloadTest {
    private fun payload(ip: String = "192.168.0.10", port: Int = 47820, secret: ByteArray = Crypto.random(32)) =
        PairingPayload(id = "a1b2c3d4e5f6", name = "Nursery", ip = ip, port = port, s = Crypto.b64(secret))

    @Test
    fun roundTrip() {
        val p = payload()
        assertEquals(p, PairingPayload.parse(p.encode()).getOrThrow())
    }

    @Test
    fun rejectsForeignQr() {
        assertTrue(PairingPayload.parse("https://example.com").isFailure)
        assertTrue(PairingPayload.parse("BABYCAM:{not json").isFailure)
    }

    @Test
    fun rejectsPublicIp() {
        assertTrue(PairingPayload.parse(payload(ip = "8.8.8.8").encode()).isFailure)
    }

    @Test
    fun rejectsBadPortAndSecret() {
        assertTrue(PairingPayload.parse(payload(port = 0).encode()).isFailure)
        assertTrue(PairingPayload.parse(payload(secret = Crypto.random(8)).encode()).isFailure)
    }
}
