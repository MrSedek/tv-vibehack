import asyncio
import dataclasses
import json
import time

import pytest
from androidtvremote2 import CannotConnect
from mcp.server.mcpserver.exceptions import ToolError, UnexpectedToolError

from tests.fakes import FakeAndroidTVRemote, FakeBridge, FakeRemote
from tvmcp import tv as tv_mod
from tvmcp.bridge import BridgeClient
from tvmcp.config import load_config
from tvmcp.errors import (
    BAD_NOW,
    BAD_PACKAGE,
    BAD_SHELF_KEY,
    BRIDGE_CERT_CHANGED,
    BRIDGE_OFFLINE,
    FORBIDDEN_APP,
    FORBIDDEN_SCREEN,
    LAMPA_NOT_IN_FRONT,
    LAMPA_OFFLINE_KEYS,
    LAMPA_PLUGIN_OFFLINE,
    LAMPA_SELECT_ONE_OF,
    LAMPA_SETTINGS,
    LONG_NOT_ALLOWED,
    NEED_PAIR_BRIDGE,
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
    UNKNOWN_SCREEN,
    VK_ONE_OF,
    VK_SEARCH_OPENED,
    VK_ONLY_LINKS,
    YOUTUBE_ONE_OF,
)
from tvmcp.errors import (
    LAMPA_AMBIGUOUS_SOURCE,
    LAMPA_CARD_NEEDS_TYPE,
    LAMPA_CHOOSE_NOTE,
    LAMPA_NO_ONLINE_MOD,
    LAMPA_PLAY_ONE_OF,
    LAMPA_SEASON_DONE,
    LAMPA_SHELF_NOT_PLAYING,
    LAMPA_TIMECODE_AGAIN,
    lampa_no_sources,
    lampa_nothing_found,
    lampa_unknown_error,
)
from tvmcp.errors import LAMPA_NO_SOURCES_GENERIC, LAMPA_NOT_PLAYING_YET, TvError
from tvmcp.guard import LampaView
from tvmcp.remote import RemoteLink
from tvmcp.tools import build_server
from tvmcp.tv import Tv

pytestmark = pytest.mark.anyio

LAMPA = "top.rootu.lampa"
SETTINGS = "com.android.tv.settings"
LAUNCHER = "com.example.launcher"

TOOL_NAMES = {
    "tv_status", "tv_power", "tv_press", "tv_type", "tv_volume", "tv_apps", "tv_open_app",
    "tv_media", "tv_continue_list", "tv_continue", "youtube", "lampa_search", "lampa_screen",
    "lampa_select", "lampa_nav", "lampa_play", "lampa_open", "vk_video",
}

LAMPA_NOW = {
    "state": "playing", "app": LAMPA, "label": "Lampa", "title": "Ганнибал",
    "subtitle": "S1 / Серия 2", "pos": 61000, "dur": 2580000, "can": ["pause", "seek", "skip", "next"],
}
HDREZKA_NOW = {"state": "playing", "app": "com.hdrezka", "label": "HDrezka", "keys": True}


def make_cfg(tmp_path, **over):
    cfg = load_config({"TV_HOST": "10.0.0.5", "STATE_DIR": str(tmp_path)}, need_token=False)
    over.setdefault("app_settle_timeout_s", 0.05)
    over.setdefault("lampa_settle_s", 0.05)
    return dataclasses.replace(cfg, **over)


@pytest.fixture(autouse=True)
def short_waits(monkeypatch):
    monkeypatch.setattr(tv_mod, "OPEN_SETTLE_S", 0.05)
    monkeypatch.setattr(tv_mod, "VOLUME_SETTLE_S", 0.0)
    monkeypatch.setattr(tv_mod, "CTL_SETTLE_S", 0.05)


@pytest.fixture
def rig(tmp_path):
    remote, bridge = FakeRemote(), FakeBridge()
    tv = Tv(make_cfg(tmp_path), remote, bridge)
    return remote, bridge, build_server(tv)


async def call(server, name, **args):
    result = await server.call_tool(name, args)
    assert not result.is_error, result
    return result.structured_content


async def test_tool_names(rig):
    _, _, server = rig
    tools = await server.list_tools()
    assert {t.name for t in tools} == TOOL_NAMES
    assert all(t.description for t in tools)
    desc = {t.name: t.description for t in tools}
    assert "first" in desc["tv_status"].lower() and "tv_on" in desc["tv_status"]
    assert "lampa_" in desc["tv_press"] and "youtube" in desc["tv_press"]
    assert "selected" in desc["tv_type"] or "focus" in desc["tv_type"]
    assert "stick" in desc["tv_volume"].lower()


async def test_annotations(rig):
    _, _, server = rig
    read_only = {"tv_status", "tv_apps", "tv_continue_list", "lampa_screen"}
    for t in await server.list_tools():
        assert t.annotations is not None, t.name
        assert t.annotations.read_only_hint is (t.name in read_only), t.name
        if t.name not in read_only:
            assert t.annotations.destructive_hint is False, t.name


async def test_status_shows_lampa(rig):
    remote, bridge, server = rig
    remote.current_app = LAMPA
    remote.volume = {"level": 5, "max": 15, "muted": False}
    bridge.now = dict(LAMPA_NOW)
    bridge.tv_on = True
    bridge.lampa = LampaView(connected=True, settings=False)
    st = await call(server, "tv_status")
    assert st["front_app"] == LAMPA
    assert st["playing"]["title"] == "Ганнибал"
    assert st["playing"]["subtitle"] == "S1 / Серия 2"
    assert st["playing"]["source"] == "session"
    assert st["lampa"] == {"connected": True, "settings": False}
    assert st["tv_on"] is True and st["volume"]["level"] == 5
    assert st["links"] == {"remote": True, "bridge": True}
    assert st["problems"] == []
    assert st["note"] == TV_ON_NOTE


async def test_status_lists_problems(rig):
    remote, bridge, server = rig
    remote.available, remote.needs_pair = False, True
    bridge.connected, bridge.error = False, NEED_PAIR_BRIDGE
    st = await call(server, "tv_status")
    assert st["links"] == {"remote": False, "bridge": False}
    assert NEED_PAIR_BRIDGE in st["problems"] and NEED_PAIR_REMOTE in st["problems"]
    assert st["lampa"] == {"connected": False, "settings": False}
    assert st["playing"] == {"source": None}


async def test_power_on_when_already_on_presses_nothing(rig):
    remote, bridge, server = rig
    bridge.tv_on = True
    r = await call(server, "tv_power", on=True)
    assert r["pressed"] is None and r["message"] == TV_ALREADY_ON
    assert remote.sent == [] and bridge.calls == []


async def test_power_on_presses_home_or_power_and_tells_bridge(rig):
    remote, bridge, server = rig
    bridge.tv_on = False
    remote.is_on = True  # the stick's screen is on: Home wakes the TV through CEC
    r = await call(server, "tv_power", on=True)
    assert r == {"pressed": "HOME", "message": POWER_ON}
    assert remote.keys() == ["HOME"] and ("tv_on",) in bridge.calls
    bridge.tv_on, remote.is_on = False, False
    r = await call(server, "tv_power", on=True)
    assert r["pressed"] == "POWER" and remote.keys() == ["HOME", "POWER"]
    # The TV turns on even when the bridge is away: its tv flag is only a hint.
    bridge.connected, bridge.tv_on, remote.is_on = False, None, False
    r = await call(server, "tv_power", on=True)
    assert r["message"] == POWER_ON


async def test_power_off_and_offline(rig):
    remote, bridge, server = rig
    remote.is_on = True
    r = await call(server, "tv_power", on=False)
    assert r["pressed"] == "POWER" and remote.keys() == ["POWER"]
    remote.is_on = False  # already asleep: Power would wake it up
    r = await call(server, "tv_power", on=False)
    assert r["pressed"] is None and r["message"] == TV_ALREADY_OFF
    assert remote.keys() == ["POWER"]
    remote.available = False
    remote.is_on = None
    with pytest.raises(ToolError, match=STICK_OFFLINE):
        await server.call_tool("tv_power", {"on": True})
    remote.needs_pair = True
    with pytest.raises(ToolError, match=NEED_PAIR_REMOTE):
        await server.call_tool("tv_power", {"on": False})


async def test_press_keys_times_long_and_names(rig):
    remote, _, server = rig
    r = await call(server, "tv_press", steps=[
        {"key": "dpad_down", "times": 3}, {"key": "KEYCODE_DPAD_CENTER", "long": True}, {"key": " home "},
    ])
    assert r == {"pressed": 5, "refused": None}
    assert remote.sent == [("key", "DPAD_DOWN", False)] * 3 + [("key", "DPAD_CENTER", True), ("key", "HOME", False)]


async def test_press_unknown_key_presses_nothing(rig):
    remote, _, server = rig
    with pytest.raises(ToolError, match="неизвестная клавиша"):
        await server.call_tool("tv_press", {"steps": [{"key": "DPAD_UP"}, {"key": "POWER"}]})
    assert remote.sent == []
    with pytest.raises(ToolError):
        await server.call_tool("tv_press", {"steps": [{"key": "DPAD_UP", "times": 21}]})
    assert remote.sent == []


