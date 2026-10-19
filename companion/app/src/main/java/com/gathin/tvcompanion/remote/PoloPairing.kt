package com.gathin.tvcompanion.remote

import com.gathin.tvcompanion.remote.proto.PoloProto.Configuration
import com.gathin.tvcompanion.remote.proto.PoloProto.Options
import com.gathin.tvcompanion.remote.proto.PoloProto.OuterMessage
import com.gathin.tvcompanion.remote.proto.PoloProto.PairingRequest
import com.gathin.tvcompanion.remote.proto.PoloProto.Secret
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.interfaces.RSAPublicKey

/**
 * The polo exchange on the pairing port, over a TLS connection the caller has opened: [start] makes
 * the TV show a code, [finish] answers it with the secret. Messages and constants are those of
 * androidtvremote2. [client] is this phone's key, [server] the one from the TV's certificate.
 */
class PoloPairing(
    private val input: InputStream,
    private val output: OutputStream,
    private val client: RSAPublicKey,
    private val server: RSAPublicKey,
) {

    /** The TV refused, hung up or answered out of turn; pairing has to start over on a new connection. */
    class Failed(message: String) : IOException(message)

    /** The code cannot be the one on the TV screen; nothing was sent, so another code can be tried. */
    class WrongCode : Exception("wrong code")

    /** Asks to pair and agrees on a six-digit hex code; when this returns, the TV shows the code. */
    fun start(clientName: String) {
        send(message().setPairingRequest(
            PairingRequest.newBuilder().setServiceName(SERVICE_NAME).setClientName(clientName)))
        expect("pairing_request_ack", OuterMessage::hasPairingRequestAck)
        send(message().setOptions(
            Options.newBuilder().addInputEncodings(HEX_CODE).setPreferredRole(Options.RoleType.ROLE_TYPE_INPUT)))
        expect("options", OuterMessage::hasOptions)
        send(message().setConfiguration(
            Configuration.newBuilder().setEncoding(HEX_CODE).setClientRole(Options.RoleType.ROLE_TYPE_INPUT)))
        expect("configuration_ack", OuterMessage::hasConfigurationAck)
    }

    /** Sends the secret for [code]; throws [WrongCode], sending nothing, when its check byte is off. */
    fun finish(code: String) {
        val secret = PoloSecret.compute(client, server, code) ?: throw WrongCode()
        send(message().setSecret(Secret.newBuilder().setSecret(ByteString.copyFrom(secret))))
        expect("secret_ack", OuterMessage::hasSecretAck)
    }

    private fun message() =
        OuterMessage.newBuilder().setProtocolVersion(PROTOCOL_VERSION).setStatus(OuterMessage.Status.STATUS_OK)

    private fun send(message: OuterMessage.Builder) = Framing.write(output, message.build().toByteArray())

    /** Reads the TV's next message, which has to be OK and carry [field]. */
    private fun expect(field: String, has: (OuterMessage) -> Boolean) {
        val raw = try {
            Framing.read(input)
        } catch (e: EOFException) {
            null
        } ?: throw Failed("the TV hung up instead of sending $field")
        val reply = try {
            OuterMessage.parseFrom(raw)
        } catch (e: InvalidProtocolBufferException) {
            throw Failed("the TV sent an unreadable message instead of $field")
        }
        if (reply.status != OuterMessage.Status.STATUS_OK) throw Failed("the TV answered ${reply.status} instead of $field")
        if (!has(reply)) throw Failed("the TV sent something other than $field")
    }

    private companion object {
        const val PROTOCOL_VERSION = 2
        const val SERVICE_NAME = "atvremote"
        val HEX_CODE: Options.Encoding = Options.Encoding.newBuilder()
            .setType(Options.Encoding.EncodingType.ENCODING_TYPE_HEXADECIMAL)
            .setSymbolLength(6)
            .build()
    }
}
