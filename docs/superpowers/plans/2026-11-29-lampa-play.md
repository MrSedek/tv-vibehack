# «Включи фильм» и разделы Lampa: план реализации

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Одна команда MCP включает фильм или сериал в Lampa через Online Mod и продолжает с места; полка
«Продолжить» делает то же; отдельная команда открывает разделы Lampa.

**Architecture:** Плагин `lampa-remote/plugin.js` получает команды `find`, `watch`, `open`; мост (1.5) их
проверяет и передаёт, ждёт `watch` дольше, а полка ставит `watch` в очередь; `tv-mcp` решает «какой вариант»
чистой функцией и даёт инструменты `lampa_play` и `lampa_open`.

**Tech Stack:** плагин — ES5, `node --test`, `server.py` (Python stdlib) как стенд тестов; мост — Java 17,
Android SDK 34, `org.json`, JUnit 4; `tv-mcp` — Python 3.12, uv, `mcp` 2.3.0, pytest + anyio.

**Spec:** `docs/superpowers/specs/2026-11-29-lampa-play-design.md` (утверждён 2026-11-29); основной дизайн —
`docs/superpowers/specs/2026-11-26-tv-mcp-design.md`.

## Global Constraints

- Ветка `tv-mcp`, основной чекаут `/Volumes/Data/_pet-projects/tv-vibehack`. Не меняются: `launcher/app`,
  `companion/`, `tools/companion.py`, `tools/tv.py`. Ничего не пушится.
- Мост: без новых runtime-зависимостей; тесты — только `junit 4.13.2` и `org.json`; код и комментарии
  по-английски, в стиле файлов моста. Версия моста: `versionCode 6`, `versionName '1.5'`.
- `plugin.js` — ES5 (без `let`/`const`, стрелок, классов, шаблонных строк). Константы плагина:
  `WATCH_LIST_MS = 20000`, `NEXT_AT_PERCENT = 90`.
- Команды (одинаковые имена в протоколе моста, в `server.py` и в плагине):
  - клиент моста шлёт `{"t":"lampa","op":"find","query":…}`, `{"t":"lampa","op":"watch","id":<tmdb>,"type":"movie"|"tv"}`,
    `{"t":"lampa","op":"open","section":…}`;
  - плагин получает `{"cmd":"find","query"}`, `{"cmd":"watch","card","type"}`, `{"cmd":"open","section"}`;
  - проверки: `query` — строка, после обрезки 1–200 символов; `id`/`card` — целое 1…10⁹; `type` — `movie`
    или `tv`; `section` ∈ `history`, `bookmarks`, `likes`, `later`, `main`, `movies`, `series`;
  - ответ плагина `{id, ok, error?, screen, data?}`; мост и `server.py` передают `data` как есть.
- Ожидание ответа плагина: `watch` — 30000 мс, остальные — 5000 мс (мост и `server.py`). `tv-mcp`: таймаут
  ответа моста для `watch` — 32 с; после `watch` ждать Lampa в `now` до 15 с; после `tv_continue` для Lampa —
  до 30 с.
- Коды ошибок плагина: `no_online_mod`, `no_sources`, `ambiguous_source`, `season_done`, `settings`,
  `not found`, `bad section`.
- Тексты `tv-mcp` (константы в `tvmcp/errors.py`, дословно):
  - `LAMPA_NO_ONLINE_MOD` = «в Lampa нет Online Mod»
  - `lampa_no_sources(title)` = «Online Mod не нашёл источников для «{title}»»
  - `LAMPA_SEASON_DONE` = «последняя серия сезона уже досмотрена»
  - `lampa_nothing_found(query)` = «ничего не нашлось по запросу «{query}»»
  - `LAMPA_AMBIGUOUS_SOURCE` = «Online Mod нашёл несколько похожих — выберите на экране»
  - `LAMPA_TIMECODE_AGAIN` = «в настройках Lampa стоит «начинать заново» — фильм начат сначала»
  - `LAMPA_SHELF_NOT_PLAYING` = «Lampa открыта, но не заиграла — посмотри на экран»
  - `LAMPA_CHOOSE_NOTE` = «нашлось несколько вариантов: спроси владельца и вызови lampa_play с card и type»
  - `LAMPA_PLAY_ONE_OF` = «нужно ровно одно: query или card»
  - `LAMPA_CARD_NEEDS_TYPE` = «с card нужен type: movie или tv»