async def test_press_refused_in_system_settings(rig):
    remote, _, server = rig
    remote.current_app = SETTINGS
    r = await call(server, "tv_press", steps=[{"key": "DPAD_DOWN"}])
    assert r == {"pressed": 0, "refused": FORBIDDEN_SCREEN} and remote.sent == []
    r = await call(server, "tv_press", steps=[{"key": "MEDIA_PLAY_PAUSE"}])
    assert r["refused"] == FORBIDDEN_SCREEN
    r = await call(server, "tv_press", steps=[{"key": "BACK"}, {"key": "HOME"}])
    assert r == {"pressed": 2, "refused": None}


async def test_press_stops_when_settings_open_after_enter(rig):
    remote, _, server = rig

    def on_press(key):
        if key == "ENTER":  # the selected tile opens the system settings, a moment later
            asyncio.get_running_loop().call_later(0.01, setattr, remote, "current_app", SETTINGS)

    remote.on_press = on_press
    r = await call(server, "tv_press", steps=[{"key": "ENTER"}, {"key": "DPAD_DOWN", "times": 2}])
    assert r == {"pressed": 1, "refused": FORBIDDEN_SCREEN}
    assert remote.keys() == ["ENTER"]


async def test_lampa_settings_and_offline_rules(rig):
    remote, bridge, server = rig
    remote.current_app = LAMPA
    bridge.lampa = LampaView(connected=True, settings=True)
    r = await call(server, "tv_press", steps=[{"key": "DPAD_DOWN"}])
    assert r == {"pressed": 0, "refused": LAMPA_SETTINGS}
    r = await call(server, "tv_press", steps=[{"key": "MEDIA_PAUSE"}])
    assert r["refused"] == LAMPA_SETTINGS
    assert (await call(server, "tv_press", steps=[{"key": "BACK"}]))["pressed"] == 1

    for view in (LampaView(connected=False, settings=False), None):
        bridge.lampa = view
        r = await call(server, "tv_press", steps=[{"key": "DPAD_LEFT"}])
        assert r == {"pressed": 0, "refused": LAMPA_OFFLINE_KEYS}
        r = await call(server, "tv_press", steps=[{"key": "MEDIA_PLAY_PAUSE"}, {"key": "HOME"}])
        assert r == {"pressed": 2, "refused": None}
        r = await call(server, "tv_type", text="abc")
        assert r["typed"] is False and r["refused"] == LAMPA_OFFLINE_KEYS


async def test_lampa_settle_after_enter(tmp_path):
    """After Enter in Lampa the server waits for the plugin's state, past the app-change wait."""
    remote, bridge = FakeRemote(current_app=LAMPA), FakeBridge()
    bridge.lampa = LampaView(connected=True, settings=False)
    server = build_server(Tv(make_cfg(tmp_path, app_settle_timeout_s=0.02, lampa_settle_s=0.3), remote, bridge))

    def on_press(key):
        if key == "ENTER":  # Lampa's settings open; the plugin reports it after the app-change wait
            asyncio.get_running_loop().call_later(
                0.1, setattr, bridge, "lampa", LampaView(connected=True, settings=True)
            )

    remote.on_press = on_press
    r = await call(server, "tv_press", steps=[{"key": "ENTER"}, {"key": "DPAD_DOWN"}])
    assert r == {"pressed": 1, "refused": LAMPA_SETTINGS}


async def test_unknown_front_app(rig):
    remote, _, server = rig
    for app in (None, "", "  "):
        remote.current_app = app
        r = await call(server, "tv_press", steps=[{"key": "DPAD_UP"}])
        assert r == {"pressed": 0, "refused": UNKNOWN_SCREEN}
        r = await call(server, "tv_press", steps=[{"key": "MEDIA_PAUSE"}, {"key": "BACK"}, {"key": "HOME"}])
        assert r == {"pressed": 3, "refused": None}
        r = await call(server, "tv_type", text="x")
        assert r["refused"] == UNKNOWN_SCREEN


async def test_type_clears_types_and_enters(rig):
    remote, _, server = rig
    r = await call(server, "tv_type", text="Интерстеллар", clear=3, enter=True)
    assert r == {"cleared": 3, "typed": True, "entered": True, "refused": None}
    assert remote.sent == [("key", "DEL", False)] * 3 + [("text", "Интерстеллар"), ("key", "ENTER", False)]
    remote.sent.clear()
    await call(server, "tv_type", text="abc")
    assert remote.sent == [("text", "abc")]
    remote.sent.clear()
    remote.current_app = SETTINGS
    r = await call(server, "tv_type", text="1234", enter=True)
    assert r == {"cleared": 0, "typed": False, "entered": False, "refused": FORBIDDEN_SCREEN}
    assert remote.sent == []


async def test_volume(rig):
    remote, _, server = rig
    await call(server, "tv_volume", action="up", steps=3)
    await call(server, "tv_volume", action="mute", steps=4)
    await call(server, "tv_volume", action="down")
    assert remote.keys() == ["VOLUME_UP"] * 3 + ["VOLUME_MUTE", "VOLUME_DOWN"]


async def test_apps_and_continue(rig):
    remote, bridge, server = rig
    assert (await call(server, "tv_apps"))["apps"] == bridge.apps
    bridge.shelf = [{"key": "tmdb:tv:1399", "title": "Игра престолов"}]
    assert (await call(server, "tv_continue_list"))["items"] == bridge.shelf
    r = await call(server, "tv_continue", key="tmdb:tv:1399")
    assert remote.sent == [("link", "tvbridge://open?k=tmdb%3Atv%3A1399")]
    assert r["title"] == "Игра престолов"
    with pytest.raises(ToolError):
        await server.call_tool("tv_continue", {"key": "  "})


async def test_open_app_refuses_play_store(rig):
    remote, _, server = rig
    with pytest.raises(ToolError, match=FORBIDDEN_APP):
        await server.call_tool("tv_open_app", {"package": "com.android.vending"})
    with pytest.raises(ToolError, match=FORBIDDEN_APP):
        await server.call_tool("tv_open_app", {"package": " com.android.tv.settings "})
    for bad in ("", "   ", "com.example&k=1", "tvbridge://open"):
        with pytest.raises(ToolError, match=BAD_PACKAGE):
            await server.call_tool("tv_open_app", {"package": bad})
    assert remote.sent == []
    await call(server, "tv_open_app", package="com.example.app")
    assert remote.sent == [("link", "tvbridge://open?app=com.example.app")]


async def test_media_routes(rig):
    remote, bridge, server = rig
    bridge.now = dict(LAMPA_NOW)
    r = await call(server, "tv_media", action="pause")
    assert bridge.calls[-1] == ("ctl", "pause", None) and r["playing"]["title"] == "Ганнибал"
    await call(server, "tv_media", action="close")
    assert bridge.calls[-1] == ("ctl", "close", None)
    await call(server, "tv_media", action="seek", ms=90000)
    assert bridge.calls[-1] == ("ctl", "seek", 90000)
    assert remote.sent == []

    bridge.now = dict(HDREZKA_NOW)
    calls = len(bridge.calls)
    await call(server, "tv_media", action="skip", ms=10000)
    assert remote.keys() == ["MEDIA_FAST_FORWARD"] and len(bridge.calls) == calls

    bridge.now = {"state": "idle"}
    with pytest.raises(ToolError, match=NOTHING_PLAYING):
        await server.call_tool("tv_media", {"action": "pause"})
    bridge.now = None
    with pytest.raises(ToolError, match=NOTHING_PLAYING):
        await server.call_tool("tv_media", {"action": "toggle"})


async def test_youtube_query_play(rig, tmp_path):
    remote = FakeRemote()
    server = build_server(Tv(make_cfg(tmp_path, youtube_app=""), remote, FakeBridge()))
    await call(server, "youtube", query="lofi girl", play=True)
    assert remote.sent == [("link", "https://www.youtube.com/results?search_query=lofi+girl&method=play")]
    remote.sent.clear()
    await call(server, "youtube", url="https://youtu.be/dQw4w9WgXcQ")
    assert remote.sent == [("link", "https://youtu.be/dQw4w9WgXcQ")]
    for args in ({}, {"query": "a", "url": "https://youtu.be/x"}, {"query": "  "}):
        with pytest.raises(ToolError, match=YOUTUBE_ONE_OF):
            await server.call_tool("youtube", args)
    with pytest.raises(ToolError, match="только ссылки YouTube"):
        await server.call_tool("youtube", {"url": "https://evil.example/watch"})
    remote.sent.clear()
    scheme = build_server(
        Tv(make_cfg(tmp_path, youtube_app="", youtube_link_style="scheme"), remote, FakeBridge())
    )
    await call(scheme, "youtube", query="lofi", play=True)
    assert remote.sent == [("link", "youtube://search?query=lofi")]


