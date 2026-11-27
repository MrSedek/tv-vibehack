"""What the MCP tools do: the stick's Remote service and the bridge behind the safety gate."""

from __future__ import annotations

import asyncio
import contextlib
import re
from typing import Literal
from urllib.parse import quote

from pydantic import BaseModel, Field

from .bridge import BridgeClient
from .config import Config
from .errors import (
    BAD_PACKAGE,
    BAD_SHELF_KEY,
    BRIDGE_OFFLINE,
    EMPTY_QUERY,
    LAMPA_NOT_IN_FRONT,
    LAMPA_PLUGIN_OFFLINE,
    LAMPA_SELECT_ONE_OF,
    NEED_PAIR_REMOTE,
    NOTHING_PLAYING,
    POWER_ON,
    STICK_OFFLINE,
    TV_ALREADY_OFF,
    TV_ALREADY_ON,
    TV_ON_NOTE,
    TV_TURNING_OFF,
    TvError,
    YOUTUBE_ONE_OF,
)
from .guard import refusal_for_app, refusal_for_key, refusal_for_text
from .keys import SETTLE_KEYS, normalize_key
from .playing import describe, pick_source, plan_media
from .remote import RemoteLink
from .youtube import check_link, search_link

LAMPA_START_S = 5.0  # how long Lampa may take to come to the front and for its plugin to check in
_LAMPA_POLL_S = 0.05
_PACKAGE = re.compile(r"[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+")
_VOLUME_KEYS = {"up": "VOLUME_UP", "down": "VOLUME_DOWN", "mute": "VOLUME_MUTE"}


class KeyStep(BaseModel):
    key: str = Field(
        description="Key name: DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT, DPAD_CENTER, ENTER, BACK, HOME, "
        "DEL, MEDIA_PLAY_PAUSE, MEDIA_PLAY, MEDIA_PAUSE, MEDIA_STOP, MEDIA_NEXT, MEDIA_PREVIOUS, "
        "MEDIA_FAST_FORWARD, MEDIA_REWIND"
    )
    times: int = Field(1, ge=1, le=20, description="How many times to press it")
    long: bool = Field(False, description="Hold the key (a long press)")


