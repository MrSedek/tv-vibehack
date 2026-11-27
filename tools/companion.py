#!/usr/bin/env python3
"""Test client for the phone companion, from a computer: plays the phone's part against the TV.

Keys, text and links go to the TV's own Android TV Remote service (protocol v2, via androidtvremote2),
the way the phone app sends them; everything else comes from the bridge's companion server (TLS, port
47321, one JSON message per line). Set TV_HOST to the TV's IP. Usage:
    companion.py pair-remote          pair with the Remote service (type the code the TV shows)
    companion.py key NAME [NAME...]   press keys, e.g. DPAD_DOWN HOME MEDIA_PLAY_PAUSE
    companion.py text STRING          type into the focused text field on the TV
    companion.py link URI             open a link on the TV, e.g. tvbridge://open?app=<package>
    companion.py pair                 pair with the bridge (after pair-remote; no code needed)
    companion.py watch [--for SEC]    print what the bridge sends
    companion.py ctl ACTION [MS]      play, pause, toggle, seek MS, skip ±MS, next, prev
    companion.py get apps|shelf       ask for the app list or the shelf
    companion.py get art ID           ask for one picture (prints its size)
    companion.py open KEY             reopen a shelf item on the TV
    companion.py open-app PACKAGE     launch an app on the TV

State (the client certificate, the bridge's fingerprint and token) lives in tools/companion-state/,
outside git.
"""
import argparse
import asyncio
import hashlib
import json
import os
import socket
import ssl
import sys
import time
import urllib.parse
import uuid

from androidtvremote2 import AndroidTVRemote, CannotConnect, ConnectionClosed, InvalidAuth

HOST = os.environ.get("TV_HOST")
STATE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "companion-state")
CLIENT_NAME = "tv-vibehack companion.py"
BRIDGE_PORT = 47321
PING_EVERY = 60


# ---- the TV's Remote service ---------------------------------------------------------------------

def remote(state_dir):
    os.makedirs(state_dir, exist_ok=True)
    return AndroidTVRemote(CLIENT_NAME, os.path.join(state_dir, "remote-cert.pem"),
                           os.path.join(state_dir, "remote-key.pem"), HOST)


async def remote_connect(state_dir):
    """A connected Remote service client; exits when this computer isn't paired yet."""
    r = remote(state_dir)
    if await r.async_generate_cert_if_missing():
        sys.exit("run pair-remote first")
    try:
        await r.async_connect()
    except InvalidAuth:
        sys.exit("run pair-remote first")
    except (CannotConnect, ConnectionClosed) as e:
        sys.exit(f"cannot reach the Remote service on {HOST}: {e}")
    return r


async def pair_remote(args):
    r = remote(args.state)
    await r.async_generate_cert_if_missing()
    try:
        await r.async_connect()
        print("already paired")
        r.disconnect()
        return
    except InvalidAuth:
        pass
    await r.async_start_pairing()
    code = input("Code on the TV: ").strip()
    await r.async_finish_pairing(code)
    print("paired with the Remote service")


async def send(state_dir, action):
    r = await remote_connect(state_dir)
    try:
        action(r)
        await asyncio.sleep(0.5)   # the library buffers; give it time to go out before closing
    finally:
        r.disconnect()


def open_link(state_dir, uri):
    asyncio.run(send(state_dir, lambda r: r.send_launch_app_command(uri)))


# ---- the bridge ----------------------------------------------------------------------------------

def load_bridge(state_dir):
    try:
        with open(os.path.join(state_dir, "bridge.json")) as f:
            return json.load(f)
    except FileNotFoundError:
        return {}


def save_bridge(state_dir, st):
    os.makedirs(state_dir, exist_ok=True)
    with open(os.path.join(state_dir, "bridge.json"), "w") as f:
        json.dump(st, f, indent=2)


class Bridge:
    """One TLS connection to the bridge. The certificate is self-signed; its fingerprint is pinned."""

    def __init__(self, pinned=None):
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        try:
            self.sock = ctx.wrap_socket(socket.create_connection((HOST, BRIDGE_PORT), timeout=10))
        except OSError as e:
            sys.exit(f"cannot reach the bridge on {HOST}:{BRIDGE_PORT}: {e}")
        self.fingerprint = hashlib.sha256(self.sock.getpeercert(binary_form=True)).hexdigest()
        if pinned and pinned != self.fingerprint:
            sys.exit("the bridge's certificate changed; run pair again")
        # Our own buffer: a file from makefile() can't be read again once a read has timed out.
        self.buf = b""

    def send(self, msg):
        self.sock.settimeout(10)
        self.sock.sendall((json.dumps(msg, ensure_ascii=False) + "\n").encode())

    def recv(self, timeout):
        """The next message, None when the bridge hung up; socket.timeout when nothing came."""
        while b"\n" not in self.buf:
            self.sock.settimeout(timeout)
            data = self.sock.recv(65536)
            if not data:
                return None
            self.buf += data
        line, self.buf = self.buf.split(b"\n", 1)
        return json.loads(line)


