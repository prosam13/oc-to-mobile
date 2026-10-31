# OC to mobile

opencode, работающий на телефоне. Не клиент к чужому серверу: и сервер, и агент,
и вся файловая система проекта живут внутри приложения на устройстве.

Приложение поднимает `opencode serve` как foreground-сервис, открывает его
веб-интерфейс в WebView и отдаёт агенту shell через Termux-userland под proot.
Никаких внешних серверов, аккаунтов и телеметрии.

**Скачать:** [GitHub Releases, v0.3.32](https://github.com/prosam13-ui/opencode_android/releases/latest) — APK с рантаймом внутри (~134 МБ), arm64, Android 9+.

**Статус:** этапы 0–6 готовы (рантайм, WebView, авторизация, выбор папки,
уведомления о запросах прав, обновления с откатом). Проверено на реальном
устройстве — POCO X7 Pro, Android 16, arm64: рантайм поднимается, сервер готов
примерно за 5 секунд после первого запуска.

## Как это устроено

```
MainActivity (WebView)  ──HTTP──▶  127.0.0.1:<port>  ──▶  opencode serve
        │                              ▲                      │
        │ JS-мост (OCMobile.*)         │ Basic auth           │ spawn shell
        ▼                              │                      ▼
   RuntimeService (FGS) ───────────────┘                 oc-shell (proot)
        │                                                      │
        ├─ RuntimeInstaller  распаковка payload                ▼
        ├─ GuestShell        генерация oc-shell          Termux /bash
        ├─ ServerProcess     запуск и ожидание ready
        ├─ EventStream       SSE /api/event
        ├─ AppUpdater        версии, sha256, staged, откат
        └─ Notify            запросы прав в шторке
```

Ключевое решение: **сервер запускается напрямую, в host namespace**, а не внутри
proot. Приложение передаёт агенту абсолютные пути (`/data/user/0/com.spz.octomobile/...`,
`/storage/emulated/0/...`), и proot их бы скрыл — сломались бы листинг файлов,
сессии и терминал. proot используется только для шелла агента, чтобы дать ему
привычный Termux-префикс.

Веб-интерфейс отдельно не собирается и не поставляется: его отдаёт сам
`opencode serve` (`/`, `/_assets/*`, `sw.js`). Поэтому UI и сервер всегда одной
версии, и обновлять их по отдельности невозможно.

## Сборка

Нужны JDK 8+ (проверено на 17), Android SDK с build-tools и платформой 34,
Python 3 для вспомогательных скриптов. Gradle не нужен.

```powershell
python tools\build.py                 # debug APK без рантайма
python tools\build.py --install       # собрать и поставить на подключённое устройство
python tools\build.py --with-runtime  # включить payload (APK ~340 МБ)
python tools\build.py --release       # без debuggable, для релиза
```

Результат — `build/octomobile-debug.apk` или `build/octomobile-release.apk`.
Сборка идёт через `aapt2 → javac --release 8 → d8 → zip → zipalign → apksigner`,
ключ хранится в `_signing/` (создаётся при первой сборке, в git не попадает).

### Payload рантайма

Бинарники не лежат в репозитории — они скачиваются и проверяются скриптом:

```powershell
python tools\fetch_runtime.py          # ~344 МБ, кэш в _work/downloads
```

Скрипт берёт Termux bootstrap с GitHub, пакеты `proot`/`libtalloc`/`libandroid-shmem`
из индекса `packages.termux.dev`, `opencode` из релиза `Hope2333/opencode-termux`,
проверяет, что все ELF — aarch64, и складывает в `app/assets/runtime/arm64-v8a/`
вместе с `payload.json` (версии и sha256). Подробности по лицензиям — `NOTICES.md`.

## Разработка без телефона

Рантайм собран только под arm64, поэтому на x86_64-эмуляторе он не запустится.
Для отладки UI и мостов есть режим внешнего сервера:

```powershell
powershell -NoProfile -File tools\devserver.ps1 start   # изолированный сервер на 4199
adb shell am start -n com.spz.octomobile/.MainActivity -e server http://10.0.2.2:4199 -e pass devpass123
```

В этом режиме приложение не трогает рантайм, а просто открывает указанный сервер
с указанным паролем.

На Android 13+ после `pm clear` нужно заново выдать разрешение на уведомления,
иначе запросы прав не покажутся:

```powershell
adb shell pm grant com.spz.octomobile android.permission.POST_NOTIFICATIONS
```

### Инструменты

| Скрипт | Назначение |
|---|---|
| `tools/build.py` | сборка и установка APK без Gradle |
| `tools/fetch_runtime.py` | скачивание и проверка payload рантайма |
| `tools/devserver.ps1` | изолированный сервер opencode на хосте |
| `tools/fake_event_server.py` | поддельный сервер с SSE и `permission.asked` |
| `tools/fake_update_server.py` | поддельный сервер обновлений (манифест + файл) |
| `tools/cdp.js` | выполнение JS в WebView через Chrome DevTools Protocol |
| `tools/ui_nodes.py` | разбор `uiautomator dump` (кнопки, тексты, bounds) |
| `tools/api_probe.py` | интроспекция `/openapi.json` живого сервера |
| `tools/sse_probe.py` | чтение потока `/api/event` |

## Обновления

Сервер обновляется по манифесту:

```json
{
  "version": "2.1.5",
  "abi": "arm64-v8a",
  "files": [
    {"path": "server/opencode", "size": 310703776, "sha256": "...", "url": "https://..."}
  ]
}
```

Проверка идёт раз в сутки в фоне, скачанное проверяется по размеру и sha256 и
кладётся в `files/.staged`. Применяется **только при следующем запуске**: старые
файлы уходят в `.staged-backup`, новый сервер стартует, и если он не поднялся —
автоматически возвращается предыдущая версия. Адрес манифеста задаётся в
`AppConfig.UPDATE_MANIFEST_URL` (пусто = автопроверка выключена).

## Известные ограничения

- **targetSdk 28 навсегда.** С Android 10 приложение с `targetSdk >= 29` не может
  исполнять файлы в своём home-каталоге, а именно там живёт весь рантайм.
  Следствие: Play Store закрыт, распространение — GitHub Releases / F-Droid.
- **Только arm64.** Готовой сборки opencode под x86_64 Android нет.
- **Рантайм не проверен на реальном устройстве.** Основной риск — seccomp и
  SELinux на Android 15/16: возможен SIGSYS на `close_range` (лечится шимом
  `libopencode-crhandler.so`, он уже в payload) и блокировка исполнения внутри
  proot (план Б — другой rootfs, `proot --link2symlink`).
- Первый запуск распаковывает ~344 МБ, это занимает время; повторные запуски
  пропускают распаковку по маркеру.
- Уведомления на Android 13+ требуют выданного `POST_NOTIFICATIONS`; приложение
  показывает подсказку со ссылкой в системные настройки, но не может запросить
  разрешение само (targetSdk 28).

## Лицензии

Код OC to mobile — MIT (см. [LICENSE](LICENSE)). Состав сторонних компонентов и их
лицензии — в [NOTICES.md](NOTICES.md): opencode MIT, proot GPL-2.0, talloc
LGPL-3.0, libandroid-shmem BSD-3-Clause, Termux userland — набор лицензий.
