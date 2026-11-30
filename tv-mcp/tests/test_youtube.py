from urllib.parse import parse_qs, urlparse

import pytest

from tvmcp.errors import TvError
from tvmcp.youtube import check_link, search_link

ENC = "%D0%BE%D0%B1%D0%B7%D0%BE%D1%80+Model+Y"


def test_https():
    assert search_link("обзор Model Y", play=False, style="https") == (
        "https://www.youtube.com/results?search_query=" + ENC
    )


def test_play():
    assert search_link("обзор Model Y", play=True, style="https").endswith(
        ENC + "&method=play"
    )


def test_scheme():
    assert search_link("обзор Model Y", play=False, style="scheme") == (
        "youtube://search?query=" + ENC
    )


def test_search_link_escapes_specials():
    url = search_link('  a&b #c+d "e"\n😀  ', play=False, style="https")
    q = parse_qs(urlparse(url).query)["search_query"]
    assert q == ['a&b #c+d "e"\n😀']


def test_empty_query():
    with pytest.raises(TvError):
        search_link("   ", play=False, style="https")


@pytest.mark.parametrize(
    "url",
    [
        "https://www.youtube.com/watch?v=x",
        "https://youtu.be/x",
        "http://m.youtube.com/@chan",
    ],
)
def test_check_ok(url):
    assert check_link(url) == url


@pytest.mark.parametrize(
    "url",
    [
        "https://evil.com/?youtube.com",
        "https://youtube.com.evil.com/",
        "javascript:alert(1)",
        "intent://x",
        "file:///etc/passwd",
    ],
)
def test_check_rejected(url):
    with pytest.raises(TvError):
        check_link(url)


@pytest.mark.parametrize(
    "url",
    [
        "https://evil.com\\@youtube.com/",
        "https://user@youtube.com/x",
        "https://youtube.com:8443/x",
        "https://www.youtube.com/a b",
        "https://www.youtube.com/a\nb",
        "https://youtube.com:abc/",
    ],
)
def test_check_rejects_tricks(url):
    with pytest.raises(TvError):
        check_link(url)


def test_check_normalizes():
    assert check_link("HTTPS://WWW.YouTube.com/watch?v=x#t") == (
        "https://www.youtube.com/watch?v=x#t"
    )
