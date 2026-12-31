package com.hongguo.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignerDigestCheckTest {
    private val cert = "11fb6b5a645738cb92aaf75a26d735a229932993b97209686c37807a2580c4ee"

    @Test fun identicalSignerMatches() {
        assertTrue(SignerDigestCheck.matches(setOf(cert), setOf(cert)))
    }

    @Test fun unreadableArchiveSignerDoesNotFalseBlock() {
        // Android 9 car/TV builds may report no signer for an uninstalled archive;
        // the manifest hash already matched and the system installer re-checks.
        assertTrue(SignerDigestCheck.matches(setOf(cert), emptySet()))
        assertTrue(SignerDigestCheck.matches(emptySet(), setOf(cert)))
    }

    @Test fun rotationHistoryIntersectionMatches() {
        assertTrue(SignerDigestCheck.matches(setOf("old", cert), setOf(cert)))
    }

    @Test fun differentReadableSignersBlock() {
        assertFalse(SignerDigestCheck.matches(setOf(cert), setOf("00".repeat(32))))
    }
}
