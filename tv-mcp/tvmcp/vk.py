"""Safe VK Video links."""

from urllib.parse import urlparse, urlunparse

from .errors import VK_ONLY_LINKS, TvError

VK_HOSTS = {"vk.com", "www.vk.com", "m.vk.com", "vkvideo.ru", "www.vkvideo.ru"}


# VK's own scheme: opens the search screen with an empty field (VK takes no text from outside).
SEARCH_SCREEN = "vkvideo://video/search"


def check_link(url: str) -> str:
    """Validate a VK Video link (vk.com/video… or vkvideo.ru/video…) and return it rebuilt from its parts."""
    if any(c == "\\" or c.isspace() or ord(c) < 32 or ord(c) == 127 for c in url):
        raise TvError(VK_ONLY_LINKS)
    try:
        parsed = urlparse(url)
        port = parsed.port
    except ValueError:
        raise TvError(VK_ONLY_LINKS) from None
    host = (parsed.hostname or "").lower()
    if (
        parsed.scheme not in ("http", "https")
        or host not in VK_HOSTS
        or "@" in parsed.netloc
        or port is not None
        or not parsed.path.startswith("/video")
        or "%2e" in parsed.path.lower()  # no encoded dots: "/video/%2e%2e/away" climbs out of /video
        or ".." in parsed.path.split("/")
    ):
        raise TvError(VK_ONLY_LINKS)
    return urlunparse((parsed.scheme, host, parsed.path, parsed.params, parsed.query, parsed.fragment))
