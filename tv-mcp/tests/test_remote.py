import asyncio

import pytest
from androidtvremote2 import CannotConnect, ConnectionClosed, InvalidAuth

from tvmcp import remote as remote_mod
from tvmcp.errors import NEED_PAIR_REMOTE, STICK_OFFLINE, TvError
from tvmcp.remote import RemoteLink, pair_remote

from tests.fakes import FakeAndroidTVRemote

pytestmark = pytest.mark.anyio


def make(tmp_path, setup=None):
    made = []

    def factory(*a, **kw):
        fake = FakeAndroidTVRemote(*a, **kw)
        if setup:
            setup(fake)
        made.append(fake)
        return fake

    return RemoteLink("10.0.0.5", tmp_path, "tv-mcp", factory=factory), made


async def test_start_connects_and_keeps_reconnecting(tmp_path):
    link, made = make(tmp_path)
    await link.start()
    fake = made[0]
    assert link.available and fake.reconnecting == 1
    assert fake.host == "10.0.0.5" and fake.client_name == "tv-mcp"
    assert fake.certfile == str(tmp_path / "remote-cert.pem")
    assert fake.keyfile == str(tmp_path / "remote-key.pem")
    await link.stop()
    assert fake.disconnected


async def test_callbacks_update_fields(tmp_path):
    link, made = make(tmp_path)
    await link.start()
    fake = made[0]
    assert link.is_on is None and link.volume is None
    fake.push_is_on(True)
    fake.push_app("com.x")
    fake.push_volume({"level": 3, "max": 15, "muted": False})
    assert link.is_on is True and link.current_app == "com.x"
    assert link.volume == {"level": 3, "max": 15, "muted": False}
    fake.push_available(False)
    assert not link.available
    with pytest.raises(TvError, match=STICK_OFFLINE):
        await link.press("HOME")
    fake.push_available(True)
    assert link.available


async def test_wait_app_change(tmp_path):
    link, made = make(tmp_path)
    await link.start()
    fake = made[0]
    fake.push_app("com.a")
    waiter = asyncio.create_task(link.wait_app_change("com.a", 2))
    await asyncio.sleep(0)
    fake.push_app("com.a")  # same value: not a change
    await asyncio.sleep(0)
    assert not waiter.done()
    fake.push_app("com.b")
    assert await waiter == "com.b"
    assert await link.wait_app_change("com.b", 0.05) is None
    # an empty string is a value like any other
    waiter = asyncio.create_task(link.wait_app_change("com.b", 2))
    await asyncio.sleep(0)
    fake.push_app("")
    assert await waiter == ""
    # already different at call time
    assert await link.wait_app_change("com.zzz", 1) == ""


async def test_long_press(tmp_path, monkeypatch):
    monkeypatch.setattr(remote_mod, "LONG_PRESS_SECONDS", 0.01)
    link, made = make(tmp_path)
    await link.start()
    await link.press("DPAD_CENTER", long=True)
    await link.press("HOME")
    assert made[0].sent == [
        ("key", "DPAD_CENTER", "START_LONG"),
        ("key", "DPAD_CENTER", "END_LONG"),
        ("key", "HOME", "SHORT"),
    ]


async def test_text_and_link(tmp_path):
    link, made = make(tmp_path)
    await link.start()
    link.type_text("hi")
    link.open_link("https://youtu.be/x")
    assert made[0].sent == [("text", "hi"), ("link", "https://youtu.be/x")]


async def test_offline_errors(tmp_path, monkeypatch):
    monkeypatch.setattr(remote_mod, "RETRY_MIN", 5)
    link, made = make(tmp_path, lambda f: f.connect_results.append(CannotConnect()))
    await link.start()
    assert not link.available
    for call in (lambda: link.press("HOME"), lambda: _sync(link.type_text, "a"), lambda: _sync(link.open_link, "b")):
        with pytest.raises(TvError, match=STICK_OFFLINE):
            await call()
    await link.stop()


async def _sync(fn, arg):
    fn(arg)


async def test_need_pair_when_cert_new(tmp_path):
    link, made = make(tmp_path, lambda f: setattr(f, "new_cert", True))
    with pytest.raises(TvError, match=NEED_PAIR_REMOTE):
        await link.start()
    assert made[0].connect_calls == 0


async def test_need_pair_on_invalid_auth(tmp_path):
    link, made = make(tmp_path, lambda f: f.connect_results.append(InvalidAuth()))
    with pytest.raises(TvError, match=NEED_PAIR_REMOTE):
        await link.start()


async def test_cannot_connect_then_success(tmp_path, monkeypatch):
    monkeypatch.setattr(remote_mod, "RETRY_MIN", 0.01)
    monkeypatch.setattr(remote_mod, "RETRY_MAX", 0.02)
    link, made = make(tmp_path, lambda f: f.connect_results.extend([CannotConnect(), CannotConnect()]))
    await link.start()
    assert not link.available
    for _ in range(100):
        if link.available:
            break
        await asyncio.sleep(0.01)
    assert link.available
    assert made[0].connect_calls == 3 and made[0].reconnecting == 1
    await link.press("HOME")
    await link.stop()


