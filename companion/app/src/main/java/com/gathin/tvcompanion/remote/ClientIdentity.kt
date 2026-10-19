package com.gathin.tvcompanion.remote

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.math.BigInteger
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Calendar
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/**
 * This phone's identity to the TV's Remote service: an RSA key with a self-signed certificate, made
 * once in AndroidKeyStore. Pairing ties the TV to this key, so it has to stay the same between runs.
 */
object ClientIdentity {

    const val ALIAS = "remote"

    private const val TAG = "TvCompanion"
    private const val KEY_STORE = "AndroidKeyStore"

    /** Built on first use; [forget] drops it with the key. */
    private var context: SSLContext? = null

    /** The key the pairing secret is computed from. */
    @Synchronized
    fun publicKey(): RSAPublicKey = keyStore().getCertificate(ALIAS).publicKey as RSAPublicKey

    /**
     * TLS for both Remote ports: presents this phone's certificate and takes any from the TV, as
     * androidtvremote2 does. The TV's certificate is bound to the phone by the pairing hash instead.
     */
    @Synchronized
    fun sslContext(): SSLContext = context ?: build().also { context = it }

    /** Deletes the key; the next use makes a new one, which the TV has to be paired with again. */
    @Synchronized
    fun forget() {
        val ks = KeyStore.getInstance(KEY_STORE).apply { load(null) }
        if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
        context = null
    }

    private fun build(): SSLContext {
        val ks = keyStore()
        val key = ks.getKey(ALIAS, null) as PrivateKey
        val chain = ks.getCertificateChain(ALIAS).map { it as X509Certificate }.toTypedArray()
        return SSLContext.getInstance("TLS").apply { init(arrayOf(ClientKeyManager(key, chain)), arrayOf(AnyServer), null) }
    }

    /** AndroidKeyStore with the key in it, made if it is not there yet. */
    private fun keyStore(): KeyStore {
        val ks = KeyStore.getInstance(KEY_STORE).apply { load(null) }
        if (!ks.containsAlias(ALIAS)) {
            val end = Calendar.getInstance().apply { add(Calendar.YEAR, 30) }
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, KEY_STORE).apply {
                initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                        KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    // TLS 1.2 signs with PKCS#1, TLS 1.3 with PSS.
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                    // Conscrypt hands this key to BoringSSL as a raw RSA key: BoringSSL pads PSS itself and
                    // asks the key store for RSA/ECB/NoPadding, which KeyMint signs only with padding NONE.
                    // Without it the TLS 1.3 handshake fails (INCOMPATIBLE_PADDING_MODE).
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setCertificateSubject(X500Principal("CN=tvcompanion"))
                    .setCertificateSerialNumber(BigInteger.ONE)
                    .setCertificateNotBefore(Date())
                    .setCertificateNotAfter(end.time)
                    .build())
            }.generateKeyPair()
            Log.i(TAG, "remote: made the client key")
        }
        return ks
    }

    /** Offers the one client key to any server that asks for a certificate; never acts as a server. */
    private class ClientKeyManager(private val key: PrivateKey, private val chain: Array<X509Certificate>) :
        X509ExtendedKeyManager() {

        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS

        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS

        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)

        override fun getCertificateChain(alias: String?) = if (alias == ALIAS) chain else null

        override fun getPrivateKey(alias: String?) = if (alias == ALIAS) key else null

        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    }

    /** The TV's certificate is self-signed and unknown before pairing; pairing checks its key instead. */
    private object AnyServer : X509TrustManager {

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("the phone is never a TLS server")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
