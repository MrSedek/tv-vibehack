import pytest

from tvmcp.errors import CLOSE_ONLY_LAMPA, NOTHING_PLAYING, TvError
from tvmcp.playing import MediaAction, describe, pick_source, plan_media

LAMPA = "top.rootu.lampa"
LAMPA_NOW = {
    "state": "playing", "app": LAMPA, "label": "Lampa", "title": "Film",
    "subtitle": "1080p", "pos": 1000, "dur": 5000,
    "can": ["pause", "seek", "skip", "next"],
}
TUBE_NOW = {
    "state": "paused", "app": "org.smarttube", "label": "SmartTube",
    "title": "Clip", "subtitle": None, "pos": 5, "dur": 10, "can": ["pause"],
}
KEYS_NOW = {"state": "playing", "app": "hdrezka", "label": "HDrezka", "keys": True}
IDLE = {"state": "idle"}


def test_pick_source():
    assert pick_source(LAMPA_NOW) == "session"
    assert pick_source(KEYS_NOW) == "keys"
    assert pick_source(IDLE) is None
    assert pick_source(None) is None


def test_lampa_toggle_and_close():
    assert plan_media("session", "toggle", None, LAMPA_NOW, LAMPA) == MediaAction(
        "ctl", "toggle", None, ()
    )
    assert plan_media("session", "close", None, LAMPA_NOW, LAMPA) == MediaAction(
        "ctl", "close", None, ()
    )


def test_close_outside_lampa():
    with pytest.raises(TvError) as e:
        plan_media("session", "close", None, TUBE_NOW, LAMPA)
    assert str(e.value) == CLOSE_ONLY_LAMPA


@pytest.mark.parametrize("action", ["next", "prev", "seek", "skip"])
def test_session_missing_capability(action):
    with pytest.raises(TvError):
        plan_media("session", action, 1000, TUBE_NOW, LAMPA)


def test_session_seek_passes_ms():
    assert plan_media("session", "seek", 3000, LAMPA_NOW, LAMPA) == MediaAction(
        "ctl", "seek", 3000, ()
    )


@pytest.mark.parametrize(
    "action,key",
    [("play", "MEDIA_PLAY"), ("pause", "MEDIA_PAUSE"), ("toggle", "MEDIA_PLAY_PAUSE")],
)
def test_keys_play(action, key):
    assert plan_media("keys", action, None, KEYS_NOW, LAMPA).keys == (key,)


@pytest.mark.parametrize(
    "ms,key,n",
    [
        (25000, "MEDIA_FAST_FORWARD", 3),
        (-25000, "MEDIA_REWIND", 3),
        (4000, "MEDIA_FAST_FORWARD", 1),
        (14999, "MEDIA_FAST_FORWARD", 1),
        (15000, "MEDIA_FAST_FORWARD", 2),
    ],
)
def test_keys_skip(ms, key, n):
    act = plan_media("keys", "skip", ms, KEYS_NOW, LAMPA)
    assert act == MediaAction("keys", None, None, (key,) * n)


@pytest.mark.parametrize("action", ["seek", "next", "prev", "close"])
def test_keys_unsupported(action):
    with pytest.raises(TvError):
        plan_media("keys", action, 1000, KEYS_NOW, LAMPA)


def test_keys_close_text():
    with pytest.raises(TvError) as e:
        plan_media("keys", "close", None, KEYS_NOW, LAMPA)
    assert str(e.value) == CLOSE_ONLY_LAMPA


def test_idle_is_nothing_playing():
    with pytest.raises(TvError) as e:
        plan_media("session", "toggle", None, IDLE, LAMPA)
    assert str(e.value) == NOTHING_PLAYING


def test_describe():
    assert describe(None) == {"source": None}
    assert describe(IDLE) == {"source": None}
    d = describe(LAMPA_NOW)
    assert d == {
        "source": "session", "app": LAMPA, "label": "Lampa", "title": "Film",
        "subtitle": "1080p", "state": "playing", "position_ms": 1000,
        "duration_ms": 5000, "can": ["pause", "seek", "skip", "next"],
    }
    k = describe(KEYS_NOW)
    assert k["source"] == "keys"
    assert k["note"] == "плеер не сообщает название и позицию"
    assert k["title"] is None and k["can"] == []
