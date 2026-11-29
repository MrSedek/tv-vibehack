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


def test_blank_values_fall_back_to_defaults():
    blank = {k: "  " for k in (
        "FORBIDDEN_PACKAGES", "LAMPA_PACKAGE", "STATE_DIR", "CLIENT_NAME",
        "HOST", "PORT", "APP_SETTLE_TIMEOUT_S", "YOUTUBE_LINK_STYLE")}
    blank["FORBIDDEN_PACKAGES"] = ""
    c = load_config({**BASE, **blank}, need_token=True)
    assert "com.android.vending" in c.forbidden_packages
    assert c.lampa_package == "top.rootu.lampa"
    assert c.state_dir == Path("/state")
    assert c.port == 8000 and c.host == "0.0.0.0"
    assert c.app_settle_timeout_s == 2.8
    assert "android" in c.forbidden_packages
    assert c.youtube_link_style == "https"


def test_blank_required_vars_error():
    with pytest.raises(TvError, match="TV_HOST"):
        load_config({"TV_HOST": " ", "MCP_TOKEN": "t"}, need_token=True)
    with pytest.raises(TvError, match="MCP_TOKEN"):
        load_config({"TV_HOST": "h", "MCP_TOKEN": ""}, need_token=True)


@pytest.mark.parametrize("env", [
    {"PORT": "0"}, {"PORT": "70000"}, {"PORT": "x"},
    {"APP_SETTLE_TIMEOUT_S": "-1"}, {"APP_SETTLE_TIMEOUT_S": "nan"},
    {"APP_SETTLE_TIMEOUT_S": "inf"}, {"APP_SETTLE_TIMEOUT_S": "6"}, {"APP_SETTLE_TIMEOUT_S": "5.01"},
])
def test_bad_numbers(env):
    with pytest.raises(TvError):
        load_config({**BASE, **env}, need_token=True)


def test_settle_timeout_up_to_five_seconds():
    assert load_config({**BASE, "APP_SETTLE_TIMEOUT_S": "5"}, need_token=True).app_settle_timeout_s == 5.0
    with pytest.raises(TvError, match="APP_SETTLE_TIMEOUT_S"):
        load_config({**BASE, "APP_SETTLE_TIMEOUT_S": "6"}, need_token=True)


def test_app_defaults_and_overrides():
    c = load_config(BASE, need_token=True)
    assert (c.youtube_app, c.vk_app, c.vk_search) == ("org.smarttube.beta", "com.vk.tv", "link")
    c = load_config({**BASE, "YOUTUBE_APP": "a.b", "VK_APP": "c.d", "VK_SEARCH": "search"}, need_token=True)
    assert (c.youtube_app, c.vk_app, c.vk_search) == ("a.b", "c.d", "search")
    c = load_config({**BASE, "YOUTUBE_APP": " ", "VK_APP": "", "VK_SEARCH": " "}, need_token=True)
    assert (c.youtube_app, c.vk_app, c.vk_search) == ("org.smarttube.beta", "com.vk.tv", "link")
    with pytest.raises(TvError, match="VK_SEARCH"):
        load_config({**BASE, "VK_SEARCH": "x"}, need_token=True)


def test_app_none_or_off_means_plain_link():
    for word in ("none", "OFF", " None "):
        c = load_config({**BASE, "YOUTUBE_APP": word, "VK_APP": word}, need_token=True)
        assert c.youtube_app == "" and c.vk_app == ""
