"""The HTTP side: MCP over Streamable HTTP at /mcp behind a bearer token, /health, and serving."""

from __future__ import annotations

import asyncio
import contextlib
import hmac
import logging
from collections.abc import AsyncIterator

import uvicorn
from mcp.server.mcpserver import MCPServer
from mcp.server.transport_security import TransportSecuritySettings
from starlette.applications import Starlette
from starlette.datastructures import Headers
from starlette.requests import Request
from starlette.responses import PlainTextResponse, Response
from starlette.types import ASGIApp, Receive, Scope, Send

from .bridge import BridgeClient
from .config import Config
from .errors import NEED_PAIR_REMOTE, TvError
from .remote import RemoteLink
from .tools import build_server
from .tv import Tv

log = logging.getLogger(__name__)

MCP_PATH = "/mcp"
OPEN_PATHS = frozenset({"/health"})


class _BearerGate:
    """Let through only requests that carry `Authorization: Bearer <token>`, except OPEN_PATHS."""

    def __init__(self, app: ASGIApp, token: str) -> None:
        self._app = app
        self._token = token.encode()

    def _authorized(self, scope: Scope) -> bool:
        scheme, _, value = Headers(scope=scope).get("authorization", "").partition(" ")
        given = value.strip().encode("latin-1")  # Starlette decodes header bytes as latin-1
        # compare_digest runs even for a wrong scheme, so timing says nothing about the token.
        return hmac.compare_digest(given, self._token) and scheme.lower() == "bearer"

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] == "lifespan" or (scope["type"] == "http" and scope["path"] in OPEN_PATHS):
            await self._app(scope, receive, send)
            return
        if self._authorized(scope):
            await self._app(scope, receive, send)
            return
        if scope["type"] == "websocket":
            await send({"type": "websocket.close", "code": 1008})
            return
        response = PlainTextResponse("unauthorized", status_code=401, headers={"WWW-Authenticate": "Bearer"})
        await response(scope, receive, send)


def build_app(server: MCPServer, token: str) -> Starlette:
    if not token:
        raise ValueError("an empty token would let everyone in")

    @server.custom_route("/health", methods=["GET"])
    async def health(request: Request) -> Response:
        return PlainTextResponse("ok")

    app = server.streamable_http_app(
        streamable_http_path=MCP_PATH,
        # Stateless: no sessions to expire behind the gateway or to lose on a restart; all state lives in Tv.
        stateless_http=True,
        # Reached by its container name (Host: tv-mcp:8000) through the gateway; the token is the gate.
        transport_security=TransportSecuritySettings(enable_dns_rebinding_protection=False),
    )
    app.add_middleware(_BearerGate, token=token)
    return app


async def keep_remote(remote: RemoteLink, *, backoff: tuple[float, float] = (1.0, 30.0)) -> None:
    """Start the Remote link; retry anything but a pairing problem (the link retries connections itself)."""
    delay = backoff[0]
    while True:
        try:
            await remote.start()
            return
        except TvError as e:
            if str(e) == NEED_PAIR_REMOTE:
                log.warning("Remote service: %s", e)
                return
            log.warning("Remote service did not start: %s; retrying in %.0f s", e, delay)
        except Exception as e:
            # The reason is in the message too: one-off commands log without tracebacks.
            log.exception("Remote service did not start (%s: %s); retrying in %.0f s", type(e).__name__, e, delay)
        await asyncio.sleep(delay)
        delay = min(delay * 2, backoff[1])


async def keep_bridge(bridge: BridgeClient, *, backoff: tuple[float, float] = (1.0, 30.0)) -> None:
    """Run the bridge client; restart it if it crashes, unless it stopped for good (`bridge.error`).

    The client retries lost connections itself; this only covers an exception escaping run().
    """
    delay = backoff[0]
    loop = asyncio.get_running_loop()
    while True:
        started = loop.time()
        try:
            await bridge.run()
        except Exception as e:
            log.exception("bridge client crashed (%s: %s)", type(e).__name__, e)
        if bridge.error:  # needs pairing or the certificate changed: retrying cannot help
            log.warning("bridge: %s", bridge.error)
            return
        if loop.time() - started > backoff[1]:
            delay = backoff[0]  # it ran fine for a while: this is a fresh failure
        log.warning("restarting the bridge client in %.0f s", delay)
        await asyncio.sleep(delay)
        delay = min(delay * 2, backoff[1])


@contextlib.asynccontextmanager
async def running_links(remote: RemoteLink, bridge: BridgeClient) -> AsyncIterator[None]:
    """Keep the Remote link and the bridge client running in the background while inside."""
    remote_task = asyncio.create_task(keep_remote(remote))
    bridge_task = asyncio.create_task(keep_bridge(bridge))
    try:
        yield
    finally:
        remote_task.cancel()
        bridge_task.cancel()
        await asyncio.gather(remote_task, bridge_task, return_exceptions=True)
        await remote.stop()


def build_service(cfg: Config, remote: RemoteLink, bridge: BridgeClient) -> Starlette:
    """The whole server; the links start and stop with the app's lifespan."""
    if cfg.token is None:
        raise ValueError("serving needs a token: load the config with need_token=True")
    app = build_app(build_server(Tv(cfg, remote, bridge)), cfg.token)
    inner = app.router.lifespan_context

    # In the lifespan, not around uvicorn.serve(): uvicorn re-raises SIGTERM after shutting down,
    # so code after serve() would never run in a container.
    @contextlib.asynccontextmanager
    async def lifespan(a: Starlette) -> AsyncIterator[None]:
        async with running_links(remote, bridge):
            async with inner(a):
                yield

    app.router.lifespan_context = lifespan
    return app


async def serve(cfg: Config) -> None:
    remote = RemoteLink(cfg.tv_host, cfg.state_dir, cfg.client_name)
    bridge = BridgeClient(cfg.tv_host, cfg.state_dir, cfg.client_name)
    app = build_service(cfg, remote, bridge)
    await uvicorn.Server(uvicorn.Config(app, host=cfg.host, port=cfg.port, log_level="info")).serve()
