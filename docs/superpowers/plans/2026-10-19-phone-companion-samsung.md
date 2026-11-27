# Телефон-компаньон, приложение для Samsung: план реализации

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Приложение «ТВ-пульт» для Samsung (One UI 9): пульт для стика по Android TV Remote v2 и карточка
«что играет» в Now Bar по данным бриджа, только по домашней сети.

**Architecture:** Один модуль `:app` в новом Gradle-проекте `companion/`. Логика без Android — кадры и
хэш сопряжения Remote v2, сессия команд, протокол бриджа, закрепление сертификата, перевод `now`
в состояние плеера — чистый Kotlin с JUnit-тестами (как `Wire`/`PhoneSession` на ТВ-стороне).
Android-обвязка (`RemoteClient`, `BridgeClient`, `TvLinkService`, `TvPlayer`, экраны Compose)
проверяется на телефоне через ARTEMIS и adb, а со стороны стика — через `tools/tv.py`.

**Tech Stack:** Kotlin (встроенный в AGP 9), Jetpack Compose Material 3, Media3 session, protobuf-javalite,
`org.json` (встроен в Android), `javax.net.ssl` + AndroidKeyStore, `NsdManager`; JUnit 4.

**Spec:** `docs/superpowers/specs/2026-10-19-phone-companion-design.md` — разделы «Протокол бриджа»,
«Приложение для Samsung», «Ошибки», «Непроверенные допущения», «Проверка». Исполнитель читает её вместе
с планом. Эталонный клиент обоих протоколов — `tools/companion.py` (бридж) и androidtvremote2 0.3.2
в `tools/venv/lib/python3.13/site-packages/androidtvremote2/` (Remote v2: `pairing.py`, `remote.py`).

## Global Constraints

- Проект `companion/` в корне репозитория, модуль `:app`. Пакет и `applicationId` `com.gathin.tvcompanion`.
  `minSdk 33`, `compileSdk 37`, `targetSdk 36`. `compileSdk 37` — потому что Compose BOM 2026.09.00
  (Compose 1.12.1), `core-ktx` 1.19.1 и `lifecycle-runtime-compose` 2.11.0 ниже 37 не проходят
  `checkDebugAarMetadata` (Task 1; платформу android-37 AGP ставит в SDK сам). `targetSdk` не поднимать:
  Android 17 ограничивает доступ к локальной сети приложениям с `targetSdk 37`. `versionCode 1`,
  `versionName "1.0"`.
- Версии (проверены 2026-10-19; AGP 9.4.1, Kotlin 2.4.20 и Gradle 9.8.0 уже в кэше этого Mac):
  Gradle 9.8.0; AGP 9.4.1 со встроенным Kotlin; плагин `org.jetbrains.kotlin.plugin.compose` 2.4.20;
  Compose BOM 2026.09.00; `androidx.activity:activity-compose` 1.13.0;
  `androidx.lifecycle:lifecycle-runtime-compose` 2.11.0; `androidx.core:core-ktx` 1.19.1;
  `androidx.media3:media3-session` и `media3-common` 1.11.1;
  `org.jetbrains.kotlinx:kotlinx-coroutines-android` 1.11.0; плагин `com.google.protobuf` 0.10.0
  (поддерживает AGP 9), `com.google.protobuf:protoc` и `protobuf-javalite` 4.36.2. Тесты:
  `junit:junit:4.13.2`, `org.json:json:20240303` (в локальных тестах `org.json` Android — заглушка).
  Без navigation-compose, без DI, без kotlinx.serialization.
- Подпись: `TVHOME_KEYSTORE`, `TVHOME_KEYSTORE_PASSWORD`, `TVHOME_KEY_ALIAS` (по умолчанию `tvhome`),
  `TVHOME_KEY_PASSWORD` — как в `launcher/bridge/build.gradle`; без них release подписывается debug-ключом.
- `android:allowBackup="false"`. Токен бриджа, отпечаток его сертификата, адрес ТВ и id телефона —
  в SharedPreferences `tv`; ключ клиента Remote v2 — в AndroidKeyStore.
- Тема: тёмная, как у лаунчера — фон `#000000`, поверхности `#141416`, основной цвет белый, линии
  `#1FFFFFFF`; шрифт Manrope (`launcher/app/src/main/res/font/manrope.ttf` и
  `launcher/FONT-LICENSE-OFL-Manrope.txt` копируются в `companion/`). Dynamic color не используется.
- Строки: по-английски в `res/values/strings.xml`, по-русски в `res/values-ru/strings.xml` (таблица ниже).
- Код и комментарии по-английски, в тоне файлов бриджа. Все строки лога — `Log.i("TvCompanion", ...)`;
  проверки ниже ищут их по этому тегу.
- Бридж: TLS на 47321, mDNS `_gathin-tv._tcp`, одна JSON-строка на сообщение, `hello` с `v` = 1,
  `ping` раз в 60 с, переподключение с паузами 1, 2, 5, 10, 30 с (дальше 30 с), служба
  останавливается, если бридж не отвечает 2 минуты или пропал Wi-Fi.
- Remote service: mDNS `_androidtvremote2._tcp`, сопряжение на 6467, команды на 6466, сообщения с
  префиксом длины varint; ключ клиента RSA 2048 в AndroidKeyStore с самоподписанным сертификатом.
  Сообщения и константы — как в androidtvremote2: `service_name` = `"atvremote"`, в ответ на
  `remote_configure` — `code1` = 615 ∩ возможности ТВ, `device_info` = {`unknown1` 1, `unknown2` "1",
  `package_name` "atvremote", `app_version` "1.0.0"}. ТВ шлёт пинги раз в 5 с; 16 с тишины — соединение
  мёртвое.
- Файлы `.proto` — из androidtvremote2 v0.3.2 (Apache 2.0), авторство в README.
- **Заметки ТВ-стороны** (подтверждены на стике):
  1. Ключ полки кодируется процентами целиком, `+` тоже (`%2B`): бридж декодирует `URLDecoder`ом,
     и сырой `+` станет пробелом.
  2. Бридж закрепляется по SHA-256 сертификата; даты действия сертификата не проверяются.
  3. Один `hello` на соединение: неудавшееся сопряжение повторяется новым соединением.
  4. Без токена поля `"token"` в `hello` нет совсем (`null` бридж теперь тоже принимает, но на это не
     полагаемся).
  5. SmartTube, открытый ссылкой, не сообщает названия: если в `now` нет `title`, название берётся из
     элемента полки с тем ключом, который телефон открыл.
- Наблюдения 2026-10-19, на которые опирается план: Remote service стика отвечает `remote_configure`
  c `code1` = 639 и `remote_set_volume_level` с `volume_max` = 0 и `volume_level` = 0 (громкость идёт по
  HDMI-CEC, цифр нет); телефон — Galaxy SM-S948B, Android 17 (API 37), One UI 9.0.

### Тексты интерфейса

| id | `values-ru` | `values` |
|---|---|---|
| `app_name` | ТВ-пульт | TV Remote |
| `tab_remote` / `tab_apps` / `tab_continue` | Пульт / Приложения / Продолжить | Remote / Apps / Continue |
| `channel_link` / `channel_playing` | Связь с ТВ / Что играет на ТВ | TV connection / Playing on the TV |
| `notif_link` / `notif_searching` | ТВ на связи / Ищу ТВ… | TV connected / Looking for the TV… |
| `setup_find_title` / `setup_find_empty` / `setup_find_again` | Выберите ТВ / В этой сети ТВ не найден / Искать снова | Choose your TV / No TV found on this network / Search again |
| `setup_code_title` / `setup_code_pair` | Код с экрана ТВ / Сопрячь | Code from the TV screen / Pair |
| `setup_code_wrong` / `setup_code_failed` | Код не подошёл / ТВ отменил сопряжение | Wrong code / The TV cancelled pairing |
| `setup_bridge_title` / `setup_bridge_wait` | Подтверждение на ТВ / Жду ответа ТВ… | Confirming on the TV / Waiting for the TV… |
| `setup_cert_changed` / `setup_repair` | Сертификат ТВ изменился / Сопрячь заново | The TV's certificate changed / Pair again |
| `setup_background_title` / `setup_background_allow` / `setup_done` | Работа в фоне / Разрешить / Готово | Background / Allow / Done |
| `setup_background_text` | Чтобы карточка появлялась сама, ТВ-пульту нужно работать без оптимизации батареи. На Samsung добавьте его ещё в список «Приложения, которые никогда не переходят в спящий режим» (Настройки → Батарея → Ограничения фонового использования). | So the card shows up on its own, TV Remote has to run without battery optimisation. On Samsung, also add it to "Never sleeping apps" (Settings → Battery → Background usage limits). |
| `remote_power_on` / `remote_unpaired` / `remote_offline` | Включить ТВ / Телефон больше не сопряжён с ТВ / Пульт не подключён | Turn the TV on / This phone is no longer paired with the TV / Remote not connected |
| `remote_keyboard` / `now_nothing` | Клавиатура / На ТВ ничего не играет | Keyboard / Nothing is playing on the TV |
| `cd_back` … `cd_forward10` (описания кнопок) | Назад, Домой, Тише, Громче, Без звука, Питание, Играть, Пауза, Назад на 10 с, Вперёд на 10 с | Back, Home, Volume down, Volume up, Mute, Power, Play, Pause, Back 10 s, Forward 10 s |

Путь к списку Samsung проверяется на телефоне в Task 9 и правится, если в One UI 9 он другой.

## Review Focus

1. Ключ полки с `+`, пробелами, `&`, `=`, `%`, `?`, кириллицей и эмодзи открывает ровно этот элемент.
   Тест: `LinksTest.shelfKeyRoundTripsThroughUrlDecoder` (Task 4).
2. Часы стика сбиты или сертификат бриджа «просрочен» — телефон всё равно подключается по совпавшему
   отпечатку; другой сертификат с годными датами — отказ и предложение сопрячь заново. Тесты:
   `PinningTest.acceptsExpiredCertificateWhenPinned`, `refusesAnotherCertificate` (Task 4).
3. Ссылка трамплина не дошла (Remote переподключается, ТВ спит, нонс истёк): сопряжение не виснет
   и не шлёт второй `hello` — через 20 с соединение закрывается и всё начинается заново. Тесты:
   `BridgeSessionTest.pairingThatNeverCompletesHangsUp`, `remoteDownHangsUpAtOnce` (Task 5).
4. Плеер почти ничего не сообщает (SmartTube по ссылке без названия, нет обложки, `dur` 0, пустой `can`):
   карточка показывает название с полки или имя приложения, длительность неизвестна, кнопок перемотки
   нет. Тесты: `NowMirrorTest.titleFromTheShelfItemThePhoneOpened`, `noTitleAnywhereShowsTheAppLabel`,
   `PlayerMappingTest.unknownDurationIsUnset`, `noSeekButtonsWithoutSeek` (Task 6).
5. Стик не сообщает громкость (max 0, level 0): качелька и ползунок всё равно шлют шаги, а показанный
   уровень не уползает к краю. Тесты: `TvVolumeTest.stickWithoutNumbersUsesANominalScale`,
   `nominalLevelSnapsBack` (Task 6).

---

## File Structure

`companion/app/src/main/java/com/gathin/tvcompanion/`:

| Файл | Что делает |
|---|---|
| `CompanionApp.kt` | `Application`; держит единственный `TvLink` |
| `remote/Framing.kt` | Кадры с длиной varint: запись, чтение с лимитом |
| `remote/PoloSecret.kt` | Проверка кода и секрет сопряжения |
| `remote/PoloPairing.kt` | Обмен сопряжения (polo) поверх потоков |
| `remote/RemoteSession.kt` | Канал команд: ответы ТВ, клавиши, текст, ссылки; состояние ТВ |
| `remote/TextSync.kt` | Правка поля на телефоне → сообщения для поля на ТВ |
| `remote/ClientIdentity.kt` | Ключ и сертификат клиента в AndroidKeyStore, `SSLContext` для Remote service |
| `remote/RemoteClient.kt` | Сокеты 6466/6467, потоки чтения и записи, переподключение |
| `bridge/BridgeWire.kt` | Модели и JSON-строки протокола бриджа; чтение строки с лимитом |
| `bridge/Links.kt` | Ссылки `tvbridge://` и кодирование ключей полки |
| `bridge/Pinning.kt` | Отпечаток и `X509TrustManager` с закреплением |
| `bridge/Reconnect.kt` | Паузы переподключения, правило «не дома» |
| `bridge/BridgeSession.kt` | Протокол одного соединения со стороны телефона |
| `bridge/BridgeClient.kt` | Сокет, TLS, циклы чтения/записи/пинга, кэш обложек, переподключение |
| `tv/TvStore.kt` | SharedPreferences `tv` |
| `tv/Discovery.kt` | Сопоставление найденных по mDNS сервисов; `TvFinder` поверх `NsdManager` |
| `tv/WifiWatch.kt` | Текущая сеть Wi-Fi для сокетов; `PendingIntent`-подписка на появление Wi-Fi |
| `tv/TvLink.kt` | Оба клиента, состояние «что играет», открыть приложение или элемент полки |
| `player/NowMirror.kt` | `now` + полка → `Mirror` |
| `player/PlayerMapping.kt` | `Mirror` → состояние и команды Media3; команды плеера → `ctl` |
| `player/TvVolume.kt` | Громкость ТВ: зеркало или условная шкала |
| `player/TvPlayer.kt` | Media3 `SimpleBasePlayer` — зеркало ТВ |
| `service/TvLinkService.kt` | Служба `connectedDevice`, `MediaSession`, одно уведомление |
| `service/Notifications.kt` | Каналы и два вида уведомления |
| `service/StartReceiver.kt` | `StartReceiver` (загрузка, обновление) и `WifiUpReceiver` (появился Wi-Fi) → проверка «дома» → служба |
| `service/HomeProbe.kt` | Быстрая проверка: отвечает ли бридж с закреплённым сертификатом |
| `ui/MainActivity.kt` | Настройка или три вкладки |
| `ui/Theme.kt`, `ui/SetupScreen.kt`, `ui/RemoteScreen.kt`, `ui/NowCard.kt`, `ui/Touchpad.kt`, `ui/AppsScreen.kt`, `ui/ShelfScreen.kt`, `ui/ArtImage.kt` | Экраны |