- Инструменты MCP: новые `lampa_play`, `lampa_open`; аннотации `readOnlyHint=False`, `destructiveHint=False`;
  описания по-английски. Остальные инструменты не переименовываются.
- `ctl play` (телефон, системная сессия, `tv_media`) по-прежнему только продолжает плеер.
- Перед тем как что-то нажать, открыть или установить на ТВ, предупредить владельца в чате.
- Коммиты заканчиваются строкой `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

1. Название с `ё`, регистром и знаками («Ёлки», «Терминатор 2: Судный день») — точное совпадение находится.
   Тест: `test_choose.py::test_choose_normalizes_case_yo_punctuation` (Task 5).
2. Online Mod показал похожие фильмы вместо серий — первый вслепую не нажимается. Тест:
   `test_plugin.mjs` «watch picks the similar that matches the card» и «watch refuses ambiguous similars» (Task 3).
3. Последняя серия досмотрена: есть следующая — включается она; нет — `season_done`, ничего не запущено.
   Тесты: «watch moves past a finished episode», «watch stops at a finished season» (Task 3).
4. Холодный запуск Lampa с полки: `watch` без ответа ждёт в очереди и срабатывает; при `no_online_mod` —
   открывается карточка. Тесты: `LampaShelfTest.watchCommandFromMediaId` (Task 4), «watch without an id falls
   back to the card» (Task 3).
5. `ctl play` не запускает фильм, а продолжает плеер. Тест: «play still resumes the player» (Task 3).

---

## File Structure

```
lampa-remote/server.py, tests/test_server.py                 Task 2 (find/watch/open: checks, waits, data)
lampa-remote/plugin.js, tests/test_plugin.mjs                Task 2 (find, open), Task 3 (watch)
launcher/bridge/build.gradle                                  Task 4 (1.5)
launcher/bridge/src/main/java/com/gathin/tvbridge/
  Wire.java, LampaHub.java, TvHost.java, LampaShelf.java, TrampolineActivity.java   Task 4
launcher/bridge/src/test/java/com/gathin/tvbridge/
  WireTest.java, LampaHubTest.java, LampaShelfTest.java      Task 4