def hello(st):
    msg = {"t": "hello", "v": 1, "id": st["id"], "name": f"companion.py on {socket.gethostname()}"}
    if st.get("token"):
        msg["token"] = st["token"]
    return msg


def show(m):
    if m.get("t") == "art":
        m = {"t": "art", "id": m["id"], "bytes": len(m["data"]) * 3 // 4}
    elif m.get("t") == "paired":
        m = {"t": "paired", "token": m["token"][:8] + "…"}   # the whole token stays in bridge.json
    print(json.dumps(m, ensure_ascii=False), flush=True)


def connect(state_dir):
    """An authenticated connection, with the welcome, now and shelf that follow hello already read."""
    st = load_bridge(state_dir)
    if not st.get("token"):
        sys.exit("run pair first")
    b = Bridge(st["fingerprint"])
    b.send(hello(st))
    for expected in ("welcome", "now", "shelf"):
        m = b.recv(10)
        if m is None or m.get("t") == "err":
            sys.exit(f"bridge refused: {m}")
        if m.get("t") != expected:
            show(m)
    return b


def pair(args):
    st = load_bridge(args.state)
    st.setdefault("id", str(uuid.uuid4()))
    st.pop("token", None)
    b = Bridge()
    b.send(hello(st))
    m = b.recv(10)
    if not m or m.get("t") != "pair":
        sys.exit(f"expected a nonce, got {m}")
    open_link(args.state, f"tvbridge://pair?n={m['nonce']}")
    deadline = time.monotonic() + 20
    while True:
        try:
            m = b.recv(max(0.1, deadline - time.monotonic()))
        except socket.timeout:
            sys.exit("no answer from the bridge in 20 s; did the TV open the link?")
        if m is None:
            sys.exit("the bridge hung up")
        show(m)
        if m.get("t") == "paired":
            st["token"], st["fingerprint"] = m["token"], b.fingerprint
            save_bridge(args.state, st)
        if m.get("t") == "shelf":
            return


def watch(args):
    b = connect(args.state)
    end = time.monotonic() + args.seconds if args.seconds else None
    next_ping = time.monotonic() + PING_EVERY
    while end is None or time.monotonic() < end:
        wait = next_ping - time.monotonic()
        if end is not None:
            wait = min(wait, end - time.monotonic())
        try:
            m = b.recv(max(0.1, wait))
        except socket.timeout:
            if time.monotonic() >= next_ping:
                b.send({"t": "ping"})
                next_ping = time.monotonic() + PING_EVERY
            continue
        if m is None:
            sys.exit("the bridge hung up")
        show(m)


def request(args, msg):
    b = connect(args.state)
    b.send(msg)
    try:
        m = b.recv(10)
    except socket.timeout:
        sys.exit("no answer in 10 s")
    show(m)


def main():
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--state", default=STATE, help="where the certificate and tokens live")
    sub = p.add_subparsers(dest="cmd", required=True)
    sub.add_parser("pair-remote")
    sub.add_parser("key").add_argument("names", nargs="+")
    sub.add_parser("text").add_argument("text")
    sub.add_parser("link").add_argument("uri")
    sub.add_parser("pair")
    sub.add_parser("watch").add_argument("--for", dest="seconds", type=float)
    c = sub.add_parser("ctl")
    c.add_argument("action", choices=["play", "pause", "toggle", "seek", "skip", "next", "prev"])
    c.add_argument("ms", nargs="?", type=int)
    g = sub.add_parser("get")
    g.add_argument("what", choices=["apps", "shelf", "art"])
    g.add_argument("id", nargs="?")
    sub.add_parser("open").add_argument("key")
    sub.add_parser("open-app").add_argument("package")
    args = p.parse_args()
    if not HOST:
        sys.exit("Set TV_HOST to your TV's IP address, e.g.  TV_HOST=192.168.1.50 tools/companion.py pair-remote")

    if args.cmd == "pair-remote":
        asyncio.run(pair_remote(args))
    elif args.cmd == "key":
        asyncio.run(send(args.state, lambda r: [r.send_key_command(n) for n in args.names]))
    elif args.cmd == "text":
        asyncio.run(send(args.state, lambda r: r.send_text(args.text)))
    elif args.cmd == "link":
        open_link(args.state, args.uri)
    elif args.cmd == "pair":
        pair(args)
    elif args.cmd == "watch":
        watch(args)
    elif args.cmd == "ctl":
        msg = {"t": "ctl", "a": args.action}
        if args.ms is not None:
            msg["ms"] = args.ms
        request(args, msg)
    elif args.cmd == "get":
        msg = {"t": "get", "what": args.what}
        if args.what == "art":
            msg["id"] = args.id
        request(args, msg)
    elif args.cmd == "open":
        open_link(args.state, "tvbridge://open?k=" + urllib.parse.quote(args.key, safe=""))
    else:
        open_link(args.state, "tvbridge://open?app=" + args.package)


if __name__ == "__main__":
    main()
