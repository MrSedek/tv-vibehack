"""What the MCP tools do: the stick's Remote service and the bridge behind the safety gate."""

from __future__ import annotations

import asyncio
import contextlib
import logging
import re
import time
from typing import Literal
from urllib.parse import quote

from pydantic import BaseModel, Field

from .bridge import BridgeClient
from .choose import choose
from .config import Config
from .errors import (
    BAD_NOW,
    BAD_PACKAGE,
    BAD_SHELF_KEY,
    BRIDGE_OFFLINE,
    EMPTY_QUERY,
    LAMPA_AMBIGUOUS_SOURCE,
    LAMPA_CARD_NEEDS_TYPE,
    LAMPA_CHOOSE_NOTE,
    LAMPA_NOT_IN_FRONT,
    LAMPA_NO_ONLINE_MOD,
    LAMPA_PLAY_ONE_OF,
    LAMPA_SEASON_DONE,
    LAMPA_SHELF_NOT_PLAYING,
    LAMPA_NO_SOURCES_GENERIC,
    LAMPA_NOT_PLAYING_YET,
    LAMPA_TIMECODE_AGAIN,
    LAMPA_PLUGIN_OFFLINE,
    LAMPA_SELECT_ONE_OF,
    LAMPA_SETTINGS,
    NEED_PAIR_REMOTE,
    NOTHING_PLAYING,
    NO_SHELF_KEY,
    POWER_ON,
    PRESS_TOO_LONG,
    PRESS_TOO_MANY,
    STICK_OFFLINE,
    TEXT_CONTROL_CHARS,
    TV_ALREADY_OFF,
    TV_ALREADY_ON,
    TV_ON_NOTE,
    TV_TURNING_OFF,
    TvError,
    VK_ONE_OF,
    VK_SEARCH_OPENED,
    YOUTUBE_ONE_OF,
    lampa_no_sources,
    lampa_nothing_found,
    lampa_unknown_error,
)
from .guard import LampaView, refusal_for_app, refusal_for_key, refusal_for_text
from .keys import SETTLE_KEYS, normalize_key
from .playing import describe, pick_source, plan_media
from .remote import RemoteLink
from . import vk
from .youtube import check_link, search_link

log = logging.getLogger(__name__)

LAMPA_START_S = 20.0  # how long Lampa may take to come to the front and for its plugin to check in (cold start measured at 12-17 s on the stick, 2026-11-30)
OPEN_SETTLE_S = 3.0  # after opening a link, how long to hold the lock waiting for the new app
VOLUME_SETTLE_S = 0.3  # for the stick's volume push to arrive after the keys
CTL_SETTLE_S = 1.0  # after ctl in Lampa, how long to wait for the `now` that shows the command's effect
LAMPA_WATCH_TIMEOUT_S = 32.0  # the bridge's wait for Lampa's `watch` (Online Mod loads its sources)
LAMPA_PLAYING_WAIT_S = 15.0  # after `watch`, how long Lampa may take to show up in `now`
SHELF_PLAYING_WAIT_S = 30.0  # after a Lampa shelf item is opened, the same
LAMPA_FOUND_TTL_S = 600.0  # how long the types from the last `find` stay good for a card without type
MAX_PRESSES = 60  # key presses in one tv_press call
PRESS_BUDGET_S = 60.0  # a tv_press call stops pressing after this long
BRIDGE_PACKAGE = "com.gathin.tvbridge"  # its trampoline may show up first when a tvbridge:// link opens
_LAMPA_POLL_S = 0.05
_LAMPA_QUIET_OPS = frozenset({"find"})  # change nothing on screen: no settle is left for the next call
_PACKAGE = re.compile(r"[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+")
_CONTROL_CHARS = re.compile(r"[\x00-\x1f\x7f-\x9f]")  # C0, DEL and C1: Enter is the `enter` flag
_VOLUME_KEYS = {"up": "VOLUME_UP", "down": "VOLUME_DOWN", "mute": "VOLUME_MUTE"}
_NO_OVERRIDE = object()
_NOTHING = object()


class KeyStep(BaseModel):
    key: str = Field(
        max_length=32,
        description="Key name: DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT, DPAD_CENTER, ENTER, BACK, HOME, "
        "DEL, MEDIA_PLAY_PAUSE, MEDIA_PLAY, MEDIA_PAUSE, MEDIA_STOP, MEDIA_NEXT, MEDIA_PREVIOUS, "
        "MEDIA_FAST_FORWARD, MEDIA_REWIND",
    )
    times: int = Field(1, ge=1, le=20, description="How many times to press it")
    long: bool = Field(False, description="Hold the key (a long press); only DPAD_CENTER and ENTER")


