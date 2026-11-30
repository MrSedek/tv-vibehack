# tv-vibehack

**Your TV, minus the ads.** Debloat any Android TV / Google TV over ADB and give it a clean,
tvOS-inspired launcher. Hand the prompt to Claude Code or any coding assistant, answer a few
questions about which apps you use, and it does the rest on the real TV.

| Stock home screen | After |
|---|---|
| ![Stock Google TV home with a sponsored ad](docs/stock-home.jpg) | ![tvOS-style launcher](docs/new-home.jpg) |

Everything is reversible: packages are disabled, never uninstalled, and a restore script puts the
stock launcher back.

## Quick start

1. On the TV: Settings → Device Preferences → About → press OK on **Build** seven times → back →
   Developer options → turn on **USB debugging** (and Network/ADB debugging if your TV shows it).
   Keep the TV on and on the same Wi-Fi as your computer.
2. Open Claude Code (or your assistant of choice) on your computer and paste the prompt from
   [`PROMPT.md`](PROMPT.md), filling in your TV model.
3. Accept the "Allow USB debugging?" prompt on the TV when told to, then answer the checklist
   questions (which apps you use, which four go in the dock).

That's it. The assistant backs up, debloats, builds and installs the launcher, and verifies each
step with screenshots from the TV. If you'd rather do it by hand, the pieces are below.

## What's in the repo