Плюс `companion/{settings.gradle.kts,build.gradle.kts,gradle.properties,gradle/,gradlew*}`,
`companion/app/build.gradle.kts`, `companion/app/proguard-rules.pro`, `app/src/main/proto/*.proto`,
`app/src/main/res/`, `app/src/debug/` (`NowBarProbeService.kt`, `DebugReceiver.kt`, свой манифест),
`companion/tools/polo_vectors.py`, тесты в `app/src/test/java/com/gathin/tvcompanion/` и ресурсы
`app/src/test/resources/`; `.gitignore`, `README.md`.

## Как запускать

- Тесты: `cd companion && ./gradlew :app:testDebugUnitTest -q --console=plain` (один класс:
  `--tests 'com.gathin.tvcompanion.remote.FramingTest'`). Сборка: `./gradlew :app:assembleDebug -q --console=plain`.
- adb — только из SDK: `A=~/Library/Android/sdk/platform-tools/adb` (37.0.0, им же пользуется ARTEMIS).
  Первым в `PATH` стоит Homebrew-adb 34.0.5; у пользователя `adb pair` на нём упал с `protocol fault`.
  Сопрягать заново и не нужно: телефон уже сопряжён по беспроводной отладке и подключается сам:
  `S='adb-R3GL104WHRZ-2YtSbc._adb-tls-connect._tcp.'` (точка в конце — часть серийника; если
  `$A devices -l` показывает другой — взять строку с `R3GL104WHRZ`). Установка:
  `$A -s "$S" install -r app/build/outputs/apk/debug/app-debug.apk`. Лог:
  `$A -s "$S" logcat -d -v epoch -s TvCompanion`.
- Беспроводная отладка выключается, когда телефон теряет Wi-Fi. Всё, что выключает Wi-Fi, делает
  пользователь руками, а потом снова включает отладку.
- ARTEMIS: `mobile_run_task(task_desc=..., model="Flash", device_serial=S)` для коротких действий
  в интерфейсе; `mobile_get_device_state(view_type="screenshot"|"hierarchy", device_serial=S)` — смотреть
  экран. Статус задачи проверять `mobile_manage_task` не реже раза в минуту. Любая ошибка ARTEMIS —
  сначала `mobile_diagnose(device_serial=S)`. Блокировку телефона ARTEMIS не снимает (кроме
  отложенной, см. ниже): перед проверками в приложении попросить пользователя разблокировать телефон;
  для проверок на экране блокировки — `$A -s "$S" shell input keyevent KEYCODE_SLEEP`, через 2 с
  `KEYCODE_WAKEUP`.
- **Экран блокировки — без `mobile_run_task`** (Task 1, шаг 6). Экран блокировки дремлет через ~5 с
  после последнего касания, а шаг ARTEMIS идёт примерно столько же: касания ARTEMIS попадают в дремлющий
  экран. Когда кончается «Отложенная блокировка» One UI, ARTEMIS не запускает задачу («Device Locked»,
  `mobile_diagnose` — `blocked`). А при старте задачи ARTEMIS шлёт `wm dismiss-keyguard`, и пока
  блокировка отложена, это может разблокировать телефон. Поэтому на экране блокировки:
  - смотреть — `mobile_get_device_state(view_type="screenshot"|"hierarchy", device_serial=S)`;
  - нажимать — `$A -s "$S" shell input tap X Y` в центр границ элемента из `view_type="hierarchy"`.
    Границы там — в тысячных долях экрана: `X = (x1 + x2) / 2 × W / 1000`, `Y = (y1 + y2) / 2 × H / 1000`,
    `W×H` — из `$A -s "$S" shell wm size` (`Override size`, если есть, иначе `Physical size`; у SM-S948B
    1440×3120). Пример из Task 1: «Приостановить» [504,916]–[587,955] → `input tap 786 2919`. Если экран
    задремал после чтения иерархии, сначала `KEYCODE_WAKEUP`, потом сразу `input tap`;
  - итог нажатия проверять логом и `dumpsys`, затем снимком `mobile_get_device_state`.
- `am` из adb shell запускает и останавливает только экспортированные службы (иначе
  `Requires permission not exported from uid`), а broadcast неэкспортированному приёмнику молча не
  доходит. Debug-компоненты, которыми управляет shell (`NowBarProbeService`, `DebugReceiver`), —
  `exported="true"` с `android:permission="android.permission.DUMP"`: её держит shell, обычные
  приложения — нет.
- Стик: `TV_HOST=192.168.1.155 tools/venv/bin/python -I tools/tv.py '<команда>'`, тестовый клиент —
  `TV_HOST=192.168.1.155 tools/venv/bin/python -I tools/companion.py ...`. Снимок экрана ТВ:
  `tools/tv.py 'screencap -p /data/local/tmp/s.png'`, `tools/tv.py --pull /data/local/tmp/s.png <scratchpad>/s.png`,
  потом удалить `/data/local/tmp/s.png`.
- Перед тем как что-то включить, нажать или показать на ТВ (код сопряжения, видео, клавиши) —
  предупредить пользователя в чате: ТВ может кто-то смотреть (2026-10-19 на нём был открыт HDrezka).
  В конце проверки вернуть ТВ на домашний экран (`companion.py key HOME`).

---

### Task 1: Каркас проекта и заглушка карточки в Now Bar (допущение 3)

Закрывает допущение 3 спеки до того, как на нём построено остальное.

**Files:**
- Create: `companion/settings.gradle.kts`, `companion/build.gradle.kts`, `companion/gradle.properties`,
  `companion/gradle/libs.versions.toml`, `companion/gradle/wrapper/*`, `companion/gradlew`, `companion/gradlew.bat`
- Create: `companion/app/build.gradle.kts`, `companion/app/proguard-rules.pro`
- Create: `companion/app/src/main/AndroidManifest.xml`, `res/values/strings.xml`, `res/values-ru/strings.xml`,
  `res/drawable/ic_notification.xml`, `res/drawable/ic_launcher_foreground.xml`, `res/mipmap-anydpi/ic_launcher.xml`
- Create: `companion/app/src/main/java/com/gathin/tvcompanion/ui/MainActivity.kt` (пока одна надпись с именем приложения)
- Create: `companion/app/src/debug/AndroidManifest.xml`, `companion/app/src/debug/java/com/gathin/tvcompanion/NowBarProbeService.kt`
- Modify: `.gitignore` (`companion/.gradle/`, `companion/build/`, `companion/app/build/`, `companion/local.properties`)

**Interfaces:**
- Produces: проект собирается `./gradlew :app:assembleDebug`; каталог версий `libs` со всеми версиями из
  Global Constraints; `app/build.gradle.kts` с подписью по `TVHOME_*` и `buildFeatures { compose = true }`.
- Produces: основной манифест с `allowBackup="false"`, `MainActivity` (launcher) и разрешениями
  `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_CONNECTED_DEVICE` (`CHANGE_NETWORK_STATE` — обязательное условие типа `connectedDevice`).
- Produces (только debug): `NowBarProbeService`, служба переднего плана; extra `type` — `connectedDevice`
  (по умолчанию) или `mediaPlayback`; действие `com.gathin.tvcompanion.PROBE_STOP` останавливает её.

- [ ] **Step 1: Gradle.** Скопировать `launcher/gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar`
  и `launcher/local.properties` в `companion/`; в `gradle-wrapper.properties` —
  `distributionUrl=https\://services.gradle.org/distributions/gradle-9.8.0-bin.zip`; затем
  `cd companion && ./gradlew wrapper --gradle-version 9.8.0 -q`. `settings.gradle.kts` — репозитории как в
  `launcher/settings.gradle`, `rootProject.name = "tvcompanion"`, `include(":app")`. Корневой
  `build.gradle.kts` объявляет плагины `apply false`. `gradle.properties`: `org.gradle.jvmargs=-Xmx2g`,
  `android.useAndroidX=true`, `kotlin.code.style=official`. Иконки — векторные: белый контур ТВ на чёрном.
- [ ] **Step 2: Собрать.** `./gradlew :app:assembleDebug -q --console=plain`. Ожидание: `BUILD SUCCESSFUL`.
- [ ] **Step 3: Заглушка.** Debug-манифест объявляет `NowBarProbeService` (`exported="true"` с
  `android:permission="android.permission.DUMP"`: с `exported="false"` команда шага 4 из adb shell
  падает с `Requires permission not exported from uid`, а DUMP держит shell и не получают обычные
  приложения; `foregroundServiceType="connectedDevice|mediaPlayback"`) и разрешение
  `FOREGROUND_SERVICE_MEDIA_PLAYBACK`. Служба: Media3 `MediaSession` (id `probe`) над `SimpleBasePlayer`
  с одним элементом — название «Тестовая карточка», исполнитель «ТВ-пульт», длительность 10 мин,
  обложка — однотонный bitmap 320×180, состояние «играет» с позицией `PositionSupplier.getExtrapolating`;
  `handleSetPlayWhenReady` переключает «играет/пауза» и пишет `probe play` или `probe pause`.
  Уведомление: канал `probe` (`IMPORTANCE_LOW`), `NotificationCompat.Builder` со стилем
  `MediaStyleNotificationHelper.MediaStyle(session)`; `ServiceCompat.startForeground(this, 1, n, type)`,
  где `type` — `FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE` или `..._MEDIA_PLAYBACK` по extra.
- [ ] **Step 4: Поставить и запустить.**
  `$A -s "$S" install -r app/build/outputs/apk/debug/app-debug.apk`,
  `$A -s "$S" shell pm grant com.gathin.tvcompanion android.permission.POST_NOTIFICATIONS`,
  `$A -s "$S" shell am start-foreground-service -n com.gathin.tvcompanion/.NowBarProbeService --es type connectedDevice`.
  Ожидание: `$A -s "$S" shell dumpsys activity services com.gathin.tvcompanion` показывает
  `isForeground=true` и тип `connectedDevice`; `dumpsys media_session` — сессию `probe` в состоянии 3
  (`PLAYING`).
- [ ] **Step 5: Now Bar.** Погасить и зажечь экран (см. «Как запускать»), не разблокируя.
  `mobile_get_device_state(view_type="screenshot", device_serial=S)` и `view_type="hierarchy"`.
  Ожидание: внизу экрана блокировки карточка Now Bar с «Тестовая карточка», обложкой и кнопкой паузы.
- [ ] **Step 6: Пауза из Now Bar.** Не разблокируя, нажать кнопку паузы карточки «Тестовая карточка»
  способом для экрана блокировки (см. «Как запускать»): границы «Приостановить» из
  `mobile_get_device_state(view_type="hierarchy", device_serial=S)` → `$A -s "$S" shell input tap X Y`.
  Не `mobile_run_task`: на экране блокировки ARTEMIS не успевает до дрёмы экрана и может его снять.
  Ожидание: в логе `probe pause`, в `dumpsys media_session` состояние 2 (`PAUSED`), на снимке
  `mobile_get_device_state(view_type="screenshot")` у карточки кнопка «играть».
- [ ] **Step 7: Развилка.** Если в шагах 5–6 карточки нет: остановить заглушку
  (`am start-foreground-service -n ... -a com.gathin.tvcompanion.PROBE_STOP`), попросить пользователя
  проверить, что в настройках экрана блокировки Now Bar включён для медиа, и повторить шаги 4–6 сначала
  с `connectedDevice`, потом с `--es type mediaPlayback`. Итог:
  - **A** — карточка есть с `connectedDevice`: Task 9 использует только этот тип.
  - **B** — только с `mediaPlayback`: Task 9 включает запасной вариант спеки (второй тип на время игры).
  - **C** — нет ни с одним: остановиться и доложить пользователю со снимками экрана.
- [ ] **Step 8: Шторка.** `$A -s "$S" shell cmd statusbar expand-notifications`, снимок через ARTEMIS:
  плеер «Тестовая карточка» в шторке; `cmd statusbar collapse`. Остановить заглушку.
- [ ] **Step 9: Commit.** В теле коммита — итог развилки одной строкой (`Now Bar: A`, `B` или `C`);
  Task 9 читает его через `git log --grep 'Now Bar:'`.

```bash
git add .gitignore companion
git commit -m "Start the Samsung companion app and check its card reaches the Now Bar"
```

---

### Task 2: Remote v2 — кадры, секрет и обмен сопряжения

**Files:**
- Create: `companion/app/src/main/proto/polo.proto`, `companion/app/src/main/proto/remotemessage.proto`
- Modify: `companion/app/build.gradle.kts`, `companion/gradle/libs.versions.toml`, `companion/app/proguard-rules.pro`
- Create: `companion/app/src/main/java/com/gathin/tvcompanion/remote/{Framing,PoloSecret,PoloPairing}.kt`
- Create: `companion/tools/polo_vectors.py`, `companion/app/src/test/resources/polo-vectors.json`
- Test: `companion/app/src/test/java/com/gathin/tvcompanion/remote/{FramingTest,PoloSecretTest,PoloPairingTest}.kt`

**Interfaces:**
- Produces: сгенерированные классы в `com.gathin.tvcompanion.remote.proto`: `PoloProto.OuterMessage`
  (и остальные сообщения polo внутри `PoloProto`), `RemoteMessage`, `RemoteConfigure`, `RemoteKeyCode`,
  `RemoteDirection` и прочие из `remotemessage.proto` отдельными классами.
- Produces: `object Framing { const val MAX_MESSAGE = 65_536; fun write(out: OutputStream, message: ByteArray); fun read(input: InputStream): ByteArray? }` —
  `read` возвращает `null` на чистом конце потока, бросает `EOFException` на оборванном кадре и
  `IOException` на длине больше `MAX_MESSAGE`; `write` пишет длину и тело и делает `flush()`.
- Produces: `object PoloSecret { fun isValidCode(code: String): Boolean; fun compute(client: RSAPublicKey, server: RSAPublicKey, code: String): ByteArray? }`.
- Produces: `class PoloPairing(input: InputStream, output: OutputStream, client: RSAPublicKey, server: RSAPublicKey)`
  с `fun start(clientName: String)`, `fun finish(code: String)`, `class Failed(message: String) : IOException(message)`,
  `class WrongCode : Exception("wrong code")` (оба вложены в `PoloPairing`).

- [ ] **Step 1: Протофайлы.** Скачать из тега v0.3.2:
  `https://raw.githubusercontent.com/tronikos/androidtvremote2/v0.3.2/src/androidtvremote2/{polo,remotemessage}.proto`.
  Заголовки с авторством не трогать. В обоих поставить
  `option java_package = "com.gathin.tvcompanion.remote.proto";` (в `polo.proto` — вместо прежнего,
  `java_outer_classname = "PoloProto"` остаётся), в `remotemessage.proto` ещё
  `option java_multiple_files = true;`, и над изменёнными строками — комментарий
  `// tv-vibehack: Java package for the phone app`.
