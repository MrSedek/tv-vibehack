"""Safety gate: what may be pressed, typed or launched given the front app."""

from __future__ import annotations

from dataclasses import dataclass

from .config import Config
from .errors import (
    FORBIDDEN_APP,
    FORBIDDEN_SCREEN,
    KEY_NOT_ALLOWED,
    LAMPA_OFFLINE_KEYS,
    LAMPA_SETTINGS,
    LONG_NOT_ALLOWED,
    UNKNOWN_SCREEN,
)
from .keys import ALWAYS_ALLOWED, LONG_KEYS, MEDIA_KEYS, PRESSABLE


@dataclass(frozen=True)
class LampaView:
    connected: bool
    settings: bool


def _refusal(
    allowed_forbidden: bool,
    allowed_blind: bool,
    allowed_settings: bool,
    allowed_free: bool,
    front_app: str | None,
    lampa: LampaView | None,
    cfg: Config,
) -> str | None:
    """Apply the rule table; each flag says whether the request fits that row."""
    # None, "" and whitespace all mean "unknown" (androidtvremote2 uses "").
    if front_app is not None and not front_app.strip():
        front_app = None
    if front_app is not None and front_app in cfg.forbidden_packages:
        return None if allowed_forbidden else FORBIDDEN_SCREEN
    if front_app is None:
        return None if allowed_blind else UNKNOWN_SCREEN
    if front_app == cfg.lampa_package:
        if lampa is None or not lampa.connected:
            return None if allowed_blind else LAMPA_OFFLINE_KEYS
        if lampa.settings:
            return None if allowed_settings else LAMPA_SETTINGS
    return None if allowed_free else KEY_NOT_ALLOWED


def refusal_for_key(
    key: str, front_app: str | None, lampa: LampaView | None, cfg: Config, *, long: bool = False
) -> str | None:
    always = key in ALWAYS_ALLOWED
    blind = always or key in MEDIA_KEYS
    refusal = _refusal(always, blind, always, key in PRESSABLE, front_app, lampa, cfg)
    if refusal is None and long and key not in LONG_KEYS:
        return LONG_NOT_ALLOWED  # a key the screen allows may still not be held
    return refusal


def refusal_for_text(
    front_app: str | None, lampa: LampaView | None, cfg: Config
) -> str | None:
    # Typed text is neither an always-allowed key nor a media key.
    return _refusal(False, False, False, True, front_app, lampa, cfg)


def refusal_for_app(package: str, cfg: Config) -> str | None:
    return FORBIDDEN_APP if package in cfg.forbidden_packages else None