class Tv:
    def __init__(self, cfg: Config, remote: RemoteLink, bridge: BridgeClient) -> None:
        self._cfg, self._remote, self._bridge = cfg, remote, bridge
        # Everything that presses or opens something goes through this lock, one call at a time.
        self._lock = asyncio.Lock()

    # ---- helpers -------------------------------------------------------------------------------

    def _need_remote(self) -> None:
        if self._remote.needs_pair:
            raise TvError(NEED_PAIR_REMOTE)
        if not self._remote.available:
            raise TvError(STICK_OFFLINE)

    def _need_bridge(self) -> None:
        if not self._bridge.connected:
            raise TvError(BRIDGE_OFFLINE)

    def _refusal(self, key: str) -> str | None:
        return refusal_for_key(key, self._remote.current_app, self._bridge.lampa, self._cfg)

    async def _press(self, key: str, long: bool = False) -> None:
        """Press one key; after Enter let the screen settle so the next check sees what it opened."""
        before = self._remote.current_app
        await self._remote.press(key, long=long)
        if key in SETTLE_KEYS:
            await self._remote.wait_app_change(before, self._cfg.app_settle_timeout_s)
            if self._remote.current_app == self._cfg.lampa_package:
                await asyncio.sleep(self._cfg.lampa_settle_s)  # for the plugin's lampa_state

    def _lampa_front(self) -> bool:
        return self._remote.current_app == self._cfg.lampa_package

    async def _wait_lampa_plugin(self) -> None:
        loop = asyncio.get_running_loop()
        deadline = loop.time() + LAMPA_START_S
        while True:
            self._need_bridge()
            view = self._bridge.lampa
            if view is not None and view.connected:
                return
            if loop.time() >= deadline:
                raise TvError(LAMPA_PLUGIN_OFFLINE)
            await asyncio.sleep(_LAMPA_POLL_S)

    async def _lampa(self, op: str, **fields) -> dict:
        """Bring Lampa to the front if needed, wait for its plugin, then run a command in it."""
        async with self._lock:
            if not self._lampa_front():
                before = self._remote.current_app
                self._remote.open_link(f"tvbridge://open?app={self._cfg.lampa_package}")
                await self._remote.wait_app_change(before, LAMPA_START_S)
            self._need_bridge()
            await self._wait_lampa_plugin()
            return await self._bridge.lampa_op(op, **fields)

    # ---- tools ---------------------------------------------------------------------------------

    async def status(self) -> dict:
        r, b = self._remote, self._bridge
        problems = []
        if b.error:
            problems.append(b.error)
        if r.needs_pair:
            problems.append(NEED_PAIR_REMOTE)
        lampa = b.lampa
        return {
            "tv_on": b.tv_on,
            "stick_screen_on": r.is_on,
            "front_app": r.current_app or None,
            "playing": describe(b.now),
            "lampa": {
                "connected": bool(lampa and lampa.connected),
                "settings": bool(lampa and lampa.settings),
            },
            "volume": r.volume,
            "links": {"remote": bool(r.available), "bridge": bool(b.connected)},
            "problems": problems,
            "note": TV_ON_NOTE,
        }

    async def power(self, on: bool) -> dict:
        async with self._lock:
            if on:
                if self._bridge.tv_on:
                    return {"pressed": None, "message": TV_ALREADY_ON}
                self._need_remote()
                # A lit stick screen means the TV just needs waking through CEC: Home does it.
                key = "HOME" if self._remote.is_on else "POWER"
                await self._remote.press(key)
                with contextlib.suppress(TvError):
                    await self._bridge.tell_tv_on()  # only a hint for the bridge
                return {"pressed": key, "message": POWER_ON}
            if self._remote.is_on is False:
                return {"pressed": None, "message": TV_ALREADY_OFF}  # Power would wake it up
            self._need_remote()
            await self._remote.press("POWER")
            return {"pressed": "POWER", "message": TV_TURNING_OFF}

    async def press(self, steps: list[KeyStep]) -> dict:
        keys = [(normalize_key(s.key), s.times, s.long) for s in steps]  # all names first
        async with self._lock:
            self._need_remote()
            pressed = 0
            for key, times, long in keys:
                for _ in range(times):
                    refusal = self._refusal(key)
                    if refusal:
                        return {"pressed": pressed, "refused": refusal}
                    await self._press(key, long)
                    pressed += 1
            return {"pressed": pressed, "refused": None}

    async def type(self, text: str, clear: int = 0, enter: bool = False) -> dict:
        async with self._lock:
            self._need_remote()
            refusal = refusal_for_text(self._remote.current_app, self._bridge.lampa, self._cfg)
            if refusal:
                return {"typed": False, "refused": refusal}
            for _ in range(clear):
                await self._press("DEL")
            if text:
                self._remote.type_text(text)
            if enter:
                await self._press("ENTER")
            return {"typed": True, "refused": None}

    async def volume(self, action: Literal["up", "down", "mute"], steps: int = 1) -> dict:
        key = _VOLUME_KEYS[action]
        count = 1 if action == "mute" else steps
        async with self._lock:
            self._need_remote()
            for _ in range(count):
                await self._remote.press(key)
            return {"pressed": count, "volume": self._remote.volume}

    async def apps(self) -> list[dict]:
        return await self._bridge.get_apps()

    async def open_app(self, package: str) -> dict:
        pkg = package.strip()
        if not _PACKAGE.fullmatch(pkg):
            raise TvError(BAD_PACKAGE)
        refusal = refusal_for_app(pkg, self._cfg)
        if refusal:
            raise TvError(refusal)
        async with self._lock:
            self._need_remote()
            self._remote.open_link(f"tvbridge://open?app={pkg}")
            return {"opened": pkg}

    async def media(self, action: str, ms: int | None = None) -> dict:
        async with self._lock:
            self._need_bridge()
            now = self._bridge.now
            source = pick_source(now)
            if source is None:
                raise TvError(NOTHING_PLAYING)
            plan = plan_media(source, action, ms, now, self._cfg.lampa_package)
            if plan.kind == "ctl":
                await self._bridge.ctl(plan.action, plan.ms)
                # The reply may race a pushed `now`; the latest pushed state is the truth.
                return {"action": action, "via": "bridge", "playing": describe(self._bridge.now)}
            self._need_remote()
            pressed = 0
            for key in plan.keys:
                refusal = self._refusal(key)
                if refusal:
                    return {"action": action, "via": "keys", "pressed": pressed, "refused": refusal}
                await self._remote.press(key)
                pressed += 1
            return {"action": action, "via": "keys", "pressed": pressed, "refused": None}

    async def continue_list(self) -> list[dict]:
        self._need_bridge()
        return list(self._bridge.shelf)

    async def continue_item(self, key: str) -> dict:
        if not key.strip():
            raise TvError(BAD_SHELF_KEY)
        async with self._lock:
            self._need_remote()
            self._remote.open_link(f"tvbridge://open?k={quote(key, safe='')}")
            item = next((i for i in self._bridge.shelf if i.get("key") == key), None)
            out = {"opened": key}
            if item and item.get("title"):
                out["title"] = item["title"]
            return out

    async def youtube(self, query: str | None = None, url: str | None = None, play: bool = False) -> dict:
        query = query if query and query.strip() else None
        url = url if url and url.strip() else None
        if (query is None) == (url is None):
            raise TvError(YOUTUBE_ONE_OF)
        if query is not None:
            link = search_link(query, play=play, style=self._cfg.youtube_link_style)
        else:
            link = check_link(url.strip())
        async with self._lock:
            self._need_remote()
            self._remote.open_link(link)
            return {"opened": link}

    async def lampa_search(self, query: str) -> dict:
        if not query.strip():
            raise TvError(EMPTY_QUERY)
        return await self._lampa("search", query=query.strip())

    async def lampa_screen(self) -> dict:
        self._need_bridge()
        if not self._lampa_front():
            raise TvError(LAMPA_NOT_IN_FRONT)
        return await self._bridge.lampa_op("screen")

    async def lampa_select(self, text: str | None = None, index: int | None = None) -> dict:
        text = text if text and text.strip() else None
        if (text is None) == (index is None):
            raise TvError(LAMPA_SELECT_ONE_OF)
        if text is not None:
            return await self._lampa("select", text=text.strip())
        return await self._lampa("select", index=index)

    async def lampa_nav(self, direction: Literal["up", "down", "left", "right", "enter", "back"]) -> dict:
        return await self._lampa("nav", dir=direction)
