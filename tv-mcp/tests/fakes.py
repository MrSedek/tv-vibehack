"""A fake bridge: an asyncio TLS server with a self-signed certificate (127.0.0.1 only)."""

from __future__ import annotations

import asyncio
import datetime
import hashlib
import json
import ssl
from collections import deque
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID


def make_cert(directory: Path) -> tuple[Path, Path, str]:
    """Write a self-signed EC cert and key; return their paths and SHA-256(DER) hex."""
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "fake-bridge")])
    now = datetime.datetime.now(datetime.timezone.utc)
    cert = (
        x509.CertificateBuilder()
        .subject_name(name)
        .issuer_name(name)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - datetime.timedelta(days=1))
        .not_valid_after(now + datetime.timedelta(days=30))
        .sign(key, hashes.SHA256())
    )
    der = cert.public_bytes(serialization.Encoding.DER)
    directory.mkdir(parents=True, exist_ok=True)
    cert_path, key_path = directory / "cert.pem", directory / "key.pem"
    cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    key_path.write_bytes(
        key.private_bytes(
            serialization.Encoding.PEM,
            serialization.PrivateFormat.PKCS8,
            serialization.NoEncryption(),
        )
    )
    return cert_path, key_path, hashlib.sha256(der).hexdigest()


class FakeBridgeServer:
    def __init__(self, cert_dir: Path, *, token: str = "tok-123", port: int = 0) -> None:
        cert, key, self.fingerprint = make_cert(cert_dir)
        self._ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        self._ctx.load_cert_chain(cert, key)
        self._port = port
        self.token = token
        self.received: list[dict] = []
        self.hellos: list[dict] = []
        self.ctl_reply: dict | None = {"t": "now", "state": "paused", "app": "x", "pos": 7}
        self.lampa_replies: deque[dict] = deque()
        self.lampa_state = {"t": "lampa_state", "connected": True, "settings": False}
        self.now = {"t": "now", "state": "idle"}
        self.shelf = {"t": "shelf", "items": [{"key": "k1", "title": "Film"}]}
        self.tv = {"t": "tv", "on": True}
        self.apps = {"t": "apps", "items": [{"pkg": "a.b", "label": "AB"}]}
        self.refuse_token = False
        self.apps_error = False
        self.lampa_mute = False
        self.lampa_delay = 0.0
        self.silent = False   # do not answer ping
        self._writers: list[asyncio.StreamWriter] = []
        self._pairing: asyncio.StreamWriter | None = None
        self._nonce = "n0nce"
        self._server: asyncio.base_events.Server | None = None

    @property
    def port(self) -> int:
        assert self._server is not None
        return self._server.sockets[0].getsockname()[1]

    async def start(self) -> "FakeBridgeServer":
        self._server = await asyncio.start_server(
            self._handle, "127.0.0.1", self._port, ssl=self._ctx
        )
        return self

    async def stop(self) -> None:
        await self.drop_clients()
        if self._server:
            self._server.close()
            await self._server.wait_closed()
            self._server = None

    async def drop_clients(self) -> None:
        for w in list(self._writers):
            w.close()
        self._writers.clear()
        await asyncio.sleep(0.01)

    async def push(self, msg: dict) -> None:
        for w in list(self._writers):
            await self._send(w, msg)

    @staticmethod
    async def _send(w: asyncio.StreamWriter, msg: dict) -> None:
        w.write((json.dumps(msg, ensure_ascii=False) + "\n").encode())
        await w.drain()

    async def complete_pairing(self, nonce: str) -> None:
        """What the trampoline does when the link with the right nonce arrives."""
        assert nonce == self._nonce and self._pairing is not None
        await self._send(self._pairing, {"t": "paired", "token": self.token})
        await self._send(self._pairing, self.shelf)

    async def _handle(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        self._writers.append(writer)
        try:
            while line := await reader.readline():
                msg = json.loads(line)
                self.received.append(msg)
                await self._on_message(writer, msg)
        except (ConnectionError, asyncio.IncompleteReadError):
            pass
        finally:
            writer.close()
            if writer in self._writers:
                self._writers.remove(writer)

    async def _on_message(self, w: asyncio.StreamWriter, msg: dict) -> None:
        t = msg.get("t")
        if t == "hello":
            self.hellos.append(msg)
            if msg.get("token") is None:
                self._pairing = w
                await self._send(w, {"t": "pair", "nonce": self._nonce})
            elif self.refuse_token or msg["token"] != self.token:
                await self._send(w, {"t": "err", "code": "unauthorized"})
            else:
                for m in ({"t": "welcome"}, self.now, self.shelf, self.tv, self.lampa_state):
                    await self._send(w, m)
        elif t == "ping":
            if not self.silent:
                await self._send(w, {"t": "pong"})
        elif t == "get" and msg.get("what") == "apps":
            if self.apps_error:
                await self._send(w, {"t": "err", "code": "bad_request"})
            else:
                await self._send(w, self.apps)
        elif t == "ctl":
            await self._send(w, self.ctl_reply or {"t": "err", "code": "no_session"})
        elif t == "lampa" and not self.lampa_mute:
            reply = self.lampa_replies.popleft() if self.lampa_replies else {"t": "lampa", "ok": True}
            if self.lampa_delay:
                await asyncio.sleep(self.lampa_delay)
            await self._send(w, reply)
        elif t == "get" and msg.get("what") == "bad":
            await self._send(w, {"t": "err", "code": "bad_request"})
