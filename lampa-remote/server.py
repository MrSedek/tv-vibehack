#!/usr/bin/env python3
"""lampa-remote: a small LAN server that sees what Lampa is playing on the TV and controls it.

The lampa-remote plugin runs inside Lampa on the TV. It reports the player state here and
long-polls for commands, so the TV only makes outgoing requests and needs no open ports.

Run (standard library only, no venv needed):
    python3 lampa-remote/server.py              # listens on 0.0.0.0:8765
    python3 lampa-remote/server.py --port 9000

In Lampa: Settings → Extensions → Add plugin → http://<this computer's IP>:8765/plugin.js

API:
    GET  /now     what is playing, JSON (see README.md)
    POST /cmd     {"cmd": "pause"}, {"cmd": "seek", "value": 1234}, {"cmd": "rewind", "value": -30} ...
                  query-string form works too: POST /cmd?cmd=rewind&value=30
                  search / open_card / nav / select / screen / find / watch / open drive Lampa's UI
                  and wait for the plugin's answer (watch up to 30 s, the rest 5 s):
                  200 {"ok", "error"?, "screen"?, "data"?}, 409 plugin not connected,
                  504 plugin did not answer
    GET  /screen  what Lampa shows now (same as POST /cmd {"cmd": "screen"})
    GET  /        remote control page for a phone
Used by the plugin:
    GET  /plugin.js            the plugin, with this server's address filled in
    POST /state                the plugin reports player state (JSON body)
    GET  /poll?timeout=25      the plugin waits for commands (long poll)
    POST /result               the plugin answers a UI command: {"id", "ok", "error"?, "screen"?}
"""
import argparse
import json
import os
import re
import socket
import threading
import time
import uuid
from collections import deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_PORT = 8765
MAX_POLL_S = 30.0
CONNECTED_GRACE_S = 10.0  # TV counts as connected this long after its last poll ended
MAX_BODY = 64 * 1024
UI_WAIT_S = 5.0  # how long a UI command waits for the plugin's answer
WATCH_WAIT_S = 30.0  # watch finds the title, opens it and starts the player: it takes longer

# command -> what "value" must be: None (no value), "seconds" (>= 0), "delta" (non-zero)
COMMANDS = {
    "play": None,
    "pause": None,
    "playpause": None,
    "seek": "seconds",
    "rewind": "delta",
    "next": None,
    "prev": None,
    "close": None,
}
# commands the plugin carries out in Lampa's UI and answers with POST /result
UI_COMMANDS = {"search", "open_card", "nav", "select", "screen", "find", "watch", "open"}
SECTIONS = ("history", "bookmarks", "likes", "later", "main", "movies", "series")
CARD_TYPES = ("movie", "tv")
NAV_DIRS = ("up", "down", "left", "right", "enter", "back")
MAX_TEXT = 200


class Hub:
    """Shared state between the TV (plugin) and the clients (API, phone page)."""

    def __init__(self):
        self._cv = threading.Condition()
        self._state = {"active": False}
        self._state_at = None
        self._commands = deque()
        self._pollers = 0
        self._last_poll = None
        self._waiting = set()  # ids of UI commands somebody waits for
        self._results = {}

    def set_state(self, state):
        with self._cv:
            self._state = state
            self._state_at = time.time()

    def now(self):
        with self._cv:
            out = dict(self._state)
            connected = self._pollers > 0 or (
                self._last_poll is not None and time.time() - self._last_poll < CONNECTED_GRACE_S
            )
            out["tv_connected"] = connected
            out["updated_ago"] = None if self._state_at is None else round(time.time() - self._state_at, 1)
            return out

    def push(self, command):
        with self._cv:
            if "id" in command:
                self._waiting.add(command["id"])
            self._commands.append(command)
            self._cv.notify_all()

    def wait_result(self, cid, timeout):
        """Wait for the plugin's answer to command `cid`. Returns the result dict or None on timeout."""
        with self._cv:
            self._cv.wait_for(lambda: cid in self._results, timeout=timeout)
            self._waiting.discard(cid)
            return self._results.pop(cid, None)

    def put_result(self, result):
        """Store the plugin's answer; answers nobody waits for (late, unknown id) are dropped."""
        with self._cv:
            cid = result.get("id")
            if isinstance(cid, str) and cid in self._waiting:
                self._results[cid] = {k: v for k, v in result.items() if k != "id"}
                self._cv.notify_all()

    def drop(self, cid):
        """Remove a command the plugin has not picked up yet. Returns True if it was still queued."""
        with self._cv:
            self._waiting.discard(cid)
            self._results.pop(cid, None)
            for command in self._commands:
                if command.get("id") == cid:
                    self._commands.remove(command)
                    return True
            return False

    def take(self, timeout):
        with self._cv:
            self._pollers += 1
            try:
                self._cv.wait_for(lambda: self._commands, timeout=timeout)
                out = list(self._commands)
                self._commands.clear()
                return out
            finally:
                self._pollers -= 1
                self._last_poll = time.time()


