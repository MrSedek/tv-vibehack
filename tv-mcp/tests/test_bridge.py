import asyncio
import json
import time

import pytest

from tests.fakes import FakeBridgeServer
from tvmcp.bridge import BridgeClient, pair_bridge
from tvmcp.errors import (
    BRIDGE_CERT_CHANGED,
    BRIDGE_OFFLINE,
    LAMPA_NO_ANSWER,
    LAMPA_PLUGIN_OFFLINE,
    LAMPA_SETTINGS,
    NEED_PAIR_BRIDGE,
    NOTHING_PLAYING,
    TvError,
)
from tvmcp.guard import LampaView

pytestmark = pytest.mark.anyio

BACKOFF = (0.05, 0.2)


def save_state(state_dir, server, **over):
    state_dir.mkdir(parents=True, exist_ok=True)
    st = {"id": "client-1", "token": server.token, "fingerprint": server.fingerprint}
    st.update(over)
    (state_dir / "bridge.json").write_text(json.dumps(st))


async def eventually(cond, timeout=3.0):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if cond():
            return True
        await asyncio.sleep(0.01)
    return cond()


@pytest.fixture
async def server(tmp_path):
    s = await FakeBridgeServer(tmp_path / "srv").start()
    yield s
    await s.stop()


@pytest.fixture
async def make_client(tmp_path, server):
    tasks = []

    async def make(srv=None, *, paired=True, **kw):
        srv = srv or server
        state = tmp_path / "state"
        if paired:
            save_state(state, srv)
        kw.setdefault("backoff", BACKOFF)
        kw.setdefault("ping_every", 60.0)
        c = BridgeClient("127.0.0.1", state, "tvmcp test", port=srv.port, **kw)
        tasks.append(asyncio.create_task(c.run()))
        return c

    make.tasks = tasks
    yield make
    for t in tasks:
        t.cancel()
    await asyncio.gather(*tasks, return_exceptions=True)


