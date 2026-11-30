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

## On a stick with the bridge: no server needed

The launcher's bridge app ([`launcher/bridge`](../launcher/bridge/), 1.4) speaks the same protocol
on the stick itself, on the TV's loopback only (`127.0.0.1:8765`; nothing on the network reaches
it). Add the plugin in Lampa as

```
http://127.0.0.1:8765/plugin.js
```

and remove a NAS plugin URL if you had one. The bridge serves the same `plugin.js` from this folder
(it packs it at build time), shows what Lampa plays on the phone companion and the
continue-watching shelf, and stands in for Lampa as a system media session while Lampa is in
front, so Android's media panels see the title, episode and progress and their controls reach
Lampa's player through the plugin. The phone page and the HTTP API below belong to this Python
server; the bridge has no LAN port. See the root README, "Lampa in the bridge".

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
  "title": "S1 / Серия 2",
  "display": "Ганнибал — S1 / Серия 2",
  "card": {"id": 40008, "title": "Ганнибал", "original_title": "Hannibal", "year": 2013, "type": "tv", "poster": "https://image.tmdb.org/t/p/w300/abc.jpg"},
  "season": 1,
  "episode": 2,
  "current": 754.2,
  "duration": 2602.5,
  "episode_index": 1,
  "episodes": 13,
  "debug": {"events": {"start": 1, "playlist_set": 1, "play": 1, "timeupdate": 412}, "last": "timeupdate"},
  "tv_connected": true,
  "updated_ago": 0.4
}
```

`active` is false when the player is closed. `current` and `duration` are seconds. `card` is
Lampa's TMDB card when Lampa knows it, else `null`; `display` falls back to the player title.
`tv_connected` says whether the plugin is talking to the server right now. `season` and `episode`
are parsed from the player title (`S1 / Серия 2`, `2 сезон 5 серия`, `S01E05`...) and are `null`
when it has no numbers. `episode_index` is the position in the player's playlist, from 0, `null`
when unknown. `debug.events` counts the player events since the player opened: if `timeupdate`
stays at 0 while a video runs, Lampa's player events aren't reaching the plugin.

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

### Driving Lampa's screens

These commands work on any Lampa screen, not only in the player, and wait for the plugin's answer
(at most 5 s, except `watch`, which waits up to 30 s; the plugin reads the screen 0.4 s after acting so Lampa can redraw):

| Body | Does |
|---|---|
| `{"cmd": "search", "query": "Интерстеллар"}` | open Lampa's search with this text |
| `{"cmd": "open_card", "id": 157336, "type": "movie"}` | open a TMDB card (`movie` or `tv`) |
| `{"cmd": "nav", "dir": "down"}` | `up`, `down`, `left`, `right`, `enter`, `back` |
| `{"cmd": "select", "text": "Смотреть"}` or `{"cmd": "select", "index": 2}` | focus and press an item of `screen.items`; by text: exact match ignoring case, else the first item containing it |
| `{"cmd": "find", "query": "Ганнибал"}` | search TMDB through Lampa, answer `data.items` (`id`, `type`, `title`, `year`); changes nothing on screen, so it works even while settings are open |
| `{"cmd": "watch", "id": 46952, "type": "tv"}` | play the title through Online Mod, resuming (or the next episode); answers `data` with `title`, `item`, `resume_s`, `timecode`. The server waits up to 30 s for the answer (the other commands 5 s); errors: `no_online_mod`, `no_sources`, `ambiguous_source`, `season_done`, `settings` |
| `{"cmd": "open", "section": "history"}` | open a section: `history`, `bookmarks`, `likes`, `later`, `main`, `movies`, `series` |
| `{"cmd": "screen"}`, `GET /screen` | just read the screen |

The answer is `{"ok": true, "screen": {...}}`; on failure `{"ok": false, "error": "...", "screen": {...}}`
with `error` `"settings"`, `"not found"` or the text of a Lampa exception. `409` means the plugin
is not polling, `504` that it did not answer within 5 s.

```json
{
  "activity": "full", "title": "Интерстеллар", "controller": "content",
  "settings": false, "player": false, "focused": "Смотреть",
  "items": [{"i": 0, "text": "Смотреть", "focused": true}, {"i": 1, "text": "Трейлеры", "focused": false}]
}
```

`items` are Lampa's selectable elements that are on screen, in document order, at most 50, text
trimmed to 80 characters. `settings` is true while Lampa's settings are open (the plugin guesses
this from the active controller's name) and while the page has no focus, which is what happens when
a long Back opens the menu of Lampa's Android shell over it (change Lampa's address, backup and
restore...); `nav` (except `back`) and `select` are then refused with
`"settings"` so a remote cannot change settings by accident. `GET /now` carries the same
`settings` flag, and `card.poster` is the card's poster URL (`null` when Lampa has none).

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