def _text(data, field):
    """A string field, trimmed, 1..MAX_TEXT characters. Returns (value, None) or (None, error)."""
    value = data.get(field)
    if not isinstance(value, str) or not 1 <= len(value.strip()) <= MAX_TEXT:
        return None, "%s must be a string of 1-%d characters" % (field, MAX_TEXT)
    return value.strip(), None


def _int(data, field, low, high):
    value = data.get(field)
    if isinstance(value, bool) or not isinstance(value, int) or not low <= value <= high:
        return None, "%s must be an integer from %d to %d" % (field, low, high)
    return value, None


def parse_ui_command(data):
    cmd = data["cmd"]
    if cmd == "screen":
        return {"cmd": cmd}, None
    if cmd == "search":
        query, error = _text(data, "query")
        return ({"cmd": cmd, "query": query}, None) if not error else (None, error)
    if cmd == "find":
        query, error = _text(data, "query")
        return ({"cmd": cmd, "query": query}, None) if not error else (None, error)
    if cmd == "open":
        if data.get("section") not in SECTIONS:
            return None, "section must be one of: %s" % ", ".join(SECTIONS)
        return {"cmd": cmd, "section": data["section"]}, None
    if cmd in ("open_card", "watch"):
        cid, error = _int(data, "id", 1, 10**9)
        if error:
            return None, error
        if data.get("type") not in CARD_TYPES:
            return None, "type must be one of: %s" % ", ".join(CARD_TYPES)
        return {"cmd": cmd, "id": cid, "type": data["type"]}, None
    if cmd == "nav":
        if data.get("dir") not in NAV_DIRS:
            return None, "dir must be one of: %s" % ", ".join(NAV_DIRS)
        return {"cmd": cmd, "dir": data["dir"]}, None
    # select: exactly one of text / index
    if ("text" in data) == ("index" in data):
        return None, "select needs exactly one of text or index"
    if "text" in data:
        text, error = _text(data, "text")
        return ({"cmd": cmd, "text": text}, None) if not error else (None, error)
    index, error = _int(data, "index", 0, 499)
    return ({"cmd": cmd, "index": index}, None) if not error else (None, error)


def parse_command(data):
    """Validate a command dict. Returns (command, None) or (None, error message)."""
    if not isinstance(data, dict):
        return None, "expected a JSON object"
    cmd = data.get("cmd")
    if cmd in UI_COMMANDS:
        return parse_ui_command(data)
    if cmd not in COMMANDS:
        return None, "unknown cmd %r, expected one of: %s" % (cmd, ", ".join(list(COMMANDS) + sorted(UI_COMMANDS)))
    kind = COMMANDS[cmd]
    if kind is None:
        return {"cmd": cmd}, None
    try:
        value = float(data.get("value"))
    except (TypeError, ValueError):
        return None, "%s needs a numeric value (seconds)" % cmd
    if value != value or value in (float("inf"), float("-inf")):
        return None, "%s needs a finite value" % cmd
    if kind == "seconds" and value < 0:
        return None, "seek value must be >= 0 seconds"
    if kind == "delta" and value == 0:
        return None, "rewind value must be non-zero seconds (negative = back)"
    return {"cmd": cmd, "value": value}, None


def read_static(name):
    with open(os.path.join(HERE, name), "rb") as f:
        return f.read()


HOST_RE = re.compile(r"^[A-Za-z0-9.\-]+(:\d{1,5})?$|^\[[0-9A-Fa-f:.]+\](:\d{1,5})?$")


