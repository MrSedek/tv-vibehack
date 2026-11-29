"""Command line: serve, pair with the stick, print its status."""

from __future__ import annotations

import argparse
import asyncio
import json
import logging
import os
import sys
from pathlib import Path

from androidtvremote2 import CannotConnect, ConnectionClosed, InvalidAuth

from .app import running_links, serve
from .bridge import BridgeClient, pair_bridge
from .config import Config, load_config
from .errors import (
    BRIDGE_PAIRED,
    NEED_PAIR_REMOTE,
    PAIR_ABORTED,
    PAIR_CODE_PROMPT,
    PAIR_FAILED,
    PAIR_WRONG_CODE,
    QR_BAD_URL,
    QR_NEED_TOKEN,
    QR_NEED_URL,
    QR_WARNING,
    REMOTE_PAIRED,
    STICK_OFFLINE,
    TvError,
    state_dir_unavailable,
)
from .qr import render, tolk_link
from .remote import RemoteLink, pair_remote
from .tv import Tv

log = logging.getLogger("tvmcp")

REMOTE_WAIT_S = 10.0  # how long a one-off command waits for the Remote link
STATUS_SETTLE_S = 0.5  # after connecting, the bridge pushes its state right away
LOG_FORMAT = "%(asctime)s %(levelname)s %(name)s: %(message)s"


class OneLineFormatter(logging.Formatter):
    """Log records without tracebacks: one-off commands print short lines, not stack dumps."""

    def format(self, record: logging.LogRecord) -> str:
        bare = logging.makeLogRecord({**record.__dict__, "exc_info": None, "exc_text": None, "stack_info": None})
        return super().format(bare)


def _read_code() -> str:
    return input(PAIR_CODE_PROMPT)


async def _wait_available(remote: RemoteLink, timeout: float) -> bool:
    loop = asyncio.get_running_loop()
    deadline = loop.time() + timeout
    while not remote.available and not remote.needs_pair and loop.time() < deadline:
        await asyncio.sleep(0.05)
    return remote.available


async def _pair_remote(cfg: Config) -> int:
    await pair_remote(cfg.tv_host, cfg.state_dir, cfg.client_name, _read_code)
    print(REMOTE_PAIRED)
    return 0


async def _pair_bridge(cfg: Config) -> int:
    remote = RemoteLink(cfg.tv_host, cfg.state_dir, cfg.client_name)
    try:
        await remote.start()
        if not await _wait_available(remote, REMOTE_WAIT_S):
            raise TvError(NEED_PAIR_REMOTE if remote.needs_pair else STICK_OFFLINE)

        async def open_link(link: str) -> None:
            remote.open_link(link)

        await pair_bridge(cfg.tv_host, cfg.state_dir, cfg.client_name, open_link)
    finally:
        await remote.stop()
    print(BRIDGE_PAIRED)
    return 0


async def _status(cfg: Config) -> int:
    remote = RemoteLink(cfg.tv_host, cfg.state_dir, cfg.client_name)
    bridge = BridgeClient(cfg.tv_host, cfg.state_dir, cfg.client_name)
    async with running_links(remote, bridge):
        await asyncio.gather(bridge.wait_connected(REMOTE_WAIT_S), _wait_available(remote, REMOTE_WAIT_S))
        await asyncio.sleep(STATUS_SETTLE_S)
        st = await Tv(cfg, remote, bridge).status()
    print(json.dumps(st, ensure_ascii=False, indent=2))
    return 0 if all(st["links"].values()) else 1


def _short(e: BaseException, state_dir: Path) -> str:
    """A one-line message for a failure of a one-off command."""
    if isinstance(e, TvError):
        return str(e)
    # A file error is about our state directory, not the network (socket errors carry no file name).
    if isinstance(e, OSError) and (e.filename is not None or isinstance(e, PermissionError)):
        return state_dir_unavailable(str(e.filename or state_dir), e.strerror or str(e))
    if isinstance(e, InvalidAuth):
        return PAIR_WRONG_CODE
    if isinstance(e, (ConnectionClosed, EOFError, KeyboardInterrupt)):
        return PAIR_ABORTED
    if isinstance(e, (CannotConnect, OSError, asyncio.TimeoutError)):
        return STICK_OFFLINE
    return f"{PAIR_FAILED}: {type(e).__name__}: {e}"


def _qr(url: str | None, name: str) -> int:
    token = (os.environ.get("MCP_TOKEN") or "").strip()
    address = (url or os.environ.get("PUBLIC_URL") or "").strip()
    error = (
        QR_NEED_TOKEN if not token
        else QR_NEED_URL if not address
        else QR_BAD_URL if not address.startswith(("https://", "http://"))
        else None
    )
    if error:
        print(error, file=sys.stderr)
        return 2
    print(render(tolk_link(address, name, token)))
    print(QR_WARNING)
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="tvmcp", description="MCP server that drives an Android TV stick.")
    sub = parser.add_subparsers(dest="command", required=True, metavar="command")
    sub.add_parser("serve", help="run the MCP server (needs MCP_TOKEN)")
    sub.add_parser("pair-remote", help="pair with the stick's Remote service: type the code shown on the TV")
    sub.add_parser("pair-bridge", help="pair with the bridge app: the TV opens a link to confirm")
    sub.add_parser("status", help="print what the stick reports; exit 1 if a link is down")
    qr = sub.add_parser("qr", help="print a QR code for the Tolk app (needs MCP_TOKEN and a URL, not TV_HOST)")
    qr.add_argument("--url", help="public address of /mcp (default: PUBLIC_URL)")
    qr.add_argument("--name", default="ТВ", help="server name in Tolk (default: ТВ)")
    args = parser.parse_args(argv)
    if args.command == "qr":
        return _qr(args.url, args.name)

    serving = args.command == "serve"
    handler = logging.StreamHandler()
    handler.setFormatter(logging.Formatter(LOG_FORMAT) if serving else OneLineFormatter(LOG_FORMAT))
    logging.basicConfig(level=logging.INFO if serving else logging.WARNING, handlers=[handler])
    try:
        cfg = load_config(os.environ, need_token=serving)
    except TvError as e:
        print(e, file=sys.stderr)
        return 1
    if serving:
        try:
            asyncio.run(serve(cfg))
        except KeyboardInterrupt:  # uvicorn re-raises Ctrl+C after a clean shutdown
            return 130
        return 0

    run = {"pair-remote": _pair_remote, "pair-bridge": _pair_bridge, "status": _status}[args.command]
    try:
        return asyncio.run(run(cfg))
    except (Exception, KeyboardInterrupt) as e:
        log.debug("%s failed", args.command, exc_info=True)
        print(_short(e, cfg.state_dir), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
