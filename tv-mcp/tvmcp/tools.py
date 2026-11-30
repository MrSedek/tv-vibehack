"""The MCP tools: thin wrappers over Tv with descriptions that teach the model the order of things."""

import functools
from typing import Annotated, Any, Literal

from mcp.server.mcpserver import MCPServer
from mcp.server.mcpserver.exceptions import ToolError
from mcp.types import ToolAnnotations
from pydantic import Field

from .errors import TvError
from .tv import KeyStep, Tv

INSTRUCTIONS = (
    "Controls the living-room TV through an Android TV stick. Call tv_status first. "
    "Which app for what: to play a movie or series use Lampa (lampa_play); anything about YouTube "
    "(search, a link, play) goes to youtube, which opens in SmartTube beta; anything about VK Video or VK "
    "goes to vk_video (VK search cannot take a query: the owner dictates it). Use these tools instead of pressing keys. "
    "System settings and the app store are off limits: the owner opens them with the remote. "
    "Errors and refusals come in Russian; pass them on to the user."
)

Result = dict[str, Any]
MAX_MEDIA_MS = 6 * 3600 * 1000  # seek and skip stay within six hours


def _tv_errors(fn):
    """Turn a TvError into a tool error: the model reads its text, no traceback is logged."""

    @functools.wraps(fn)
    async def wrapper(*args, **kwargs):
        try:
            return await fn(*args, **kwargs)
        except TvError as e:
            raise ToolError(str(e)) from None

    return wrapper


# Tools that change nothing; Tolk decides by this hint whether to ask for confirmation.
READ_ONLY_TOOLS = frozenset({"tv_status", "tv_apps", "tv_continue_list", "lampa_screen"})


