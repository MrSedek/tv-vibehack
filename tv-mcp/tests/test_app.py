import asyncio
import json

import pytest
from starlette.testclient import TestClient

from tests.fakes import FakeBridge, FakeRemote
from tvmcp import app as app_mod
from tvmcp.app import build_app, build_service, keep_bridge, keep_remote
from tvmcp.config import load_config
from tvmcp.errors import BRIDGE_CERT_CHANGED, NEED_PAIR_REMOTE, TvError
from tvmcp.tools import build_server
from tvmcp.tv import Tv

TOKEN = "s3cret-token"
INIT = {
    "jsonrpc": "2.0",
    "id": 1,
    "method": "initialize",
    "params": {
        "protocolVersion": "2025-06-18",
        "capabilities": {},
        "clientInfo": {"name": "metamcp", "version": "1"},
    },
}
MCP_HEADERS = {
    "Accept": "application/json, text/event-stream",
    "Content-Type": "application/json",
    "Host": "tv-mcp:8000",
}


def cfg(tmp_path):
    return load_config({"TV_HOST": "10.0.0.5", "STATE_DIR": str(tmp_path), "MCP_TOKEN": TOKEN}, need_token=True)


@pytest.fixture
def client(tmp_path):
    server = build_server(Tv(cfg(tmp_path), FakeRemote(), FakeBridge()))
    with TestClient(build_app(server, TOKEN)) as c:
        yield c


def rpc_result(resp):
    """The JSON-RPC message of a Streamable HTTP reply, whether sent as JSON or as one SSE event."""
    if resp.headers["content-type"].startswith("text/event-stream"):
        data = [line[5:].strip() for line in resp.text.splitlines() if line.startswith("data:")]
        return json.loads(data[-1])
    return resp.json()


def test_health_needs_no_token(client):
    r = client.get("/health")
    assert r.status_code == 200


def test_mcp_needs_the_token(client):
    for auth in (None, "Bearer wrong", f"Basic {TOKEN}", TOKEN, "Bearer", f"Bearer {TOKEN}x"):
        headers = dict(MCP_HEADERS)
        if auth is not None:
            headers["Authorization"] = auth
        r = client.post("/mcp", json=INIT, headers=headers)
        assert r.status_code == 401, auth
    assert client.get("/anything-else").status_code == 401
    assert client.get("/health/x").status_code == 401


def test_initialize_with_token(client):
    headers = {**MCP_HEADERS, "Authorization": f"Bearer {TOKEN}"}
    r = client.post("/mcp", json=INIT, headers=headers)
    assert r.status_code == 200, r.text
    msg = rpc_result(r)
    assert msg["result"]["serverInfo"]["name"] == "tv-mcp"
    # Stateless: a later request works without a session id.
    r = client.post("/mcp", json={"jsonrpc": "2.0", "id": 2, "method": "tools/list"}, headers=headers)
    assert r.status_code == 200, r.text
    assert "tv_status" in {t["name"] for t in rpc_result(r)["result"]["tools"]}


def test_links_run_with_the_app(tmp_path):
    remote, bridge = FakeRemote(), FakeBridge()
    with TestClient(build_service(cfg(tmp_path), remote, bridge)) as c:
        assert c.get("/health").status_code == 200
        assert remote.started == 1 and bridge.runs == 1
        assert remote.stopped == 0 and not bridge.cancelled
    assert remote.stopped >= 1 and bridge.cancelled


@pytest.mark.anyio
async def test_keep_remote_retries_until_started(monkeypatch):
    attempts = []

    class Flaky(FakeRemote):
        async def start(self):
            attempts.append(1)
            if len(attempts) < 3:
                raise OSError("state dir not ready")
            await super().start()

    remote = Flaky()
    await asyncio.wait_for(keep_remote(remote, backoff=(0.01, 0.02)), 2)
    assert len(attempts) == 3 and remote.started == 1


@pytest.mark.anyio
async def test_keep_remote_gives_up_when_pairing_is_needed():
    attempts = []

    class Unpaired(FakeRemote):
        async def start(self):
            attempts.append(1)
            raise TvError(NEED_PAIR_REMOTE)

    await asyncio.wait_for(keep_remote(Unpaired(), backoff=(0.01, 0.02)), 2)
    assert len(attempts) == 1


def test_serve_binds_the_configured_address(tmp_path, monkeypatch):
    seen = {}

    class FakeServer:
        def __init__(self, config):
            seen["host"], seen["port"], seen["app"] = config.host, config.port, config.app

        async def serve(self):
            seen["served"] = True

    monkeypatch.setattr(app_mod.uvicorn, "Server", FakeServer)
    c = load_config(
        {"TV_HOST": "10.0.0.5", "STATE_DIR": str(tmp_path), "MCP_TOKEN": TOKEN, "HOST": "127.0.0.1", "PORT": "8123"},
        need_token=True,
    )
    asyncio.run(app_mod.serve(c))
    assert seen["host"] == "127.0.0.1" and seen["port"] == 8123 and seen["served"]


@pytest.mark.anyio
async def test_keep_bridge_restarts_a_crashed_client():
    bridge = FakeBridge()
    bridge.run_outcomes = [RuntimeError("boom"), ValueError("again")]
    task = asyncio.create_task(keep_bridge(bridge, backoff=(0.01, 0.02)))
    for _ in range(200):
        if bridge.runs == 3:
            break
        await asyncio.sleep(0.01)
    assert bridge.runs == 3 and not task.done()  # the third run() is the long-lived one
    task.cancel()
    await asyncio.gather(task, return_exceptions=True)
    assert bridge.cancelled


@pytest.mark.anyio
async def test_keep_bridge_stops_when_retrying_cannot_help():
    bridge = FakeBridge()
    bridge.run_outcomes = [RuntimeError("boom"), BRIDGE_CERT_CHANGED]
    await asyncio.wait_for(keep_bridge(bridge, backoff=(0.01, 0.02)), 2)
    assert bridge.runs == 2 and bridge.error == BRIDGE_CERT_CHANGED
