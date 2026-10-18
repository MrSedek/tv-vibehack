# Телефон-компаньон, ТВ-сторона: план реализации

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Бридж на стике отдаёт телефону по локальной сети «что играет», паузу и перемотку, полку
«Продолжить», список приложений и обложки; сопряжение подтверждается ссылкой `tvbridge://`, которую
открывает системный Remote service. Всё проверяется Python-клиентом `tools/companion.py` с Mac.

**Architecture:** Чистые Java-классы с логикой (`NowState`/`NowPlaying`, `Wire`, `PhoneRegistry`,
`PhoneSession`, `TrampolineLink`, `ArtCache`) покрыты JUnit. Android-обвязка (`NowSource`, `TvHost`,
`CompanionServer`, `TrampolineActivity`) живёт в процессе слушателя уведомлений `MediaWatchService`
и проверяется на стике через `tools/companion.py`.

**Tech Stack:** Java 17 source, Android SDK 34 (minSdk 26, targetSdk 29 — как сейчас), `org.json`,
`javax.net.ssl` + AndroidKeyStore, `NsdManager`; JUnit 4; Python 3 + `androidtvremote2` для клиента.

**Spec:** `docs/superpowers/specs/2026-10-19-phone-companion-design.md` — исполнитель читает её вместе
с планом.

## Global Constraints

- Порт сервера 47321; mDNS-тип `_gathin-tv._tcp`, имя экземпляра — `Settings.Global.DEVICE_NAME`.
- TLS; ключ EC P-256 и самоподписанный сертификат в AndroidKeyStore под алиасом `companion`.
- Одно JSON-сообщение на строку, UTF-8, `\n` в конце; тип в поле `t`; в `hello` поле `v` = 1.
- Не больше 4 клиентов одновременно; пятый получает `err busy` и закрытие.
- Телефон шлёт `ping` раз в 60 с; бридж закрывает соединение после 180 с тишины.
- Нонс 128 бит в hex, живёт 60 с, одноразовый. Токен 256 бит в hex. Бридж хранит только SHA-256 токена.
- Обложка в `art`: длинная сторона ≤ 320 px, JPEG качества 80, base64; id — первые 16 hex-символов
  SHA-256 от байтов JPEG.
- `now` шлётся, если изменилось любое поле, кроме `pos`, или позиция ушла от экстраполированной больше
  чем на 2 с; не чаще 4 раз в секунду.
- Коды ошибок: `unauthorized`, `bad_request`, `no_session`, `busy`.
- Ссылки трамплина: `tvbridge://pair?n=<nonce>`, `tvbridge://open?k=<ключ>`, `tvbridge://open?app=<пакет>`.
- `ConfigReceiver`: `--es forget <id>` или `--es forget all`; `--ez companion false|true`.
- Лаунчер (`launcher/app`) не меняется. Новых runtime-зависимостей у бриджа нет; в тестах добавляется
  только `testImplementation 'org.json:json:20240303'`.
- Бридж не становится тяжелее: тёплый возврат в `launcher/measure.sh` остаётся 0.17–0.35 с, память
  бриджа растёт не больше чем на 3 МБ.
- Код и комментарии по-английски, в стиле существующих файлов бриджа.

## Review Focus

1. Название или канал с переводом строки, кавычками, эмодзи и кириллицей не ломает построчную
   разбивку протокола. Тест: `WireTest.encodedLinesStaySingleLine` (Task 3).
2. Сканер портов, клиент без TLS, молчащий клиент и клиент с бесконечной строкой не занимают навсегда
   четыре места. Слот считается только после TLS-рукопожатия (таймаут 10 с), строка ограничена 8 КБ.
   Тесты: `WireTest.readLineRefusesHugeLines` (Task 3), проверка на стике в Task 8, шаг 9.
3. Плеер почти ничего не сообщает (VK: нет названия; позиция −1; длительность 0) — `now` всё равно
   уходит: `pos` 0, без поля `title`, `dur` 0. Тесты: `WireTest.nowWithoutTitleOrDuration` (Task 3),
   правило отображения в `NowSource` (Task 7).
4. Ссылка трамплина приходит поздно или повторно: телефон уже отключился, нонс истёк или уже
   использован — ничего не происходит. Тесты: `PhoneRegistryTest.nonceIsSingleUse`,
   `nonceExpiresAfterSixtySeconds` (Task 4), `PhoneSessionTest.closedSessionIgnoresLatePairing` (Task 5).
5. Зависший телефон (Wi-Fi пропал без FIN) не тормозит рассылку остальным: очередь записи на клиента
   ограничена 64 строками, переполнение закрывает клиента; тишина 180 с закрывает его. Проверка на стике
   в Task 8, шаг 10.

---

## File Structure

`launcher/bridge/src/main/java/com/gathin/tvbridge/`:

| Файл | Что делает |
|---|---|
| `NowState.java` (новый) | Неизменяемый снимок «что играет»; экстраполяция позиции |
| `NowPlaying.java` (новый) | Выбор показываемой сессии, решение о рассылке, троттлинг |
| `Wire.java` (новый) | Разбор входящих строк, кодирование исходящих, чтение строки с лимитом; модели `Incoming`, `ShelfItem`, `AppItem` |
| `PhoneRegistry.java` (новый) | Нонсы, токены, отзыв; хранилище за интерфейсом `Store` |
| `PhoneSession.java` (новый) | Протокол одного соединения; хост за интерфейсом `Host` |
| `TrampolineLink.java` (новый) | Разбор ссылок `tvbridge://` |
| `TrampolineActivity.java` (новый) | Невидимая активность: нонс серверу, открыть элемент полки или приложение |
| `ResumeIntents.java` (новый) | Интент, который открывает элемент полки (переезжает из `HistoryProvider`) |
| `ArtCache.java` (новый) | LRU обложек по id |
| `ArtEncoder.java` (новый) | Bitmap → JPEG ≤ 320 px, качество 80 |
| `NowSource.java` (новый) | Следит за всеми медиасессиями, строит `NowState`, даёт контроллер текущей |
| `TvHost.java` (новый) | Реализация `PhoneSession.Host` поверх `NowSource`, `HistoryStore`, `PackageManager` |
| `CompanionServer.java` (новый) | TLS-сервер, NSD, потоки, лимиты, рассылка |
| `MediaWatchService.java` | Отдаёт все контроллеры в `NowSource`, запускает и останавливает сервер |
| `HistoryProvider.java` | Использует `ResumeIntents` |
| `ConfigReceiver.java` | Ключи `forget` и `companion` |

Плюс `launcher/bridge/src/main/AndroidManifest.xml`, `launcher/bridge/build.gradle`, тесты в
`launcher/bridge/src/test/java/com/gathin/tvbridge/`, `tools/companion.py`, `tools/requirements.txt`,
`.gitignore`, `README.md`.

## Как запускать

- Тесты бриджа: `cd launcher && ./gradlew :bridge:testDebugUnitTest -q --console=plain`
  (один класс: добавить `--tests 'com.gathin.tvbridge.WireTest'`).
- Установка на стик: `TV_HOST=192.168.1.155 FLAVOR=stick launcher/build-and-install.sh`. Если
  пользователь ставил бридж с `TVHOME_KEYSTORE`, эти же переменные должны быть в окружении. Если
  `pm install` пишет `INSTALL_FAILED_UPDATE_INCOMPATIBLE` — остановиться и спросить пользователя;
  никогда не делать `pm uninstall` (это стирает историю полки).
- Команды на стике: `TV_HOST=192.168.1.155 tools/venv/bin/python -I tools/tv.py '<команда>'`.
- Перед тем как что-то включить или нажать на ТВ, предупредить пользователя в чате: ТВ может кто-то
  смотреть.

---

### Task 1: Трамплин-заглушка, удалённый пульт в `companion.py` и проверка допущений

Закрывает допущения 1 и 2 спеки до того, как на них построено остальное.

