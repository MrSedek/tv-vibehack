package com.gathin.tvcompanion.bridge

import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

object Pinning {

    /** SHA-256 of the certificate's DER bytes, lowercase hex: what the phone pins the bridge by. */
    fun fingerprint(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }
}

/**
 * Trusts the bridge by its certificate's fingerprint alone. The bridge's certificate is self-signed
 * and a stick's clock can be far off, so neither the issuer nor the dates are checked.
 *
 * With [pin] null (the first connection, before pairing) any certificate is accepted; [seen] then
 * holds its fingerprint for the caller to pin once pairing succeeds. With a [pin], any other
 * certificate is refused and [mismatch] is set, so the caller can offer to pair again.
 */
class PinnedTrustManager(private val pin: String?) : X509TrustManager {

    /** The fingerprint of the last certificate the bridge presented. */
    @Volatile var seen: String? = null
        private set

    /** Whether the bridge presented a certificate other than the pinned one. */
    @Volatile var mismatch: Boolean = false
        private set

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val cert = chain?.firstOrNull() ?: throw CertificateException("no certificate")
        val fingerprint = Pinning.fingerprint(cert)
        seen = fingerprint
        if (pin != null && pin != fingerprint) {
            mismatch = true
            throw CertificateException("certificate $fingerprint is not the pinned one")
        }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("the phone is never a TLS server")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
