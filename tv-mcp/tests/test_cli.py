import asyncio
import json
import logging
import sys

import pytest
from androidtvremote2 import CannotConnect, ConnectionClosed, InvalidAuth

from tests.fakes import FakeBridge, FakeRemote
from tvmcp import __main__ as cli
from tvmcp.errors import (
    BRIDGE_PAIRED,
    NEED_PAIR_REMOTE,
    PAIR_ABORTED,
    PAIR_TIMEOUT,
    PAIR_WRONG_CODE,
    REMOTE_PAIRED,
    STICK_OFFLINE,
    TvError,
    state_dir_unavailable,
)


@pytest.fixture(autouse=True)
def env(monkeypatch, tmp_path):
    monkeypatch.setenv("TV_HOST", "10.0.0.5")
    monkeypatch.setenv("STATE_DIR", str(tmp_path))
    monkeypatch.delenv("MCP_TOKEN", raising=False)


def test_help(capsys):
    with pytest.raises(SystemExit) as e:
        cli.main(["--help"])
    assert e.value.code == 0
    out = capsys.readouterr().out
    for cmd in ("serve", "pair-remote", "pair-bridge", "status"):
        assert cmd in out


def test_serve_needs_token(capsys):
    assert cli.main(["serve"]) == 1
    assert "MCP_TOKEN" in capsys.readouterr().err


def test_pair_remote_ok(monkeypatch, capsys):
    seen = {}

    async def fake_pair(host, state_dir, name, read_code):
        seen.update(host=host, name=name, code=read_code())

    monkeypatch.setattr(cli, "pair_remote", fake_pair)
    monkeypatch.setattr("builtins.input", lambda prompt="": " 1a2b3c ")
    assert cli.main(["pair-remote"]) == 0
    assert seen == {"host": "10.0.0.5", "name": "home-ai (NAS)", "code": " 1a2b3c "}
    assert REMOTE_PAIRED in capsys.readouterr().out


@pytest.mark.parametrize(
    "exc, text",
    [
        (CannotConnect("x"), STICK_OFFLINE),
        (OSError("no route"), STICK_OFFLINE),
        (InvalidAuth("bad code"), PAIR_WRONG_CODE),
        (ConnectionClosed("cancel on TV"), PAIR_ABORTED),
        (EOFError(), PAIR_ABORTED),
        (KeyboardInterrupt(), PAIR_ABORTED),
    ],
)
def test_pair_remote_errors_are_short(monkeypatch, capsys, exc, text):
    async def fake_pair(*a, **kw):
        raise exc

    monkeypatch.setattr(cli, "pair_remote", fake_pair)
    assert cli.main(["pair-remote"]) == 1
    err = capsys.readouterr().err
    assert text in err and "Traceback" not in err


def test_pair_bridge_opens_the_link_through_the_remote(monkeypatch, capsys):
    remote = FakeRemote()
    monkeypatch.setattr(cli, "RemoteLink", lambda *a, **kw: remote)

    async def fake_pair(host, state_dir, name, open_link):
        await open_link("tvbridge://pair?n=abc")

    monkeypatch.setattr(cli, "pair_bridge", fake_pair)
    assert cli.main(["pair-bridge"]) == 0
    assert remote.sent == [("link", "tvbridge://pair?n=abc")]
    assert remote.started == 1 and remote.stopped == 1
    assert BRIDGE_PAIRED in capsys.readouterr().out


