# OC to mobile — контекст и справочник

Рабочие заметки к `PLAN.md`: с чего начали, что уже выяснено, что и где подсмотреть.
Все факты ниже либо прочитаны в коде, либо получены запросами к GitHub API — не по памяти.

---

## 1. С чего начали

Задача: **opencode на телефоне, полноценное приложение, не клиент** — сервер работает
локально, UI внутри приложения, агент реально выполняет команды в проектах.

Отправная точка — существующее приложение `com.opencode` (репозиторий
`tixyq/opencode-android`), разобранное как рабочий пример: что оно делает, как и где
ломается. Оно не берётся за основу, но многие его решения — единственный проверенный
на практике ответ на вопросы «как запустить сервер на Android» и «как поднять shell».

Локальные копии:

| Что | Путь |
|---|---|
| Пример (клон, `main@9225a68`, depth 1) | `/storage/emulated/0/opencode/opencode_andr` |
| Референсные аналоги | `/storage/emulated/0/opencode/_refs/{dajeovv,horus,andcode}` |
| Наш проект | `/storage/emulated/0/opencode/oc-own` |

---

## 2. Что выяснено про пример (фактура для подсмотра)

**Состав APK:** сервер opencode + снимок веб-UI + Termux-userland под proot.
Без root, без установленного Termux. `minSdk = targetSdk = 28`, `versionCode 68`.

**Ключевые файлы:**

| Файл | Что смотреть |
|---|---|
| `app/java/com/opencode/ServerService.java` (~2500 строк) | весь рантайм: распаковка, oc-shell, запуск сервера, рестарты, апдейтер |
| `app/java/com/opencode/MainActivity.java` | WebView-хост, сидинг кредов, `POST /api/location`, `onShowFileChooser` |
| `app/java/com/opencode/Notifier.java` | поллинг событий раз в 8 с, уведомления |
| `app/native/oc_compat.c` | шим `close_range` (перехват `syscall`) |
| `tools/all.sh` + `tools/build.sh` | сборка APK без Gradle: aapt2 → javac → dx/d8 → zip → apksigner |
| `tools/fetch-termux.sh`, `tools/build-pty.sh` | откуда берутся bootstrap и PTY-библиотека |
| `third-party/pins.env` | все пины и SHA256 |
| `webui/overlays/*` | как патчится UI (CSS/JS-инъекции) |

**Порядок загрузки (проверенная последовательность):**
распаковка bootstrap → tools → генерация `oc-shell` → проверка round-trip shell →
запуск сервера в host namespace → ожидание `/api/info` → открытие WebView.

**Что там сделано правильно и стоит повторить:**
- сервер запускается **не в proot**, а в host namespace — иначе он не тянет нагрузку;
- `LD_PRELOAD`-шим на `close_range` — без него bun умирает по SIGSYS до открытия порта;
- пароль генерируется при первом запуске и хранится в приватном файле;
- проверка `--version` после распаковки обновления, чтобы не поставить битый бинарник;
- staged-обновление: скачали, проверили, применили при следующем старте.

**Чего избегаем:**
- статический HTTP-сервер для UI и архив фронтенда — не нужны (см. §3);
- жёсткие порты без фолбэка;
- фейковый Termux-префикс, размазанный по десятку мест;
- самолечение, которое каждую загрузку сканирует 100-МБ архив;
- поллинг уведомлений каждые 8 секунд вместо подписки на события;
- отсутствие выбора папки вне `files/home`.

---

## 3. Главный технический факт: сервер сам отдаёт UI

В opencode v2 команда `opencode serve` — это «Start the v2 API and web server»
(`packages/cli/src/commands/commands.ts`). UI встроен в бинарник и раздаётся тем же
HTTP-сервером (`packages/cli/src/services/web-ui.ts`):

- отдаёт `index.html`, `_assets/*`, `icons/*`, `sw.js`;
- ассеты лежат внутри как `AssetMap` + brotli-версии (`app-assets`);
- `/api/*`, `/auth/*`, `/openapi.json` уходят в API;
- HTML отдаётся с CSP, где захешированы инлайн-скрипты;
- `cache-control`: `no-cache` для html/sw, `immutable` для остального.

Следствия: отдельный статик-сервер и архив фронтенда не нужны; UI и сервер всегда
одной версии; кастомизация — инъекцией CSS/JS через `evaluateJavascript` или подменой
ответов через `shouldInterceptRequest`.

---

## 4. Ограничения Android (проверено)

| Ограничение | Источник | Значение |
|---|---|---|
| `execve()` файлов в домашней папке запрещён при targetSdk ≥ 29 | Android 10 behavior changes, termux-app#1072 | **targetSdk 28** обязателен |
| Android требует определённый targetSdk для установки | — | 28 ставится на 14–16 |
| opencode для `linux-arm64` собран под glibc | официальные сборки | в Android нужна пересборка под bionic |
| bun вызывает `close_range` напрямую | `oc_compat.c` в примере | нужен `LD_PRELOAD`-шим |
| `127.0.0.1` — secure context | спека | service worker работает, кэш надо сбрасывать |

---

## 5. Сервер: откуда брать и как обновлять

Источник: `Hope2333/opencode-termux` — пересборка opencode под Android.

- релизы: `https://github.com/Hope2333/opencode-termux/releases`,
  последний тег на момент разбора — `Push261026` (2026-10-25);
- в нём: `opencode_2.0.32_aarch64.deb` и `opencode_2.1.4_aarch64.deb` (+ `.pkg.tar.xz`);
- список тегов без API: `https://github.com/Hope2333/opencode-termux/tags.atom`;
- проверка целостности: `SHA256SUMS.txt` в релизе.

