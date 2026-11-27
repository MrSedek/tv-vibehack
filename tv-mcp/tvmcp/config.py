"""Environment-driven configuration."""

from __future__ import annotations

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


def _number(env: Mapping[str, str], name: str, default: str, cast):
    raw = env.get(name, default)
    try:
        return cast(raw)
    except ValueError:
        raise TvError(f"{name}: некорректное значение «{raw}»") from None


def load_config(env: Mapping[str, str], *, need_token: bool) -> Config:
    tv_host = (env.get("TV_HOST") or "").strip()
    if not tv_host:
        raise TvError("не задана переменная TV_HOST")
    token = (env.get("MCP_TOKEN") or "").strip() or None
    if need_token and token is None:
        raise TvError("не задана переменная MCP_TOKEN")
    style = env.get("YOUTUBE_LINK_STYLE", YOUTUBE_LINK_STYLE).strip()
    if style not in YOUTUBE_STYLES:
        raise TvError("YOUTUBE_LINK_STYLE должен быть https или scheme")
    packages = frozenset(
        p.strip()
        for p in env.get("FORBIDDEN_PACKAGES", FORBIDDEN_PACKAGES).split(",")
        if p.strip()
    )
    return Config(
        tv_host=tv_host,
        token=token,
        state_dir=Path(env.get("STATE_DIR", "/state")),
        client_name=env.get("CLIENT_NAME", "home-ai (NAS)"),
        forbidden_packages=packages,
        lampa_package=env.get("LAMPA_PACKAGE", LAMPA_PACKAGE),
        youtube_link_style=style,
        app_settle_timeout_s=_number(
            env, "APP_SETTLE_TIMEOUT_S", APP_SETTLE_TIMEOUT_S, float
        ),
        lampa_settle_s=LAMPA_SETTLE_S,
        host=env.get("HOST", "0.0.0.0"),
        port=_number(env, "PORT", "8000", int),
    )