async def test_hello_and_initial_state(server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    assert await eventually(lambda: c.lampa is not None)
    assert server.hellos[0] == {
        "t": "hello", "v": 1, "id": "client-1", "name": "tvmcp test", "token": server.token,
    }
    assert c.now == {"t": "now", "state": "idle"} or c.now["state"] == "idle"
    assert c.tv_on is True
    assert c.shelf == [{"key": "k1", "title": "Film"}]
    assert c.lampa == LampaView(True, False)
    assert c.error is None


async def test_get_apps(server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    assert await c.get_apps() == [{"pkg": "a.b", "label": "AB"}]


async def test_ctl_returns_fresh_now(server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    now = await c.ctl("seek", ms=5000)
    assert now["state"] == "paused" and now["pos"] == 7
    assert {"t": "ctl", "a": "seek", "ms": 5000} in server.received
    assert c.now["pos"] == 7
    await c.ctl("pause")
    assert {"t": "ctl", "a": "pause"} in server.received


async def test_ctl_no_session_raises(server, make_client):
    server.ctl_reply = None
    c = await make_client()
    assert await c.wait_connected(3)
    with pytest.raises(TvError, match=NOTHING_PLAYING):
        await c.ctl("pause")


async def test_tell_tv_on(server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    await c.tell_tv_on()
    assert await eventually(lambda: {"t": "tv", "on": True} in server.received)


async def test_pings(server, make_client):
    c = await make_client(ping_every=0.05)
    assert await c.wait_connected(3)
    assert await eventually(lambda: sum(m["t"] == "ping" for m in server.received) >= 3)
    assert c.connected


async def test_lampa_op_round_trip(server, make_client):
    server.lampa_replies.append({"t": "lampa", "ok": True, "screen": {"title": "Home"}})
    c = await make_client()
    assert await c.wait_connected(3)
    r = await c.lampa_op("open_card", id=550, type="movie")
    assert r == {"ok": True, "screen": {"title": "Home"}}
    assert {"t": "lampa", "op": "open_card", "id": 550, "type": "movie"} in server.received
    server.lampa_replies.append({"t": "lampa", "ok": False, "error": "not found"})
    assert await c.lampa_op("select", text="zzz") == {"ok": False, "error": "not found"}


async def test_lampa_errors_map_to_texts(server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    server.lampa_replies.append({"t": "err", "code": "lampa_offline"})
    with pytest.raises(TvError, match=LAMPA_PLUGIN_OFFLINE):
        await c.lampa_op("screen")
    server.lampa_replies.append({"t": "err", "code": "lampa_timeout"})
    with pytest.raises(TvError, match=LAMPA_NO_ANSWER):
        await c.lampa_op("screen")
    server.lampa_replies.append({"t": "lampa", "ok": False, "error": "settings"})
    with pytest.raises(TvError, match=LAMPA_SETTINGS):
        await c.lampa_op("nav", dir="down")


async def test_lampa_op_client_timeout(server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    server.lampa_mute = True
    with pytest.raises(TvError, match=LAMPA_NO_ANSWER):
        await c.lampa_op("screen", timeout=0.1)


async def test_late_lampa_reply_is_discarded(server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    server.lampa_delay = 0.3
    server.lampa_replies.append({"t": "lampa", "ok": True, "screen": {"title": "STALE"}})
    with pytest.raises(TvError, match=LAMPA_NO_ANSWER):
        await c.lampa_op("nav", dir="down", timeout=0.1)
    server.lampa_delay = 0.0
    server.lampa_replies.append({"t": "lampa", "ok": True, "screen": {"title": "FRESH"}})
    r = await c.lampa_op("screen")
    assert r["screen"]["title"] == "FRESH"


async def test_reply_to_a_cancelled_request_is_discarded(server, make_client):
    """A caller cancelled mid-request (the MCP call was dropped): its reply must not answer the next."""
    c = await make_client()
    assert await c.wait_connected(3)
    server.lampa_delay = 0.3
    server.lampa_replies.append({"t": "lampa", "ok": True, "screen": {"title": "STALE"}})
    first = asyncio.create_task(c.lampa_op("nav", dir="down"))
    await asyncio.sleep(0.1)
    first.cancel()
    await asyncio.gather(first, return_exceptions=True)
    server.lampa_delay = 0.0
    server.lampa_replies.append({"t": "lampa", "ok": True, "screen": {"title": "FRESH"}})
    r = await c.lampa_op("screen")
    assert r["screen"]["title"] == "FRESH"


async def test_now_records_when_it_came(server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    assert await eventually(lambda: c.now_at is not None)
    before = time.monotonic()
    await server.push({"t": "now", "state": "playing", "app": "x", "pos": 5, "dur": 10, "speed": 1.0})
    assert await eventually(lambda: c.now.get("pos") == 5)
    assert before <= c.now_at <= time.monotonic()


async def test_concurrent_lampa_ops_get_own_replies(server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    server.lampa_delay = 0.05
    server.lampa_replies.extend(
        [{"t": "lampa", "ok": True, "screen": {"n": 1}}, {"t": "lampa", "ok": True, "screen": {"n": 2}}]
    )
    r1, r2 = await asyncio.gather(c.lampa_op("screen"), c.lampa_op("screen"))
    assert r1["screen"]["n"] == 1 and r2["screen"]["n"] == 2


async def test_err_fails_only_the_request_in_flight(server, make_client):
    server.apps_error = True
    c = await make_client()
    assert await c.wait_connected(3)
    with pytest.raises(TvError):
        await c.get_apps()
    server.apps_error = False
    assert await c.get_apps() == [{"pkg": "a.b", "label": "AB"}]
    assert await c.lampa_op("screen") == {"ok": True}


async def test_unexpected_line_reconnects(server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    await server.push([1, 2, 3])
    assert await eventually(lambda: len(server.hellos) >= 2)
    assert await eventually(lambda: c.connected)
    assert not make_client.tasks[0].done()


async def test_lampa_state_updates(server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    assert await eventually(lambda: c.lampa == LampaView(True, False))
    await server.push({"t": "lampa_state", "connected": True, "settings": True})
    assert await eventually(lambda: c.lampa == LampaView(True, True))
    await server.push({"t": "lampa_state", "connected": False, "settings": False})
    assert await eventually(lambda: c.lampa == LampaView(False, False))


async def test_reconnects_after_drop(server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    await server.drop_clients()
    assert await eventually(lambda: len(server.hellos) >= 2)
    assert await eventually(lambda: c.connected)
    assert c.error is None
    assert await c.get_apps()


async def test_disconnect_fails_pending_and_clears_state(server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    assert await eventually(lambda: c.lampa is not None)
    server.silent = True
    await server.stop()
    assert await eventually(lambda: not c.connected)
    assert c.lampa is None and c.now is None and c.now_at is None
    with pytest.raises(TvError, match=BRIDGE_OFFLINE):
        await c.get_apps()


async def test_fingerprint_change_stops(tmp_path, server, make_client):
    c = await make_client()
    assert await c.wait_connected(3)
    port = server.port
    await server.stop()
    new = await FakeBridgeServer(tmp_path / "srv2", port=port).start()
    try:
        assert await eventually(lambda: c.error == BRIDGE_CERT_CHANGED, 3)
        task = make_client.tasks[0]
        assert await eventually(task.done)
        assert not c.connected
        assert new.hellos == []   # the fingerprint is checked before hello
    finally:
        await new.stop()


async def test_not_paired(server, make_client):
    c = await make_client(paired=False)
    task = make_client.tasks[0]
    assert await eventually(task.done)
    assert c.error == NEED_PAIR_BRIDGE
    assert not await c.wait_connected(0.1)
    assert server.hellos == []


async def test_unauthorized_means_pair_again(server, make_client):
    server.refuse_token = True
    c = await make_client()
    assert await eventually(lambda: c.error == NEED_PAIR_BRIDGE)
    assert await eventually(make_client.tasks[0].done)


async def test_pair_bridge(tmp_path, server):
    state = tmp_path / "pair-state"
    links = []

    async def open_link(link: str) -> None:
        links.append(link)
        await server.complete_pairing(link.split("n=")[1])

    await pair_bridge("127.0.0.1", state, "tvmcp test", open_link, port=server.port, timeout=3)
    assert links == ["tvbridge://pair?n=n0nce"]
    st = json.loads((state / "bridge.json").read_text())
    assert st["token"] == server.token
    assert st["fingerprint"] == server.fingerprint
    assert st["id"]
    assert "token" not in server.hellos[0]
    assert server.hellos[0]["v"] == 1


async def test_pair_bridge_times_out(tmp_path, server):
    async def open_link(link: str) -> None:
        pass

    with pytest.raises(TvError):
        await pair_bridge("127.0.0.1", tmp_path / "s", "n", open_link, port=server.port, timeout=0.2)
    assert not (tmp_path / "s" / "bridge.json").exists() or "token" not in json.loads(
        (tmp_path / "s" / "bridge.json").read_text()
    )


async def test_requests_when_offline_fail_fast(tmp_path):
    c = BridgeClient("127.0.0.1", tmp_path, "x", port=1, backoff=BACKOFF)
    t0 = time.monotonic()
    for call in (c.get_apps(), c.ctl("pause"), c.tell_tv_on(), c.lampa_op("screen")):
        with pytest.raises(TvError, match=BRIDGE_OFFLINE):
            await call
    assert time.monotonic() - t0 < 0.5


async def test_run_can_be_started_again(tmp_path, server, make_client):
    """A second run() (after the first ended) waits for its own connection, not the old stop."""
    c = await make_client(paired=False)
    await asyncio.wait_for(make_client.tasks[0], 3)  # not paired: run() ends with an error
    assert c.error == NEED_PAIR_BRIDGE and not await c.wait_connected(0.1)
    save_state(tmp_path / "state", server)
    c.error = None
    make_client.tasks.append(asyncio.create_task(c.run()))
    await asyncio.sleep(0)
    assert await c.wait_connected(3)