- [ ] **Step 2: Gradle.** Плагин `com.google.protobuf` 0.10.0;
  `protobuf { protoc { artifact = "com.google.protobuf:protoc:4.36.2" }; generateProtoTasks { all().configureEach { builtins { create("java") { option("lite") } } } } }`;
  `implementation("com.google.protobuf:protobuf-javalite:4.36.2")`. В `proguard-rules.pro`:
  `-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }`. `./gradlew :app:assembleDebug` — успешно.
- [ ] **Step 3: Векторы сопряжения.** Создать `companion/tools/polo_vectors.py` (проверен 2026-10-19
  против androidtvremote2 0.3.2) и сгенерировать ресурс:
  `tools/venv/bin/python -I companion/tools/polo_vectors.py > companion/app/src/test/resources/polo-vectors.json`.

```python
#!/usr/bin/env python3
"""Pairing-secret vectors for the phone's PoloSecret, computed by androidtvremote2 itself.

For each vector: two fresh RSA 2048 certificates and a 4-hex-digit code suffix. The library's own
PairingProtocol.async_finish_pairing is tried with all 256 prefixes against a stand-in TLS transport;
it refuses every prefix but the one that matches the hash's first byte and sends the secret for that
one. Prints JSON to stdout:
    tools/venv/bin/python -I companion/tools/polo_vectors.py > companion/app/src/test/resources/polo-vectors.json
"""
import asyncio
import json
import os
import tempfile

from androidtvremote2.base import _DecodeVarint
from androidtvremote2.certificate_generator import generate_selfsigned_cert
from androidtvremote2.exceptions import InvalidAuth
from androidtvremote2.pairing import PairingProtocol
from androidtvremote2.polo_pb2 import OuterMessage
from cryptography import x509
from cryptography.hazmat.primitives.serialization import Encoding


class Transport:
    """Just what PairingProtocol touches: the server's certificate and writes."""

    def __init__(self, server_der):
        self.server_der, self.written = server_der, bytearray()

    def get_extra_info(self, name):
        return self if name == "ssl_object" else None

    def getpeercert(self, binary_form):
        return self.server_der

    def write(self, data):
        self.written += data

    def is_closing(self):
        return False

    def close(self):
        pass


async def secret(client_pem, server_der, code):
    """The secret the library sends for this code, or None when it refuses the code."""
    with tempfile.NamedTemporaryFile("wb", suffix=".pem", delete=False) as f:
        f.write(client_pem)
    loop = asyncio.get_running_loop()
    p = PairingProtocol(loop.create_future(), "vectors", f.name, loop)
    p.connection_made(Transport(server_der))
    task = asyncio.create_task(p.async_finish_pairing(code))
    while not task.done() and not p.transport.written:
        await asyncio.sleep(0.001)
    if task.done():
        os.unlink(f.name)
        try:
            task.result()
        except InvalidAuth:
            return None
        raise AssertionError("finished without sending a secret")
    ack = OuterMessage(protocol_version=2, status=OuterMessage.Status.STATUS_OK)
    ack.secret_ack.secret = b"\0"
    raw = ack.SerializeToString()
    p.data_received(bytes([len(raw)]) + raw)
    await task
    os.unlink(f.name)
    size, pos = _DecodeVarint(bytes(p.transport.written), 0)
    sent = OuterMessage()
    sent.ParseFromString(bytes(p.transport.written[pos:pos + size]))
    return sent.secret.secret


async def vector(suffix):
    client_pem, _ = generate_selfsigned_cert("client")
    server_pem, _ = generate_selfsigned_cert("server")
    server_der = x509.load_pem_x509_certificate(server_pem).public_bytes(Encoding.DER)
    found, refused = None, []
    for prefix in range(256):
        code = f"{prefix:02X}{suffix}"
        s = await secret(client_pem, server_der, code)
        if s is None:
            refused.append(code)
        else:
            found = (code, s)
    assert found and len(refused) == 255
    return {"client_cert": client_pem.decode(), "server_cert": server_pem.decode(),
            "code": found[0], "secret": found[1].hex(), "wrong_code": refused[0]}


async def main():
    print(json.dumps([await vector(s) for s in ("0000", "A1B2", "FFFF")], indent=2))


asyncio.run(main())
```

- [ ] **Step 4: Падающие тесты.** Помощники в тестах: `ByteArray.toHex()` (строчные hex), загрузка
  векторов `JSONArray(javaClass.getResource("/polo-vectors.json")!!.readText())`, ключ из PEM через
  `CertificateFactory.getInstance("X.509")`.

```kotlin
class FramingTest {
    /** Hands out at most one byte per read, like a slow socket. */
    private class Trickle(bytes: ByteArray) : FilterInputStream(ByteArrayInputStream(bytes)) {
        override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 1))
    }

    @Test fun writesVarintLengthThenBody() {
        val out = ByteArrayOutputStream()
        Framing.write(out, ByteArray(300) { 7 })
        val b = out.toByteArray()
        assertEquals(302, b.size)
        assertEquals(0xAC.toByte(), b[0]); assertEquals(0x02.toByte(), b[1])
    }

    @Test fun readsMessagesSplitAnywhere() {
        val out = ByteArrayOutputStream()
        Framing.write(out, byteArrayOf(1, 2, 3)); Framing.write(out, ByteArray(200) { 9 })
        val input = Trickle(out.toByteArray())
        assertArrayEquals(byteArrayOf(1, 2, 3), Framing.read(input))
        assertEquals(200, Framing.read(input)!!.size)
        assertNull(Framing.read(input))
    }

    @Test(expected = EOFException::class) fun truncatedBodyFails() {
        Framing.read(ByteArrayInputStream(byteArrayOf(5, 1, 2)))
    }

    @Test(expected = IOException::class) fun refusesHugeLength() {
        Framing.read(ByteArrayInputStream(byteArrayOf(0x80.toByte(), 0x80.toByte(), 0x08)))   // 131072
    }
}

class PoloSecretTest {
    @Test fun matchesAndroidTvRemote2() = vectors().forEach { v ->
        assertEquals(v.secret, PoloSecret.compute(v.client, v.server, v.code)!!.toHex())
    }
    @Test fun codeIsCaseInsensitive() = vectors().forEach { v ->
        assertEquals(v.secret, PoloSecret.compute(v.client, v.server, v.code.lowercase())!!.toHex())
    }
    @Test fun refusesCodeWithAWrongCheckByte() = vectors().forEach { v ->
        assertNull(PoloSecret.compute(v.client, v.server, v.wrongCode))
    }
    @Test fun refusesMalformedCodes() {
        val v = vectors().first()
        for (bad in listOf("", "12345", "1234567", "12345G", " 12345")) {
            assertFalse(PoloSecret.isValidCode(bad)); assertNull(PoloSecret.compute(v.client, v.server, bad))
        }
    }
}

class PoloPairingTest {
    private fun ok() = OuterMessage.newBuilder().setProtocolVersion(2).setStatus(OuterMessage.Status.STATUS_OK)
    private fun tv(vararg replies: OuterMessage) =
        ByteArrayOutputStream().also { o -> replies.forEach { Framing.write(o, it.toByteArray()) } }.toByteArray().inputStream()
    private fun sent(out: ByteArrayOutputStream): List<OuterMessage> {
        val input = out.toByteArray().inputStream()
        return generateSequence { Framing.read(input) }.map(OuterMessage::parseFrom).toList()
    }
    private val hex6 = Options.Encoding.newBuilder()
        .setType(Options.Encoding.EncodingType.ENCODING_TYPE_HEXADECIMAL).setSymbolLength(6).build()
    private fun happyTv() = tv(
        ok().setPairingRequestAck(PairingRequestAck.getDefaultInstance()).build(),
        ok().setOptions(Options.newBuilder().addInputEncodings(hex6).setPreferredRole(Options.RoleType.ROLE_TYPE_INPUT)).build(),
        ok().setConfigurationAck(ConfigurationAck.getDefaultInstance()).build(),
        ok().setSecretAck(SecretAck.newBuilder().setSecret(ByteString.copyFrom(byteArrayOf(0)))).build())

    @Test fun walksThroughThePairingExchange() {
        val v = vectors().first(); val out = ByteArrayOutputStream()
        PoloPairing(happyTv(), out, v.client, v.server).apply { start("ТВ-пульт (Galaxy)"); finish(v.code) }
        val m = sent(out)
        assertEquals(4, m.size)
        assertEquals("ТВ-пульт (Galaxy)", m[0].pairingRequest.clientName)
        assertEquals("atvremote", m[0].pairingRequest.serviceName)
        assertEquals(Options.RoleType.ROLE_TYPE_INPUT, m[1].options.preferredRole)
        assertEquals(hex6, m[1].options.getInputEncodings(0))
        assertEquals(Options.RoleType.ROLE_TYPE_INPUT, m[2].configuration.clientRole)
        assertEquals(hex6, m[2].configuration.encoding)
        assertEquals(v.secret, m[3].secret.secret.toByteArray().toHex())
        m.forEach { assertEquals(2, it.protocolVersion); assertEquals(OuterMessage.Status.STATUS_OK, it.status) }
    }

    @Test fun wrongCodeSendsNoSecret() {
        val v = vectors().first(); val out = ByteArrayOutputStream()
        val p = PoloPairing(happyTv(), out, v.client, v.server).apply { start("x") }
        assertThrows(PoloPairing.WrongCode::class.java) { p.finish(v.wrongCode) }
        assertEquals(3, sent(out).size)
    }

    @Test fun tvErrorStatusFails() {
        val v = vectors().first()
        val input = tv(OuterMessage.newBuilder().setProtocolVersion(2).setStatus(OuterMessage.Status.STATUS_ERROR).build())
        assertThrows(PoloPairing.Failed::class.java) { PoloPairing(input, ByteArrayOutputStream(), v.client, v.server).start("x") }
    }

    @Test fun tvHangingUpFails() {
        val v = vectors().first()
        assertThrows(PoloPairing.Failed::class.java) {
            PoloPairing(ByteArrayInputStream(ByteArray(0)), ByteArrayOutputStream(), v.client, v.server).start("x")
        }
    }
}
```

  (`vectors()` — список `Vector(client: RSAPublicKey, server: RSAPublicKey, code: String, secret: String, wrongCode: String)`
  из ресурса; держать его в общем тестовом файле `remote/PoloVectors.kt`.)
- [ ] **Step 5: Убедиться, что падает.** `./gradlew :app:testDebugUnitTest --tests 'com.gathin.tvcompanion.remote.*' -q --console=plain`.
  Ожидание: ошибки компиляции `Unresolved reference: Framing` и т. п.
- [ ] **Step 6: Реализовать.**
  - `Framing`: varint без знака, до 5 байт; тело читать `DataInputStream.readFully`.
  - `PoloSecret.isValidCode`: ровно 6 hex-символов, регистр любой. `compute`: SHA-256 от
    модуль клиента ‖ экспонента клиента ‖ модуль сервера ‖ экспонента сервера ‖ байты кода с 3-го по 6-й
    hex-символ; числа — беззнаковые big-endian байты без ведущих нулей (`BigInteger.toByteArray()` без
    ведущего `0x00`); `null`, если код не годен или первый байт хэша не равен первым двум hex-символам кода.
  - `PoloPairing.start`: шлёт `pairing_request` (`client_name`, `service_name` = `"atvremote"`) → ждёт
    `pairing_request_ack` → шлёт `options` (вход HEX × 6, роль `ROLE_TYPE_INPUT`) → ждёт `options` →
    шлёт `configuration` (HEX × 6, `ROLE_TYPE_INPUT`) → ждёт `configuration_ack`. `finish`: `compute`
    (иначе `WrongCode`, ничего не послав) → `secret` → ждёт `secret_ack`. У каждого исходящего
    `protocol_version` 2 и `STATUS_OK`. Статус ответа не `STATUS_OK`, не то поле или конец потока —
    `Failed`.
- [ ] **Step 7: Тесты проходят.** Та же команда. Ожидание: `BUILD SUCCESSFUL`.
- [ ] **Step 8: Commit.**

```bash
git add companion
git commit -m "Speak the Remote v2 pairing protocol, checked against androidtvremote2"
```

---

### Task 3: Remote v2 — канал команд и текст

**Files:**
- Create: `companion/app/src/main/java/com/gathin/tvcompanion/remote/{RemoteSession,TextSync}.kt`
- Test: `companion/app/src/test/java/com/gathin/tvcompanion/remote/{RemoteSessionTest,TextSyncTest}.kt`

**Interfaces:**
- Consumes: классы `remotemessage.proto` (Task 2).
- Produces: `class RemoteSession(host: Host)` с `interface Host { fun send(m: RemoteMessage); fun started(isOn: Boolean); fun currentApp(pkg: String); fun volume(level: Int, max: Int, muted: Boolean) }`,
  `fun onMessage(m: RemoteMessage)`, `fun key(code: RemoteKeyCode, direction: RemoteDirection = RemoteDirection.SHORT)`,
  `fun text(value: String)`, `fun link(uri: String)`, `companion object { const val FEATURES = 615 }`.
  Методы `@Synchronized`: их зовут поток чтения и интерфейс.
- Produces: `sealed interface TextEdit { data class Type(val text: String) : TextEdit; data class Delete(val count: Int) : TextEdit }`,
  `object TextSync { enum class Mode { REPLACE, APPEND }; var TV_MODE = Mode.REPLACE; fun edits(old: String, new: String, mode: Mode): List<TextEdit> }`
  (`TV_MODE` уточняет Task 10 и делает `val`).

- [ ] **Step 1: Падающие тесты**