tv-mcp/tvmcp/choose.py (новый), tv.py, tools.py, bridge.py, errors.py, README.md      Task 5
tv-mcp/tests/test_choose.py (новый), test_tools.py           Task 5
tv-mcp/tvmcp/vk.py (новый), app.py, youtube.py, config.py   Task 7 (порядок: 3 → 4 → 5 → 7 → 6)
docs/superpowers/notes/2026-11-29-lampa-play-spike.md        Task 1, Task 6
```

## Как запускать

- Плагин: `node --test lampa-remote/tests/test_plugin.mjs`; сервер: `python3 -m unittest discover -s lampa-remote/tests`.
- Мост: `cd launcher && JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home ./gradlew :bridge:testDebugUnitTest -q --console=plain`.
- tv-mcp: `cd tv-mcp && uv run pytest -q`.
- Установка моста (только контролёр, Task 6): как в `docs/runbooks/tv-mcp-nas.md`, шаг 1 (только мост,
  `pm install -r`; при `Failure` — стоп, никогда не `pm uninstall`).

---

### Task 1: Спайк на стике — экраны Online Mod

С владельцем (контролёр, не субагент). Нужен перезапуск Lampa — спросить, можно ли прервать просмотр.

**Files:** Create `docs/superpowers/notes/2026-11-29-lampa-play-spike.md`.

**Interfaces — Produces:** блок, который читает Task 3:

```
## Значения для watch
ONLINE_BUTTON_TEXT=<текст кнопки Online Mod на карточке>
MOVIE_ITEM_EXAMPLE=<текст пункта фильма в списке Online Mod>
EPISODE_ITEM_EXAMPLE=<текст пункта серии>
SIMILARS_EXAMPLE=<текст пункта в списке похожих | не встретилось>
MENUS_AFTER_PRESS=<какие меню появляются после нажатия пункта | нет>
SOURCE_LOAD_S=<наибольшее время до появления пунктов>
TIMECODE=<значение настройки продолжения просмотра в Lampa>
```

- [ ] **Step 1:** перезапустить Lampa (`am force-stop top.rootu.lampa`, открыть с главного экрана); `companion.py
  watch --for 10` → `lampa_state` `connected: true`; плагин моста 1.4 на связи.
- [ ] **Step 2:** временный скрипт в scratchpad (импортирует `tools/companion.py`, не меняя его) шлёт по
  каналу моста `{"t":"lampa","op":…}`: `search` «Интерстеллар» → `select` результата → карточка → `screen`
  (текст кнопки Online Mod) → `select` её → `screen` раз в секунду до пунктов (время загрузки) → записать
  тексты; то же для начатого сериала («Ясновидец»): какой пункт в фокусе, как выглядит пометка просмотра.
- [ ] **Step 3:** нажать пункт фильма → что на экране (меню озвучки/качества, окно «Начать с…», плеер);
  выйти «Назад». Найти фильм, где Online Mod показывает похожие (например «Дюна»), — записать вид.
- [ ] **Step 4:** владелец смотрит в настройках Lampa значение продолжения просмотра (таймкод) — записать.
- [ ] **Step 5:** записать файл и commit `"Record Online Mod's screens for lampa_play"`.

---

### Task 2: `server.py` и плагин — `find`, `open`; общий стенд для `watch`

**Files:** Modify `lampa-remote/server.py`, `lampa-remote/plugin.js`, `lampa-remote/tests/test_server.py`,
`lampa-remote/tests/test_plugin.mjs`.

**Interfaces:**
- Consumes: `parse_ui_command` и ожидание ответа в `server.py`; `runUi`, `answer`, `UI_COMMANDS` в плагине.
- Produces: `server.py` принимает `find`/`watch`/`open` (проверки из Global Constraints, `watch` ждёт 30 с),
  отдаёт `data` ответа; плагин выполняет `find` и `open`; `answer(id, ok, error, data)` добавляет `data`.

- [ ] **Step 1: Тесты сервера** — `test_server.py`: `test_find_watch_open_are_checked` (пустой `query`,
  `card` 0 и 10⁹+1, `type` `show`, `section` `settings` → 400), `test_watch_waits_longer` (ответ плагина через
  6 с на `watch` доходит, на `search` — таймаут), `test_answer_passes_data`.
- [ ] **Step 2: Тесты плагина** — `test_plugin.mjs`: «find returns candidates» (фейковый поиск TMDB даёт фильм
  и сериал → `data.items` с `{id, type, title, original_title, year}`, не больше 10); «find with nothing found
  answers ok with no items»; «open history uses historyActivity» (`Lampa.Favorite.historyActivity` вызван,
  `Activity.push` получил его объект); «open bookmarks pushes favorite book»; «open refuses while settings are
  open» (`error: 'settings'`).
- [ ] **Step 3:** убедиться, что падают.
- [ ] **Step 4: Реализация.** В плагине `find`: список из поиска TMDB через Lampa — первый доступный из
  `Lampa.Api.sources.tmdb.search`, `Lampa.TMDB.api('search/multi?…')`, иначе `Lampa.Api.search` (первый фильм и
  первый сериал); тип по `media_type` или по полям карточки, как `cardInfo`. `open`: `history` —
  `Lampa.Favorite.historyActivity()`, если есть, иначе `{component:'favorite', type:'history'}`; `bookmarks`/
  `likes`/`later` — `favorite` с `book`/`like`/`wath`; `main`, `movies`, `series` — объекты, которыми их открывает
  меню Lampa. `find` и `open` отвечают асинхронно (после ответа поиска / после `SCREEN_DELAY_MS`).
- [ ] **Step 5:** тесты зелёные; **Step 6: Commit** `"lampa-remote: find titles and open Lampa's sections"`.

---

### Task 3: Плагин — `watch`

**Files:** Modify `lampa-remote/plugin.js`, `lampa-remote/tests/test_plugin.mjs`.

**Interfaces:**
- Consumes: Task 1 «Значения для watch»; `answer(id, ok, error, data)` (Task 2); `settingsOpen()`.
- Produces: `watch {card, type, id?}`; с `id` — ответ `data = {title, item, resume_s, timecode}` или ошибка;
  без `id` — то же без ответа, при `no_online_mod` — открыть карточку (как `open_card`).

Алгоритм — по дизайну («Плагин», шаги 1–7): нет `online_mod` → `no_online_mod`; полная карточка через Lampa;
`Activity.push` как у кнопки Online Mod; ждать `.selector.online` до `WATCH_LIST_MS`; похожие фильмы —
выбрать совпавший по году и названию/оригиналу и ждать снова в том же сроке, иначе `ambiguous_source`; пункт —
тот, что в фокусе; у сериала при проценте ≥ `NEXT_AT_PERCENT` — следующий, нет следующего → `season_done`;
`hover:enter`; меню озвучки/качества — первый пункт; окно «Начать с…» не трогать; `resume_s` — позиция при
0 < процент < 90 и таймкоде не `again`, иначе `null`. Отказ при открытых настройках — как у `select`.

- [ ] **Step 1: Тесты** (фейковые Lampa, `online_mod` и DOM-пункты в стиле Task 1): «watch plays the focused
  movie item»; «watch reports resume_s from the timeline»; «watch with timecode again reports no resume»;
  «watch moves past a finished episode»; «watch stops at a finished season» (`season_done`, `hover:enter` не
  было); «watch picks the similar that matches the card»; «watch refuses ambiguous similars»
  (`ambiguous_source`); «watch takes the first item of a voice menu»; «watch without online_mod»
  (`no_online_mod`); «watch times out without sources» (`no_sources`, срок подменён в тесте); «watch without
  an id falls back to the card» (без `online_mod` → `Activity.push` с `component: 'full'`); «watch refuses
  while settings are open»; «play still resumes the player» (`{cmd:'play'}` при открытом плеере →
  `PlayerVideo.play`, `Activity.push` не вызван).
- [ ] **Step 2:** убедиться, что падают; **Step 3:** реализация; **Step 4:** тесты зелёные (плагин и сервер).
- [ ] **Step 5: Commit** `"lampa-remote: watch a title through Online Mod and pick up where it stopped"`.

---

### Task 4: Мост — `find`, `watch`, `open`; полка включает; 1.5

**Files:** Modify `Wire.java`, `LampaHub.java`, `TvHost.java`, `LampaShelf.java`, `TrampolineActivity.java`,
`build.gradle`; тесты `WireTest`, `LampaHubTest`, `LampaShelfTest`.

**Interfaces:**
- Consumes: протокол из Global Constraints; плагин (Task 2–3).
- Produces: `Wire` принимает три операции и строит команды; `Wire.lampa(result)` передаёт `data`;
  `LampaHub.ask(JSONObject command, long waitMs)` (старый `ask(command)` = с 5000 мс), `LampaHub.WATCH_WAIT_MS =
  30_000`; `TvHost.lampa` ждёт `WATCH_WAIT_MS` для `watch`; `LampaShelf.watchCommand(String mediaId)` вместо
  `openCommand` → `{cmd:"watch", card, type}`; трамплин ставит её в очередь.
- Produces (дополнение «какое приложение для чего»): трамплин понимает `tvbridge://open?app=<пакет>&url=<ссылка>`
  (`ACTION_VIEW` с этим пакетом; только `http`/`https`) и `tvbridge://open?app=<пакет>&search=<запрос>`
  (`ACTION_SEARCH` с `SearchManager.QUERY`, 1–200 символов); пакет не установлен — как сейчас для `app`.

