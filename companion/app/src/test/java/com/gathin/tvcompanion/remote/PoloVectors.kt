package com.gathin.tvcompanion.remote

import org.json.JSONArray
import java.security.cert.CertificateFactory
import java.security.interfaces.RSAPublicKey

/** One pairing computed by androidtvremote2 (companion/tools/polo_vectors.py). */
data class Vector(
    val client: RSAPublicKey,
    val server: RSAPublicKey,
    val code: String,
    val secret: String,
    val wrongCode: String,
)

fun vectors(): List<Vector> {
    val all = JSONArray(Vector::class.java.getResource("/polo-vectors.json")!!.readText())
    return (0 until all.length()).map { i ->
        val v = all.getJSONObject(i)
        Vector(
            client = publicKey(v.getString("client_cert")),
            server = publicKey(v.getString("server_cert")),
            code = v.getString("code"),
            secret = v.getString("secret"),
            wrongCode = v.getString("wrong_code"),
        )
    }
}

fun publicKey(pem: String): RSAPublicKey =
    CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream()).publicKey as RSAPublicKey

/** Lowercase hex, the way the vectors spell secrets. */
fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
