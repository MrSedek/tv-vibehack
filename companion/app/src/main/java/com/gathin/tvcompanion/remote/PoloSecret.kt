package com.gathin.tvcompanion.remote

import java.math.BigInteger
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey

/**
 * The pairing secret, as androidtvremote2 computes it: SHA-256 over both public keys and the last
 * four hex digits of the code on the TV screen. The first two digits are a check byte, the hash's
 * first byte, so a mistyped code is caught before anything is sent.
 */
object PoloSecret {

    private val CODE = Regex("[0-9A-Fa-f]{6}")

    /** Exactly six hex digits, in either case. */
    fun isValidCode(code: String): Boolean = CODE.matches(code)

    /** The secret for [code], or null when the code is malformed or its check byte does not match. */
    fun compute(client: RSAPublicKey, server: RSAPublicKey, code: String): ByteArray? {
        if (!isValidCode(code)) return null
        val sha = MessageDigest.getInstance("SHA-256")
        sha.update(unsigned(client.modulus))
        sha.update(unsigned(client.publicExponent))
        sha.update(unsigned(server.modulus))
        sha.update(unsigned(server.publicExponent))
        sha.update(hex(code.substring(2)))
        val hash = sha.digest()
        return if (hash[0] == hex(code.substring(0, 2))[0]) hash else null
    }

    /** Big-endian bytes without the sign byte BigInteger puts in front of a set top bit. */
    private fun unsigned(n: BigInteger): ByteArray {
        val bytes = n.toByteArray()
        return if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes.copyOfRange(1, bytes.size) else bytes
    }

    private fun hex(digits: String) = ByteArray(digits.length / 2) { i ->
        digits.substring(2 * i, 2 * i + 2).toInt(16).toByte()
    }
}