def test_pair_bridge_errors_are_short(monkeypatch, capsys):
    remote = FakeRemote()
    monkeypatch.setattr(cli, "RemoteLink", lambda *a, **kw: remote)

    async def fake_pair(*a, **kw):
        raise TvError(PAIR_TIMEOUT)

    monkeypatch.setattr(cli, "pair_bridge", fake_pair)
    assert cli.main(["pair-bridge"]) == 1
    assert PAIR_TIMEOUT in capsys.readouterr().err and remote.stopped == 1

    class Unpaired(FakeRemote):
        async def start(self):
            raise TvError(NEED_PAIR_REMOTE)

    monkeypatch.setattr(cli, "RemoteLink", lambda *a, **kw: Unpaired())
    assert cli.main(["pair-bridge"]) == 1
    assert NEED_PAIR_REMOTE in capsys.readouterr().err

    offline = FakeRemote(available=False)
    monkeypatch.setattr(cli, "RemoteLink", lambda *a, **kw: offline)
    monkeypatch.setattr(cli, "REMOTE_WAIT_S", 0.05)
    assert cli.main(["pair-bridge"]) == 1
    assert STICK_OFFLINE in capsys.readouterr().err


def test_status_prints_json(monkeypatch, capsys):
    remote, bridge = FakeRemote(), FakeBridge()
    bridge.tv_on = True
    monkeypatch.setattr(cli, "RemoteLink", lambda *a, **kw: remote)
    monkeypatch.setattr(cli, "BridgeClient", lambda *a, **kw: bridge)
    monkeypatch.setattr(cli, "STATUS_SETTLE_S", 0.0)
    assert cli.main(["status"]) == 0
    st = json.loads(capsys.readouterr().out)
    assert st["tv_on"] is True and st["links"] == {"remote": True, "bridge": True}
    assert remote.stopped >= 1 and bridge.cancelled

    remote, bridge = FakeRemote(available=False), FakeBridge(connected=False)
    monkeypatch.setattr(cli, "REMOTE_WAIT_S", 0.05)
    assert cli.main(["status"]) == 1
    assert json.loads(capsys.readouterr().out)["links"] == {"remote": False, "bridge": False}


def test_state_dir_errors_are_named(monkeypatch, capsys, tmp_path):
    async def fake_pair(*a, **kw):
        raise PermissionError(13, "Permission denied", str(tmp_path / "remote-cert.pem"))

    monkeypatch.setattr(cli, "pair_remote", fake_pair)
    assert cli.main(["pair-remote"]) == 1
    err = capsys.readouterr().err
    assert state_dir_unavailable(str(tmp_path / "remote-cert.pem"), "Permission denied") in err
    assert STICK_OFFLINE not in err


def test_pair_bridge_says_when_the_remote_needs_pairing(monkeypatch, capsys):
    remote = FakeRemote(available=False)

    async def start():  # connects in the background, then the stick refuses the certificate
        remote.started += 1
        asyncio.get_running_loop().call_later(0.05, setattr, remote, "needs_pair", True)

    remote.start = start
    monkeypatch.setattr(cli, "RemoteLink", lambda *a, **kw: remote)
    assert cli.main(["pair-bridge"]) == 1
    assert NEED_PAIR_REMOTE in capsys.readouterr().err


def test_status_survives_a_crashing_remote(monkeypatch, capsys):
    class Broken(FakeRemote):
        async def start(self):
            raise PermissionError(13, "Permission denied", "/state/remote-cert.pem")

    remote, bridge = Broken(available=False), FakeBridge(connected=False)
    monkeypatch.setattr(cli, "RemoteLink", lambda *a, **kw: remote)
    monkeypatch.setattr(cli, "BridgeClient", lambda *a, **kw: bridge)
    monkeypatch.setattr(cli, "REMOTE_WAIT_S", 0.05)
    monkeypatch.setattr(cli, "STATUS_SETTLE_S", 0.0)
    assert cli.main(["status"]) == 1
    out = capsys.readouterr()
    assert json.loads(out.out)["links"] == {"remote": False, "bridge": False}
    assert "Traceback" not in out.err


def test_one_line_formatter_drops_tracebacks():
    try:
        raise OSError("boom")
    except OSError:
        record = logging.LogRecord("tvmcp", logging.ERROR, __file__, 1, "start failed", None, sys.exc_info())
    line = cli.OneLineFormatter("%(levelname)s %(message)s").format(record)
    assert line == "ERROR start failed"
    assert record.exc_info is not None  # other handlers still get the traceback