- [ ] **Step 1: Тесты** — `WireTest.lampaFindWatchOpenParse` (поля и команды), `WireTest.lampaNewOpsRejectBad`
  (пустой `query`, `id` 0, `type` `show`, `section` `settings`, `section` не строка), `WireTest.lampaAnswerPassesData`;
  `LampaHubTest.askWaitsAsLongAsAsked` (ответ через 100 мс: `ask(c, 50)` — `TIMEOUT`, `ask(c, 500)` — `OK`);
  `LampaShelfTest.watchCommandFromMediaId` (`tmdb:tv:1399` → `{cmd:"watch", card:1399, type:"tv"}`; плохие id →
  `null`); `TrampolineLinkTest` — разбор `app`+`url` (не http/https — отказ) и `app`+`search` (пустой, 201 символ
  — отказ).
- [ ] **Step 2:** падают; **Step 3:** реализация, `versionCode 6`, `versionName '1.5'`; **Step 4:** все тесты
  моста зелёные, `:bridge:assembleDebug` собирается (плагин упаковывается).
- [ ] **Step 5: Commit** `"Bridge 1.5: find, watch and open for Lampa; the shelf plays Lampa"`.

---

### Task 5: tv-mcp — `lampa_play`, `lampa_open`, полка с Lampa

**Files:** Create `tv-mcp/tvmcp/choose.py`, `tv-mcp/tests/test_choose.py`; Modify `tvmcp/tv.py`, `tvmcp/tools.py`,
`tvmcp/bridge.py` (если нужен таймаут на вызов), `tvmcp/errors.py`, `README.md`, `tests/test_tools.py`.

