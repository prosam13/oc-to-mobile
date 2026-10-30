# OC to mobile — план своей on-device сборки opencode

Имя продукта: **OC to mobile**, пакет — `com.spz.octomobile` (сменились в 0.2.0;
прежний `com.ocmobile` остаётся отдельным приложением со своими данными).
Цель: полноценное приложение на телефоне — opencode-сервер работает локально,
UI открывается внутри приложения, агент реально выполняет команды в проектах.
Не клиент к чужому серверу.

---

## 1. Границы

**Делаем сами:** Android-приложение целиком — сервис, оркестрация рантайма,
WebView-хост, авторизация, выбор папок, уведомления, обновления, сборка, брендинг.

**Берём готовым (легально, MIT/Apache, с NOTICES):**
- `opencode` сервер — сборка под Android/bionic (v2, сейчас 2.1.4);
- Termux bootstrap + `proot` + системные библиотеки — для shell-инструмента агента;
- фронтенд opencode — встроен в сервер, отдельно не собираем.

**Не делаем:** свой движок агента, свой нативный UI вместо веб-UI, свой терминал.

---

## 2. Жёсткие ограничения платформы

| Ограничение | Следствие |
|---|---|
| С Android 10 `execve()` файлов в домашней папке приложения запрещён при targetSdk ≥ 29 | **targetSdk 28 навсегда.** Play Store закрыт; каналы — GitHub Releases / F-Droid |
| opencode-сервер собран под glibc | нужна пересборка под bionic (готовая) либо запуск внутри proot с glibc-rootfs (медленнее) |
| bun вызывает `close_range` напрямую | нужен `LD_PRELOAD`-шим, иначе SIGSYS до старта |
| Агенту нужен shell | userland обязателен: bootstrap + proot |
| targetSdk 28 | legacy storage: прямой доступ к `/storage/emulated/0`, SAF не нужен |
| `127.0.0.1` = secure context | service worker в WebView работает, кэш надо чистить при апдейте |

---

## 3. Архитектура

```
┌─────────────────────────────── App (com.<name>) ───────────────────────────────┐
│                                                                                │
│  MainActivity (WebView)                                                        │
│    ├─ loader overlay (прогресс распаковки/старта)                              │
│    ├─ WebViewClient: shouldInterceptRequest (перехват/подмена ассетов)         │
│    ├─ evaluateJavascript: инъекция CSS/JS, сидинг кредов                       │
│    └─ WebBridge (JS↔Java): pickFolder, restart, version, logs                  │
│                                                                                │
│  RuntimeService (foreground)                                                   │
│    ├─ RuntimeInstaller   — распаковка bootstrap/tools по маркерам версий       │
│    ├─ GuestShell         — генерация oc-shell (proot + binds + env)            │
│    ├─ ServerProcess      — запуск сервера, adopt, crash-loop guard             │
│    ├─ PortAllocator      — свободный порт (bind :0), без хардкода              │
│    ├─ SessionStore       — пароль, порт, версия, состояние                     │
│    └─ EventNotifier      — SSE/WS события сервера → уведомления                │
│                                                                                │
│  Updater — проверка версии сервера, staged-обновление                          │
└────────────────────────────────────────────────────────────────────────────────┘
        │ ProcessBuilder (host namespace)              │ proot (только shell)
        ▼                                              ▼
  opencode serve --port <free>                 /data/data/<pkg>/files/usr
   (API + встроенный веб-UI)                    bootstrap + proot + guest HOME
```

### Ключевое отличие от «отдельного статик-сервера»
opencode v2 **сам отдаёт UI** (`packages/cli/src/services/web-ui.ts`): `index.html`,
`_assets/*`, `icons/*`, `sw.js`, brotli, CSP. Поэтому:
- нет отдельного HTTP-сервера статики;
- нет архива фронтенда в APK;
- нет патчера фронтенда при сборке;
- UI и сервер всегда одной версии.

---

## 4. Компоненты

