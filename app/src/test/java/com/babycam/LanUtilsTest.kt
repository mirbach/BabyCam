package com.babycam

import com.babycam.net.LanUtils
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanUtilsTest {
    @Test
    fun privateAddressesAccepted() {
        listOf("192.168.1.20", "10.0.0.5", "172.16.0.1", "172.31.255.254", "169.254.3.4", "fe80::1", "fd12:3456::1")
            .forEach { assertTrue(it, LanUtils.isPrivateLiteral(it)) }
    }

    @Test
    fun publicAndSpecialAddressesRejected() {
        listOf("8.8.8.8", "172.32.0.1", "100.64.0.1", "127.0.0.1", "0.0.0.0", "2001:4860::8888", "224.0.0.251", "999.1.1.1")
            .forEach { assertFalse(it, LanUtils.isPrivateLiteral(it)) }
    }

    @Test
    fun hostnamesNeverResolved() {
        assertNull(LanUtils.parseLiteral("example.com"))
        assertFalse(LanUtils.isPrivateLiteral("router.local"))
    }

    @Test
    fun iceCandidateFilter() {
        assertTrue(LanUtils.isLanCandidate("candidate:1 1 udp 2122260223 192.168.1.7 54321 typ host generation 0"))
        assertFalse(LanUtils.isLanCandidate("candidate:2 1 udp 1686052607 85.10.20.30 54321 typ srflx raddr 0.0.0.0 rport 0"))
        assertFalse(LanUtils.isLanCandidate("garbage"))
    }
}