| Path | What it is |
|---|---|
| [`PROMPT.md`](PROMPT.md) | The prompt. Brand-neutral; the assistant discovers your TV's bloat. |
| [`launcher/`](launcher/) | The tvOS-style launcher. Edit `app/src/main/res/values/config.xml` for your dock, hidden apps and Live TV package, then run `build-and-install.sh`. |
| [`launcher/bridge/`](launcher/bridge/) | Companion app that records where you paused in your players (and asks Jellyfin), for the launcher's continue-watching shelf. Also serves the phone companion. |
| [`companion/`](companion/) | The phone companion for Samsung (One UI 9): a remote for the TV, and a Now Bar card on the phone for whatever the TV plays. |
| [`launcher/measure.sh`](launcher/measure.sh) | Start time, warm return, frame and memory numbers from the TV, for before/after a change. |
| [`tools/make-keystore.sh`](tools/make-keystore.sh) | One signing key for the launcher and the bridge, kept outside the repo. |
| [`tools/tv.py`](tools/tv.py) | Pure-Python ADB client (shell, batch, push, pull). Works where the stock `adb` is blocked. |
| [`tools/companion.py`](tools/companion.py) | Test client for the phone companion: pairs with the TV and the bridge, sends keys and commands, prints what the bridge sends. |
| [`tools/b64push.py`](tools/b64push.py) | Uploads larger files (APKs) as base64 chunks with an md5 check. |
| [`tools/disable.sh`](tools/disable.sh), [`tools/restore.sh`](tools/restore.sh) | Apply or undo a debloat list. |
| [`examples/`](examples/) | Per-TV debloat lists. Add yours, see [CONTRIBUTING.md](CONTRIBUTING.md). |
| [`lampa-remote/`](lampa-remote/) | See what Lampa plays and control it from a phone or over HTTP: a Lampa plugin plus a tiny server for a NAS or any always-on box. With the bridge installed the plugin talks to the bridge on the stick instead and no server is needed, see [Lampa in the bridge](#lampa-in-the-bridge). |
| [`tv-mcp/`](tv-mcp/) | MCP server that lets an AI assistant drive the TV: keys, apps, volume, continue watching, YouTube and Lampa. Docker image for a NAS. See [MCP server](#mcp-server). |

## The launcher

A small native Android TV home screen (`com.gathin.tvhome`), built for sets with 1 GB of RAM:

- Pitch-black background, like Apple TV 4K.
- A dock at the bottom in a lighter rounded band with the four apps you choose. The shelf above
  shows the focused dock app's name in large type with an ambient glow sampled from its banner.
  Press Down and the dock slides up to reveal the rest of your apps in a grid.
- One translucent glass highlight springs from tile to tile. The focused tile lifts and shows its
  name.
- Frosted buttons top right: search, **Wi-Fi** (shows the network name), settings, and **Inputs**
  (a dropdown of HDMI ports, AV and Live TV) on TVs that have any. Greeting, a large thin clock and
  the date top left. The clock is set in [Outfit](https://fonts.google.com/specimen/Outfit), the
  rest in [Manrope](https://fonts.google.com/specimen/Manrope), which also covers Cyrillic.
- Deterministic D-pad navigation, last focused tile remembered, staggered entrance animation.
  Back and Home return to the dock.
- Press Up from the dock for the continue-watching shelf (below). Long-press a tile to pin, move,
  hide or inspect it. The settings button (top right) toggles the shelf, switches the grid between
  alphabetical and recently opened, restores hidden apps and resets the dock.
- A screensaver to match: a large clock on black, glowing in the colour of the last dock app. The
  install script makes it the TV's screensaver (`DREAM=0` keeps the TV's own).
  No blur, no video, no network, no background services.

Configure it in [`launcher/app/src/main/res/values/config.xml`](launcher/app/src/main/res/values/config.xml):
dock order, hidden apps, Live TV package and columns. The dock holds the favourites that are
installed, up to the column count, and may be a different width from the grid. One flavour per TV
model overrides that file: `FLAVOR=stick` builds the Xiaomi TV Stick 4K profile from
[`launcher/app/src/stick/`](launcher/app/src/stick/res/values/config.xml) (five columns, no inputs).
Build and install with

```bash
TV_HOST=192.168.1.50 FLAVOR=stick launcher/build-and-install.sh
```

The script installs the bridge, the launcher and the screensaver, sets the launcher as home,
compiles it ahead of time (`pm compile -m speed`) and disables the stock launcher only after
confirming that Home resolves to ours.

Needs JDK 17 and the Android SDK (platform 34, build-tools 34.0.0). On macOS:
`brew install openjdk@17 android-commandlinetools && sdkmanager "platforms;android-34" "build-tools;34.0.0"`.

**Signing.** Debug builds carry this machine's debug key, which is fine until you build on another
machine: the bridge and the launcher must share a key, or the shelf goes empty and `pm install`
refuses the update. For a key that lasts, run `tools/make-keystore.sh` once and export the
variables it prints; the script then builds signed, shrunk release APKs instead. Switching keys
needs a one-time `pm uninstall` of both apps on the TV (dock order, hidden apps and the shelf
history go with them).

**Measuring.** `TV_HOST=192.168.1.50 launcher/measure.sh` prints cold start, warm return from
another app, frame stats over twenty D-pad moves and memory, five runs each. Keep the numbers from
before a change. On the stick the warm return went from 0.9–1.6 s to 0.17–0.35 s once the launcher
stopped rereading the app list on every Home press.

### Continue watching

The shelf right above the dock shows where you stopped: thumbnail, title, time left and progress.
Press Up from the dock to reach it, select a card to pick up where you left off, long-press it for
"Open app" or "Remove". It stays hidden until there is something to continue, and while you browse
the app grid. Entries nobody returns to disappear after 30 days.

Android TV's own "Play next" row can only be read by the system launcher, so a small companion
app records it instead: the bridge (`com.gathin.tvbridge`, in [`launcher/bridge/`](launcher/bridge/)).
As an enabled notification listener it may watch other apps' media sessions, and it takes a
snapshot on every pause and whenever a player closes its session. That keeps the launcher itself
free of background services; the bridge goes online only for thumbnails, YouTube titles and
Jellyfin.

`build-and-install.sh` installs the bridge first and enables it with
`cmd notification allow_listener com.gathin.tvbridge/com.gathin.tvbridge.MediaWatchService`, and
gives it usage access (`appops set com.gathin.tvbridge GET_USAGE_STATS allow`) so it can tell which
app is in front; `BRIDGE=0` skips it. The launcher reads the history through a content provider guarded by a
signature permission, so both APKs must be signed with the same key (see Signing above). The
watched players are listed in
[`launcher/bridge/src/main/res/values/config.xml`](launcher/bridge/src/main/res/values/config.xml).
What each gives, as tested on a Xiaomi TV Stick 4K:

| Player | Shelf card | Selecting it |
|---|---|---|
| SmartTube | Title, channel, thumbnail, progress | Reopens the video at the saved second |
| VK Video | Progress only; its banner stands in for the thumbnail | Opens VK, which shows its own "continue" row |
| Jellyfin | Films and episodes from the server's Resume and Next up lists, with artwork and progress from every device | Opens the item's page in the Jellyfin app |
| Lampa | The title and episode Lampa reports; a finished episode keeps the series on the shelf | Plays the title through Lampa's Online Mod, resuming, when Lampa gave the card's TMDB id (bridge 1.5); without Online Mod it opens the card, and without an id just Lampa (see [Lampa in the bridge](#lampa-in-the-bridge)) |
| HDrezka (AstroApps) | Nothing: no media session at all (the phone still shows and drives it, see below) | — |

**Jellyfin** needs the server address and an API key (Dashboard → API Keys), handed to the bridge
once over adb; the bridge's settings receiver accepts only the adb shell:

```bash
tools/venv/bin/python -I tools/tv.py 'am broadcast -n com.gathin.tvbridge/.ConfigReceiver -a com.gathin.tvbridge.CONFIGURE --es jellyfin_url http://192.168.1.10:8096 --es jellyfin_key YOUR_KEY'
```

The bridge uses the first enabled user (add `--es jellyfin_user <id>` for another), syncs every
15 minutes and a few seconds after the Jellyfin app pauses, and forgets the server when sent an
empty `jellyfin_url`. Any other player that doesn't report what it plays can't appear.

### Lampa in the bridge

[Lampa](https://github.com/yumata/lampa-source) publishes nothing to Android's media session, so the
bridge learns about it from the plugin in [`lampa-remote/plugin.js`](lampa-remote/plugin.js). The
bridge (1.5) serves that plugin itself, on `127.0.0.1:8765` (the TV's loopback only; nothing on the
network can reach it, and no server on a NAS is needed). In Lampa: Settings → Extensions → Add
plugin →

```
http://127.0.0.1:8765/plugin.js
```

Lampa then shows up as "now playing" for the phone companion: the Now Bar card has the title,
episode and progress, pause, ±10 s and next/previous episode. It stays on the continue-watching
shelf too: a finished series episode keeps the series, and selecting it plays the title through Online Mod
(when Lampa gave the card's TMDB id; without Online Mod it opens the card, otherwise just Lampa).
The bridge also answers Lampa commands over its TLS protocol (`lampa`, `lampa_state`; `ctl close`
closes the player), which is what [tv-mcp](#mcp-server) uses. `lampa_state` says `settings` while
Lampa's settings are open and while its page has no focus, as when a long Back opens the menu of
Lampa's Android shell (change Lampa's address, backup and restore...); tv-mcp then keeps to Back and
Home.

The bridge stands in for Lampa as a system media session too (tagged `lampa-remote`), since Lampa
has none: while Lampa's player is open, the plugin is connected and Lampa is in front, Android's
media panels see what the phone sees (title, episode, poster, progress), and their play/pause,
seek, ±10 s, next/previous episode and stop go to the plugin. The session is off whenever Lampa is
not in front, so a paused Lampa in the background can't take Play/Pause from another app. The
remote's media keys are left to Lampa, which gets them itself; the session drops them so that one
press is one pause. Android labels the session with the bridge's name ("Home Bridge"), not Lampa's.
Which apps show it (the Google TV app on a phone, Home Assistant) is not checked yet.

The Python server in [`lampa-remote/`](lampa-remote/) stays as the reference and for TVs without
the bridge; there the plugin URL points at the server instead.

### Phone companion (TV side)

The bridge also serves a phone app: what is playing (in any app with a media session, not only the
players above), pause and seek, the continue-watching shelf and the list of TV apps. It listens on
port 47321 over TLS, one JSON message per line, and advertises itself over mDNS as
`_gathin-tv._tcp` under the TV's name. While no phone is connected that is one waiting thread.

The phone sends keys, text and app launches to the TV's own Android TV Remote service (the one
Google's TV remote app uses), not through the bridge: that service drops connections that come from
the TV itself, so an app on the TV can't use it to press keys. The same service is how a phone pairs
with the bridge, without a second code: after pairing with the Remote service (code on the TV
screen), the phone asks the bridge for a one-time nonce and opens `tvbridge://pair?n=<nonce>` through
the Remote service; an invisible activity in the bridge receives the link and the bridge hands that
connection a token. Shelf items and apps open the same way (`tvbridge://open?k=<key>`,
`tvbridge://open?app=<package>`).

[`tools/companion.py`](tools/companion.py) plays the phone's part from a computer, for testing:

```bash
export TV_HOST=192.168.1.50
tools/venv/bin/python -I tools/companion.py pair-remote    # type the code the TV shows
tools/venv/bin/python -I tools/companion.py pair           # then pair with the bridge, no code
tools/venv/bin/python -I tools/companion.py watch          # print what the bridge sends
tools/venv/bin/python -I tools/companion.py ctl pause      # also: play, toggle, seek MS, skip ±MS, next, prev
tools/venv/bin/python -I tools/companion.py key HOME       # keys and text go to the Remote service
```

Forget a paired phone (its id is in the client's `tools/companion-state/bridge.json`), or every
phone, and switch the server off or back on:

```bash
tools/venv/bin/python -I tools/tv.py 'am broadcast -n com.gathin.tvbridge/.ConfigReceiver -a com.gathin.tvbridge.CONFIGURE --es forget all'
tools/venv/bin/python -I tools/tv.py 'am broadcast -n com.gathin.tvbridge/.ConfigReceiver -a com.gathin.tvbridge.CONFIGURE --ez companion false'
```

While a phone is paired, the bridge keeps the stick on the network with the TV off, so the phone
can turn the TV on (see the phone's **TV on and off** below). The stick's firmware suspends it a
second and a half after it goes to sleep, Wi-Fi and all, and ignores every app's wake lock while it
sleeps; so on each screen-off the bridge wakes the stick straight back up, while the screen-off
broadcast still holds the suspend off. A wake-up from an app is not a key press, so the stick sends
no One Touch Play and the TV stays off; going to sleep first has paused whatever played. The stick
then sits on the screensaver with the TV off; its SoC measured 39–44 °C that way against 44–48 °C
with the TV on. The TV sends `<Standby>` several times as it turns off (at once, about 15 s later,
about two minutes later), and the bridge answers each, up to 20 in five minutes. To let the stick
sleep with the TV again (the phone then shows "TV is asleep" and can't turn it on):

```bash
tools/venv/bin/python -I tools/tv.py 'am broadcast -n com.gathin.tvbridge/.ConfigReceiver -a com.gathin.tvbridge.CONFIGURE --ez keep_awake false'
```

For the phone's power button to turn the TV off as well, the stick has to send `<Standby>` to the
TV when it goes to sleep (HDMI-CEC "auto device off"; it also turns the TV off when the stick
sleeps on its own):

```bash
tools/venv/bin/python -I tools/tv.py 'settings put global hdmi_control_auto_device_off_enabled 1'
```

What didn't work, measured on 2026-10-19: a wake lock held by the bridge (the firmware's
PowerManagerService drops the CPU suspend blocker whenever the stick sleeps); Wake-on-WLAN (the
MediaTek driver supports it but keeps it off, and SELinux stops adb from writing to its
`/proc/net/wlan/driver`); Wake-on-BLE (the stick wakes for its Xiaomi remote, but no BLE
advertisement from the phone woke it).

Forgetting a phone while that phone is connected currently crashes the bridge (a TV-side bug,
being fixed).

At most four phones are connected at once; a phone that stays silent for three minutes is dropped.
The Remote service client is [androidtvremote2](https://github.com/tronikos/androidtvremote2)
(Apache 2.0).

### Phone companion (Samsung)

[`companion/`](companion/) is the phone side: an Android app (`com.gathin.tvcompanion`, «ТВ-пульт»
in Russian, "TV Remote" otherwise) for Samsung phones on One UI 9. It is a second remote for the TV,
and it shows what the TV plays on the phone: start a video on the TV and a card with its title,
cover, progress and a pause button appears in the Now Bar on the lock screen, without opening the
app. Everything goes over the home Wi-Fi to the TV's Remote service and the bridge above; no cloud,
no account.

Build it and install it over adb (USB or wireless debugging on the phone):

```bash
cd companion && ./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Needs the Android SDK (the build fetches platform 37 itself) and JDK 17 or newer to run Gradle;
the app targets Java 17. The unit tests need JDK 21 or newer: the emoji typing tests count
graphemes with `BreakIterator`, which follows Unicode's grapheme clusters only from JDK 20 on.

With the `TVHOME_*` variables from `tools/make-keystore.sh` exported, the APK is signed with the
launcher's key; without them, with this machine's debug key. Switching keys needs an
`adb uninstall com.gathin.tvcompanion` first, and pairing again.

**Setup** takes one code. Pick the TV from the list the app finds on the network and type the code
the TV shows: that pairs the phone with the TV's Remote service. The bridge then confirms the phone
by itself, through that service, with no second code. Last, allow notifications and running
without battery optimisation, which lets the app start its link to the TV on its own. On Samsung,
also add TV Remote to the "Never auto sleeping apps" list (Settings → Battery → Background usage
limits), or One UI puts it to sleep and the card stops coming on its own.

**Coming and going.** The app doesn't have to be open. When the phone joins a Wi-Fi network or
starts up, Android wakes the app, which checks whether the bridge answers on that network. If it
does, the app starts its link service by itself (`probe wifi: home`, then `service start wifi` in
`adb logcat -s TvCompanion`), and the bridge and the Remote service are connected a fraction of a
second later; tested on 2026-10-19 with the release build and the app closed. If the bridge doesn't
answer but the network is the home Wi-Fi, the TV is off: the service starts all the same and waits
for it as "TV is asleep" (`probe wifi: asleep`), so the card still comes by itself once the TV is
on and plays. The app knows the home Wi-Fi by what its router hands out, which it notes each time
the bridge lets it in: the subnet, the gateway, the DHCP and DNS servers, the search domain, and
the router's IPv6 address if there is one. The network's name would need the location permission.
When Wi-Fi is lost, the service stops at once.

**Now Bar.** While the TV plays something (in any app with a media session), the app's
notification becomes a media card: title, cover, progress, play/pause, and ±10 s or next/previous
where the player offers them. It shows in the Now Bar, on the lock screen and in the notification
shade. One UI takes the card from the app's `connectedDevice` foreground service; no
`mediaPlayback` type is needed. The card follows the TV within about half a second, and pause from
the Now Bar reaches the TV in about 0.4 s. While nothing plays, the notification is a quiet "TV
connected".

HDrezka tells Android nothing about what it plays, so the bridge works it out: HDrezka is in front
(usage access) and one of the stick's media players is playing (the started players an app is told
about). The card then says "HDrezka", playing or paused, with its banner and ±10 s, but no title
and no progress bar. Its buttons go to HDrezka as media keys through the TV's Remote service (Play/
Pause, Fast Forward and Rewind move it 10 s), not through the bridge: from a tap on the phone to
HDrezka pausing took 0.14 s, and the card follows within 0.02 s of that (2026-10-19). Other players
like it are listed as `key_players` in the bridge's
[`config.xml`](launcher/bridge/src/main/res/values/config.xml). Lampa has no media session either,
but its plugin tells the bridge the title, episode and progress, so its card has them, see
[Lampa in the bridge](#lampa-in-the-bridge).

**Remote.** A touchpad (swipe for the arrows, tap for OK, long press for a long OK), Back, Home,
volume, mute, power, and the phone's keyboard for the TV's text fields. A swipe or a button press
is on the wire 8–19 ms after the touch. Cyrillic typing works: the TV's input method appends
whatever it gets, so the phone sends each edit as text to add and DEL presses. **Apps** opens any
app on the TV; **Continue** is the launcher's shelf and reopens a video where it was left.

**TV on and off.** With the TV off, the bridge keeps the stick on the network (see the bridge
above), so the phone can turn it on: Home on the stick sends HDMI-CEC One Touch Play, and the TV
comes on about four seconds later. The power key turns it off. Three places do this: the **TV**
tile in quick settings (add it from the Remote tab with "Add the TV tile to quick settings"; it is
lit while the TV is on, a tap turns it off or on, a long press opens the app), the quiet
notification, which says "TV is off" with a **Turn on** button, and the Remote tab, which shows a
large **Turn the TV on** button. The stick can't ask the TV whether it is on, so the bridge tells
the phones (a `tv` message): off once it has woken the stick after the TV turned off, on when
something starts playing or a phone has turned the TV on. Tested on 2026-10-19 with the tile and
the notification.

What it can't do:

- The phone's volume rocker always sets the phone's own volume: the card's media session is a
  local one, since One UI hands the rocker to a session that offers a device volume. The TV's volume
  is on the Remote tab.
- Those volume buttons change the stick's own volume, not the TV's. The stick's firmware passes them
  to the TV over HDMI-CEC only while its audio HAL reports `hal_param_cec_control_tv=1`
  (`passthroughToTv ... not in passthrough audio format` in its log otherwise). The HAL keeps that
  at 0 whatever the output format (Auto, passthrough, or everything encoded to Dolby Digital) and
  won't take it from an app (tried 2026-10-19), so leave the stick at full volume and set the TV's
  with its own remote.
- A TV turned on with its own remote counts as off until something plays: the tile says "Off",
  and a tap on it presses Home, which only opens the home screen.
- With the bridge's `keep_awake` off, or with the stick unplugged, the stick leaves Wi-Fi when the
  TV is off. The phone then shows "TV is asleep" («ТВ спит»), can't turn the TV on, and reconnects
  within a second of the stick announcing itself over mDNS once the TV is back on.
- Another Wi-Fi that hands out exactly what home does (the same subnet, gateway, DHCP and DNS
  servers and search domain, and no other IPv6 router) looks like home. There the phone shows "TV
  is asleep" until it leaves that network.
- Home network only: the app reaches the TV over Wi-Fi and never over mobile data, and away from
  home it does nothing. No iPhone.

The Remote v2 messages, `polo.proto` and `remotemessage.proto`, come from androidtvremote2 v0.3.2
(Apache 2.0), which took them from Google's
[google-tv-pairing-protocol](https://android.googlesource.com/platform/external/google-tv-pairing-protocol/)
and [louis49/androidtv-remote](https://github.com/louis49/androidtv-remote). The app is set in
Manrope, under the SIL Open Font License (`companion/FONT-LICENSE-OFL-Manrope.txt`).

## MCP server

[`tv-mcp/`](tv-mcp/) is an [MCP](https://modelcontextprotocol.io) server (Streamable HTTP at `/mcp`)
that lets an AI assistant run the TV: press keys, type text, set the volume, open apps, continue a
video from the shelf, play YouTube, and search and navigate Lampa. It talks to the stick the way the
phone companion does (the Remote service and the bridge) and is meant to run in Docker on a NAS:

```bash
docker build -t tv-mcp tv-mcp
docker run -d --name tv-mcp --restart unless-stopped -e TV_HOST=192.168.1.50 -e MCP_TOKEN=<secret> \
  -v tv-mcp-state:/state -p 127.0.0.1:8000:8000 tv-mcp
```

Everything except `GET /health` needs `Authorization: Bearer <MCP_TOKEN>`. Never publish the port
to the internet: put it behind a gateway that authenticates, and when the gateway shares the
container's Docker network, don't publish the port at all. System settings, the Play Store and
package installers can't be opened. On them and in Lampa's settings only BACK and HOME work; on an
unknown screen, or in Lampa while its plugin is offline, media keys, BACK and HOME. A long press
works only for OK. The setup, pairing (restart the server after `pair-remote`, and after
`pair-bridge` when the bridge reported a pairing or certificate problem) and the full list of tools
and settings are in [`tv-mcp/README.md`](tv-mcp/README.md).

## Talking to the TV by hand

```bash
python3 -m venv tools/venv && tools/venv/bin/pip install -r tools/requirements.txt
export TV_HOST=192.168.1.50                                   # your TV's IP
tools/venv/bin/python -I tools/tv.py --probe                 # model, Android version, firmware
tools/venv/bin/python -I tools/tv.py 'pm list packages'      # one command
printf 'cmd1\ncmd2\n' | tools/venv/bin/python -I tools/tv.py --batch
tools/disable.sh examples/xiaomi-mi-tv-4a/debloat.txt        # apply a list
tools/restore.sh examples/xiaomi-mi-tv-4a/debloat.txt        # undo it, restore stock launcher
```

### Gotchas we hit

- **macOS: `adb connect` says "No route to host"** while the port is clearly open. Recent macOS
  treats the Google-signed `adb` as its own app under Local Network privacy and silently blocks it.
  `tools/tv.py` avoids the binary entirely.
- **`tools/tv.py` gets "No route to host" too** when the venv was made with a third-party Python
  build (PlatformIO's, for one) that Local Network privacy blocks the same way. Create the venv with
  Apple's or Homebrew's `python3`. The same goes for `tv-mcp` on a Mac:
  `uv sync --python /opt/homebrew/bin/python3.12`.
- **No "wireless debugging" toggle** on some TVs (Xiaomi among them). USB debugging alone opens
  network ADB on port 5555.
- **Chained `pm` commands** (`pm disable a; pm disable b`) may silently stop after the first. Run
  one per shell call; `--batch` does this.
- **Large pushes hang** through the Python client. Use `tools/b64push.py` for APKs.
- **Disable the stock launcher only after the new one is installed**, or the Home button lands on
  a factory test app.
- **Third-party launchers** often charge for basics like a custom wallpaper. Hence `launcher/`.
- **`INSTALL_FAILED_UPDATE_INCOMPATIBLE`** from `pm install`: the APK is signed with a different key
  than the installed one (another machine, or debug to release). `pm uninstall` both apps first.
- **No on-screen keyboard** after switching launchers (seen on Xiaomi): the default input method
  pointed at a Baidu IME that isn't installed. Fix with
  `tools/tv.py 'ime set com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME'`.

## Supported TVs

Anything running Android TV or Google TV: Xiaomi/Redmi, TCL, Hisense, Sony, OnePlus, Realme,
Nvidia Shield and most others. Not Samsung Tizen, LG webOS or Amazon Fire TV (different OS, no ADB
launcher replacement). Tested so far on the models in [`examples/`](examples/).

## Contributing

Add your TV's debloat list, improve the launcher, or sharpen the prompt. See
[CONTRIBUTING.md](CONTRIBUTING.md).

## Licence

MIT, see [`LICENSE`](LICENSE). The Outfit and Manrope typefaces are under the SIL Open Font
License, see `launcher/FONT-LICENSE-OFL.txt` and `launcher/FONT-LICENSE-OFL-Manrope.txt`. The phone
companion's two `.proto` files are under the Apache 2.0 licence, see
[Phone companion (Samsung)](#phone-companion-samsung).