| Компонент | Ответственность |
|---|---|
| `RuntimeInstaller` | распаковка `bootstrap.zip` и `tools/` из assets; маркеры версий; проверка ELF; идемпотентность |
| `GuestShell` | генерация `oc-shell` (proot, binds, `HOME`/`PREFIX`, `PATH`), права, round-trip проверка |
| `ServerProcess` | выбор бинарника, env (`LD_PRELOAD`, `LD_LIBRARY_PATH`, `BUN_PTY_LIB`, `SHELL`, `OPENCODE_SERVER_PASSWORD`), wait-for-ready, adopt, рестарт с backoff |
| `PortAllocator` | свободный порт на loopback; повторная попытка при гонке |
| `SessionStore` | случайный пароль (32 байта base64url), порт, версия; файл 0600 в приватном каталоге |
| `AuthBridge` | Basic auth для API; сидинг кредов в localStorage UI |
| `WebBridge` | мост JS↔Java: выбор папки, перезапуск, версия, экспорт логов |
| `FolderPicker` | свой браузер каталогов на `File.listFiles()`, старт с `/storage/emulated/0`, «вверх / создать / выбрать» |
| `EventNotifier` | подписка на события; уведомления с действиями Approve/Reply |
| `Updater` | проверка версии, скачивание, проверка SHA256, staged, применение при следующем старте |

---

## 5. Раскладка на устройстве

```
filesDir/
├─ usr/                  # распакованный Termux bootstrap
├─ home/                 # HOME гостя: проекты, ~/.config/opencode
├─ runtime/
│  ├─ proot, libtalloc, libandroid-shmem
│  ├─ librust_pty_arm64.so
│  ├─ liboc_compat.so    # наш шим
│  └─ oc-shell
├─ state/
│  ├─ server.json        # порт, пароль (0600)
│  ├─ markers/           # версии bootstrap/tools/server
│  └─ logs/
└─ .staged/              # подготовленное обновление сервера
```

---

## 6. Последовательность запуска

1. `RuntimeService.onCreate` → `startForeground`, статус «Подготовка».
2. `ensureRuntime()`: распаковка bootstrap и tools, проверка ELF, права.
3. `ensureShell()`: генерация `oc-shell` + проверка round-trip.
4. `PortAllocator`: свободный порт на `127.0.0.1`.
5. `SessionStore`: пароль (создать при первом запуске).
6. `applyStaged()`: применить подготовленное обновление сервера.
7. `ServerProcess.start()`: `serve --port <p>` c env, cwd = `home/`.
8. `waitReady()`: `GET /api/info` c Basic auth, таймаут 60 с, 3 попытки.
9. `MainActivity`: WebView → `http://127.0.0.1:<p>/`, сидинг кредов, `POST /api/location`.
10. `EventNotifier`: подписка; `Updater`: фоновая проверка раз в 24 ч.
11. Crash-loop guard: 3 быстрых падения → heal env, backoff.

---

## 7. Этапы

Оценки — календарные при активной работе; доминируют отладка на устройстве и загрузки
(сборка APK на телефоне 5–10 мин на итерацию, загрузки 70–110 МБ), не написание кода.

### Этап 0. Проверка рантайма (0.5 дня)
Без Android-кода, в отдельной папке: скачать серверный `.deb`, проверить SHA256,
распаковать, собрать шим `close_range`, запустить `--version`, затем `serve` на свободном
порту, проверить `/api/info` и открыть UI в браузере.

**DoD:** сервер отвечает на этом телефоне, UI открывается, версия известна.

### Этап 1. Скелет APK (1 день)
Структура проекта, сборка без Gradle (`aapt2` → `javac` → `d8` → `apksigner`),
свой keystore, пустая Activity с WebView и надписью. CI-заготовка.

**DoD:** APK ставится, запускается, подпись валидна.

### Этап 2. Рантайм (2–3 дня)
`RuntimeInstaller`, `GuestShell`, `ServerProcess`, `PortAllocator`, `SessionStore`.
Прогресс на экране, логи в файл, обработка ошибок распаковки.

**DoD:** приложение само поднимает сервер и UI, переживает перезапуск, порт свободный.

#### Shell-окружение: proot и oc-shell

