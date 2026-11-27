"""Safe YouTube links."""

from urllib.parse import quote_plus, urlparse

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
    parsed = urlparse(url)
    if parsed.scheme not in ("http", "https") or parsed.hostname not in YOUTUBE_HOSTS:
        raise TvError("разрешены только ссылки YouTube")
    return url