class Handler(BaseHTTPRequestHandler):
    server_version = "lampa-remote/1"
    hub = None  # set in make_server

    # -- helpers ---------------------------------------------------------------
    def _send(self, code, body, ctype="application/json; charset=utf-8"):
        if isinstance(body, (dict, list)):
            body = json.dumps(body, ensure_ascii=False).encode("utf-8")
        elif isinstance(body, str):
            body = body.encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Access-Control-Allow-Origin", "*")
        self.end_headers()
        self.wfile.write(body)

    def _body(self):
        if "chunked" in (self.headers.get("Transfer-Encoding") or "").lower():
            raise ValueError("chunked bodies are not supported, send Content-Length")
        length = int(self.headers.get("Content-Length") or 0)
        if length > MAX_BODY:
            raise ValueError("body too large")
        return self.rfile.read(length) if length else b""

    def _json_body(self):
        raw = self._body()
        if not raw.strip():
            return {}
        return json.loads(raw.decode("utf-8"))

    def _base_url(self):
        # The Host header goes into a JS string literal, so only plain host[:port] is taken.
        host = self.headers.get("Host") or ""
        if not HOST_RE.match(host):
            addr, port = self.server.server_address[:2]
            host = "%s:%d" % (addr, port)
        return "http://" + host

    def _run_command(self, command):
        """Send a command to the plugin. UI commands wait for its answer (see UI_WAIT_S)."""
        if command["cmd"] not in UI_COMMANDS:
            self.hub.push(command)
            print("command: %s" % json.dumps(command, ensure_ascii=False), flush=True)
            self._send(200, {"ok": True, "command": command, "tv_connected": self.hub.now()["tv_connected"]})
            return
        if not self.hub.now()["tv_connected"]:
            self._send(409, {"ok": False, "error": "plugin not connected"})
            return
        if command["cmd"] in ("open_card", "watch"):
            # `id` on the wire to the plugin is the answer id, so the TMDB id travels as `card`
            command = {"cmd": command["cmd"], "card": command["id"], "type": command["type"]}
        command = dict(command, id=uuid.uuid4().hex[:12])
        self.hub.push(command)
        print("command: %s" % json.dumps(command, ensure_ascii=False), flush=True)
        result = self.hub.wait_result(command["id"], WATCH_WAIT_S if command["cmd"] == "watch" else UI_WAIT_S)
        if result is None:
            self.hub.drop(command["id"])
            self._send(504, {"ok": False, "error": "plugin did not answer"})
        else:
            self._send(200, result)

    def log_message(self, fmt, *args):  # keep the console for meaningful events only
        pass

    # -- routes ----------------------------------------------------------------
    def do_OPTIONS(self):
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type")
        self.send_header("Access-Control-Max-Age", "86400")
        self.end_headers()

    def do_GET(self):
        url = urlsplit(self.path)
        query = parse_qs(url.query)
        if url.path == "/now":
            self._send(200, self.hub.now())
        elif url.path == "/poll":
            try:
                timeout = float(query.get("timeout", ["25"])[0])
            except ValueError:
                timeout = 25.0
            timeout = max(0.0, min(timeout, MAX_POLL_S))
            self._send(200, {"commands": self.hub.take(timeout)})
        elif url.path == "/screen":
            self._run_command({"cmd": "screen"})
        elif url.path == "/plugin.js":
            js = read_static("plugin.js").decode("utf-8").replace("__LAMPA_REMOTE_BASE__", self._base_url())
            self._send(200, js, "application/javascript; charset=utf-8")
        elif url.path in ("/", "/index.html"):
            self._send(200, read_static("index.html"), "text/html; charset=utf-8")
        else:
            self._send(404, {"error": "not found"})

    def do_POST(self):
        url = urlsplit(self.path)
        try:
            if url.path == "/state":
                state = self._json_body()
                if not isinstance(state, dict):
                    raise ValueError("state must be a JSON object")
                before = self.hub.now()
                self.hub.set_state(state)
                self._log_state_change(before, state)
                self._send(200, {"ok": True})
            elif url.path == "/cmd":
                body = self._json_body()
                if isinstance(body, dict):
                    data = {k: v[0] for k, v in parse_qs(url.query).items()}
                    data.update(body)
                else:
                    data = body
                command, error = parse_command(data)
                if error:
                    self._send(400, {"ok": False, "error": error})
                    return
                self._run_command(command)
            elif url.path == "/result":
                result = self._json_body()
                if not isinstance(result, dict):
                    raise ValueError("result must be a JSON object")
                self.hub.put_result(result)
                self._send(200, {"ok": True})
            else:
                self._send(404, {"error": "not found"})
        except (ValueError, UnicodeDecodeError) as e:
            self._send(400, {"ok": False, "error": "bad request: %s" % e})

    @staticmethod
    def _log_state_change(before, after):
        def label(s):
            if not s.get("active"):
                return "nothing playing"
            return s.get("display") or s.get("title") or "untitled"

        if label(before) != label(after) or before.get("active") != after.get("active"):
            print("now: %s" % label(after), flush=True)


def make_server(host="0.0.0.0", port=DEFAULT_PORT):
    handler = type("BoundHandler", (Handler,), {"hub": Hub()})
    server = ThreadingHTTPServer((host, port), handler)
    server.daemon_threads = True
    return server


def lan_ip():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("10.255.255.255", 1))  # no packet is sent; this just picks the outgoing interface
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=DEFAULT_PORT)
    args = ap.parse_args()
    server = make_server(args.host, args.port)
    ip = lan_ip() if args.host in ("0.0.0.0", "") else args.host
    base = "http://%s:%d" % (ip, server.server_address[1])
    print("lampa-remote is running.")
    print("  Plugin URL for Lampa:  %s/plugin.js" % base)
    print("  Remote for your phone: %s/" % base)
    print("  What's playing:        curl %s/now" % base)
    print("Ctrl+C to stop.", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