**Проблема (найдена на устройстве).** `GuestShell` запускал proot с корнем
`-r /data/user/0/com.spz.octomobile/files`, привязывая только отдельные каталоги:
`$F/usr`, `$F/home → /home` и `$F/home → /data/data/com.termux/files/home`,
`$F/tmp → /tmp`. Строковый путь вида `/data/user/0/com.spz.octomobile/files/home`
внутри chroot резолвился заново от нового корня — получался пустой каталог,
который proot создавал сам. Плюс `HOME` наследовался хостовый. Итог: один и тот же
путь в shell и в файловых инструментах указывал на разные каталоги
(`$HOME/.config/opencode` — 0 записей против 9 у `/home`), а скрипты через shell
писали «в никуда». Отдельно `/tmp` расходился с `$F/tmp`, потому что цикл
`for d in bin etc lib share tmp var` привязывал `$F/usr/tmp:/tmp` последним
и перекрывал `$F/tmp:/tmp`.

**Решение (в генераторе `GuestShell`):**
- `-b $F:$F` до остальных привязок — строковый префикс перестаёт быть фантомом;
- `export HOME="$GH"` — гостевая домашняя директория вместо хостовой;
- из цикла убран `tmp` — `/tmp` == `$F/tmp` == `PROOT_TMP_DIR` == `TMPDIR`;
- аргументы передаются как есть: `case "$1" in -*) … "$@" ;; *) … -l -c "$*" ;; esac`
  (раньше `oc-shell -l -c "cmd"` падал с `sh: 0: Illegal option -`);
- файл переписывается только при изменении содержимого (идемпотентность,
  ручные правки не затираются на каждом старте, в шапке предупреждение).

**Ограничение платформы (задокументировано, не исправляется).** На Android нет
inotify-бэкенда для watcher: в логе сервера `watcher backend not supported …
platform=android`. Поэтому правки скиллов/`AGENTS.md` не подхватываются в живой
сессии; они читаются при старте сессии, при перезапуске приложения или через
`POST /api/location/reload` (перечитывание асинхронное — новый скилл появляется
в `/api/skill` через несколько секунд).

**Проверено на устройстве:** `HOME=/data/data/com.termux/files/home`, `ls $HOME/.config/opencode`
= 9; inode `/home` == `$F/home`, `/tmp` == `$F/tmp`; `oc-shell -l -c` работает;
4 параллельных `oc-shell` пишут в `/tmp` без конфликтов (у каждого свой
`proot-<pid>-<rand>`); повторный старт — `oc-shell актуален`.

### Этап 3. WebView и авторизация (1 день)
Загрузка UI с сервера, сидинг кредов, перехват ошибок, `POST /api/location`,
очистка service worker при смене версии.

**DoD:** UI открывается авторизованным, проект создаётся, перезагрузка не ломает вход.

### Этап 4. Выбор папки (1–2 дня)
`FolderPickerActivity` + `WebBridge.pickFolder`, перехват пункта меню «Добавить проект»
(вместо плавающей кнопки), запись выбранного пути, `POST /api/location`.

**DoD:** можно выбрать `/storage/emulated/0/...` без вписывания пути вручную.

#### Почему выбран именно такой способ (реверс UI opencode)

Проверено по исходникам фронтенда (`_assets/*.js`, 788 чанков):

* **API создания проекта нет.** У клиента есть только `project.list` (GET `/api/project`) и
  `project.update` (PATCH `/api/project/<id>`). Проект регистрируется как побочный эффект
  первого запроса с `location[directory]=<path>` (например `GET /api/fs/list?...&path=.`),
  отдельного «создать» нет (`POST /api/project` → 404).
* **Диалог ничего не создаёт.** `DirectoryPickerDialog` лишь возвращает путь:
  `onSelect(path); close()`. Переключение проекта делает вызывающий компонент через проп
  `onChooseProject(server)` → `onSelectProject(server, directory)` → `layout.setSelection`.
* **Наружу эти точки не выставлены.** Это пропсы Solid-компонентов, а не глобальные функции;
  URL-параметр выбора проекта (`/?directory=…`) игнорируется; host-объект с
  `openDirectoryPickerDialog` существует только в десктопном Electron-приложении
  (`platform === 'desktop'`), в WebView его нет и подменить нельзя.
* **Внешняя запись `localStorage['opencode.global.dat:layout'].home.selection` бесполезна:**
  стор держит состояние в памяти и на `pagehide`/`visibilitychange` делает `flushAll()`,
  затирая чужую запись.
