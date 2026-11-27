import pytest

from tvmcp.errors import TvError
from tvmcp.keys import ALWAYS_ALLOWED, PRESSABLE, normalize_key


def test_normalize():
    assert normalize_key("dpad_up") == "DPAD_UP"
    assert normalize_key("KEYCODE_HOME") == "HOME"
    assert normalize_key(" media_play_pause ") == "MEDIA_PLAY_PAUSE"


@pytest.mark.parametrize("name", ["POWER", "SETTINGS", "VOLUME_UP", "FOO"])
def test_rejected(name):
    with pytest.raises(TvError) as e:
        normalize_key(name)
    assert "DPAD_UP" in str(e.value)


def test_sets():
    assert ALWAYS_ALLOWED == {"BACK", "HOME"}
    assert "BACK" in PRESSABLE and "MEDIA_STOP" in PRESSABLE
