# tv-mcp на NAS и мост 1.5 на стике

Что получится: Tolk на телефоне (дома) → `https://tv-mcp.nas.sedek.eu/mcp` (Traefik на NAS, сертификат
`*.nas.sedek.eu`) → `tv-mcp` в Docker на NAS → стик `192.168.1.155`: Remote service (кнопки, текст, питание)
и мост 1.5 (что играет, полка, Lampa, ссылки в нужном приложении). Снаружи дома адрес не открывается: имя `*.nas.sedek.eu` указывает на
NAS только в домашней сети, порт наружу не публикуется.

Шаги делает владелец. У каждого шага есть проверка; если она не проходит — остановиться и написать, что
вывела команда.

Перед началом:
- ТВ включён, никто не смотрит: мост перезапустится, Lampa придётся перезапустить.
- Mac в домашней сети, репозиторий `/Volumes/Data/_pet-projects/tv-vibehack` на ветке `tv-mcp`.
- NAS доступен как `ssh nas`, пароль `sudo` под рукой.

## 1. Мост 1.5 на стик (на Mac)

Ставится только мост, лаунчер не трогаем. Мост на стике подписан отладочным ключом этого Mac, поэтому 1.5
встаёт поверх прежнего без удаления. (2026-11-30 мост 1.5 уже поставлен; шаг нужен после новых правок
плагина или моста.)

```bash
cd /Volumes/Data/_pet-projects/tv-vibehack/launcher
```

```bash
JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home ./gradlew :bridge:assembleDebug -q --console=plain
```

```bash
TV_HOST=192.168.1.155 ../tools/venv/bin/python -I ../tools/b64push.py bridge/build/outputs/apk/debug/bridge-debug.apk /data/local/tmp/tvbridge.apk
```

```bash
printf '%s\n' 'pm install -r /data/local/tmp/tvbridge.apk' 'rm -f /data/local/tmp/tvbridge.apk' 'cmd notification allow_listener com.gathin.tvbridge/com.gathin.tvbridge.MediaWatchService' 'appops set com.gathin.tvbridge GET_USAGE_STATS allow' | TV_HOST=192.168.1.155 ../tools/venv/bin/python -I ../tools/tv.py --batch
```

Проверка: в выводе `Success`, затем

```bash
TV_HOST=192.168.1.155 ../tools/venv/bin/python ../tools/tv.py 'dumpsys package com.gathin.tvbridge | grep versionName'
```

→ `versionName=1.5`.