async def test_lampa_search_opens_lampa_first(rig):
    remote, bridge, server = rig

    def on_link(link):
        if link == f"tvbridge://open?app={LAMPA}":
            loop = asyncio.get_running_loop()
            loop.call_later(0.02, setattr, remote, "current_app", LAMPA)
            loop.call_later(0.05, setattr, bridge, "lampa", LampaView(connected=True, settings=False))

    remote.on_link = on_link
    bridge.lampa_replies.append({"ok": True, "screen": {"activity": "search", "items": []}})
    r = await call(server, "lampa_search", query="Интерстеллар")
    assert remote.sent == [("link", f"tvbridge://open?app={LAMPA}")]
    assert bridge.calls == [("lampa", "search", {"query": "Интерстеллар"})]
    assert r["screen"]["activity"] == "search"

    # Lampa already in front: nothing is opened.
    await call(server, "lampa_nav", direction="down")
    await call(server, "lampa_select", index=2)
    await call(server, "lampa_select", text="Смотреть")
    assert remote.sent == [("link", f"tvbridge://open?app={LAMPA}")]
    assert bridge.calls[1:] == [
        ("lampa", "nav", {"dir": "down"}), ("lampa", "select", {"index": 2}),
        ("lampa", "select", {"text": "Смотреть"}),
    ]
    for args in ({}, {"text": "a", "index": 1}, {"text": "  "}):
        with pytest.raises(ToolError, match=LAMPA_SELECT_ONE_OF):
            await server.call_tool("lampa_select", args)


async def test_lampa_plugin_offline(rig, monkeypatch):
    monkeypatch.setattr(tv_mod, "LAMPA_START_S", 0.1)
    remote, bridge, server = rig
    remote.current_app = LAMPA
    bridge.lampa = LampaView(connected=False, settings=False)
    with pytest.raises(ToolError, match=LAMPA_PLUGIN_OFFLINE):
        await server.call_tool("lampa_nav", {"direction": "up"})
    assert bridge.calls == []
    bridge.connected = False
    with pytest.raises(ToolError, match=BRIDGE_OFFLINE):
        await server.call_tool("lampa_search", {"query": "x"})


async def test_lampa_screen_when_lampa_not_in_front(rig):
    remote, bridge, server = rig
    with pytest.raises(ToolError, match=LAMPA_NOT_IN_FRONT):
        await server.call_tool("lampa_screen", {})
    assert bridge.calls == [] and remote.sent == []
    remote.current_app = LAMPA
    bridge.lampa_replies.append({"ok": True, "screen": {"title": "Главная", "items": [{"i": 0, "text": "Фильмы"}]}})
    r = await call(server, "lampa_screen")
    assert r["screen"]["title"] == "Главная"
    assert bridge.calls == [("lampa", "screen", {})]


async def test_everything_offline_fails_fast(tmp_path, monkeypatch):
    """The stick is off the network: the real links are down, and every tool answers at once."""

    def factory(*a, **kw):
        fake = FakeAndroidTVRemote(*a, **kw)
        fake.connect_results.extend(CannotConnect() for _ in range(100))
        return fake

    state = tmp_path / "state"
    state.mkdir()
    (state / "bridge.json").write_text(json.dumps({"id": "c1", "token": "t", "fingerprint": "ab"}))
    remote = RemoteLink("127.0.0.1", state, "tvmcp test", factory=factory)
    bridge = BridgeClient("127.0.0.1", state, "tvmcp test", port=9, backoff=(0.05, 0.1))
    await remote.start()
    runner = asyncio.create_task(bridge.run())
    server = build_server(Tv(make_cfg(state), remote, bridge))
    try:
        await asyncio.sleep(0.05)

        async def timed(name, args):
            start = time.monotonic()
            try:
                return await server.call_tool(name, args)
            finally:
                assert time.monotonic() - start < 2, name

        st = (await timed("tv_status", {})).structured_content
        assert st["links"] == {"remote": False, "bridge": False}
        assert st["note"] == TV_ON_NOTE
        expect = {
            ("tv_power", '{"on": true}'): STICK_OFFLINE,
            ("tv_apps", "{}"): BRIDGE_OFFLINE,
            ("lampa_search", '{"query": "x"}'): STICK_OFFLINE,
            ("tv_press", '{"steps": [{"key": "DPAD_UP"}]}'): STICK_OFFLINE,
            ("tv_type", '{"text": "x"}'): STICK_OFFLINE,
            ("tv_volume", '{"action": "up"}'): STICK_OFFLINE,
            ("tv_open_app", '{"package": "com.example.app"}'): STICK_OFFLINE,
            ("tv_media", '{"action": "pause"}'): BRIDGE_OFFLINE,
            ("tv_continue_list", "{}"): BRIDGE_OFFLINE,
            ("tv_continue", '{"key": "k1"}'): STICK_OFFLINE,
            ("youtube", '{"query": "x"}'): STICK_OFFLINE,
            ("lampa_screen", "{}"): BRIDGE_OFFLINE,
            ("lampa_select", '{"index": 0}'): STICK_OFFLINE,
            ("lampa_nav", '{"direction": "up"}'): STICK_OFFLINE,
            ("lampa_play", '{"query": "x"}'): STICK_OFFLINE,
            ("lampa_open", '{"section": "main"}'): STICK_OFFLINE,
            ("vk_video", '{"query": "x"}'): STICK_OFFLINE,
        }
        assert {name for name, _ in expect} | {"tv_status"} == TOOL_NAMES
        for (name, args), text in expect.items():
            with pytest.raises(ToolError, match=text):
                await timed(name, json.loads(args))
    finally:
        runner.cancel()
        await asyncio.gather(runner, return_exceptions=True)
        await remote.stop()


async def test_press_sequences_do_not_interleave(rig):
    remote, _, server = rig
    remote.press_delay = 0.01
    ups = server.call_tool("tv_press", {"steps": [{"key": "DPAD_UP", "times": 3}]})
    downs = server.call_tool("tv_press", {"steps": [{"key": "DPAD_DOWN", "times": 3}]})
    typing = server.call_tool("tv_type", {"text": "abc", "clear": 2})
    await asyncio.gather(ups, downs, typing)
    keys = [s[1] if s[0] == "key" else s[0] for s in remote.sent]
    runs = []
    for k in keys:
        if not runs or runs[-1][0] != k:
            runs.append([k, 0])
        runs[-1][1] += 1
    assert sorted(map(tuple, runs)) == [("DEL", 2), ("DPAD_DOWN", 3), ("DPAD_UP", 3), ("text", 1)]
    # DEL, DEL, text must stay together too
    i = keys.index("DEL")
    assert keys[i : i + 3] == ["DEL", "DEL", "text"]


# ---- fix round 1 -------------------------------------------------------------------------------


@pytest.mark.parametrize("key", ["BACK", "HOME"])
async def test_press_rechecks_after_back_or_home(rig, key):
    """BACK can bring Settings back (HOME the store, after Install → Open): the next key sees it."""
    remote, _, server = rig

    def on_press(k):
        if k == key:  # the push with the new front app lands a moment after the key
            asyncio.get_running_loop().call_later(0.01, setattr, remote, "current_app", SETTINGS)

    remote.on_press = on_press
    r = await call(server, "tv_press", steps=[{"key": key}, {"key": "DPAD_DOWN"}, {"key": "ENTER"}])
    assert r == {"pressed": 1, "refused": FORBIDDEN_SCREEN}
    assert remote.keys() == [key]


async def test_last_key_settles_in_the_next_call(tmp_path):
    """A call ending in a settle key returns at once; the next call waits out the rest, a later one nothing."""
    remote = FakeRemote()
    server = build_server(Tv(make_cfg(tmp_path, app_settle_timeout_s=0.3), remote, FakeBridge()))

    async def timed(steps):
        start = time.monotonic()
        await call(server, "tv_press", steps=steps)
        return time.monotonic() - start

    assert await timed([{"key": "DPAD_DOWN"}, {"key": "ENTER"}]) < 0.15
    assert await timed([{"key": "BACK"}]) >= 0.2  # waits for ENTER's settle before checking BACK
    await asyncio.sleep(0.35)
    assert await timed([{"key": "DPAD_UP"}]) < 0.1  # BACK's settle has long passed


async def test_press_cap(rig):
    remote, _, server = rig
    with pytest.raises(ToolError, match=PRESS_TOO_MANY):
        await server.call_tool("tv_press", {"steps": [{"key": "DPAD_UP", "times": 20}] * 3 + [{"key": "BACK"}]})
    assert remote.sent == []
    r = await call(server, "tv_press", steps=[{"key": "DPAD_UP", "times": 20}] * 3)
    assert r == {"pressed": 60, "refused": None}


async def test_type_rechecks_after_del_and_before_enter(rig):
    remote, _, server = rig

    def on_press(key):
        if key == "DEL":  # DEL works as Back in WebView apps and leaves to Settings
            asyncio.get_running_loop().call_later(0.01, setattr, remote, "current_app", SETTINGS)

    remote.on_press = on_press
    r = await call(server, "tv_type", text="1234", clear=2, enter=True)
    assert r == {"cleared": 2, "typed": False, "entered": False, "refused": FORBIDDEN_SCREEN}
    assert remote.sent == [("key", "DEL", False)] * 2

    remote.on_press, remote.current_app = None, LAUNCHER
    remote.sent.clear()
    remote.on_text = lambda text: setattr(remote, "current_app", SETTINGS)
    r = await call(server, "tv_type", text="1234", enter=True)
    assert r == {"cleared": 0, "typed": True, "entered": False, "refused": FORBIDDEN_SCREEN}
    assert remote.sent == [("text", "1234")]


