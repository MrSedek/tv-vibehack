import pytest

from tvmcp.config import load_config
from tvmcp.errors import (
    FORBIDDEN_APP,
    FORBIDDEN_SCREEN,
    LAMPA_OFFLINE_KEYS,
    LAMPA_SETTINGS,
    KEY_NOT_ALLOWED,
    LONG_NOT_ALLOWED,
    UNKNOWN_SCREEN,
)
from tvmcp.guard import (
    LampaView,
    refusal_for_app,
    refusal_for_key,
    refusal_for_text,
)

CFG = load_config({"TV_HOST": "10.0.0.5"}, need_token=False)
LAMPA = CFG.lampa_package
SETTINGS = "com.android.tv.settings"
ONLINE = LampaView(connected=True, settings=False)
IN_SETTINGS = LampaView(connected=True, settings=True)
OFFLINE = LampaView(connected=False, settings=False)

# (front_app, lampa, allowed key, refused key, refusal text)
TABLE = [
    (SETTINGS, None, "HOME", "DPAD_UP", FORBIDDEN_SCREEN),
    (SETTINGS, None, "BACK", "MEDIA_PLAY", FORBIDDEN_SCREEN),
    (None, None, "MEDIA_PLAY", "DPAD_CENTER", UNKNOWN_SCREEN),
    (None, None, "BACK", "ENTER", UNKNOWN_SCREEN),
    ("", None, "MEDIA_STOP", "DPAD_CENTER", UNKNOWN_SCREEN),
    ("  ", None, "HOME", "ENTER", UNKNOWN_SCREEN),
    (LAMPA, LampaView(False, True), "BACK", "DPAD_UP", LAMPA_OFFLINE_KEYS),
    ("org.smarttube", IN_SETTINGS, "DPAD_CENTER", None, None),
    (LAMPA, None, "MEDIA_PAUSE", "DPAD_DOWN", LAMPA_OFFLINE_KEYS),
    (LAMPA, OFFLINE, "HOME", "DEL", LAMPA_OFFLINE_KEYS),
    (LAMPA, IN_SETTINGS, "BACK", "MEDIA_PLAY_PAUSE", LAMPA_SETTINGS),
    (LAMPA, IN_SETTINGS, "HOME", "DPAD_CENTER", LAMPA_SETTINGS),
    ("org.smarttube", None, "DPAD_CENTER", None, None),
    (LAMPA, ONLINE, "DPAD_CENTER", None, None),
]


@pytest.mark.parametrize("front,lampa,ok,bad,text", TABLE)
def test_key_table(front, lampa, ok, bad, text):
    assert refusal_for_key(ok, front, lampa, CFG) is None
    if bad is not None:
        assert refusal_for_key(bad, front, lampa, CFG) == text


def test_other_app_all_pressable():
    from tvmcp.keys import PRESSABLE

    for k in PRESSABLE:
        assert refusal_for_key(k, "org.smarttube", None, CFG) is None


def test_text_in_lampa_settings():
    assert refusal_for_text(LAMPA, IN_SETTINGS, CFG) == LAMPA_SETTINGS


def test_text_in_lampa_without_plugin():
    assert refusal_for_text(LAMPA, None, CFG) == LAMPA_OFFLINE_KEYS


def test_text_forbidden_and_unknown():
    assert refusal_for_text(SETTINGS, None, CFG) == FORBIDDEN_SCREEN
    assert refusal_for_text(None, None, CFG) == UNKNOWN_SCREEN


def test_text_in_smarttube():
    assert refusal_for_text("org.smarttube", None, CFG) is None
    assert refusal_for_text(LAMPA, ONLINE, CFG) is None


def test_refusal_for_app():
    assert refusal_for_app("com.android.vending", CFG) == FORBIDDEN_APP
    assert refusal_for_app("org.smarttube", CFG) is None


def test_text_blank_front_is_unknown():
    assert refusal_for_text("", None, CFG) == UNKNOWN_SCREEN


def test_unpressable_key_refused_in_other_app():
    assert refusal_for_key("POWER", "org.smarttube", None, CFG) == KEY_NOT_ALLOWED


def test_custom_config():
    cfg = load_config(
        {"TV_HOST": "x", "FORBIDDEN_PACKAGES": "com.bad", "LAMPA_PACKAGE": "my.lampa"},
        need_token=False,
    )
    assert refusal_for_key("ENTER", "com.bad", None, cfg) == FORBIDDEN_SCREEN
    assert refusal_for_key("ENTER", SETTINGS, None, cfg) is None
    assert refusal_for_key("ENTER", "my.lampa", None, cfg) == LAMPA_OFFLINE_KEYS
    assert refusal_for_key("ENTER", LAMPA, None, cfg) is None
    assert refusal_for_app("com.bad", cfg) == FORBIDDEN_APP
    assert refusal_for_app("com.android.vending", cfg) is None


def test_long_press_only_for_ok():
    from tvmcp.keys import PRESSABLE

    for k in PRESSABLE:
        want = None if k in ("DPAD_CENTER", "ENTER") else LONG_NOT_ALLOWED
        assert refusal_for_key(k, "org.smarttube", None, CFG, long=True) == want, k
        assert refusal_for_key(k, "org.smarttube", None, CFG) is None
    # The screen's own refusal comes first; a key the screen allows still may not be held.
    assert refusal_for_key("ENTER", SETTINGS, None, CFG, long=True) == FORBIDDEN_SCREEN
    assert refusal_for_key("HOME", SETTINGS, None, CFG, long=True) == LONG_NOT_ALLOWED
    assert refusal_for_key("BACK", None, None, CFG, long=True) == LONG_NOT_ALLOWED
    assert refusal_for_key("MEDIA_PLAY", LAMPA, OFFLINE, CFG, long=True) == LONG_NOT_ALLOWED
    assert refusal_for_key("DPAD_CENTER", LAMPA, ONLINE, CFG, long=True) is None
