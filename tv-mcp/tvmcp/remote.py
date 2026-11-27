"""A link to the stick's Android TV Remote service: keys, text, links, and what the TV reports."""

from __future__ import annotations

import asyncio
import contextlib
import logging
from pathlib import Path
from typing import Callable

from androidtvremote2 import AndroidTVRemote, CannotConnect, ConnectionClosed, InvalidAuth

from .errors import NEED_PAIR_REMOTE, STICK_OFFLINE, TvError

log = logging.getLogger(__name__)

RETRY_MIN = 1.0  # first pause between connection attempts, seconds
RETRY_MAX = 30.0
LONG_PRESS_SECONDS = 0.5


def _build(factory, host: str, state_dir: Path, name: str):
    state_dir.mkdir(parents=True, exist_ok=True)
    return factory(name, str(state_dir / "remote-cert.pem"), str(state_dir / "remote-key.pem"), host)


class RemoteLink:
    def __init__(self, host: str, state_dir: Path, name: str, *, factory=AndroidTVRemote) -> None:
        self._host, self._state_dir, self._name, self._factory = host, state_dir, name, factory
        self._remote = None
        self._task: asyncio.Task | None = None
        self._waiters: set[asyncio.Future] = set()
        self._needs_pair = False
        self.available = False
        self.is_on: bool | None = None
        self.current_app: str | None = None
        self.volume: dict | None = None

    async def start(self) -> None:
        await self.stop()  # a repeated start must not orphan the earlier retry task or connection
        self._needs_pair = False
        self._remote = r = _build(self._factory, self._host, self._state_dir, self._name)
        if await r.async_generate_cert_if_missing():
            r.disconnect()
            self._needs_pair = True
            raise TvError(NEED_PAIR_REMOTE)
        r.add_is_on_updated_callback(self._set_is_on)
        r.add_current_app_updated_callback(self._set_app)
        r.add_volume_info_updated_callback(self._set_volume)
        r.add_is_available_updated_callback(self._set_available)
        try:
            await r.async_connect()
        except InvalidAuth:
            r.disconnect()
            self._needs_pair = True
            raise TvError(NEED_PAIR_REMOTE) from None
        except (CannotConnect, ConnectionClosed):
            self._task = asyncio.create_task(self._retry())
            return
        except BaseException:
            r.disconnect()
            raise
        self._connected()

    @property
    def needs_pair(self) -> bool:
        """The stick refused our certificate: `tvmcp pair-remote` is needed."""
        return self._needs_pair

    async def stop(self) -> None:
        task, self._task = self._task, None
        if task:
            task.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await task
        if self._remote:
            self._remote.disconnect()
        self.available = False

    def _connected(self) -> None:
        r = self._remote
        self.available = True
        self.is_on, self.current_app, self.volume = r.is_on, r.current_app, r.volume_info
        r.keep_reconnecting(self._invalid_auth)

    def _invalid_auth(self) -> None:
        self.available = False
        self._needs_pair = True

    async def _retry(self) -> None:
        delay = RETRY_MIN
        while True:
            await asyncio.sleep(delay)
            try:
                await self._remote.async_connect()
            except (CannotConnect, ConnectionClosed):
                delay = min(delay * 2, RETRY_MAX)
                continue
            except InvalidAuth:
                self._needs_pair = True
                return
            except Exception:
                log.exception("unexpected error while connecting to the Remote service")
                delay = min(delay * 2, RETRY_MAX)
                continue
            self._connected()
            return

    def _set_is_on(self, value: bool) -> None:
        self.is_on = value

    def _set_volume(self, value: dict) -> None:
        self.volume = value

    def _set_available(self, value: bool) -> None:
        self.available = value

    def _set_app(self, value: str) -> None:
        self.current_app = value
        for fut in list(self._waiters):
            if not fut.done():
                fut.set_result(value)

    def _need_online(self) -> None:
        if self._needs_pair:
            raise TvError(NEED_PAIR_REMOTE)
        if not self.available:
            raise TvError(STICK_OFFLINE)

    def _send(self, fn, *args) -> None:
        # `available` flips only when the library notices the drop, so a send can still hit a dead link.
        try:
            fn(*args)
        except ConnectionClosed:
            raise TvError(STICK_OFFLINE) from None

    async def press(self, key: str, *, long: bool = False) -> None:
        self._need_online()
        send = self._remote.send_key_command
        if not long:
            self._send(send, key, "SHORT")
            return
        self._send(send, key, "START_LONG")
        try:
            await asyncio.sleep(LONG_PRESS_SECONDS)
        finally:
            # Always release the key, even when cancelled mid-hold.
            with contextlib.suppress(ConnectionClosed):
                send(key, "END_LONG")

    def type_text(self, text: str) -> None:
        self._need_online()
        self._send(self._remote.send_text, text)

    def open_link(self, link: str) -> None:
        self._need_online()
        self._send(self._remote.send_launch_app_command, link)

    async def wait_app_change(self, previous: str | None, timeout: float) -> str | None:
        """The foreground app once it differs from `previous`; None when it doesn't within `timeout`."""
        loop = asyncio.get_running_loop()
        deadline = loop.time() + timeout
        while self.current_app == previous:
            remaining = deadline - loop.time()
            if remaining <= 0:
                return None
            fut = loop.create_future()
            self._waiters.add(fut)
            try:
                await asyncio.wait_for(fut, remaining)
            except asyncio.TimeoutError:
                return None
            finally:
                self._waiters.discard(fut)
        return self.current_app


async def pair_remote(host: str, state_dir: Path, name: str, read_code: Callable[[], str], *,
                      factory=AndroidTVRemote) -> None:
    r = _build(factory, host, state_dir, name)
    try:
        await r.async_generate_cert_if_missing()
        try:
            await r.async_connect()
        except InvalidAuth:
            pass
        else:
            return  # already paired
        await r.async_start_pairing()
        await r.async_finish_pairing(read_code().strip())
    finally:
        r.disconnect()
