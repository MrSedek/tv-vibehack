from pathlib import Path

import pytest

from tvmcp.config import load_config
from tvmcp.errors import TvError

BASE = {"TV_HOST": "192.168.1.5", "MCP_TOKEN": "t"}


def test_defaults():
    c = load_config(BASE, need_token=True)
    assert c.tv_host == "192.168.1.5"
    assert c.token == "t"
    assert c.state_dir == Path("/state")
    assert c.client_name == "home-ai (NAS)"
    assert c.port == 8000
    assert c.host == "0.0.0.0"
    assert c.lampa_settle_s == 1.5
    assert c.lampa_package == "top.rootu.lampa"
    assert c.youtube_link_style == "https"


def test_missing_tv_host():
    with pytest.raises(TvError, match="TV_HOST"):
        load_config({"MCP_TOKEN": "t"}, need_token=False)


def test_missing_token_when_needed():
    with pytest.raises(TvError, match="MCP_TOKEN"):
        load_config({"TV_HOST": "h"}, need_token=True)
    assert load_config({"TV_HOST": "h"}, need_token=False).token is None


def test_forbidden_packages_parsed():
    c = load_config({**BASE, "FORBIDDEN_PACKAGES": "a, b"}, need_token=True)
    assert c.forbidden_packages == frozenset({"a", "b"})


def test_bad_youtube_style():
    with pytest.raises(TvError):
        load_config({**BASE, "YOUTUBE_LINK_STYLE": "ftp"}, need_token=True)
