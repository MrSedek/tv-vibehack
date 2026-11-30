# Спайк на стике для MCP-сервера ТВ

Стик Xiaomi TV Stick 4K (`MiTV-AYFR0`, Android 11, SDK 30), `192.168.1.155`. Спайк 2026-11-27, 22:20–22:45
CET, с владельцем. Наблюдатель — один клиент Remote service (`androidtvremote2` 0.3.2, сертификат
`tools/companion-state`), открытие экранов — через ADB. Задержки ниже включают задержку самого ADB, то есть
завышены.

## Два клиента Remote service (Step 3)

- Телефон (`192.168.1.18`: порт 6466 и мост 47321) и Mac были подключены одновременно, соединения
  `ESTABLISHED`, телефон не отключился ни при подключении Mac, ни за следующие 20 минут.
- Кнопки с Mac при подключённом телефоне доходят: `MEDIA_PLAY_PAUSE` (85) дважды переключил Lampa, мост
  видел `now paused` / `now playing`. `MEDIA_PAUSE` (127) в Lampa видимого действия не дал.
- Не проверено: кнопка из «Пульта» телефона в это время (владелец не успел) — проверить в Task 10.

## Что сообщает `current_app` (Step 4)

- Сразу после подключения: текущий пакет (`top.rootu.lampa`) и `is_on: true` приходят без ожидания смены
  приложения. `volume_info` — `max: 0` (громкость у ТВ по CEC).
- Все экраны настроек — `com.android.tv.settings`: главный экран настроек, Wi-Fi
  (`android.settings.WIFI_SETTINGS`), «Сведения» о приложении (`APPLICATION_DETAILS_SETTINGS`). Кнопка
  настроек (`KEYCODE_SETTINGS`) открывает полные настройки (`MainSettings`), отдельной боковой панели нет.
- Окно удаления приложения — `com.google.android.packageinstaller` (`UninstallerActivity`).
- Play Store — `com.android.vending` (и главный экран, и `market://details`). Окно покупки не встречалось.
- Выбор приложения для ссылки (`ResolverActivity`) — пакет `android`.
- Панели `com.android.systemui`: `cmd statusbar expand-notifications` на этом стике ничего не открывает,
  `current_app` не меняется.
- Долгое «Домой» через Remote service (`START_LONG`/`END_LONG`): ничего не открылось, фокус остался на
  лаунчере. Долгое «Домой» с настоящего пульта — не проверено.
- Lampa — `top.rootu.lampa`. «Назад» на стартовом экране открывает собственную панель Lampa «Выход» (внутри
  страницы, тот же пакет и то же окно). **Долгое «Назад» открывает родное меню оболочки Lampa** — второе окно
  того же пакета, `current_app` не меняется: «Обновить каналы Android TV», «Изменить адрес Lampa», «Изменить
  веб-браузер», «Резервирование и восстановление», «Включить удержание сокета», «Отключить поддержку
  плейлистов Kodi 22+», «Завершить работу». Это экран уровня настроек. `tv-mcp` сам его открыть не может
  (долгое нажатие — только OK), но если меню открыто, плагин должен сообщать `settings: true` (страница
  теряет фокус) — сделано в Task 9, проверка в Task 10.
- SmartTube — `org.smarttube.beta`; VK — `com.vk.tv`; HDrezka — `ru.astroapps.hdrezka`. Есть и второй
  SmartTube — `com.teamsmart.videomanager.tv` 30.48 (2025).
- Трамплин моста (`tvbridge://open?app=com.vk.tv`): `current_app` сразу `com.vk.tv`, пакет моста не
  появлялся.

Задержки (секунды, от команды ADB до смены `current_app`):

| Что | Холодный (5 замеров) | Тёплый |
|---|---|---|
| Настройки | 1.168, 1.338, 0.630, 0.552, 0.586 | 0.305 |
| Wi-Fi | 0.709, 0.583, 0.639, 0.572, 0.674 | 0.418 |
| «Сведения» | 0.634, 0.518, 0.489, 0.471, 0.458 | 0.205 |
| Кнопка настроек (`input keyevent 176`) | 1.387 | — |
| «Домой» → лаунчер (Remote service) | 0.19–0.75; из VK 2.009 | — |
| SmartTube / VK / HDrezka (`monkey`) | 1.94 / 2.05 / 1.81 | — |

## Ссылки YouTube (Step 5)

- `https://www.youtube.com/results?search_query=…`, `watch?v=…`, `youtube://search?query=…` и
  `vnd.youtube:` берут оба SmartTube, приложения по умолчанию нет — открывается выбор приложения
  (`android`). Владелец один раз выбирает SmartTube beta и «Всегда» (системная настройка, делает сам) —
  на 2026-11-29 ещё не выбрано.
- Ссылку `intent://…#Intent;…;package=…;end` Remote service не разбирает: `ActivityNotFoundException`, и он
  **разрывает соединение с клиентом** (`INVALID_ARGUMENT`). То же будет с любой ссылкой, которую никто не
  берёт.
- Стиль: `https` (его берут оба SmartTube; `scheme` ничем не лучше).

## Ссылки VK (Step 6)

- `https://vk.com/video-1_2` → `com.vk.tv/.presentation.base.links.TvLinkRedirectActivity` (по умолчанию).
- `https://vkvideo.ru/video-1_2` → только заглушка браузера, приложения нет.

## Медиасессия и медиакнопки (Step 7)

- На стике уже стоит мост 1.3 (versionCode 4) из ветки `phone-companion` (сессия `claude/practical-hypatia-
  loxgqv`): `LampaMirror` публикует медиасессию `lampa-remote` от имени моста. В 22:27 Lampa играла, а
  сессия была `active=false`, `state=0` (плагин тогда только что переоткрыли).
- «Media button session» при игре Lampa — `null`: медиаклавиши идут окну приложения спереди. Lampa сама
  обрабатывает `MEDIA_PLAY_PAUSE`.
- SmartTube при уходе с плеера («Домой») закрывает свою медиасессию — «SmartTube на паузе в фоне» не
  бывает, разводки «кто из двух среагировал» нет.
- Кто показывает сессию (приложение Google TV на телефоне, Home Assistant) — не проверено. Владелец
  2026-11-27 решил оставить системную сессию (перенос `LampaMirror` на наш хаб, Task 9); зритель и «ровно
  одна пауза» при активной сессии — проверка в Task 10.

## Значения для tv-mcp
FORBIDDEN_PACKAGES=com.android.tv.settings,com.android.vending,com.google.android.packageinstaller,com.android.packageinstaller,android
LAMPA_PACKAGE=top.rootu.lampa
YOUTUBE_LINK_STYLE=https
APP_SETTLE_TIMEOUT_S=2.8
MEDIA_SESSION=viewer: решение владельца оставить сессию (LampaMirror из phone-companion); кто показывает — Task 10

`APP_SETTLE_TIMEOUT_S`: наибольшая задержка открытия экрана настроек — 1.387 с (кнопка настроек; из
холодных запусков — 1.338 с), удвоено и округлено вверх до 0.1 — 2.8 с. `android` в списке запретов —
решение контролёра: выбор приложения по умолчанию — системная настройка, и в пакете `android` живут другие
системные окна.