**Files:**
- Create: `launcher/bridge/src/main/java/com/gathin/tvbridge/TrampolineActivity.java`
- Modify: `launcher/bridge/src/main/AndroidManifest.xml`
- Modify: `launcher/bridge/build.gradle` (`versionCode 3`, `versionName '1.2'`)
- Create: `tools/companion.py`
- Modify: `tools/requirements.txt` (добавить `androidtvremote2`)
- Modify: `.gitignore` (добавить `tools/companion-state/`)

**Interfaces:**
- Produces: `TrampolineActivity` с фильтром `VIEW` + `DEFAULT` по схеме `tvbridge`; в этой задаче
  она только пишет в лог `Log.i("TvBridge", "trampoline " + uri)` и вызывает `finish()` в `onCreate`.
- Produces: `tools/companion.py` с командами `pair-remote`, `key NAME...`, `text STRING`, `link URI`;
  состояние в `tools/companion-state/` (`remote-cert.pem`, `remote-key.pem`); хост из `TV_HOST`, как
  у `tools/tv.py`. Функция `remote_connect(state_dir) -> AndroidTVRemote` (подключённый клиент;
  при `InvalidAuth` — выход с сообщением «run pair-remote first»). Task 8 добавит команды бриджа
  в этот же файл.

- [ ] **Step 1: Снять исходные цифры.** Запустить `TV_HOST=192.168.1.155 launcher/measure.sh` и
  `tools/tv.py 'dumpsys meminfo com.gathin.tvbridge | grep -E "TOTAL( PSS)?:"'`. Записать вывод в отчёт
  задачи — Task 9 сравнивает с ним.

- [ ] **Step 2: Трамплин-заглушка в манифесте.** Активность: `android:exported="true"`,
  `android:theme="@android:style/Theme.Translucent.NoTitleBar"`, `android:noHistory="true"`,
  `android:excludeFromRecents="true"`, `<intent-filter>` с `action.VIEW`, `category.DEFAULT`,
  `<data android:scheme="tvbridge" />`. Поднять версию бриджа.

- [ ] **Step 3: Собрать и поставить.** Команда установки из «Как запускать». Проверить:
  `tools/tv.py "cmd package query-activities --brief -a android.intent.action.VIEW -d tvbridge://probe"`
  выводит `com.gathin.tvbridge/.TrampolineActivity`, а
  `tools/tv.py 'dumpsys package com.gathin.tvbridge | grep versionCode'` — `versionCode=3`.

- [ ] **Step 4: `tools/companion.py`, удалённый пульт.** CLI на `argparse`, `asyncio.run`.
  `pair-remote`: `AndroidTVRemote("tv-vibehack companion.py", cert, key, host)`,
  `async_generate_cert_if_missing()`; если `async_connect()` прошёл — печатает «already paired»;
  иначе `async_start_pairing()`, `input("Code on the TV: ")`, `async_finish_pairing(code)`.
  `key` шлёт каждое имя через `send_key_command` (имена `DPAD_DOWN`, `HOME` и т. п.), `text` — через
  `send_text`, `link` — через `send_launch_app_command`; после команд ждать 0.5 с, затем `disconnect()`.
  Поставить зависимость: `tools/venv/bin/pip install -r tools/requirements.txt`.

- [ ] **Step 5: Сопряжение с Remote service.** Попросить пользователя запустить у себя
  `TV_HOST=192.168.1.155 tools/venv/bin/python -I tools/companion.py pair-remote` и ввести код с экрана
  ТВ. Ожидание: команда печатает, что сопряжение прошло.

- [ ] **Step 6: Проверить клавиши.** `companion.py key HOME`, затем
  `tools/tv.py 'dumpsys activity activities | grep mResumedActivity'`. Ожидание:
  `com.gathin.tvhome/.MainActivity`.

- [ ] **Step 7: Допущение 1 — ссылка со своей схемой.** `tools/tv.py 'logcat -c'`,
  `companion.py link tvbridge://probe`, затем `tools/tv.py 'logcat -d -s TvBridge'`. Ожидание: строка
  `trampoline tvbridge://probe`.

- [ ] **Step 8: Допущение 2 — текст в Gboard.** Открыть на ТВ поиск SmartTube и встать в поле ввода
  (клавишами `companion.py key ...` или попросить пользователя), затем
  `companion.py text "проверка связи"`. Снять экран: `tools/tv.py 'screencap -p /data/local/tmp/s.png'`,
  `tools/tv.py --pull /data/local/tmp/s.png <scratchpad>/s.png`, посмотреть картинку. Ожидание: в поле
  поиска «проверка связи». Удалить `/data/local/tmp/s.png`, вернуть ТВ на домашний экран (`key HOME`).

- [ ] **Step 9: Развилка.** Если шаг 7 или 8 не прошёл — остановиться и доложить пользователю
  с логами и снимком экрана: по спеке включаются запасные варианты, и Tasks 5, 6, 8 нужно перепланировать.
  Если оба прошли — дальше.

- [ ] **Step 10: Commit.**

```bash
git add launcher/bridge tools/companion.py tools/requirements.txt .gitignore
git commit -m "Add the bridge trampoline and a Remote v2 command line for the companion"
```

---

### Task 2: `NowState` и `NowPlaying`

**Files:**
- Create: `launcher/bridge/src/main/java/com/gathin/tvbridge/NowState.java`
- Create: `launcher/bridge/src/main/java/com/gathin/tvbridge/NowPlaying.java`
- Test: `launcher/bridge/src/test/java/com/gathin/tvbridge/NowPlayingTest.java`

**Interfaces:**
- Produces: `final class NowState` с полями `final String state` (`"playing"`, `"paused"`,
  `"buffering"`, `"idle"`), `app`, `label`, `title`, `subtitle`, `art` (String, могут быть null),
  `final long posMs, durMs, posUpdatedAt, stateChangedAt`, `final float speed`,
  `final List<String> can`. Конструктор в этом порядке:
  `NowState(String state, String app, String label, String title, String subtitle, long posMs, long durMs, float speed, long posUpdatedAt, String art, List<String> can, long stateChangedAt)`.
  `static final NowState IDLE`; `boolean isIdle()`; `long positionAt(long nowElapsed)`;
  `boolean sameExceptPosition(NowState other)` (сравнивает всё, кроме `posMs`, `posUpdatedAt`,
  `stateChangedAt`). Все времена — `SystemClock.elapsedRealtime()` в мс.
- Produces: `final class NowPlaying` с `static final long MIN_INTERVAL_MS = 250, DRIFT_MS = 2_000;`
  `static NowState choose(List<NowState> sessions)`;
  `static boolean needsSend(NowState lastSent, NowState next, long nowElapsed)` (`lastSent == null` → true);
  `static long delayBeforeSend(long lastSentAt, long nowElapsed)`.

- [ ] **Step 1: Написать падающие тесты**