```kotlin
class RemoteSessionTest {
    private class Host : RemoteSession.Host {
        val sent = mutableListOf<RemoteMessage>()
        var on: Boolean? = null; var app: String? = null; var volume: Triple<Int, Int, Boolean>? = null
        override fun send(m: RemoteMessage) { sent += m }
        override fun started(isOn: Boolean) { on = isOn }
        override fun currentApp(pkg: String) { app = pkg }
        override fun volume(level: Int, max: Int, muted: Boolean) { volume = Triple(level, max, muted) }
    }
    private val host = Host()
    private val s = RemoteSession(host)
    private fun tv(build: RemoteMessage.Builder.() -> Unit) = s.onMessage(RemoteMessage.newBuilder().apply(build).build())
    private fun configure(code1: Int) = tv { remoteConfigure = RemoteConfigure.newBuilder().setCode1(code1).build() }

    @Test fun configureRepliesWithTheFeaturesBothSidesHave() {
        configure(639)   // what the stick sends
        val c = host.sent.single().remoteConfigure
        assertEquals(615, c.code1)
        assertEquals(1, c.deviceInfo.unknown1); assertEquals("1", c.deviceInfo.unknown2)
        assertEquals("atvremote", c.deviceInfo.packageName); assertEquals("1.0.0", c.deviceInfo.appVersion)
    }
    @Test fun configureDropsFeaturesTheTvLacks() { configure(0b11); assertEquals(0b11, host.sent.single().remoteConfigure.code1) }
    @Test fun setActiveRepliesWithTheActiveFeatures() {
        configure(639); tv { remoteSetActive = RemoteSetActive.getDefaultInstance() }
        assertEquals(615, host.sent.last().remoteSetActive.active)
    }
    @Test fun answersPings() {
        tv { remotePingRequest = RemotePingRequest.newBuilder().setVal1(7).build() }
        assertEquals(7, host.sent.single().remotePingResponse.val1)
    }
    @Test fun startReportsWhetherTheTvIsOn() { tv { remoteStart = RemoteStart.newBuilder().setStarted(false).build() }; assertEquals(false, host.on) }
    @Test fun volumeIsPassedOnAsIs() {
        tv { remoteSetVolumeLevel = RemoteSetVolumeLevel.newBuilder().setVolumeMax(0).setVolumeLevel(0).build() }
        assertEquals(Triple(0, 0, false), host.volume)
    }
    @Test fun imeKeyInjectTellsTheCurrentApp() {
        tv { remoteImeKeyInject = RemoteImeKeyInject.newBuilder().setAppInfo(RemoteAppInfo.newBuilder().setAppPackage("ru.astroapps.hdrezka").build()).build() }
        assertEquals("ru.astroapps.hdrezka", host.app)
    }
    @Test fun textUsesTheCountersTheTvSent() {
        tv { remoteImeBatchEdit = RemoteImeBatchEdit.newBuilder().setImeCounter(5).setFieldCounter(7).build() }
        s.text("привет")
        val e = host.sent.single().remoteImeBatchEdit
        assertEquals(5, e.imeCounter); assertEquals(7, e.fieldCounter)
        val info = e.getEditInfo(0)
        assertEquals(1, info.insert)
        assertEquals(5, info.textFieldStatus.start); assertEquals(5, info.textFieldStatus.end)
        assertEquals("привет", info.textFieldStatus.value)
    }
    @Test fun keyIsAShortPressByDefault() {
        s.key(RemoteKeyCode.KEYCODE_DPAD_UP)
        val k = host.sent.single().remoteKeyInject
        assertEquals(RemoteKeyCode.KEYCODE_DPAD_UP, k.keyCode); assertEquals(RemoteDirection.SHORT, k.direction)
    }
    @Test fun linkIsAnAppLinkLaunch() {
        s.link("tvbridge://open?app=org.jellyfin.androidtv")
        assertEquals("tvbridge://open?app=org.jellyfin.androidtv", host.sent.single().remoteAppLinkLaunchRequest.appLink)
    }
}

class TextSyncTest {
    private fun r(old: String, new: String) = TextSync.edits(old, new, TextSync.Mode.REPLACE)
    private fun a(old: String, new: String) = TextSync.edits(old, new, TextSync.Mode.APPEND)

    @Test fun replaceSendsTheWholeField() = assertEquals(listOf(TextEdit.Type("абв")), r("аб", "абв"))
    @Test fun replaceClearsWithDeletes() = assertEquals(listOf(TextEdit.Delete(3)), r("абв", ""))
    @Test fun nothingChangedSendsNothing() = assertEquals(emptyList<TextEdit>(), r("аб", "аб"))
    @Test fun appendSendsOnlyTheNewTail() = assertEquals(listOf(TextEdit.Type("в")), a("аб", "абв"))
    @Test fun appendDeletesFromTheEnd() = assertEquals(listOf(TextEdit.Delete(1)), a("абв", "аб"))
    @Test fun appendRetypesAfterAnEditInTheMiddle() = assertEquals(listOf(TextEdit.Delete(3), TextEdit.Type("агв")), a("абв", "агв"))
    @Test fun deletesCountCodePoints() = assertEquals(listOf(TextEdit.Delete(2)), r("a😀", ""))
}
```

- [ ] **Step 2: Убедиться, что падает.** `--tests 'com.gathin.tvcompanion.remote.*'`. Ожидание: ошибки компиляции.
- [ ] **Step 3: Реализовать.** `RemoteSession` повторяет `RemoteProtocol._handle_message` из
  androidtvremote2: `active = FEATURES and code1`; `remote_set_active` → `active`; пинг → `val1`;
  `remote_ime_batch_edit` запоминает оба счётчика; `remote_start` → `started`; громкость →
  `volume(volume_level, volume_max, volume_muted)`; `remote_ime_key_inject` → `currentApp(app_package)`;
  остальное игнорируется. `text`: одно `edit_info` с `insert` = 1 и `start` = `end` = `value.length - 1`
  (UTF-16, как считает Java на ТВ). `TextSync`: `REPLACE` — `Type(new)`, если `new` не пуст и
  отличается; пустой `new` — `Delete(число кодовых точек old)`. `APPEND` — хвост, если `new`
  продолжает `old`; `Delete` разницы, если `old` продолжает `new`; иначе `Delete(old)` и `Type(new)`.
- [ ] **Step 4: Тесты проходят.**
- [ ] **Step 5: Commit.** `git commit -m "Answer the TV's Remote v2 channel and turn edits into IME messages"` (с файлами задачи).

---

### Task 4: Протокол бриджа — сообщения, ссылки, закрепление, паузы

**Files:**
- Create: `companion/app/src/main/java/com/gathin/tvcompanion/bridge/{BridgeWire,Links,Pinning,Reconnect}.kt`
- Create: `companion/app/src/test/resources/expired-ec.pem`
- Test: `companion/app/src/test/java/com/gathin/tvcompanion/bridge/{BridgeWireTest,LinksTest,PinningTest,ReconnectTest}.kt`

**Interfaces:**
- Produces (`BridgeWire.kt`):
  - `data class NowInfo(val state: String, val app: String?, val label: String?, val title: String?, val subtitle: String?, val pos: Long, val dur: Long, val speed: Float, val art: String?, val can: Set<String>)`
    с `companion object { val IDLE = NowInfo("idle", null, null, null, null, 0, 0, 0f, null, emptySet()) }`
  - `data class ShelfItem(val key: String, val app: String, val title: String?, val subtitle: String?, val pos: Long, val dur: Long, val art: String?)`
  - `data class AppItem(val pkg: String, val label: String, val art: String?)`
  - `data class Ctl(val action: String, val ms: Long? = null)`
  - `sealed interface FromBridge` с `data object Welcome`, `data class Nonce(val nonce: String)`,
    `data class Paired(val token: String)`, `data class Now(val info: NowInfo)`,
    `class Art(val id: String, val jpeg: ByteArray)`, `data class Shelf(val items: List<ShelfItem>)`,
    `data class Apps(val items: List<AppItem>)`, `data object Pong`, `data class Err(val code: String)`
  - `object BridgeWire { const val VERSION = 1; const val MAX_LINE = 1_048_576; fun hello(id: String, name: String, token: String?): String; fun ctl(c: Ctl): String; fun get(what: String, artId: String? = null): String; fun ping(): String; fun parse(line: String): FromBridge?; fun readLine(input: InputStream): String? }`
- Produces: `object Links { fun pair(nonce: String): String; fun openKey(key: String): String; fun openApp(pkg: String): String; fun percentEncode(s: String): String; fun packageOf(key: String): String }`.
- Produces: `object Pinning { fun fingerprint(cert: X509Certificate): String }` (SHA-256 DER, строчный hex);
  `class PinnedTrustManager(private val pin: String?) : X509TrustManager` с `@Volatile var seen: String?`
  и `@Volatile var mismatch: Boolean` (оба `private set`).
- Produces: `object Reconnect { val STEPS_MS = listOf(1_000L, 2_000L, 5_000L, 10_000L, 30_000L); const val AWAY_AFTER_MS = 120_000L; fun delayMs(attempt: Int): Long; fun isAway(lastHomeAt: Long, now: Long): Boolean }`.

- [ ] **Step 1: Фикстура.** Самоподписанный EC-сертификат, годный только в 2000 году:

```bash
tools/venv/bin/python -I -c '
import datetime as d
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID
k = ec.generate_private_key(ec.SECP256R1())
n = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "tvbridge companion")])
c = (x509.CertificateBuilder().subject_name(n).issuer_name(n).public_key(k.public_key()).serial_number(1)
     .not_valid_before(d.datetime(2000, 1, 1)).not_valid_after(d.datetime(2001, 1, 1)).sign(k, hashes.SHA256()))
print(c.public_bytes(serialization.Encoding.PEM).decode(), end="")' > companion/app/src/test/resources/expired-ec.pem
```

- [ ] **Step 2: Падающие тесты**

```kotlin
class BridgeWireTest {
    @Test fun unpairedHelloHasNoTokenKeyAtAll() {
        val o = JSONObject(BridgeWire.hello("p-1", "Galaxy S26", token = null))
        assertEquals("hello", o.getString("t")); assertEquals(1, o.getInt("v")); assertEquals("p-1", o.getString("id"))
        assertFalse(o.has("token"))
    }
    @Test fun pairedHelloCarriesTheToken() = assertEquals("ab", JSONObject(BridgeWire.hello("p-1", "Galaxy", "ab")).getString("token"))
    @Test fun seekCarriesMs() {
        val o = JSONObject(BridgeWire.ctl(Ctl("seek", 42_000)))
        assertEquals("ctl", o.getString("t")); assertEquals("seek", o.getString("a")); assertEquals(42_000L, o.getLong("ms"))
    }
    @Test fun pauseHasNoMs() = assertFalse(JSONObject(BridgeWire.ctl(Ctl("pause"))).has("ms"))
    @Test fun getArtCarriesTheId() {
        val o = JSONObject(BridgeWire.get("art", "0123456789abcdef"))
        assertEquals("get", o.getString("t")); assertEquals("art", o.getString("what")); assertEquals("0123456789abcdef", o.getString("id"))
    }
    @Test fun linesStaySingleLine() = assertFalse(BridgeWire.hello("p-1", "Galaxy\n\"S26\"", null).contains('\n'))
    @Test fun parsesNowPlaying() {
        val m = BridgeWire.parse("""{"t":"now","state":"playing","app":"org.smarttube.beta","label":"SmartTube","title":"Big Buck Bunny","pos":10000,"dur":600000,"speed":1.0,"art":"0123456789abcdef","can":["pause","seek"]}""")
        assertEquals(FromBridge.Now(NowInfo("playing", "org.smarttube.beta", "SmartTube", "Big Buck Bunny", null,
            10_000, 600_000, 1f, "0123456789abcdef", setOf("pause", "seek"))), m)
    }
    @Test fun idleNowHasOnlyTheState() = assertEquals(FromBridge.Now(NowInfo.IDLE), BridgeWire.parse("""{"t":"now","state":"idle"}"""))
    @Test fun parsesArt() {
        val m = BridgeWire.parse("""{"t":"art","id":"0123456789abcdef","data":"/9j/"}""") as FromBridge.Art
        assertEquals("0123456789abcdef", m.id); assertArrayEquals(byteArrayOf(-1, -40, -1), m.jpeg)
    }
    @Test fun parsesShelfAndApps() {
        assertEquals(FromBridge.Shelf(listOf(ShelfItem("org.smarttube.beta|id:x", "org.smarttube.beta", "A", null, 5, 10, null))),
            BridgeWire.parse("""{"t":"shelf","items":[{"key":"org.smarttube.beta|id:x","app":"org.smarttube.beta","title":"A","pos":5,"dur":10}]}"""))
        assertEquals(FromBridge.Apps(listOf(AppItem("org.jellyfin.androidtv", "Jellyfin", "fedcba9876543210"))),
            BridgeWire.parse("""{"t":"apps","items":[{"pkg":"org.jellyfin.androidtv","label":"Jellyfin","art":"fedcba9876543210"}]}"""))
    }
    @Test fun parsesSimpleMessages() {
        assertEquals(FromBridge.Welcome, BridgeWire.parse("""{"t":"welcome"}"""))
        assertEquals(FromBridge.Pong, BridgeWire.parse("""{"t":"pong"}"""))
        assertEquals(FromBridge.Nonce("00ff"), BridgeWire.parse("""{"t":"pair","nonce":"00ff"}"""))
        assertEquals(FromBridge.Paired("ab"), BridgeWire.parse("""{"t":"paired","token":"ab"}"""))
        assertEquals(FromBridge.Err("busy"), BridgeWire.parse("""{"t":"err","code":"busy"}"""))
    }
    @Test fun ignoresUnknownAndMalformedLines() {
        assertNull(BridgeWire.parse("""{"t":"later"}""")); assertNull(BridgeWire.parse("not json"))
    }
    @Test fun readLineSplitsOnNewlines() {
        val input = "a\r\nб\n".byteInputStream()
        assertEquals("a", BridgeWire.readLine(input)); assertEquals("б", BridgeWire.readLine(input)); assertNull(BridgeWire.readLine(input))
    }
    @Test fun readLineRefusesHugeLines() {
        assertThrows(IOException::class.java) { BridgeWire.readLine(ByteArray(BridgeWire.MAX_LINE + 1) { 'a'.code.toByte() }.inputStream()) }
    }
}

class LinksTest {
    @Test fun shelfKeyRoundTripsThroughUrlDecoder() {
        val key = "org.smarttube.beta|t:C++ & Rust: 1+1=2? 100% да 🎬"
        val encoded = Links.openKey(key).removePrefix("tvbridge://open?k=")
        assertTrue(Links.openKey(key).startsWith("tvbridge://open?k="))
        for (c in listOf('+', ' ', '&', '=', '?', '|')) assertFalse("raw $c", encoded.contains(c))
        assertEquals(key, URLDecoder.decode(encoded, "UTF-8"))   // what TrampolineLink does on the TV
    }
    @Test fun pairLinkCarriesTheNonce() = assertEquals("tvbridge://pair?n=00ff", Links.pair("00ff"))
    @Test fun appLinkCarriesThePackage() = assertEquals("tvbridge://open?app=org.jellyfin.androidtv", Links.openApp("org.jellyfin.androidtv"))
    @Test fun packageOfAKey() = assertEquals("org.smarttube.beta", Links.packageOf("org.smarttube.beta|id:aqz-KE-bpKQ"))
}

class PinningTest {
    private fun cert(pem: String) = CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream()) as X509Certificate
    private val expired = cert(javaClass.getResource("/expired-ec.pem")!!.readText())
    private val other = cert(JSONArray(javaClass.getResource("/polo-vectors.json")!!.readText()).getJSONObject(0).getString("server_cert"))

    @Test fun fingerprintIsSha256OfTheDerBytes() = assertEquals(
        MessageDigest.getInstance("SHA-256").digest(expired.encoded).joinToString("") { "%02x".format(it) }, Pinning.fingerprint(expired))
    @Test fun acceptsExpiredCertificateWhenPinned() {
        val tm = PinnedTrustManager(Pinning.fingerprint(expired))
        tm.checkServerTrusted(arrayOf(expired), "ECDHE_ECDSA")
        assertFalse(tm.mismatch)
    }
    @Test fun firstConnectionAcceptsAnyCertificateAndRemembersIt() {
        val tm = PinnedTrustManager(null)
        tm.checkServerTrusted(arrayOf(other), "RSA")
        assertEquals(Pinning.fingerprint(other), tm.seen)
    }
    @Test fun refusesAnotherCertificate() {
        val tm = PinnedTrustManager(Pinning.fingerprint(expired))
        assertThrows(CertificateException::class.java) { tm.checkServerTrusted(arrayOf(other), "RSA") }
        assertTrue(tm.mismatch)
    }
}

class ReconnectTest {
    @Test fun backsOffOneTwoFiveTenThenThirty() =
        assertEquals(listOf(1_000L, 2_000L, 5_000L, 10_000L, 30_000L, 30_000L), (0..5).map(Reconnect::delayMs))
    @Test fun awayAfterTwoMinutes() {
        assertFalse(Reconnect.isAway(lastHomeAt = 1_000, now = 120_999)); assertTrue(Reconnect.isAway(lastHomeAt = 1_000, now = 121_000))
    }
}
```

