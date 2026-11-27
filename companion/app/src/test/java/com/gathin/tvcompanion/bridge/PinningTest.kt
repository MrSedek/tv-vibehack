package com.gathin.tvcompanion.bridge

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

class PinningTest {
    private fun cert(pem: String) = CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream()) as X509Certificate
    private val expired = cert(javaClass.getResource("/expired-ec.pem")!!.readText())
    private val other = cert(JSONArray(javaClass.getResource("/polo-vectors.json")!!.readText()).getJSONObject(0).getString("server_cert"))

    @Test fun fingerprintIsSha256OfTheDerBytes() = assertEquals(
        MessageDigest.getInstance("SHA-256").digest(expired.encoded).joinToString("") { "%02x".format(it) }, Pinning.fingerprint(expired))
    @Test fun acceptsExpiredCertificateWhenPinned() {
        val tm = PinnedTrustManager(Pinning.fingerprint(expired))
        tm.checkServerTrusted(arrayOf(expired), "ECDHE_ECDSA")
        assertFalse(tm.mismatch)
    }
    @Test fun firstConnectionAcceptsAnyCertificateAndRemembersIt() {
        val tm = PinnedTrustManager(null)
        tm.checkServerTrusted(arrayOf(other), "RSA")
        assertEquals(Pinning.fingerprint(other), tm.seen)
    }
    @Test fun refusesAnotherCertificate() {
        val tm = PinnedTrustManager(Pinning.fingerprint(expired))
        assertThrows(CertificateException::class.java) { tm.checkServerTrusted(arrayOf(other), "RSA") }
        assertTrue(tm.mismatch)
    }
}