```java
public class NowPlayingTest {

    private static NowState s(String state, String title, long pos, long posAt, long changedAt) {
        return new NowState(state, "org.smarttube.beta", "SmartTube", title, "Blender", pos, 600_000, 1f, posAt,
                null, Arrays.asList("pause", "seek"), changedAt);
    }

    @Test public void choosesThePlayingSessionOverAPausedOne() {
        NowState paused = s("paused", "A", 0, 0, 900), playing = s("playing", "B", 0, 0, 100);
        assertSame(playing, NowPlaying.choose(Arrays.asList(paused, playing)));
    }

    @Test public void choosesTheMostRecentlyStartedOfTwoPlaying() {
        NowState old = s("playing", "A", 0, 0, 100), fresh = s("playing", "B", 0, 0, 500);
        assertSame(fresh, NowPlaying.choose(Arrays.asList(old, fresh)));
    }

    @Test public void fallsBackToTheLatestPausedOrBuffering() {
        NowState paused = s("paused", "A", 0, 0, 100), buffering = s("buffering", "B", 0, 0, 300);
        assertSame(buffering, NowPlaying.choose(Arrays.asList(paused, buffering)));
    }

    @Test public void nothingActiveIsIdle() {
        assertTrue(NowPlaying.choose(Collections.emptyList()).isIdle());
        assertTrue(NowPlaying.choose(Collections.singletonList(NowState.IDLE)).isIdle());
    }

    @Test public void positionRunsOnWhilePlaying() {
        assertEquals(13_000, s("playing", "A", 10_000, 1_000, 0).positionAt(4_000));
    }

    @Test public void positionStopsAtTheEnd() {
        assertEquals(600_000, s("playing", "A", 599_000, 0, 0).positionAt(10_000));
    }

    @Test public void unknownDurationDoesNotClamp() {
        NowState live = new NowState("playing", "a", null, null, null, 5_000, 0, 1f, 0, null, Collections.emptyList(), 0);
        assertEquals(15_000, live.positionAt(10_000));
    }

    @Test public void pausedPositionStaysPut() {
        assertEquals(10_000, s("paused", "A", 10_000, 1_000, 0).positionAt(9_000));
    }

    @Test public void firstStateIsAlwaysSent() {
        assertTrue(NowPlaying.needsSend(null, NowState.IDLE, 0));
    }

    @Test public void sendsWhenTheTitleChanges() {
        assertTrue(NowPlaying.needsSend(s("playing", "A", 0, 0, 0), s("playing", "B", 0, 0, 0), 0));
    }

    @Test public void sendsWhenPaused() {
        assertTrue(NowPlaying.needsSend(s("playing", "A", 10_000, 0, 0), s("paused", "A", 10_000, 0, 50), 0));
    }

    @Test public void doesNotSendForPositionThatFollowsTheClock() {
        assertFalse(NowPlaying.needsSend(s("playing", "A", 10_000, 1_000, 0), s("playing", "A", 13_000, 4_000, 0), 4_000));
    }

    @Test public void sendsWhenPositionJumpsMoreThanTwoSeconds() {
        assertTrue(NowPlaying.needsSend(s("playing", "A", 10_000, 1_000, 0), s("playing", "A", 60_000, 4_000, 0), 4_000));
    }

    @Test public void throttleWaitsAQuarterSecond() {
        assertEquals(150, NowPlaying.delayBeforeSend(1_000, 1_100));
        assertEquals(0, NowPlaying.delayBeforeSend(1_000, 1_300));
    }
}
```

- [ ] **Step 2: Убедиться, что падает.** `./gradlew :bridge:testDebugUnitTest --tests 'com.gathin.tvbridge.NowPlayingTest' -q --console=plain`.
  Ожидание: ошибка компиляции `cannot find symbol ... NowState`.

- [ ] **Step 3: Реализовать `NowState` и `NowPlaying`.** `positionAt`: для `playing` —
  `posMs + speed × (now − posUpdatedAt)`, не меньше 0 и, если `durMs > 0`, не больше `durMs`; иначе
  `posMs`. `choose`: среди `playing` — наибольший `stateChangedAt`; иначе среди `paused` и `buffering` —
  наибольший `stateChangedAt`; иначе `IDLE`. `needsSend`: `!sameExceptPosition` или
  `|lastSent.positionAt(now) − next.positionAt(now)| > DRIFT_MS`. `delayBeforeSend`:
  `max(0, lastSentAt + MIN_INTERVAL_MS − now)`. `can` хранить как неизменяемый список.

- [ ] **Step 4: Тесты проходят.** Та же команда. Ожидание: `BUILD SUCCESSFUL`, без падений.

- [ ] **Step 5: Commit.** `git commit -m "Add the now-playing model the companion server sends"`
  (с файлами задачи).

---

### Task 3: `Wire` — сообщения протокола

**Files:**
- Create: `launcher/bridge/src/main/java/com/gathin/tvbridge/Wire.java`
- Modify: `launcher/bridge/build.gradle` (`testImplementation 'org.json:json:20240303'`)
- Test: `launcher/bridge/src/test/java/com/gathin/tvbridge/WireTest.java`

**Interfaces:**
- Consumes: `NowState` (Task 2).
- Produces:
  - `static final int VERSION = 1, MAX_LINE = 8192;`
  - `static final class Incoming { String type, id, name, token, action, what, artId; int version; long ms; }`
  - `static final class BadRequest extends Exception`, `static final class LineTooLong extends IOException`
  - `static final class ShelfItem { String key, app, title, subtitle, art; long pos, dur; }` и
    `static final class AppItem { String pkg, label, art; }` (поля открыты, конструктор по умолчанию)
  - `static Incoming parse(String line) throws BadRequest`
  - `static String readLine(InputStream in) throws IOException` — строка без `\n`, `null` на конце потока
  - Кодировщики, каждый возвращает одну строку без `\n`: `welcome()`, `pair(String nonce)`,
    `paired(String token)`, `now(NowState s, long nowElapsed)`, `art(String id, byte[] jpeg)`,
    `shelf(List<ShelfItem>)`, `apps(List<AppItem>)`, `pong()`, `err(String code)`

Правила разбора: `t` ∈ {`hello`, `ctl`, `get`, `ping`}. `hello` требует `v` = 1, `id` по шаблону
`[A-Za-z0-9-]{1,64}`, непустой `name` (длиннее 64 символов — обрезать); `token` необязателен. `ctl`
требует `a` ∈ {`play`, `pause`, `toggle`, `seek`, `skip`, `next`, `prev`}; для `seek` нужен `ms` ≥ 0,
для `skip` — `ms` любого знака. `get` требует `what` ∈ {`apps`, `shelf`, `art`}; для `art` нужен `id`
по шаблону `[0-9a-f]{16}`. Всё остальное — `BadRequest`.

Кодирование `now`: для `idle` только `t` и `state`; иначе ещё `app`, `pos` (= `s.positionAt(nowElapsed)`),
`dur`, `speed`, `can` (массив) и `label`, `title`, `subtitle`, `art` — только если не null.

- [ ] **Step 1: Написать падающие тесты**