- [ ] **Step 3: Убедиться, что падает.** `--tests 'com.gathin.tvcompanion.bridge.*'`.
- [ ] **Step 4: Реализовать.** `BridgeWire` на `org.json`; отсутствующее и `null` строковое поле — `null`
  в модели (не `"null"` и не `""` от `optString`), отсутствующее число — 0, `can` — пустое множество; `art.data` — `java.util.Base64`; `parse` возвращает `null` на
  незнакомом `t` и битом JSON. `readLine` как `Wire.readLine` на ТВ, с лимитом `MAX_LINE` (`IOException`).
  `Links.percentEncode`: UTF-8, всё кроме `A–Z a–z 0–9 - . _ ~` — `%XX` заглавными (не `URLEncoder`:
  тот делает из пробела `+`, и не `android.net.Uri`: в локальных тестах это заглушка).
  `PinnedTrustManager`: `checkServerTrusted` считает отпечаток `chain[0]`, запоминает его в `seen`, при
  заданном и несовпавшем `pin` ставит `mismatch` и бросает `CertificateException`; даты не проверяет;
  `checkClientTrusted` бросает; `acceptedIssuers` пуст.
- [ ] **Step 5: Тесты проходят.**
- [ ] **Step 6: Commit.** `git commit -m "Add the phone side of the bridge protocol: messages, links, pinning"`.

---

### Task 5: `BridgeSession` — одно соединение с бриджем

**Files:**
- Create: `companion/app/src/main/java/com/gathin/tvcompanion/bridge/BridgeSession.kt`
- Test: `companion/app/src/test/java/com/gathin/tvcompanion/bridge/BridgeSessionTest.kt`

**Interfaces:**
- Consumes: `BridgeWire`, `Links`, модели (Task 4).
- Produces: `class BridgeSession(private val creds: Credentials, private val host: Host, private val clock: () -> Long)` с
  `data class Credentials(val phoneId: String, val name: String, val token: String?)`,
  `interface Host { fun send(line: String); fun openLink(uri: String): Boolean; fun paired(token: String); fun forgetToken(); fun hangUp(reason: String); fun welcomed(); fun now(info: NowInfo); fun shelf(items: List<ShelfItem>); fun apps(items: List<AppItem>); fun art(id: String, jpeg: ByteArray) }`,
  `fun start()` (единственный `hello`), `fun onLine(line: String)`, `fun tick()` (зовётся раз в секунду:
  пинг и тайм-аут сопряжения), `companion object { const val PAIRING_TIMEOUT_MS = 20_000L; const val PING_EVERY_MS = 60_000L }`.

- [ ] **Step 1: Падающие тесты**

```kotlin
class BridgeSessionTest {
    private class Host : BridgeSession.Host {
        val sent = mutableListOf<String>(); val links = mutableListOf<String>(); var linkOk = true
        var token: String? = null; var tokenForgotten = false; var hungUp: String? = null
        var welcomed = false; var now: NowInfo? = null
        override fun send(line: String) { sent += line }
        override fun openLink(uri: String) = linkOk.also { links += uri }
        override fun paired(token: String) { this.token = token }
        override fun forgetToken() { tokenForgotten = true }
        override fun hangUp(reason: String) { hungUp = reason }
        override fun welcomed() { welcomed = true }
        override fun now(info: NowInfo) { now = info }
        override fun shelf(items: List<ShelfItem>) {}
        override fun apps(items: List<AppItem>) {}
        override fun art(id: String, jpeg: ByteArray) {}
    }
    private val nonce = "0123456789abcdef0123456789abcdef"
    private var clock = 0L
    private val host = Host()
    private fun session(token: String?) = BridgeSession(BridgeSession.Credentials("p-1", "Galaxy", token), host) { clock }.apply { start() }
    private fun hellos() = host.sent.count { JSONObject(it).getString("t") == "hello" }
    private fun pings() = host.sent.count { JSONObject(it).getString("t") == "ping" }

    @Test fun unpairedHelloCarriesNoToken() { session(null); assertFalse(JSONObject(host.sent.single()).has("token")) }
    @Test fun nonceIsOpenedThroughTheRemoteService() {
        session(null).onLine("""{"t":"pair","nonce":"$nonce"}""")
        assertEquals(listOf("tvbridge://pair?n=$nonce"), host.links)
    }
    @Test fun pairedTokenIsKeptThenWelcomed() {
        val s = session(null)
        s.onLine("""{"t":"pair","nonce":"$nonce"}"""); s.onLine("""{"t":"paired","token":"ab"}"""); s.onLine("""{"t":"welcome"}""")
        assertEquals("ab", host.token); assertTrue(host.welcomed)
    }
    @Test fun pairingThatNeverCompletesHangsUp() {
        val s = session(null)
        s.onLine("""{"t":"pair","nonce":"$nonce"}""")
        clock = 19_999; s.tick(); assertNull(host.hungUp)
        clock = 20_000; s.tick(); assertEquals("pairing timed out", host.hungUp)
        assertEquals(1, hellos())
    }
    @Test fun remoteDownHangsUpAtOnce() {
        host.linkOk = false
        session(null).onLine("""{"t":"pair","nonce":"$nonce"}""")
        assertEquals("remote not connected", host.hungUp)
    }
    @Test fun revokedPhoneForgetsTokenAndHangsUp() {
        session("ab").onLine("""{"t":"err","code":"unauthorized"}""")
        assertTrue(host.tokenForgotten); assertEquals("unauthorized", host.hungUp)
    }
    @Test fun busyBridgeHangsUp() { session("ab").onLine("""{"t":"err","code":"busy"}"""); assertEquals("busy", host.hungUp) }
    @Test fun noSessionTurnsTheCardIdle() {
        session("ab").onLine("""{"t":"err","code":"no_session"}""")
        assertEquals(NowInfo.IDLE, host.now)
    }
    @Test fun pingsEveryMinute() {
        val s = session("ab")
        clock = 59_999; s.tick(); assertEquals(0, pings())
        clock = 60_000; s.tick(); assertEquals(1, pings())
        clock = 119_999; s.tick(); assertEquals(1, pings())
        clock = 120_000; s.tick(); assertEquals(2, pings())
    }
}
```

- [ ] **Step 2: Убедиться, что падает.** `--tests 'com.gathin.tvcompanion.bridge.BridgeSessionTest'`.
- [ ] **Step 3: Реализовать.** `start` шлёт `BridgeWire.hello(phoneId, name, token)` и запоминает время
  для пингов; второго `hello` класс не шлёт никогда. `Nonce` (только без токена) → `openLink(Links.pair(n))`;
  `false` → `hangUp("remote not connected")`, иначе запомнить время нонса. `Paired` → `paired(token)`,
  сбросить время нонса. `Welcome`, `Now`, `Shelf`, `Apps`, `Art` → хосту. `Err`: `unauthorized` →
  `forgetToken()` и `hangUp("unauthorized")`; `busy` → `hangUp("busy")`; `no_session` → `now(NowInfo.IDLE)`;
  `bad_request` — строка в лог. `tick`: нонс старше `PAIRING_TIMEOUT_MS` без `paired` →
  `hangUp("pairing timed out")`; с последнего пинга (или `start`) прошло `PING_EVERY_MS` → `ping`.
  Методы `@Synchronized`.
- [ ] **Step 4: Тесты проходят.**
- [ ] **Step 5: Commit.** `git commit -m "Run one bridge connection from the phone: hello, pairing, pushes"`.

---

### Task 6: «Что играет» для плеера и громкость

**Files:**
- Create: `companion/app/src/main/java/com/gathin/tvcompanion/player/{NowMirror,PlayerMapping,TvVolume}.kt`
- Test: `companion/app/src/test/java/com/gathin/tvcompanion/player/{NowMirrorTest,PlayerMappingTest,TvVolumeTest}.kt`

**Interfaces:**
- Consumes: `NowInfo`, `ShelfItem`, `Ctl` (Task 4); `RemoteKeyCode` (Task 2); `androidx.media3.common.Player`, `C`.
- Produces: `enum class Playback { PLAYING, PAUSED, BUFFERING, IDLE }`;
  `data class Mirror(val playback: Playback, val app: String?, val title: String?, val subtitle: String?, val artId: String?, val positionMs: Long, val durationMs: Long, val speed: Float, val can: Set<String>)`
  с `companion object { val IDLE }`; `object NowMirror { fun of(now: NowInfo, shelf: List<ShelfItem>, openedKey: String?): Mirror; fun keepOpenedKey(openedKey: String?, now: NowInfo): String? }`.
- Produces: `enum class SlotButton { SKIP_BACK_10, SKIP_FORWARD_10, PREV, NEXT }`;
  `object PlayerMapping { fun playbackState(m: Mirror): Int; fun playWhenReady(m: Mirror): Boolean; fun commands(m: Mirror): Set<Int>; fun durationUs(m: Mirror): Long; fun buttons(m: Mirror): List<SlotButton>; fun ctl(seekCommand: Int, positionMs: Long): Ctl? }`.
- Produces: `class TvVolume { val max: Int; val level: Int; val muted: Boolean; fun reported(level: Int, max: Int, muted: Boolean); fun keysToReach(target: Int): Pair<RemoteKeyCode, Int>? }`
  (`@Synchronized`; без отчёта — условная шкала).

- [ ] **Step 1: Падающие тесты**