def build_server(tv: Tv) -> MCPServer:
    server = MCPServer("tv-mcp", instructions=INSTRUCTIONS)

    def tool(name: str, description: str):
        read_only = name in READ_ONLY_TOOLS
        annotations = ToolAnnotations(readOnlyHint=True) if read_only else ToolAnnotations(
            readOnlyHint=False, destructiveHint=False
        )

        def register(fn):
            server.add_tool(_tv_errors(fn), name=name, description=description, annotations=annotations)
            return fn

        return register

    @tool(
        "tv_status",
        "Call this first. What the TV and the stick are doing: whether the TV is on (tv_on), whether the "
        "stick's screen is on, the app in front, what is playing (for Lampa the title and the episode, "
        "position and duration), Lampa's plugin state, the stick's volume, which links are up and why one "
        "is down (problems). Note: if the TV was turned on with its own remote, tv_on stays false "
        "until something plays (the result's note says so too).",
    )
    async def tv_status() -> Result:
        return await tv.status()

    @tool(
        "tv_power",
        "Turn the TV on or off. On: does nothing if the TV is already on, otherwise wakes it; the TV "
        "takes about 4 seconds to come on.",
    )
    async def tv_power(on: Annotated[bool, Field(description="true to turn on, false to turn off")]) -> Result:
        return await tv.power(on)

    @tool(
        "tv_press",
        "Press remote keys on the stick, in order. Each step may repeat a key or hold it (long press, "
        "only for DPAD_CENTER and ENTER: a long OK). "
        "Do not use it for Lampa (use lampa_search, lampa_select, lampa_nav) or YouTube (use youtube). "
        "On screens the owner handles himself (system settings, the app store, Lampa's settings) only "
        "BACK and HOME work; on an unknown screen, or in Lampa while its plugin is offline, only media "
        "keys, BACK and HOME. Every key is checked against the screen as it is at that moment. At most "
        "60 presses per call, and a call stops after a minute. The result says how many keys were pressed and why it stopped (refused).",
    )
    async def tv_press(
        steps: Annotated[list[KeyStep], Field(min_length=1, max_length=60, description="Keys to press, in order")],
    ) -> Result:
        return await tv.press(steps)

    @tool(
        "tv_type",
        "Type text into the text field that has focus. Use only when a text field is surely selected "
        "(for example a search box you just opened). Optionally deletes characters first (clear) and "
        "presses Enter after (enter; the text itself may not hold line breaks or other control "
        "characters). The screen is checked again after deleting and before Enter.",
    )
    async def tv_type(
        text: Annotated[str, Field(max_length=500, description="Text to type")],
        clear: Annotated[int, Field(ge=0, le=200, description="Press DEL this many times first")] = 0,
        enter: Annotated[bool, Field(description="Press Enter after typing")] = False,
    ) -> Result:
        return await tv.type(text, clear, enter)

    @tool(
        "tv_volume",
        "Change the stick's volume (not the TV's own volume): up or down by steps, or mute/unmute.",
    )
    async def tv_volume(
        action: Literal["up", "down", "mute"],
        steps: Annotated[int, Field(ge=1, le=20, description="Steps for up/down")] = 1,
    ) -> Result:
        return await tv.volume(action, steps)

    @tool("tv_apps", "List the apps installed on the stick (package and label), for tv_open_app.")
    async def tv_apps() -> Result:
        return {"apps": await tv.apps()}

    @tool(
        "tv_open_app",
        "Open an app on the stick by its package name (see tv_apps). System settings and the app store "
        "cannot be opened. For YouTube use the youtube tool; for Lampa the lampa_* tools.",
    )
    async def tv_open_app(
        package: Annotated[str, Field(max_length=255, description="Package name, e.g. com.example.app")],
    ) -> Result:
        return await tv.open_app(package)

    @tool(
        "tv_media",
        "Control what is playing (see tv_status): play, pause, toggle, seek (to ms), skip (by ms, "
        "negative goes back), next/prev episode, close (closes Lampa's player only). Players that do not "
        "report their state get media keys, so seek and next/prev may be unavailable for them.",
    )
    async def tv_media(
        action: Literal["play", "pause", "toggle", "seek", "skip", "next", "prev", "close"],
        ms: Annotated[
            int | None,
            Field(
                ge=-MAX_MEDIA_MS,
                le=MAX_MEDIA_MS,
                description="seek: position in ms; skip: offset in ms, negative goes back",
            ),
        ] = None,
    ) -> Result:
        return await tv.media(action, ms)

    @tool(
        "tv_continue_list",
        "The stick's continue-watching shelf (including Lampa titles): what was watched recently, "
        "with keys for tv_continue.",
    )
    async def tv_continue_list() -> Result:
        return {"items": await tv.continue_list()}

    @tool(
        "tv_continue",
        "Open an item from the continue-watching shelf by its key; the key must be on the shelf as "
        "tv_continue_list shows it now. A Lampa item starts playing (the answer says what, or notes that "
        "it did not start).",
    )
    async def tv_continue(
        key: Annotated[str, Field(max_length=512, description="The item's key from tv_continue_list")],
    ) -> Result:
        return await tv.continue_item(key)

    @tool(
        "youtube",
        "Use this for anything about YouTube: opens it on the stick in SmartTube beta. Give exactly one of "
        "query (search; play=true starts the first result) or url (a YouTube link). Only YouTube links can "
        "be opened.",
    )
    async def youtube(
        query: Annotated[str | None, Field(max_length=200, description="What to search for")] = None,
        url: Annotated[str | None, Field(max_length=2048, description="A youtube.com or youtu.be link")] = None,
        play: Annotated[bool, Field(description="With query: play the first result")] = False,
    ) -> Result:
        return await tv.youtube(query, url, play)

    @tool(
        "vk_video",
        "Use this for anything about VK Video or VK: opens it on the stick in the VK app. Give exactly one of "
        "query (opens VK's search screen: VK takes no text from outside, so the owner dictates the query with the "
        "microphone button or types it with the remote) or url (a vk.com/video or vkvideo.ru/video link, "
        "opened directly). Only VK Video links can be opened.",
    )
    async def vk_video(
        query: Annotated[str | None, Field(max_length=200, description="Only opens VK's search screen; the owner enters the query")] = None,
        url: Annotated[str | None, Field(max_length=2048, description="A vk.com/video or vkvideo.ru/video link")] = None,
    ) -> Result:
        return await tv.vk_video(query, url)

    @tool(
        "lampa_search",
        "Search in Lampa (the movie and series app); opens Lampa first if it is not in front. Returns "
        "Lampa's screen as text; then pick a result with lampa_select. Only to show the owner results: to play "
        "a movie or series use lampa_play.",
    )
    async def lampa_search(query: Annotated[str, Field(max_length=200, description="Title to search for")]) -> Result:
        return await tv.lampa_search(query)

    @tool(
        "lampa_play",
        "Use this when the owner asks to play, put on or watch a movie or series in Lampa: it finds the "
        "title and starts it through Online Mod, resuming where the owner stopped (or the next episode). "
        "Give exactly one of query (the title; year and type narrow it down) or card (a TMDB id from an "
        "earlier answer; type is needed unless the card came from the last list). If several titles fit it "
        "answers with choose: ask the owner, then call again with card (type is optional for a card from "
        "that list). Opens Lampa first if it is not in front. If Lampa has not started playing within a few seconds the answer carries a note to look at the screen (joined with the restart-from-the-beginning note when both apply).",
    )
    async def lampa_play(
        query: Annotated[str | None, Field(max_length=200, description="Title to play")] = None,
        card: Annotated[int | None, Field(ge=1, le=1_000_000_000, description="TMDB id from a choose answer")] = None,
        type: Annotated[Literal["movie", "tv"] | None, Field(description="movie or tv; with card, needed unless it came from the last choose list")] = None,
        year: Annotated[int | None, Field(ge=1850, le=2100, description="Release year, with query")] = None,
    ) -> Result:
        return await tv.lampa_play(query, card, type, year)

    @tool(
        "lampa_open",
        "Open a section of Lampa: history, bookmarks, likes, later (watch later), main, movies or series. "
        "Opens Lampa first if it is not in front. Returns Lampa's screen.",
    )
    async def lampa_open(
        section: Literal["history", "bookmarks", "likes", "later", "main", "movies", "series"],
    ) -> Result:
        return await tv.lampa_open(section)

    @tool(
        "lampa_screen",
        "Read Lampa's current screen as text: activity, title, the focused item and the visible items "
        "with their index. Lampa must be in front.",
    )
    async def lampa_screen() -> Result:
        return await tv.lampa_screen()

    @tool(
        "lampa_select",
        "Activate an item on Lampa's screen: give exactly one of text (exact match first, then the first "
        "item containing it) or index (the i of an item from lampa_screen). Use it to open a card, press "
        "Watch, pick a source, a voice-over or an episode.",
    )
    async def lampa_select(
        text: Annotated[str | None, Field(max_length=200, description="Item text")] = None,
        index: Annotated[int | None, Field(ge=0, le=49, description="Item index from lampa_screen")] = None,
    ) -> Result:
        return await tv.lampa_select(text, index)

    @tool("lampa_nav", "Move around in Lampa: up, down, left, right, enter or back. Returns Lampa's screen.")
    async def lampa_nav(direction: Literal["up", "down", "left", "right", "enter", "back"]) -> Result:
        return await tv.lampa_nav(direction)

    return server
