package com.gathin.tvcompanion.remote

import com.gathin.tvcompanion.remote.proto.PoloProto.ConfigurationAck
import com.gathin.tvcompanion.remote.proto.PoloProto.Options
import com.gathin.tvcompanion.remote.proto.PoloProto.OuterMessage
import com.gathin.tvcompanion.remote.proto.PoloProto.PairingRequestAck
import com.gathin.tvcompanion.remote.proto.PoloProto.SecretAck
import com.google.protobuf.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class PoloPairingTest {
    private fun ok() = OuterMessage.newBuilder().setProtocolVersion(2).setStatus(OuterMessage.Status.STATUS_OK)
    private fun tv(vararg replies: OuterMessage) =
        ByteArrayOutputStream().also { o -> replies.forEach { Framing.write(o, it.toByteArray()) } }.toByteArray().inputStream()
    private fun sent(out: ByteArrayOutputStream): List<OuterMessage> {
        val input = out.toByteArray().inputStream()
        return generateSequence { Framing.read(input) }.map(OuterMessage::parseFrom).toList()
    }
    private val hex6 = Options.Encoding.newBuilder()
        .setType(Options.Encoding.EncodingType.ENCODING_TYPE_HEXADECIMAL).setSymbolLength(6).build()
    private fun happyTv() = tv(
        ok().setPairingRequestAck(PairingRequestAck.getDefaultInstance()).build(),
        ok().setOptions(Options.newBuilder().addInputEncodings(hex6).setPreferredRole(Options.RoleType.ROLE_TYPE_INPUT)).build(),
        ok().setConfigurationAck(ConfigurationAck.getDefaultInstance()).build(),
        ok().setSecretAck(SecretAck.newBuilder().setSecret(ByteString.copyFrom(byteArrayOf(0)))).build())

    @Test fun walksThroughThePairingExchange() {
        val v = vectors().first(); val out = ByteArrayOutputStream()
        PoloPairing(happyTv(), out, v.client, v.server).apply { start("ТВ-пульт (Galaxy)"); finish(v.code) }
        val m = sent(out)
        assertEquals(4, m.size)
        assertEquals("ТВ-пульт (Galaxy)", m[0].pairingRequest.clientName)
        assertEquals("atvremote", m[0].pairingRequest.serviceName)
        assertEquals(Options.RoleType.ROLE_TYPE_INPUT, m[1].options.preferredRole)
        assertEquals(hex6, m[1].options.getInputEncodings(0))
        assertEquals(Options.RoleType.ROLE_TYPE_INPUT, m[2].configuration.clientRole)
        assertEquals(hex6, m[2].configuration.encoding)
        assertEquals(v.secret, m[3].secret.secret.toByteArray().toHex())
        m.forEach { assertEquals(2, it.protocolVersion); assertEquals(OuterMessage.Status.STATUS_OK, it.status) }
    }

    @Test fun wrongCodeSendsNoSecret() {
        val v = vectors().first(); val out = ByteArrayOutputStream()
        val p = PoloPairing(happyTv(), out, v.client, v.server).apply { start("x") }
        assertThrows(PoloPairing.WrongCode::class.java) { p.finish(v.wrongCode) }
        assertEquals(3, sent(out).size)
    }

    @Test fun tvErrorStatusFails() {
        val v = vectors().first()
        val input = tv(OuterMessage.newBuilder().setProtocolVersion(2).setStatus(OuterMessage.Status.STATUS_ERROR).build())
        assertThrows(PoloPairing.Failed::class.java) { PoloPairing(input, ByteArrayOutputStream(), v.client, v.server).start("x") }
    }

    @Test fun tvHangingUpFails() {
        val v = vectors().first()
        assertThrows(PoloPairing.Failed::class.java) {
            PoloPairing(ByteArrayInputStream(ByteArray(0)), ByteArrayOutputStream(), v.client, v.server).start("x")
        }
    }
}