```kotlin
class NowMirrorTest {
    private val key = "org.smarttube.beta|id:aqz-KE-bpKQ"
    private val shelf = listOf(ShelfItem(key, "org.smarttube.beta", "Big Buck Bunny", "Blender", 1_000, 600_000, "0123456789abcdef"))
    private fun now(title: String?, app: String = "org.smarttube.beta", state: String = "playing") =
        NowInfo(state, app, "SmartTube", title, null, 10_000, 600_000, 1f, null, setOf("pause", "seek"))

    @Test fun titleFromTheShelfItemThePhoneOpened() {
        val m = NowMirror.of(now(null), shelf, key)
        assertEquals("Big Buck Bunny", m.title); assertEquals("Blender", m.subtitle); assertEquals("0123456789abcdef", m.artId)
    }
    @Test fun aTitleOfItsOwnWins() {
        val m = NowMirror.of(now("Sintel"), shelf, key)
        assertEquals("Sintel", m.title); assertEquals("SmartTube", m.subtitle); assertNull(m.artId)
    }
    @Test fun anotherAppDoesNotBorrowTheOpenedItem() = assertEquals("VK Видео",
        NowMirror.of(NowInfo("playing", "com.vk.tv", "VK Видео", null, null, 0, 0, 1f, null, emptySet()), shelf, key).title)
    @Test fun noTitleAnywhereShowsTheAppLabel() {
        val m = NowMirror.of(now(null), shelf, null)
        assertEquals("SmartTube", m.title); assertNull(m.subtitle)
    }
    @Test fun pausedDoesNotRun() = assertEquals(0f, NowMirror.of(now("x", state = "paused"), shelf, null).speed)
    @Test fun unknownStatesAreIdle() {
        assertEquals(Playback.IDLE, NowMirror.of(NowInfo.IDLE, shelf, key).playback)
        assertEquals(Playback.IDLE, NowMirror.of(now("x", state = "stopped"), shelf, key).playback)
    }
    @Test fun openedKeyLastsUntilAnotherAppPlaysOrATitleComes() {
        assertEquals(key, NowMirror.keepOpenedKey(key, now(null)))
        assertEquals(key, NowMirror.keepOpenedKey(key, NowInfo.IDLE))
        assertNull(NowMirror.keepOpenedKey(key, now(null, app = "com.vk.tv")))
        assertNull(NowMirror.keepOpenedKey(key, now("Sintel")))
    }
}

class PlayerMappingTest {
    private fun m(p: Playback, can: Set<String> = setOf("pause", "seek"), dur: Long = 600_000) =
        Mirror(p, "org.smarttube.beta", "Big Buck Bunny", null, null, 10_000, dur, if (p == Playback.PLAYING) 1f else 0f, can)

    @Test fun playingIsReadyAndPlaying() {
        assertEquals(Player.STATE_READY, PlayerMapping.playbackState(m(Playback.PLAYING))); assertTrue(PlayerMapping.playWhenReady(m(Playback.PLAYING)))
    }
    @Test fun pausedIsReadyNotPlaying() {
        assertEquals(Player.STATE_READY, PlayerMapping.playbackState(m(Playback.PAUSED))); assertFalse(PlayerMapping.playWhenReady(m(Playback.PAUSED)))
    }
    @Test fun bufferingWantsToPlay() {
        assertEquals(Player.STATE_BUFFERING, PlayerMapping.playbackState(m(Playback.BUFFERING))); assertTrue(PlayerMapping.playWhenReady(m(Playback.BUFFERING)))
    }
    @Test fun idleKeepsOnlyTheVolume() {
        val c = PlayerMapping.commands(Mirror.IDLE)
        assertEquals(Player.STATE_IDLE, PlayerMapping.playbackState(Mirror.IDLE))
        assertFalse(Player.COMMAND_PLAY_PAUSE in c); assertTrue(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS in c)
    }
    @Test fun noSeekButtonsWithoutSeek() {
        val x = m(Playback.PLAYING, setOf("pause"))
        assertFalse(Player.COMMAND_SEEK_BACK in PlayerMapping.commands(x)); assertEquals(emptyList<SlotButton>(), PlayerMapping.buttons(x))
    }
    @Test fun seekGivesTenSecondButtons() {
        val c = PlayerMapping.commands(m(Playback.PLAYING))
        assertTrue(c.containsAll(setOf(Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)))
        assertEquals(listOf(SlotButton.SKIP_BACK_10, SlotButton.SKIP_FORWARD_10), PlayerMapping.buttons(m(Playback.PLAYING)))
    }
    @Test fun nextAndPrevTakeTheSlots() = assertEquals(
        listOf(SlotButton.PREV, SlotButton.NEXT, SlotButton.SKIP_BACK_10, SlotButton.SKIP_FORWARD_10),
        PlayerMapping.buttons(m(Playback.PLAYING, setOf("pause", "seek", "next", "prev"))))
    @Test fun unknownDurationIsUnset() = assertEquals(C.TIME_UNSET, PlayerMapping.durationUs(m(Playback.PLAYING, dur = 0)))
    @Test fun seekCommandsBecomeCtl() {
        assertEquals(Ctl("skip", -10_000), PlayerMapping.ctl(Player.COMMAND_SEEK_BACK, 0))
        assertEquals(Ctl("skip", 10_000), PlayerMapping.ctl(Player.COMMAND_SEEK_FORWARD, 0))
        assertEquals(Ctl("seek", 42_000), PlayerMapping.ctl(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, 42_000))
        assertNull(PlayerMapping.ctl(Player.COMMAND_SEEK_TO_DEFAULT_POSITION, 0))
    }
}

class TvVolumeTest {
    @Test fun stickWithoutNumbersUsesANominalScale() {
        val v = TvVolume(); v.reported(level = 0, max = 0, muted = false)
        assertEquals(20, v.max); assertEquals(10, v.level)
    }
    @Test fun stepsAreCappedAtFivePerChange() = assertEquals(RemoteKeyCode.KEYCODE_VOLUME_UP to 5, TvVolume().keysToReach(19))
    @Test fun nominalLevelSnapsBack() { val v = TvVolume(); v.keysToReach(12); assertEquals(10, v.level) }
    @Test fun realNumbersAreMirrored() {
        val v = TvVolume(); v.reported(level = 7, max = 15, muted = false)
        assertEquals(RemoteKeyCode.KEYCODE_VOLUME_DOWN to 2, v.keysToReach(5)); assertEquals(5, v.level)
    }
    @Test fun sameLevelSendsNothing() = assertNull(TvVolume().keysToReach(10))
}
```

- [ ] **Step 2: Убедиться, что падает.** `--tests 'com.gathin.tvcompanion.player.*'`.
- [ ] **Step 3: Реализовать.**
  - `NowMirror.of`: `state` `playing`/`paused`/`buffering` → своё, всё прочее → `IDLE` (тогда `Mirror.IDLE`).
    Элемент полки `item` берётся, только если `now.title == null`, `openedKey != null`,
    `Links.packageOf(openedKey) == now.app` и в `shelf` есть этот ключ. `title = now.title ?: item?.title ?: now.label ?: now.app`;
    `subtitle = now.subtitle ?: item?.subtitle ?: now.label.takeIf { it != title }`;
    `artId = now.art ?: item?.art`; `speed` — `now.speed` только при `PLAYING`, иначе 0.
    `keepOpenedKey`: `null`, если `now` не `idle` и (приложение другое или есть свой `title`), иначе тот же ключ.
  - `PlayerMapping`: громкость (`COMMAND_GET_DEVICE_VOLUME`, `COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS`,
    `COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS`) есть всегда; не `IDLE` — ещё `COMMAND_PLAY_PAUSE`,
    `COMMAND_GET_CURRENT_MEDIA_ITEM`, `COMMAND_GET_METADATA`, `COMMAND_GET_TIMELINE`; `seek` в `can` — ещё
    `COMMAND_SEEK_BACK`, `COMMAND_SEEK_FORWARD`, `COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM`. Кнопки: слот «назад» —
    `PREV`, если есть `prev`, иначе `SKIP_BACK_10`, если есть `seek`; «вперёд» так же с `NEXT`; если оба
    слота заняты `PREV`/`NEXT` и есть `seek` — ±10 с идут следом (в меню). `ctl`: назад/вперёд — `skip ∓10 000`,
    `SEEK_IN_CURRENT_MEDIA_ITEM` — `seek positionMs`, прочее — `null` («дальше»/«назад» идут своими
    командами сессии, Task 9).
  - `TvVolume`: отчёт с `max > 0` — зеркало; иначе условная шкала `max` 20, `level` 10. `keysToReach`:
    направление по знаку, число шагов `min(|target − level|, 5)`; на настоящей шкале `level` становится
    достигнутым, на условной остаётся 10.
- [ ] **Step 4: Тесты проходят.**
- [ ] **Step 5: Commit.** `git commit -m "Map what the TV plays onto a Media3 player and its volume"`.

---

### Task 7: Пульт на телефоне — ключ клиента, Remote-клиент, поиск ТВ, начало настройки

**Files:**
- Create: `remote/{ClientIdentity,RemoteClient}.kt`, `tv/{TvStore,Discovery,WifiWatch,TvLink}.kt`, `CompanionApp.kt`,
  `ui/{Theme,SetupScreen}.kt`, `res/font/manrope.ttf`, `companion/FONT-LICENSE-OFL-Manrope.txt`
- Modify: `ui/MainActivity.kt`, `AndroidManifest.xml` (`android:name=".CompanionApp"`), строки
- Test: `companion/app/src/test/java/com/gathin/tvcompanion/tv/DiscoveryTest.kt`

**Interfaces:**
- Consumes: `Framing`, `PoloPairing`, `RemoteSession`, `TextEdit` (Tasks 2–3), `Reconnect` (Task 4), `TvVolume` (Task 6).
- Produces: `object ClientIdentity { const val ALIAS = "remote"; fun publicKey(): RSAPublicKey; fun sslContext(): SSLContext; fun forget() }`.
- Produces: `class RemoteClient(private val scope: CoroutineScope, private val sockets: () -> SocketFactory)` с
  `sealed interface State { data object Off; data object Connecting; data class Ready(val isOn: Boolean); data object Unpaired }`,
  `val state: StateFlow<State>`, `val currentApp: StateFlow<String?>`, `val volume: TvVolume`,
  `fun connect(host: String)`, `fun disconnect()`,
  `fun key(code: RemoteKeyCode, direction: RemoteDirection = RemoteDirection.SHORT): Boolean`,
  `fun type(edits: List<TextEdit>): Boolean`, `fun link(uri: String): Boolean` (все три — `false`, если не `Ready`),
  `suspend fun startPairing(host: String, clientName: String): RemotePairing`;
  `class RemotePairing : Closeable { suspend fun finish(code: String) }` (бросает `PoloPairing.WrongCode` и `PoloPairing.Failed`).
- Produces: `class TvStore(ctx: Context)`: `var host: String?`, `var tvName: String?`, `val phoneId: String`
  (UUID, создаётся один раз), `val phoneName: String` (`Settings.Global.DEVICE_NAME`, иначе `Build.MODEL`;
  идёт в `hello` и в имя клиента Remote), `var remotePaired: Boolean`, `val bridgeToken: String?`, `val bridgeFingerprint: String?`,
  `fun saveBridge(token: String, fingerprint: String)`, `fun forgetBridgeToken()`, `fun forgetBridge()`
  (токен и отпечаток), `val isSetUp: Boolean` (host, remotePaired и токен есть).
- Produces: `data class Found(val name: String, val host: String)`, `data class TvCandidate(val name: String, val host: String)`,
  `object Discovery { const val REMOTE_TYPE = "_androidtvremote2._tcp"; const val BRIDGE_TYPE = "_gathin-tv._tcp"; fun match(remotes: List<Found>, bridges: List<Found>): List<TvCandidate> }`,
  `class TvFinder(ctx: Context) { suspend fun find(timeoutMs: Long = 5_000): List<TvCandidate>; suspend fun bridges(timeoutMs: Long = 3_000): List<Found> }`.
- Produces: `class WifiWatch(ctx: Context) { val network: StateFlow<Network?>; fun start(); fun stop(); fun sockets(): SocketFactory }`
  (фабрика текущей сети Wi-Fi, без неё — `SocketFactory.getDefault()`).
- Produces: `class TvLink(ctx: Context)` с `val store`, `val wifi`, `val finder`, `val remote`, `fun start()`
  (идемпотентный: поднимает то, что стоит, в том числе Remote в `Off` или `Unpaired`), `fun stop()`;
  `CompanionApp.link: TvLink`. Task 8 и 9 дополняют `TvLink`.
- Produces: `enum class SetupStep { FIND, CODE, BRIDGE, BACKGROUND }`,
  `@Composable fun SetupScreen(link: TvLink, start: SetupStep, onDone: () -> Unit)` (`CODE` без `FIND` —
  для уже известного `store.host`; Task 10 открывает так повторное сопряжение).

- [ ] **Step 1: Падающий тест**

```kotlin
class DiscoveryTest {
    @Test fun pairsServicesByAddress() = assertEquals(
        listOf(TvCandidate("ТВ-приставка Mi TV Stick", "192.168.1.155")),
        Discovery.match(
            remotes = listOf(Found("ТВ-приставка Mi TV Stick", "192.168.1.155"), Found("Living room", "192.168.1.20")),
            bridges = listOf(Found("ТВ-приставка Mi TV Stick", "192.168.1.155"))))
    @Test fun bridgeWithoutRemoteServiceIsSkipped() =
        assertEquals(emptyList<TvCandidate>(), Discovery.match(emptyList(), listOf(Found("x", "192.168.1.155"))))
}
```

- [ ] **Step 2: Убедиться, что падает; реализовать `Discovery.match`** (по адресу, имя от Remote service,
  по алфавиту); тест проходит.
- [ ] **Step 3: `ClientIdentity`.** Если в AndroidKeyStore нет `remote` — RSA 2048, `PURPOSE_SIGN`,
  дайджесты `NONE`, `SHA256`, `SHA384`, `SHA512`, дополнения `PKCS1` и `PSS` (TLS 1.3 подписывает RSA-PSS),
  субъект `CN=tvcompanion`, серийный 1, срок 30 лет. `sslContext()`: `SSLContext("TLS")` со своим
  `X509ExtendedKeyManager` по образцу `CompanionServer.keyManager()` из бриджа, только клиентским
  (`chooseClientAlias` → `ALIAS`), и `TrustManager`, принимающим любой сертификат сервера (как
  androidtvremote2: сертификат ТВ связан с телефоном хэшем сопряжения).
- [ ] **Step 4: `RemoteClient`.** Сокет — `sockets().createSocket()`, `connect` с тайм-аутом 5 с, сверху
  `sslContext().socketFactory.createSocket(plain, host, port, true)`, `startHandshake()` с тайм-аутом 10 с.
  6466: `soTimeout` 16 с; поток чтения `Framing.read` → `RemoteMessage.parseFrom` → `RemoteSession.onMessage`;
  запись — одна однопоточная очередь, кадр за кадром с `flush`. `Ready` — после `remote_start`
  (`isOn` из него и последующих). `SSLException` до `remote_start` — `Unpaired`, переподключение
  прекращается, строка `remote unpaired`. Иные ошибки — `Connecting` и повтор через
  `Reconnect.delayMs(attempt)`. `type` раскладывает правки: `Type` → `session.text`, `Delete(n)` →
  `n` нажатий `KEYCODE_DEL`. `startPairing`: TLS к 6467, `PoloPairing.start(clientName)`; ключ сервера —
  `session.peerCertificates[0].publicKey`. Строки лога: `remote ready on=<isOn>`, `remote unpaired`,
  `remote retry in <ms>`.
- [ ] **Step 5: `TvStore`, `WifiWatch`, `TvFinder`, `TvLink`, `CompanionApp`.** `WifiWatch` —
  `registerNetworkCallback` с `TRANSPORT_WIFI`, хранит последнюю доступную сеть. `TvFinder` —
  `NsdManager.discoverServices` по обоим типам, разрешение адресов по одному (`resolveService`,
  с `@Suppress("DEPRECATION")`), только IPv4. `TvLink.start()` — `wifi.start()`,
  `remote.connect(store.host)`; `stop()` — обратное.
- [ ] **Step 6: Тема и настройка, шаги 1–2.** `Theme.kt` — `darkColorScheme` с цветами и шрифтом из
  Global Constraints. `SetupScreen`: шаг «Выберите ТВ» — список `TvFinder.find()` и «Искать снова»;
  шаг «Код с экрана ТВ» — поле на 6 символов (только hex, заглавными), «Сопрячь»; `WrongCode` —
  «Код не подошёл», поле остаётся; `Failed` — «ТВ отменил сопряжение» и назад к списку. Имя клиента —
  `"ТВ-пульт (${store.phoneName})"`. Успех: `store.host`, `tvName`, `remotePaired = true`, `link.start()`,
  переход к шагу «Подтверждение на ТВ» (в этой задаче — только надпись «Жду ответа ТВ…»).
  `MainActivity`: пока `!store.isSetUp` — `SetupScreen(start = FIND)`.