```java
public class WireTest {

    private static NowState playing(String title, long dur) {
        return new NowState("playing", "com.vk.tv", "VK Видео", title, null, 10_000, dur, 1f, 1_000, null,
                Arrays.asList("pause"), 0);
    }

    @Test public void parsesHelloWithToken() throws Exception {
        Wire.Incoming m = Wire.parse("{\"t\":\"hello\",\"v\":1,\"id\":\"p-1\",\"name\":\"Galaxy\",\"token\":\"ab\"}");
        assertEquals("hello", m.type);
        assertEquals("p-1", m.id);
        assertEquals("Galaxy", m.name);
        assertEquals("ab", m.token);
    }

    @Test(expected = Wire.BadRequest.class) public void helloNeedsVersionOne() throws Exception {
        Wire.parse("{\"t\":\"hello\",\"v\":2,\"id\":\"p1\",\"name\":\"G\"}");
    }

    @Test(expected = Wire.BadRequest.class) public void rejectsBadPhoneId() throws Exception {
        Wire.parse("{\"t\":\"hello\",\"v\":1,\"id\":\"../x\",\"name\":\"G\"}");
    }

    @Test(expected = Wire.BadRequest.class) public void rejectsUnknownType() throws Exception {
        Wire.parse("{\"t\":\"nope\"}");
    }

    @Test(expected = Wire.BadRequest.class) public void rejectsBrokenJson() throws Exception {
        Wire.parse("{\"t\":");
    }

    @Test(expected = Wire.BadRequest.class) public void seekNeedsMs() throws Exception {
        Wire.parse("{\"t\":\"ctl\",\"a\":\"seek\"}");
    }

    @Test public void skipKeepsTheSign() throws Exception {
        assertEquals(-10_000, Wire.parse("{\"t\":\"ctl\",\"a\":\"skip\",\"ms\":-10000}").ms);
    }

    @Test(expected = Wire.BadRequest.class) public void artNeedsAnId() throws Exception {
        Wire.parse("{\"t\":\"get\",\"what\":\"art\"}");
    }

    @Test public void idleNowIsJustTheState() throws Exception {
        JSONObject o = new JSONObject(Wire.now(NowState.IDLE, 0));
        assertEquals("now", o.getString("t"));
        assertEquals("idle", o.getString("state"));
        assertEquals(2, o.length());
    }

    @Test public void nowCarriesTheExtrapolatedPosition() throws Exception {
        JSONObject o = new JSONObject(Wire.now(playing("Клип", 600_000), 4_000));
        assertEquals(13_000, o.getLong("pos"));
        assertEquals("VK Видео", o.getString("label"));
        assertEquals("pause", o.getJSONArray("can").getString(0));
    }

    @Test public void nowWithoutTitleOrDuration() throws Exception {
        JSONObject o = new JSONObject(Wire.now(playing(null, 0), 1_000));
        assertFalse(o.has("title"));
        assertFalse(o.has("art"));
        assertEquals(0, o.getLong("dur"));
    }

    @Test public void encodedLinesStaySingleLine() throws Exception {
        String title = "Строка\nдва \"кавычки\" 🎬";
        String line = Wire.now(playing(title, 600_000), 1_000);
        assertFalse(line.contains("\n"));
        assertEquals(title, new JSONObject(line).getString("title"));
    }

    @Test public void artIsBase64() throws Exception {
        JSONObject o = new JSONObject(Wire.art("0123456789abcdef", new byte[]{1, 2, 3}));
        assertEquals("AQID", o.getString("data"));
    }

    @Test public void readLineSplitsOnNewlineAndDecodesUtf8() throws Exception {
        InputStream in = new ByteArrayInputStream("привет\n{}\n".getBytes(StandardCharsets.UTF_8));
        assertEquals("привет", Wire.readLine(in));
        assertEquals("{}", Wire.readLine(in));
        assertNull(Wire.readLine(in));
    }

    @Test(expected = Wire.LineTooLong.class) public void readLineRefusesHugeLines() throws Exception {
        byte[] big = new byte[Wire.MAX_LINE + 1];
        Arrays.fill(big, (byte) 'a');
        Wire.readLine(new ByteArrayInputStream(big));
    }
}
```

- [ ] **Step 2: Убедиться, что падает.** `--tests 'com.gathin.tvbridge.WireTest'`. Ожидание: ошибка
  компиляции `cannot find symbol ... Wire`.

- [ ] **Step 3: Реализовать `Wire`.** JSON через `org.json.JSONObject`/`JSONArray` (их `toString`
  экранирует управляющие символы, поэтому строка остаётся одной); base64 — `java.util.Base64`.
  `readLine` читает байты до `\n` в `ByteArrayOutputStream`; больше `MAX_LINE` байт без `\n` —
  `LineTooLong`; конец потока без байтов — `null`, конец потока после байтов — последняя строка.

- [ ] **Step 4: Тесты проходят.** Ожидание: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit.** `git commit -m "Add the companion wire format"`.

---

### Task 4: `PhoneRegistry` — нонсы и токены

**Files:**
- Create: `launcher/bridge/src/main/java/com/gathin/tvbridge/PhoneRegistry.java`
- Test: `launcher/bridge/src/test/java/com/gathin/tvbridge/PhoneRegistryTest.java`

**Interfaces:**
- Produces:
  - `interface PhoneRegistry.Store { String get(String key); void put(String key, String value); void remove(String key); Set<String> keys(); }`
  - `PhoneRegistry(Store store, SecureRandom random, LongSupplier clock)`; `static final long NONCE_TTL_MS = 60_000;`
  - `synchronized String newNonce(Object owner)` — 32 hex-символа
  - `synchronized Object takeNonce(String nonce)` — владелец, если нонс жив; нонс удаляется в любом случае; иначе `null`
  - `synchronized String issueToken(String phoneId, String name)` — 64 hex-символа; заменяет прежний токен телефона
  - `synchronized boolean check(String phoneId, String token)`
  - `synchronized boolean forget(String phoneId)`, `synchronized int forgetAll()`
- Produces (для тестов Task 5): `static final class MapStore implements PhoneRegistry.Store` на `HashMap`
  в `PhoneRegistryTest`.

Хранилище: `token.<id>` → SHA-256 токена в hex, `name.<id>` → имя. Сравнение хэшей —
`MessageDigest.isEqual`. Нонсы — только в памяти.

- [ ] **Step 1: Написать падающие тесты**

```java
public class PhoneRegistryTest {

    static final class MapStore implements PhoneRegistry.Store {
        final Map<String, String> map = new HashMap<>();
        public String get(String k) { return map.get(k); }
        public void put(String k, String v) { map.put(k, v); }
        public void remove(String k) { map.remove(k); }
        public Set<String> keys() { return new HashSet<>(map.keySet()); }
    }

    private long now = 0;
    private final MapStore store = new MapStore();
    private final PhoneRegistry reg = new PhoneRegistry(store, new SecureRandom(), () -> now);

    @Test public void nonceIsThirtyTwoHexChars() {
        assertTrue(reg.newNonce("a").matches("[0-9a-f]{32}"));
    }

    @Test public void nonceIsSingleUse() {
        String n = reg.newNonce("owner");
        assertEquals("owner", reg.takeNonce(n));
        assertNull(reg.takeNonce(n));
    }

    @Test public void nonceExpiresAfterSixtySeconds() {
        String early = reg.newNonce("a"), late = reg.newNonce("b");
        now = 59_999;
        assertEquals("a", reg.takeNonce(early));
        now = 60_001;
        assertNull(reg.takeNonce(late));
    }

    @Test public void tokenChecksForItsPhoneOnly() {
        String t = reg.issueToken("p1", "Galaxy");
        assertTrue(t.matches("[0-9a-f]{64}"));
        assertTrue(reg.check("p1", t));
        assertFalse(reg.check("p2", t));
        assertFalse(reg.check("p1", "00" + t.substring(2)));
        assertFalse(reg.check("p1", null));
    }

    @Test public void storesOnlyTheTokenHash() {
        String t = reg.issueToken("p1", "Galaxy");
        assertFalse(store.map.containsValue(t));
    }

    @Test public void repairingReplacesTheOldToken() {
        String first = reg.issueToken("p1", "Galaxy"), second = reg.issueToken("p1", "Galaxy");
        assertFalse(reg.check("p1", first));
        assertTrue(reg.check("p1", second));
    }

    @Test public void forgetRemovesOnePhone() {
        String a = reg.issueToken("a", "A"), b = reg.issueToken("b", "B");
        assertTrue(reg.forget("a"));
        assertFalse(reg.check("a", a));
        assertTrue(reg.check("b", b));
    }

    @Test public void forgetAllRemovesEveryone() {
        reg.issueToken("a", "A");
        reg.issueToken("b", "B");
        assertEquals(2, reg.forgetAll());
        assertTrue(store.map.isEmpty());
    }

    @Test public void survivesARestart() {
        String t = reg.issueToken("p1", "Galaxy");
        assertTrue(new PhoneRegistry(store, new SecureRandom(), () -> now).check("p1", t));
    }
}
```

- [ ] **Step 2: Убедиться, что падает.** `--tests 'com.gathin.tvbridge.PhoneRegistryTest'`. Ожидание:
  ошибка компиляции.
- [ ] **Step 3: Реализовать `PhoneRegistry`** по интерфейсу выше; просроченные нонсы чистить при
  каждом `newNonce`.
- [ ] **Step 4: Тесты проходят.**
- [ ] **Step 5: Commit.** `git commit -m "Keep companion phones' pairing nonces and token hashes"`.

---

### Task 5: `PhoneSession` — протокол одного соединения

**Files:**
- Create: `launcher/bridge/src/main/java/com/gathin/tvbridge/PhoneSession.java`
- Test: `launcher/bridge/src/test/java/com/gathin/tvbridge/PhoneSessionTest.java`