async def test_press_sequences_with_settle_keys_do_not_interleave(rig):
    """The lock holds across the settle wait after ENTER, not only across the presses."""
    remote, _, server = rig
    ups = server.call_tool("tv_press", {"steps": [{"key": "DPAD_UP"}, {"key": "ENTER"}, {"key": "DPAD_UP"}]})
    downs = server.call_tool("tv_press", {"steps": [{"key": "DPAD_DOWN"}, {"key": "ENTER"}, {"key": "DPAD_DOWN"}]})
    await asyncio.gather(ups, downs)
    assert remote.keys() in (
        ["DPAD_UP", "ENTER", "DPAD_UP", "DPAD_DOWN", "ENTER", "DPAD_DOWN"],
        ["DPAD_DOWN", "ENTER", "DPAD_DOWN", "DPAD_UP", "ENTER", "DPAD_UP"],
    )


@pytest.mark.parametrize(
    "tool, args",
    [
        ("tv_open_app", {"package": "com.example.app"}),
        ("tv_continue", {"key": "tmdb:tv:1399"}),
        ("youtube", {"query": "lofi"}),
    ],
)
async def test_opening_holds_the_lock_until_the_new_app_is_in_front(rig, monkeypatch, tool, args):
    monkeypatch.setattr(tv_mod, "OPEN_SETTLE_S", 1.0)
    remote, bridge, server = rig
    bridge.lampa = LampaView(connected=False, settings=False)
    bridge.shelf = [{"key": "tmdb:tv:1399", "title": "Игра престолов"}]
    # Whatever opens, its push comes a moment later: here Lampa with its plugin not yet connected.
    remote.on_link = lambda link: asyncio.get_running_loop().call_later(
        0.05, setattr, remote, "current_app", LAMPA
    )
    opened = asyncio.create_task(server.call_tool(tool, args))
    await asyncio.sleep(0)
    pressed = await call(server, "tv_press", steps=[{"key": "DPAD_DOWN"}])
    assert pressed == {"pressed": 0, "refused": LAMPA_OFFLINE_KEYS}
    assert (await opened).structured_content["front_app"] == LAMPA


async def test_volume_waits_for_the_push(rig, monkeypatch):
    monkeypatch.setattr(tv_mod, "VOLUME_SETTLE_S", 0.2)
    remote, _, server = rig
    remote.volume = {"level": 5, "max": 15, "muted": False}
    remote.on_press = lambda key: asyncio.get_running_loop().call_later(
        0.05, setattr, remote, "volume", {"level": 6, "max": 15, "muted": False}
    )
    r = await call(server, "tv_volume", action="up")
    assert r["volume"]["level"] == 6


async def test_status_survives_malformed_now(rig):
    _, bridge, server = rig
    bridge.now = {"state": "playing", "app": "x", "can": 5}  # `can` must be a list
    st = await call(server, "tv_status")
    assert st["playing"] == {"source": None} and BAD_NOW in st["problems"]


async def test_lampa_offline_bridge_opens_nothing(rig):
    remote, bridge, server = rig
    bridge.connected = False
    for tool, args in (("lampa_search", {"query": "x"}), ("lampa_nav", {"direction": "up"}),
                       ("lampa_select", {"index": 0}), ("lampa_play", {"query": "x"}),
                       ("lampa_open", {"section": "main"})):
        with pytest.raises(ToolError, match=BRIDGE_OFFLINE):
            await server.call_tool(tool, args)
    assert remote.sent == []


@pytest.mark.parametrize(
    "tool, args",
    [
        ("tv_type", {"text": "я" * 501}),
        ("tv_type", {"text": "a", "clear": 201}),
        ("tv_press", {"steps": [{"key": "D" * 33}]}),
        ("tv_volume", {"action": "up", "steps": 21}),
        ("tv_open_app", {"package": "a." + "b" * 254}),
        ("tv_media", {"action": "seek", "ms": 21_600_001}),
        ("tv_media", {"action": "skip", "ms": -21_600_001}),
        ("tv_continue", {"key": "k" * 513}),
        ("youtube", {"query": "q" * 201}),
        ("youtube", {"url": "https://youtu.be/" + "x" * 2040}),
        ("lampa_search", {"query": "q" * 201}),
        ("lampa_select", {"text": "t" * 201}),
        ("lampa_select", {"index": 50}),  # the plugin lists at most 50 items
    ],
)
async def test_arguments_are_bounded(rig, tool, args):
    remote, bridge, server = rig
    with pytest.raises(ToolError) as e:
        await server.call_tool(tool, args)
    assert len(str(e.value)) < 600  # the oversized input is not echoed back
    assert remote.sent == [] and bridge.calls == []


# ---- fix round 2 -------------------------------------------------------------------------------


def later(remote, delay, app):
    asyncio.get_running_loop().call_later(delay, setattr, remote, "current_app", app)


async def test_queued_call_sees_what_the_last_key_opened(rig):
    """[BACK] then a queued [ENTER]: BACK brings back Settings, pushed 10 ms later; ENTER is refused."""
    remote, _, server = rig
    remote.on_press = lambda key: later(remote, 0.01, SETTINGS) if key == "BACK" else None
    a, b = await asyncio.gather(
        server.call_tool("tv_press", {"steps": [{"key": "BACK"}]}),
        server.call_tool("tv_press", {"steps": [{"key": "ENTER"}]}),
    )
    assert a.structured_content == {"pressed": 1, "refused": None}
    assert b.structured_content == {"pressed": 0, "refused": FORBIDDEN_SCREEN}
    assert remote.keys() == ["BACK"]


async def test_queued_type_sees_what_enter_opened(rig):
    remote, _, server = rig
    remote.on_press = lambda key: later(remote, 0.01, SETTINGS) if key == "ENTER" else None
    a, b = await asyncio.gather(
        server.call_tool("tv_press", {"steps": [{"key": "ENTER"}]}),
        server.call_tool("tv_type", {"text": "0000"}),
    )
    assert b.structured_content["refused"] == FORBIDDEN_SCREEN and ("text", "0000") not in remote.sent


async def test_del_run_settles_before_the_next_key(rig):
    """DEL works as Back in WebView apps: after a run of DELs the next key sees the new screen."""
    remote, _, server = rig
    remote.on_press = lambda key: later(remote, 0.01, SETTINGS) if key == "DEL" else None
    r = await call(server, "tv_press", steps=[{"key": "DEL", "times": 3}, {"key": "ENTER"}])
    assert r == {"pressed": 3, "refused": FORBIDDEN_SCREEN}
    assert remote.keys() == ["DEL"] * 3


async def test_del_run_ending_a_call_settles_in_the_next(rig):
    remote, _, server = rig
    remote.on_press = lambda key: later(remote, 0.01, SETTINGS) if key == "DEL" else None
    for first in ({"steps": [{"key": "DEL"}]}, None):
        remote.current_app = LAUNCHER
        remote.sent.clear()
        first_call = (
            server.call_tool("tv_press", first) if first else server.call_tool("tv_type", {"text": "", "clear": 2})
        )
        _, b = await asyncio.gather(first_call, server.call_tool("tv_press", {"steps": [{"key": "ENTER"}]}))
        assert b.structured_content == {"pressed": 0, "refused": FORBIDDEN_SCREEN}
        assert "ENTER" not in remote.keys()


async def test_type_ending_in_enter_settles_in_the_next_call(rig):
    remote, _, server = rig
    remote.on_press = lambda key: later(remote, 0.01, SETTINGS) if key == "ENTER" else None
    _, b = await asyncio.gather(
        server.call_tool("tv_type", {"text": "lofi", "enter": True}),
        server.call_tool("tv_press", {"steps": [{"key": "DPAD_DOWN"}]}),
    )
    assert b.structured_content == {"pressed": 0, "refused": FORBIDDEN_SCREEN}


async def test_power_settles_in_the_next_call(rig):
    remote, bridge, server = rig
    bridge.tv_on, remote.is_on = False, True
    remote.on_press = lambda key: later(remote, 0.01, SETTINGS) if key == "HOME" else None
    _, b = await asyncio.gather(
        server.call_tool("tv_power", {"on": True}),
        server.call_tool("tv_press", {"steps": [{"key": "DPAD_DOWN"}]}),
    )
    assert b.structured_content == {"pressed": 0, "refused": FORBIDDEN_SCREEN}


async def test_open_waits_past_the_bridge_trampoline(rig, monkeypatch):
    """A tvbridge:// link shows the bridge's trampoline first; the lock is held until the real app."""
    monkeypatch.setattr(tv_mod, "OPEN_SETTLE_S", 1.0)
    remote, bridge, server = rig
    bridge.lampa = LampaView(connected=False, settings=False)
    bridge.shelf = [{"key": "tmdb:tv:1399", "title": "Игра престолов"}]

    def on_link(link):
        later(remote, 0.01, tv_mod.BRIDGE_PACKAGE)
        later(remote, 0.08, LAMPA)

    remote.on_link = on_link
    opened, pressed = await asyncio.gather(
        server.call_tool("tv_continue", {"key": "tmdb:tv:1399"}),
        server.call_tool("tv_press", {"steps": [{"key": "DPAD_DOWN"}]}),
    )
    assert opened.structured_content["front_app"] == LAMPA
    assert pressed.structured_content == {"pressed": 0, "refused": LAMPA_OFFLINE_KEYS}


