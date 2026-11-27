import pytest

from tvmcp.errors import (
    CLOSE_ONLY_LAMPA,
    KEYS_NO_EPISODES,
    NOTHING_PLAYING,
    SKIP_TOO_FAR,
    TvError,
)
from tvmcp.playing import MediaAction, describe, pick_source, plan_media, position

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


def test_keys_skip_bounds():
    assert len(plan_media("keys", "skip", 600_000, KEYS_NOW, LAMPA).keys) == 60
    assert len(plan_media("keys", "skip", -600_000, KEYS_NOW, LAMPA).keys) == 60
    for ms in (600_001, -600_001, 10**13):
        with pytest.raises(TvError) as e:
            plan_media("keys", "skip", ms, KEYS_NOW, LAMPA)
        assert str(e.value) == SKIP_TOO_FAR


def test_keys_next_text():
    with pytest.raises(TvError) as e:
        plan_media("keys", "next", None, KEYS_NOW, LAMPA)
    assert str(e.value) == KEYS_NO_EPISODES


@pytest.mark.parametrize("action", ["play", "pause", "next", "prev"])
def test_session_positive(action):
    now = {**LAMPA_NOW, "can": ["pause", "next", "prev"]}
    assert plan_media("session", action, None, now, LAMPA) == MediaAction(
        "ctl", action, None, ()
    )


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


@pytest.mark.parametrize("can", [5, "pause", {"pause": True}, None])
def test_malformed_can_is_a_refusal_not_a_crash(can):
    now = {**LAMPA_NOW, "can": can}
    with pytest.raises(TvError):
        plan_media("session", "pause", None, now, LAMPA)


@pytest.mark.parametrize(
    "now, elapsed, expected",
    [
        ({**LAMPA_NOW, "speed": 1.0}, 2500, 3500),
        ({**LAMPA_NOW, "speed": 1.0}, 10_000, 5000),  # capped at the duration
        ({**LAMPA_NOW, "speed": 2.0}, 1000.6, 3001),
        ({**LAMPA_NOW, "speed": 1.0, "dur": 0}, 10_000, 11_000),  # unknown duration: no cap
        ({**LAMPA_NOW, "speed": -1.0}, 5000, 0),
        ({**LAMPA_NOW, "speed": 1.0}, 0, 1000),
        ({**LAMPA_NOW, "speed": 1.0, "state": "paused"}, 2500, 1000),
        ({**LAMPA_NOW, "speed": 1.0, "state": "buffering"}, 2500, 1000),
        (LAMPA_NOW, 2500, 1000),  # no speed: as sent
        ({**LAMPA_NOW, "speed": "fast"}, 2500, 1000),
        ({**LAMPA_NOW, "speed": True}, 2500, 1000),
        ({**LAMPA_NOW, "speed": float("inf")}, 2500, 1000),
        ({**LAMPA_NOW, "speed": 1.0, "pos": None}, 2500, None),
        ({**KEYS_NOW, "speed": 1.0}, 2500, None),
    ],
)
def test_position_runs_on_while_playing(now, elapsed, expected):
    assert position(now, elapsed) == expected


def test_describe_runs_the_position_on():
    now = {**LAMPA_NOW, "speed": 1.0}
    assert describe(now, 1500)["position_ms"] == 2500
    assert describe(now)["position_ms"] == 1000
    assert now["pos"] == 1000  # the bridge's data stays as it came
