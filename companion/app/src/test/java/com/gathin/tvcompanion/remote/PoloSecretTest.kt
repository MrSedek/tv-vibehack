package com.gathin.tvcompanion.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PoloSecretTest {
    @Test fun matchesAndroidTvRemote2() = vectors().forEach { v ->
        assertEquals(v.secret, PoloSecret.compute(v.client, v.server, v.code)!!.toHex())
    }
    @Test fun codeIsCaseInsensitive() = vectors().forEach { v ->
        assertEquals(v.secret, PoloSecret.compute(v.client, v.server, v.code.lowercase())!!.toHex())
    }
    @Test fun refusesCodeWithAWrongCheckByte() = vectors().forEach { v ->
        assertNull(PoloSecret.compute(v.client, v.server, v.wrongCode))
    }
    @Test fun refusesMalformedCodes() {
        val v = vectors().first()
        for (bad in listOf("", "12345", "1234567", "12345G", " 12345")) {
            assertFalse(PoloSecret.isValidCode(bad)); assertNull(PoloSecret.compute(v.client, v.server, bad))
        }
    }
}