**Interfaces:**
- Consumes: `Wire` (Task 3), `NowState` (Task 2), `PhoneRegistry` (Task 4).
- Produces:
  - `interface PhoneSession.Host { NowState now(); long elapsedNow(); List<Wire.ShelfItem> shelf(); List<Wire.AppItem> apps(); byte[] art(String id); boolean control(String action, long ms); }` — `art` возвращает `null` для неизвестного id; `control` возвращает `false`, если сессии нет.
  - `PhoneSession(PhoneRegistry registry, Host host, Consumer<String> out, Runnable close)`
  - `synchronized void onLine(String line)`
  - `synchronized void completePairing()` — вызывает сервер, когда трамплин доставил нонс этой сессии
  - `synchronized void markClosed()`, `synchronized boolean isAuthed()`, `synchronized String phoneId()`
  - `synchronized void pushNow(NowState s)`, `synchronized void pushShelf(List<Wire.ShelfItem> items)` — молчат до аутентификации

Поведение:

| Вход | Ответ |
|---|---|
| `ping` (в любом состоянии) | `pong` |
| строка не разбирается (`BadRequest`) | `err bad_request`, соединение остаётся |
| `ctl` или `get` до аутентификации | `err unauthorized`, `close` |
| `hello` с верным токеном | `welcome`, `now`, `shelf`; сессия аутентифицирована |
| `hello` с неверным токеном | `err unauthorized`, `close` |
| `hello` без токена | `pair` с `registry.newNonce(this)` |
| `completePairing()` | `paired` с `registry.issueToken(id, name)`, затем `welcome`, `now`, `shelf`; если сессия закрыта — ничего |
| второй `hello` после аутентификации | `err bad_request` |
| `ctl` | `host.control(a, ms)`: `true` → `now`; `false` → `err no_session` |
| `get apps` / `get shelf` / `get art` | `apps` / `shelf` / `art`; неизвестный id обложки → `err bad_request` |

`now` всегда кодируется как `Wire.now(host.now(), host.elapsedNow())` (или переданного состояния в `pushNow`).

- [ ] **Step 1: Написать падающие тесты**

```java
public class PhoneSessionTest {

    static final class FakeHost implements PhoneSession.Host {
        NowState now = NowState.IDLE;
        boolean controls = true;
        String lastAction;
        long lastMs;
        public NowState now() { return now; }
        public long elapsedNow() { return 0; }
        public List<Wire.ShelfItem> shelf() { return new ArrayList<>(); }
        public List<Wire.AppItem> apps() { return new ArrayList<>(); }
        public byte[] art(String id) { return "0123456789abcdef".equals(id) ? new byte[]{1, 2, 3} : null; }
        public boolean control(String a, long ms) { lastAction = a; lastMs = ms; return controls; }
    }

    private static final String HELLO = "{\"t\":\"hello\",\"v\":1,\"id\":\"p1\",\"name\":\"Galaxy\"";
    private final List<String> out = new ArrayList<>();
    private boolean closed;
    private final PhoneRegistry registry = new PhoneRegistry(new PhoneRegistryTest.MapStore(), new SecureRandom(), () -> 0L);
    private final FakeHost host = new FakeHost();
    private final PhoneSession session = new PhoneSession(registry, host, out::add, () -> closed = true);

    private List<String> types() throws Exception {
        List<String> t = new ArrayList<>();
        for (String line : out) t.add(new JSONObject(line).getString("t"));
        return t;
    }

    private JSONObject last() throws Exception { return new JSONObject(out.get(out.size() - 1)); }

    private String authed() throws Exception {
        String token = registry.issueToken("p1", "Galaxy");
        session.onLine(HELLO + ",\"token\":\"" + token + "\"}");
        out.clear();
        return token;
    }

    @Test public void pingIsAnsweredBeforeHello() throws Exception {
        session.onLine("{\"t\":\"ping\"}");
        assertEquals(Collections.singletonList("pong"), types());
    }

    @Test public void helloWithoutTokenGetsANonceThatFindsThisSession() throws Exception {
        session.onLine(HELLO + "}");
        String nonce = last().getString("nonce");
        assertTrue(nonce.matches("[0-9a-f]{32}"));
        assertSame(session, registry.takeNonce(nonce));
    }

    @Test public void completingPairingSendsTokenThenWelcomeNowShelf() throws Exception {
        session.onLine(HELLO + "}");
        session.completePairing();
        assertEquals(Arrays.asList("pair", "paired", "welcome", "now", "shelf"), types());
        assertTrue(registry.check("p1", new JSONObject(out.get(1)).getString("token")));
        assertTrue(session.isAuthed());
    }

    @Test public void closedSessionIgnoresLatePairing() throws Exception {
        session.onLine(HELLO + "}");
        session.markClosed();
        session.completePairing();
        assertEquals(Collections.singletonList("pair"), types());
        assertFalse(session.isAuthed());
    }

    @Test public void helloWithValidTokenIsWelcomed() throws Exception {
        String token = registry.issueToken("p1", "Galaxy");
        session.onLine(HELLO + ",\"token\":\"" + token + "\"}");
        assertEquals(Arrays.asList("welcome", "now", "shelf"), types());
        assertEquals("p1", session.phoneId());
    }

    @Test public void helloWithWrongTokenIsRefusedAndClosed() throws Exception {
        session.onLine(HELLO + ",\"token\":\"" + "0".repeat(64) + "\"}");
        assertEquals("unauthorized", last().getString("code"));
        assertTrue(closed);
    }

    @Test public void commandsBeforeHelloAreRefused() throws Exception {
        session.onLine("{\"t\":\"ctl\",\"a\":\"pause\"}");
        assertEquals("unauthorized", last().getString("code"));
        assertTrue(closed);
    }

    @Test public void brokenLineIsABadRequestButKeepsTheConnection() throws Exception {
        session.onLine("not json");
        assertEquals("bad_request", last().getString("code"));
        assertFalse(closed);
    }

    @Test public void secondHelloIsABadRequest() throws Exception {
        String token = authed();
        session.onLine(HELLO + ",\"token\":\"" + token + "\"}");
        assertEquals("bad_request", last().getString("code"));
    }

    @Test public void ctlRepliesWithFreshNow() throws Exception {
        authed();
        session.onLine("{\"t\":\"ctl\",\"a\":\"seek\",\"ms\":60000}");
        assertEquals("seek", host.lastAction);
        assertEquals(60_000, host.lastMs);
        assertEquals("now", last().getString("t"));
    }

    @Test public void ctlWithoutSessionIsNoSession() throws Exception {
        authed();
        host.controls = false;
        session.onLine("{\"t\":\"ctl\",\"a\":\"pause\"}");
        assertEquals("no_session", last().getString("code"));
    }

    @Test public void getArt() throws Exception {
        authed();
        session.onLine("{\"t\":\"get\",\"what\":\"art\",\"id\":\"0123456789abcdef\"}");
        assertEquals("AQID", last().getString("data"));
        session.onLine("{\"t\":\"get\",\"what\":\"art\",\"id\":\"ffffffffffffffff\"}");
        assertEquals("bad_request", last().getString("code"));
    }

    @Test public void pushNowIsSilentBeforeAuth() {
        session.pushNow(NowState.IDLE);
        assertTrue(out.isEmpty());
    }
}
```

- [ ] **Step 2: Убедиться, что падает.** `--tests 'com.gathin.tvbridge.PhoneSessionTest'`.
- [ ] **Step 3: Реализовать `PhoneSession`** по таблице. `id` и `name` запоминаются из `hello`
  без токена — они нужны `completePairing`.
- [ ] **Step 4: Тесты проходят** (весь набор бриджа, чтобы видеть, что `HistoryTest` цел).
- [ ] **Step 5: Commit.** `git commit -m "Add the companion protocol state machine"`.

---

### Task 6: Ссылки трамплина и `ResumeIntents`

