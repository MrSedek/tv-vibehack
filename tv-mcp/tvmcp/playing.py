"""Decide how to control what is playing (bridge `now` message)."""

from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Literal

from .errors import (
    CLOSE_ONLY_LAMPA,
    KEYS_NO_EPISODES,
    KEYS_NO_SEEK,
    NOTHING_PLAYING,
    SKIP_NEED_MS,
    SKIP_TOO_FAR,
    TvError,
    player_cannot,
    unknown_action,
)

Source = Literal["session", "keys"]

# Session capability required by each action.
_CAN = {
    "play": "pause",
    "pause": "pause",
    "toggle": "pause",
    "seek": "seek",
    "skip": "skip",
    "next": "next",
    "prev": "prev",
}
_PLAY_KEYS = {
    "play": "MEDIA_PLAY",
    "pause": "MEDIA_PAUSE",
    "toggle": "MEDIA_PLAY_PAUSE",
}


MAX_KEYS_SKIP_MS = 600_000  # 10 minutes: at most 60 presses


@dataclass(frozen=True)
class MediaAction:
    kind: Literal["ctl", "keys"]
    action: str | None
    ms: int | None
    keys: tuple[str, ...]


def pick_source(bridge_now: dict | None) -> Source | None:
    if not bridge_now or bridge_now.get("state") in (None, "idle"):
        return None
    return "keys" if bridge_now.get("keys") is True else "session"


def plan_media(
    source: Source,
    action: str,
    ms: int | None,
    bridge_now: dict,
    lampa_package: str,
) -> MediaAction:
    if bridge_now.get("state") in (None, "idle"):
        raise TvError(NOTHING_PLAYING)
    if source == "session":
        if action == "close":
            if bridge_now.get("app") != lampa_package:
                raise TvError(CLOSE_ONLY_LAMPA)
            return MediaAction("ctl", "close", None, ())
        need = _CAN.get(action)
        if need is None:
            raise TvError(unknown_action(action))
        can = bridge_now.get("can")
        if not isinstance(can, (list, tuple)):
            can = ()  # malformed: the player can do nothing we know of
        if need not in can:
            raise TvError(player_cannot(action))
        return MediaAction("ctl", action, ms, ())
    if action in _PLAY_KEYS:
        return MediaAction("keys", None, None, (_PLAY_KEYS[action],))
    if action == "skip":
        if ms is None or ms == 0:
            raise TvError(SKIP_NEED_MS)
        if abs(ms) > MAX_KEYS_SKIP_MS:
            raise TvError(SKIP_TOO_FAR)
        key = "MEDIA_FAST_FORWARD" if ms > 0 else "MEDIA_REWIND"
        count = max(1, int(abs(ms) / 10000 + 0.5))
        return MediaAction("keys", None, None, (key,) * count)
    if action == "close":
        raise TvError(CLOSE_ONLY_LAMPA)
    if action == "seek":
        raise TvError(KEYS_NO_SEEK)
    if action in ("next", "prev"):
        raise TvError(KEYS_NO_EPISODES)
    raise TvError(unknown_action(action))


def _number(value) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def position(bridge_now: dict, elapsed_ms: float):
    """Where the player is `elapsed_ms` after the bridge sent `now`.

    The bridge sends `now` again only when the position drifts more than 2 s from where the clock
    would put it, so while playing the position runs on at `speed` from `pos`, up to `dur` when that
    is known, like the bridge's own NowState.positionAt. Otherwise `pos` as sent.
    """
    pos, speed, dur = bridge_now.get("pos"), bridge_now.get("speed"), bridge_now.get("dur")
    if bridge_now.get("state") != "playing" or elapsed_ms <= 0 or not _number(pos) or not _number(speed):
        return pos
    at = pos + speed * elapsed_ms
    if not math.isfinite(at):
        return pos
    if _number(dur) and dur > 0:
        at = min(at, dur)
    return max(0, int(at))


def describe(bridge_now: dict | None, elapsed_ms: float = 0.0) -> dict:
    """What is playing, for the model; `elapsed_ms` is how long ago the bridge sent `now`."""
    source = pick_source(bridge_now)
    if source is None:
        return {"source": None}
    out = {
        "source": source,
        "app": bridge_now.get("app"),
        "label": bridge_now.get("label"),
        "title": bridge_now.get("title"),
        "subtitle": bridge_now.get("subtitle"),
        "state": bridge_now.get("state"),
        "position_ms": position(bridge_now, elapsed_ms),
        "duration_ms": bridge_now.get("dur"),
        "can": list(bridge_now.get("can") or []),
    }
    if source == "keys":
        out["note"] = "плеер не сообщает название и позицию"
    return out