* **Список проектов в дропдауне клиентский** — в него попадают только проекты, открытые самим
  приложением; зарегистрированные прямыми запросами там не появляются даже после перезагрузки.

Поэтому единственный путь, который реально обновляет все сторы UI, — прогнать штатный диалог
(он сам регистрирует проект и вызывает `onSelect`). Мы делаем это программно и **невидимо**
для пользователя: на время прогона в страницу вставляется CSS с
`[data-component="dialog-v2"], [data-slot="dialog-overlay"], [role="dialog"] {opacity:0; pointer-events:none}`,
а в `finally` стиль удаляется. Настоящее «правильное» решение потребовало бы host-API в самом
opencode (upstream) — вне этого репозитория.

### Этап 5. Уведомления (1–2 дня)
Подписка на события сервера, уведомления о завершении ответа и запросах разрешений,
действия Approve/Reply без открытия приложения.

**DoD:** запрос разрешения закрывается из шторки.

**Сделано.**

- *Запросы разрешения* — `RuntimeService.startEventStream()` ловит `permission.asked`
  по SSE и строит уведомление с тремя действиями (Разрешить / Всегда / Запретить);
  `PermissionReceiver` отвечает серверу через `HttpProbe.replyUrl()` без запуска UI.
- *Завершение ответа* — веб-UI opencode уведомляет через стандартный **Web Notification
  API** (`platform.notify` в чанке хоста). В Android WebView этого API нет, поэтому UI
  молча выходил на `'Notification' in window`. Реализован шим `app/assets/notifyshim.js`:
  конструктор `Notification`, `permission`, `requestPermission`, `close`,
  `onclick`/`onclose`, мост `OCMobile.notifyMessage/cancelMessage` → `Notify.message()`
  (канал `messages`, IMPORTANCE_HIGH, `BigTextStyle`, `AUTO_CANCEL`).
- *Тап по уведомлению* — `contentIntent` открывает `MainActivity` с
  `EXTRA_NOTIFY_CLICK`; после загрузки UI вызывается `window.__ocmNotifyClick(id)`,
  и UI сам переводит на нужную сессию своим обработчиком. Смахивание в шторке
  (`deleteIntent` → `ACTION_CLOSED` → `__ocmNotifyDismiss`) синхронизирует состояние.
- *Не беспокоить, когда приложение на экране.* Веб-UI решает по
  `document.visibilityState && document.hasFocus()`, причём `coordinator.system()`
  запускает показ **только при** `!document.hasFocus()`. В WebView это значение
  недостоверно: наблюдалось и `true` при свёрнутом приложении (тогда уведомления не
  приходили вообще), и `false` при открытом. Поэтому шим подменяет
  `document.hasFocus()` на `OCMobile.isForeground() && visibilityState === 'visible'`
  — «окно в фокусе» в WebView определяет хост, а не браузер.
  Дополнительно шим подавляет показ, если приложение видимо и страница видима (`fg && vis`).
  Критерий сознательно узкий: приложение открыто, но пользователь на другой странице
  (главная, другая сессия) — уведомление нужно, это и есть «сессия не в фокусе».
- *Снятие прочитанного.* `Notify.cancelMessages()` вызывается из `MainActivity.onResume()`:
  при возврате в приложение все висящие уведомления канала `messages` снимаются
  (перебор `getActiveNotifications()`), поэтому уведомление «Ответ готов» не остаётся
  в шторке после того, как пользователь открыл приложение.

**Проверено на устройстве:** `session.execution.succeeded` при приложении в фоне
(`fg=false, vis=hidden, hasFocus=false`) → `notify: show` + уведомление «Ответ готов»
с названием сессии в шторке; возврат в приложение → «снято уведомлений ответов при
возврате: 1» и шторка пуста; при приложении на экране (`fg=true, vis=visible,
hasFocus=true`) → показ не запускается вовсе; тап доставляет клик в UI
(`NOTIFY-CLICK-OK`), смахивание → `onclose`.

### Этап 6. Обновления (1–2 дня)
Проверка версии сервера, скачивание, SHA256, staged, применение при старте,
откат при неудаче.

**DoD:** новая версия ставится без переустановки APK и без сети в момент старта.

