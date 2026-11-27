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


class FakeAndroidTVRemote:
    """A stand-in for androidtvremote2.AndroidTVRemote: no network, scripted connect outcomes."""

    def __init__(self, client_name, certfile, keyfile, host, **kwargs):
        self.client_name, self.certfile, self.keyfile, self.host = client_name, certfile, keyfile, host
        self.new_cert = False  # what async_generate_cert_if_missing reports
        self.connect_results: list = []  # exceptions to raise, one per attempt; empty = success
        self.connect_calls = 0
        self.reconnecting = 0
        self.invalid_auth_callback = None
        self.disconnected = False
        self.connected = False
        self.send_error = None
        self.sent: list = []
        self.pairing_started = False
        self.pairing_code = None
        self.finish_error = None
        self.is_on = None
        self.current_app = ""
        self.volume_info = None
        self._cbs: dict[str, list] = {"on": [], "app": [], "vol": [], "avail": []}

    def add_is_on_updated_callback(self, cb):
        self._cbs["on"].append(cb)

    def add_current_app_updated_callback(self, cb):
        self._cbs["app"].append(cb)

    def add_volume_info_updated_callback(self, cb):
        self._cbs["vol"].append(cb)

    def add_is_available_updated_callback(self, cb):
        self._cbs["avail"].append(cb)

    # Test-side drivers for the library's push callbacks.
    def push_is_on(self, value):
        self.is_on = value
        [cb(value) for cb in self._cbs["on"]]

    def push_app(self, value):
        self.current_app = value
        [cb(value) for cb in self._cbs["app"]]

    def push_volume(self, value):
        self.volume_info = value
        [cb(value) for cb in self._cbs["vol"]]

    def push_available(self, value):
        [cb(value) for cb in self._cbs["avail"]]

    async def async_generate_cert_if_missing(self):
        return self.new_cert

    async def async_connect(self):
        self.connect_calls += 1
        if self.connect_results:
            raise self.connect_results.pop(0)
        self.connected = True

    def keep_reconnecting(self, invalid_auth_callback=None):
        if not self.connected:  # the real library's reconnect task needs a prior connection
            raise AttributeError("keep_reconnecting before a successful connect")
        self.reconnecting += 1
        self.invalid_auth_callback = invalid_auth_callback

    def disconnect(self):
        self.disconnected = True

    def send_key_command(self, key, direction="SHORT"):
        if self.send_error:
            raise self.send_error
        self.sent.append(("key", key, direction))

    def send_text(self, text):
        if self.send_error:
            raise self.send_error
        self.sent.append(("text", text))

    def send_launch_app_command(self, link):
        if self.send_error:
            raise self.send_error
        self.sent.append(("link", link))

    async def async_start_pairing(self):
        self.pairing_started = True

    async def async_finish_pairing(self, code):
        self.pairing_code = code
        if self.finish_error:
            raise self.finish_error
