"""Decide how to control what is playing (bridge `now` message)."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Literal

from .errors import CLOSE_ONLY_LAMPA, NOTHING_PLAYING, TvError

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
            raise TvError(f"неизвестное действие «{action}»")
        if need not in (bridge_now.get("can") or ()):
            raise TvError(f"плеер не умеет это действие: {action}")
        return MediaAction("ctl", action, ms, ())
    if action in _PLAY_KEYS:
        return MediaAction("keys", None, None, (_PLAY_KEYS[action],))
    if action == "skip":
        if ms is None or ms == 0:
            raise TvError("для перемотки нужно указать ms")
        key = "MEDIA_FAST_FORWARD" if ms > 0 else "MEDIA_REWIND"
        count = max(1, int(abs(ms) / 10000 + 0.5))
        return MediaAction("keys", None, None, (key,) * count)
    if action == "close":
        raise TvError(CLOSE_ONLY_LAMPA)
    if action in ("seek", "next", "prev"):
        raise TvError("плеер не сообщает позицию: это действие недоступно")
    raise TvError(f"неизвестное действие «{action}»")


def describe(bridge_now: dict | None) -> dict:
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
        "position_ms": bridge_now.get("pos"),
        "duration_ms": bridge_now.get("dur"),
        "can": list(bridge_now.get("can") or []),
    }
    if source == "keys":
        out["note"] = "плеер не сообщает название и позицию"
    return out
