import pytest

from tvmcp import __main__ as cli
from tvmcp.errors import QR_NEED_TOKEN, QR_NEED_URL, QR_BAD_URL, QR_WARNING
from tvmcp.qr import tolk_link

LINK = (
    "eu.sedek.tolk://mcp/add?url=https%3A%2F%2Ftv-mcp.nas.sedek.eu%2Fmcp&name=%D0%A2%D0%92"
    "&header=Authorization%3A%20Bearer%20a%2Bb%2Fc%3D"
)


@pytest.fixture(autouse=True)
def env(monkeypatch):
    for k in ("TV_HOST", "MCP_TOKEN", "PUBLIC_URL"):
        monkeypatch.delenv(k, raising=False)


def test_tolk_link_exact():
    assert tolk_link("https://tv-mcp.nas.sedek.eu/mcp", "ТВ", "a+b/c=") == LINK


def test_qr_needs_token(capsys):
    assert cli.main(["qr", "--url", "https://x/mcp"]) == 2
    assert QR_NEED_TOKEN in capsys.readouterr().err
    assert QR_NEED_TOKEN == "нужен MCP_TOKEN"


def test_qr_needs_url(capsys, monkeypatch):
    monkeypatch.setenv("MCP_TOKEN", "t")
    assert cli.main(["qr"]) == 2
    assert QR_NEED_URL in capsys.readouterr().err
    assert QR_NEED_URL == "нужен адрес: --url или PUBLIC_URL"


def test_qr_bad_url(capsys, monkeypatch):
    monkeypatch.setenv("MCP_TOKEN", "t")
    assert cli.main(["qr", "--url", "ftp://x"]) == 2
    assert QR_BAD_URL in capsys.readouterr().err
    assert QR_BAD_URL == "адрес должен начинаться с https:// или http://"


def test_qr_prints_code_and_warning(capsys, monkeypatch):
    monkeypatch.setenv("MCP_TOKEN", "t")
    monkeypatch.setenv("PUBLIC_URL", "https://tv-mcp.nas.sedek.eu/mcp")
    assert cli.main(["qr"]) == 0
    out = capsys.readouterr().out
    assert QR_WARNING in out
    assert QR_WARNING == "В QR-коде токен доступа к ТВ: сканируйте его в Tolk, не системной камерой, и не пересылайте снимок."
    assert len(out.strip().splitlines()) > 10


def test_qr_url_option_overrides_env(capsys, monkeypatch):
    monkeypatch.setenv("MCP_TOKEN", "t")
    monkeypatch.setenv("PUBLIC_URL", "ftp://bad")
    assert cli.main(["qr", "--url", "http://nas/mcp", "--name", "Дом"]) == 0
