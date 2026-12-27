# План: проба рядов, новый вид, приложения

> **Для исполнителя:** ОБЯЗАТЕЛЬНЫЙ НАВЫК: superpowers:subagent-driven-development или superpowers:executing-plans,
> задача за задачей. Шаги отмечаются галочками (`- [ ]`).

**Цель:** узнать, какие ряды отдаёт телевизор владельца, и поставить на него лаунчер с заливкой, плитками в тон,
меню приложения и доком, который меняется с пульта.

**Устройство:** экран остаётся одним `RecyclerView`: шапка, строка дока, сетка. Расчёты (цвет, значки, порядок приложений,
прокрутка) вынесены в классы без Android и покрыты тестами; экран только показывает их результат. Меню и список приложений
это `Dialog` на весь экран: они сами держат фокус и закрываются по «Назад».

**Инструменты:** Java 17, AndroidX RecyclerView 1.3.2 и DynamicAnimation 1.0.0 (уже есть), JUnit 4.13.2 только для тестов, Gradle 8.9, AGP 8.5.2.

**Документ:** `docs/superpowers/specs/2026-12-27-home-redesign-design.md`. Здесь шаги 1 и 2 из его части 8.
Шаги 3 (ряды) и 4 (экран настройки) получат отдельный план: он зависит от результата пробы.

## Общие ограничения

- minSdk 26, targetSdk 29, compileSdk 34. Новых библиотек в приложении нет.
- Без размытия, видео, опроса и фоновых служб. В этом плане лаунчер ещё без сети.
- Экран 960×540 dp; размеры и цвета из части 9 документа («Размеры», «Цвет»).
- Контраст текста не ниже 4,5:1, крупного 3:1; белый на заливке не ниже 6,2:1 (допуск округления 0,05).
- Строки: `values/strings.xml` английские, `values-ru/strings.xml` русские, в коде строк нет.
- Приложение опознаётся по имени пакета, как сейчас.
- Штатный лаунчер отключается, но не удаляется.
- В репозиторий не попадают снимки с личной историей, постеры и ключи.

## Что легко упустить

1. Приложение из дока удалили: слот освобождается, «+» появляется, док не сдвигается у остальных. → задача 3
2. Сохранённые настройки повреждены или записаны другой версией: лаунчер берёт начальный набор, а не падает. → задача 3
3. «Домой» нажали при открытом меню, списке или во время передвижения: всё закрывается, порядок не меняется. → задача 5
4. У приложения два ярлыка запуска: показывается одна плитка, второй не ломает порядок. → задача 3
5. Скрыто или убрано в док всё, сетка пуста: «Вниз» из дока никуда не ведёт, фокус не теряется. → задача 4

## Файлы

`launcher/app/src/main/java/com/gathin/tvhome/`

| Файл | Отвечает за |
|---|---|
| `Tone.java` (новый, без Android) | цвет заливки, оттенки плиток и меню, контраст |
| `IconTone.java` (новый, без Android) | цветной значок → одноцветный трафарет |
| `HomeState.java` (новый, без Android) | док, порядок, скрытые, вид плиток; запись в строку и обратно |
| `HomeLayout.java` (новый, без Android) | размеры и правило прокрутки |
| `HomePrefs.java` (новый) | хранение `HomeState` на телевизоре, начальные значения из `config.xml` |
| `AppCatalog.java` (новый) | установленные приложения, их картинки и цвета |
| `TopBar.java` (новый) | часы, кнопки входов, сети и настроек; переносится из `MainActivity` |
| `TileMenu.java`, `AppPicker.java` (новые) | меню плитки; список для «+» и для скрытых |
| `AppAdapter.java`, `DockDecoration.java`, `MainActivity.java` | переписываются под новый вид |
| `GlassView.java`, `res/anim/tile_enter.xml` | удаляются: выделение теперь рисует сама плитка |

---

### Задача 1: Проба

**Файлы:** `tools/probe/` (временный отдельный проект, удаляется после шага 3 документа).

**Даёт:** ответы для плана рядов: видны ли ряды, картинки, порядок, задержка обновления, приходят ли сообщения об изменениях,
запускаются ли записи, считается ли отключённый лаунчер установленным, как выглядят значки в один цвет.