### Этап 7. Полировка (1–2 дня)
Иконка, брендинг, онбординг первого запуска, экран ошибок с копированием лога,
`NOTICES` с лицензиями, README, скрипт релиза.

**DoD:** можно отдать людям.

#### Русский перевод UI: локальное дополнение

**Проблема.** В веб-интерфейсе opencode 946 ключей английского словаря; в русском
отсутствуют 157 — на них интерфейс откатывается в английский («More…» в меню сессии,
«Changed files», описание авто-принятия разрешений, экраны подключения провайдеров).

**Решение.** Свой UI мы не собираем, поэтому словарь дополняется на лету:
`shouldInterceptRequest` в `MainActivity` перехватывает чанк локали `/_assets/ru-*.js`,
забирает оригинал с того же адреса (Basic-авторизация, `HttpProbe.get`), вставляет
перед `export{dict}` недостающие ключи из `app/assets/i18n_ru_patch.json`
(`I18nPatch.apply`) и отдаёт WebView готовый текст. Кэш — `ConcurrentHashMap` по URL.

**Почему так, а не иначе:**
- подмена всего чанка своим файлом зафиксировала бы перевод на нашей копии и разошлась
  бы с обновлениями opencode; мы же дополняем актуальный оригинал;
- ключи добавляются только отсутствующие (`if (!(k in t))`), поэтому перевод из
  upstream всегда имеет приоритет, а патч со временем становится невостребованным;
- патчатся только полные словари (`export{X as dict}`). Feature-чанки локали (файлы,
  терминал, использование, перемещение сессии и т.п.) экспортируют плоский словарь
  своего namespace (`export{X as default}`) — их не трогаем, URL запоминается в
  `i18nSkip`; иначе ключи с полными путями попали бы в чужой namespace;
- если сервер не отдал оригинал (нет пароля, ошибка сети) — возвращается `null` и
  WebView грузит чанк сам: интерфейс остаётся рабочим, просто без дополнений.

**Состав.** 171 ключ: 157 отсутствующих в upstream + формы `few`/`many` для счётчиков
(движок локализации выбирает форму через `Intl.PluralRules` и ключ `<key>.<форма>`
с откатом на `.other`, поэтому русские склонения работают).

**Проверено:** меню сессии показывает «Ещё…» вместо «More...» (внутри — «Файлы»,
«Терминал», «Использование», «Детали сеанса»), настройки — русские описания
авто-принятия разрешений и «Изменённые файлы»; в логах `i18n: патч применён` только
для двух полных словарей (`ru-KyrcqG2K.js`, `ru-8kJhnftx.js`), системные уведомления
и остальной UI не затронуты.

#### Вложения в чате: выбор файлов

**Проблема.** Кнопка «скрепка» в композере не открывала выбор файла: в `WebChromeClient`
не было `onShowFileChooser` (Android WebView сам диалог не показывает), а
`setAllowContentAccess(false)` не дал бы прочитать `content://` URI, которые отдают
системные провайдеры.

**Решение.** `MainActivity`: `setAllowContentAccess(true)`; `onShowFileChooser` →
`openFileChooser()` собирает MIME из `FileChooserParams.getAcceptTypes()` (пустые и
расширения вида `.png` отбрасываются), запускает `ACTION_OPEN_DOCUMENT` с
`CATEGORY_OPENABLE`, `EXTRA_MIME_TYPES`, `EXTRA_ALLOW_MULTIPLE` при `MODE_OPEN_MULTIPLE`
и ждёт результата в `REQ_FILE_CHOOSER`; `deliverChosenFiles()` собирает `Uri[]` из
`ClipData` или `getData()` и отдаёт в `ValueCallback`. Незавершённый предыдущий callback
закрывается `onReceiveValue(null)`, чтобы WebView не завис на ожидании.

**Почему так, а не иначе:**
- `ACTION_OPEN_DOCUMENT` (а не `ACTION_GET_CONTENT`) отдаёт стабильные URI от
  DocumentsProvider и поддерживает несколько файлов одним выбором;
- MIME передаётся из атрибута `accept`, поэтому в диалоге сразу видны нужные типы,
  но при пустом `accept` ставится `*/*` — иначе часть провайдеров пустой список
  трактует как «ничего нельзя выбрать»;