**Files:**
- Create: `launcher/bridge/src/main/java/com/gathin/tvbridge/TrampolineLink.java`
- Create: `launcher/bridge/src/main/java/com/gathin/tvbridge/ResumeIntents.java`
- Modify: `launcher/bridge/src/main/java/com/gathin/tvbridge/TrampolineActivity.java`
- Modify: `launcher/bridge/src/main/java/com/gathin/tvbridge/HistoryProvider.java:83-103`
- Test: `launcher/bridge/src/test/java/com/gathin/tvbridge/TrampolineLinkTest.java`

**Interfaces:**
- Produces: `final class TrampolineLink { enum Kind { PAIR, OPEN_KEY, OPEN_APP } final Kind kind; final String value; static TrampolineLink parse(String uri); }` — `null` для всего, что не наша корректная ссылка. Разбор через `java.net.URI` (не `android.net.Uri`, чтобы работал JUnit).
- Produces: `final class ResumeIntents { static Intent forItem(Context ctx, WatchItem w); }` — тело
  нынешнего `HistoryProvider.resumeIntent` без изменений поведения; список `youtube_apps` читает сам.
- Ветка `PAIR` в этой задаче только пишет `Log.i("TvBridge", "trampoline: pair link, no server yet")`;
  Task 8 подключит её к серверу.

Правила: схема `tvbridge`. `pair` — ровно параметр `n` по шаблону `[0-9a-f]{32}`. `open` — ровно один
из `k` (после URL-декодирования непустой, ≤ 512 символов) или `app` (шаблон `[A-Za-z0-9_.]{1,255}`).
Иначе `null`.

- [ ] **Step 1: Написать падающие тесты**

```java
public class TrampolineLinkTest {

    @Test public void parsesPair() {
        TrampolineLink l = TrampolineLink.parse("tvbridge://pair?n=0123456789abcdef0123456789abcdef");
        assertEquals(TrampolineLink.Kind.PAIR, l.kind);
        assertEquals("0123456789abcdef0123456789abcdef", l.value);
    }

    @Test public void rejectsAShortNonce() {
        assertNull(TrampolineLink.parse("tvbridge://pair?n=abc"));
    }

    @Test public void decodesTheShelfKey() {
        TrampolineLink l = TrampolineLink.parse("tvbridge://open?k=org.smarttube.beta%7Cid%3AaqzKEbpKQ12");
        assertEquals(TrampolineLink.Kind.OPEN_KEY, l.kind);
        assertEquals("org.smarttube.beta|id:aqzKEbpKQ12", l.value);
    }

    @Test public void keepsCyrillicTitleKeys() {
        TrampolineLink l = TrampolineLink.parse("tvbridge://open?k=com.vk.tv%7Ct%3A%D0%9A%D0%BB%D0%B8%D0%BF");
        assertEquals("com.vk.tv|t:Клип", l.value);
    }

    @Test public void parsesOpenApp() {
        assertEquals("org.jellyfin.androidtv", TrampolineLink.parse("tvbridge://open?app=org.jellyfin.androidtv").value);
    }

    @Test public void rejectsEverythingElse() {
        assertNull(TrampolineLink.parse("https://example.com/?n=0123456789abcdef0123456789abcdef"));
        assertNull(TrampolineLink.parse("tvbridge://other?k=x"));
        assertNull(TrampolineLink.parse("tvbridge://open?k=x&app=y"));
        assertNull(TrampolineLink.parse("tvbridge://open?app=a%20b"));
        assertNull(TrampolineLink.parse("tvbridge://open"));
        assertNull(TrampolineLink.parse("not a uri"));
        assertNull(TrampolineLink.parse(null));
    }
}
```

- [ ] **Step 2: Убедиться, что падает.** `--tests 'com.gathin.tvbridge.TrampolineLinkTest'`.
- [ ] **Step 3: Реализовать `TrampolineLink`.** Query разбирать по `&` и `=` из `getRawQuery()`,
  значения декодировать `URLDecoder.decode(v, "UTF-8")`; повторяющийся параметр — `null`.
- [ ] **Step 4: Тесты проходят.**
- [ ] **Step 5: `ResumeIntents`.** Перенести `HistoryProvider.resumeIntent` в
  `ResumeIntents.forItem(Context, WatchItem)`; `HistoryProvider.query` вызывает его. Поведение
  провайдера не меняется.
- [ ] **Step 6: Трамплин открывает элементы.** `TrampolineActivity.onCreate`: `TrampolineLink.parse`
  от `getIntent().getDataString()`. `OPEN_KEY` — найти в `HistoryStore.get(this).items()` элемент
  с `key().equals(value)`, взять `ResumeIntents.forItem`, `startActivity` с `FLAG_ACTIVITY_NEW_TASK`.
  `OPEN_APP` — `getLeanbackLaunchIntentForPackage`, иначе `getLaunchIntentForPackage`, с тем же флагом;
  пакеты `com.gathin.*` не открывать. Не найдено или `null` — `Log.i(TAG, "trampoline: nothing to open for " + uri)`.
  В конце всегда `finish()`.
- [ ] **Step 7: Проверить на стике.** Поставить бридж, предупредить пользователя.
  `companion.py link 'tvbridge://open?app=org.smarttube.beta'` — `mResumedActivity` из SmartTube.
  `companion.py link 'tvbridge://open?k=no-such-key'` — в `logcat -d -s TvBridge` строка
  `trampoline: nothing to open for ...`. `companion.py key HOME`, затем `key DPAD_UP` и `key DPAD_CENTER`
  (полка над доком) — карточка полки лаунчера по-прежнему открывает видео: `ResumeIntents` ничего не
  сломал. `key HOME` в конце. Открытие элемента полки по ключу проверяет Task 8, шаг 7, когда ключи
  можно получить командой `get shelf`.
- [ ] **Step 8: Commit.** `git commit -m "Open shelf items and apps from tvbridge:// links"`.

---

### Task 7: `ArtCache`, `ArtEncoder` и `NowSource`

**Files:**
- Create: `launcher/bridge/src/main/java/com/gathin/tvbridge/ArtCache.java`
- Create: `launcher/bridge/src/main/java/com/gathin/tvbridge/ArtEncoder.java`
- Create: `launcher/bridge/src/main/java/com/gathin/tvbridge/NowSource.java`
- Modify: `launcher/bridge/src/main/java/com/gathin/tvbridge/MediaWatchService.java` (`onListenerConnected`, `onListenerDisconnected`, `onSessionsChanged`)
- Test: `launcher/bridge/src/test/java/com/gathin/tvbridge/ArtCacheTest.java`

**Interfaces:**
- Consumes: `NowState`, `NowPlaying` (Task 2).
- Produces: `final class ArtCache { static final int CAPACITY = 128; ArtCache(int capacity); synchronized String put(byte[] jpeg); synchronized byte[] get(String id); static String idOf(byte[] jpeg); }`.
- Produces: `final class ArtEncoder { static byte[] toJpeg(Bitmap src); static byte[] toJpeg(Drawable d); }` —
  длинная сторона ≤ 320 px с сохранением пропорций, JPEG качества 80.
- Produces: `final class NowSource { interface Listener { void onNowChanged(); } NowSource(Context ctx, Handler handler, ArtCache art, Listener listener); void update(List<MediaController> controllers); void release(); NowState current(); MediaController currentController(); ArtCache art(); }` — `art()` отдаёт тот же кэш, что получил в конструкторе; `TvHost` кладёт в него обложки полки и приложений.