async def test_stop_cancels_retry(tmp_path, monkeypatch):
    monkeypatch.setattr(remote_mod, "RETRY_MIN", 0.01)
    link, made = make(tmp_path, lambda f: f.connect_results.extend([CannotConnect()] * 1000))
    await link.start()
    await asyncio.sleep(0.05)
    await link.stop()
    calls = made[0].connect_calls
    assert calls >= 1 and made[0].disconnected
    await asyncio.sleep(0.05)
    assert made[0].connect_calls == calls


async def test_invalid_auth_callback_goes_offline_and_needs_pair(tmp_path):
    link, made = make(tmp_path)
    await link.start()
    made[0].invalid_auth_callback()
    assert not link.available
    with pytest.raises(TvError, match=NEED_PAIR_REMOTE):
        await link.press("HOME")


async def test_background_invalid_auth_needs_pair(tmp_path, monkeypatch):
    monkeypatch.setattr(remote_mod, "RETRY_MIN", 0.01)
    link, made = make(tmp_path, lambda f: f.connect_results.extend([CannotConnect(), InvalidAuth()]))
    await link.start()
    await asyncio.sleep(0.1)
    with pytest.raises(TvError, match=NEED_PAIR_REMOTE):
        await link.press("HOME")


async def test_retry_survives_unexpected_error(tmp_path, monkeypatch):
    monkeypatch.setattr(remote_mod, "RETRY_MIN", 0.01)
    monkeypatch.setattr(remote_mod, "RETRY_MAX", 0.02)
    link, made = make(tmp_path, lambda f: f.connect_results.extend([CannotConnect(), OSError("boom"), ValueError("x")]))
    await link.start()
    for _ in range(100):
        if link.available:
            break
        await asyncio.sleep(0.01)
    assert link.available and made[0].connect_calls == 4
    await link.stop()


async def test_send_connection_closed_is_stick_offline(tmp_path):
    link, made = make(tmp_path)
    await link.start()
    made[0].send_error = ConnectionClosed("gone")
    with pytest.raises(TvError, match=STICK_OFFLINE):
        await link.press("HOME")
    with pytest.raises(TvError, match=STICK_OFFLINE):
        await link.press("HOME", long=True)
    with pytest.raises(TvError, match=STICK_OFFLINE):
        link.type_text("a")
    with pytest.raises(TvError, match=STICK_OFFLINE):
        link.open_link("b")


async def test_cancelled_long_press_releases_key(tmp_path):
    link, made = make(tmp_path)
    await link.start()
    task = asyncio.create_task(link.press("DPAD_CENTER", long=True))
    await asyncio.sleep(0.05)
    task.cancel()
    with pytest.raises(asyncio.CancelledError):
        await task
    assert made[0].sent == [("key", "DPAD_CENTER", "START_LONG"), ("key", "DPAD_CENTER", "END_LONG")]


async def test_restart_does_not_orphan_retry(tmp_path, monkeypatch):
    monkeypatch.setattr(remote_mod, "RETRY_MIN", 0.01)
    link, made = make(tmp_path, lambda f: f.connect_results.extend([CannotConnect()] * 1000))
    await link.start()
    first = link._task
    await link.start()
    assert first.cancelled() and link._task is not first
    await link.stop()


async def test_start_error_paths_disconnect(tmp_path):
    link, made = make(tmp_path, lambda f: f.connect_results.append(InvalidAuth()))
    with pytest.raises(TvError):
        await link.start()
    assert made[0].disconnected


async def test_pair_remote(tmp_path):
    made = []

    def factory(*a, **kw):
        fake = FakeAndroidTVRemote(*a, **kw)
        fake.connect_results.append(InvalidAuth())
        made.append(fake)
        return fake

    await pair_remote("10.0.0.5", tmp_path, "tv-mcp", lambda: "1234", factory=factory)
    assert made[0].pairing_started and made[0].pairing_code == "1234"
    assert made[0].disconnected


async def test_pair_remote_disconnects_on_failure(tmp_path):
    def factory(*a, **kw):
        fake = FakeAndroidTVRemote(*a, **kw)
        fake.connect_results.append(InvalidAuth())
        fake.finish_error = InvalidAuth()
        made.append(fake)
        return fake

    made = []
    with pytest.raises(InvalidAuth):
        await pair_remote("10.0.0.5", tmp_path, "tv-mcp", lambda: "9", factory=factory)
    assert made[0].disconnected


async def test_pair_remote_already_paired(tmp_path):
    made = []

    def factory(*a, **kw):
        made.append(FakeAndroidTVRemote(*a, **kw))
        return made[0]

    await pair_remote("10.0.0.5", tmp_path, "tv-mcp", lambda: "0000", factory=factory)
    assert not made[0].pairing_started and made[0].disconnected


async def test_needs_pair_is_public_and_set_when_start_refuses(tmp_path):
    for setup in (lambda f: setattr(f, "new_cert", True), lambda f: f.connect_results.append(InvalidAuth())):
        link, made = make(tmp_path, setup)
        assert link.needs_pair is False
        with pytest.raises(TvError, match=NEED_PAIR_REMOTE):
            await link.start()
        assert link.needs_pair is True
        with pytest.raises(TvError, match=NEED_PAIR_REMOTE):
            await link.press("HOME")
    link, made = make(tmp_path)
    await link.start()
    assert link.needs_pair is False
    made[0].invalid_auth_callback()
    assert link.needs_pair is True
    await link.stop()