- `setAllowContentAccess(true)` обязателен: без него WebView получает URI, но не может
  его прочитать, и вложение молча не появляется.

**Проверено:** тап «скрепка» → «Изображения и файлы» (это dropdown, а не прямой вызов
input) → системный DocumentsUI → `file chooser: выбрано файлов: 1` → превью в композере
(`blob:` URL, файл лежит в IndexedDB `opencode-drafts/blobs`) → отправка →
`GET /api/session/<id>/message` показывает `files[0].data` с base64 JPEG на 4,6 МБ,
то есть файл уходит в модель вместе с сообщением.

**DoD:** можно отдать людям.

### Этап 8. Два режима: этот телефон и компьютер в сети (0.3.x)

Приложение умеет быть и локальным opencode, и клиентом к серверу на компьютере.

**Профили серверов** (`ServerStore`): локальный профиль не хранится в списке — он
всегда первый (`id = "local"`, `local = true`), внешние лежат JSON-массивом в prefs
`ocm/servers`, активный — в `ocm/active_server`. Пароль хранится в профиле, поэтому
`serverPassword()`/`RuntimeService` читают `ServerStore.activePassword()`, а не общий
`server_pass` (иначе на удалённый сервер уходил локальный пароль и WebView зацикливал 401).

**Поиск сервера в сети — pairing.** Ссылка `opencode pair` имеет вид
`http(s)://host:port/auth/connect/<code>` (код `[A-Za-z0-9_-]+`, живёт 5 минут,
одноразовый); `GET` по ней отдаёт `{token}` — это и есть пароль. Альтернатива —
адрес + пароль (`opencode service get password`), проверка через `GET /api/info`
(Basic `opencode:<пароль>`).

**Экран `servers.html`** живёт на `https://ocm.local/servers.html`: адрес
перехватывается в `shouldInterceptRequest` и отдаётся из assets. Это не прихоть —
камера (`getUserMedia`) и `BarcodeDetector` доступны только в secure context, а
`file:///android_asset/` для WebView хоть и считается secure, но остаётся файловым
origin без нормальной модели разрешений. QR-сканер — `BarcodeDetector({formats:['qr_code']})`
поверх видеопотока, без нативных библиотек (их и нельзя: сборка идёт aapt2 + javac + d8
без зависимостей). Для камеры в `WebChromeClient.onPermissionRequest` запрашивается
системное разрешение `CAMERA` (`REQ_CAMERA`), и только после него поток отдаётся странице.

**Почему так, а не иначе:**
- профили, а не один адрес: телефон и ПК используются попеременно, переключение — один тап;
- для удалённого профиля `injectProjectPick()` не выполняется: нативные пути чужой
  машины бессмысленны, а пункт «Добавить проект» должен открывать родной диалог opencode;
- `web.onResume()/onPause()` + `resumeTimers()/pauseTimers()` в `MainActivity`:
  без них `document.visibilityState` оставался `hidden` после возврата в приложение,
  SDK opencode с `pageLifecycle:true` считал SSE-поток закрытым и переподключался
  каждые 3 секунды («event stream disconnected»);
- `ServerStore.localProfile()` отдаёт пустой url: `PREF_SERVER_BASE` общий и при
  внешнем профиле содержит адрес компьютера (нужен `PermissionReceiver`), иначе
  карточка «Этот телефон» показывала чужой адрес.

**Проверено на устройстве:** переключение между локальным и внешним сервером,
подключение по адресу и паролю к `http://109.194.141.251:4096`, стабильный поток
событий (120 событий за минуту, ни одного нового `disconnected`), выдача камеры
(`readyState=4`, `videoWidth=480`) и остановка треков при закрытии сканера.

#### Список проектов на новом устройстве

**Проблема.** Список проектов в opencode клиентский: он лежит в localStorage
(`opencode.global.dat:server`), а сервер лишь регистрирует проект побочным эффектом
scoped-запроса и отдаёт полный список по `GET /api/project`. localStorage привязан
к origin, поэтому на новом устройстве — и на любом другом сервере, у которого свой
origin, — меню проектов пустое, хотя сервер знает все каталоги.