Отображение состояния сессии в `NowState`: `STATE_PLAYING`, `STATE_FAST_FORWARDING`,
`STATE_REWINDING` → `playing`; `STATE_BUFFERING`, `STATE_CONNECTING`, `STATE_SKIPPING_TO_*` →
`buffering`; `STATE_PAUSED` → `paused`; остальное — сессия не участвует. `posMs` — `getPosition()`,
`PLAYBACK_POSITION_UNKNOWN` (−1) → 0; `posUpdatedAt` — `getLastPositionUpdateTime()`; `speed` —
`getPlaybackSpeed()`. `durMs` — `METADATA_KEY_DURATION`, отрицательное → 0. `title` и `subtitle` —
те же ключи, что у `MediaWatchService.firstText`. `label` — `loadLabel` приложения. `can` из
`getActions()`: `ACTION_PAUSE` или `ACTION_PLAY_PAUSE` → `pause`, `ACTION_SEEK_TO` → `seek`,
`ACTION_SKIP_TO_NEXT` → `next`, `ACTION_SKIP_TO_PREVIOUS` → `prev`. `stateChangedAt` — момент, когда
у этой сессии поменялась строка состояния. `MediaWatchService.firstText` и `firstBitmap` сделать
package-private static и звать отсюда. Обложка, по порядку: `firstBitmap(metadata)`; иначе файл
`HistoryStore.get(ctx).artFile(key)`, где `key` собран как `WatchItem.key()` из пакета,
`METADATA_KEY_MEDIA_ID` и названия; иначе баннер приложения (`loadBanner`, иначе `loadIcon`). Каждую
перекодировать `ArtEncoder` и положить в `ArtCache`, только когда источник поменялся (другой объект
Bitmap, другой файл или `lastModified`, другой пакет).

- [ ] **Step 1: Написать падающие тесты**

```java
public class ArtCacheTest {

    @Test public void idIsSixteenHexOfSha256() {
        assertEquals("ba7816bf8f01cfea", ArtCache.idOf("abc".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test public void returnsWhatWasPut() {
        ArtCache c = new ArtCache(4);
        String id = c.put(new byte[]{1, 2});
        assertArrayEquals(new byte[]{1, 2}, c.get(id));
        assertNull(c.get("ffffffffffffffff"));
    }

    @Test public void evictsTheLeastRecentlyUsed() {
        ArtCache c = new ArtCache(2);
        String a = c.put(new byte[]{1}), b = c.put(new byte[]{2});
        c.get(a);
        c.put(new byte[]{3});
        assertNotNull(c.get(a));
        assertNull(c.get(b));
    }
}
```

- [ ] **Step 2: Убедиться, что падает.** `--tests 'com.gathin.tvbridge.ArtCacheTest'`.
- [ ] **Step 3: Реализовать `ArtCache`** (`LinkedHashMap` с `accessOrder = true` и
  `removeEldestEntry`). Тесты проходят.
- [ ] **Step 4: `ArtEncoder` и `NowSource`.** `NowSource.update` регистрирует `MediaController.Callback`
  на новые сессии и снимает с ушедших; на любое событие пересобирает снимки, выбирает
  `NowPlaying.choose` и зовёт `listener.onNowChanged()`. На каждое изменение выбранного состояния —
  `Log.i("TvBridge", "now " + state + " " + app + " " + title)`. `MediaWatchService.onSessionsChanged`
  отдаёт `NowSource` весь список контроллеров (фильтр `watched` остаётся только для истории).
  `NowSource` создаётся в `onListenerConnected` и освобождается в `onListenerDisconnected`; слушатель
  пока только пишет в лог (Task 8 подключит сервер).
- [ ] **Step 5: Проверить на стике.** Поставить бридж, предупредить пользователя, запустить видео:
  `tools/tv.py "am start -a android.intent.action.VIEW -d 'https://www.youtube.com/watch?v=aqz-KE-bpKQ' org.smarttube.beta"`.
  Через 10 с `companion.py key MEDIA_PLAY_PAUSE`. Ожидание в `logcat -d -s TvBridge`: строка
  `now playing org.smarttube.beta ...`, затем `now paused org.smarttube.beta ...`. Затем `key HOME`.
- [ ] **Step 6: Commit.** `git commit -m "Track what is playing in any app for the companion"`.

---

### Task 8: `CompanionServer`, `TvHost` и команды бриджа в `companion.py`

**Files:**
- Create: `launcher/bridge/src/main/java/com/gathin/tvbridge/CompanionServer.java`
- Create: `launcher/bridge/src/main/java/com/gathin/tvbridge/TvHost.java`
- Modify: `launcher/bridge/src/main/java/com/gathin/tvbridge/MediaWatchService.java`
- Modify: `launcher/bridge/src/main/java/com/gathin/tvbridge/TrampolineActivity.java` (ветка `PAIR`)
- Modify: `launcher/bridge/src/main/java/com/gathin/tvbridge/ConfigReceiver.java`
- Modify: `tools/companion.py`

**Interfaces:**
- Consumes: `PhoneSession`, `PhoneRegistry`, `Wire`, `NowPlaying`, `NowSource`, `ArtCache`,
  `ArtEncoder`, `ResumeIntents`, `HistoryStore`, `HistoryProvider.ITEMS`.
- Produces: `final class CompanionServer` с `static final int PORT = 47321, MAX_CLIENTS = 4, WRITE_QUEUE = 64; static final int HANDSHAKE_TIMEOUT_MS = 10_000, IDLE_TIMEOUT_MS = 180_000;`
  `static synchronized void start(Context ctx, NowSource now)`, `static synchronized void stop()`,
  `static synchronized CompanionServer running()` (null, если остановлен),
  `void deliverNonce(String nonce)`, `void forget(String phoneIdOrAll)`, `void nowChanged()`.
  `static boolean enabled(Context ctx)` / `static void setEnabled(Context ctx, boolean on)` — флаг
  `enabled` в SharedPreferences `companion` (по умолчанию true).
- Produces: `final class TvHost implements PhoneSession.Host` (`TvHost(Context ctx, NowSource now, ArtCache art)`).

Устройство сервера:
- Ключ: если в AndroidKeyStore нет `companion` — `KeyPairGenerator` EC (`secp256r1`),
  `PURPOSE_SIGN`, дайджесты `SHA256` и `NONE`, субъект `CN=tvbridge companion`, срок 30 лет.
  `SSLContext` (`TLS`) с `KeyManagerFactory` поверх `KeyStore.getInstance("AndroidKeyStore")`.
- Поток `accept` на `SSLServerSocket` (порт 47321, `setReuseAddress(true)`). На каждое соединение:
  `setSoTimeout(10_000)`, `startHandshake()`; неудача — закрыть, слот не тратится. Уже 4 клиента —
  записать `Wire.err("busy")` и закрыть. Иначе `setSoTimeout(180_000)`, поток чтения
  (`Wire.readLine` → `session.onLine`; `LineTooLong`, тайм-аут, конец потока, ошибка — закрыть) и поток
  записи из `ArrayBlockingQueue<String>(64)`; `offer` вернул false — закрыть клиента. При закрытии —
  `session.markClosed()`, строка в лог `phone <id> closed: <причина>`.
- PhoneRegistry: `Store` поверх SharedPreferences `companion_phones`, `new SecureRandom()`,
  `SystemClock::elapsedRealtime`.
- `deliverNonce`: `registry.takeNonce` → если это `PhoneSession` — `completePairing()`.
- Рассылка `now`: `nowChanged()` ставит одну отложенную задачу на главном `Handler` через
  `NowPlaying.delayBeforeSend`; задача берёт `now.current()` и, если `NowPlaying.needsSend`, зовёт
  `pushNow` у всех сессий и запоминает отправленное. Полка: `ContentObserver` на
  `HistoryProvider.ITEMS` → `pushShelf(host.shelf())` у всех сессий.
- NSD: `NsdServiceInfo` с типом `_gathin-tv._tcp`, портом 47321 и именем
  `Settings.Global.getString(cr, Settings.Global.DEVICE_NAME)` (иначе `Build.MODEL`); снять в `stop()`.
- `stop()` закрывает серверный сокет и всех клиентов, снимает наблюдатель и NSD.

`TvHost`:
- `now()` → `now.current()`; `elapsedNow()` → `SystemClock.elapsedRealtime()`.
- `shelf()` — элементы `HistoryStore.items()`, у которых `ResumeIntents.forItem` не `null`; обложка из
  `HistoryStore.artFile(key)` через `ArtEncoder` и `ArtCache`, с кэшем по паре (ключ, `lastModified`).
