"""Environment-driven configuration."""

from __future__ import annotations

import math
from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path

from .errors import TvError

# Provisional defaults from the stick spike notes
# (docs/superpowers/notes/2026-11-27-tv-mcp-spike.md); update them here only.
LAMPA_PACKAGE = "top.rootu.lampa"
FORBIDDEN_PACKAGES = (
    "com.android.tv.settings,com.android.vending,"
    "com.google.android.packageinstaller,com.android.packageinstaller"
)
YOUTUBE_LINK_STYLE = "https"
APP_SETTLE_TIMEOUT_S = "1.0"
MAX_APP_SETTLE_TIMEOUT_S = 5.0  # it holds the lock after keys that may change the screen

LAMPA_SETTLE_S = 1.5
YOUTUBE_STYLES = ("https", "scheme")


@dataclass(frozen=True)
class Config:
    tv_host: str
    token: str | None
    state_dir: Path
    client_name: str
    forbidden_packages: frozenset[str]
    lampa_package: str
    youtube_link_style: str
    app_settle_timeout_s: float
    lampa_settle_s: float
    host: str
    port: int


def _get(env: Mapping[str, str], name: str, default: str) -> str:
    """Blank or whitespace-only values count as unset."""
    value = (env.get(name) or "").strip()
    return value or default


def _number(env: Mapping[str, str], name: str, default: str, cast):
    raw = _get(env, name, default)
    try:
        return cast(raw)
    except ValueError:
        raise TvError(f"{name}: некорректное значение «{raw}»") from None


def load_config(env: Mapping[str, str], *, need_token: bool) -> Config:
    tv_host = _get(env, "TV_HOST", "")
    if not tv_host:
        raise TvError("не задана переменная TV_HOST")
    token = _get(env, "MCP_TOKEN", "") or None
    if need_token and token is None:
        raise TvError("не задана переменная MCP_TOKEN")
    style = _get(env, "YOUTUBE_LINK_STYLE", YOUTUBE_LINK_STYLE)
    if style not in YOUTUBE_STYLES:
        raise TvError("YOUTUBE_LINK_STYLE должен быть https или scheme")
    packages = frozenset(
        p.strip()
        for p in _get(env, "FORBIDDEN_PACKAGES", FORBIDDEN_PACKAGES).split(",")
        if p.strip()
    ) or frozenset(FORBIDDEN_PACKAGES.split(","))
    settle = _number(env, "APP_SETTLE_TIMEOUT_S", APP_SETTLE_TIMEOUT_S, float)
    if not math.isfinite(settle) or not 0 <= settle <= MAX_APP_SETTLE_TIMEOUT_S:
        raise TvError(f"APP_SETTLE_TIMEOUT_S должен быть числом от 0 до {MAX_APP_SETTLE_TIMEOUT_S:g}")
    port = _number(env, "PORT", "8000", int)
    if not 1 <= port <= 65535:
        raise TvError("PORT должен быть в диапазоне 1-65535")
    return Config(
        tv_host=tv_host,
        token=token,
        state_dir=Path(_get(env, "STATE_DIR", "/state")),
        client_name=_get(env, "CLIENT_NAME", "home-ai (NAS)"),
        forbidden_packages=packages,
        lampa_package=_get(env, "LAMPA_PACKAGE", LAMPA_PACKAGE),
        youtube_link_style=style,
        app_settle_timeout_s=settle,
        lampa_settle_s=LAMPA_SETTLE_S,
        host=_get(env, "HOST", "0.0.0.0"),
        port=port,
    )