**Стоп**, если в выводе `Failure` (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`, `INSTALL_FAILED_VERSION_DOWNGRADE`):
ничего не удалять (`pm uninstall` сотрёт полку и сопряжения), написать мне.

Перезапустить Lampa, чтобы она загрузила новый плагин из моста (адрес плагина уже
`http://127.0.0.1:8765/plugin.js`):

```bash
TV_HOST=192.168.1.155 ../tools/venv/bin/python ../tools/tv.py 'am force-stop top.rootu.lampa'
```

и открыть Lampa с главного экрана. Проверка (с Mac):

```bash
TV_HOST=192.168.1.155 ../tools/venv/bin/python ../tools/companion.py watch --for 10
```

→ строка `{"t": "lampa_state", "connected": true, "settings": false}`.

## 2. tv-mcp на NAS

### 2.1. Скопировать код (на Mac)

```bash
rsync -a --delete --exclude .venv --exclude __pycache__ --exclude .pytest_cache --exclude .env /Volumes/Data/_pet-projects/tv-vibehack/tv-mcp/ nas:tv-mcp/
```

Проверка: `ssh nas ls tv-mcp` → среди файлов `compose.yaml`, `Dockerfile`, `.env.example`.

### 2.2. Настройки и токен (на NAS)

```bash
ssh nas
```

```bash
cd ~/tv-mcp && cp -n .env.example .env && chmod 600 .env
```

```bash
grep -q '^MCP_TOKEN=$' .env && sed -i "s/^MCP_TOKEN=$/MCP_TOKEN=$(openssl rand -hex 32)/" .env
```

Токен создаётся, только если его ещё нет: повторный запуск шага не сменит токен и не отключит Tolk.
Проверка: `grep -c '^MCP_TOKEN=[0-9a-f]\{64\}$' .env` → `1`. Токен никуда не копировать: в Tolk он
попадёт через QR-код (шаг 3).

### 2.3. Собрать образ

```bash
sudo docker compose build
```

Проверка: `sudo docker compose images` или `sudo docker images | grep tv-mcp` — образ есть.

### 2.4. Сопряжение с Remote service

ТВ включён. Команда покажет «Код с экрана ТВ:», на ТВ появится код из 6 знаков — ввести его.

```bash
sudo docker compose run --rm tv-mcp tvmcp pair-remote
```

Проверка: `Remote service сопряжён`.

### 2.5. Сопряжение с мостом

На ТВ на секунду откроется подтверждение моста, кода нет.

```bash
sudo docker compose run --rm tv-mcp tvmcp pair-bridge
```

Проверка: `мост сопряжён`.

### 2.6. Запуск

```bash
sudo docker compose up -d
```

Проверки:
- `sudo docker compose ps` → `tv-mcp` в состоянии `healthy` (через ~30 с);
- `sudo docker compose exec tv-mcp tvmcp status` → в `links` всё `true`;
- с Mac: `curl -s https://tv-mcp.nas.sedek.eu/health` → `ok`; `curl -s -o /dev/null -w '%{http_code}\n' https://tv-mcp.nas.sedek.eu/mcp` → `401`.
- с телефона **на мобильном интернете** (Wi-Fi выключен) открыть `https://tv-mcp.nas.sedek.eu/health` — не
  должно открыться. Открылось — **стоп**: порт 443 NAS виден снаружи, написать мне.

## 3. Подключить Tolk

```bash
sudo docker compose exec tv-mcp tvmcp qr
```

В терминале появится QR-код. Отсканировать его **в Tolk** («Сканировать QR» на экране серверов), не
системной камерой: в коде токен. Проверить имя и адрес, сохранить.

Пока в Tolk нет сканера: добавить сервер вручную — адрес `https://tv-mcp.nas.sedek.eu/mcp`, заголовок
`Authorization` со значением `Bearer <токен>` (`sudo grep MCP_TOKEN ~/tv-mcp/.env`).

Телефон должен быть в домашнем Wi-Fi и брать DNS у роутера: если в Android включён «Частный DNS», имя
`tv-mcp.nas.sedek.eu` не найдётся.

Проверка: в Tolk «что сейчас на ТВ?» → ответ по `tv_status`.

## 4. Проверки на стике (вместе со мной)

- «что играет?» во время серии в Lampa — название и серия;
- «пауза» — Lampa на паузе ровно один раз; Play/Pause из «Пульта» телефона — тоже одна пауза;
- «найди в Lampa Интерстеллар» — поиск на ТВ, «открой первый» — карточка;
- долгое «Назад» в Lampa (меню оболочки) → Tolk отвечает, что в Lampa открыты настройки;
- приложение Google TV на телефоне и Home Assistant — видна ли Lampa;
- «включи Интерстеллар» — Lampa через Online Mod, с места; «включи Ясновидца» — переспросит (два сериала),
  ответ «2006» — последняя серия с места;
- «открой историю» / «закладки» / «сериалы» — нужный раздел Lampa;
- «продолжи Ясновидца» (полка) — включается с места; выбор Lampa на полке лаунчера — тоже;
- «найди на YouTube котиков» — сразу SmartTube beta с результатами, без выбора приложения;
- «найди в VK котиков» — открывается поиск VK; запрос продиктовать кнопкой микрофона (VK не принимает текст
  извне).

## 5. Обновление и остановка

Обновить: шаг 2.1 на Mac, затем на NAS `cd ~/tv-mcp && sudo docker compose up -d --build`. Сопряжения и токен
сохраняются (том и `.env`), Tolk переподключать не нужно. Проверка: `sudo docker compose exec tv-mcp tvmcp
status` → в `links` всё `true`; в Tolk на экране сервера «Проверить» показывает новые инструменты
(`lampa_play`, `lampa_open`, `vk_video`).

Если `YOUTUBE_LINK_STYLE=scheme` в `.env` — убрать (для SmartTube beta нужен стиль `https`). Временно открывать
YouTube и VK без моста: `YOUTUBE_APP=none`, `VK_APP=none`.

Остановить: `sudo docker compose down` (сопряжения остаются в томе `tv-mcp_tv-mcp-state`). «Забыть»
сервер в мосте — только после остановки, иначе он сопрягается заново.
