"""The Tolk connection link and its QR code."""

from __future__ import annotations

from urllib.parse import quote

import segno

TOLK_SCHEME = "eu.sedek.tolk://mcp/add"


def tolk_link(url: str, name: str, token: str) -> str:
    """Link for Tolk's server screen: every parameter is percent-encoded (only unreserved characters stay)."""
    header = f"Authorization: Bearer {token}"
    return f"{TOLK_SCHEME}?url={quote(url, safe='')}&name={quote(name, safe='')}&header={quote(header, safe='')}"


ANSI_PREFIX = "\x1b[30;47m"  # black on white, so dark modules are dark on any terminal theme
ANSI_RESET = "\x1b[0m"
BORDER = 2  # quiet zone, in modules
_BLOCKS = {(True, True): "\u2588", (True, False): "\u2580", (False, True): "\u2584", (False, False): " "}


def render(link: str) -> str:
    """The QR code of the link as terminal text: two module rows per line in half blocks, black on white."""
    rows = [list(map(bool, row)) for row in segno.make(link, error="m").matrix_iter(scale=1, border=BORDER)]
    if len(rows) % 2:
        rows.append([False] * len(rows[0]))  # an odd last row pairs with a light one
    lines = []
    for top, bottom in zip(rows[0::2], rows[1::2]):
        text = "".join(_BLOCKS[(t, b)] for t, b in zip(top, bottom))
        lines.append(f"{ANSI_PREFIX}{text}{ANSI_RESET}")
    return "\n".join(lines) + "\n"
