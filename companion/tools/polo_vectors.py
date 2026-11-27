#!/usr/bin/env python3
"""Pairing-secret vectors for the phone's PoloSecret, computed by androidtvremote2 itself.

For each vector: two fresh RSA 2048 certificates and a 4-hex-digit code suffix. The library's own
PairingProtocol.async_finish_pairing is tried with all 256 prefixes against a stand-in TLS transport;
it refuses every prefix but the one that matches the hash's first byte and sends the secret for that
one. Prints JSON to stdout:
    tools/venv/bin/python -I companion/tools/polo_vectors.py > companion/app/src/test/resources/polo-vectors.json
"""
import asyncio
import json
import os
import tempfile

from androidtvremote2.base import _DecodeVarint
from androidtvremote2.certificate_generator import generate_selfsigned_cert
from androidtvremote2.exceptions import InvalidAuth
from androidtvremote2.pairing import PairingProtocol
from androidtvremote2.polo_pb2 import OuterMessage
from cryptography import x509
from cryptography.hazmat.primitives.serialization import Encoding


class Transport:
    """Just what PairingProtocol touches: the server's certificate and writes."""

    def __init__(self, server_der):
        self.server_der, self.written = server_der, bytearray()

    def get_extra_info(self, name):
        return self if name == "ssl_object" else None

    def getpeercert(self, binary_form):
        return self.server_der

    def write(self, data):
        self.written += data

    def is_closing(self):
        return False

    def close(self):
        pass


async def secret(client_pem, server_der, code):
    """The secret the library sends for this code, or None when it refuses the code."""
    with tempfile.NamedTemporaryFile("wb", suffix=".pem", delete=False) as f:
        f.write(client_pem)
    loop = asyncio.get_running_loop()
    p = PairingProtocol(loop.create_future(), "vectors", f.name, loop)
    p.connection_made(Transport(server_der))
    task = asyncio.create_task(p.async_finish_pairing(code))
    while not task.done() and not p.transport.written:
        await asyncio.sleep(0.001)
    if task.done():
        os.unlink(f.name)
        try:
            task.result()
        except InvalidAuth:
            return None
        raise AssertionError("finished without sending a secret")
    ack = OuterMessage(protocol_version=2, status=OuterMessage.Status.STATUS_OK)
    ack.secret_ack.secret = b"\0"
    raw = ack.SerializeToString()
    p.data_received(bytes([len(raw)]) + raw)
    await task
    os.unlink(f.name)
    size, pos = _DecodeVarint(bytes(p.transport.written), 0)
    sent = OuterMessage()
    sent.ParseFromString(bytes(p.transport.written[pos:pos + size]))
    return sent.secret.secret


async def vector(suffix):
    client_pem, _ = generate_selfsigned_cert("client")
    server_pem, _ = generate_selfsigned_cert("server")
    server_der = x509.load_pem_x509_certificate(server_pem).public_bytes(Encoding.DER)
    found, refused = None, []
    for prefix in range(256):
        code = f"{prefix:02X}{suffix}"
        s = await secret(client_pem, server_der, code)
        if s is None:
            refused.append(code)
        else:
            found = (code, s)
    assert found and len(refused) == 255
    return {"client_cert": client_pem.decode(), "server_cert": server_pem.decode(),
            "code": found[0], "secret": found[1].hex(), "wrong_code": refused[0]}


async def main():
    print(json.dumps([await vector(s) for s in ("0000", "A1B2", "FFFF")], indent=2))


asyncio.run(main())
