package com.gathin.tvcompanion.remote

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException

class FramingTest {
    /** Hands out at most one byte per read, like a slow socket. */
    private class Trickle(bytes: ByteArray) : FilterInputStream(ByteArrayInputStream(bytes)) {
        override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 1))
    }

    @Test fun writesVarintLengthThenBody() {
        val out = ByteArrayOutputStream()
        Framing.write(out, ByteArray(300) { 7 })
        val b = out.toByteArray()
        assertEquals(302, b.size)
        assertEquals(0xAC.toByte(), b[0]); assertEquals(0x02.toByte(), b[1])
    }

    @Test fun readsMessagesSplitAnywhere() {
        val out = ByteArrayOutputStream()
        Framing.write(out, byteArrayOf(1, 2, 3)); Framing.write(out, ByteArray(200) { 9 })
        val input = Trickle(out.toByteArray())
        assertArrayEquals(byteArrayOf(1, 2, 3), Framing.read(input))
        assertEquals(200, Framing.read(input)!!.size)
        assertNull(Framing.read(input))
    }

    @Test(expected = EOFException::class) fun truncatedBodyFails() {
        Framing.read(ByteArrayInputStream(byteArrayOf(5, 1, 2)))
    }

    @Test(expected = IOException::class) fun refusesHugeLength() {
        Framing.read(ByteArrayInputStream(byteArrayOf(0x80.toByte(), 0x80.toByte(), 0x08)))   // 131072
    }
}