async def test_press_stops_after_its_time_budget(rig, monkeypatch):
    monkeypatch.setattr(tv_mod, "PRESS_BUDGET_S", 0.05)
    remote, _, server = rig
    remote.press_delay = 0.02
    r = await call(server, "tv_press", steps=[{"key": "DPAD_UP", "times": 20}])
    assert r["refused"] == PRESS_TOO_LONG and 2 <= r["pressed"] < 20
    assert len(remote.keys()) == r["pressed"]


async def test_media_with_malformed_capabilities_is_refused(rig):
    _, bridge, server = rig
    bridge.now = {**LAMPA_NOW, "can": 5}
    with pytest.raises(ToolError) as e:
        await server.call_tool("tv_media", {"action": "pause"})
    assert not isinstance(e.value, UnexpectedToolError)  # a refusal the model can read, not a crash
    assert bridge.calls == []


# ---- fix round 3 -------------------------------------------------------------------------------


def slow_rig(tmp_path, **cfg):
    remote, bridge = FakeRemote(), FakeBridge()
    cfg.setdefault("app_settle_timeout_s", 0.4)
    return remote, bridge, build_server(Tv(make_cfg(tmp_path, **cfg), remote, bridge))


async def test_del_run_cut_by_the_time_budget_settles_in_the_next_call(tmp_path, monkeypatch):
    monkeypatch.setattr(tv_mod, "PRESS_BUDGET_S", 0.05)
    remote, _, server = slow_rig(tmp_path)
    remote.press_delay = 0.02
    first = []

    def on_press(key):
        if key == "DEL" and not first:
            first.append(1)
            later(remote, 0.1, SETTINGS)

    remote.on_press = on_press
    a, b = await asyncio.gather(
        server.call_tool("tv_press", {"steps": [{"key": "DEL", "times": 20}]}),
        server.call_tool("tv_press", {"steps": [{"key": "ENTER"}]}),
    )
    assert a.structured_content["refused"] == PRESS_TOO_LONG
    assert b.structured_content == {"pressed": 0, "refused": FORBIDDEN_SCREEN}


async def cancel_then_check(server, first_tool, first_args, *, cancel_at=0.05, key="ENTER"):
    """Start a call, cancel it mid-wait, then a third call must still see the delayed screen change."""
    first = asyncio.create_task(server.call_tool(first_tool, first_args))
    await asyncio.sleep(cancel_at)
    first.cancel()
    await asyncio.gather(first, return_exceptions=True)
    return (await server.call_tool("tv_press", {"steps": [{"key": key}]})).structured_content


async def test_cancelled_waiter_keeps_the_pending_settle(tmp_path):
    remote, _, server = slow_rig(tmp_path)
    remote.on_press = lambda key: later(remote, 0.2, SETTINGS) if key == "BACK" else None
    await call(server, "tv_press", steps=[{"key": "BACK"}])
    # B waits out BACK's settle, is cancelled; C must still wait for it.
    assert await cancel_then_check(server, "tv_press", {"steps": [{"key": "DPAD_UP"}]}) == {
        "pressed": 0, "refused": FORBIDDEN_SCREEN,
    }
    assert remote.keys() == ["BACK"]


@pytest.mark.parametrize(
    "tool, args, trigger",
    [
        ("tv_press", {"steps": [{"key": "ENTER"}, {"key": "DPAD_DOWN"}]}, "ENTER"),
        ("tv_press", {"steps": [{"key": "DEL"}, {"key": "DPAD_DOWN"}]}, "DEL"),
        ("tv_type", {"text": "abc", "clear": 2}, "DEL"),
    ],
)
async def test_cancelled_during_an_in_call_settle_defers_it(tmp_path, tool, args, trigger):
    remote, _, server = slow_rig(tmp_path)
    remote.on_press = lambda key: later(remote, 0.2, SETTINGS) if key == trigger else None
    assert await cancel_then_check(server, tool, args) == {"pressed": 0, "refused": FORBIDDEN_SCREEN}
    assert "DPAD_DOWN" not in remote.keys() and ("text", "abc") not in remote.sent


async def test_cancelled_open_defers_the_settle(tmp_path, monkeypatch):
    monkeypatch.setattr(tv_mod, "OPEN_SETTLE_S", 1.0)
    remote, bridge, server = slow_rig(tmp_path)
    bridge.lampa = LampaView(connected=False, settings=False)
    remote.on_link = lambda link: later(remote, 0.2, LAMPA)
    got = await cancel_then_check(server, "tv_open_app", {"package": LAMPA}, key="DPAD_DOWN")
    assert got == {"pressed": 0, "refused": LAMPA_OFFLINE_KEYS}


async def test_lampa_screen_in_settings_refuses_keys_until_the_next_state(rig):
    remote, bridge, server = rig
    remote.current_app = LAMPA
    bridge.lampa = LampaView(connected=True, settings=False)
    bridge.lampa_replies.append({"ok": True, "screen": {"activity": "settings", "settings": True}})
    await call(server, "lampa_nav", direction="enter")
    r = await call(server, "tv_press", steps=[{"key": "DPAD_DOWN"}])
    assert r == {"pressed": 0, "refused": LAMPA_SETTINGS}
    assert (await call(server, "tv_type", text="x"))["refused"] == LAMPA_SETTINGS
    assert (await call(server, "tv_status"))["lampa"] == {"connected": True, "settings": True}
    bridge.lampa = LampaView(connected=True, settings=False)  # the plugin's next state: settings closed
    r = await call(server, "tv_press", steps=[{"key": "DPAD_DOWN"}])
    assert r == {"pressed": 1, "refused": None}


async def test_lampa_settings_refusal_from_the_plugin_is_remembered(rig):
    remote, bridge, server = rig
    remote.current_app = LAMPA
    bridge.lampa = LampaView(connected=True, settings=False)
    bridge.lampa_replies.append(TvError(LAMPA_SETTINGS))
    with pytest.raises(ToolError, match=LAMPA_SETTINGS):
        await server.call_tool("lampa_select", {"text": "Плагины"})
    r = await call(server, "tv_press", steps=[{"key": "ENTER"}])
    assert r == {"pressed": 0, "refused": LAMPA_SETTINGS}


async def test_lampa_op_leaves_a_settle_for_the_plugin_state(tmp_path):
    """The plugin reports settings through a slow watcher: the next call waits lampa_settle_s for it."""
    remote, bridge, server = slow_rig(tmp_path, app_settle_timeout_s=0.05, lampa_settle_s=0.4)
    remote.current_app = LAMPA
    bridge.lampa = LampaView(connected=True, settings=False)

    async def op(*a, **kw):  # Lampa's settings open; the watcher reports it 0.2 s later
        asyncio.get_running_loop().call_later(
            0.2, setattr, bridge, "lampa", LampaView(connected=True, settings=True)
        )
        return {"ok": True, "screen": {"settings": False}}

    bridge.lampa_op = op
    _, pressed = await asyncio.gather(
        server.call_tool("lampa_nav", {"direction": "enter"}),
        server.call_tool("tv_press", {"steps": [{"key": "DPAD_DOWN"}]}),
    )
    assert pressed.structured_content == {"pressed": 0, "refused": LAMPA_SETTINGS}


async def test_lampa_open_waits_past_the_bridge_trampoline(rig):
    remote, bridge, server = rig
    bridge.lampa = LampaView(connected=True, settings=False)  # the plugin is up in the background
    seen = []
    real_op = bridge.lampa_op

    async def op(name, **fields):
        seen.append(remote.current_app)
        return await real_op(name, **fields)

    bridge.lampa_op = op

    def on_link(link):
        later(remote, 0.01, tv_mod.BRIDGE_PACKAGE)
        later(remote, 0.1, LAMPA)

    remote.on_link = on_link
    await call(server, "lampa_search", query="Дюна")
    assert seen == [LAMPA]


# ---- final review ------------------------------------------------------------------------------


async def test_status_runs_a_playing_position_on(rig):
    """The bridge resends `now` only when the position jumps: a playing one runs on since it came."""
    _, bridge, server = rig
    bridge.now = {**LAMPA_NOW, "speed": 1.0}
    bridge.now_at -= 120  # two minutes ago
    pos = (await call(server, "tv_status"))["playing"]["position_ms"]
    assert 181000 <= pos < 182000
    bridge.now_at -= 10_000  # long past the end: the duration caps it
    assert (await call(server, "tv_status"))["playing"]["position_ms"] == LAMPA_NOW["dur"]
    bridge.now = {**LAMPA_NOW, "speed": 1.0, "state": "paused"}
    bridge.now_at -= 120
    assert (await call(server, "tv_status"))["playing"]["position_ms"] == LAMPA_NOW["pos"]