def _describe(now: dict | None, elapsed_ms: float = 0.0) -> dict | None:
    """describe() that survives malformed bridge data (None then)."""
    try:
        return describe(now, elapsed_ms)
    except Exception:
        log.warning("cannot describe the bridge's now: %r", now, exc_info=True)
        return None


class Tv:
    def __init__(self, cfg: Config, remote: RemoteLink, bridge: BridgeClient) -> None:
        self._cfg, self._remote, self._bridge = cfg, remote, bridge
        # Everything that presses or opens something goes through this lock, one call at a time.
        self._lock = asyncio.Lock()
        self._found_types: dict[int, str] = {}  # card id -> type, from the last `find`
        self._found_at = 0.0
        # Something that may change the screen ended the last call: (front app before it, deadline for
        # the app change, deadline for Lampa's plugin state). The next call waits it out before its own
        # guard checks; a call made later pays nothing.
        self._pending: tuple[str | None, float, float] | None = None
        # Lampa answered with its settings open: the `bridge.lampa` it had then. Until the bridge pushes
        # a newer lampa_state (a new object), the guard treats Lampa's settings as open.
        self._settings_seen_with: object = _NO_OVERRIDE

    # ---- helpers -------------------------------------------------------------------------------

    def _need_remote(self) -> None:
        if self._remote.needs_pair:
            raise TvError(NEED_PAIR_REMOTE)
        if not self._remote.available:
            raise TvError(STICK_OFFLINE)

    def _need_bridge(self) -> None:
        if not self._bridge.connected:
            # A client that stopped for good says why: it needs pairing or the certificate changed.
            raise TvError(self._bridge.error or BRIDGE_OFFLINE)

    def _lampa_view(self) -> LampaView | None:
        view = self._bridge.lampa
        if view is self._settings_seen_with:
            return LampaView(connected=True, settings=True)
        return view

    def _note_lampa_settings(self) -> None:
        # Without a plugin state there is nothing to hold the override to (None would stick to a
        # bridge that is away); the guard treats Lampa as offline then anyway.
        if self._bridge.lampa is not None:
            self._settings_seen_with = self._bridge.lampa

    def _playing(self) -> dict | None:
        """What is playing, with a playing position run on to this moment (see describe())."""
        now, at = self._bridge.now, self._bridge.now_at
        elapsed_ms = (time.monotonic() - at) * 1000 if now is not None and at is not None else 0.0
        return _describe(now, elapsed_ms)

    def _refusal(self, key: str, long: bool = False) -> str | None:
        return refusal_for_key(key, self._remote.current_app, self._lampa_view(), self._cfg, long=long)

    def _text_refusal(self) -> str | None:
        return refusal_for_text(self._remote.current_app, self._lampa_view(), self._cfg)

    async def _settle(self, before: str | None) -> None:
        """Let a key that may change the screen take effect, so the next guard check sees it.

        The front app arrives by push, which needs the event loop: without this wait every key of a
        sequence would be checked against the app in front before the sequence began. If the call is
        cancelled meanwhile, the next call does the waiting.
        """
        try:
            await self._remote.wait_app_change(before, self._cfg.app_settle_timeout_s)
            if self._lampa_front():
                await asyncio.sleep(self._cfg.lampa_settle_s)  # for the plugin's lampa_state
        except asyncio.CancelledError:
            self._defer_settle(before)
            raise

    def _defer_settle(
        self, before: str | None, *, app_until: float | None = None, lampa_until: float | None = None
    ) -> None:
        """This call ends with something that may change the screen: the next call settles it."""
        now = asyncio.get_running_loop().time()
        if app_until is None:
            app_until = now + self._cfg.app_settle_timeout_s
        if lampa_until is None:
            lampa_until = app_until + self._cfg.lampa_settle_s
        self._pending = (before, app_until, lampa_until)

    async def _settle_pending(self) -> None:
        if self._pending is None:
            return
        before, app_until, lampa_until = self._pending
        loop = asyncio.get_running_loop()
        seen = before
        while (remaining := app_until - loop.time()) > 0:
            app = await self._remote.wait_app_change(seen, remaining)
            if app is None or app != BRIDGE_PACKAGE:
                break
            seen = app  # the bridge's trampoline, as in _open(): wait for the app it opens
        if self._lampa_front() and (rest := lampa_until - loop.time()) > 0:
            await asyncio.sleep(rest)
        self._pending = None  # only now: a call cancelled while waiting leaves it to the next one

    @contextlib.asynccontextmanager
    async def _exclusive(self):
        """The lock for calls that press, type or open, after the previous call's last key has settled."""
        async with self._lock:
            await self._settle_pending()
            yield

    async def _open(self, link: str, timeout: float | None = None) -> str | None:
        """Open a link and hold on until the new app is in front, so a queued call is checked against it."""
        loop = asyncio.get_running_loop()
        deadline = loop.time() + (OPEN_SETTLE_S if timeout is None else timeout)
        seen = self._remote.current_app
        self._remote.open_link(link)
        try:
            while (remaining := deadline - loop.time()) > 0:
                app = await self._remote.wait_app_change(seen, remaining)
                if app is None or app != BRIDGE_PACKAGE:
                    break
                seen = app  # the bridge's trampoline: wait for the app it opens
        except asyncio.CancelledError:
            self._defer_settle(seen, app_until=deadline)
            raise
        return self._remote.current_app or None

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

    def _check_lampa_reply(self, reply: dict) -> dict:
        screen = reply.get("screen") if isinstance(reply, dict) else None
        if isinstance(screen, dict):
            if screen.get("settings") is True:
                self._note_lampa_settings()
            elif screen.get("settings") is False:
                self._settings_seen_with = _NO_OVERRIDE  # Lampa says its settings are closed now
        return reply

    async def _lampa(self, op: str, **fields) -> dict:
        """Bring Lampa to the front if needed, wait for its plugin, then run a command in it."""
        async with self._exclusive():
            opening = not self._lampa_front()
            if opening:
                self._need_remote()
            self._need_bridge()  # before opening anything: an offline bridge leaves the TV alone
            if opening:
                await self._open(f"tvbridge://open?app={self._cfg.lampa_package}", LAMPA_START_S)
            await self._wait_lampa_plugin()
            try:
                reply = await self._bridge.lampa_op(op, **fields)
            except TvError as e:
                if str(e) == LAMPA_SETTINGS:
                    self._note_lampa_settings()
                raise
            finally:
                if op not in _LAMPA_QUIET_OPS:
                    # The plugin reports Lampa's settings through a slow watcher: give it time before
                    # the next call's guard check (and catch Lampa closing on Back).
                    now = asyncio.get_running_loop().time()
                    self._defer_settle(self._remote.current_app, lampa_until=now + self._cfg.lampa_settle_s)
            return self._check_lampa_reply(reply)

    # ---- tools ---------------------------------------------------------------------------------

    async def status(self) -> dict:
        r, b = self._remote, self._bridge
        problems = []
        if b.error:
            problems.append(b.error)
        if r.needs_pair:
            problems.append(NEED_PAIR_REMOTE)
        playing = self._playing()
        if playing is None:
            playing = {"source": None}
            problems.append(BAD_NOW)
        lampa = self._lampa_view()
        return {
            "tv_on": b.tv_on,
            "stick_screen_on": r.is_on,
            "front_app": r.current_app or None,
            "playing": playing,
            "lampa": {
                "connected": bool(lampa and lampa.connected),
                "settings": bool(lampa and lampa.settings),
            },
            "volume": r.volume,
            "links": {"remote": bool(r.available), "bridge": bool(b.connected)},
            "problems": problems,
            "note": TV_ON_NOTE,
        }

    async def _press_and_defer(self, key: str) -> None:
        """Press a key that may change the screen as the call's last; the next call settles it."""
        before = self._remote.current_app
        try:
            await self._remote.press(key)
        finally:
            self._defer_settle(before)

    async def power(self, on: bool) -> dict:
        async with self._exclusive():
            if on:
                if self._bridge.tv_on:
                    return {"pressed": None, "message": TV_ALREADY_ON}
                self._need_remote()
                # A lit stick screen means the TV just needs waking through CEC: Home does it.
                key = "HOME" if self._remote.is_on else "POWER"
                await self._press_and_defer(key)
                with contextlib.suppress(TvError):
                    await self._bridge.tell_tv_on()  # only a hint for the bridge
                return {"pressed": key, "message": POWER_ON}
            if self._remote.is_on is False:
                return {"pressed": None, "message": TV_ALREADY_OFF}  # Power would wake it up
            self._need_remote()
            await self._press_and_defer("POWER")
            return {"pressed": "POWER", "message": TV_TURNING_OFF}

    async def press(self, steps: list[KeyStep]) -> dict:
        if sum(s.times for s in steps) > MAX_PRESSES:
            raise TvError(PRESS_TOO_MANY)
        presses = [(normalize_key(s.key), s.long) for s in steps for _ in range(s.times)]  # names first
        async with self._exclusive():
            self._need_remote()
            loop = asyncio.get_running_loop()
            started = loop.time()
            # The front app before pressed keys that may have changed the screen and are not settled
            # yet. However the call ends (refusal, time budget, error, cancellation), the next one
            # settles what is left.
            unsettled = _NOTHING
            try:
                for i, (key, long) in enumerate(presses):
                    if loop.time() - started > PRESS_BUDGET_S:
                        return {"pressed": i, "refused": PRESS_TOO_LONG}
                    refusal = self._refusal(key, long)  # before every key, against the screen as it is now
                    if refusal:
                        return {"pressed": i, "refused": refusal}
                    changes_screen = key == "DEL" or key in SETTLE_KEYS
                    if changes_screen and unsettled is _NOTHING:
                        unsettled = self._remote.current_app
                    await self._remote.press(key, long=long)
                    following = presses[i + 1][0] if i + 1 < len(presses) else None
                    # DEL works as Back in some apps (WebView ones such as Lampa): settle after a run.
                    if not changes_screen or (key == "DEL" and following == "DEL"):
                        continue
                    if following is None:
                        break  # the last key: the next call settles it
                    before, unsettled = unsettled, _NOTHING
                    await self._settle(before)
                return {"pressed": len(presses), "refused": None}
            finally:
                if unsettled is not _NOTHING:
                    self._defer_settle(unsettled)

    async def type(self, text: str, clear: int = 0, enter: bool = False) -> dict:
        if _CONTROL_CHARS.search(text):
            raise TvError(TEXT_CONTROL_CHARS)  # a newline would act as Enter, unchecked
        out = {"cleared": 0, "typed": False, "entered": False, "refused": None}
        async with self._exclusive():
            self._need_remote()
            out["refused"] = self._text_refusal()
            if out["refused"]:
                return out
            unsettled = _NOTHING  # as in press()
            try:
                if clear:
                    unsettled = self._remote.current_app
                    for _ in range(clear):
                        await self._remote.press("DEL")
                        out["cleared"] += 1
                    if not text and not enter:
                        out["typed"] = True
                        return out
                    # DEL works as Back in some apps (WebView ones such as Lampa): look again.
                    before, unsettled = unsettled, _NOTHING
                    await self._settle(before)
                    out["refused"] = self._text_refusal()
                    if out["refused"]:
                        return out
                if text:
                    self._remote.type_text(text)
                out["typed"] = True
                if enter:
                    out["refused"] = self._refusal("ENTER")
                    if out["refused"]:
                        return out
                    unsettled = self._remote.current_app
                    await self._remote.press("ENTER")
                    out["entered"] = True
                return out
            finally:
                if unsettled is not _NOTHING:
                    self._defer_settle(unsettled)

    async def volume(self, action: Literal["up", "down", "mute"], steps: int = 1) -> dict:
        key = _VOLUME_KEYS[action]
        count = 1 if action == "mute" else steps
        async with self._exclusive():
            self._need_remote()
            for _ in range(count):
                await self._remote.press(key)
            await asyncio.sleep(VOLUME_SETTLE_S)
            return {"pressed": count, "volume": self._remote.volume}

    async def apps(self) -> list[dict]:
        self._need_bridge()
        return await self._bridge.get_apps()

    async def open_app(self, package: str) -> dict:
        pkg = package.strip()
        if not _PACKAGE.fullmatch(pkg):
            raise TvError(BAD_PACKAGE)
        refusal = refusal_for_app(pkg, self._cfg)
        if refusal:
            raise TvError(refusal)
        async with self._exclusive():
            self._need_remote()
            front = await self._open(f"tvbridge://open?app={pkg}")
            return {"opened": pkg, "front_app": front}

    async def media(self, action: str, ms: int | None = None) -> dict:
        async with self._exclusive():
            self._need_bridge()
            now = self._bridge.now
            source = pick_source(now)
            if source is None:
                raise TvError(NOTHING_PLAYING)
            plan = plan_media(source, action, ms, now, self._cfg.lampa_package)
            if plan.kind == "ctl":
                reply = await self._bridge.ctl(plan.action, plan.ms)
                if now.get("app") == self._cfg.lampa_package:
                    await self._wait_now_change(reply)
                # The reply may race a pushed `now`; the latest pushed state is the truth.
                return {"action": action, "via": "bridge", "playing": self._playing()}
            self._need_remote()
            pressed = 0
            for key in plan.keys:
                refusal = self._refusal(key)
                if refusal:
                    return {"action": action, "via": "keys", "pressed": pressed, "refused": refusal}
                before = self._remote.current_app
                await self._remote.press(key)
                pressed += 1
                if key in SETTLE_KEYS:  # media plans use media keys only; kept for safety
                    self._defer_settle(before)
            return {"action": action, "via": "keys", "pressed": pressed, "refused": None}

    async def _wait_now_change(self, reply: dict) -> None:
        """Lampa's plugin carries out a command after the bridge has answered it with the state from
        before: wait a little for the next `now` that differs from that answer."""
        loop = asyncio.get_running_loop()
        deadline = loop.time() + CTL_SETTLE_S
        while self._bridge.now == reply and loop.time() < deadline:
            await asyncio.sleep(_LAMPA_POLL_S)

    async def continue_list(self) -> list[dict]:
        self._need_bridge()
        return list(self._bridge.shelf)

    async def continue_item(self, key: str) -> dict:
        if not key.strip():
            raise TvError(NO_SHELF_KEY)
        async with self._exclusive():
            self._need_remote()
            self._need_bridge()  # the shelf comes from the bridge: without it no key can be checked
            item = next((i for i in self._bridge.shelf if isinstance(i, dict) and i.get("key") == key), None)
            if item is None:
                raise TvError(BAD_SHELF_KEY)
            since = self._bridge.now_at
            front = await self._open(f"tvbridge://open?k={quote(key, safe='')}")
            out = {"opened": key, "front_app": front}
            if item.get("title"):
                out["title"] = item["title"]
            if item.get("app") == self._cfg.lampa_package:
                # The bridge's trampoline queues a `watch` for the plugin: wait for the player.
                now = await self._wait_lampa_playing(SHELF_PLAYING_WAIT_S, since)
                if now is None:
                    out["note"] = LAMPA_SHELF_NOT_PLAYING
                else:
                    out["playing"] = now.get("title") or item.get("title")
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
        return await self._open_in_app(self._cfg.youtube_app, link)

    async def vk_video(self, query: str | None = None, url: str | None = None) -> dict:
        query = query if query and query.strip() else None
        url = url if url and url.strip() else None
        if (query is None) == (url is None):
            raise TvError(VK_ONE_OF)
        if query is not None:
            # VK takes no query from outside: open its search screen, the owner dictates the query.
            out = await self._open_trampoline(vk.SEARCH_SCREEN)
            out["note"] = VK_SEARCH_OPENED
            return out
        return await self._open_in_app(self._cfg.vk_app, vk.check_link(url.strip()))

    async def _open_in_app(self, app: str, link: str) -> dict:
        """Open a link in `app` through the bridge's trampoline; without the bridge or an app, as a plain link."""
        # The bridge's trampoline takes http(s) links only; a scheme link (youtube://) goes as it is.
        if app and self._bridge.connected and link.lower().startswith(("http://", "https://")):
            return await self._open_trampoline(
                f"tvbridge://open?app={quote(app, safe='')}&url={quote(link, safe='')}", link
            )
        return await self._open_trampoline(link)

    async def _open_trampoline(self, target: str, shown: str | None = None) -> dict:
        async with self._exclusive():
            self._need_remote()
            front = await self._open(target)
            return {"opened": shown or target, "front_app": front}

    async def lampa_search(self, query: str) -> dict:
        if not query.strip():
            raise TvError(EMPTY_QUERY)
        return await self._lampa("search", query=query.strip())

    async def _wait_lampa_playing(self, wait_s: float, since: float | None) -> dict | None:
        """The bridge's `now` once Lampa is playing, or None when it did not within `wait_s`.

        `since` is `now_at` from before the action: a `now` that arrived earlier is the old session."""
        loop = asyncio.get_running_loop()
        deadline = loop.time() + wait_s
        while True:
            now = self._bridge.now
            fresh = self._bridge.now_at != since
            if (
                fresh
                and isinstance(now, dict)
                and now.get("app") == self._cfg.lampa_package
                and now.get("state") == "playing"  # not paused or buffering: that may be an old session
            ):
                return now
            if loop.time() >= deadline:
                return None
            await asyncio.sleep(_LAMPA_POLL_S)

    @staticmethod
    def _lampa_failure(reply: dict, title: str | None) -> TvError:
        code = reply.get("error")
        data = reply.get("data") if isinstance(reply.get("data"), dict) else {}
        if code == "no_online_mod":
            return TvError(LAMPA_NO_ONLINE_MOD)
        if code == "no_sources":
            known = data.get("title") or title
            return TvError(lampa_no_sources(known) if known else LAMPA_NO_SOURCES_GENERIC)
        if code == "ambiguous_source":
            return TvError(LAMPA_AMBIGUOUS_SOURCE)
        if code == "season_done":
            return TvError(LAMPA_SEASON_DONE)
        return TvError(lampa_unknown_error(code))

    async def lampa_play(
        self,
        query: str | None = None,
        card: int | None = None,
        kind: Literal["movie", "tv"] | None = None,
        year: int | None = None,
    ) -> dict:
        query = query.strip() if query and query.strip() else None
        if (query is None) == (card is None):
            raise TvError(LAMPA_PLAY_ONE_OF)
        title = query  # None on the card path until the plugin or the choice tells it
        if card is None:
            found = await self._lampa("find", query=query)
            if found.get("ok") is False:
                raise self._lampa_failure(found, query)
            data = found.get("data") if isinstance(found.get("data"), dict) else {}
            items = [i for i in data.get("items") or [] if isinstance(i, dict) and i.get("id") is not None]
            if not items:
                raise TvError(lampa_nothing_found(query))
            self._found_types = {i["id"]: i["type"] for i in items if i.get("type") in ("movie", "tv")}
            self._found_at = time.monotonic()
            picked, options = choose(items, query, year, kind)
            if picked is None:
                return {
                    "choose": [
                        {"card": i["id"], "type": i.get("type"), "title": i.get("title"), "year": i.get("year")}
                        for i in options
                    ],
                    "note": LAMPA_CHOOSE_NOTE,
                }
            card, kind, title = picked["id"], picked.get("type"), picked.get("title") or query
        elif kind is None:
            fresh = time.monotonic() - self._found_at < LAMPA_FOUND_TTL_S
            kind = self._found_types.get(card) if fresh else None
            if kind is None:
                raise TvError(LAMPA_CARD_NEEDS_TYPE)
        since = self._bridge.now_at
        reply = await self._lampa("watch", id=card, type=kind, timeout=LAMPA_WATCH_TIMEOUT_S)
        if reply.get("ok") is False:
            raise self._lampa_failure(reply, title)
        data = reply.get("data") if isinstance(reply.get("data"), dict) else {}
        now = await self._wait_lampa_playing(LAMPA_PLAYING_WAIT_S, since)
        out = {
            "playing": data.get("title") or (now.get("title") if now else None) or title,
            "item": data.get("item"),
            "resumed_from": data.get("resume_s"),
        }
        notes = []
        if now is None:
            notes.append(LAMPA_NOT_PLAYING_YET)
        if data.get("timecode") == "again":
            notes.append(LAMPA_TIMECODE_AGAIN)
        if notes:
            out["note"] = " ".join(notes)  # both notes, when both apply
        return out

    async def lampa_open(
        self, section: Literal["history", "bookmarks", "likes", "later", "main", "movies", "series"]
    ) -> dict:
        reply = await self._lampa("open", section=section)
        if reply.get("ok") is False:
            raise self._lampa_failure(reply, section)
        return reply

    async def lampa_screen(self) -> dict:
        self._need_bridge()
        if not self._lampa_front():
            raise TvError(LAMPA_NOT_IN_FRONT)
        return self._check_lampa_reply(await self._bridge.lampa_op("screen"))

    async def lampa_select(self, text: str | None = None, index: int | None = None) -> dict:
        text = text if text and text.strip() else None
        if (text is None) == (index is None):
            raise TvError(LAMPA_SELECT_ONE_OF)
        if text is not None:
            return await self._lampa("select", text=text.strip())
        return await self._lampa("select", index=index)

    async def lampa_nav(self, direction: Literal["up", "down", "left", "right", "enter", "back"]) -> dict:
        return await self._lampa("nav", dir=direction)