- [x] **Шаг 1.** Тесты трафарета: `launcher/gradlew -p tools/probe testDebugUnitTest`. Ожидается 10 пройденных в `IconToneTest`.
- [x] **Шаг 2.** Сборка: `launcher/gradlew -p tools/probe assembleDebug`. Ожидается `app-debug.apk`.
- [x] **Шаг 3.** Проверить на эмуляторе Android TV 10 с подставными рядами: запрос разрешения, ряды, замер, значки, «Назад».
- [x] **Шаг 4.** Коммит `Add throwaway probe for shared TV rows`.
- [ ] **Шаг 5.** Владелец ставит пробу на телевизор и присылает фотографии экрана рядов (после обеих проверок) и экрана значков.
- [ ] **Шаг 6.** Записать выводы в документ, раздел «Данные»: что подтвердилось, что нет.

### Задача 2: Цвет и значки

**Файлы:** создать `Tone.java`, `IconTone.java` (перенести из `tools/probe`, сменив пакет), тесты `launcher/app/src/test/java/com/gathin/tvhome/ToneTest.java`,
`IconToneTest.java`; изменить `launcher/app/build.gradle` (`testImplementation 'junit:junit:4.13.2'`).

**Даёт:**
```java
static int Tone.vivid(int[] argb)            // самый насыщенный цвет значка; правило из AppAdapter.vividColor
static int Tone.readable(int rgb)            // заливка, на которой читается белый текст
static int Tone.dockTile(int fill), gridTile(int fill), focusedTile(int fill), ink(int fill)
static int Tone.paper(int fill), menuText(int fill)
static int Tone.mix(int from, int to, double share)
static double Tone.contrast(int a, int b)
static int[] IconTone.stencil(int[] argb, int size)
static int[] IconTone.visible(int[] alpha, int size)   // квадрат вокруг рисунка: слева, сверху, сторона
```

- [ ] **Шаг 1.** Тесты. Все цвета с альфой `0xFF`.
```java
@Test public void readableDarkensUntilWhiteTextReads() {
    assertEquals(0xFFBE171F, Tone.readable(0xFFE50914));
    assertEquals(0xFF106785, Tone.readable(0xFF00A8E1));
    assertEquals(0xFF616161, Tone.readable(0xFFFFFFFF));
    assertEquals(0xFF17648A, Tone.readable(0xFF17648A));   // уже читается: не меняется
}
@Test public void readableLiftsAlmostBlack() { assertEquals(0xFF1E2973, Tone.readable(0xFF0B0F2A)); }
@Test public void readableKeepsPureBlack() { assertEquals(0xFF000000, Tone.readable(0xFF000000)); }
@Test public void everyFillIsReadable() {
    for (int c = 0; c < 0x1000000; c += 0x0B0D11)
        assertTrue(Tone.contrast(Tone.readable(0xFF000000 | c), 0xFFFFFFFF) >= 6.15);
}
@Test public void tileShades() {
    assertEquals(0xFF2E7496, Tone.dockTile(0xFF17648A));
    assertEquals(0xFF114A66, Tone.gridTile(0xFF17648A));
    assertEquals(0xFF353E81, Tone.gridTile(0xFF1E2973));   // тёмная заливка: светлее, а не темнее
    assertEquals(0xFFE8F0F3, Tone.focusedTile(0xFF17648A));
    assertEquals(0xFF0E3C53, Tone.ink(0xFF17648A));
}
```
- [ ] **Шаг 2.** `cd launcher && ./gradlew testDebugUnitTest`. Ожидается ошибка сборки: `Tone` не найден.
- [ ] **Шаг 3.** Реализовать. Порядок действий в `readable` тестами не определён, поэтому он задан:
```java
// M, m: наибольший и наименьший канал; S = (M - m) / M.
// tone(k): яркость M*k; насыщенность min(.88, max(S, S + (1 - k) * .62)); у серого насыщенность 0.
// k = 1; пока contrast(tone(k), белый) < 6.2: k -= .01;
// затем пока contrast > 13 и M*k < 250 и k < 4: k += .02. Каналы округлить в конце.
```
- [ ] **Шаг 4.** Та же команда. Ожидается: все тесты пройдены.
- [ ] **Шаг 5.** Коммит `Add fill colours and one-colour icons`.

### Задача 3: Док, порядок, скрытые

