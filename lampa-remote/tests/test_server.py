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
        self.srv = server.make_server("127.0.0.1", 0)
        self.base = "http://127.0.0.1:%d" % self.srv.server_address[1]
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()

    def tearDown(self):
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
        self.assertEqual(headers["Access-Control-Allow-Private-Network"], "true")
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


if __name__ == "__main__":
    unittest.main()
