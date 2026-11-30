"""Server tests. Run: python3 -m unittest discover -s lampa-remote/tests"""
import json
import os
import sys
import threading
import time
import unittest
import urllib.error
import urllib.request

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import server  # noqa: E402


class ServerTest(unittest.TestCase):
    def setUp(self):
        self._ui_wait = server.UI_WAIT_S
        self._watch_wait = server.WATCH_WAIT_S
        self.srv = server.make_server("127.0.0.1", 0)
        self.base = "http://127.0.0.1:%d" % self.srv.server_address[1]
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()

    def tearDown(self):
        server.UI_WAIT_S = self._ui_wait
        server.WATCH_WAIT_S = self._watch_wait
        self.srv.shutdown()
        self.srv.server_close()

    def call(self, method, path, body=None, ctype="application/json"):
        data = None if body is None else (body if isinstance(body, bytes) else json.dumps(body).encode())
        req = urllib.request.Request(self.base + path, data=data, method=method)
        if data is not None:
            req.add_header("Content-Type", ctype)
        try:
            with urllib.request.urlopen(req, timeout=5) as r:
                return r.status, dict(r.headers), r.read()
        except urllib.error.HTTPError as e:
            return e.code, dict(e.headers), e.read()

    def json(self, method, path, body=None):
        status, _, raw = self.call(method, path, body)
        return status, json.loads(raw)

    def test_now_before_anything(self):
        status, now = self.json("GET", "/now")
        self.assertEqual(status, 200)
        self.assertEqual(now["active"], False)
        self.assertEqual(now["tv_connected"], False)
        self.assertIsNone(now["updated_ago"])

    def test_state_round_trip_with_text_plain_body(self):
        state = {"active": True, "playing": True, "display": "Фильм", "current": 5, "duration": 60}
        status, _, _ = self.call("POST", "/state", json.dumps(state, ensure_ascii=False).encode(), "text/plain;charset=UTF-8")
        self.assertEqual(status, 200)
        _, now = self.json("GET", "/now")
        self.assertEqual(now["display"], "Фильм")
        self.assertEqual(now["current"], 5)
        self.assertLess(now["updated_ago"], 5)

    def test_command_is_delivered_to_poll(self):
        status, r = self.json("POST", "/cmd", {"cmd": "seek", "value": "90"})
        self.assertEqual(status, 200)
        self.assertEqual(r["command"], {"cmd": "seek", "value": 90.0})
        _, got = self.json("GET", "/poll?timeout=1")
        self.assertEqual(got["commands"], [{"cmd": "seek", "value": 90.0}])
        _, got = self.json("GET", "/poll?timeout=0")
        self.assertEqual(got["commands"], [], "commands are delivered once")

    def test_query_string_command(self):
        status, r = self.json("POST", "/cmd?cmd=rewind&value=-30")
        self.assertEqual(status, 200)
        self.assertEqual(r["command"], {"cmd": "rewind", "value": -30.0})

    def test_long_poll_wakes_up_on_command(self):
        result = {}

        def poll():
            result["r"] = self.json("GET", "/poll?timeout=10")

        t = threading.Thread(target=poll)
        start = time.time()
        t.start()
        time.sleep(0.2)
        _, now = self.json("GET", "/now")
        self.assertTrue(now["tv_connected"], "a waiting poll counts as connected")
        self.json("POST", "/cmd", {"cmd": "pause"})
        t.join(5)
        self.assertLess(time.time() - start, 5)
        self.assertEqual(result["r"][1]["commands"], [{"cmd": "pause"}])

    def test_bad_commands(self):
        for body in ({"cmd": "explode"}, {"cmd": "seek"}, {"cmd": "seek", "value": -1},
                     {"cmd": "rewind", "value": 0}, {"cmd": "seek", "value": "nan"}, [1, 2]):
            status, r = self.json("POST", "/cmd", body)
            self.assertEqual(status, 400, body)
            self.assertFalse(r["ok"])
        status, _, _ = self.call("POST", "/cmd", b"{not json")
        self.assertEqual(status, 400)
        chunked = urllib.request.Request(self.base + "/cmd", data=iter([b'{"cmd": "pause"}']), method="POST",
                                         headers={"Transfer-Encoding": "chunked"})
        with self.assertRaises(urllib.error.HTTPError) as e:
            urllib.request.urlopen(chunked, timeout=5)
        self.assertEqual(e.exception.code, 400)
        _, got = self.json("GET", "/poll?timeout=0")
        self.assertEqual(got["commands"], [], "rejected commands are not queued")

    def test_cors(self):
        status, headers, _ = self.call("OPTIONS", "/state")
        self.assertEqual(status, 204)
        self.assertEqual(headers["Access-Control-Allow-Origin"], "*")
        _, headers, _ = self.call("GET", "/now")
        self.assertEqual(headers["Access-Control-Allow-Origin"], "*")

    def test_plugin_gets_base_url_from_host_header(self):
        req = urllib.request.Request(self.base + "/plugin.js", headers={"Host": "nas.local:8765"})
        with urllib.request.urlopen(req, timeout=5) as r:
            js = r.read().decode()
            self.assertIn("javascript", r.headers["Content-Type"])
        self.assertIn("'http://nas.local:8765'", js)
        # A Host that isn't plain host[:port] never reaches the JS string.
        req = urllib.request.Request(self.base + "/plugin.js", headers={"Host": "x';alert(1);'"})
        with urllib.request.urlopen(req, timeout=5) as r:
            js = r.read().decode()
        self.assertNotIn("alert", js)
        self.assertIn("'%s'" % self.base, js)

    def test_remote_page_and_404(self):
        status, headers, body = self.call("GET", "/")
        self.assertEqual(status, 200)
        self.assertIn("text/html", headers["Content-Type"])
        self.assertIn(b"/cmd", body)
        status, _, _ = self.call("GET", "/nope")
        self.assertEqual(status, 404)

    # -- commands that wait for the plugin's answer ----------------------------
    def plugin_answers(self, result, polled):
        """Play the plugin: long-poll for one command, record it, answer it. Returns the thread."""
        def run():
            _, got = self.json("GET", "/poll?timeout=5")
            cmd = got["commands"][0]
            polled.append(cmd)
            self.json("POST", "/result", dict(result, id=cmd["id"]))

        t = threading.Thread(target=run)
        t.start()
        deadline = time.time() + 5
        while not self.json("GET", "/now")[1]["tv_connected"]:  # wait until the poll is registered
            self.assertLess(time.time(), deadline)
            time.sleep(0.01)
        return t

    def test_ui_command_waits_for_plugin_result(self):
        polled = []
        t = self.plugin_answers({"ok": True, "screen": {"activity": "search", "items": []}}, polled)
        status, r = self.json("POST", "/cmd", {"cmd": "search", "query": "Интерстеллар"})
        t.join(5)
        self.assertEqual(status, 200)
        self.assertEqual(r, {"ok": True, "screen": {"activity": "search", "items": []}})
        self.assertEqual(polled[0]["cmd"], "search")
        self.assertEqual(polled[0]["query"], "Интерстеллар")
        self.assertEqual(len(polled[0]["id"]), 12)

    def test_ui_command_when_plugin_not_connected(self):
        status, r = self.json("POST", "/cmd", {"cmd": "screen"})
        self.assertEqual(status, 409)
        self.assertEqual(r, {"ok": False, "error": "plugin not connected"})

    def test_unanswered_ui_command_is_dropped(self):
        server.UI_WAIT_S = 0.3
        self.json("GET", "/poll?timeout=0")
        status, r = self.json("POST", "/cmd", {"cmd": "nav", "dir": "down"})
        self.assertEqual(status, 504)
        self.assertEqual(r["error"], "plugin did not answer")
        _, got = self.json("GET", "/poll?timeout=0")
        self.assertEqual(got["commands"], [])

    def test_screen_endpoint(self):
        polled = []
        t = self.plugin_answers({"ok": True, "screen": {"activity": None, "items": []}}, polled)
        status, r = self.json("GET", "/screen")
        t.join(5)
        self.assertEqual(status, 200)
        self.assertEqual(r["screen"], {"activity": None, "items": []})
        self.assertEqual(polled[0]["cmd"], "screen")

    def test_bad_ui_commands(self):
        for body in ({"cmd": "search", "query": ""}, {"cmd": "search", "query": "   "},
                     {"cmd": "search", "query": "x" * 201},
                     {"cmd": "open_card", "id": 0, "type": "movie"},
                     {"cmd": "open_card", "id": 5, "type": "show"},
                     {"cmd": "nav", "dir": "jump"},
                     {"cmd": "select", "text": "a", "index": 1}, {"cmd": "select"},
                     {"cmd": "select", "index": -1}):
            status, r = self.json("POST", "/cmd", body)
            self.assertEqual(status, 400, body)
            self.assertFalse(r["ok"])

    def test_search_query_unicode_round_trip(self):
        polled = []
        t = self.plugin_answers({"ok": True}, polled)
        status, _ = self.json("POST", "/cmd", {"cmd": "search", "query": "  Ганнибал «S1» & #2 + \U0001F600\nконец  "})
        t.join(5)
        self.assertEqual(status, 200)
        self.assertEqual(polled[0]["query"], "Ганнибал «S1» & #2 + \U0001F600\nконец")

    def test_settings_flag_passes_through_now(self):
        self.json("POST", "/state", {"active": False, "settings": True})
        _, now = self.json("GET", "/now")
        self.assertIs(now["settings"], True)

    def test_open_card_keeps_card_id_apart_from_answer_id(self):
        polled = []
        t = self.plugin_answers({"ok": True}, polled)
        status, _ = self.json("POST", "/cmd", {"cmd": "open_card", "id": 40008, "type": "tv"})
        t.join(5)
        self.assertEqual(status, 200)
        self.assertEqual(polled[0]["card"], 40008)
        self.assertEqual(polled[0]["type"], "tv")
        self.assertIsInstance(polled[0]["id"], str, "id is the answer id")

    def test_find_watch_open_are_checked(self):
        for body in ({"cmd": "find", "query": ""}, {"cmd": "find", "query": "  "}, {"cmd": "find"},
                     {"cmd": "find", "query": "x" * 201}, {"cmd": "find", "query": 5},
                     {"cmd": "watch", "id": 0, "type": "movie"},
                     {"cmd": "watch", "id": 10**9 + 1, "type": "movie"},
                     {"cmd": "watch", "id": True, "type": "movie"},
                     {"cmd": "watch", "id": 5, "type": "show"}, {"cmd": "watch", "id": 5},
                     {"cmd": "open", "section": "settings"}, {"cmd": "open"}):
            status, r = self.json("POST", "/cmd", body)
            self.assertEqual(status, 400, body)
            self.assertFalse(r["ok"])
        for section in ("history", "bookmarks", "likes", "later", "main", "movies", "series"):
            polled = []
            t = self.plugin_answers({"ok": True}, polled)
            status, _ = self.json("POST", "/cmd", {"cmd": "open", "section": section})
            t.join(5)
            self.assertEqual(status, 200, section)
            self.assertEqual(polled[0]["section"], section)

    def test_watch_keeps_card_id_apart_from_answer_id(self):
        polled = []
        t = self.plugin_answers({"ok": True}, polled)
        status, _ = self.json("POST", "/cmd", {"cmd": "watch", "id": 603, "type": "movie"})
        t.join(5)
        self.assertEqual(status, 200)
        self.assertEqual(polled[0]["card"], 603)
        self.assertEqual(polled[0]["type"], "movie")
        self.assertIsInstance(polled[0]["id"], str)
        self.assertNotIn("section", polled[0])

    def test_find_is_forwarded(self):
        polled = []
        t = self.plugin_answers({"ok": True}, polled)
        status, _ = self.json("POST", "/cmd", {"cmd": "find", "query": " Матрица "})
        t.join(5)
        self.assertEqual(status, 200)
        self.assertEqual((polled[0]["cmd"], polled[0]["query"]), ("find", "Матрица"))

    def test_watch_waits_longer(self):
        self.assertGreaterEqual(server.WATCH_WAIT_S, 30)
        self.assertEqual(server.UI_WAIT_S, 5.0)
        server.UI_WAIT_S = 0.3  # shorten the ordinary wait; an answer after 0.8 s misses it
        server.WATCH_WAIT_S = 3.0  # and the watch wait, still longer than the answer below
        results = {}

        def plugin(delay):
            _, got = self.json("GET", "/poll?timeout=5")
            cmd = got["commands"][0]
            time.sleep(delay)
            self.json("POST", "/result", {"id": cmd["id"], "ok": True})

        for name, body in (("watch", {"cmd": "watch", "id": 5, "type": "tv"}), ("search", {"cmd": "search", "query": "q"})):
            t = threading.Thread(target=plugin, args=(0.8,))
            t.start()
            deadline = time.time() + 5
            while not self.json("GET", "/now")[1]["tv_connected"]:
                self.assertLess(time.time(), deadline)
                time.sleep(0.01)
            results[name] = self.json("POST", "/cmd", body)[0]
            t.join(5)
        self.assertEqual(results, {"watch": 200, "search": 504})

    def test_answer_passes_data(self):
        polled = []
        data = {"items": [{"id": 1, "type": "movie", "title": "Т", "original_title": "T", "year": 1999}]}
        t = self.plugin_answers({"ok": True, "screen": {}, "data": data}, polled)
        status, r = self.json("POST", "/cmd", {"cmd": "find", "query": "T"})
        t.join(5)
        self.assertEqual(status, 200)
        self.assertEqual(r["data"], data)

    def test_late_result_is_ignored(self):
        status, r = self.json("POST", "/result", {"id": "000000000000", "ok": True})
        self.assertEqual(status, 200)
        self.assertEqual(r, {"ok": True})

    def test_result_with_unhashable_id_is_ignored(self):
        for rid in ([], {}):
            status, r = self.json("POST", "/result", {"id": rid, "ok": True})
            self.assertEqual(status, 200)
            self.assertEqual(r, {"ok": True})
        status, _ = self.json("GET", "/now")
        self.assertEqual(status, 200)


if __name__ == "__main__":
    unittest.main()