- `apps()` — активности `ACTION_MAIN` + `CATEGORY_LEANBACK_LAUNCHER`, без `com.gathin.*`, по
  `Collator.getInstance()` от подписи; обложка — `loadBanner`, иначе `loadIcon`, с кэшем по паре
  (пакет, `lastUpdateTime`).
- `art(id)` → `ArtCache.get`.
- `control(a, ms)` над `now.currentController().getTransportControls()`: `play`, `pause`, `toggle`
  (играет → `pause`, иначе `play`), `seek` → `seekTo(ms)`, `skip` → `seekTo` от
  `current().positionAt(now)` + `ms`, не меньше 0 и не больше `durMs`, если он известен, `next` →
  `skipToNext`, `prev` → `skipToPrevious`. Контроллера нет — `false`.

`companion.py`, команды бриджа (состояние в `tools/companion-state/bridge.json`: `id` — uuid4,
`fingerprint` — SHA-256 сертификата в hex, `token`):
- `pair` — TLS к `TV_HOST:47321` (`ssl.CERT_NONE`), запомнить отпечаток `getpeercert(binary_form=True)`,
  `hello` без токена, получить `nonce`, через `remote_connect` открыть `tvbridge://pair?n=<nonce>`,
  ждать `paired` до 20 с, сохранить токен.
- `watch [--for SEC]` — подключиться с токеном (отпечаток не совпал — выйти с ошибкой), печатать каждое
  сообщение (у `art` — только `id` и длину `data`), слать `ping` раз в 60 с.
- `ctl ACTION [MS]`, `get apps|shelf`, `get art ID` — один запрос, напечатать ответ.
- `open KEY` и `open-app PKG` — ссылки `tvbridge://open?k=` (ключ через `urllib.parse.quote(key, safe="")`)
  и `tvbridge://open?app=` через Remote service.

- [ ] **Step 1: `CompanionServer` и `TvHost`** по описанию выше. `MediaWatchService`: в
  `onListenerConnected` после создания `NowSource` — `if (CompanionServer.enabled(this)) CompanionServer.start(this, nowSource)`,
  слушатель `NowSource` зовёт `CompanionServer.running().nowChanged()` при наличии сервера; в
  `onListenerDisconnected` — `CompanionServer.stop()`.
- [ ] **Step 2: Трамплин и настройки.** Ветка `PAIR` в `TrampolineActivity`:
  `CompanionServer s = CompanionServer.running(); if (s != null) s.deliverNonce(value);`.
  `ConfigReceiver` на `CONFIGURE`: `forget` → `CompanionServer.running().forget(...)` (если сервер
  остановлен — забыть через registry напрямую), `companion` (только если `hasExtra`) →
  `setEnabled` и `start`/`stop`. Дописать оба ключа в javadoc приёмника.
- [ ] **Step 3: Тесты бриджа и сборка.** `./gradlew :bridge:testDebugUnitTest :bridge:assembleDebug -q --console=plain` — успешно. Поставить на стик.
- [ ] **Step 4: Сервер слушает.** `nc -z -w 3 192.168.1.155 47321` — соединение есть;
  `dns-sd -B _gathin-tv._tcp local.` (5 с) показывает «ТВ-приставка Mi TV Stick».
- [ ] **Step 5: `companion.py`, команды бриджа**, затем `companion.py pair`. Ожидание: печатает
  `paired`, потом `welcome`, `now`, `shelf`; в `tools/companion-state/bridge.json` есть `token`
  и `fingerprint`.
- [ ] **Step 6: Поток `now`.** Предупредить пользователя. В фоне `companion.py watch --for 60 > <scratchpad>/watch.log`,
  запустить видео командой из Task 7, шаг 5. Через 15 с `companion.py ctl pause`, через 3 с
  `companion.py ctl skip 30000`, через 3 с `companion.py ctl play`. Ожидание в `watch.log`: `now` со
  `state` `playing` и названием видео, затем `paused`, затем `pos` больше примерно на 30 000, затем
  `playing`; `tools/tv.py 'dumpsys media_session | grep -m3 state='` подтверждает паузу между командами.
  `companion.py get art <id из now>` возвращает данные. `key HOME` в конце.
- [ ] **Step 7: Полка и приложения.** `companion.py get shelf` — элементы с `key`, `title`, `pos`;
  `companion.py open <key первого>` открывает его на ТВ; `companion.py get apps` — список по алфавиту
  без `com.gathin.*`; `companion.py open-app org.jellyfin.androidtv` открывает Jellyfin. `key HOME`.
- [ ] **Step 8: Отзыв и выключение.** `tools/tv.py "am broadcast -n com.gathin.tvbridge/.ConfigReceiver -a com.gathin.tvbridge.CONFIGURE --es forget <id из bridge.json>"`
  → `companion.py watch --for 5` получает `err unauthorized`. Снова `companion.py pair` — работает.
  `--ez companion false` → `nc -z` на 47321 не соединяется; `--ez companion true` → соединяется.
- [ ] **Step 9: Чужие и лишние клиенты.**
  - Пять соединений без TLS в фоне: `(sleep 30 | nc 192.168.1.155 47321 >/dev/null &)` пять раз; сразу
    после — `companion.py watch --for 5`. Ожидание: `welcome` (соединения без рукопожатия слот не
    занимают). Через 10 с сервер закрывает их сам: в `logcat -s TvBridge` нет новых сессий, `nc` завершились.
  - Четыре параллельных `companion.py watch --for 30` в фоне, пятый `companion.py watch --for 5`.
    Ожидание: пятый получает `err busy`.
  - `python3 -c 'print("a"*9000, end="")' | openssl s_client -connect 192.168.1.155:47321 -quiet`
    Ожидание: сервер закрывает соединение, в логе `phone ... closed`.
- [ ] **Step 10: Зависший клиент и перезапуск слушателя.** Два `watch --for 240` в фоне; второй
  остановить `kill -STOP <pid>`; управлять видео (`ctl pause`/`ctl play` несколько раз) — первый
  продолжает получать `now`; через 180 с в `logcat -s TvBridge` строка `phone ... closed`. Затем
  `tools/tv.py 'cmd notification disallow_listener com.gathin.tvbridge/com.gathin.tvbridge.MediaWatchService'`,
  через 3 с `allow_listener` — `nc -z` снова соединяется, `companion.py watch --for 5` получает `welcome`.
  Убить остановленный процесс, `key HOME`.
- [ ] **Step 11: Commit.** `git commit -m "Serve now playing, the shelf and apps to paired phones"`.

---

### Task 9: Нагрузка, версия и README

**Files:**
- Modify: `README.md` (раздел про бридж и новый подраздел «Phone companion (TV side)»)

- [ ] **Step 1: Нагрузка.** На домашнем экране, без подключённых клиентов: `TV_HOST=192.168.1.155 launcher/measure.sh`
  и `dumpsys meminfo com.gathin.tvbridge`. Сравнить с цифрами из Task 1, шаг 1. Ожидание: тёплый возврат
  в пределах 0.17–0.35 с, `TOTAL PSS` бриджа больше исходного не более чем на 3 МБ. Если нет —
  остановиться и доложить с цифрами.
- [ ] **Step 2: README.** Под «Continue watching» — подраздел «Phone companion (TV side)», по-английски,
  в тоне README: что бридж слушает 47321 по TLS и анонсирует `_gathin-tv._tcp`; что сопряжение
  подтверждает ссылка через системный Remote service (кода бриджа нет); как проверить с Mac
  (`tools/companion.py pair-remote`, `pair`, `watch`); команды `forget` и `companion` для
  `ConfigReceiver`; что пульт (клавиши, текст) идёт не через бридж, потому что Remote service не
  принимает соединения с самого ТВ; что `androidtvremote2` — Apache 2.0. Строку `tools/companion.py`
  добавить в таблицу «What's in the repo».
- [ ] **Step 3: Commit.** `git commit -m "Document the companion server and its test client"`.