- [ ] **Step 7: Тесты и сборка.** `./gradlew :app:testDebugUnitTest :app:assembleDebug -q --console=plain`; поставить на телефон.
- [ ] **Step 8: Сопряжение на телефоне.** Предупредить пользователя: на ТВ появится код. Попросить
  разблокировать телефон. ARTEMIS Flash: «Open the app 'ТВ-пульт'. On the screen 'Выберите ТВ' tap
  'ТВ-приставка Mi TV Stick'. Stop when the screen asks for 'Код с экрана ТВ'.» Снять экран ТВ,
  прочитать шестизначный код. ARTEMIS Flash: «In 'ТВ-пульт', type <код> into the code field and tap
  'Сопрячь'. Report the text on the screen afterwards.» Ожидание: экран «Жду ответа ТВ…», в логе
  телефона `remote ready on=true`.
- [ ] **Step 9: Commit.** `git commit -m "Pair the phone with the TV's Remote service"`.

---

### Task 8: Бридж на телефоне — клиент и подтверждение через трамплин

**Files:**
- Create: `bridge/BridgeClient.kt`
- Modify: `tv/TvLink.kt`, `ui/SetupScreen.kt`, строки

**Interfaces:**
- Consumes: `BridgeSession`, `BridgeWire`, `PinnedTrustManager`, `Reconnect` (Tasks 4–5); `TvStore`, `TvFinder`, `RemoteClient.link` (Task 7).
- Produces: `class BridgeClient(private val store: TvStore, private val openLink: (String) -> Boolean, private val sockets: () -> SocketFactory, private val finder: TvFinder, private val scope: CoroutineScope, private val clock: () -> Long = SystemClock::elapsedRealtime)` с
  `enum class Link { OFF, CONNECTING, PAIRING, HOME, CERT_CHANGED }`, `val link: StateFlow<Link>`,
  `val now: StateFlow<NowInfo>`, `val shelf: StateFlow<List<ShelfItem>>`, `val apps: StateFlow<List<AppItem>>`,
  `@Volatile var lastHomeAt: Long` (время последней строки от бриджа; `start()` ставит текущее время,
  чтобы служба не сочла себя «не дома» сразу), `fun start()`, `fun stop()`,
  `fun control(c: Ctl)`, `fun requestApps()`, `suspend fun art(id: String): ByteArray?`,
  `fun repair()` (`store.forgetBridge()` и новое подключение).
- Produces: `TvLink.bridge: BridgeClient`; `TvLink.start()` запускает и его.

- [ ] **Step 1: `BridgeClient`.** Цикл в `scope` на `Dispatchers.IO`, пока не `stop()`:
  - подключение к `store.host`:47321 через `sockets()` (тайм-аут 5 с), TLS с
    `PinnedTrustManager(store.bridgeFingerprint)`, рукопожатие 10 с, потом `soTimeout` 75 с (пинг раз
    в 60 с, значит тишина дольше — соединение мёртвое);
  - `mismatch` — `CERT_CHANGED`, строка `bridge certificate changed`, цикл встаёт до `repair()`;
  - не удалось соединиться — `finder.bridges()`, и если там есть адрес, отличный от `store.host`, и он
    отвечает с тем же отпечатком — записать его в `store.host` (адрес Remote service тот же) и
    продолжить на нём;
  - соединение: `BridgeSession(Credentials(store.phoneId, store.phoneName, store.bridgeToken), host, clock)`,
    `start()`, поток чтения `BridgeWire.readLine` → `onLine`, раз в секунду `tick()`, запись через
    `Channel<String>` по строке с `flush`. Хост сессии: `paired` → `store.saveBridge(token, trustManager.seen!!)`,
    строка `bridge paired`; `forgetToken` → `store.forgetBridgeToken()`; `welcomed` → `HOME`, строка
    `bridge home`; `now`/`shelf`/`apps` — во flow; `art` — в кэш; `hangUp(reason)` — закрыть сокет,
    строка `bridge hang up: <reason>`;
  - любая строка от бриджа обновляет `lastHomeAt`; после `HOME` счётчик попыток сбрасывается; пауза
    перед новой попыткой — `Reconnect.delayMs(attempt++)`, строка `bridge retry in <ms>`.
  - Нонс пришёл — `link` = `PAIRING`. `control` — `ctl` в очередь и строка `ctl <action>`.
  - Обложки: LRU на 64 id; `art(id)`: есть — отдать; нет — `get art`, ждать ответа до 5 с
    (`CompletableDeferred` на id), иначе `null`.
- [ ] **Step 2: Шаг настройки «Подтверждение на ТВ».** При входе зовёт `link.start()` (процесс мог
  перезапуститься между шагами; Task 9 заменит это запуском службы). Показывает `link`: `CONNECTING`/`PAIRING` —
  «Жду ответа ТВ…»; `HOME` — переход дальше (в этой задаче — на вкладки, Task 9 вставит шаг «Работа
  в фоне»); `CERT_CHANGED` — «Сертификат ТВ изменился» и «Сопрячь заново» (`bridge.repair()`).
- [ ] **Step 3: Тесты и сборка; поставить.** Тесты проходят, сборка успешна.
- [ ] **Step 4: Подтверждение на телефоне.** Открыть приложение (ARTEMIS Flash: «Open 'ТВ-пульт' and
  report the screen text after 10 seconds»). Ожидание: в логе телефона `bridge paired`, затем
  `bridge home`; на ТВ ничего не мигнуло (трамплин невидимый); `tools/tv.py 'logcat -d -s TvBridge' | tail -20`
  без ошибок. Повторный запуск приложения — `bridge home` без `bridge paired` (токен принят).
- [ ] **Step 5: Повтор сопряжения бриджа.** `tools/tv.py "am broadcast -n com.gathin.tvbridge/.ConfigReceiver -a com.gathin.tvbridge.CONFIGURE --es forget <phoneId>"`
  (`phoneId` — `$A -s "$S" shell run-as com.gathin.tvcompanion cat shared_prefs/tv.xml`). Ожидание
  в логе телефона: `bridge hang up: unauthorized`, затем снова `bridge paired` и `bridge home` без
  участия пользователя.
- [ ] **Step 6: Commit.** `git commit -m "Pair the phone with the bridge through the TV's own trampoline"`.

---

### Task 9: Служба, карточка в Now Bar и жизненный цикл «дома»

**Files:**
- Create: `player/TvPlayer.kt`, `service/{TvLinkService,Notifications,StartReceiver,HomeProbe}.kt`
- Modify: `tv/{TvLink,WifiWatch}.kt`, `ui/{SetupScreen,MainActivity}.kt`, `AndroidManifest.xml`, строки

**Interfaces:**
- Consumes: `NowMirror`, `PlayerMapping`, `TvVolume` (Task 6); `BridgeClient` (Task 8); `RemoteClient` (Task 7); `PinnedTrustManager`, `Reconnect` (Task 4).
- Produces: `TvLink.mirror: StateFlow<Mirror>` (из `bridge.now`, `bridge.shelf` и `openedKey`;
  `openedKey` обновляется `NowMirror.keepOpenedKey` на каждом `now`), `TvLink.openedKey: MutableStateFlow<String?>`
  (пишет Task 11).
- Produces: `class TvPlayer(private val link: TvLink) : SimpleBasePlayer(Looper.getMainLooper())` с
  `fun show(m: Mirror, art: ByteArray?)` и `fun volumeChanged()` (главный поток).
- Produces: `class TvLinkService : Service` с `companion object { fun start(ctx: Context, reason: String) }`;
  `object HomeProbe { suspend fun isHome(ctx: Context, network: Network?): Boolean }` (`store` и `finder`
  берёт из `CompanionApp.link`);
  `WifiWatch.registerWakeups(ctx: Context)` (статический: подписка `PendingIntent` на появление Wi-Fi).

Тип службы — по итогу Task 1 (`git log --grep 'Now Bar:'`): **A** — только `connectedDevice`;
**B** — в манифесте ещё `mediaPlayback` и разрешение `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, пока
`mirror` не `IDLE`, `startForeground` с обоими типами, при `IDLE` — снова только `connectedDevice`.

- [ ] **Step 1: `TvPlayer`.** Плейлист: при `IDLE` пуст, иначе один `MediaItemData` (uid — `app`+`title`)
  с метаданными (`title`, `subtitle` как исполнитель, `artworkData` из обложки) и
  `durationUs = PlayerMapping.durationUs`. Состояние: `PlayerMapping.playbackState`, `playWhenReady`,
  `commands`, позиция — `PositionSupplier.getExtrapolating(positionMs, speed)` при `PLAYING`, иначе
  постоянная. `DeviceInfo(PLAYBACK_TYPE_REMOTE)` с `minVolume` 0, `maxVolume` = `remote.volume.max`;
  громкость и mute — из `remote.volume`. `handleSetPlayWhenReady` → `bridge.control(Ctl(if (play) "play" else "pause"))`;
  `handleSeek` → `PlayerMapping.ctl`; оба возвращают future, который завершается со следующим `now`
  или через 1 с (пока он не завершён, Media3 показывает ожидаемое состояние). Громкость:
  `handleIncreaseDeviceVolume`/`Decrease` → `VOLUME_UP`/`VOLUME_DOWN`, `handleSetDeviceMuted` →
  `VOLUME_MUTE`, если состояние отличается, `handleSetDeviceVolume(v)` → `remote.volume.keysToReach(v)`.
- [ ] **Step 2: `TvLinkService`.** `onStartCommand`: сразу `startForeground` с тихим уведомлением
  («Ищу ТВ…», после `HOME` — «ТВ на связи» с именем ТВ), строка `service start <reason>`; `link.start()`;
  `MediaSession.Builder(this, player).setId("tv")` с колбэком, который принимает команды сессии
  `tv.next`/`tv.prev` (→ `Ctl("next")`/`Ctl("prev")`), и `setMediaButtonPreferences` из
  `PlayerMapping.buttons` (`SKIP_BACK_10` — `CommandButton.ICON_SKIP_BACK_10` с `COMMAND_SEEK_BACK`,
  `SKIP_FORWARD_10` — `ICON_SKIP_FORWARD_10` с `COMMAND_SEEK_FORWARD`, `PREV`/`NEXT` — `ICON_PREVIOUS`/`ICON_NEXT`
  с командами сессии; первые два — в слоты `SLOT_BACK` и `SLOT_FORWARD`, остальные — `SLOT_OVERFLOW`).
  Подписки: `mirror` → `player.show` (обложка через `bridge.art`) и вид уведомления (`IDLE` — тихое,
  иначе MediaStyle), строка `card <playback> <title>` при смене вида или названия; громкость Remote →
  `player.volumeChanged()`; `wifi.network` стал `null` → `stopSelf`, строка `service stop wifi lost`;
  раз в 10 с `Reconnect.isAway(bridge.lastHomeAt, now)` → `stopSelf`, строка `service stop away`.
  `onDestroy` — `link.stop()`, `session.release()`, `player.release()`.
- [ ] **Step 3: `Notifications`.** Каналы `link` (`IMPORTANCE_MIN`, без звука) и `playing`
  (`IMPORTANCE_LOW`). Одно уведомление id 1. Тихое: малая иконка, «ТВ на связи»/«Ищу ТВ…», имя ТВ,
  `setOngoing(true)`, `setSilent(true)`, по нажатию — `MainActivity`. Медиа:
  `MediaStyleNotificationHelper.MediaStyle(session)`, заголовок и текст из `Mirror`, большая иконка —
  обложка, тот же `contentIntent`.
- [ ] **Step 4: Старт без открытия приложения.** `StartReceiver` (exported, `BOOT_COMPLETED` и
  `MY_PACKAGE_REPLACED`) — `WifiWatch.registerWakeups` и проверка; `WifiUpReceiver` (не exported) —
  цель `PendingIntent` из `registerWakeups`: `registerNetworkCallback(NetworkRequest с TRANSPORT_WIFI, PendingIntent)`,
  явный интент, `FLAG_MUTABLE | FLAG_UPDATE_CURRENT`. Оба через `goAsync()`: если `store.isSetUp` и
  `HomeProbe.isHome` (TLS к `store.host`:47321 с закреплённым отпечатком, 5 с; при неудаче —
  `finder.bridges(3_000)` и тот же отпечаток по найденному адресу; сокет привязан к сети из
  `ConnectivityManager.EXTRA_NETWORK`, если она есть) — `TvLinkService.start(ctx, "boot"|"wifi")`;
  уложиться в 9 с. `MainActivity.onCreate` тоже вызывает `registerWakeups`, а `onStart` при
  `isSetUp` — `TvLinkService.start(this, "app")`. Манифест: службы и приёмники, разрешения
  `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `CHANGE_WIFI_MULTICAST_STATE`.
- [ ] **Step 5: Шаг настройки «Работа в фоне».** Между подтверждением и вкладками: запрос
  `POST_NOTIFICATIONS`; если `!PowerManager.isIgnoringBatteryOptimizations` — «Разрешить» открывает
  `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` для пакета; текст `setup_background_text`; «Готово».
  Отныне `TvLink.start()/stop()` зовёт только служба; настройка после сопряжения с Remote запускает
  службу вместо `link.start()`.
- [ ] **Step 6: Тесты и сборка; поставить; настройка.** Пройти шаг «Работа в фоне» через ARTEMIS Flash
  («Open 'ТВ-пульт'; on 'Работа в фоне' tap 'Разрешить', allow notifications and the battery dialog,
  then tap 'Готово'»). Ожидание: `$A -s "$S" shell dumpsys deviceidle whitelist` содержит
  `com.gathin.tvcompanion`; `dumpsys package com.gathin.tvcompanion | grep POST_NOTIFICATIONS` —
  `granted=true`. ARTEMIS Pro проверяет путь к списку Samsung из `setup_background_text` в настройках
  телефона (только смотреть, ничего не менять) и сообщает настоящий; если он другой — поправить обе строки.
  Сам список пользователь заполняет руками.
- [ ] **Step 7: Критерий 1, карточка.** Предупредить пользователя. Погасить и зажечь экран телефона,
  не разблокируя. Запустить видео на стике:
  `tools/tv.py "am start -a android.intent.action.VIEW -d 'https://www.youtube.com/watch?v=aqz-KE-bpKQ' org.smarttube.beta"`.
  Ожидание: время строки `card PLAYING ...` в `logcat -v epoch` телефона не позже чем через 3 с после
  `now playing org.smarttube.beta` в `tools/tv.py 'logcat -d -v epoch -s TvBridge'` (часы обоих
  синхронизированы по сети); снимок `mobile_get_device_state(view_type="screenshot")` — карточка Now Bar
  с названием, обложкой и прогрессом.