**Решение.** `RuntimeService` после подключения к серверу (и в локальном режиме)
забирает `GET /api/project` и кладёт ответ в prefs `ocm/server_projects`. При загрузке
главного документа (`interceptMainDocument`, только `isForMainFrame` и только для
адреса активного профиля) страница берётся тем же Basic-запросом, в `<head>`
добавляется `<script src="/__ocm/projects_seed.js"></script>`, а сам скрипт отдаётся
из assets (`projects_seed.js`) с `Cache-Control: no-store` — он дописывает проекты
в localStorage до инициализации интерфейса.

**Почему так, а не иначе:**
- **не inline-скрипт:** сервер отдаёт `Content-Security-Policy: script-src 'self'`,
  и встроенный код браузер отклоняет; same-origin файл `'self'` разрешает;
- **до инициализации, а не после загрузки:** стор читает localStorage один раз и живёт
  в памяти, а на `pagehide`/`visibilitychange` сохраняет своё состояние и затёр бы
  любую позднюю запись; поэтому же не годится правка localStorage из `onPageFinished`;
- **scope всегда `local`:** `canonicalLocalServer` — это ключ сервера, с которого
  загружен интерфейс, а мы всегда грузим UI прямо с подключённого сервера, поэтому
  `fromServerKey(key, canonical) === 'local'` для любого профиля;
- **пишем обе схемы:** бандлы до 2.2.x держат список в `projects` (scope → `[{worktree}]`)
  и выбранный — в `lastProject` (scope → путь), 2.2.4 — в `usedProjectIDs` (scope → `[id]`)
  и `lastProjectID` (scope → `id`); лишние поля схема отбрасывает сама;
- **только `{worktree}`:** лишнее поле (`expanded`) в объекте проекта не проходит
  проверку схемы 2.2.4, и состояние откатывалось к дефолту — проекты исчезали;
- **сброс при смене профиля:** `ServerStore.setActive()` удаляет `server_projects`,
  иначе между серверами протекал бы чужой список.

**Проверено на устройстве:** локальный профиль — 25 проектов в меню, `lastProject`
указывает на активный каталог; внешний (туннель, opencode 2.2.4) — 30 проектов,
`usedProjectIDs` = 33 id, `hostnames` заполнен.

**DoD:** можно отдать людям.

**Итого MVP: ~8–12 дней** при активной работе. Критический путь — Этапы 0 и 2.

---

## 8. Решения, которые надо принять

1. **Пакет и подпись.** Свой keystore + `com.opencode` (один раз удалить официальный
   APK у пользователей) либо новый пакет `com.<name>.mobile` — оба приложения рядом,
   но нужен свой порт (он и так динамический) и своё имя.
   *Рекомендация: свой пакет, свой keystore — чище для форка.*
2. **Имя приложения и брендинг.**
3. **Канал релизов:** GitHub Releases, F-Droid, оба.
4. **Минимальная версия Android.** minSdk 28 логичен, но проверить на реальных
   устройствах 15/16 (SELinux, seccomp).
5. **Нужен ли терминал как терминал.** MVP: полный bootstrap. Позже — урезанный
   userland (bash + coreutils + git + rg + node) без apt/dpkg.

---

## 9. Риски и проверка

| Риск | Проверка | План Б |
|---|---|---|
| `close_range` / seccomp на новых Android | Этап 0 на этом устройстве | расширить шим, перехват `syscall` |
| SELinux блокирует exec в proot | Этап 0, round-trip `oc-shell` | другой rootfs, `proot --link2symlink` |
| Сервер не стартует без пароля/флага | Этап 0 | env-переменные, `--service` |
| Порт занят | Этап 2 | динамический порт + повтор |
| Service worker отдаёт старый UI | Этап 3 | unregister + очистка кэша по версии |
| CSP ломает инъекции | Этап 3 | `evaluateJavascript` вместо `<script>` |
| Батарея/убийство процесса | Этапы 2–3 | foreground service, WakeLock на активной сессии |
| Обновление ломает конфиг | Этап 6 | staged + откат, бэкап `state/` |

---

## 10. Первый шаг

Этап 0 — в отдельной папке, не трогая существующие клоны:
скачать `opencode_2.1.4_aarch64.deb` + `SHA256SUMS.txt`, проверить хэш, распаковать,
собрать шим, запустить `serve`, открыть UI.