**Файлы:** создать `HomeState.java`, `HomeLayout.java`, `HomePrefs.java`, `AppCatalog.java`, тесты `HomeStateTest.java`, `HomeLayoutTest.java`;
изменить `res/values/config.xml`: удалить `columns`, в пояснении написать, что списки задают начальный набор.

**Берёт:** `Tone.vivid`, `Tone.readable`, `IconTone.stencil`.

**Даёт:**
```java
final class HomeState {
    static final int DOCK_MAX = 5;
    boolean tinted = true;                                      // «В тон фона» или «Как у приложений»
    static HomeState initial(List<String> dock, List<String> hidden)
    static HomeState decode(String saved, HomeState fallback)   // не разобралось: fallback
    String encode()
    List<String> dock(List<String> installed)                   // видимые в доке, не больше DOCK_MAX
    List<String> grid(List<String> installedByName)             // остальные, без скрытых
    List<String> hidden(List<String> installedByName)
    boolean dockFull(List<String> installed)
    boolean addToDock(String pkg, List<String> installed)       // false, если места нет; снимает «скрыто»
    void removeFromDock(String pkg)
    void moveInDock(String pkg, int to, List<String> installed)
    void moveInGrid(String pkg, int to, List<String> installedByName)
    void hide(String pkg)
    void show(String pkg)
}
final class HomeLayout {   // dp
    static final int COLUMNS = 5, HEADER = 413, DOCK_ROW = 113, GRID_ROW = 106;
    static int contentTop(int gridRow)                          // -1: строка дока
    static int scrollFor(int gridRow)                           // -1: шапка или док
}
final class HomePrefs { HomePrefs(Context c); HomeState load(); void save(HomeState s); }
final class AppCatalog {
    static final class App { String pkg, label; ComponentName component; Drawable banner, icon; Bitmap stencil; int fill; }
    static List<App> load(Context c)                            // по алфавиту, одна запись на пакет, без самого лаунчера
}
```

- [ ] **Шаг 1.** Тесты. Во всех `installed` = `[a, b, c, d, e, f]`, начальное состояние: док `[b, x, a]`, скрыт `f`.
```java
dockSkipsMissingApps:            dock(installed) == [b, a]; grid(installed) == [c, d, e]
missingAppGivesSlotToNewOne:     add c, d, e → true; dockFull → true; addToDock("f") → false; dock == [b, a, c, d, e]
reinstalledAppNeverMakesSix:     после добавлений dock(installed + "x").size() == 5
hideRemovesFromDockAndGrid:      hide("b") → dock == [a]; "b" нет в grid; hidden(installed) == [b, f]
addToDockUnhides:                addToDock("f") → true; hidden(installed) == []
removedFromDockReturnsToGrid:    removeFromDock("b") → grid == [b, c, d, e]
moveInDock:                      moveInDock("a", 0) → dock == [a, b]; индекс за краем → к ближайшему краю
gridAlphabeticalUntilMoved:      moveInGrid("e", 0) → grid == [e, c, d]; новое "cc" → grid == [e, c, d, cc]
duplicatesIgnored:               initial([b, b], [f, f]) → dock == [b]
roundTrip:                       decode(encode()) даёт те же dock, grid, hidden, tinted
brokenTextGivesFallback:         decode("{oops"), decode(""), decode(null) → fallback
layout:                          scrollFor(-1)==0, scrollFor(0)==224, scrollFor(1)==224, scrollFor(2)==330;
                                 contentTop(-1)==413, contentTop(0)==526, contentTop(2)==738
```
- [ ] **Шаг 2.** Запустить тесты. Ожидается ошибка сборки.
- [ ] **Шаг 3.** Реализовать. `encode` пишет строки вида `v1`, `dock:a,b`, `order:…`, `hidden:…`, `tinted:true`
  (без `org.json`: его нет в обычных тестах). Незнакомые строки пропускать, без `v1` считать повреждённым.
  `AppCatalog`: у `AdaptiveIconDrawable` брать передний слой и рисовать его в 1,5 раза больше трафарета, как `toned()` в пробе; трафарет 96×96, `ALPHA_8`,
  рисунок увеличен до краёв, но не больше чем в 1,6 раза, как там же.
