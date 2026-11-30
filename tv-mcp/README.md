# tv-mcp

An MCP server (package `tvmcp`) that drives an Android TV stick: [MCP SDK](https://github.com/modelcontextprotocol/python-sdk)
over Streamable HTTP at `/mcp`. It reaches the stick like the phone companion does, through the TV's
Remote service (keys, text, apps) and the [bridge](../launcher/bridge/) (what is playing, the
continue-watching shelf, Lampa). Meant for Docker on a NAS behind a gateway.

## Tools

| Tool | What it does |
|---|---|
| `tv_status` | What the stick reports: links, what is playing, TV on or off |
| `tv_power` | Turn the TV on or off |
| `tv_press` | Press remote keys (at most 60 presses and 60 s per call; long press only for OK) |
| `tv_type` | Type text into the focused field (no line breaks: `enter` presses Enter) |
| `tv_volume` | Volume up, down, mute |
| `tv_apps`, `tv_open_app` | List the TV's apps; open one by package |
| `tv_media` | Play, pause, seek, skip, next, previous; close Lampa's player |
| `tv_continue_list`, `tv_continue` | The launcher's continue-watching shelf; reopen an item that is on it. A Lampa item starts playing through Online Mod, resuming; the answer says what plays |
| `youtube` | Open a YouTube search or a link in SmartTube beta |
| `vk_video` | Open a `vk.com/video` / `vkvideo.ru/video` link in the VK app, or (with `query`) VK's search screen: VK takes no text from outside, so the owner dictates the query with the microphone button or types it with the remote |
| `lampa_play` | Play a movie or series in Lampa through Online Mod, resuming; several matches come back as a choice. Needs bridge 1.5 and Online Mod in Lampa; a `note` says when Lampa has not started playing yet |
| `lampa_open` | Open a Lampa section: history, bookmarks, likes, later, main, movies, series. Needs bridge 1.5 |
| `lampa_search`, `lampa_screen`, `lampa_select`, `lampa_nav` | Search Lampa, read its screen, pick an item, move around |

Safety: system settings, the Play Store and package installers can't be opened, and every key is
checked against the screen in front at that moment:

| Screen in front | Keys that work |
|---|---|
| System settings, the Play Store, a package installer, Lampa's settings | BACK and HOME only |
| Unknown, or Lampa while its plugin is offline | Media keys, BACK and HOME |
| Anything else | All keys |

Text can be typed only on screens of the last row. A long press works only for OK (`DPAD_CENTER`,
`ENTER`): a long HOME, for one, opens a system panel. `tv_power off` does nothing when the stick's screen is
already off, because Power would wake it.

## Which app for what

The server tells the AI three rules: a movie or series plays in Lampa (`lampa_play`); anything about
YouTube (search, a link, play) goes to `youtube`, which opens in SmartTube beta; anything about VK Video
or VK goes to `vk_video` (VK search needs the owner to dictate). `youtube` and `vk_video` open their links in
`YOUTUBE_APP` / `VK_APP` through the bridge's trampoline form (`tvbridge://open?app=…&url=…`), which needs
bridge 1.5. VK's search screen opens through VK's own scheme `vkvideo://video/search`, no package needed.
When the bridge is not connected, or the variable is `none`/`off`, the plain link
opens instead, in whatever app handles it. A blank environment variable counts as unset: the default applies.

## Development

```bash
cd tv-mcp
uv sync --python /opt/homebrew/bin/python3.12
uv run pytest -q
```

On a Mac use Homebrew's Python: macOS Local Network privacy blocks other Python builds from the LAN
(see the root README, "Gotchas"). Tests need neither a TV nor a network.

## Pairing

Needs the bridge on the stick (see the root README). The state (certificates, tokens) lives in
`STATE_DIR`, `/state` in the image; keep it on a volume.

```bash
export TV_HOST=192.168.1.50 STATE_DIR=$HOME/.tv-mcp-state CLIENT_NAME="tv-mcp on Mac"
uv run tvmcp pair-remote    # type the code the TV shows
uv run tvmcp pair-bridge    # the TV opens a link that confirms it, no code
uv run tvmcp status         # prints the stick's state; exit 1 if a link is down
```

In Docker, run the same commands once with the state volume, then start the server:

```bash
docker run -it --rm -e TV_HOST=192.168.1.50 -e CLIENT_NAME="home-ai (NAS)" -v tv-mcp-state:/state tv-mcp tvmcp pair-remote
docker run -it --rm -e TV_HOST=192.168.1.50 -e CLIENT_NAME="home-ai (NAS)" -v tv-mcp-state:/state tv-mcp tvmcp pair-bridge
```

Restart the running server or container after `pair-remote`, and after `pair-bridge` when the
bridge had reported a pairing or certificate problem (`tv_status` lists it in `problems`): the
server reads the pairing at start, and it stops trying the bridge after such a problem.

## Running

```bash
MCP_TOKEN=<secret> TV_HOST=192.168.1.50 uv run tvmcp serve      # listens on 0.0.0.0:8000
docker build -t tv-mcp .
docker run -d --name tv-mcp --restart unless-stopped -e TV_HOST=192.168.1.50 -e MCP_TOKEN=<secret> \
  -v tv-mcp-state:/state -p 127.0.0.1:8000:8000 tv-mcp
claude mcp add --transport http tv http://127.0.0.1:8000/mcp --header "Authorization: Bearer <secret>"
```

`GET /health` is open; everything else needs `Authorization: Bearer <MCP_TOKEN>`. **Never publish
the port to the internet**: there is one shared token and the server can press any key on the TV.
Put it behind a gateway that authenticates. When the gateway runs in the same Docker network, don't
publish the port at all: drop `-p` and point the gateway at `http://tv-mcp:8000/mcp`. The container
runs as `tvmcp` (uid 10001), who owns `/state`; a new named volume inherits that owner. The image's
`HEALTHCHECK` calls `/health` on `PORT`.

A state volume made by an older image that ran as root stays root-owned and the server can't write
to it. Hand it over once: `docker run --rm -v tv-mcp-state:/state --user root --entrypoint chown tv-mcp 10001:10001 /state`
(use your volume's name; on a bind mount, `chown 10001:10001` the directory).

## На NAS

`compose.yaml` runs the server behind Traefik (external network `traefik_default`, no published port) at
`https://tv-mcp.${DOMAIN:-nas.sedek.eu}/mcp`.

```bash
cp .env.example .env            # set TV_HOST and MCP_TOKEN (openssl rand -hex 32)
docker compose build
docker compose run --rm tv-mcp tvmcp pair-remote    # type the code shown on the TV
docker compose run --rm tv-mcp tvmcp pair-bridge
docker compose up -d
docker compose exec tv-mcp tvmcp qr                 # QR code for the Tolk app
```

`tvmcp qr [--url URL] [--name NAME]` needs only `MCP_TOKEN` and the address (`--url` or `PUBLIC_URL`),
not `TV_HOST`. The QR code carries the access token: scan it inside Tolk, not with the system camera,
and do not forward a screenshot. Restart the container after pairing (`docker compose restart tv-mcp`).

## Configuration

Environment variables:

| Variable | Default | Meaning |
|---|---|---|
| `TV_HOST` | required | The stick's address |
| `MCP_TOKEN` | required for `serve` | Bearer token for `/mcp` |
| `STATE_DIR` | `/state` | Pairing state |
| `CLIENT_NAME` | `home-ai (NAS)` | Name the TV shows for this client |
| `FORBIDDEN_PACKAGES` | settings, Play Store, package installers, the app chooser (`android`) | Comma-separated packages that can't be opened |
| `LAMPA_PACKAGE` | `top.rootu.lampa` | Lampa's package |
| `YOUTUBE_LINK_STYLE` | `https` | `https` or `scheme` |
| `YOUTUBE_APP` | `org.smarttube.beta` | Package `youtube` opens links in (through the bridge); `none` or `off` opens the plain link, e.g. before bridge 1.5 is deployed |
| `VK_APP` | `com.vk.tv` | Package `vk_video` opens links in (through the bridge); `none` or `off` opens the plain link |
| `APP_SETTLE_TIMEOUT_S` | `2.8` | Wait for the screen to settle after a key, 0 to 5 |
| `HOST` | `0.0.0.0` | Listen address |
| `PORT` | `8000` | Listen port (the health check follows it) |
| `PUBLIC_URL` | none | Address of `/mcp` for `tvmcp qr` |

Lampa reaches the bridge through its plugin, on the TV's loopback only (`127.0.0.1:8765`, see the
root README, "Lampa in the bridge").
