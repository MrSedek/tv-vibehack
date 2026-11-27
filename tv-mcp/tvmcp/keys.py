"""Key names accepted by the press_key tool."""

from .errors import TvError

NAV_KEYS = frozenset(
    {
        "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT", "DPAD_CENTER",
        "ENTER", "BACK", "HOME", "DEL",
    }
)
MEDIA_KEYS = frozenset(
    {
        "MEDIA_PLAY_PAUSE", "MEDIA_PLAY", "MEDIA_PAUSE", "MEDIA_STOP",
        "MEDIA_NEXT", "MEDIA_PREVIOUS", "MEDIA_FAST_FORWARD", "MEDIA_REWIND",
    }
)
ALWAYS_ALLOWED = frozenset({"BACK", "HOME"})
# The only keys that may be held: the launcher pins and hides tiles on a long OK, while a long HOME,
# for one, opens a system side panel.
LONG_KEYS = frozenset({"DPAD_CENTER", "ENTER"})
# Keys that may change the screen: before the next key, wait for the front app to settle.
SETTLE_KEYS = frozenset({"DPAD_CENTER", "ENTER", "BACK", "HOME"})
PRESSABLE = NAV_KEYS | MEDIA_KEYS


def normalize_key(name: str) -> str:
    key = name.strip().upper()
    key = key.removeprefix("KEYCODE_")
    if key not in PRESSABLE:
        raise TvError(
            f"неизвестная клавиша «{name}»; допустимы: " + ", ".join(sorted(PRESSABLE))
        )
    return key