- [ ] **Step 8: Критерий 1, пауза.** Не разблокируя, нажать паузу на карточке Now Bar способом для
  экрана блокировки (см. «Как запускать»; как в Task 1, шаг 6): границы кнопки паузы из
  `mobile_get_device_state(view_type="hierarchy")` → `$A -s "$S" shell input tap X Y`, не `mobile_run_task`.
  Ожидание: от `ctl pause` в логе телефона до `now paused` в логе бриджа не больше 1 с;
  `tools/tv.py 'dumpsys media_session | grep -m3 state='` — пауза.
- [ ] **Step 9: Качелька громкости.** Пока карточка видна на заблокированном экране:
  `$A -s "$S" shell input keyevent KEYCODE_VOLUME_UP`. Ожидание: в логе телефона нажатие `VOLUME_UP`
  ушло в Remote service. Если нет — записать для README, что качелька на One UI 9 до ТВ не доходит
  (громкость — в приложении и на ползунке карточки), и сказать пользователю.
- [ ] **Step 10: Критерий 4, бридж молчит.** `--ez companion false` на стике (см. Task 8, шаг 5).
  Ожидание: уведомление пропадает не позже чем через 2 мин 30 с (`dumpsys notification --noredact | grep -c com.gathin.tvcompanion`
  раз в 15 с), в логе `service stop away`. `--ez companion true`; открыть приложение — служба снова есть.
- [ ] **Step 11: Критерий 4, Wi-Fi.** Попросить пользователя: заблокировать телефон, выключить Wi-Fi на
  минуту (уведомление должно пропасть сразу), включить Wi-Fi и не открывать приложение (через
  полминуты «ТВ на связи» должно вернуться), затем снова включить беспроводную отладку. Проверить
  по `logcat -d -v epoch -s TvCompanion`: `service stop wifi lost`, потом `service start wifi`.
- [ ] **Step 12: Остановить видео** (`companion.py key HOME`). **Commit.**
  `git commit -m "Show what the TV plays in the Now Bar from a connected-device service"`.

---

### Task 10: Экран «Пульт»

**Files:**
- Create: `ui/{RemoteScreen,NowCard,Touchpad}.kt`
- Modify: `ui/MainActivity.kt` (нижняя навигация, пока одна вкладка «Пульт»), `remote/TextSync.kt` (`TV_MODE`), строки
- Test: `companion/app/src/test/java/com/gathin/tvcompanion/ui/TouchpadTest.kt`

**Interfaces:**
- Consumes: `TvLink` (`remote`, `bridge`, `mirror`), `TextSync`, `PlayerMapping`/`Mirror`.
- Produces: `data class Swipe(val key: RemoteKeyCode, val count: Int)`,
  `object Touchpad { fun steps(dx: Float, dy: Float, stepPx: Float): Swipe? }`;
  `@Composable fun RemoteScreen(link: TvLink)`, `@Composable fun NowCard(link: TvLink)` (Task 11 их не меняет).

- [ ] **Step 1: Как Gboard на ТВ принимает текст.** Предупредить пользователя. Открыть на ТВ поиск
  SmartTube и встать в поле (клавишами `companion.py key ...` или попросить пользователя), затем
  `companion.py text "аб"`, `companion.py text "абв"`, снимок экрана ТВ. В поле «абв» — `REPLACE`,
  «абабв» — `APPEND`. Сделать `TextSync.TV_MODE` константой `val` с этим значением и комментарием
  о проверке. `companion.py key HOME`.
- [ ] **Step 2: Падающий тест**

```kotlin
class TouchpadTest {
    @Test fun horizontalSwipeGivesRightSteps() = assertEquals(Swipe(RemoteKeyCode.KEYCODE_DPAD_RIGHT, 2), Touchpad.steps(130f, 20f, 48f))
    @Test fun upwardSwipeGivesUpSteps() = assertEquals(Swipe(RemoteKeyCode.KEYCODE_DPAD_UP, 2), Touchpad.steps(10f, -100f, 48f))
    @Test fun leftAndDownToo() {
        assertEquals(Swipe(RemoteKeyCode.KEYCODE_DPAD_LEFT, 1), Touchpad.steps(-50f, 0f, 48f))
        assertEquals(Swipe(RemoteKeyCode.KEYCODE_DPAD_DOWN, 3), Touchpad.steps(0f, 150f, 48f))
    }
    @Test fun shortMovesGiveNothing() = assertNull(Touchpad.steps(30f, 20f, 48f))
}
```

- [ ] **Step 3: Убедиться, что падает; реализовать** (ось с большим модулем, шагов —
  `floor(|d| / stepPx)`, 0 → `null`); тест проходит.
- [ ] **Step 4: Экран.** Сверху `NowCard` (видна, если `mirror` не `IDLE`): обложка 16:9, название,
  подзаголовок, прогресс с позицией, пересчитываемой раз в 500 мс, пауза/играть (`Ctl("toggle")`),
  −10/+10 с (`Ctl("skip", ∓10_000)`), если `seek` в `can`. Тачпад на всю оставшуюся ширину: протяжка
  копит смещение, `Touchpad.steps(dx, dy, 48.dp)` → `count` нажатий и вычитание пройденного; тап —
  `DPAD_CENTER`; удержание 500 мс — `DPAD_CENTER` `START_LONG`, отпускание — `END_LONG`. Ряд кнопок:
  Назад (`BACK`), Домой (`HOME`), Тише, Громче, Без звука (`VOLUME_DOWN`/`UP`/`MUTE`), Питание
  (`POWER`). Кнопка «Клавиатура» открывает поле с фокусом; каждое изменение через 100 мс →
  `remote.type(TextSync.edits(old, new, TextSync.TV_MODE))`; действие «Готово» на клавиатуре —
  `ENTER` и закрыть поле. Отклик: кнопки — `HapticFeedbackConstants.VIRTUAL_KEY`, шаг тачпада —
  `CLOCK_TICK`, долгий OK — `LONG_PRESS`. Состояния Remote: `Ready(isOn = false)` — кнопка питания
  крупно с надписью «Включить ТВ»; `Unpaired` — плашка «Телефон больше не сопряжён с ТВ» и
  «Сопрячь» (`SetupScreen(start = CODE)`; токен бриджа остаётся, после кода — снова вкладки); `Off`/`Connecting` — «Пульт не подключён»,
  кнопки неактивны. Строка лога на каждое нажатие: `key <KEYCODE> <direction> +<мс от касания до записи>ms`.
- [ ] **Step 5: Тесты и сборка; поставить.**
- [ ] **Step 6: Критерий 2.** Предупредить пользователя, попросить разблокировать телефон.
  ARTEMIS Flash по очереди: Домой → `tools/tv.py 'dumpsys activity activities | grep mResumedActivity'`
  показывает `com.gathin.tvhome`; два свайпа вправо по тачпаду → снимки экрана ТВ до и после: фокус
  сдвинулся на два элемента; Назад и Домой работают так же. В логе у каждого `key` задержка до записи
  меньше 20 мс. Текст: открыть поиск SmartTube на ТВ, в приложении «Клавиатура», набрать «котики» →
  на снимке ТВ в поле «котики». Попросить пользователя самому потрогать тачпад и сказать, нет ли
  заметной задержки. `key HOME`.
- [ ] **Step 7: Commit.** `git commit -m "Add the phone's remote screen: touchpad, buttons, keyboard"`.

---

### Task 11: «Приложения» и «Продолжить»

**Files:**
- Create: `ui/{AppsScreen,ShelfScreen,ArtImage}.kt`
- Modify: `ui/MainActivity.kt` (вкладки «Приложения» и «Продолжить»), `tv/TvLink.kt`, строки

**Interfaces:**
- Consumes: `bridge.apps`, `bridge.shelf`, `bridge.requestApps()`, `bridge.art(id)`, `remote.link`, `Links`.
- Produces: `TvLink.openApp(pkg: String): Boolean` (`remote.link(Links.openApp(pkg))`) и
  `TvLink.openShelfItem(item: ShelfItem): Boolean` (`openedKey.value = item.key`, затем
  `remote.link(Links.openKey(item.key))`); `@Composable fun ArtImage(id: String?, link: TvLink, modifier: Modifier)`
  (JPEG из `bridge.art` → `BitmapFactory`, пока грузится — фон `#141416`).

- [ ] **Step 1: Экраны.** «Приложения»: при открытии `requestApps()`; `LazyVerticalGrid` с
  `GridCells.Adaptive(160.dp)`, баннер 16:9 и подпись; тап → `openApp`. «Продолжить»: `bridge.shelf`
  в порядке бриджа; карточка — обложка, название, подзаголовок, полоска прогресса `pos/dur` (если
  `dur > 0`); тап → `openShelfItem`. `false` от Remote — снекбар «Пульт не подключён».
- [ ] **Step 2: Тесты и сборка; поставить.**
- [ ] **Step 3: Критерий 3.** Предупредить пользователя. ARTEMIS Flash: «Приложения» → Jellyfin →
  `mResumedActivity` на стике — `org.jellyfin.androidtv`; `key HOME`. «Продолжить» → первая карточка
  SmartTube (записать её название и `pos` из `companion.py get shelf`) → через 10 с
  `tools/tv.py 'dumpsys media_session'`: SmartTube играет с позиции около `pos` (±15 с). На телефоне
  `dumpsys media_session` показывает у сессии `tv` название этой карточки (SmartTube по ссылке
  названия не шлёт — сработал запасной путь), а карточка Now Bar — его же (погасить и зажечь экран,
  снимок `mobile_get_device_state`, см. «Как запускать»). `key HOME`.
- [ ] **Step 4: Commit.** `git commit -m "Open the TV's apps and continue-watching items from the phone"`.

---

### Task 12: Ошибки, README, release и нагрузка на стик

**Files:**
- Create: `companion/app/src/debug/java/com/gathin/tvcompanion/DebugReceiver.kt`
- Modify: `companion/app/src/debug/AndroidManifest.xml`, `README.md`

**Interfaces:**
- Consumes: `ClientIdentity.forget()`, `TvStore`, `TvLinkService`.
- Produces (только debug): приёмник `.DebugReceiver`, `exported="true"`,
  `android:permission="android.permission.DUMP"` (её держит shell, обычные приложения — нет), действие
  `com.gathin.tvcompanion.DEBUG`: `--es forget remote` — `ClientIdentity.forget()`;
  `--es pin bogus` — отпечаток бриджа становится 64 нулями; после обоих — перезапуск службы.

- [ ] **Step 1: `DebugReceiver`.** По описанию выше; сборка, установка.
- [ ] **Step 2: Таблица «Ошибки» на устройствах.** Предупредить пользователя перед каждым пунктом.
  - ТВ в режиме ожидания: `tools/tv.py 'input keyevent KEYCODE_SLEEP'` → на «Пульте» «Включить ТВ»;
    ARTEMIS нажимает её → `tools/tv.py 'dumpsys power | grep -m1 mWakefulness'` — `Awake`.
  - Стик перезагрузился (спросить разрешения): `tools/tv.py reboot` → в логе телефона `bridge retry in`
    1000, 2000, 5000, 10000, 30000…, затем `bridge home` и `remote ready` без действий пользователя.
  - Плеер закрыл сессию: видео играет, `tools/tv.py 'am force-stop org.smarttube.beta'` → карточка
    уходит, уведомление снова тихое не позже чем через 3 с.
  - Бридж отозвал телефон: проверено в Task 8, шаг 5.
  - Remote service забыл телефон: `$A -s "$S" shell am broadcast -n com.gathin.tvcompanion/.DebugReceiver -a com.gathin.tvcompanion.DEBUG --es forget remote`
    → `remote unpaired`, на «Пульте» плашка; пройти ввод кода как в Task 7, шаг 8 → `remote ready`,
    а бридж — `bridge home` без `bridge paired` (токен остался).
  - Сертификат бриджа сменился: `... --es pin bogus` → `bridge certificate changed`, в приложении
    «Сертификат ТВ изменился»; ARTEMIS нажимает «Сопрячь заново» → `bridge paired`, `bridge home`.
  - Пятый телефон: четыре `companion.py watch --for 60` в фоне, открыть приложение → в логе
    `bridge hang up: busy` и паузы; после выхода наблюдателей — `bridge home`.
- [ ] **Step 3: Критерий 5.** На домашнем экране стика: `TV_HOST=192.168.1.155 launcher/measure.sh` и
  `tools/tv.py 'dumpsys meminfo com.gathin.tvbridge | grep -E "TOTAL( PSS)?:"'` дважды — со
  службой телефона, остановленной `am stopservice`, и с подключённым телефоном после того, как
  открыты «Приложения» и «Продолжить». Ожидание: тёплый возврат 0.17–0.35 с в обоих случаях, PSS
  бриджа растёт не больше чем на 3 МБ. Иначе — остановиться и доложить с цифрами.
- [ ] **Step 4: README.** Подраздел «Phone companion (Samsung)» под «Phone companion (TV side)», по-английски,
  в тоне README: сборка (`cd companion && ./gradlew :app:assembleRelease`, переменные `TVHOME_*`, иначе
  debug-ключ), установка по adb, настройка (код один раз, бридж подтверждается сам), список Samsung
  «Never sleeping apps», что показывает Now Bar, итог Task 9 шаг 9 про качельку, что с телефоном
  можно и нельзя (iPhone нет, только дома). Авторство: `polo.proto` и `remotemessage.proto` из
  androidtvremote2 v0.3.2 (Apache 2.0; исходно Google google-tv-pairing-protocol и
  louis49/androidtv-remote), Manrope — OFL. Строка `companion/` в таблицу «What's in the repo».
- [ ] **Step 5: Release.** `./gradlew :app:testDebugUnitTest :app:assembleRelease -q --console=plain`.
  Если задан `TVHOME_KEYSTORE`, release подписан другим ключом, чем стоящая debug-сборка: спросить
  пользователя, прежде чем `$A -s "$S" uninstall com.gathin.tvcompanion` (сопряжение придётся
  повторить — один код). Поставить release, пройти настройку, проверить карточку (Task 9, шаги 7–8).
- [ ] **Step 6: Commit.** `git commit -m "Document the Samsung companion and walk its error cases"`.