- [ ] **Шаг 4.** Запустить тесты. Ожидается: пройдены.
- [ ] **Шаг 5.** Коммит `Keep dock, order and hidden apps on the TV`.

### Задача 4: Новый экран

**Файлы:** создать `TopBar.java`, `res/layout/item_header.xml`, `res/layout/item_plus.xml`, `res/values-ru/strings.xml`, `res/font/sofia_sans.ttf`,
`res/font/sofia_sans_extra_condensed.ttf`; заменить `launcher/FONT-LICENSE-OFL.txt`; переписать `activity_main.xml`, `item_app.xml`, `AppAdapter.java`, `DockDecoration.java`,
`MainActivity.java`, `styles.xml`, `strings.xml`; удалить `GlassView.java`, `tile_enter.xml`, `font/outfit.ttf`.

**Берёт:** всё из задач 2 и 3.

**Даёт:**
```java
final class AppAdapter extends RecyclerView.Adapter<…> {
    interface Listener {
        void onFocused(int position, AppCatalog.App app);       // app == null на «+»
        void onClick(int position, AppCatalog.App app);
        void onLongClick(int position, AppCatalog.App app, View tile);
        boolean onKey(int position, int keyCode);
    }
    void show(List<AppCatalog.App> dock, List<AppCatalog.App> grid, boolean plus, boolean tinted);
    void setFill(int fill);                                     // перекрашивает видимые плитки без перестройки
    int positionOf(String pkg);                                 // -1, если нет
    static int rowOf(int position, int dockCells);              // -1 для дока
}
final class TopBar { TopBar(MainActivity a, View header, Runnable onSettings); void refresh(); void dismiss(); }
MainActivity: void reload(); void focusApp(String pkg); int fill();
```

Решения: позиция 0 это шапка высотой 413 dp на все столбцы; дальше ячейки дока (последняя занимает остаток строки), затем сетка.
Прокрутка всегда в `HomeLayout.scrollFor(row)`; текущее положение считать как `contentTop(row) - item.getTop()`.
Плитка: 160×90, скругление 16, без увеличения при фокусе, кольцо 3 dp цвета заливки и 3 dp белого снаружи. Название приложения из дока:
66 sp Sofia Sans Extra Condensed 800, слева 48, нижний край 372. Заливка меняется через 150 мс после остановки фокуса, переход 700 мс;
в сетке и на «+» остаётся прежней. «Как у приложений»: баннер на всю плитку, без баннера цветной значок и название.

- [ ] **Шаг 1.** Тест `AppAdapterRowsTest`: `rowOf(1, 3) == -1`, `rowOf(3, 3) == -1`, `rowOf(4, 3) == 0`, `rowOf(8, 3) == 0`, `rowOf(9, 3) == 1`.
- [ ] **Шаг 2.** Запустить. Ожидается ошибка сборки.
- [ ] **Шаг 3.** Собрать экран. Шрифты взять из `google/fonts`, `ofl/sofiasans` и `ofl/sofiasansextracondensed`, вместе с `OFL.txt`.
- [ ] **Шаг 4.** Навигация: «Вверх» из дока на кнопку входов, «Вниз» с кнопок на последнюю плитку дока; «Влево» и «Вправо» на краях строки стоят на месте;
  «Вниз» на неполную строку берёт последнюю плитку; при пустой сетке «Вниз» из дока ничего не делает; «Назад» прокручивает наверх, к первой плитке дока.
  «Домой» (`onNewIntent`) делает то же. После возвращения из приложения фокус на той же плитке по имени пакета, а если её нет, на первой плитке дока.
- [ ] **Шаг 5.** `./gradlew testDebugUnitTest assembleDebug lintDebug`. Ожидается: успешно, новых ошибок lint нет.
- [ ] **Шаг 6.** На эмуляторе Android TV 10 пройти пультом все края и снять экран: док, сетка, пустая сетка, оба вида плиток, русский и английский язык.
  Сравнить с экранами макета «История» и «Приложения» (без рядов).
- [ ] **Шаг 7.** Коммит `Redesign home: matching fill, toned tiles, five columns`.

### Задача 5: Меню приложения

**Файлы:** создать `TileMenu.java`, `res/layout/dialog_tile_menu.xml`; изменить `MainActivity.java`, `AppAdapter.java`, строки.

