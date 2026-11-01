# Build scripts / Скрипты сборки

**[Русский](#русский) · [English](#english)**

---

## Русский

Вспомогательные скрипты для тех, кто собирает приложение сам. Для обычной работы с приложением они не нужны — готовый APK лежит на странице [Releases](https://github.com/prosam13-ui/opencode_android/releases/latest).

| Скрипт | Что делает |
|---|---|
| `build.py` | Собирает APK без Gradle: `aapt2`, `javac`, `d8`, `zipalign`, `apksigner`. Флаги: `--release`, `--install`, `--with-runtime`, `--version-code`, `--version-name`. |
| `fetch_runtime.py` | Скачивает окружение, в котором работает opencode: Termux bootstrap, `proot` и библиотеки, готовый opencode. Результат кладётся в `app/assets/runtime/arm64-v8a/`. Нужен один раз перед первой сборкой с `--with-runtime`. |
| `fetch_assets.py` | Забирает веб-интерфейс opencode (`index.html` и `/_assets/*`) с работающего сервера в локальную папку — чтобы посмотреть разметку и тексты. |
| `fetch_webui.py` | То же самое, но с dev-сервера: складывает интерфейс в `_work/webui/` для поиска строк, которые потом правятся в приложении. |
| `make_icons.py` | Готовит иконки приложения под все плотности экрана из исходной картинки. |

Полная сборка:

```
python tools/fetch_runtime.py
python tools/build.py --release --with-runtime --version-code 59 --version-name 0.3.36
```

Требуется Python 3.10+, JDK 17 и Android SDK с `build-tools 34` и `platform 34`.

---

## English

Helper scripts for people building the app themselves. You do not need them to use the app — ready-made APKs are on the [Releases](https://github.com/prosam13-ui/opencode_android/releases/latest) page.

| Script | What it does |
|---|---|
| `build.py` | Builds the APK without Gradle: `aapt2`, `javac`, `d8`, `zipalign`, `apksigner`. Flags: `--release`, `--install`, `--with-runtime`, `--version-code`, `--version-name`. |
| `fetch_runtime.py` | Downloads the environment opencode runs in: Termux bootstrap, `proot` and libraries, and opencode itself. Output goes to `app/assets/runtime/arm64-v8a/`. Run once before the first `--with-runtime` build. |
| `fetch_assets.py` | Pulls the opencode web UI (`index.html` and `/_assets/*`) from a running server into a local folder, for inspecting markup and strings. |
| `fetch_webui.py` | Same, but from a dev server: collects the UI into `_work/webui/` to find the strings patched by the app. |
| `make_icons.py` | Generates launcher icons for every screen density from a source image. |

Full build:

```
python tools/fetch_runtime.py
python tools/build.py --release --with-runtime --version-code 59 --version-name 0.3.36
```

Requires Python 3.10+, JDK 17 and Android SDK with `build-tools 34` and `platform 34`.
