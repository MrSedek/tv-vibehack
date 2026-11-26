# lampa-remote

See what [Lampa](https://github.com/yumata/lampa-source) is playing on the TV and control it from
a phone, a script or Home Assistant: title, episode, position, pause, seek, next episode.

Most Android video apps publish nothing to Android's media session (check with
`dumpsys media_session`), so ADB can't tell what they play. Lampa can't either, but it has a plugin
API around its built-in player. This folder is a Lampa plugin plus a tiny server:

```
TV (Lampa + plugin)  ──reports state, long-polls for commands──▶  server  ◀── phone / curl / HA
```

The TV only makes outgoing requests, so nothing has to be opened on the TV. The server is one
Python file with no dependencies; run it on anything that stays on: a NAS, a Raspberry Pi, a Mac.

## Run the server

**NAS or anything with Docker** (Synology Container Manager, Unraid, TrueNAS, Portainer...):

```bash
cd lampa-remote && docker compose up -d --build
```

**Plain Python 3.8+** (Mac, Linux, a NAS with a Python package):

```bash
python3 lampa-remote/server.py
```

It prints the plugin URL and the remote URL. In Docker the printed IP is the container's; use the
NAS's own IP instead. Pick another port with `--port`. On a Mac, allow incoming connections for
Python if the firewall asks.

## Add the plugin to Lampa

Lampa → Settings → Extensions → Add plugin →

```
http://<server-ip>:8765/plugin.js
```

Restart Lampa. "lampa-remote: пульт подключён" pops up once it reaches the server. The plugin
only works with Lampa's **built-in** player (Settings → Player → Player type); an external player
takes playback out of Lampa's hands.

If the server is down when Lampa starts, Lampa can't load the plugin; it picks it up on the next
start once the server is back. A running plugin reconnects by itself.

## Use it

Open `http://<server-ip>:8765/` on a phone: title, episode, progress bar (tap to seek),
±10/±30 s, play/pause, previous/next episode, close the player. Add it to the home screen.

### API

`GET /now`

```json
{
  "active": true,
  "playing": true,
  "title": "Серия 3",
  "display": "Название сериала — Серия 3",
  "card": {"id": 1399, "title": "Название сериала", "original_title": "Original", "year": 2011, "type": "tv"},
  "current": 754.2,
  "duration": 2710.5,
  "episode_index": 2,
  "episodes": 10,
  "tv_connected": true,
  "updated_ago": 0.4
}
```

`active` is false when the player is closed. `current` and `duration` are seconds. `card` is
Lampa's TMDB card when Lampa knows it, else `null`; `display` falls back to the player title.
`tv_connected` says whether the plugin is talking to the server right now. `episode_index`
counts from 0 and is `null` when it is unknown.

`POST /cmd` with a JSON body, or the same fields in the query string:

| Body | Does |
|---|---|
| `{"cmd": "playpause"}`, `"play"`, `"pause"` | play / pause |
| `{"cmd": "seek", "value": 1234}` | jump to 1234 s |
| `{"cmd": "rewind", "value": 30}` | +30 s (negative = back) |
| `{"cmd": "next"}`, `"prev"` | next / previous episode in the player's playlist |
| `{"cmd": "close"}` | close the player |

```bash
curl -s http://192.168.1.10:8765/now
curl -s -X POST 'http://192.168.1.10:8765/cmd?cmd=rewind&value=-30'
```

Commands sent while the player is closed are dropped by the plugin.

No authentication: anyone on your Wi-Fi can use it. Don't forward the port to the internet.

## Tests

```bash
python3 -m unittest discover -s lampa-remote/tests
node --test lampa-remote/tests/test_plugin.mjs
```

The Node test runs the real server and the real plugin inside a fake Lampa, so it covers the
protocol end to end, but not Lampa itself: the Lampa calls the plugin relies on
(`Lampa.Player.listener` `start`/`destroy`, `Lampa.PlayerVideo` `timeupdate`/`play`/`pause` and
`play()`/`pause()`/`playpause()`/`to()`/`rewind()`, `Lampa.PlayerPlaylist` `select`/`next()`/
`prev()`, `Lampa.Listener` `full`/`app`) were checked against
[lampa-source](https://github.com/yumata/lampa-source), not on a TV.