**Берёт:** `HomeState`, `HomePrefs.save`, `AppAdapter.positionOf`, `MainActivity.reload/focusApp/fill`.

**Даёт:**
```java
final class TileMenu extends Dialog {
    static final class Item { Item(int title, int note, boolean enabled, Runnable action); }   // note 0: без пояснения
    TileMenu(Activity a, View tile, String title, int fill, List<Item> items);
}
```

- [ ] **Шаг 1.** Меню по размерам и цветам документа. Плитка в вырезе остаётся яркой. Меню справа от плитки в 18 dp; если правый край вышел бы за 912, слева.
  По высоте выровнено по плитке и не ближе 20 dp к краям. Неактивный пункт фокус не берёт.
- [ ] **Шаг 2.** Пункты и строки, русские и английские:
  «Добавить в док» / Add to dock (пояснение «Док заполнен» / Dock is full), «Убрать из дока» / Remove from dock, «Передвинуть» / Move,
  «Скрыть» / Hide, «Сведения о приложении» / App info. После «Скрыть» фокус на соседнюю плитку.
- [ ] **Шаг 3.** Передвижение: стрелки меняют место через `notifyItemMoved`, `HomeState` меняется только по OK; «Назад» и «Домой» возвращают прежний порядок.
  В доке только влево и вправо, «+» не место для плитки. Внизу подсказка «Стрелки двигают, OK ставит, «Назад» отменяет» / Arrows move, OK places, Back cancels.
- [ ] **Шаг 4.** `onNewIntent` и `onPause` закрывают меню и отменяют передвижение.
- [ ] **Шаг 5.** На эмуляторе: каждый пункт для плитки дока и сетки; полный док; «Домой» при открытом меню и во время передвижения; перезапуск лаунчера сохраняет изменения.
- [ ] **Шаг 6.** Коммит `Add app menu: dock, move, hide, info`.

### Задача 6: «+» и список скрытых

**Файлы:** создать `AppPicker.java`, `res/layout/dialog_app_picker.xml`; изменить `MainActivity.java`, `TopBar.java`, строки.

**Берёт:** `AppCatalog.App`, `HomeState.dock/grid/hidden/addToDock/show`, `Tone`.

**Даёт:** `AppPicker(Activity a, String title, List<App> choices, List<App> dockPreview, int fill, Consumer<App> onPick)`; `dockPreview == null` убирает нижнюю строку.

- [ ] **Шаг 1.** Экран «Добавить в док» по размерам документа: в списке приложения сетки, внизу док с выбранным приложением в пунктирной рамке.
  После выбора экран закрывается, фокус на новой плитке дока. «+» нет, когда в доке пять приложений; при пустом доке есть только «+».
- [ ] **Шаг 2.** Кнопка настроек открывает список: «Скрытые приложения» / Hidden apps (нет пункта, если скрытых нет), «Цвет плиток» / Tile colour
  (нажатие переключает «в тон фона» / matching и «как у приложений» / original), «Настройки телевизора» / TV settings.
  Первые два пункта в плане рядов уступят место экрану «Главный экран»; без них скрытое было бы нечем вернуть.
- [ ] **Шаг 3.** На эмуляторе: добавить до пяти, убрать все, вернуть скрытое, переключить цвет плиток, перезапустить.
- [ ] **Шаг 4.** Коммит `Add dock picker and hidden apps list`.

### Задача 7: Документы и телевизор

**Файлы:** `README.md`, `CONTRIBUTING.md`, `launcher/app/build.gradle` (версия 3, `3.0`).

- [ ] **Шаг 1.** README: новый вид, настройка с пульта, `config.xml` как начальный набор, шрифт Sofia Sans. CONTRIBUTING: убрать «экран настройки дока» из пожеланий.
  Правило о сети и рядах в этом плане не меняется.
- [ ] **Шаг 2.** `./gradlew clean testDebugUnitTest assembleDebug lintDebug`: успешно.
- [ ] **Шаг 3.** Независимая проверка всей ветки, исправить найденное.
- [ ] **Шаг 4.** Владелец ставит сборку поверх старой. Проверить на телевизоре: пульт на всех краях, значки его приложений, плавность,
  `dumpsys meminfo com.gathin.tvhome` до и после.
- [ ] **Шаг 5.** Снимки экрана без личных данных в README, коммит `Document the new home screen`.