async def test_long_press_only_for_ok(rig):
    remote, _, server = rig
    r = await call(server, "tv_press", steps=[{"key": "DPAD_DOWN"}, {"key": "HOME", "long": True}, {"key": "BACK"}])
    assert r == {"pressed": 1, "refused": LONG_NOT_ALLOWED}
    assert remote.sent == [("key", "DPAD_DOWN", False)]
    for key in ("BACK", "DPAD_UP", "MEDIA_PLAY_PAUSE", "DEL"):
        r = await call(server, "tv_press", steps=[{"key": key, "long": True}])
        assert r == {"pressed": 0, "refused": LONG_NOT_ALLOWED}
    assert remote.keys() == ["DPAD_DOWN"]
    r = await call(server, "tv_press", steps=[{"key": "DPAD_CENTER", "long": True}, {"key": "ENTER", "long": True}])
    assert r == {"pressed": 2, "refused": None}
    assert remote.sent[-2:] == [("key", "DPAD_CENTER", True), ("key", "ENTER", True)]
    remote.current_app = SETTINGS  # where the screen refuses the key itself, that reason comes first
    r = await call(server, "tv_press", steps=[{"key": "DPAD_CENTER", "long": True}])
    assert r == {"pressed": 0, "refused": FORBIDDEN_SCREEN}
    r = await call(server, "tv_press", steps=[{"key": "BACK", "long": True}])
    assert r == {"pressed": 0, "refused": LONG_NOT_ALLOWED}


async def test_lampa_select_takes_the_last_listed_index(rig):
    remote, bridge, server = rig
    remote.current_app = LAMPA
    bridge.lampa = LampaView(connected=True, settings=False)
    await call(server, "lampa_select", index=49)
    assert bridge.calls == [("lampa", "select", {"index": 49})]


@pytest.mark.parametrize("error", [NEED_PAIR_BRIDGE, BRIDGE_CERT_CHANGED], ids=["pair", "cert"])
async def test_a_stopped_bridge_says_why(rig, error):
    remote, bridge, server = rig
    bridge.connected, bridge.error = False, error
    remote.current_app = LAMPA
    for tool, args in (
        ("tv_media", {"action": "pause"}), ("tv_continue_list", {}), ("tv_continue", {"key": "k1"}),
        ("tv_apps", {}), ("lampa_screen", {}), ("lampa_nav", {"direction": "up"}),
    ):
        with pytest.raises(ToolError, match=error):
            await server.call_tool(tool, args)
    bridge.error = None
    with pytest.raises(ToolError, match=BRIDGE_OFFLINE):
        await server.call_tool("tv_continue_list", {})
    assert remote.sent == []


async def test_media_in_lampa_waits_for_the_state_after_the_command(rig, monkeypatch):
    """Lampa's plugin pauses after the bridge answered ctl with the old state: report the new one."""
    monkeypatch.setattr(tv_mod, "CTL_SETTLE_S", 1.0)
    _, bridge, server = rig
    bridge.now = dict(LAMPA_NOW)
    bridge.on_ctl = lambda action, ms: asyncio.get_running_loop().call_later(
        0.1, setattr, bridge, "now", {**LAMPA_NOW, "state": "paused"}
    )
    start = time.monotonic()
    r = await call(server, "tv_media", action="pause")
    assert r["playing"]["state"] == "paused" and time.monotonic() - start < 0.8


async def test_media_in_lampa_gives_up_waiting_after_a_while(rig, monkeypatch):
    monkeypatch.setattr(tv_mod, "CTL_SETTLE_S", 0.2)
    _, bridge, server = rig
    bridge.now = dict(LAMPA_NOW)  # the plugin never reports back
    start = time.monotonic()
    r = await call(server, "tv_media", action="pause")
    assert r["playing"]["state"] == "playing" and time.monotonic() - start >= 0.2


async def test_media_outside_lampa_does_not_wait(rig, monkeypatch):
    monkeypatch.setattr(tv_mod, "CTL_SETTLE_S", 1.0)
    _, bridge, server = rig
    bridge.now = {**LAMPA_NOW, "app": "org.smarttube", "label": "SmartTube"}
    start = time.monotonic()
    await call(server, "tv_media", action="pause")
    assert time.monotonic() - start < 0.5 and bridge.calls == [("ctl", "pause", None)]


async def test_lampa_settings_need_a_plugin_state_to_stick_to(rig):
    """A reply with settings open while the bridge has no plugin state leaves no override behind."""
    remote, bridge, server = rig
    remote.current_app = LAMPA
    bridge.lampa = None
    bridge.lampa_replies.append({"ok": True, "screen": {"activity": "settings", "settings": True}})
    await call(server, "lampa_screen")
    assert (await call(server, "tv_status"))["lampa"] == {"connected": False, "settings": False}
    bridge.lampa = LampaView(connected=True, settings=False)
    assert (await call(server, "tv_press", steps=[{"key": "DPAD_DOWN"}]))["refused"] is None


async def test_lampa_reply_with_settings_closed_clears_the_override(rig):
    remote, bridge, server = rig
    remote.current_app = LAMPA
    bridge.lampa = LampaView(connected=True, settings=False)
    bridge.lampa_replies.append({"ok": True, "screen": {"activity": "settings", "settings": True}})
    await call(server, "lampa_screen")
    assert (await call(server, "tv_press", steps=[{"key": "DPAD_DOWN"}]))["refused"] == LAMPA_SETTINGS
    bridge.lampa_replies.append({"ok": True, "screen": {"activity": "main", "settings": False}})
    await call(server, "lampa_screen")  # the same lampa_state: only the reply says settings closed
    assert (await call(server, "tv_press", steps=[{"key": "DPAD_DOWN"}])) == {"pressed": 1, "refused": None}


async def test_cancelled_open_settles_past_the_trampoline(tmp_path, monkeypatch):
    """An open cancelled before the trampoline showed: the next call waits past it to the real app."""
    monkeypatch.setattr(tv_mod, "OPEN_SETTLE_S", 0.6)
    remote, bridge, server = slow_rig(tmp_path)
    bridge.lampa = LampaView(connected=False, settings=False)

    def on_link(link):
        later(remote, 0.1, tv_mod.BRIDGE_PACKAGE)
        later(remote, 0.25, LAMPA)

    remote.on_link = on_link
    got = await cancel_then_check(server, "tv_open_app", {"package": LAMPA}, cancel_at=0.03, key="DPAD_DOWN")
    assert got == {"pressed": 0, "refused": LAMPA_OFFLINE_KEYS}
    assert remote.keys() == []


async def test_continue_refuses_keys_not_on_the_shelf(rig):
    remote, bridge, server = rig
    bridge.shelf = [{"key": "tmdb:tv:1399", "title": "Игра престолов"}]
    for key in ("tmdb:tv:1", "tmdb:tv:1399 ", "k1"):
        with pytest.raises(ToolError, match=BAD_SHELF_KEY):
            await server.call_tool("tv_continue", {"key": key})
    with pytest.raises(ToolError, match=NO_SHELF_KEY):
        await server.call_tool("tv_continue", {"key": "  "})
    bridge.connected = False  # no shelf to check against
    with pytest.raises(ToolError, match=BRIDGE_OFFLINE):
        await server.call_tool("tv_continue", {"key": "tmdb:tv:1399"})
    assert remote.sent == []


@pytest.mark.parametrize("text", ["a\nb", "a\r", "\tx", "x\x00", "\x1b[A", "x\x7f", "x\x85", "\u009b"])
async def test_type_refuses_control_characters(rig, text):
    remote, _, server = rig
    with pytest.raises(ToolError, match=TEXT_CONTROL_CHARS):
        await server.call_tool("tv_type", {"text": text, "clear": 2, "enter": True})
    assert remote.sent == []


async def test_type_takes_ordinary_text(rig):
    remote, _, server = rig
    await call(server, "tv_type", text="Интерстеллар 2014 — «ёж» 🎬")
    assert remote.sent == [("text", "Интерстеллар 2014 — «ёж» 🎬")]


# ---- lampa_play, lampa_open, the shelf plays Lampa -------------------------------------------------

DUNE_84 = {"id": 841, "type": "movie", "title": "Дюна", "original_title": "Dune", "year": "1984"}
DUNE_21 = {"id": 438631, "type": "movie", "title": "Дюна", "original_title": "Dune", "year": "2021"}
HANNIBAL = {"id": 46952, "type": "tv", "title": "Ганнибал", "original_title": "Hannibal", "year": "2013"}


@pytest.fixture
def lrig(tmp_path, monkeypatch):
    """Lampa in front and its plugin connected: nothing is opened, calls go straight to the bridge."""
    monkeypatch.setattr(tv_mod, "LAMPA_PLAYING_WAIT_S", 0.2)
    monkeypatch.setattr(tv_mod, "SHELF_PLAYING_WAIT_S", 0.2)
    remote, bridge = FakeRemote(current_app=LAMPA), FakeBridge()
    bridge.lampa = LampaView(connected=True, settings=False)
    return remote, bridge, build_server(Tv(make_cfg(tmp_path), remote, bridge))


def _find(*items):
    return {"ok": True, "data": {"items": list(items)}}


def _watch_ok(**data):
    return {"ok": True, "data": {"title": "Ганнибал", "item": "S1 / Серия 2", "resume_s": 61, "timecode": "resume", **data}}


