"""TvError and all user-facing texts of the MCP server (verbatim)."""


class TvError(Exception):
    """An error whose message is shown to the user as is."""


FORBIDDEN_SCREEN = "на экране системные настройки — это владелец делает сам с пульта"
FORBIDDEN_APP = "системные настройки и магазин владелец открывает сам с пульта"
LAMPA_SETTINGS = "в Lampa открыты настройки — это владелец делает сам с пульта"
LAMPA_OFFLINE_KEYS = (
    "плагин Lampa не на связи: в Lampa доступны только медиаклавиши, «Назад» и «Домой»"
)
UNKNOWN_SCREEN = (
    "не знаю, что на экране: доступны только медиаклавиши, «Назад» и «Домой»"
)
POWER_ON = "ТВ включится примерно через 4 секунды"
STICK_OFFLINE = (
    "стик не в сети: ТВ выключен, а keep_awake выключен, или стик обесточен"
)
BRIDGE_OFFLINE = "бридж не отвечает"
BRIDGE_REFUSED = "бридж отклонил запрос"
PAIR_TIMEOUT = "мост не подтвердил сопряжение: проверь, открылась ли ссылка на ТВ"
BRIDGE_CERT_CHANGED = "сертификат бриджа изменился: нужно заново tvmcp pair-bridge"
NEED_PAIR_BRIDGE = "нужно сопряжение: tvmcp pair-bridge"
NEED_PAIR_REMOTE = "нужно сопряжение: tvmcp pair-remote"
NOTHING_PLAYING = "сейчас ничего не играет"
LAMPA_PLUGIN_OFFLINE = "плагин Lampa не на связи: открой Lampa или перезапусти её"
LAMPA_NO_ANSWER = "Lampa не ответила: возможно, она не на переднем плане"
LAMPA_NOT_IN_FRONT = "Lampa не на экране"
CLOSE_ONLY_LAMPA = "закрыть плеер умеет только Lampa"
TV_ON_NOTE = (
    "Если ТВ включили своим пультом, tv_on остаётся false, пока что-нибудь не заиграет."
)
SKIP_TOO_FAR = "перемотка медиаклавишами — не больше 10 минут за раз"
KEY_NOT_ALLOWED = "эту кнопку нажимать нельзя"
LONG_NOT_ALLOWED = "долгое нажатие можно только для OK"
SKIP_NEED_MS = "для перемотки нужно указать ms"
KEYS_NO_SEEK = "этот плеер не сообщает позицию: точная перемотка недоступна"
KEYS_NO_EPISODES = "этот плеер не умеет переключать серии"
TV_ALREADY_ON = "ТВ уже включён"
TV_ALREADY_OFF = "ТВ уже выключен"
TV_TURNING_OFF = "ТВ выключается"
BAD_PACKAGE = "нужно имя пакета приложения, например com.example.app"
NO_SHELF_KEY = "не указан элемент полки: возьми key из tv_continue_list"
BAD_SHELF_KEY = "такого элемента нет на полке"
EMPTY_QUERY = "пустой поисковый запрос"
TEXT_CONTROL_CHARS = "в тексте не должно быть переводов строк и управляющих символов"
YOUTUBE_ONE_OF = "нужно ровно одно: query или url"
VK_ONE_OF = "нужно ровно одно: query или url"
VK_ONLY_LINKS = "разрешены только ссылки VK Видео"
LAMPA_SELECT_ONE_OF = "нужно ровно одно: text или index"
LAMPA_PLAY_ONE_OF = "нужно ровно одно: query или card"
LAMPA_CARD_NEEDS_TYPE = "с card нужен type: movie или tv"
LAMPA_NO_ONLINE_MOD = "в Lampa нет Online Mod"
LAMPA_SEASON_DONE = "последняя серия сезона уже досмотрена"
LAMPA_AMBIGUOUS_SOURCE = "Online Mod нашёл несколько похожих — выберите на экране"
LAMPA_TIMECODE_AGAIN = "в настройках Lampa стоит «начинать заново» — фильм начат сначала"
LAMPA_SHELF_NOT_PLAYING = "Lampa открыта, но не заиграла — посмотри на экран"
LAMPA_NOT_PLAYING_YET = "Lampa ещё не заиграла — посмотри на экран"
LAMPA_NO_SOURCES_GENERIC = "Online Mod не нашёл источников для выбранного фильма или сериала"
LAMPA_CHOOSE_NOTE = "нашлось несколько вариантов: спроси владельца и вызови lampa_play с card и type"


def lampa_no_sources(title: str) -> str:
    return f"Online Mod не нашёл источников для «{title}»"


def lampa_unknown_error(code: object) -> str:
    return f"Lampa ответила ошибкой: {code or 'неизвестно'}"


def lampa_nothing_found(query: str) -> str:
    return f"ничего не нашлось по запросу «{query}»"


VK_SEARCH_OPENED = "В VK открыт поиск: продиктуйте запрос кнопкой микрофона или наберите пультом — VK не принимает текст извне"
PRESS_TOO_MANY = "за один вызов — не больше 60 нажатий"
PRESS_TOO_LONG = "вызов длился дольше минуты — остановился"
BAD_NOW = "мост прислал непонятное состояние плеера"

# Command line
PAIR_CODE_PROMPT = "Код с экрана ТВ: "
REMOTE_PAIRED = "Remote service сопряжён"
BRIDGE_PAIRED = "мост сопряжён"
PAIR_WRONG_CODE = "код не подошёл: запусти сопряжение ещё раз"
PAIR_ABORTED = "сопряжение прервано"
PAIR_FAILED = "сопряжение не удалось"


def state_dir_unavailable(path: str, reason: str) -> str:
    return f"папка состояния недоступна: {path}: {reason}"


def unknown_action(action: str) -> str:
    return f"неизвестное действие «{action}»"


def player_cannot(action: str) -> str:
    return f"плеер не умеет это действие: {action}"

QR_NEED_TOKEN = "нужен MCP_TOKEN"
QR_NEED_URL = "нужен адрес: --url или PUBLIC_URL"
QR_BAD_URL = "адрес должен начинаться с https:// или http://"
QR_WARNING = "В QR-коде токен доступа к ТВ: сканируйте его в Tolk, не системной камерой, и не пересылайте снимок."