**Interfaces:**
- Consumes: `Tv._lampa(op, **fields)`, `BridgeClient.lampa_op(op, *, timeout, **fields)`, `BridgeClient.now`,
  `Tv.continue_item`, `_check_lampa_reply`.
- Produces: `choose(items: list[dict], query: str, year: int | None = None, kind: str | None = None) ->
  tuple[dict | None, list[dict]]` (выбранный или `None`, и варианты); `Tv.lampa_play(query=None, card=None,
  kind=None, year=None) -> dict`; `Tv.lampa_open(section) -> dict`; инструменты `lampa_play(query, card, type,
  year)` и `lampa_open(section)`.

- [ ] **Step 1: Тесты** — `test_choose.py`: `test_choose_exact_title`, `test_choose_original_title`,
  `test_choose_normalizes_case_yo_punctuation` («ёлки» ↔ «Ёлки»; «терминатор 2 судный день» ↔ «Терминатор 2:
  Судный день»), `test_choose_two_exact_returns_choices` («Дюна» 1984 и 2021 → `None`, оба в вариантах),
  `test_choose_year_filter_picks_one` (тот же запрос с `year=2021` → 2021), `test_choose_kind_filter`,
  `test_choose_no_exact_returns_all`. `test_tools.py`: `test_lampa_play_exact_starts_watch` (фейковый мост:
  `find` → один точный → `watch` с `id`/`type`; `now` с Lampa → ответ с `playing`, `item`, `resumed_from`),
  `test_lampa_play_returns_choices` (два точных → `choose` и `note` = `LAMPA_CHOOSE_NOTE`, `watch` не было),
  `test_lampa_play_card_skips_find`, `test_lampa_play_one_of` и `test_lampa_play_card_needs_type`,
  `test_lampa_play_maps_plugin_errors` (четыре кода → четыре текста), `test_lampa_play_timecode_again_note`,
  `test_lampa_play_nothing_found`, `test_lampa_open_sections` (каждый раздел доходит до моста; чужой — отказ
  pydantic), `test_continue_lampa_waits_for_playing` (после ключа полки — ответ с `playing`; не заиграла за 30 с
  (подменённых) — `note` = `LAMPA_SHELF_NOT_PLAYING`), `test_new_lampa_tools_annotations`.
- [ ] **Step 2:** падают; **Step 3:** реализация (`watch` — через `_lampa` с таймаутом моста 32 с; ожидания
  `now` — по Global Constraints; описание `lampa_play` по дизайну); README — строки двух инструментов.