async def test_lampa_play_exact_starts_watch(lrig):
    _, bridge, server = lrig
    asyncio.get_running_loop().call_later(0.05, setattr, bridge, "now", LAMPA_NOW)
    bridge.lampa_replies.extend([_find(HANNIBAL), _watch_ok()])
    r = await call(server, "lampa_play", query="ганнибал")
    assert bridge.calls == [
        ("lampa", "find", {"query": "ганнибал"}),
        ("lampa", "watch", {"id": 46952, "type": "tv"}),
    ]
    assert r == {"playing": "Ганнибал", "item": "S1 / Серия 2", "resumed_from": 61}


async def test_lampa_play_watch_uses_long_bridge_timeout(lrig):
    _, bridge, server = lrig
    seen = {}

    async def op(name, *, timeout=7.0, **fields):
        seen[name] = timeout
        return _find(HANNIBAL) if name == "find" else _watch_ok()

    bridge.lampa_op = op
    await call(server, "lampa_play", query="Ганнибал")
    assert seen["watch"] == 32.0 and seen["find"] == 7.0


async def test_lampa_play_returns_choices(lrig):
    _, bridge, server = lrig
    bridge.lampa_replies.append(_find(DUNE_84, DUNE_21))
    r = await call(server, "lampa_play", query="Дюна")
    assert r == {
        "choose": [
            {"card": 841, "type": "movie", "title": "Дюна", "year": "1984"},
            {"card": 438631, "type": "movie", "title": "Дюна", "year": "2021"},
        ],
        "note": LAMPA_CHOOSE_NOTE,
    }
    assert [c[1] for c in bridge.calls] == ["find"]
    bridge.lampa_replies.extend([_find(DUNE_84, DUNE_21), _watch_ok(title="Дюна")])
    await call(server, "lampa_play", query="Дюна", year=2021)  # the year settles it
    assert bridge.calls[-1] == ("lampa", "watch", {"id": 438631, "type": "movie"})


async def test_lampa_play_card_skips_find(lrig):
    _, bridge, server = lrig
    bridge.lampa_replies.append(_watch_ok(title="Дюна", item=None, resume_s=None))
    r = await call(server, "lampa_play", card=438631, type="movie")
    assert bridge.calls == [("lampa", "watch", {"id": 438631, "type": "movie"})]
    # Lampa never showed up in now: the answer says so instead of claiming it plays
    assert r == {"playing": "Дюна", "item": None, "resumed_from": None, "note": LAMPA_NOT_PLAYING_YET}


async def test_lampa_play_card_type_from_last_find(lrig):
    _, bridge, server = lrig
    bridge.lampa_replies.append(_find(DUNE_84, DUNE_21))
    await call(server, "lampa_play", query="Дюна")  # the choose list
    bridge.lampa_replies.append(_watch_ok(title="Дюна"))
    await call(server, "lampa_play", card=438631)  # no type: the list knows it
    assert bridge.calls[-1] == ("lampa", "watch", {"id": 438631, "type": "movie"})
    with pytest.raises(ToolError, match=LAMPA_CARD_NEEDS_TYPE):
        await server.call_tool("lampa_play", {"card": 5})  # not in the list


async def test_lampa_play_card_type_memory_expires(lrig, monkeypatch):
    _, bridge, server = lrig
    monkeypatch.setattr(tv_mod, "LAMPA_FOUND_TTL_S", 0.0)
    bridge.lampa_replies.append(_find(DUNE_84, DUNE_21))
    await call(server, "lampa_play", query="Дюна")
    with pytest.raises(ToolError, match=LAMPA_CARD_NEEDS_TYPE):
        await server.call_tool("lampa_play", {"card": 438631})


async def test_lampa_play_one_of_and_card_needs_type(lrig):
    _, bridge, server = lrig
    for args in ({}, {"query": "a", "card": 1, "type": "tv"}, {"query": "  "}):
        with pytest.raises(ToolError, match=LAMPA_PLAY_ONE_OF):
            await server.call_tool("lampa_play", args)
    with pytest.raises(ToolError, match=LAMPA_CARD_NEEDS_TYPE):
        await server.call_tool("lampa_play", {"card": 5})
    with pytest.raises(ToolError):  # pydantic refuses a foreign type
        await server.call_tool("lampa_play", {"card": 5, "type": "game"})
    assert bridge.calls == []


async def test_lampa_play_maps_plugin_errors(lrig):
    _, bridge, server = lrig
    cases = {
        "no_online_mod": LAMPA_NO_ONLINE_MOD,
        "no_sources": lampa_no_sources("Ганнибал"),
        "ambiguous_source": LAMPA_AMBIGUOUS_SOURCE,
        "season_done": LAMPA_SEASON_DONE,
    }
    for code, text in cases.items():
        bridge.lampa_replies.extend([_find(HANNIBAL), {"ok": False, "error": code}])
        with pytest.raises(ToolError) as e:
            await server.call_tool("lampa_play", {"query": "Ганнибал"})
        assert str(e.value).endswith(text)


async def test_lampa_play_timecode_again_note(lrig):
    _, bridge, server = lrig
    bridge.lampa_replies.append(_watch_ok(timecode="again", resume_s=None))
    asyncio.get_running_loop().call_later(0.05, setattr, bridge, "now", LAMPA_NOW)
    r = await call(server, "lampa_play", card=1, type="movie")
    assert r["note"] == LAMPA_TIMECODE_AGAIN
    # Lampa not playing yet and the timecode note: both, joined
    bridge.lampa_replies.append(_watch_ok(timecode="again", resume_s=None))
    r = await call(server, "lampa_play", card=1, type="movie")
    assert r["note"] == f"{LAMPA_NOT_PLAYING_YET} {LAMPA_TIMECODE_AGAIN}"


async def test_lampa_play_paused_fresh_now_does_not_count(lrig):
    _, bridge, server = lrig
    bridge.lampa_replies.append(_watch_ok(title="Дюна"))
    asyncio.get_running_loop().call_later(0.05, setattr, bridge, "now", {**LAMPA_NOW, "state": "paused", "title": "Другое"})
    r = await call(server, "lampa_play", card=1, type="movie")
    assert r["note"] == LAMPA_NOT_PLAYING_YET
    bridge.shelf = [{"key": "k", "app": LAMPA, "title": "Х"}]
    asyncio.get_running_loop().call_later(0.05, setattr, bridge, "now", {**LAMPA_NOW, "state": "buffering"})
    r = await call(server, "tv_continue", key="k")
    assert r["note"] == LAMPA_SHELF_NOT_PLAYING


async def test_lampa_play_by_title_does_not_wait_for_an_app_settle(tmp_path, monkeypatch):
    monkeypatch.setattr(tv_mod, "LAMPA_PLAYING_WAIT_S", 0.0)
    remote, bridge = FakeRemote(current_app=LAMPA), FakeBridge()
    bridge.lampa = LampaView(connected=True, settings=False)
    server = build_server(Tv(make_cfg(tmp_path, app_settle_timeout_s=1.5, lampa_settle_s=0.0), remote, bridge))
    bridge.lampa_replies.extend([_find(HANNIBAL), _watch_ok()])
    t0 = time.monotonic()
    await call(server, "lampa_play", query="ганнибал")
    assert time.monotonic() - t0 < 1.0  # find leaves no app settle for the watch to sit out
    assert [c[1] for c in bridge.calls] == ["find", "watch"]


async def test_lampa_play_no_sources_without_a_title_is_generic(lrig):
    _, bridge, server = lrig
    bridge.lampa_replies.append({"ok": False, "error": "no_sources"})
    with pytest.raises(ToolError) as e:
        await server.call_tool("lampa_play", {"card": 123456, "type": "movie"})
    assert str(e.value).endswith(LAMPA_NO_SOURCES_GENERIC) and "123456" not in str(e.value)
    bridge.lampa_replies.append({"ok": False, "error": "no_sources", "data": {"title": "Дюна"}})
    with pytest.raises(ToolError) as e:
        await server.call_tool("lampa_play", {"card": 1, "type": "movie"})
    assert str(e.value).endswith(lampa_no_sources("Дюна"))
    bridge.lampa_replies.extend([_find(HANNIBAL), {"ok": False, "error": "no_sources"}])
    with pytest.raises(ToolError) as e:
        await server.call_tool("lampa_play", {"query": "ганнибал"})
    assert str(e.value).endswith(lampa_no_sources("Ганнибал"))


async def test_lampa_play_card_is_bounded(lrig):
    _, _, server = lrig
    with pytest.raises(ToolError):
        await server.call_tool("lampa_play", {"card": 1_000_000_001, "type": "movie"})


async def test_lampa_play_nothing_found(lrig):
    _, bridge, server = lrig
    bridge.lampa_replies.append(_find())
    with pytest.raises(ToolError) as e:
        await server.call_tool("lampa_play", {"query": "Ыыы"})
    assert str(e.value).endswith(lampa_nothing_found("Ыыы"))


async def test_lampa_open_sections(lrig):
    _, bridge, server = lrig
    sections = ["history", "bookmarks", "likes", "later", "main", "movies", "series"]
    for s in sections:
        await call(server, "lampa_open", section=s)
    assert bridge.calls == [("lampa", "open", {"section": s}) for s in sections]
    with pytest.raises(ToolError):
        await server.call_tool("lampa_open", {"section": "settings"})
    assert len(bridge.calls) == len(sections)


