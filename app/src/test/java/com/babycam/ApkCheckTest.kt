package com.babycam

import com.babycam.update.ApkCheck
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkCheckTest {
    private val own = "com.babycam"

    @Test
    fun newerBabyCamAccepted() {
        assertTrue(ApkCheck.acceptable("com.babycam", 12, own, 11))
        assertTrue(ApkCheck.acceptable("com.babycam", 100, own, 11))
    }

    @Test
    fun sameOrOlderVersionRejected() {
        assertFalse(ApkCheck.acceptable("com.babycam", 11, own, 11))
        assertFalse(ApkCheck.acceptable("com.babycam", 10, own, 11))
    }

    @Test
    fun otherAppRejected() {
        assertFalse(ApkCheck.acceptable("com.example.other", 99, own, 11))
        assertFalse(ApkCheck.acceptable("com.babycam.evil", 99, own, 11))
    }

    @Test
    fun unreadableArchiveRejected() {
        assertFalse(ApkCheck.acceptable(null, 99, own, 11))
        assertFalse(ApkCheck.acceptable("com.babycam", null, own, 11))
        assertFalse(ApkCheck.acceptable(null, null, own, 11))
    }
}