- [ ] **Step 4:** `uv run pytest -q` зелёный; **Step 5: Commit** `"tv-mcp: lampa_play and lampa_open; the shelf plays Lampa"`.

---

### Task 7: tv-mcp — какое приложение для чего

**Files:** Modify `tv-mcp/tvmcp/app.py` (инструкции сервера), `tvmcp/tools.py`, `tvmcp/tv.py`, `tvmcp/config.py`,
`tvmcp/youtube.py`, `tvmcp/errors.py`, `README.md`; Create `tvmcp/vk.py`; тесты.

**Interfaces:**
- Consumes: трамплин `open?app=&url=` и `open?app=&search=` (Task 4); `Tv._open`, конфиг.
- Produces: инструкции MCP-сервера с тремя правилами (дизайн, «Дополнение»); `youtube` открывает ссылку через
  мост в `YOUTUBE_APP` (по умолчанию `org.smarttube.beta`), мост недоступен — обычной ссылкой; инструмент
  `vk_video(query: str | None, url: str | None)` в `VK_APP` (по умолчанию `com.vk.tv`): ссылка — только
  `vk.com/video…`/`vkvideo.ru/video…` (иначе «разрешены только ссылки VK Видео»), поиск — способ из переменной
  `VK_SEARCH` (`link` — `https://vk.com/video?q=…` через `url`; `search` — через `search`), по умолчанию `link`.

- [ ] **Step 1: Тесты** — инструкции сервера содержат три правила (`initialize` отдаёт `instructions`);
  `test_youtube_opens_in_smarttube_beta` (ссылка уходит в `tvbridge://open?app=org.smarttube.beta&url=…`, кодировка
  запроса сохранена); `test_youtube_without_bridge_uses_plain_link`; `test_vk_video_link_checked` (чужой хост,
  `javascript:`, userinfo — отказ); `test_vk_video_search_link` и `test_vk_video_search_intent` (по `VK_SEARCH`);
  `test_vk_video_one_of`; описания и аннотации новых инструментов.
- [ ] **Step 2:** падают; **Step 3:** реализация; **Step 4:** `uv run pytest -q`; **Step 5: Commit**
  `"tv-mcp: SmartTube beta for YouTube, vk_video for VK, and which app for what"`.

---

### Task 6: Мост 1.5 на стике и проверка с владельцем

Контролёр, с владельцем. Предупредить: перезапуск Lampa прервёт просмотр.

**Files:** Modify (если понадобится) плагин, мост, `tv-mcp` и их тесты; `docs/superpowers/notes/2026-11-29-lampa-play-spike.md`
(раздел «На стике»).

- [ ] **Step 1:** установить мост 1.5 (runbook, шаг 1), перезапустить Lampa; `lampa_state connected: true`.
- [ ] **Step 2:** через временный скрипт моста — `find` «Интерстеллар», «Ясновидец», «Дюна»: варианты и годы.
- [ ] **Step 3:** `watch` начатого фильма — продолжился с места; не начатого — с начала; начатого сериала —
  последняя серия или следующая после досмотренной; досмотренный сезон — `season_done`.
- [ ] **Step 4:** меню после нажатия у двух-трёх источников; время загрузки укладывается в 20 с (иначе поднять
  `WATCH_LIST_MS` и ожидания по цепочке, с тестами).
- [ ] **Step 5:** каждый раздел `open`; полка лаунчера (Lampa закрыта и открыта) и `tv_continue` — включается.
- [ ] **Step 5b:** `youtube` — поиск открывается в SmartTube beta без выбора приложения; `vk_video` — какой способ
  поиска (`link` или `search`) показывает результаты; записать и выставить `VK_SEARCH` по умолчанию (с тестом).
- [ ] **Step 6:** записать находки; правки кода — через ревью задачи; обновить `tv-mcp` на NAS — владелец по
  runbook (шаги 2.1 и «Обновление»).
- [ ] **Step 7: Commit** находок и правок.