async def test_continue_lampa_waits_for_playing(lrig):
    remote, bridge, server = lrig
    bridge.shelf = [{"key": "tmdb:tv:46952", "app": LAMPA, "title": "Ганнибал"}]
    asyncio.get_running_loop().call_later(0.05, setattr, bridge, "now", LAMPA_NOW)
    r = await call(server, "tv_continue", key="tmdb:tv:46952")
    assert r["playing"] == "Ганнибал" and "note" not in r
    # Nothing starts: the shelf answer carries the note.
    bridge.now = {"state": "idle"}
    r = await call(server, "tv_continue", key="tmdb:tv:46952")
    assert r["note"] == LAMPA_SHELF_NOT_PLAYING and "playing" not in r
    # An item of another player is not waited for.
    bridge.shelf = [{"key": "k9", "app": "com.hdrezka", "title": "X"}]
    r = await call(server, "tv_continue", key="k9")
    assert "note" not in r and "playing" not in r


async def test_new_lampa_tools_annotations(lrig):
    _, _, server = lrig
    tools = {t.name: t for t in await server.list_tools()}
    for name in ("lampa_play", "lampa_open"):
        t = tools[name]
        assert t.annotations.read_only_hint is False and t.annotations.destructive_hint is False
    assert "play" in tools["lampa_play"].description.lower()
    assert "lampa_play" in tools["lampa_search"].description


async def test_lampa_play_ignores_stale_now_and_prefers_plugin_title(lrig):
    _, bridge, server = lrig
    bridge.now = {**LAMPA_NOW, "title": "Старое"}  # the old session, before the call
    bridge.lampa_replies.append(_watch_ok(title="Дюна"))
    r = await call(server, "lampa_play", card=1, type="movie")
    assert r["playing"] == "Дюна"
    bridge.lampa_replies.append(_watch_ok(title="Дюна"))
    asyncio.get_running_loop().call_later(0.05, setattr, bridge, "now", {**LAMPA_NOW, "title": "Dune (en)"})
    r = await call(server, "lampa_play", card=1, type="movie")
    assert r["playing"] == "Дюна"  # a fresh now is waited for, but the plugin's title wins


async def test_continue_lampa_ignores_stale_now(lrig):
    _, bridge, server = lrig
    bridge.shelf = [{"key": "tmdb:tv:46952", "app": LAMPA, "title": "Ганнибал"}]
    bridge.now = {**LAMPA_NOW, "title": "Старое"}
    r = await call(server, "tv_continue", key="tmdb:tv:46952")
    assert r["note"] == LAMPA_SHELF_NOT_PLAYING and "playing" not in r
    asyncio.get_running_loop().call_later(0.05, setattr, bridge, "now", LAMPA_NOW)
    r = await call(server, "tv_continue", key="tmdb:tv:46952")
    assert r["playing"] == "Ганнибал"


async def test_lampa_play_unknown_plugin_error(lrig):
    _, bridge, server = lrig
    for reply, code in (({"ok": False, "error": "weird"}, "weird"), ({"ok": False}, None)):
        bridge.lampa_replies.append(reply)
        with pytest.raises(ToolError) as e:
            await server.call_tool("lampa_play", {"card": 1, "type": "tv"})
        assert str(e.value).endswith(lampa_unknown_error(code))
    assert lampa_unknown_error(None).endswith("неизвестно")


SMARTTUBE = "org.smarttube.beta"
VK_PKG = "com.vk.tv"


async def test_youtube_opens_in_smarttube_beta(rig):
    remote, _, server = rig
    await call(server, "youtube", query="lofi girl & chill", play=True)
    link = "https://www.youtube.com/results?search_query=lofi+girl+%26+chill&method=play"
    from urllib.parse import quote

    assert remote.sent == [("link", f"tvbridge://open?app={SMARTTUBE}&url={quote(link, safe='')}")]
    remote.sent.clear()
    await call(server, "youtube", url="https://youtu.be/dQw4w9WgXcQ")
    assert remote.sent == [
        ("link", f"tvbridge://open?app={SMARTTUBE}&url=https%3A%2F%2Fyoutu.be%2FdQw4w9WgXcQ")
    ]


async def test_youtube_scheme_link_skips_the_trampoline(tmp_path):
    remote = FakeRemote()
    server = build_server(Tv(make_cfg(tmp_path, youtube_link_style="scheme"), remote, FakeBridge()))
    await call(server, "youtube", query="lofi", play=True)
    assert remote.sent == [("link", "youtube://search?query=lofi")]


async def test_youtube_without_bridge_uses_plain_link(tmp_path):
    remote = FakeRemote()
    server = build_server(Tv(make_cfg(tmp_path), remote, FakeBridge(connected=False)))
    await call(server, "youtube", url="https://youtu.be/dQw4w9WgXcQ")
    assert remote.sent == [("link", "https://youtu.be/dQw4w9WgXcQ")]
    remote.sent.clear()
    server = build_server(Tv(make_cfg(tmp_path, youtube_app=""), remote, FakeBridge()))
    await call(server, "youtube", url="https://youtu.be/dQw4w9WgXcQ")
    assert remote.sent == [("link", "https://youtu.be/dQw4w9WgXcQ")]


@pytest.mark.parametrize(
    "url",
    [
        "https://evil.example/video-1_2",
        "javascript:alert(1)",
        "https://user@vk.com/video-1_2",
        "https://vk.com:8443/video-1_2",
        "https://vk.com.evil.com/video-1_2",
        "https://vk.com/video-1_2 x",
        "https://vk.com/video-1_2\nx",
        "ftp://vk.com/video-1_2",
        "https://vk.com/feed",
        "https://vk.com/video/../away.php?to=https%3A%2F%2Fevil.example",
        "https://vk.com/video/%2e%2e/away.php",
        "https://vk.com/video/%2E./away.php",
        "https://vk.com/video/.%2E/away.php",
        "https://vkvideo.ru/feed",
        "https://youtu.be/x",
    ],
)
async def test_vk_video_link_checked(rig, url):
    remote, _, server = rig
    with pytest.raises(ToolError, match=VK_ONLY_LINKS):
        await server.call_tool("vk_video", {"url": url})
    assert remote.sent == []


async def test_vk_video_plain_id_still_passes(rig):
    remote, _, server = rig
    await call(server, "vk_video", url="https://vk.com/video-123_456")
    assert "vk.com%2Fvideo-123_456" in remote.sent[0][1]


async def test_vk_video_link_opens_in_vk_app(rig):
    remote, _, server = rig
    await call(server, "vk_video", url="https://VK.com/video-1_2?t=5")
    assert remote.sent == [
        ("link", f"tvbridge://open?app={VK_PKG}&url=https%3A%2F%2Fvk.com%2Fvideo-1_2%3Ft%3D5")
    ]
    remote.sent.clear()
    await call(server, "vk_video", url="https://vkvideo.ru/video/@club1")
    assert remote.sent[0][1].startswith(f"tvbridge://open?app={VK_PKG}&url=https%3A%2F%2Fvkvideo.ru%2Fvideo")


async def test_vk_video_query_opens_the_search_screen(rig):
    remote, _, server = rig
    out = await call(server, "vk_video", query="котики & собаки")
    assert remote.sent == [("link", "vkvideo://video/search")]
    assert out["note"] == VK_SEARCH_OPENED
    assert "микрофона" in out["note"]


async def test_vk_video_without_bridge_or_app_uses_plain_link(tmp_path):
    for cfg_over, bridge in (({}, FakeBridge(connected=False)), ({"vk_app": ""}, FakeBridge())):
        remote = FakeRemote()
        server = build_server(Tv(make_cfg(tmp_path, **cfg_over), remote, bridge))
        await call(server, "vk_video", query="cats")
        assert remote.sent == [("link", "vkvideo://video/search")]
        remote.sent.clear()
        await call(server, "vk_video", url="https://vk.com/video-1_2")
        assert remote.sent == [("link", "https://vk.com/video-1_2")]


async def test_vk_video_one_of(rig):
    remote, _, server = rig
    for args in ({}, {"query": "a", "url": "https://vk.com/video-1_2"}, {"query": "  "}):
        with pytest.raises(ToolError, match=VK_ONE_OF):
            await server.call_tool("vk_video", args)
    assert remote.sent == []


async def test_vk_video_description_and_annotations(rig):
    _, _, server = rig
    tool = next(t for t in await server.list_tools() if t.name == "vk_video")
    assert "VK Video" in tool.description and "VK" in tool.description
    assert "dictates" in tool.description
    assert tool.annotations.read_only_hint is False and tool.annotations.destructive_hint is False
    yt = next(t for t in await server.list_tools() if t.name == "youtube")
    assert "SmartTube" in yt.description


async def test_server_instructions_say_which_app_for_what(rig):
    _, _, server = rig
    text = server.instructions
    assert "lampa_play" in text and "Lampa" in text
    assert "youtube" in text and "SmartTube" in text
    assert "vk_video" in text and "VK" in text and "dictates" in text


def test_lampa_start_wait_covers_cold_start():
    # cold start of Lampa measured at 12-17 s on the stick; a shorter wait breaks lampa_* after a restart
    assert tv_mod.LAMPA_START_S >= 15.0
