import pytest

from tvmcp.config import load_config
from tvmcp.errors import (
    FORBIDDEN_APP,
    FORBIDDEN_SCREEN,
    LAMPA_OFFLINE_KEYS,
    LAMPA_SETTINGS,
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