Как обновляться: качать `.deb` по HTTPS, сверять SHA256, распаковывать `dpkg-deb -x`
(или своим zip/tar-распаковщиком), проверять `--version`, класть в `.staged/`,
применять при следующем старте с откатом.

Исходники движка: `sst/opencode` (ветка `dev`, версия в монорепо — 2.2.0).
Полезные пакеты: `app` (UI, Vite + Solid), `server` (API), `cli` (команды),
`schema`, `sdk`, `ui`, `session-ui`, `tui`. `packages/web` — это сайт документации
(Astro), не интерфейс приложения.

Справка по API: `https://opencode.ai/docs/server/`, по веб-интерфейсу:
`https://opencode.ai/docs/web/` (часть описания относится к v1 и устарела — в v2
отдельной команды `web` нет, UI отдаёт `serve`).

---

## 6. Userland

Источник: официальный Termux (F-Droid), APK `com.termux_1022.apk` (~110 МБ).
Внутри `lib/arm64-v8a/libtermux-bootstrap.so` — это и есть bootstrap zip.

Нужные системные пакеты (Termux pool `packages.termux.dev`):
`proot`, `libtalloc`, `libandroid-shmem`.

Зачем: агенту нужен shell (`bash -lc`), `git`, `ripgrep`, `node`. Без userland
opencode умеет только читать/писать файлы — это не агент.

Схема изоляции: proot с привязками `-b files/usr:/data/data/com.termux/files/usr`,
`-b files/home:/data/data/com.termux/files/home`, `HOME`/`PREFIX` внутри гостя —
termux-пути. Реальный `/data` хоста не прокидывается. Для своего приложения лучше
сразу сделать префикс своим (`/data/data/<pkg>/files/usr`) — тогда привязки не нужны.

Альтернатива: Alpine minirootfs (3 МБ) + официальный glibc-бинарник внутри proot.
Меньше зависимость от сторонних пересборок, но медленнее и musl-несовместимости.

---

## 7. Что подсмотреть у аналогов

Все перечисленные — открытый код (MIT). Брать можно с сохранением copyright в `NOTICES`.

| Проект | Что полезно |
|---|---|
| `yuga-hashimoto/and-code` | `MANAGE_EXTERNAL_STORAGE` + свой Compose-браузер каталогов: `core/storage/DeviceStorageAccess.kt`, `feature/workspace/RuntimeFolderBrowser.kt`, `WorkspaceExplorerScreen.kt` |
| `scarif-labs/horus` | рантайм в приватном rootfs, импорт файлов через `ACTION_OPEN_DOCUMENT` (`TerminalRuntimeModule.kt`), `WRITE_EXTERNAL_STORAGE` с `maxSdkVersion=28` |
| `Dajeovv/opencode-android` | минимальная Java-обвязка, `MANAGE_EXTERNAL_STORAGE` в манифесте |
| `hsandhu/mobilecode` | серверные расширения `/api/device-preview*`, инструмент агента `device_run` — идея «агент сам собирает и запускает приложение» |
| `termux/termux-app` | эталон поведения на targetSdk 28, работа с bootstrap и `termux-exec` |

Вывод по выбору папки: SAF не использует никто; все делают свой файловый браузер
на `File.listFiles()` при legacy-доступе. При targetSdk 28 этого достаточно.

---

## 8. Сборка APK без Gradle (проверено на этом хосте)

Есть: `bash`, `curl`, `git`, `python3`, `unzip`, `sha256sum`, `dpkg-deb`, `clang`,
`cargo`, `rustc` (std для `aarch64-linux-android` уже есть → NDK не нужен).
Нет: `javac`, `keytool`, `aapt2`, `apksigner`, `dx`, `d8`, `zip`.

Ставится из репозитория Termux: `openjdk-17`, `aapt2`, `apksigner`, `d8`, `zip`.

Цепочка: `aapt2 compile` → `aapt2 link` → `javac -source 8 -target 8` → `d8` →
`classes.dex` в zip → нативные библиотеки **ZIP_STORED** → `apksigner sign` → `verify`.

`android.jar` для API 28 качается с `dl.google.com` без sdkmanager
(`platform-28_r04.zip`) — архонезависимо.

Подпись: свой keystore, хранить вне репозитория. Один и тот же ключ на все релизы,
иначе обновление поверх не встанет.

Сборка на телефоне: ~5–10 минут на итерацию, APK ~300 МБ. Для релизов имеет смысл CI
на x86, локально — только итерации по коду обвязки.

---

## 9. Полезные команды

```bash
# последний релиз сервера и его ассеты
curl -s https://api.github.com/repos/Hope2333/opencode-termux/releases/latest

# теги без API
curl -s https://github.com/Hope2333/opencode-termux/tags.atom | grep -o '<title>[^<]*</title>'

# структура монорепо opencode
curl -s https://api.github.com/repos/sst/opencode/contents/packages

# проверка скачанного
sha256sum -c SHA256SUMS.txt

# распаковка deb без dpkg
dpkg-deb -x opencode_2.1.4_aarch64.deb out/
```

---

## 10. Что ещё не проверено

- запускается ли 2.1.4 на этом устройстве (Этап 0);
- требуется ли `OPENCODE_SERVER_PASSWORD` для `serve` в этой сборке (в dev-коде
  без пароля — ошибка «Missing server password»);
- поведение proot на Android 15/16 (SELinux) — проверяется round-trip shell;
- размер распакованного userland и итоговый размер APK;
- какой именно флаг включает «service»-режим и не конфликтует ли он с `--stdio`.
