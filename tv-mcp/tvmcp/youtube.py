"""Safe YouTube links."""

from urllib.parse import quote_plus, urlparse, urlunparse

from .errors import TvError

YOUTUBE_HOSTS = {"youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be"}


def search_link(query: str, *, play: bool, style: str) -> str:
    q = query.strip()
    if not q:
        raise TvError("пустой поисковый запрос")
    enc = quote_plus(q)
    if style == "scheme":
        return f"youtube://search?query={enc}"
    url = f"https://www.youtube.com/results?search_query={enc}"
    return url + "&method=play" if play else url


def check_link(url: str) -> str:
    """Validate a YouTube link and return it rebuilt from its parsed parts."""
    if any(c == "\\" or c.isspace() or ord(c) < 32 or ord(c) == 127 for c in url):
        raise TvError("разрешены только ссылки YouTube")
    try:
        parsed = urlparse(url)
        port = parsed.port
    except ValueError:
        raise TvError("разрешены только ссылки YouTube") from None
    host = (parsed.hostname or "").lower()
    if (
        parsed.scheme not in ("http", "https")
        or host not in YOUTUBE_HOSTS
        or "@" in parsed.netloc
        or port is not None
    ):
        raise TvError("разрешены только ссылки YouTube")
    return urlunparse(
        (parsed.scheme, host, parsed.path, parsed.params, parsed.query, parsed.fragment)
    )
