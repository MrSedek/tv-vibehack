"""The Tolk connection link and its QR code."""

from __future__ import annotations

from urllib.parse import quote

import segno

TOLK_SCHEME = "eu.sedek.tolk://mcp/add"


def tolk_link(url: str, name: str, token: str) -> str:
    """Link for Tolk's server screen: every parameter is percent-encoded (only unreserved characters stay)."""
    header = f"Authorization: Bearer {token}"
    return f"{TOLK_SCHEME}?url={quote(url, safe='')}&name={quote(name, safe='')}&header={quote(header, safe='')}"


def render(link: str) -> str:
    """The QR code of the link as terminal text."""
    import io

    out = io.StringIO()
    segno.make(link, error="m").terminal(out=out, compact=True)
    return out.getvalue()
