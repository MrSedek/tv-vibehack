#!/usr/bin/env python3
"""Test client for the phone companion, from a computer: plays the phone's part against the TV.

Keys, text and links go to the TV's own Android TV Remote service (protocol v2, via androidtvremote2),
the way the phone app sends them. Set TV_HOST to the TV's IP. Usage:
    companion.py pair-remote          pair with the Remote service (type the code the TV shows)
    companion.py key NAME [NAME...]   press keys, e.g. DPAD_DOWN HOME MEDIA_PLAY_PAUSE
    companion.py text STRING          type into the focused text field on the TV
    companion.py link URI             open a link on the TV, e.g. tvbridge://open?app=<package>

State (the client certificate) lives in tools/companion-state/, outside git.
"""
import argparse
import asyncio
import os
import sys

from androidtvremote2 import AndroidTVRemote, CannotConnect, ConnectionClosed, InvalidAuth

HOST = os.environ.get("TV_HOST")
STATE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "companion-state")
CLIENT_NAME = "tv-vibehack companion.py"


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


async def send(args, action):
    r = await remote_connect(args.state)
    try:
        action(r)
        await asyncio.sleep(0.5)   # the library buffers; give it time to go out before closing
    finally:
        r.disconnect()


def main():
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--state", default=STATE, help="where the certificate and tokens live")
    sub = p.add_subparsers(dest="cmd", required=True)
    sub.add_parser("pair-remote")
    sub.add_parser("key").add_argument("names", nargs="+")
    sub.add_parser("text").add_argument("text")
    sub.add_parser("link").add_argument("uri")
    args = p.parse_args()
    if not HOST:
        sys.exit("Set TV_HOST to your TV's IP address, e.g.  TV_HOST=192.168.1.50 tools/companion.py pair-remote")

    if args.cmd == "pair-remote":
        coro = pair_remote(args)
    elif args.cmd == "key":
        coro = send(args, lambda r: [r.send_key_command(n) for n in args.names])
    elif args.cmd == "text":
        coro = send(args, lambda r: r.send_text(args.text))
    else:
        coro = send(args, lambda r: r.send_launch_app_command(args.uri))
    asyncio.run(coro)


if __name__ == "__main__":
    main()
