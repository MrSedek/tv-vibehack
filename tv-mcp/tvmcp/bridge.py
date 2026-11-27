"""A lasting client for the stick's bridge: TLS, one JSON message per line, pinned fingerprint."""

from __future__ import annotations

import asyncio
import contextlib
import hashlib
import json
import os
import ssl
import time
import uuid
from pathlib import Path
from typing import Any, Awaitable, Callable

from .errors import (
    BRIDGE_CERT_CHANGED,
    BRIDGE_OFFLINE,
    BRIDGE_REFUSED,
    LAMPA_NO_ANSWER,
    LAMPA_PLUGIN_OFFLINE,
    LAMPA_SETTINGS,
    NEED_PAIR_BRIDGE,
    NOTHING_PLAYING,
    PAIR_TIMEOUT,
    TvError,
)
from .guard import LampaView

PORT = 47321
_LATE_GRACE = 10.0  # how long a late reply to a timed-out or cancelled request is still dropped
_LINE_LIMIT = 1 << 22  # the shelf and app lists can be large


def _load(state_dir: Path) -> dict:
    try:
        return json.loads((state_dir / "bridge.json").read_text())
    except (FileNotFoundError, ValueError):
        return {}


def _save(state_dir: Path, st: dict) -> None:
    state_dir.mkdir(parents=True, exist_ok=True)
    path = state_dir / "bridge.json"
    tmp = path.with_suffix(".tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        json.dump(st, f, indent=2)
    os.replace(tmp, path)


def _tls_context() -> ssl.SSLContext:
    # The bridge's certificate is self-signed; trust is its pinned fingerprint instead.
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    return ctx


async def _open(host: str, port: int, timeout: float):
    reader, writer = await asyncio.wait_for(
        asyncio.open_connection(host, port, ssl=_tls_context(), limit=_LINE_LIMIT), timeout
    )
    der = writer.get_extra_info("ssl_object").getpeercert(binary_form=True)
    return reader, writer, hashlib.sha256(der).hexdigest()


def _encode(msg: dict) -> bytes:
    return (json.dumps(msg, ensure_ascii=False) + "\n").encode()


class _Fatal(Exception):
    """The session cannot be retried; carries the text for `error`."""


class BridgeClient:
    def __init__(
        self,
        host: str,
        state_dir: Path,
        name: str,
        *,
        port: int = PORT,
        ping_every: float = 60.0,
        backoff: tuple[float, float] = (1.0, 30.0),
    ) -> None:
        self._host, self._state_dir, self._name, self._port = host, Path(state_dir), name, port
        self._ping_every = ping_every
        self._backoff = backoff
        self.connected = False
        self.now: dict | None = None
        # time.monotonic() when `now` arrived: the bridge resends it only when the position jumps.
        self.now_at: float | None = None
        self.tv_on: bool | None = None
        self.shelf: list[dict] = []
        self.lampa: LampaView | None = None
        self.error: str | None = None
        self._writer: asyncio.StreamWriter | None = None
        # One request in flight per connection: replies carry no id, so any apps/lampa/err reply
        # belongs to the one request in flight (the bridge answers requests in order).
        self._lock = asyncio.Lock()
        self._inflight: tuple[str, asyncio.Future] | None = None
        # After a client-side timeout or cancellation: (kind, deadline); drop the late reply of that
        # kind (or an err).
        self._discard: tuple[str, float] | None = None
        self._connected_ev = asyncio.Event()
        self._stopped_ev = asyncio.Event()

    # ---- connection loop -----------------------------------------------------------------------

    async def run(self) -> None:
        delay = self._backoff[0]
        self._stopped_ev.clear()  # run() may be started again after it ended
        try:
            while True:
                try:
                    welcomed = await self._session()
                except _Fatal as e:
                    self.error = str(e)
                    return
                except (OSError, ssl.SSLError, asyncio.TimeoutError, asyncio.IncompleteReadError,
                        ValueError, KeyError, TypeError, AttributeError):
                    # includes well-formed but unexpected lines: treat as a protocol error
                    welcomed = False
                finally:
                    self._on_disconnect()
                if welcomed:
                    delay = self._backoff[0]
                await asyncio.sleep(delay)
                delay = min(delay * 2, self._backoff[1])
        finally:
            self._on_disconnect()
            self._stopped_ev.set()

    async def _session(self) -> bool:
        """One connection. True if the bridge accepted our token; raises _Fatal when retrying is futile."""
        st = _load(self._state_dir)
        if not st.get("token") or not st.get("fingerprint"):
            raise _Fatal(NEED_PAIR_BRIDGE)
        reader, writer, fp = await _open(self._host, self._port, 10)
        self._writer = writer
        pinger: asyncio.Task | None = None
        try:
            if fp != st["fingerprint"]:
                raise _Fatal(BRIDGE_CERT_CHANGED)  # before hello: the token stays with us
            hello = {"t": "hello", "v": 1, "id": st.get("id", ""), "name": self._name,
                     "token": st["token"]}
            writer.write(_encode(hello))
            await writer.drain()
            welcomed = False
            # A live bridge answers each ping with a pong, so silence this long means a dead link.
            idle = max(3 * self._ping_every, 1.0)
            while True:
                line = await asyncio.wait_for(reader.readline(), idle)
                if not line:
                    return welcomed
                msg = json.loads(line)
                if not isinstance(msg, dict):
                    raise ValueError("not an object")
                t = msg.get("t")
                if not welcomed:
                    if t == "err" and msg.get("code") == "unauthorized":
                        st.pop("token", None)
                        _save(self._state_dir, st)
                        raise _Fatal(NEED_PAIR_BRIDGE)
                    if t != "welcome":
                        return False
                    welcomed = True
                    self.connected = True
                    self._connected_ev.set()
                    pinger = asyncio.create_task(self._ping_loop())
                    continue
                self._dispatch(t, msg)
        finally:
            if pinger:
                pinger.cancel()
                await asyncio.wait([pinger])  # an outer cancellation still propagates
            writer.close()
            with contextlib.suppress(Exception):
                await writer.wait_closed()

    async def _ping_loop(self) -> None:
        while True:
            await asyncio.sleep(self._ping_every)
            with contextlib.suppress(TvError):
                await self._send({"t": "ping"})

    def _on_disconnect(self) -> None:
        self.connected = False
        self._connected_ev.clear()
        self._writer = None
        self.now, self.now_at, self.tv_on, self.shelf, self.lampa = None, None, None, [], None
        self._discard = None
        if self._inflight:
            _, fut = self._inflight
            self._inflight = None
            if not fut.done():
                fut.set_exception(TvError(BRIDGE_OFFLINE))

    def _dispatch(self, t: str | None, msg: dict) -> None:
        if t == "now":
            self.now = {k: v for k, v in msg.items() if k != "t"}
            self.now_at = time.monotonic()
            # A pushed now racing a ctl reply may answer ctl with the older state; acceptable,
            # the tool layer re-reads `now` afterwards.
            self._deliver("ctl", msg)
        elif t == "shelf":
            self.shelf = msg.get("items", [])
        elif t == "tv":
            self.tv_on = bool(msg.get("on"))
        elif t == "lampa_state":
            self.lampa = LampaView(bool(msg.get("connected")), bool(msg.get("settings")))
        elif t in ("apps", "lampa", "err"):
            self._deliver(t, msg)

    def _deliver(self, kind: str, msg: dict) -> None:
        """Give a reply to the request in flight, or drop it if it is the late answer to a timed-out one."""
        if self._discard:
            dkind, deadline = self._discard
            if time.monotonic() > deadline:
                self._discard = None
            elif kind == "err" or kind == dkind:
                self._discard = None
                return
        if self._inflight:
            ikind, fut = self._inflight
            if (kind == "err" or kind == ikind) and not fut.done():
                self._inflight = None
                fut.set_result(msg)

    # ---- requests ------------------------------------------------------------------------------

    async def wait_connected(self, timeout: float) -> bool:
        if self.connected:
            return True
        waiters = [asyncio.ensure_future(ev.wait()) for ev in (self._connected_ev, self._stopped_ev)]
        try:
            await asyncio.wait(waiters, timeout=timeout, return_when=asyncio.FIRST_COMPLETED)
        finally:
            for w in waiters:
                w.cancel()
        return self.connected

    async def _send(self, msg: dict) -> None:
        w = self._writer
        if not self.connected or w is None:
            raise TvError(BRIDGE_OFFLINE)
        try:
            w.write(_encode(msg))
            await w.drain()
        except (OSError, ssl.SSLError) as e:
            raise TvError(BRIDGE_OFFLINE) from e

    async def _request(self, kind: str, msg: dict, timeout: float, on_timeout: str = BRIDGE_OFFLINE) -> dict:
        if not self.connected:
            raise TvError(BRIDGE_OFFLINE)
        async with self._lock:
            if not self.connected:
                raise TvError(BRIDGE_OFFLINE)
            fut: asyncio.Future = asyncio.get_running_loop().create_future()
            entry = (kind, fut)
            self._inflight = entry
            try:
                await self._send(msg)
                return await asyncio.wait_for(fut, timeout)
            except asyncio.TimeoutError:
                self._discard = (kind, time.monotonic() + _LATE_GRACE)
                raise TvError(on_timeout) from None
            except asyncio.CancelledError:
                # The request went out (the write is synchronous): its reply must not answer the
                # next one. Unless the reply was already in when the cancellation came.
                if not fut.done() or fut.cancelled():
                    self._discard = (kind, time.monotonic() + _LATE_GRACE)
                raise
            finally:
                if self._inflight is entry:
                    self._inflight = None

    @staticmethod
    def _refused(reply: dict) -> TvError:
        return TvError(f"{BRIDGE_REFUSED}: {reply.get('code')}")

    async def get_apps(self, timeout: float = 5.0) -> list[dict]:
        reply = await self._request("apps", {"t": "get", "what": "apps"}, timeout)
        if reply.get("t") == "err":
            raise self._refused(reply)
        return reply.get("items", [])

    async def ctl(self, action: str, ms: int | None = None, timeout: float = 3.0) -> dict:
        msg: dict[str, Any] = {"t": "ctl", "a": action}
        if ms is not None:
            msg["ms"] = ms
        reply = await self._request("ctl", msg, timeout)
        if reply.get("t") == "err":
            if reply.get("code") == "no_session":
                raise TvError(NOTHING_PLAYING)
            raise self._refused(reply)
        return {k: v for k, v in reply.items() if k != "t"}

    async def tell_tv_on(self) -> None:
        await self._send({"t": "tv", "on": True})

    async def lampa_op(self, op: str, *, timeout: float = 7.0, **fields: Any) -> dict:
        reply = await self._request(
            "lampa", {"t": "lampa", "op": op, **fields}, timeout, on_timeout=LAMPA_NO_ANSWER
        )
        if reply.get("t") == "err":
            code = reply.get("code")
            if code == "lampa_offline":
                raise TvError(LAMPA_PLUGIN_OFFLINE)
            if code == "lampa_timeout":
                raise TvError(LAMPA_NO_ANSWER)
            raise self._refused(reply)
        if reply.get("error") == "settings":
            raise TvError(LAMPA_SETTINGS)
        return {k: v for k, v in reply.items() if k != "t"}


async def pair_bridge(
    host: str,
    state_dir: Path,
    name: str,
    open_link: Callable[[str], Awaitable[None]],
    *,
    port: int = PORT,
    timeout: float = 20.0,
) -> None:
    """Trust the bridge's certificate on first use and trade a nonce for a token.

    `open_link` must make the TV open the given tvbridge:// link (through the Remote service).
    """
    state_dir = Path(state_dir)
    st = _load(state_dir)
    st.setdefault("id", str(uuid.uuid4()))
    st.pop("token", None)
    try:
        reader, writer, fp = await _open(host, port, min(timeout, 10))
    except (OSError, ssl.SSLError, asyncio.TimeoutError) as e:
        raise TvError(BRIDGE_OFFLINE) from e
    try:
        writer.write(_encode({"t": "hello", "v": 1, "id": st["id"], "name": name}))
        await writer.drain()

        async def read() -> dict:
            line = await reader.readline()
            if not line:
                raise TvError(BRIDGE_OFFLINE)
            msg = json.loads(line)
            if not isinstance(msg, dict):
                raise ValueError("not an object")
            return msg

        async def exchange() -> str:
            msg = await read()
            if msg.get("t") != "pair" or not isinstance(msg.get("nonce"), str):
                raise TvError(f"{BRIDGE_REFUSED}: {msg.get('code', msg.get('t'))}")
            await open_link(f"tvbridge://pair?n={msg['nonce']}")
            while True:
                msg = await read()
                if msg.get("t") == "paired" and isinstance(msg.get("token"), str):
                    return msg["token"]
                if msg.get("t") in ("paired", "err"):
                    raise TvError(f"{BRIDGE_REFUSED}: {msg.get('code', msg.get('t'))}")

        try:
            token = await asyncio.wait_for(exchange(), timeout)
        except asyncio.TimeoutError:
            raise TvError(PAIR_TIMEOUT) from None
        except (OSError, ssl.SSLError, ValueError) as e:
            raise TvError(BRIDGE_OFFLINE) from e
        st["token"], st["fingerprint"] = token, fp
        _save(state_dir, st)
    finally:
        writer.close()
        with contextlib.suppress(Exception):
            await writer.wait_closed()
