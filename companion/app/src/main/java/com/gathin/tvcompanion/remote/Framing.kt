package com.gathin.tvcompanion.remote

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Remote v2 framing, the same on the pairing and the command port: every protobuf message is
 * preceded by its length as an unsigned varint.
 */
object Framing {

    /** Longest message accepted from the TV, in bytes; a longer length means the stream is garbage. */
    const val MAX_MESSAGE = 65_536

    /** A length takes at most five varint bytes. */
    private const val MAX_LENGTH_BYTES = 5

    /** Writes [message] with its length in front, in one write, and flushes. */
    fun write(out: OutputStream, message: ByteArray) {
        val frame = ByteArray(MAX_LENGTH_BYTES + message.size)
        var n = message.size
        var at = 0
        while (n >= 0x80) {
            frame[at++] = (n and 0x7F or 0x80).toByte()
            n = n ushr 7
        }
        frame[at++] = n.toByte()
        message.copyInto(frame, at)
        out.write(frame, 0, at + message.size)
        out.flush()
    }

    /**
     * The next message, or null when the stream ends cleanly between messages.
     * Throws [EOFException] when it ends inside one and [IOException] on a length over [MAX_MESSAGE].
     */
    fun read(input: InputStream): ByteArray? {
        var size = 0L
        var count = 0
        while (true) {
            val b = input.read()
            if (b < 0) {
                if (count == 0) return null
                throw EOFException("stream ended inside a message length")
            }
            size = size or ((b and 0x7F).toLong() shl (7 * count))
            count++
            if (b and 0x80 == 0) break
            if (count == MAX_LENGTH_BYTES) throw IOException("message length longer than $MAX_LENGTH_BYTES bytes")
        }
        if (size > MAX_MESSAGE) throw IOException("message of $size bytes, more than $MAX_MESSAGE")
        val body = ByteArray(size.toInt())
        DataInputStream(input).readFully(body)
        return body
    }
}
